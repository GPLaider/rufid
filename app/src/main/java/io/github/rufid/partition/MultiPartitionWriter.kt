package io.github.rufid.partition

import io.github.rufid.core.CancellationToken
import io.github.rufid.core.Progress
import io.github.rufid.core.SeekableBlockDevice
import io.github.rufid.format.ExFatFormatter
import io.github.rufid.format.ExFatVolumeBuilder
import io.github.rufid.format.Fat16Formatter
import io.github.rufid.format.Fat16VolumeBuilder
import io.github.rufid.format.Fat32Formatter
import io.github.rufid.format.Fat32VolumeBuilder
import io.github.rufid.format.RecoveryVolumeLabel
import java.io.IOException

data class MultiPartitionSpec(
    val fileSystemType: FileSystemType,
    val label: String = RecoveryVolumeLabel.DEFAULT_LABEL,
    val sizeBytes: Long,
    val bootable: Boolean = false,
)

data class ResolvedPartition(
    val plan: PartitionPlan,
    val label: String,
    val bootable: Boolean,
)

data class MultiPartitionPlan(
    val tableType: PartitionTableType,
    val deviceSizeBytes: Long,
    val blockSize: Int,
    val partitions: List<ResolvedPartition>,
)

fun interface StandaloneNtfsPartitionFormatter {
    fun formatPartition(
        blockDevice: SeekableBlockDevice,
        partitionPlan: PartitionPlan,
        label: String,
        cancellationToken: CancellationToken,
        onProgress: (Progress) -> Unit,
    )
}

/**
 * Plans and writes 1..4 MBR partitions or 1..128 GPT partitions (with
 * Protective MBR, primary GPT, and backup GPT), then formats each partition
 * using Rufid's pure-Kotlin formatters (FAT16/FAT32/exFAT) or existing
 * source-built NTFS `mkntfs` when provided.
 */
object MultiPartitionPlanner {
    const val ALIGN_SECTORS = 2048L
    private const val MAX_MBR_SECTORS = 0xffff_ffffL
    private val TYPE_LINUX_FS: ByteArray = UefiGptCodec.gptGuidBytes("0FC63DAF-8483-4772-8E79-3D69D8477DE4")

    fun create(
        deviceSizeBytes: Long,
        blockSize: Int,
        tableType: PartitionTableType,
        specs: List<MultiPartitionSpec>,
    ): MultiPartitionPlan {
        require(deviceSizeBytes > 0L) { "Target device has unknown size." }
        require(blockSize >= 512 && deviceSizeBytes % blockSize == 0L) {
            "Device size must be aligned to block size."
        }
        require(specs.isNotEmpty()) { "At least one partition is required." }
        if (tableType == PartitionTableType.Mbr) {
            require(specs.size <= 4) { "MBR supports at most 4 primary partitions." }
        } else {
            require(specs.size <= UefiGptCodec.PARTITION_ENTRY_COUNT) {
                "GPT supports at most ${UefiGptCodec.PARTITION_ENTRY_COUNT} partitions."
            }
        }

        val totalSectors = deviceSizeBytes / blockSize.toLong()
        val lastUsableLba = if (tableType == PartitionTableType.Gpt) {
            UefiGptCodec.geometry(totalSectors).lastUsableLba
        } else {
            minOf(totalSectors - 1L, MAX_MBR_SECTORS)
        }

        var cursor = ALIGN_SECTORS
        val resolved = mutableListOf<ResolvedPartition>()
        specs.forEachIndexed { idx, spec ->
            require(spec.sizeBytes > 0L) { "Partition ${idx + 1} size must be positive." }
            val requestedSectors = spec.sizeBytes / blockSize.toLong()
            val remaining = lastUsableLba - cursor + 1L
            require(remaining > 0L) { "Not enough disk space for partition ${idx + 1}." }

            val sectorCount = if (idx == specs.lastIndex && requestedSectors >= remaining) {
                remaining
            } else {
                val aligned = (requestedSectors / ALIGN_SECTORS) * ALIGN_SECTORS
                val chosen = if (aligned > 0L) aligned else requestedSectors
                require(chosen <= remaining) {
                    "Partition ${idx + 1} exceeds remaining disk space: requested=$chosen remaining=$remaining"
                }
                chosen
            }

            val plan = PartitionPlan(
                tableType = tableType,
                fileSystemType = spec.fileSystemType,
                bootPayloadKind = BootPayloadKind.None,
                startSector = cursor,
                sectorCount = sectorCount,
                sectorSize = blockSize,
            )
            plan.validate(deviceSizeBytes)
            validateFilesystemGeometry(plan, spec.label)
            resolved += ResolvedPartition(plan, spec.label, spec.bootable)
            cursor += sectorCount
        }

        return MultiPartitionPlan(
            tableType = tableType,
            deviceSizeBytes = deviceSizeBytes,
            blockSize = blockSize,
            partitions = resolved,
        )
    }

