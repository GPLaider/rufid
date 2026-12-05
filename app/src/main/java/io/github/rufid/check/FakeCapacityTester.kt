package io.github.rufid.check

import io.github.rufid.core.CancellationToken
import io.github.rufid.core.Progress
import io.github.rufid.core.SeekableBlockDevice
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32

enum class FakeCapacityVerdict {
    Genuine,
    CounterfeitWraparound,
    CorruptedOrUnwritable,
}

data class FakeCapacityReport(
    val reportedSizeBytes: Long,
    val verifiedUsableBytes: Long,
    val verdict: FakeCapacityVerdict,
    val firstFailureOffsetBytes: Long?,
    val aliasedToOffsetBytes: Long?,
    val detail: String,
) {
    val isGenuine: Boolean
        get() = verdict == FakeCapacityVerdict.Genuine
}

/**
 * Destructive `F3` / `H2testw`-style counterfeit capacity detector.
 *
 * Each written 512-byte sector embeds a magic tag, per-run nonce, its exact
 * logical LBA, deterministic SplitMix64 body, and CRC32. Reading sectors back
 * after a flush distinguishes:
 * - Genuine media (every sector returns its exact LBA & CRC32)
 * - Counterfeit wraparound media (later writes overwrite earlier LBAs, so
 *   earlier sectors return a higher LBA than requested)
 * - Silent drop / bit-rot / dead flash past true capacity (CRC32 mismatch or
 *   all-zero/all-FF return)
 */
