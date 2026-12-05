package io.github.rufid.core

import java.io.IOException
import java.io.InputStream
import java.io.PushbackInputStream
import java.util.zip.GZIPInputStream

class RawImageWriter(
    private val blockDevice: SeekableBlockDevice,
    bufferSize: Int = 1024 * 1024,
) {
    private val alignedBufferSize = bufferSize - (bufferSize % blockDevice.blockSize)

    fun write(
        image: InputStream,
        imageSize: Long,
        cancellationToken: CancellationToken = CancellationToken.None,
        onProgress: (Progress) -> Unit,
    ) {
        writeCounting(image, imageSize, cancellationToken, onProgress)
    }

    fun writeCounting(
        image: InputStream,
        imageSize: Long,
        cancellationToken: CancellationToken = CancellationToken.None,
        onProgress: (Progress) -> Unit,
    ): Long {
        require(imageSize >= 0L)
        require(alignedBufferSize > 0) { "Buffer must fit at least one block." }

        val buffer = ByteArray(alignedBufferSize)
        var written = 0L

        blockDevice.seek(0)
        while (true) {
            cancellationToken.throwIfCancelled()
            val read = readChunk(image, buffer)
            if (read == 0) break
            if (imageSize > 0L && written + read > imageSize) {
                throw IOException("Input exceeded expected image size: expected=$imageSize actual>${written + read}")
            }

            val writeLength = if (read % blockDevice.blockSize == 0) {
                read
            } else {
                val padded = read + (blockDevice.blockSize - (read % blockDevice.blockSize))
                buffer.fill(0.toByte(), read, padded)
                padded
            }
            if (written + writeLength > blockDevice.sizeBytes) {
                throw IOException("Write would exceed target device capacity: target=${blockDevice.sizeBytes} requested=${written + writeLength}")
            }

            blockDevice.write(buffer, 0, writeLength)
            written += read
            cancellationToken.throwIfCancelled()
            onProgress(Progress(written, imageSize, Progress.Phase.Writing))
        }

        if (imageSize > 0L && written != imageSize) {
            throw IOException("Input ended before expected image size: expected=$imageSize actual=$written")
        }

        blockDevice.flush()
        onProgress(Progress(written, imageSize, Progress.Phase.Finished))
        return written
    }

    /**
     * Writes either a raw image or a gzip-compressed `.img.gz` stream,
     * auto-detecting gzip via the standard `1F 8B` header magic.
     * Returns the exact number of uncompressed bytes written.
     */
    fun writePossiblyCompressed(
        rawInput: InputStream,
        rawLength: Long,
        cancellationToken: CancellationToken = CancellationToken.None,
        onProgress: (Progress) -> Unit,
    ): Long {
        val pushback = PushbackInputStream(rawInput, 2)
        val header = ByteArray(2)
        val n = pushback.read(header)
        if (n > 0) {
            pushback.unread(header, 0, n)
        }
        return if (n == 2 && isGzipHeader(header)) {
            GZIPInputStream(pushback, 65536).use { gzip ->
                writeCounting(gzip, 0L, cancellationToken, onProgress)
            }
        } else {
            writeCounting(pushback, rawLength, cancellationToken, onProgress)
        }
    }

    fun writeAndVerify(
        openStream: () -> InputStream,
        rawLength: Long,
        autoVerify: Boolean,
        cancellationToken: CancellationToken = CancellationToken.None,
        onProgress: (Progress) -> Unit,
    ): VerifyResult? {
        val writtenBytes = openStream().use { input ->
            writePossiblyCompressed(input, rawLength, cancellationToken, onProgress)
        }
        if (!autoVerify) return null
        return openStream().use { input ->
            val pushback = PushbackInputStream(input, 2)
            val header = ByteArray(2)
            val n = pushback.read(header)
            if (n > 0) pushback.unread(header, 0, n)
            val verifyStream: InputStream = if (n == 2 && isGzipHeader(header)) {
                GZIPInputStream(pushback, 65536)
            } else {
                pushback
            }
            verifyStream.use { stream ->
                BlockDeviceVerifier(blockDevice).verify(stream, writtenBytes, cancellationToken, onProgress)
            }
        }
    }

    companion object {
        fun isGzipHeader(header: ByteArray): Boolean =
            header.size >= 2 &&
                (header[0].toInt() and 0xff) == 0x1f &&
                (header[1].toInt() and 0xff) == 0x8b
    }

    private fun readChunk(image: InputStream, buffer: ByteArray): Int {
        var total = 0
        while (total < buffer.size) {
            val read = image.read(buffer, total, buffer.size - total)
            if (read < 0) break
            total += read
        }
        return total
    }
}