    fun buildMbrSector(plan: MultiPartitionPlan): ByteArray {
        require(plan.tableType == PartitionTableType.Mbr)
        require(plan.partitions.size <= 4)
        val bytes = ByteArray(plan.blockSize)
        plan.partitions.forEachIndexed { index, part ->
            val offset = 446 + index * 16
            bytes[offset] = if (part.bootable) 0x80.toByte() else 0x00
            bytes[offset + 4] = mbrTypeByte(part.plan.fileSystemType).toByte()
            UefiGptCodec.putLe32(bytes, offset + 8, part.plan.startSector)
            UefiGptCodec.putLe32(bytes, offset + 12, part.plan.sectorCount)
        }
        bytes[510] = 0x55
        bytes[511] = 0xAA.toByte()
        return bytes
    }

    fun buildProtectiveMbr(totalSectors: Long, blockSize: Int = 512): ByteArray {
        val bytes = ByteArray(blockSize)
        val offset = 446
        bytes[offset] = 0x00
        bytes[offset + 1] = 0x00
        bytes[offset + 2] = 0x02
        bytes[offset + 3] = 0x00
        bytes[offset + 4] = 0xEE.toByte()
        bytes[offset + 5] = 0xFF.toByte()
        bytes[offset + 6] = 0xFF.toByte()
        bytes[offset + 7] = 0xFF.toByte()
        UefiGptCodec.putLe32(bytes, offset + 8, 1L)
        UefiGptCodec.putLe32(bytes, offset + 12, (totalSectors - 1L).coerceAtMost(0xffff_ffffL))
        bytes[510] = 0x55
        bytes[511] = 0xAA.toByte()
        return bytes
    }

    data class GptTableBundle(
        val geometry: UefiGptCodec.GptGeometry,
        val protectiveMbr: ByteArray,
        val primaryHeader: ByteArray,
        val backupHeader: ByteArray,
        val entries: ByteArray,
    )

    fun buildGptBundle(
        plan: MultiPartitionPlan,
        diskGuid: ByteArray = UefiGptCodec.randomGptGuidBytes(),
        uniqueGuidFactory: (Int) -> ByteArray = { UefiGptCodec.randomGptGuidBytes() },
    ): GptTableBundle {
        require(plan.tableType == PartitionTableType.Gpt)
        require(plan.blockSize == UefiGptCodec.SECTOR_SIZE) { "GPT currently requires 512-byte sectors." }
        val totalSectors = plan.deviceSizeBytes / plan.blockSize.toLong()
        val geom = UefiGptCodec.geometry(totalSectors)

        val entries = ByteArray(UefiGptCodec.PARTITION_ARRAY_BYTES)
        plan.partitions.forEachIndexed { idx, part ->
            val off = idx * UefiGptCodec.PARTITION_ENTRY_SIZE
            val typeGuid = gptTypeGuid(part.plan.fileSystemType)
            typeGuid.copyInto(entries, off)
            uniqueGuidFactory(idx).copyInto(entries, off + 16)
            UefiGptCodec.putLe64(entries, off + 32, part.plan.startSector)
            UefiGptCodec.putLe64(entries, off + 40, part.plan.startSector + part.plan.sectorCount - 1L)
            UefiGptCodec.putLe64(entries, off + 48, 0L)
            val nameBytes = part.label.take(36).toByteArray(Charsets.UTF_16LE)
            nameBytes.copyOf(minOf(nameBytes.size, 72)).copyInto(entries, off + 56)
        }

        val entriesCrc = UefiGptCodec.partitionArrayCrc(entries)
        val primary = UefiGptCodec.header(
            currentLba = geom.primaryHeaderLba,
            backupLba = geom.backupHeaderLba,
            firstUsable = geom.firstUsableLba,
            lastUsable = geom.lastUsableLba,
            entriesLba = geom.primaryEntriesLba,
            partitionArrayCrc = entriesCrc,
            diskGuid = diskGuid,
        )
        val backup = UefiGptCodec.header(
            currentLba = geom.backupHeaderLba,
            backupLba = geom.primaryHeaderLba,
            firstUsable = geom.firstUsableLba,
            lastUsable = geom.lastUsableLba,
            entriesLba = geom.backupEntriesLba,
            partitionArrayCrc = entriesCrc,
            diskGuid = diskGuid,
        )
        return GptTableBundle(
            geometry = geom,
            protectiveMbr = buildProtectiveMbr(totalSectors, plan.blockSize),
            primaryHeader = primary,
            backupHeader = backup,
            entries = entries,
        )
    }

    private fun validateFilesystemGeometry(plan: PartitionPlan, label: String) {
        when (plan.fileSystemType) {
            FileSystemType.Fat16 -> Fat16VolumeBuilder(plan, label).layout()
            FileSystemType.Fat32 -> Fat32VolumeBuilder(plan, label).layout()
            FileSystemType.ExFat -> ExFatVolumeBuilder(plan, label).layout()
            FileSystemType.Ntfs -> require(plan.sectorCount * plan.sectorSize >= 4L * 1024 * 1024) {
                "NTFS partition must be at least 4 MiB."
            }
            FileSystemType.Ext2, FileSystemType.Ext3, FileSystemType.Ext4 -> {
                throw UnsupportedOperationException(
                    "${plan.fileSystemType} formatting is not bundled in this build.",
                )
            }
        }
    }

