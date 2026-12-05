package io.github.rufid.core

import kotlin.math.max

data class BenchmarkResult(
    val bytesRead: Long,
    val elapsedMillis: Long,
) {
    val bytesPerSecond: Long
        get() = if (elapsedMillis <= 0L) 0L else (bytesRead * 1000L) / elapsedMillis
}

class ReadBenchmark(
    private val blockDevice: SeekableBlockDevice,
    bufferSize: Int = 1024 * 1024,
) {
    private val alignedBufferSize = bufferSize - (bufferSize % blockDevice.blockSize)

    fun run(
        sampleBytes: Long = minOf(blockDevice.sizeBytes, 256L * 1024L * 1024L),
        cancellationToken: CancellationToken = CancellationToken.None,
        onProgress: (Progress) -> Unit,
    ): BenchmarkResult {
        require(alignedBufferSize > 0)

        val buffer = ByteArray(alignedBufferSize)
        var readTotal = 0L
        val started = System.currentTimeMillis()

        blockDevice.seek(0)
        while (readTotal < sampleBytes) {
            cancellationToken.throwIfCancelled()
            val length = minOf(buffer.size.toLong(), sampleBytes - readTotal).toInt()
                .roundUpToBlock(blockDevice.blockSize)
            blockDevice.read(buffer, 0, length)
            readTotal += length
            cancellationToken.throwIfCancelled()
            onProgress(Progress(minOf(readTotal, sampleBytes), sampleBytes, Progress.Phase.Verifying))
        }

        return BenchmarkResult(readTotal, max(1L, System.currentTimeMillis() - started))
    }

    private fun Int.roundUpToBlock(blockSize: Int): Int =
        if (this % blockSize == 0) this else this + (blockSize - (this % blockSize))
}

data class ReadWriteBenchmarkResult(
    val writeResult: BenchmarkResult,
    val readResult: BenchmarkResult,
)

/**
 * Destructive sequential write + flush + read throughput benchmark.
 * Overwrites the first [sampleBytes] of the device; caller must confirm first.
 */
class WriteReadBenchmark(
    private val blockDevice: SeekableBlockDevice,
    bufferSize: Int = 1024 * 1024,
) {
    private val alignedBufferSize = bufferSize - (bufferSize % blockDevice.blockSize)

    fun run(
        sampleBytes: Long = minOf(blockDevice.sizeBytes, 64L * 1024L * 1024L),
        cancellationToken: CancellationToken = CancellationToken.None,
        onProgress: (Progress) -> Unit = {},
    ): ReadWriteBenchmarkResult {
        require(alignedBufferSize > 0)
        val buffer = ByteArray(alignedBufferSize) { i -> ((i * 31) and 0xff).toByte() }
        val totalBytes = (sampleBytes / blockDevice.blockSize) * blockDevice.blockSize
        val totalSteps = totalBytes * 2L

        var written = 0L
        val writeStart = System.currentTimeMillis()
        blockDevice.seek(0)
        while (written < totalBytes) {
            cancellationToken.throwIfCancelled()
            val len = minOf(buffer.size.toLong(), totalBytes - written).toInt()
            blockDevice.write(buffer, 0, len)
            written += len
            onProgress(Progress(written, totalSteps, Progress.Phase.Writing))
        }
        blockDevice.flush()
        val writeElapsed = max(1L, System.currentTimeMillis() - writeStart)

        var read = 0L
        val readStart = System.currentTimeMillis()
        blockDevice.seek(0)
        while (read < totalBytes) {
            cancellationToken.throwIfCancelled()
            val len = minOf(buffer.size.toLong(), totalBytes - read).toInt()
            blockDevice.read(buffer, 0, len)
            read += len
            onProgress(Progress(totalBytes + read, totalSteps, Progress.Phase.Verifying))
        }
        val readElapsed = max(1L, System.currentTimeMillis() - readStart)
        onProgress(Progress(totalSteps, totalSteps, Progress.Phase.Finished))

        return ReadWriteBenchmarkResult(
            writeResult = BenchmarkResult(written, writeElapsed),
            readResult = BenchmarkResult(read, readElapsed),
        )
    }
}
