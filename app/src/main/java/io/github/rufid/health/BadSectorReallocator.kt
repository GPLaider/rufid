package io.github.rufid.health

import io.github.rufid.core.CancellationToken
import io.github.rufid.core.Progress
import io.github.rufid.core.SeekableBlockDevice
import java.io.IOException
import kotlin.math.abs

data class SmartErrorSnapshot(
    val reallocatedSectors: Long,
    val pendingSectors: Long,
    val uncorrectableSectors: Long,
)

/**
 * Confirmation challenge matching SectorForge's explicit safety gate:
 * displays target drive identity, size, sector count, backup/power warning,
 * and requires the user to type the generated confirmation code.
 */
data class BadSectorWriteChallenge(
    val driveModel: String,
    val driveSizeBytes: Long,
    val targetLbas: List<Long>,
    val allowZeroUnreadable: Boolean,
    val confirmationCode: String,
) {
    fun isConfirmedBy(typedInput: String): Boolean =
        typedInput.trim() == confirmationCode

    fun promptMessage(): String = buildString {
        appendLine("Drive: $driveModel ($driveSizeBytes bytes)")
        appendLine("Target sectors: ${targetLbas.size} (discovered from scan/self-test log)")
        appendLine("Zero unreadable sectors: ${if (allowZeroUnreadable) "YES (DESTRUCTIVE on unreadable sectors)" else "NO (readable retried sectors only)"}")
        appendLine()
        appendLine("WARNING: Writing back a sector asks drive firmware to test and possibly reallocate it. It does NOT make a failing drive safe and cannot recover unreadable data. Confirm you have a backup and steady external power.")
        appendLine()
        append("Type $confirmationCode to proceed.")
    }
}

data class BadSectorReallocationResult(
    val attemptedSectors: Int,
    val rewrittenReadableSectors: Int,
    val zeroedUnreadableSectors: Int,
    val skippedUnreadableSectors: Int,
    val failedSectors: Int,
    val smartBefore: SmartErrorSnapshot?,
    val smartAfter: SmartErrorSnapshot?,
)

/**
 * Guarded bad-sector write-back utility matching ByteHaven SectorForge's exact
 * safety contract:
 * - Refuses writes on SSDs or NVMe drives.
 * - Operates ONLY on LBAs discovered by a Surface Scan or SMART Self-Test Log.
 * - Writes back a retried-readable sector's own bytes and verifies read-back.
 * - Overwrites an unreadable sector with zeros ONLY when `allowZeroUnreadable`
 *   is explicitly enabled by the user.
 * - Requires an explicit typed numeric confirmation code before touching media.
 */
