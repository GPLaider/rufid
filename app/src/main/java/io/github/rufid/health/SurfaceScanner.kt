package io.github.rufid.health

import io.github.rufid.core.CancellationToken
import io.github.rufid.core.Progress
import io.github.rufid.core.SeekableBlockDevice
import io.github.rufid.usb.Scsi
import io.github.rufid.usb.ScsiPassthrough

data class LatencyBucket(
    val startLba: Long,
    val sectorCount: Int,
    val latencyMillis: Long,
    val hadError: Boolean,
)

data class DiscoveredBadSector(
    val lba: Long,
    val readableOnRetry: Boolean,
    val detail: String,
)

data class SurfaceScanReport(
    val startLba: Long,
    val endLbaExclusive: Long,
    val scannedSectors: Long,
    val usedScsiVerify: Boolean,
    val stoppedForTemperature: Boolean,
    val peakTemperatureCelsius: Int?,
    val latencyBuckets: List<LatencyBucket>,
    val badSectors: List<DiscoveredBadSector>,
) {
    val averageLatencyMs: Long
        get() = if (latencyBuckets.isEmpty()) 0L else latencyBuckets.sumOf { it.latencyMillis } / latencyBuckets.size
    val maxLatencyMs: Long
        get() = latencyBuckets.maxOfOrNull { it.latencyMillis } ?: 0L
}

/**
 * Strictly read-only surface scanner and per-1 MiB latency mapper.
 * Uses SCSI VERIFY(10/16) when supported by the USB bridge (so bulk payload
 * bytes do not cross USB), falling back automatically to block READ.
 */
class SurfaceScanner(
    private val blockDevice: SeekableBlockDevice,
    private val passthrough: ScsiPassthrough? = blockDevice as? ScsiPassthrough,
    private val temperatureProvider: (() -> Int?)? = null,
    private val maxTemperatureCelsius: Int = 60,
) {
    fun scan(
        startLba: Long = 0L,
        endLbaExclusive: Long = blockDevice.sizeBytes / blockDevice.blockSize.toLong(),
        bucketBytes: Int = 1024 * 1024,
        cancellationToken: CancellationToken = CancellationToken.None,
        onProgress: (Progress) -> Unit = {},
    ): SurfaceScanReport {
        val blockSize = blockDevice.blockSize
        val totalDiskSectors = blockDevice.sizeBytes / blockSize.toLong()
        val clampedStart = startLba.coerceIn(0L, totalDiskSectors)
        val clampedEnd = endLbaExclusive.coerceIn(clampedStart, totalDiskSectors)
        val totalToScan = clampedEnd - clampedStart
        val bucketSectors = maxOf(1, bucketBytes / blockSize)

        var useVerify = passthrough != null && probeVerifySupport(clampedStart)
        val readBuf = ByteArray(bucketSectors * blockSize)
        val singleSectorBuf = ByteArray(blockSize)
        val buckets = mutableListOf<LatencyBucket>()
        val badSectors = mutableListOf<DiscoveredBadSector>()

        var cursor = clampedStart
        var stoppedTemp = false
        var peakTemp: Int? = null
        var chunksSinceTempCheck = 0

        while (cursor < clampedEnd) {
            cancellationToken.throwIfCancelled()

            if (temperatureProvider != null && chunksSinceTempCheck % 32 == 0) {
                val temp = runCatching { temperatureProvider?.invoke() }.getOrNull()
                if (temp != null) {
                    peakTemp = maxOf(peakTemp ?: temp, temp)
                    if (temp >= maxTemperatureCelsius) {
                        stoppedTemp = true
                        break
                    }
                }
            }
            chunksSinceTempCheck++

            val count = minOf(bucketSectors.toLong(), clampedEnd - cursor).toInt()
            val t0 = System.nanoTime()
            val chunkOk = if (useVerify && passthrough != null) {
                val res = runVerify(passthrough, cursor, count)
                if (!res && cursor == clampedStart) {
                    useVerify = false
                    readChunkSafely(cursor, count, readBuf)
                } else {
                    res
                }
            } else {
                readChunkSafely(cursor, count, readBuf)
            }
            val elapsedMs = (System.nanoTime() - t0) / 1_000_000L

            buckets += LatencyBucket(
                startLba = cursor,
                sectorCount = count,
                latencyMillis = elapsedMs,
                hadError = !chunkOk,
            )

            if (!chunkOk) {
                // Pinpoint failing sectors within this chunk via single-sector reads.
                var foundInChunk = 0
                for (i in 0 until count) {
                    cancellationToken.throwIfCancelled()
                    val sectorLba = cursor + i
                    val firstTry = readChunkSafely(sectorLba, 1, singleSectorBuf)
                    if (!firstTry) {
                        val retryOk = readChunkSafely(sectorLba, 1, singleSectorBuf)
                        foundInChunk++
                        badSectors += DiscoveredBadSector(
                            lba = sectorLba,
                            readableOnRetry = retryOk,
                            detail = if (retryOk) {
                                "Failed initial scan, readable on retry"
                            } else {
                                "Unreadable on scan and retry"
                            },
                        )
                    }
                }
                if (foundInChunk == 0) {
                    badSectors += DiscoveredBadSector(
                        lba = cursor,
                        readableOnRetry = true,
                        detail = "Chunk failed initial scan, all sectors readable on single-sector retry",
                    )
                }
            }

            cursor += count
            onProgress(Progress(cursor - clampedStart, totalToScan.coerceAtLeast(1L), Progress.Phase.Verifying))
        }

        onProgress(Progress(cursor - clampedStart, totalToScan.coerceAtLeast(1L), Progress.Phase.Finished))
        return SurfaceScanReport(
            startLba = clampedStart,
            endLbaExclusive = cursor,
            scannedSectors = cursor - clampedStart,
            usedScsiVerify = useVerify,
            stoppedForTemperature = stoppedTemp,
            peakTemperatureCelsius = peakTemp,
            latencyBuckets = buckets,
            badSectors = badSectors,
        )
    }

    private fun probeVerifySupport(lba: Long): Boolean {
        val pt = passthrough ?: return false
        return runVerify(pt, lba, 1)
    }

    private fun runVerify(pt: ScsiPassthrough, lba: Long, blocks: Int): Boolean {
        val cdb = if (lba > 0xffff_ffffL || blocks > 0xffff) {
            Scsi.verify16(lba, blocks)
        } else {
            Scsi.verify10(lba.toInt(), blocks)
        }
        return runCatching { pt.execute(cdb, null, 0, dataIn = false).passed }.getOrDefault(false)
    }

    private fun readChunkSafely(lba: Long, blocks: Int, buf: ByteArray): Boolean =
        runCatching {
            blockDevice.seek(lba * blockDevice.blockSize.toLong())
            val read = blockDevice.read(buf, 0, blocks * blockDevice.blockSize)
            read == blocks * blockDevice.blockSize
        }.getOrDefault(false)
}
