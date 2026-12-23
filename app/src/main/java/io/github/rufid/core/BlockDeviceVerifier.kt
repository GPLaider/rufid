package io.github.rufid.core

import io.github.gplaider.libusboid.ReadbackPage
import io.github.gplaider.libusboid.ReadbackComparator
import java.io.InputStream
import java.io.IOException
import java.nio.ByteBuffer

data class VerifyResult(
    val matched: Boolean,
    val checkedBytes: Long,
    val mismatchOffset: Long? = null,
)

/** Optional synchronous comparison backed by the device's reusable verification buffers. */
internal interface ReadbackTarget : SeekableBlockDevice {
    /** Optional local RAW hint. Binding never authorizes a write or replaces a comparison. */
    fun observeLocalImage(
        channel: java.nio.channels.FileChannel, length: Long, checkActive: () -> Unit,
    ): java.io.Closeable? = null
    /** A long READ never authorizes a larger WRITE. */
    val verifiedWriteLimitBytes: Int get() = 2097152
    /** Only for the independent read-only pass. Never controls the write batch. */
    val comparisonLimitBytes: Int get() = 2097152
    /** Advance by length and return the first relative differing byte, or -1 after a full match. */
    fun compare(expected: ByteArray, offset: Int, length: Int): Int
    /** If supplied, source reads fill these pages at their exact backing array offsets. */
    val pageAllocator: ((Int) -> ByteBuffer)? get() = null
    fun writePage(page: ByteBuffer, length: Int): Unit = error("Page output unavailable")
    /** Optional independent verification from a pair of bounded 8 MiB buffers. */
    val pagedReadback: Boolean get() = false
    fun compareSlices(first: ReadbackPage, length: Int, next: () -> ReadbackPage): Int =
        error("Indexed verification unavailable")
    fun comparePages(first: ByteArray, length: Int, next: () -> ByteArray): Int =
        error("Paged verification not available")
}

/** The decoder reports zero length for gzip and unknown inputs. */
internal fun SeekableBlockDevice.verificationWindow(standard: Int, rawBytes: Long): Int =
    if (rawBytes >= 8388608L && this is ReadbackTarget &&
        comparisonLimitBytes in listOf(8388608,12582912,25165824) && comparisonLimitBytes % blockSize == 0) {
        if (rawBytes >= comparisonLimitBytes) comparisonLimitBytes else 8388608
    } else standard

