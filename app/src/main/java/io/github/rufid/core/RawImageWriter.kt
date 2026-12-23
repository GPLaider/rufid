package io.github.rufid.core

import java.io.IOException
import java.io.InputStream
import java.io.FileInputStream

/**
 * A channel can implement a positional read by temporarily changing a native
 * offset. Use the same lock as the selector for each sequential read, never
 * for an entire USB transaction or while waiting for the read-ahead thread.
 */
internal class LocalImageInput(input: FileInputStream) : java.io.FilterInputStream(input) {
    private val lock = input.channel
    override fun read(): Int = synchronized(lock) { super.read() }
    override fun read(b: ByteArray, off: Int, len: Int): Int =
        synchronized(lock) { super.read(b, off, len) }
    override fun skip(n: Long): Long = synchronized(lock) { super.skip(n) }
}

class RawImageWriter @JvmOverloads constructor(
    private val blockDevice: SeekableBlockDevice,
    bufferSize: Int = 1024 * 1024,
    private val readAheadFiles: Boolean = true,
    /** Optional explicit approval of a known local, regular, whole-file descriptor. */
    private val localFile: ((FileInputStream) -> Boolean)? = null,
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
        require(blockDevice !is ReadbackTarget ||
            (alignedBufferSize <= 2097152 && blockDevice.pageAllocator == null)) {
            "Large verified writes require writeAndVerify with a second source pass"
        }
        return writePass(ImagePass(alignedBufferSize), image, imageSize, false, cancellationToken, onProgress)
    }

    private fun writePass(
        pass: ImagePass, image: InputStream, imageSize: Long, ahead: Boolean,
        cancellationToken: CancellationToken, onProgress: (Progress) -> Unit,
    ): Long {
        require(imageSize >= 0L)
        val block = blockDevice.blockSize
        val capacity = blockDevice.sizeBytes - blockDevice.sizeBytes % block
        if (imageSize > capacity) throw IOException("Image exceeds USB capacity")

        blockDevice.seek(0)
        val written = pass.consume(image, imageSize, cancellationToken, ahead) { buffer, count, start ->
            val padding = (block - count % block) % block
            val length = count + padding
            if (length > capacity - start) throw IOException("Write would exceed target device capacity")
            val page = pass.view(buffer)
            val base = page?.arrayOffset() ?: 0
            if (padding != 0) buffer.fill(0, base + count, base + length)
            cancellationToken.throwIfCancelled()
            if (page == null) blockDevice.write(buffer, 0, length)
            else (blockDevice as ReadbackTarget).writePage(page, length)
            cancellationToken.throwIfCancelled()
            onProgress(Progress(start + count, imageSize, Progress.Phase.Writing))
            true
        }
        if (written == 0L) throw IOException("Image contains no data")
        cancellationToken.throwIfCancelled()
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
        return withDecodedImage(rawInput, rawLength, cancellationToken) { stream, size ->
            writeCounting(stream, size, cancellationToken, onProgress)
        }
    }

    fun writeAndVerify(
        openStream: () -> InputStream,
        rawLength: Long,
        autoVerify: Boolean,
        cancellationToken: CancellationToken = CancellationToken.None,
        onProgress: (Progress) -> Unit,
    ): VerifyResult? {
        val large = alignedBufferSize > 2097152 && blockDevice is ReadbackTarget
        if (large) {
            require(alignedBufferSize == 4194304 || alignedBufferSize == 8388608)
            require(blockDevice.verifiedWriteLimitBytes >= alignedBufferSize) {
                "This handle did not opt in to large verified writes"
            }
            require(autoVerify) { "Large verified writes require the second pass" }
            require(rawLength >= 8388608L) { "Choose RAW with a known size of at least 8 MiB" }
        }
        val allocator = (blockDevice as? ReadbackTarget)?.pageAllocator
        if (allocator != null) {
            require(large && alignedBufferSize == 8388608 && rawLength >= 25165824L) {
                "Direct mode requires known uncompressed RAW of at least 24 MiB and 8 MiB batches"
            }
        }
        val pass = ImagePass(alignedBufferSize, pageAllocator = allocator)
        val standard = alignedBufferSize.coerceIn(1048576, 2097152)
        var reserved: ImagePass? = null
        var reservedAhead = false
        val writtenBytes = openStream().use { input ->
            val ahead = readAheadFiles && input.supportsReadAhead()
            val binding = if (large && alignedBufferSize == 8388608 && rawLength >= 25165824L &&
                input is FileInputStream && localFile?.invoke(input) == true
            ) {
                blockDevice.observeLocalImage(
                    input.channel, rawLength, cancellationToken::throwIfCancelled,
                )
            } else null
            binding.use {
                val stable = if (binding != null) LocalImageInput(input as FileInputStream) else input
                withDecodedImage(stable, rawLength, cancellationToken) { stream, size ->
                    if (large && size != rawLength) {
                        throw IOException("Large verified writes require uncompressed RAW. Choose another mode for gzip.")
                    }
                    if (autoVerify) {
                        // Reserve the long-pass working set before modifying storage.
                        // A failed allocation must not strand an unverified write.
                        val wanted = blockDevice.verificationWindow(standard, size)
                        if (large && wanted < alignedBufferSize) throw IOException("Unsupported readback window")
                        if (wanted > standard) {
                            cancellationToken.throwIfCancelled()
                            // A same-sized write pass has already reserved the primary buffer.
                            // Its reader is drained before the independent stream is opened.
                            val paged = pass.size == 8388608 && wanted == 3 * pass.size &&
                                (blockDevice as? ReadbackTarget)?.pagedReadback == true
                            reserved = if (paged || pass.size == wanted) pass else ImagePass(wanted, reserveSpare = ahead)
                            reservedAhead = ahead
                        }
                    }
                    writePass(pass, stream, size, ahead, cancellationToken, onProgress)
                }
            }
        }
        if (!autoVerify) return null
        cancellationToken.throwIfCancelled()
        return openStream().use { input ->
            val ahead = readAheadFiles && input.supportsReadAhead()
            withDecodedImage(input, rawLength, cancellationToken) { stream, size ->
                if (large && size != writtenBytes) throw IOException("Source format or size changed before verification")
                val longPass = reserved?.takeIf { size == writtenBytes }
                val verifyPass = longPass ?: if (standard == pass.size) pass else ImagePass(standard)
                val allowAhead = ahead && (longPass == null || reservedAhead)
                BlockDeviceVerifier(blockDevice, verifyPass.size).verifyPass(
                    verifyPass, stream, writtenBytes, allowAhead, cancellationToken, onProgress,
                )
            }
        }
    }

    companion object {
        fun isGzipHeader(header: ByteArray): Boolean =
            header.size >= 2 &&
                (header[0].toInt() and 0xff) == 0x1f &&
                (header[1].toInt() and 0xff) == 0x8b
    }
}
