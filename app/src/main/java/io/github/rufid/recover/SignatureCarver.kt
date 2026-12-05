package io.github.rufid.recover

import io.github.rufid.core.CancellationToken
import io.github.rufid.core.Progress
import io.github.rufid.core.SeekableBlockDevice
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class CarvedFileCandidate(
    val index: Int,
    val extension: String,
    val byteOffset: Long,
    val sizeBytes: Long,
) {
    val suggestedFileName: String
        get() = "carved_${index.toString().padStart(5, '0')}_off_${byteOffset}.$extension"
}

/**
 * Pure-Kotlin read-only sector-aligned signature carver (PhotoRec style) for
 * recovering common file formats from formatted or damaged drives when
 * filesystem metadata is missing.
 */
class SignatureCarver(
    private val device: SeekableBlockDevice,
) {
    fun scan(
        startByteOffset: Long = 0L,
        endByteOffset: Long = device.sizeBytes,
        maxResults: Int = 500,
        cancellationToken: CancellationToken = CancellationToken.None,
        onProgress: (Progress) -> Unit = {},
    ): List<CarvedFileCandidate> {
        val blockSize = device.blockSize
        val alignedStart = (startByteOffset / blockSize.toLong()) * blockSize.toLong()
        val alignedEnd = minOf(endByteOffset, device.sizeBytes)
        val total = (alignedEnd - alignedStart).coerceAtLeast(1L)

        val chunkSectors = maxOf(1, (256 * 1024) / blockSize)
        val chunkBuf = ByteArray(chunkSectors * blockSize)
        val results = mutableListOf<CarvedFileCandidate>()

        var offset = alignedStart
        var skipUntilByte = alignedStart
        while (offset < alignedEnd && results.size < maxResults) {
            cancellationToken.throwIfCancelled()
            val remainingSectors = ((alignedEnd - offset) / blockSize.toLong()).toInt()
            val sectorsToRead = minOf(chunkSectors, remainingSectors)
            if (sectorsToRead <= 0) break
            val bytesToRead = sectorsToRead * blockSize
            device.seek(offset)
            device.read(chunkBuf, 0, bytesToRead)

            var s = 0
            while (s < sectorsToRead && results.size < maxResults) {
                val localOff = s * blockSize
                val absOff = offset + localOff.toLong()
                if (absOff < skipUntilByte) {
                    s++
                    continue
                }
                val detected = detectAtSector(chunkBuf, localOff, absOff, alignedEnd)
                if (detected != null) {
                    val (ext, size) = detected
                    if (size > 0L) {
                        results += CarvedFileCandidate(
                            index = results.size + 1,
                            extension = ext,
                            byteOffset = absOff,
                            sizeBytes = size,
                        )
                        val advanceBytes = ((size + blockSize - 1L) / blockSize.toLong()) * blockSize.toLong()
                        skipUntilByte = absOff + advanceBytes
                    }
                }
                s++
            }

            offset += bytesToRead.toLong()
            onProgress(Progress(offset - alignedStart, total, Progress.Phase.Verifying))
        }
        onProgress(Progress(total, total, Progress.Phase.Finished))
        return results
    }

    fun extract(
        candidate: CarvedFileCandidate,
        output: OutputStream,
        cancellationToken: CancellationToken = CancellationToken.None,
    ) {
        val blockSize = device.blockSize
        val chunkBytes = maxOf(blockSize, 256 * 1024 - (256 * 1024 % blockSize))
        val buf = ByteArray(chunkBytes)
        var remaining = candidate.sizeBytes
        var pos = candidate.byteOffset

        while (remaining > 0L) {
            cancellationToken.throwIfCancelled()
            val alignedPos = (pos / blockSize.toLong()) * blockSize.toLong()
            val lead = (pos - alignedPos).toInt()
            val want = minOf(remaining, (chunkBytes - lead).toLong()).toInt()
            val readLen = (((lead + want) + blockSize - 1) / blockSize) * blockSize
            device.seek(alignedPos)
            device.read(buf, 0, readLen)
            output.write(buf, lead, want)
            pos += want.toLong()
            remaining -= want.toLong()
        }
        output.flush()
    }

    private fun detectAtSector(buf: ByteArray, off: Int, absOff: Long, limit: Long): Pair<String, Long>? {
        val b0 = buf[off].toInt() and 0xff
        val b1 = buf[off + 1].toInt() and 0xff
        val b2 = buf[off + 2].toInt() and 0xff
        val b3 = buf[off + 3].toInt() and 0xff

        // PNG: 89 50 4E 47 0D 0A 1A 0A -> IEND chunk + CRC
        if (b0 == 0x89 && b1 == 0x50 && b2 == 0x4E && b3 == 0x47 &&
            buf[off + 4] == 0x0D.toByte() && buf[off + 5] == 0x0A.toByte() &&
            buf[off + 6] == 0x1A.toByte() && buf[off + 7] == 0x0A.toByte()
        ) {
            val end = findFooter(absOff, PNG_IEND, maxBytes = 20L * 1024 * 1024, limit = limit)
            return if (end != null) "png" to end else null
        }

        // JPEG: FF D8 FF (E0/E1/E2/DB/FE) -> FF D9
        if (b0 == 0xFF && b1 == 0xD8 && b2 == 0xFF && (b3 in listOf(0xE0, 0xE1, 0xE2, 0xDB, 0xFE))) {
            val end = findFooter(absOff, JPEG_EOI, maxBytes = 20L * 1024 * 1024, limit = limit)
            return if (end != null) "jpg" to end else null
        }

        // PDF: %PDF- -> %%EOF
        if (b0 == '%'.code && b1 == 'P'.code && b2 == 'D'.code && b3 == 'F'.code && buf[off + 4] == '-'.code.toByte()) {
            val end = findFooter(absOff, PDF_EOF, maxBytes = 50L * 1024 * 1024, limit = limit)
            return if (end != null) "pdf" to end else null
        }

        // ZIP / DOCX / XLSX: 50 4B 03 04 -> EOCD 50 4B 05 06
        if (b0 == 0x50 && b1 == 0x4B && b2 == 0x03 && b3 == 0x04) {
            val end = findZipEnd(absOff, maxBytes = 50L * 1024 * 1024, limit = limit)
            return if (end != null) "zip" to end else null
        }

        // 7z: 37 7A BC AF 27 1C (exact size from 32-byte header!)
        if (b0 == 0x37 && b1 == 0x7A && b2 == 0xBC && b3 == 0xAF &&
            buf[off + 4] == 0x27.toByte() && buf[off + 5] == 0x1C.toByte()
        ) {
            val bb = ByteBuffer.wrap(buf, off, 32).slice().order(ByteOrder.LITTLE_ENDIAN)
            val nextHeaderOffset = bb.getLong(12)
            val nextHeaderSize = bb.getLong(20)
            val totalSize = 32L + nextHeaderOffset + nextHeaderSize
            if (nextHeaderOffset >= 0L && nextHeaderSize > 0L && totalSize <= 256L * 1024 * 1024 && absOff + totalSize <= limit) {
                return "7z" to totalSize
            }
        }

        // WAV: RIFF....WAVE (exact size = LE32(4) + 8)
        if (b0 == 'R'.code && b1 == 'I'.code && b2 == 'F'.code && b3 == 'F'.code &&
            buf[off + 8] == 'W'.code.toByte() && buf[off + 9] == 'A'.code.toByte() &&
            buf[off + 10] == 'V'.code.toByte() && buf[off + 11] == 'E'.code.toByte()
        ) {
            val riffSize = ByteBuffer.wrap(buf, off + 4, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xffff_ffffL
            val totalSize = riffSize + 8L
            if (totalSize in 44L..(256L * 1024 * 1024) && absOff + totalSize <= limit) {
                return "wav" to totalSize
            }
        }

        // GIF87a / GIF89a -> 00 3B
        if (b0 == 'G'.code && b1 == 'I'.code && b2 == 'F'.code && b3 == '8'.code &&
            (buf[off + 4] == '7'.code.toByte() || buf[off + 4] == '9'.code.toByte()) &&
            buf[off + 5] == 'a'.code.toByte()
        ) {
            val end = findFooter(absOff, GIF_TRAILER, maxBytes = 15L * 1024 * 1024, limit = limit)
            return if (end != null) "gif" to end else null
        }

        return null
    }

    private fun findFooter(startOff: Long, footer: ByteArray, maxBytes: Long, limit: Long): Long? {
        val blockSize = device.blockSize
        val maxEnd = minOf(startOff + maxBytes, limit)
        val window = maxOf(blockSize, 64 * 1024)
        val buf = ByteArray(window + footer.size)
        var pos = startOff
        var carry = 0

        while (pos < maxEnd) {
            val toRead = minOf(window.toLong(), maxEnd - pos).toInt()
            val alignedRead = ((toRead + blockSize - 1) / blockSize) * blockSize
            if (pos + alignedRead > device.sizeBytes) break
            val tmp = ByteArray(alignedRead)
            device.seek(pos)
            device.read(tmp, 0, alignedRead)
            val valid = minOf(toRead, alignedRead)
            tmp.copyInto(buf, carry, 0, valid)
            val searchEnd = carry + valid

            val hit = indexOfBytes(buf, footer, searchEnd)
            if (hit >= 0) {
                val fileEnd = (pos - carry.toLong()) + hit.toLong() + footer.size.toLong()
                return fileEnd - startOff
            }

            val nextCarry = minOf(footer.size - 1, searchEnd)
            if (nextCarry > 0) {
                buf.copyInto(buf, 0, searchEnd - nextCarry, searchEnd)
            }
            carry = nextCarry
            pos += valid.toLong()
        }
        return null
    }

    private fun findZipEnd(startOff: Long, maxBytes: Long, limit: Long): Long? {
        val eocdEnd = findFooter(startOff, ZIP_EOCD, maxBytes, limit) ?: return null
        val eocdPos = startOff + eocdEnd - 4L
        if (eocdPos + 22L > limit) return null
        val tail = io.github.rufid.fs.ReadOnlyVolumeOpener.readBytes(device, eocdPos, 22)
        val commentLen = ByteBuffer.wrap(tail, 20, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xffff
        val total = (eocdPos - startOff) + 22L + commentLen.toLong()
        return if (startOff + total <= limit) total else null
    }

    private fun indexOfBytes(haystack: ByteArray, needle: ByteArray, limit: Int): Int {
        outer@ for (i in 0..(limit - needle.size)) {
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) continue@outer
            }
            return i
        }
        return -1
    }

    private companion object {
        val PNG_IEND = byteArrayOf(0x49, 0x45, 0x4E, 0x44, 0xAE.toByte(), 0x42, 0x60, 0x82.toByte())
        val JPEG_EOI = byteArrayOf(0xFF.toByte(), 0xD9.toByte())
        val PDF_EOF = "%%EOF".toByteArray(Charsets.US_ASCII)
        val ZIP_EOCD = byteArrayOf(0x50, 0x4B, 0x05, 0x06)
        val GIF_TRAILER = byteArrayOf(0x00, 0x3B)
    }
}