class FakeCapacityTester(
    private val blockDevice: SeekableBlockDevice,
    private val runNonce: Long = System.nanoTime() xor 0x5255464944L,
) {
    /**
     * Fast destructive probe: tests power-of-two boundaries and sampled points
     * across the drive, then binary-searches the exact usable byte boundary if
     * wraparound or corruption is detected.
     */
    fun quickProbe(
        cancellationToken: CancellationToken = CancellationToken.None,
        onProgress: (Progress) -> Unit = {},
    ): FakeCapacityReport {
        val blockSize = blockDevice.blockSize
        val totalSectors = blockDevice.sizeBytes / blockSize.toLong()
        require(totalSectors >= 16L) { "Device too small for capacity verification." }

        val probeLbas = buildQuickProbeLbas(totalSectors, blockSize)
        val totalSteps = (probeLbas.size * 2).toLong()
        var step = 0L

        // Phase 1: write unique tagged sector at every probe LBA in ascending order.
        for (lba in probeLbas) {
            cancellationToken.throwIfCancelled()
            val sector = buildTaggedSector(lba, blockSize)
            blockDevice.seek(lba * blockSize.toLong())
            blockDevice.write(sector, 0, blockSize)
            step++
            onProgress(Progress(step, totalSteps, Progress.Phase.Writing))
        }
        blockDevice.flush()

        // Phase 2: read back and check for wraparound or corruption.
        var lastGoodLba = -1L
        var firstBadLba: Long? = null
        var aliasedLba: Long? = null
        var sawWraparound = false

        val readBuf = ByteArray(blockSize)
        for (lba in probeLbas) {
            cancellationToken.throwIfCancelled()
            blockDevice.seek(lba * blockSize.toLong())
            blockDevice.read(readBuf, 0, blockSize)
            step++
            onProgress(Progress(step, totalSteps, Progress.Phase.Verifying))

            val check = verifyTaggedSector(readBuf, expectedLba = lba)
            when (check) {
                is SectorCheck.Valid -> {
                    if (firstBadLba == null) lastGoodLba = lba
                }
                is SectorCheck.Aliased -> {
                    sawWraparound = true
                    if (firstBadLba == null) {
                        firstBadLba = lba
                        aliasedLba = check.actualLba
                    }
                }
                SectorCheck.Corrupt -> {
                    if (firstBadLba == null) {
                        firstBadLba = lba
                    }
                }
            }
        }

        if (firstBadLba == null) {
            onProgress(Progress(totalSteps, totalSteps, Progress.Phase.Finished))
            return FakeCapacityReport(
                reportedSizeBytes = blockDevice.sizeBytes,
                verifiedUsableBytes = blockDevice.sizeBytes,
                verdict = FakeCapacityVerdict.Genuine,
                firstFailureOffsetBytes = null,
                aliasedToOffsetBytes = null,
                detail = "Quick probe verified ${probeLbas.size} boundary sectors cleanly.",
            )
        }

        // If wraparound overwrote LBA 0 with a higher LBA, determine real wrap modulus
        // via binary search using LBA 0 as canary.
        val usableSectors = if (sawWraparound && firstBadLba == 0L && aliasedLba != null) {
            binarySearchWrapBoundary(totalSectors, blockSize, cancellationToken)
        } else if (lastGoodLba >= 0L) {
            binarySearchWritableBoundary(lastGoodLba, firstBadLba, blockSize, cancellationToken)
        } else {
            0L
        }

        val usableBytes = usableSectors * blockSize.toLong()
        val verdict = if (sawWraparound) {
            FakeCapacityVerdict.CounterfeitWraparound
        } else {
            FakeCapacityVerdict.CorruptedOrUnwritable
        }
        onProgress(Progress(totalSteps, totalSteps, Progress.Phase.Finished))
        return FakeCapacityReport(
            reportedSizeBytes = blockDevice.sizeBytes,
            verifiedUsableBytes = usableBytes,
            verdict = verdict,
            firstFailureOffsetBytes = firstBadLba * blockSize.toLong(),
            aliasedToOffsetBytes = aliasedLba?.times(blockSize.toLong()),
            detail = if (sawWraparound) {
                "Counterfeit wraparound detected: LBA $firstBadLba was overwritten by LBA $aliasedLba. Estimated real usable capacity: $usableBytes bytes."
            } else {
                "Data verification failed at LBA $firstBadLba. Estimated usable capacity: $usableBytes bytes."
            },
        )
    }

    /**
     * Full sequential write + read-back verification across the entire device.
     */
    fun fullTest(
        chunkSectors: Int = 2048,
        cancellationToken: CancellationToken = CancellationToken.None,
        onProgress: (Progress) -> Unit = {},
    ): FakeCapacityReport {
        val blockSize = blockDevice.blockSize
        val totalSectors = blockDevice.sizeBytes / blockSize.toLong()
        require(totalSectors > 0L)
        val safeChunkSectors = chunkSectors.coerceAtLeast(1)
        val chunkBuf = ByteArray(safeChunkSectors * blockSize)
        val totalSteps = totalSectors * 2L
        var done = 0L

        // Write pass
        var lba = 0L
        while (lba < totalSectors) {
            cancellationToken.throwIfCancelled()
            val n = minOf(safeChunkSectors.toLong(), totalSectors - lba).toInt()
            for (i in 0 until n) {
                fillTaggedSector(chunkBuf, i * blockSize, lba + i, blockSize)
            }
            blockDevice.seek(lba * blockSize.toLong())
            blockDevice.write(chunkBuf, 0, n * blockSize)
            lba += n
            done += n
            onProgress(Progress(done, totalSteps, Progress.Phase.Writing))
        }
        blockDevice.flush()

        // Verify pass
        lba = 0L
        var firstBadLba: Long? = null
        var aliasedLba: Long? = null
        var sawWraparound = false

        while (lba < totalSectors) {
            cancellationToken.throwIfCancelled()
            val n = minOf(safeChunkSectors.toLong(), totalSectors - lba).toInt()
            blockDevice.seek(lba * blockSize.toLong())
            blockDevice.read(chunkBuf, 0, n * blockSize)
            for (i in 0 until n) {
                val expectedLba = lba + i
                val slice = chunkBuf.copyOfRange(i * blockSize, (i + 1) * blockSize)
                when (val res = verifyTaggedSector(slice, expectedLba)) {
                    is SectorCheck.Valid -> Unit
                    is SectorCheck.Aliased -> {
                        sawWraparound = true
                        if (firstBadLba == null) {
                            firstBadLba = expectedLba
                            aliasedLba = res.actualLba
                        }
                    }
                    SectorCheck.Corrupt -> {
                        if (firstBadLba == null) firstBadLba = expectedLba
                    }
                }
            }
            lba += n
            done += n
            onProgress(Progress(done, totalSteps, Progress.Phase.Verifying))
            if (firstBadLba != null && sawWraparound) break
        }

        onProgress(Progress(totalSteps, totalSteps, Progress.Phase.Finished))
        if (firstBadLba == null) {
            return FakeCapacityReport(
                reportedSizeBytes = blockDevice.sizeBytes,
                verifiedUsableBytes = blockDevice.sizeBytes,
                verdict = FakeCapacityVerdict.Genuine,
                firstFailureOffsetBytes = null,
                aliasedToOffsetBytes = null,
                detail = "Full sequential test passed for all $totalSectors sectors.",
            )
        }

        val usableSectors = if (sawWraparound && firstBadLba == 0L) {
            binarySearchWrapBoundary(totalSectors, blockSize, cancellationToken)
        } else {
            firstBadLba
        }
        return FakeCapacityReport(
            reportedSizeBytes = blockDevice.sizeBytes,
            verifiedUsableBytes = usableSectors * blockSize.toLong(),
            verdict = if (sawWraparound) FakeCapacityVerdict.CounterfeitWraparound else FakeCapacityVerdict.CorruptedOrUnwritable,
            firstFailureOffsetBytes = firstBadLba * blockSize.toLong(),
            aliasedToOffsetBytes = aliasedLba?.times(blockSize.toLong()),
            detail = if (sawWraparound) {
                "Full test detected counterfeit wraparound (LBA $firstBadLba aliased by LBA $aliasedLba). Usable bytes: ${usableSectors * blockSize}."
            } else {
                "Full test detected corruption at LBA $firstBadLba. Usable bytes: ${usableSectors * blockSize}."
            },
        )
    }

    private fun binarySearchWrapBoundary(
        totalSectors: Long,
        blockSize: Int,
        cancellationToken: CancellationToken,
    ): Long {
        // Test whether writing to LBA mid overwrites LBA 0 (wraparound) or fails readback.
        var lo = 1L
        var hi = totalSectors - 1L
        val readBuf = ByteArray(blockSize)
        var bestGood = 0L

        while (lo <= hi) {
            cancellationToken.throwIfCancelled()
            val mid = lo + (hi - lo) / 2L
            val canary = buildTaggedSector(0L, blockSize, salt = mid)
            val probe = buildTaggedSector(mid, blockSize, salt = mid)
            blockDevice.seek(0L)
            blockDevice.write(canary, 0, blockSize)
            blockDevice.seek(mid * blockSize.toLong())
            blockDevice.write(probe, 0, blockSize)
            blockDevice.flush()

            blockDevice.seek(0L)
            blockDevice.read(readBuf, 0, blockSize)
            val canaryOk = verifyTaggedSector(readBuf, 0L, salt = mid) is SectorCheck.Valid

            blockDevice.seek(mid * blockSize.toLong())
            blockDevice.read(readBuf, 0, blockSize)
            val probeOk = verifyTaggedSector(readBuf, mid, salt = mid) is SectorCheck.Valid

            if (canaryOk && probeOk) {
                bestGood = mid + 1L
                lo = mid + 1L
            } else {
                hi = mid - 1L
            }
        }
        return bestGood
    }

    private fun binarySearchWritableBoundary(
        lastGoodLba: Long,
        firstBadLba: Long,
        blockSize: Int,
        cancellationToken: CancellationToken,
    ): Long {
        var lo = lastGoodLba
        var hi = firstBadLba - 1L
        val readBuf = ByteArray(blockSize)
        var bestGood = lastGoodLba + 1L

        while (lo <= hi) {
            cancellationToken.throwIfCancelled()
            val mid = lo + (hi - lo) / 2L
            val probe = buildTaggedSector(mid, blockSize, salt = mid xor 0x33L)
            blockDevice.seek(mid * blockSize.toLong())
            blockDevice.write(probe, 0, blockSize)
            blockDevice.flush()

            blockDevice.seek(mid * blockSize.toLong())
            blockDevice.read(readBuf, 0, blockSize)
            if (verifyTaggedSector(readBuf, mid, salt = mid xor 0x33L) is SectorCheck.Valid) {
                bestGood = mid + 1L
                lo = mid + 1L
            } else {
                hi = mid - 1L
            }
        }
        return bestGood
    }

    private fun buildQuickProbeLbas(totalSectors: Long, blockSize: Int): List<Long> {
        val set = sortedSetOf<Long>()
        set += 0L
        set += 1L
        set += totalSectors - 1L

        // Power-of-two boundaries starting at 1 MiB
        var bytes = 1024L * 1024L
        while (bytes < blockDevice.sizeBytes) {
            val lba = bytes / blockSize.toLong()
            if (lba in 1L until totalSectors) {
                set += lba
                if (lba - 1L > 0L) set += lba - 1L
            }
            if (bytes > Long.MAX_VALUE / 2L) break
            bytes *= 2L
        }

        // Evenly spaced checkpoints across total capacity
        val samples = 64
        for (i in 1 until samples) {
            val lba = (totalSectors * i.toLong()) / samples.toLong()
            if (lba in 1L until totalSectors) set += lba
        }
        return set.toList()
    }

    private sealed class SectorCheck {
        data object Valid : SectorCheck()
        data class Aliased(val actualLba: Long) : SectorCheck()
        data object Corrupt : SectorCheck()
    }

    private fun buildTaggedSector(lba: Long, blockSize: Int, salt: Long = 0L): ByteArray {
        val buf = ByteArray(blockSize)
        fillTaggedSector(buf, 0, lba, blockSize, salt)
        return buf
    }

    private fun fillTaggedSector(dst: ByteArray, offset: Int, lba: Long, blockSize: Int, salt: Long = 0L) {
        val bb = ByteBuffer.wrap(dst, offset, blockSize).order(ByteOrder.LITTLE_ENDIAN)
        bb.putLong(MAGIC)
        bb.putLong(runNonce xor salt)
        bb.putLong(lba)
        var state = (runNonce xor salt) + lba * -7046029254386353131L
        val payloadEnd = offset + blockSize - 4
        while (bb.position() + 8 <= payloadEnd) {
            state = splitMix64(state)
            bb.putLong(state)
        }
        while (bb.position() < payloadEnd) {
            bb.put(0)
        }
        val crc = CRC32()
        crc.update(dst, offset, blockSize - 4)
        bb.putInt(crc.value.toInt())
    }

    private fun verifyTaggedSector(sector: ByteArray, expectedLba: Long, salt: Long = 0L): SectorCheck {
        val payloadEnd = sector.size - 4
        val bb = ByteBuffer.wrap(sector).order(ByteOrder.LITTLE_ENDIAN)
        val magic = bb.long
        val nonce = bb.long
        val actualLba = bb.long
        if (magic != MAGIC || nonce != (runNonce xor salt)) return SectorCheck.Corrupt

        val expectedCrc = CRC32().apply { update(sector, 0, payloadEnd) }.value.toInt()
        val storedCrc = ByteBuffer.wrap(sector, payloadEnd, 4).order(ByteOrder.LITTLE_ENDIAN).int
        if (storedCrc != expectedCrc) return SectorCheck.Corrupt

        return if (actualLba == expectedLba) {
            SectorCheck.Valid
        } else {
            SectorCheck.Aliased(actualLba)
        }
    }

    private fun splitMix64(seed: Long): Long {
        var z = seed + -7046029254386353131L
        z = (z xor (z ushr 30)) * -4658895280553007687L
        z = (z xor (z ushr 27)) * -7723592293110705685L
        return z xor (z ushr 31)
    }

    private companion object {
        const val MAGIC = 0x525546494443484BL // "RUFIDCHK"
    }
}
