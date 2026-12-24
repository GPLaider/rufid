package io.github.rufid.usb

import io.github.gplaider.libusboid.ReadbackPage
import io.github.rufid.core.ReadbackTarget
import io.github.rufid.core.SeekableBlockDevice
import io.github.rufid.core.BlockDeviceVerifier
import io.github.gplaider.libusboid.ScsiBlockDevice
import java.nio.ByteBuffer

class UsbScsiBlockDevice(private val disk: ScsiBlockDevice, val peak: Int = 0) :
    SeekableBlockDevice, ScsiPassthrough {
    override val blockSize get() = disk.blockSize
    override val sizeBytes get() = disk.sizeBytes
    val extendedReadback get() = disk.comparisonLimitBytes >= 8388608
    val verifiedWriteLimit get() = disk.verifiedWriteLimitBytes
    val outLimit get() = disk.streamOutBytes
    val inLimit get() = disk.streamInBytes
    val inspectedSourceBytes get() = disk.inspectedSourceBytes
    val confirmedSourceLba get() = disk.confirmedSourceLba

    /** Set once the cache-sync preflight succeeded on this handle. */
    private var cacheSyncVerified = false

    /**
     * Verified writes synchronize after overwriting data, so a drive that
     * rejects SYNCHRONIZE CACHE must fail before the first byte changes.
     * libusboid throws CacheSyncUnsupportedException without writing.
     */
    private fun ensureCacheSync() {
        if (cacheSyncVerified) return
        disk.requireCacheSyncSupported()
        cacheSyncVerified = true
    }

    fun sourceObservation(): String {
        if (peak != 4194304) return ""
        val lba = confirmedSourceLba
        return when {
            lba != null -> "\nLocal scan $inspectedSourceBytes B · checked LBA $lba"
            inspectedSourceBytes > 0L -> "\nLocal scan $inspectedSourceBytes B · no extra sector confirmed"
            else -> "\nNo local scan"
        }
    }
    override fun seek(byteOffset: Long) = disk.seek(byteOffset)
    override fun read(buffer: ByteArray, offset: Int, length: Int) = disk.read(buffer, offset, length)
    override fun write(buffer: ByteArray, offset: Int, length: Int) = disk.write(buffer, offset, length)
    override fun flush() = disk.flush()
    override fun close() = disk.close()
    override fun execute(commandBlock: ByteArray, data: ByteArray?, dataLength: Int, dataIn: Boolean): ScsiTransferResult {
        val r = disk.execute(commandBlock, data, dataLength, dataIn)
        return ScsiTransferResult(r.cswStatus, r.residue, r.bytesTransferred, r.senseBytes)
    }

    /** Read-only standalone verification. Ordinary reads retain their conservative defaults. */
    fun rawVerifier(): BlockDeviceVerifier = if (peak == 0) BlockDeviceVerifier(this)
        else BlockDeviceVerifier(rawTarget(), 2097152)

    @JvmOverloads
    fun rawTarget(plannedBytes: Long = 0L): SeekableBlockDevice {
        if (peak == 0) disk.enableAdaptiveReadback()
        if (peak == 4194304) disk.enableImageAddressChecks(plannedBytes)
        else disk.enableHighLbaChecks(plannedBytes)
        return object : ReadbackTarget, SeekableBlockDevice by this {
            override fun observeLocalImage(
                channel: java.nio.channels.FileChannel, length: Long, checkActive: () -> Unit,
            ): java.io.Closeable? = if (peak == 4194304) {
                disk.observeLocalImage(channel, length, checkActive)
            } else null
            override val verifiedWriteLimitBytes: Int get() = disk.verifiedWriteLimitBytes
            override val comparisonLimitBytes: Int get() = disk.comparisonLimitBytes
            override val pagedReadback: Boolean
                get() = disk.comparisonLimitBytes == 25165824
            override val pageAllocator: ((Int) -> ByteBuffer)?
                get() = if (disk.supportsDirectVerifiedWrites) { bytes ->
                    ByteBuffer.allocateDirect(bytes).also {
                        check(it.isDirect && it.hasArray()) { "Direct image buffers unavailable" }
                    }
                } else null
            override fun writePage(page: ByteBuffer, length: Int) {
                ensureCacheSync()
                disk.writeVerifiedDirectBatch(position / blockSize, page, length)
                position += length
                disk.seek(position)
            }
            private var position = 0L
            override fun compareSlices(first: ReadbackPage, length: Int, next: () -> ReadbackPage): Int =
                disk.compareVerifiedSlices(position / blockSize, length, first, next).also {
                    position += length
                    disk.seek(position)
                }
            override fun comparePages(first: ByteArray, length: Int, next: () -> ByteArray): Int =
                disk.compareVerifiedPages(position / blockSize, length, first, next).also {
                    position += length
                    disk.seek(position)
                }
            // Every successful write already includes a checked sync and byte comparison.
            override fun flush() = Unit
            override fun seek(byteOffset: Long) {
                disk.seek(byteOffset)
                position = byteOffset
            }
            override fun write(buffer: ByteArray, offset: Int, length: Int) {
                ensureCacheSync()
                disk.writeVerifiedBatch(position / blockSize, buffer, offset, length)
                position += length
                disk.seek(position)
            }
            override fun compare(expected: ByteArray, offset: Int, length: Int): Int =
                disk.compareVerifiedBatch(position / blockSize, expected, offset, length).also {
                    position += length
                    disk.seek(position)
                }
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
                disk.readForVerification(position / blockSize, buffer, offset, length).also {
                    position += it
                    disk.seek(position)
                }
        }
    }
}