class BadSectorReallocator(
    private val blockDevice: SeekableBlockDevice,
    private val smartReader: SatSmartReader? = null,
) {
    fun buildChallenge(
        identify: AtaIdentifyInfo,
        discoveredLbas: List<Long>,
        allowZeroUnreadable: Boolean = false,
        isNvme: Boolean = false,
    ): BadSectorWriteChallenge {
        enforceHddOnly(identify, isNvme)
        val unique = discoveredLbas.distinct().sorted()
        require(unique.isNotEmpty()) {
            "No discovered bad sectors from scan or self-test log."
        }
        val codeNum = 1000 + (abs((identify.model.hashCode() xor unique.first().hashCode()) % 9000))
        return BadSectorWriteChallenge(
            driveModel = identify.model,
            driveSizeBytes = blockDevice.sizeBytes,
            targetLbas = unique,
            allowZeroUnreadable = allowZeroUnreadable,
            confirmationCode = codeNum.toString(),
        )
    }

    fun extractDiscoveredLbas(
        scanReport: SurfaceScanReport?,
        smartReport: SatSmartReport?,
    ): List<Long> {
        val set = sortedSetOf<Long>()
        scanReport?.badSectors?.forEach { set += it.lba }
        smartReport?.selfTestLog?.forEach { entry ->
            entry.failingLba?.let { set += it }
        }
        return set.toList()
    }

    fun executeConfirmed(
        identify: AtaIdentifyInfo,
        challenge: BadSectorWriteChallenge,
        typedConfirmation: String,
        isNvme: Boolean = false,
        cancellationToken: CancellationToken = CancellationToken.None,
        onProgress: (Progress) -> Unit = {},
    ): BadSectorReallocationResult {
        enforceHddOnly(identify, isNvme)
        require(challenge.isConfirmedBy(typedConfirmation)) {
            "Confirmation code mismatch. Expected ${challenge.confirmationCode}."
        }
        require(challenge.driveSizeBytes == blockDevice.sizeBytes) {
            "Connected drive size changed since confirmation challenge was created."
        }

        val before = readSmartSnapshot()
        val blockSize = blockDevice.blockSize
        val sectorBuf = ByteArray(blockSize)
        val verifyBuf = ByteArray(blockSize)
        val zeroBuf = ByteArray(blockSize)

        var rewrittenReadable = 0
        var zeroedUnreadable = 0
        var skippedUnreadable = 0
        var failed = 0
        val total = challenge.targetLbas.size.toLong()

        challenge.targetLbas.forEachIndexed { idx, lba ->
            cancellationToken.throwIfCancelled()
            val readable = tryReadWithRetries(lba, sectorBuf, attempts = 3)
            if (readable) {
                val writeOk = runCatching {
                    blockDevice.seek(lba * blockSize.toLong())
                    blockDevice.write(sectorBuf, 0, blockSize)
                    blockDevice.flush()
                    blockDevice.seek(lba * blockSize.toLong())
                    blockDevice.read(verifyBuf, 0, blockSize) == blockSize && verifyBuf.contentEquals(sectorBuf)
                }.getOrDefault(false)
                if (writeOk) rewrittenReadable++ else failed++
            } else if (challenge.allowZeroUnreadable) {
                val zeroOk = runCatching {
                    blockDevice.seek(lba * blockSize.toLong())
                    blockDevice.write(zeroBuf, 0, blockSize)
                    blockDevice.flush()
                    blockDevice.seek(lba * blockSize.toLong())
                    blockDevice.read(verifyBuf, 0, blockSize) == blockSize && verifyBuf.contentEquals(zeroBuf)
                }.getOrDefault(false)
                if (zeroOk) zeroedUnreadable++ else failed++
            } else {
                skippedUnreadable++
            }
            onProgress(Progress(idx + 1L, total, Progress.Phase.Writing))
        }

        val after = readSmartSnapshot()
        onProgress(Progress(total, total, Progress.Phase.Finished))

        return BadSectorReallocationResult(
            attemptedSectors = challenge.targetLbas.size,
            rewrittenReadableSectors = rewrittenReadable,
            zeroedUnreadableSectors = zeroedUnreadable,
            skippedUnreadableSectors = skippedUnreadable,
            failedSectors = failed,
            smartBefore = before,
            smartAfter = after,
        )
    }

    private fun enforceHddOnly(identify: AtaIdentifyInfo, isNvme: Boolean) {
        if (isNvme || identify.mediaKind == DriveMediaKind.Ssd) {
            throw IllegalStateException("Bad-sector write-back is refused on SSD/NVMe drives.")
        }
    }

    private fun tryReadWithRetries(lba: Long, buf: ByteArray, attempts: Int): Boolean {
        repeat(attempts.coerceAtLeast(1)) {
            val ok = runCatching {
                blockDevice.seek(lba * blockDevice.blockSize.toLong())
                blockDevice.read(buf, 0, blockDevice.blockSize) == blockDevice.blockSize
            }.getOrDefault(false)
            if (ok) return true
        }
        return false
    }

    private fun readSmartSnapshot(): SmartErrorSnapshot? {
        val reader = smartReader ?: return null
        val report = runCatching { reader.readSmartReport() }.getOrNull() ?: return null
        return SmartErrorSnapshot(
            reallocatedSectors = report.reallocatedSectors,
            pendingSectors = report.pendingSectors,
            uncorrectableSectors = report.uncorrectableSectors,
        )
    }
}
