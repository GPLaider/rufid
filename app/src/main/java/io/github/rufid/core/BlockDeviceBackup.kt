package io.github.rufid.core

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
        require(alignedBufferSize > 0)

        val gzip = if (compressGzip) GZIPOutputStream(output, 65536) else null
        val target: OutputStream = gzip ?: output
        val buffer = ByteArray(alignedBufferSize)
        var copied = 0L

        blockDevice.seek(0)
        while (copied < byteCount) {
            cancellationToken.throwIfCancelled()
            val toRead = minOf(buffer.size.toLong(), byteCount - copied).toInt()
            val readLength = toRead.roundUpToBlock(blockDevice.blockSize)
            blockDevice.read(buffer, 0, readLength)
            target.write(buffer, 0, toRead)
            copied += toRead
            cancellationToken.throwIfCancelled()
            onProgress(Progress(copied, byteCount, Progress.Phase.Writing))
        }

        gzip?.finish()
        target.flush()
        output.flush()
        onProgress(Progress(copied, byteCount, Progress.Phase.Finished))
    }

    private fun Int.roundUpToBlock(blockSize: Int): Int =
        if (this % blockSize == 0) this else this + (blockSize - (this % blockSize))
}
