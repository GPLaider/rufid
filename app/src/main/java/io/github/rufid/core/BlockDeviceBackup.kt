package io.github.rufid.core

import java.io.IOException
import java.io.OutputStream
import java.util.zip.GZIPOutputStream

class BlockDeviceBackup(
    private val blockDevice: SeekableBlockDevice,
    bufferSize: Int = 1024 * 1024,
) {
    private val alignedBufferSize = bufferSize - (bufferSize % blockDevice.blockSize)

    fun backup(
        output: OutputStream,
        byteCount: Long = blockDevice.sizeBytes,
        compressGzip: Boolean = false,
        cancellationToken: CancellationToken = CancellationToken.None,
        onProgress: (Progress) -> Unit,
    ) {
        require(byteCount >= 0)
        require(byteCount <= blockDevice.sizeBytes)
        require(alignedBufferSize > 0)

        cancellationToken.throwIfCancelled()
        blockDevice.seek(0)

        val gzip = if (compressGzip) ReleasingGzipOutputStream(output) else null
        val target: OutputStream = gzip ?: output
        try {
            val buffer = ByteArray(alignedBufferSize)
            val deviceSize = blockDevice.sizeBytes
            var copied = 0L
            while (copied < byteCount) {
                cancellationToken.throwIfCancelled()
                val toRead = minOf(buffer.size.toLong(), byteCount - copied).toInt()
                val readLengthLong = roundUpToBlock(toRead.toLong(), blockDevice.blockSize)
                if (readLengthLong > Int.MAX_VALUE) {
                    throw IOException("Backup read length is too large at offset $copied.")
                }
                val readLength = readLengthLong.toInt()
                if (readLengthLong > deviceSize - copied) {
                    throw IOException("Backup read exceeds device capacity at $copied: requested=$readLengthLong.")
                }
                val read = blockDevice.read(buffer, 0, readLength)
                if (read != readLength) {
                    throw IOException("Short backup read at $copied: expected=$readLength actual=$read.")
                }
                target.write(buffer, 0, toRead)
                copied += toRead
                cancellationToken.throwIfCancelled()
                onProgress(Progress(copied, byteCount, Progress.Phase.Writing))
            }

            gzip?.finish()
            target.flush()
            output.flush()
            onProgress(Progress(copied, byteCount, Progress.Phase.Finished))
        } finally {
            gzip?.release()
        }
    }

    private fun roundUpToBlock(length: Long, blockSize: Int): Long {
        val remainder = length % blockSize
        return if (remainder == 0L) length else length + (blockSize - remainder)
    }

    /** Releases the native deflater without finishing or closing the caller's stream. */
    private class ReleasingGzipOutputStream(output: OutputStream) : GZIPOutputStream(output, 65536) {
        private var released = false

        fun release() {
            if (!released) {
                released = true
                def.end()
            }
        }
    }
}