class BlockDeviceVerifier(
    private val blockDevice: SeekableBlockDevice,
    bufferSize: Int = 1024 * 1024,
) {
    private val alignedBufferSize = bufferSize - (bufferSize % blockDevice.blockSize)

    fun verifyPossiblyCompressed(
        input: InputStream,
        rawSize: Long,
        cancellationToken: CancellationToken = CancellationToken.None,
        onProgress: (Progress) -> Unit,
    ): VerifyResult = withDecodedImage(input, rawSize, cancellationToken) { stream, size ->
        val wanted = blockDevice.verificationWindow(alignedBufferSize, size)
        val window = if (wanted == 25165824 && (blockDevice as? ReadbackTarget)?.pagedReadback == true) {
            ReadbackPage.SIZE
        } else wanted
        val verifier = if (window == alignedBufferSize) this else BlockDeviceVerifier(blockDevice, window)
        verifier.verifyPass(ImagePass(window), stream, size, input.supportsReadAhead(), cancellationToken, onProgress)
    }

    /** A size of zero means the decoded length is unknown. Read through EOF. */
    fun verify(
        image: InputStream,
        imageSize: Long,
        cancellationToken: CancellationToken = CancellationToken.None,
        onProgress: (Progress) -> Unit,
    ): VerifyResult {
        return verifyPass(ImagePass(alignedBufferSize), image, imageSize, false, cancellationToken, onProgress)
    }

    internal fun verifyPass(
        pass: ImagePass, image: InputStream, imageSize: Long, ahead: Boolean,
        cancellationToken: CancellationToken, onProgress: (Progress) -> Unit,
    ): VerifyResult {
        require(pass.size == alignedBufferSize && imageSize >= 0)
        val capacity = blockDevice.sizeBytes - blockDevice.sizeBytes % blockDevice.blockSize
        if (imageSize > capacity) throw IOException("Image exceeds USB capacity")
        val target = (blockDevice as? ReadbackTarget)?.takeIf { alignedBufferSize <= it.comparisonLimitBytes }
        if (target?.pagedReadback == true && alignedBufferSize == 8388608 &&
            target.comparisonLimitBytes == 25165824 && imageSize >= target.comparisonLimitBytes) {
            return verifyPages(target, pass, image, imageSize, ahead, cancellationToken, onProgress)
        }
        val actual = if (target == null) ByteArray(alignedBufferSize) else null
        val comparator = if (target == null) ReadbackComparator() else null
        var failure: VerifyResult? = null
        blockDevice.seek(0)
        val checked = pass.consume(image, imageSize, cancellationToken, ahead) { expected, count, start ->
            val readLength = count.roundUpToBlock(blockDevice.blockSize)
            if (readLength > blockDevice.sizeBytes - start) throw IOException("Image exceeds USB capacity")
            // RAW writes zero padding, even when the previous batch filled the buffer.
            val base = pass.startAt(expected)
            if (readLength > count) expected.fill(0, base + count, base + readLength)
            cancellationToken.throwIfCancelled()
            val bad = if (target != null) {
                target.compare(expected, base, readLength).also {
                    if (it !in -1 until readLength) throw IOException("Invalid verification result")
                }
            } else {
                val buffer = checkNotNull(actual)
                val n = blockDevice.read(buffer, 0, readLength)
                if (n != readLength) throw IOException("Short verification read at $start: expected=$readLength actual=$n")
                checkNotNull(comparator).mismatch(expected, base, buffer, 0, readLength)
            }
            if (bad >= 0) {
                failure = VerifyResult(false, start + minOf(bad, count), start + bad)
                false
            } else {
                cancellationToken.throwIfCancelled()
                onProgress(Progress(start + count, imageSize, Progress.Phase.Verifying))
                true
            }
        }
        cancellationToken.throwIfCancelled()
        if (checked == 0L) throw IOException("Image contains no data")
        return failure ?: VerifyResult(true, checked)
    }

    private fun verifyPages(
        target: ReadbackTarget, pass: ImagePass, image: InputStream, size: Long, ahead: Boolean,
        token: CancellationToken, progress: (Progress) -> Unit,
    ): VerifyResult {
        val window = target.comparisonLimitBytes
        require(window == 3 * pass.size && pass.size % target.blockSize == 0)
        target.seek(0)
        return pass.withPages(image, size, token, ahead) { read ->
            var start = 0L
            while (start < size) {
                val count = minOf(size - start, window.toLong()).toInt()
                val length = count.roundUpToBlock(target.blockSize)
                if (length > target.sizeBytes - start) throw IOException("Image exceeds USB capacity")
                var supplied = 0
                var active = true
                fun page(): ByteArray {
                    check(active && supplied < count) { "Extra source page" }
                    token.throwIfCancelled()
                    val value = read() ?: throw IOException("Unexpected end of verification source")
                    check(value.start == start + supplied && value.count == minOf(count - supplied, pass.size))
                    supplied += value.count
                    if (supplied == count && length != count) {
                        val from = pass.startAt(value.data) + value.count
                        value.data.fill(0, from, from + length - count)
                    }
                    return value.data
                }
                val bad = try {
                    val first = page()
                    if (length <= pass.size) target.compare(first, pass.startAt(first), length)
                    else if (pass.hasViews) target.compareSlices(ReadbackPage(first, pass.startAt(first)), length) {
                        val data = page()
                        ReadbackPage(data, pass.startAt(data))
                    } else target.comparePages(first, length, ::page)
                } finally {
                    active = false
                }
                if (bad !in -1 until length || (supplied < count && (bad < 0 || bad >= supplied))) {
                    throw IOException("Invalid paged verification result")
                }
                if (bad >= 0) return@withPages VerifyResult(false, start + minOf(bad, count), start + bad)
                start += count
                token.throwIfCancelled()
                progress(Progress(start, size, Progress.Phase.Verifying))
            }
            token.throwIfCancelled()
            VerifyResult(true, start)
        }
    }

    private fun Int.roundUpToBlock(blockSize: Int): Int =
        if (this % blockSize == 0) this else this + (blockSize - (this % blockSize))
}
