package io.github.rufid.check

import io.github.rufid.core.CancellationToken
import io.github.rufid.core.SeekableBlockDevice
import java.nio.ByteBuffer
import java.nio.ByteOrder

enum class CheckSeverity {
    Ok,
    Warning,
    Error,
}

data class HealthFinding(
    val severity: CheckSeverity,
    val message: String,
)

data class FileSystemHealthReport(
    val partitionStartLba: Long,
    val fileSystem: String,
    val volumeLabel: String?,
    val dirtyFlagSet: Boolean,
    val findings: List<HealthFinding>,
) {
    val isHealthy: Boolean
        get() = findings.none { it.severity == CheckSeverity.Error }
}

/**
 * Pure-Kotlin read-only metadata validator for FAT32 and exFAT partitions,
 * plus explicit opt-in dirty-bit clearing ("not safely removed" flag).
 */
class FileSystemHealthChecker(
    private val blockDevice: SeekableBlockDevice,
) {
    fun checkPartition(
        partitionStartLba: Long,
        cancellationToken: CancellationToken = CancellationToken.None,
    ): FileSystemHealthReport {
        val boot = readSector(partitionStartLba)
        val oem = boot.copyOfRange(3, 11).toString(Charsets.US_ASCII)
        val fat32Tag = boot.copyOfRange(82, 90).toString(Charsets.US_ASCII)
        return when {
            oem == "EXFAT   " -> checkExFat(partitionStartLba, boot, cancellationToken)
            fat32Tag == "FAT32   " -> checkFat32(partitionStartLba, boot, cancellationToken)
            else -> FileSystemHealthReport(
                partitionStartLba = partitionStartLba,
                fileSystem = "Unknown",
                volumeLabel = null,
                dirtyFlagSet = false,
                findings = listOf(
                    HealthFinding(CheckSeverity.Error, "Unrecognized boot sector signature at LBA $partitionStartLba (expected FAT32 or exFAT)."),
                ),
            )
        }
    }

    /**
     * Explicitly clears the volume dirty flag ("not safely removed") on FAT32
     * or exFAT. Writes only the single affected metadata sector (and backup
     * boot checksum on exFAT). Returns true if the flag was cleared.
     */
    fun clearDirtyFlag(partitionStartLba: Long): Boolean {
        val boot = readSector(partitionStartLba)
        val oem = boot.copyOfRange(3, 11).toString(Charsets.US_ASCII)
        val fat32Tag = boot.copyOfRange(82, 90).toString(Charsets.US_ASCII)

        return when {
            fat32Tag == "FAT32   " -> clearFat32DirtyFlag(partitionStartLba, boot)
            oem == "EXFAT   " -> clearExFatDirtyFlag(partitionStartLba, boot)
            else -> false
        }
    }

    private fun checkFat32(
        startLba: Long,
        boot: ByteArray,
        cancellationToken: CancellationToken,
    ): FileSystemHealthReport {
        val findings = mutableListOf<HealthFinding>()
        val bb = ByteBuffer.wrap(boot).order(ByteOrder.LITTLE_ENDIAN)
        val bps = bb.getShort(11).toInt() and 0xffff
        val spc = boot[13].toInt() and 0xff
        val reserved = bb.getShort(14).toInt() and 0xffff
        val fatCount = boot[16].toInt() and 0xff
        val totalSectors = bb.getInt(32).toLong() and 0xffff_ffffL
        val spf = bb.getInt(36).toLong() and 0xffff_ffffL
        val rootCluster = bb.getInt(44).toLong() and 0xffff_ffffL
        val fsInfoSector = bb.getShort(48).toInt() and 0xffff
        val backupBootSector = bb.getShort(50).toInt() and 0xffff
        val label = boot.copyOfRange(71, 82).toString(Charsets.US_ASCII).trim()

        if ((boot[510].toInt() and 0xff) != 0x55 || (boot[511].toInt() and 0xff) != 0xAA) {
            findings += HealthFinding(CheckSeverity.Error, "Missing 0x55AA boot signature.")
        }
        if (bps != blockDevice.blockSize) {
            findings += HealthFinding(CheckSeverity.Error, "BPB bytesPerSector ($bps) does not match block size (${blockDevice.blockSize}).")
        }
        if (spc == 0 || (spc and (spc - 1)) != 0) {
            findings += HealthFinding(CheckSeverity.Error, "Invalid sectorsPerCluster: $spc.")
        }
        if (fatCount < 1 || spf == 0L || totalSectors == 0L) {
            findings += HealthFinding(CheckSeverity.Error, "Invalid FAT32 geometry: fatCount=$fatCount spf=$spf totalSectors=$totalSectors.")
        }

        // Check backup boot sector match
        if (backupBootSector in 1 until reserved) {
            val backup = readSector(startLba + backupBootSector)
            if (!boot.contentEquals(backup)) {
                findings += HealthFinding(CheckSeverity.Warning, "Backup boot sector (LBA ${startLba + backupBootSector}) differs from primary boot sector.")
            } else {
                findings += HealthFinding(CheckSeverity.Ok, "Primary and backup boot sectors match.")
            }
        }

        // Check FSInfo signatures
        if (fsInfoSector in 1 until reserved) {
            val fsi = readSector(startLba + fsInfoSector)
            val fbb = ByteBuffer.wrap(fsi).order(ByteOrder.LITTLE_ENDIAN)
            if (fbb.getInt(0) != 0x41615252 || fbb.getInt(484) != 0x61417272 || fbb.getInt(508) != 0xAA550000.toInt()) {
                findings += HealthFinding(CheckSeverity.Warning, "FSInfo sector signatures are invalid.")
            } else {
                findings += HealthFinding(CheckSeverity.Ok, "FSInfo signatures valid.")
            }
        }

        // Check FAT1[0..1] media + clean shutdown bit (bit 27 == 0 means dirty)
        var dirty = false
        if (reserved > 0 && spf > 0L) {
            val fat1First = readSector(startLba + reserved)
            val fat1Bb = ByteBuffer.wrap(fat1First).order(ByteOrder.LITTLE_ENDIAN)
            val entry1 = fat1Bb.getInt(4)
            dirty = (entry1 and 0x0800_0000) == 0
            if (dirty) {
                findings += HealthFinding(CheckSeverity.Warning, "Volume dirty flag is set (volume was not safely unmounted).")
            } else {
                findings += HealthFinding(CheckSeverity.Ok, "Volume clean-shutdown bit is set.")
            }

            if (fatCount >= 2) {
                val sampleSectors = minOf(spf, 64L)
                var mismatches = 0
                for (s in 0L until sampleSectors) {
                    cancellationToken.throwIfCancelled()
                    val f1 = readSector(startLba + reserved + s)
                    val f2 = readSector(startLba + reserved + spf + s)
                    if (!f1.contentEquals(f2)) mismatches++
                }
                if (mismatches > 0) {
                    findings += HealthFinding(CheckSeverity.Error, "FAT1 and FAT2 mismatch across $mismatches of $sampleSectors checked sectors.")
                } else {
                    findings += HealthFinding(CheckSeverity.Ok, "FAT1 and FAT2 mirror consistent ($sampleSectors sectors checked).")
                }
            }
        }

        if (rootCluster < 2L) {
            findings += HealthFinding(CheckSeverity.Error, "Invalid root cluster: $rootCluster.")
        }

        return FileSystemHealthReport(
            partitionStartLba = startLba,
            fileSystem = "FAT32",
            volumeLabel = label.ifEmpty { null },
            dirtyFlagSet = dirty,
            findings = findings,
        )
    }

    private fun checkExFat(
        startLba: Long,
        boot: ByteArray,
        cancellationToken: CancellationToken,
    ): FileSystemHealthReport {
        val findings = mutableListOf<HealthFinding>()
        val bb = ByteBuffer.wrap(boot).order(ByteOrder.LITTLE_ENDIAN)
        val volumeFlags = bb.getShort(106).toInt() and 0xffff
        val dirty = (volumeFlags and 0x0002) != 0
        val bpsShift = boot[108].toInt() and 0xff
        val spcShift = boot[109].toInt() and 0xff
        val rootCluster = bb.getInt(96).toLong() and 0xffff_ffffL

        if ((boot[510].toInt() and 0xff) != 0x55 || (boot[511].toInt() and 0xff) != 0xAA) {
            findings += HealthFinding(CheckSeverity.Error, "Missing 0x55AA exFAT boot signature.")
        }
        if (bpsShift !in 9..12 || (1 shl bpsShift) != blockDevice.blockSize) {
            findings += HealthFinding(CheckSeverity.Error, "exFAT sector shift ($bpsShift) disagrees with block size (${blockDevice.blockSize}).")
        }
        if (spcShift + bpsShift > 25) {
            findings += HealthFinding(CheckSeverity.Error, "Invalid exFAT cluster shift: $spcShift.")
        }
        if (rootCluster < 2L) {
            findings += HealthFinding(CheckSeverity.Error, "Invalid exFAT root directory cluster: $rootCluster.")
        }

        // Verify 11-sector boot region checksum against sector 11
        val regionBytes = ByteArray(11 * blockDevice.blockSize)
        for (i in 0 until 11) {
            cancellationToken.throwIfCancelled()
            readSector(startLba + i).copyInto(regionBytes, i * blockDevice.blockSize)
        }
        val expectedChecksum = exFatBootChecksum(regionBytes)
        val checksumSector = readSector(startLba + 11)
        val storedChecksum = ByteBuffer.wrap(checksumSector).order(ByteOrder.LITTLE_ENDIAN).getInt(0)
        if (storedChecksum != expectedChecksum) {
            findings += HealthFinding(
                CheckSeverity.Error,
                "exFAT boot region checksum mismatch: expected=0x${expectedChecksum.toUInt().toString(16)} stored=0x${storedChecksum.toUInt().toString(16)}.",
            )
        } else {
            findings += HealthFinding(CheckSeverity.Ok, "exFAT boot checksum valid.")
        }

        // Compare backup boot sector (sector 12) with primary boot sector
        val backupBoot = readSector(startLba + 12)
        if (!boot.contentEquals(backupBoot)) {
            findings += HealthFinding(CheckSeverity.Warning, "exFAT backup boot sector differs from main boot sector.")
        } else {
            findings += HealthFinding(CheckSeverity.Ok, "exFAT primary and backup boot sectors match.")
        }

        if (dirty) {
            findings += HealthFinding(CheckSeverity.Warning, "exFAT volume dirty flag is set (not safely removed).")
        } else {
            findings += HealthFinding(CheckSeverity.Ok, "exFAT volume dirty flag is clear.")
        }

        return FileSystemHealthReport(
            partitionStartLba = startLba,
            fileSystem = "exFAT",
            volumeLabel = null,
            dirtyFlagSet = dirty,
            findings = findings,
        )
    }

    private fun clearFat32DirtyFlag(startLba: Long, boot: ByteArray): Boolean {
        val bb = ByteBuffer.wrap(boot).order(ByteOrder.LITTLE_ENDIAN)
        val reserved = bb.getShort(14).toInt() and 0xffff
        val fatCount = boot[16].toInt() and 0xff
        val spf = bb.getInt(36).toLong() and 0xffff_ffffL
        if (reserved <= 0 || spf <= 0L) return false

        val fat1 = readSector(startLba + reserved)
        val fbb = ByteBuffer.wrap(fat1).order(ByteOrder.LITTLE_ENDIAN)
        val entry1 = fbb.getInt(4)
        if ((entry1 and 0x0800_0000) != 0) return false

        fbb.putInt(4, entry1 or 0x0800_0000)
        writeSector(startLba + reserved, fat1)
        if (fatCount >= 2) {
            val fat2 = readSector(startLba + reserved + spf)
            val f2bb = ByteBuffer.wrap(fat2).order(ByteOrder.LITTLE_ENDIAN)
            f2bb.putInt(4, f2bb.getInt(4) or 0x0800_0000)
            writeSector(startLba + reserved + spf, fat2)
        }
        blockDevice.flush()
        return true
    }

    private fun clearExFatDirtyFlag(startLba: Long, boot: ByteArray): Boolean {
        val bb = ByteBuffer.wrap(boot).order(ByteOrder.LITTLE_ENDIAN)
        val flags = bb.getShort(106).toInt() and 0xffff
        if ((flags and 0x0002) == 0) return false

        val updated = boot.copyOf()
        ByteBuffer.wrap(updated).order(ByteOrder.LITTLE_ENDIAN).putShort(106, (flags and 0x0002.inv()).toShort())
        writeSector(startLba, updated)
        writeSector(startLba + 12, updated)
        blockDevice.flush()
        return true
    }

    private fun exFatBootChecksum(region: ByteArray): Int {
        var checksum = 0
        for (i in region.indices) {
            if (i == 106 || i == 107 || i == 112) continue
            checksum = Integer.rotateRight(checksum, 1) + (region[i].toInt() and 0xff)
        }
        return checksum
    }

    private fun readSector(lba: Long): ByteArray {
        val buf = ByteArray(blockDevice.blockSize)
        blockDevice.seek(lba * blockDevice.blockSize.toLong())
        blockDevice.read(buf, 0, buf.size)
        return buf
    }

    private fun writeSector(lba: Long, bytes: ByteArray) {
        blockDevice.seek(lba * blockDevice.blockSize.toLong())
        blockDevice.write(bytes, 0, bytes.size)
    }
}