    private fun mbrTypeByte(fs: FileSystemType): Int = when (fs) {
        FileSystemType.Fat16 -> 0x0E
        FileSystemType.Fat32 -> 0x0C
        FileSystemType.ExFat, FileSystemType.Ntfs -> 0x07
        FileSystemType.Ext2, FileSystemType.Ext3, FileSystemType.Ext4 -> 0x83
    }

    private fun gptTypeGuid(fs: FileSystemType): ByteArray = when (fs) {
        FileSystemType.Ext2, FileSystemType.Ext3, FileSystemType.Ext4 -> TYPE_LINUX_FS
        else -> UefiGptCodec.TYPE_BASIC_DATA
    }
}

class MultiPartitionFormatter(
    private val blockDevice: SeekableBlockDevice,
    private val ntfsFormatter: StandaloneNtfsPartitionFormatter? = null,
) {
    fun formatAll(
        plan: MultiPartitionPlan,
        cancellationToken: CancellationToken = CancellationToken.None,
        onProgress: (Progress) -> Unit = {},
    ) {
        require(plan.blockSize == blockDevice.blockSize) { "Block size mismatch." }
        require(plan.deviceSizeBytes == blockDevice.sizeBytes) { "Device size mismatch." }

        val totalSectors = plan.deviceSizeBytes / plan.blockSize.toLong()
        wipeEdgeSectors(0L, minOf(2048L, totalSectors), cancellationToken)
        val tailStart = (totalSectors - 2048L).coerceAtLeast(0L)
        wipeEdgeSectors(tailStart, totalSectors - tailStart, cancellationToken)

        when (plan.tableType) {
            PartitionTableType.Mbr -> {
                val mbr = MultiPartitionPlanner.buildMbrSector(plan)
                blockDevice.seek(0)
                blockDevice.write(mbr, 0, mbr.size)
            }
            PartitionTableType.Gpt -> {
                val bundle = MultiPartitionPlanner.buildGptBundle(plan)
                blockDevice.seek(0)
                blockDevice.write(bundle.protectiveMbr, 0, bundle.protectiveMbr.size)
                blockDevice.seek(bundle.geometry.primaryHeaderLba * plan.blockSize)
                blockDevice.write(bundle.primaryHeader, 0, bundle.primaryHeader.size)
                blockDevice.seek(bundle.geometry.primaryEntriesLba * plan.blockSize)
                blockDevice.write(bundle.entries, 0, bundle.entries.size)
                blockDevice.seek(bundle.geometry.backupEntriesLba * plan.blockSize)
                blockDevice.write(bundle.entries, 0, bundle.entries.size)
                blockDevice.seek(bundle.geometry.backupHeaderLba * plan.blockSize)
                blockDevice.write(bundle.backupHeader, 0, bundle.backupHeader.size)
            }
        }

        val count = plan.partitions.size
        plan.partitions.forEachIndexed { idx, part ->
            cancellationToken.throwIfCancelled()
            val forwardProgress: (Progress) -> Unit = { p ->
                val scaled = idx.toLong() * 100L + p.percent.toLong()
                onProgress(Progress(scaled, count.toLong() * 100L, p.phase))
            }
            when (part.plan.fileSystemType) {
                FileSystemType.Fat16 -> Fat16Formatter(blockDevice).format(part.plan, part.label, cancellationToken, forwardProgress)
                FileSystemType.Fat32 -> Fat32Formatter(blockDevice).format(part.plan, part.label, cancellationToken, forwardProgress)
                FileSystemType.ExFat -> ExFatFormatter(blockDevice).format(part.plan, part.label, cancellationToken, forwardProgress)
                FileSystemType.Ntfs -> {
                    val nf = ntfsFormatter ?: throw IOException(
                        "NTFS formatting requires packaged NTFS-3G native payload (librufidmkntfs.so).",
                    )
                    nf.formatPartition(blockDevice, part.plan, part.label, cancellationToken, forwardProgress)
                }
                else -> throw UnsupportedOperationException("Unsupported filesystem: ${part.plan.fileSystemType}")
            }
        }

        blockDevice.flush()
        onProgress(Progress(count.toLong() * 100L, count.toLong() * 100L, Progress.Phase.Finished))
    }

    private fun wipeEdgeSectors(startSector: Long, sectorCount: Long, cancellationToken: CancellationToken) {
        if (sectorCount <= 0L) return
        val maxSectors = maxOf(1, (512 * 1024) / blockDevice.blockSize)
        val zeros = ByteArray(maxSectors * blockDevice.blockSize)
        var offset = startSector
        var remaining = sectorCount
        while (remaining > 0L) {
            cancellationToken.throwIfCancelled()
            val chunk = minOf(maxSectors.toLong(), remaining).toInt()
            blockDevice.seek(offset * blockDevice.blockSize)
            blockDevice.write(zeros, 0, chunk * blockDevice.blockSize)
            offset += chunk
            remaining -= chunk
        }
    }
}
