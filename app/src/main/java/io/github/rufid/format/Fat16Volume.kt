package io.github.rufid.format

import io.github.rufid.core.CancellationToken
import io.github.rufid.core.Progress
import io.github.rufid.core.SeekableBlockDevice
import io.github.rufid.partition.FileSystemType
import io.github.rufid.partition.PartitionPlan

data class Fat16Layout(
    val sectorSize: Int,
    val totalSectors: Long,
    val sectorsPerCluster: Int,
    val reservedSectors: Int,
    val fatCount: Int,
    val rootEntryCount: Int,
    val rootDirSectors: Int,
    val sectorsPerFat: Int,
    val dataSectors: Long,
    val clusterCount: Long,
) {
    val clusterSizeBytes: Long
        get() = sectorSize.toLong() * sectorsPerCluster.toLong()
}

/**
 * Pure-Kotlin FAT16 layout builder and formatter (4,085..65,524 clusters,
 * up to ~2 GiB with 32 KiB clusters). Writes both BPB label and a matching
 * root-directory volume-label entry (0x08) so fsck.fat reports zero warnings.
 */
class Fat16VolumeBuilder(
    private val partitionPlan: PartitionPlan,
    private val label: String = RecoveryVolumeLabel.DEFAULT_LABEL,
) {
    fun layout(): Fat16Layout {
        require(partitionPlan.fileSystemType == FileSystemType.Fat16)
        require(partitionPlan.sectorSize == 512) { "FAT16 formatter currently requires 512-byte sectors." }
        require(partitionPlan.sectorCount <= 0xffff_ffffL)

        val reservedSectors = 1
        val fatCount = 2
        val rootEntryCount = 512
        val rootDirSectors = (rootEntryCount * 32 + partitionPlan.sectorSize - 1) / partitionPlan.sectorSize
        val spc = chooseSectorsPerCluster(partitionPlan.sectorCount, reservedSectors, fatCount, rootDirSectors)
        val sectorsPerFat = calculateSectorsPerFat(
            totalSectors = partitionPlan.sectorCount,
            sectorSize = partitionPlan.sectorSize,
            sectorsPerCluster = spc,
            reservedSectors = reservedSectors,
            fatCount = fatCount,
            rootDirSectors = rootDirSectors,
        )
        val dataSectors = partitionPlan.sectorCount - reservedSectors - (fatCount * sectorsPerFat) - rootDirSectors
        val clusterCount = dataSectors / spc
        require(clusterCount in FAT16_MIN_CLUSTERS..FAT16_MAX_CLUSTERS) {
            "Volume size out of FAT16 range: clusters=$clusterCount (must be $FAT16_MIN_CLUSTERS..$FAT16_MAX_CLUSTERS)"
        }

        return Fat16Layout(
            sectorSize = partitionPlan.sectorSize,
            totalSectors = partitionPlan.sectorCount,
            sectorsPerCluster = spc,
            reservedSectors = reservedSectors,
            fatCount = fatCount,
            rootEntryCount = rootEntryCount,
            rootDirSectors = rootDirSectors,
            sectorsPerFat = sectorsPerFat,
            dataSectors = dataSectors,
            clusterCount = clusterCount,
        )
    }

    fun bootSector(layout: Fat16Layout = layout()): ByteArray =
        ByteArray(layout.sectorSize).also { bytes ->
            bytes[0] = 0xEB.toByte()
            bytes[1] = 0x3C
            bytes[2] = 0x90.toByte()
            putAscii(bytes, 3, "RUFID   ", 8)
            putLeShort(bytes, 11, layout.sectorSize)
            bytes[13] = layout.sectorsPerCluster.toByte()
            putLeShort(bytes, 14, layout.reservedSectors)
            bytes[16] = layout.fatCount.toByte()
            putLeShort(bytes, 17, layout.rootEntryCount)
            if (layout.totalSectors < 0x10000L) {
                putLeShort(bytes, 19, layout.totalSectors.toInt())
                putLeInt(bytes, 32, 0)
            } else {
                putLeShort(bytes, 19, 0)
                putLeInt(bytes, 32, layout.totalSectors.toInt())
            }
            bytes[21] = 0xF8.toByte()
            putLeShort(bytes, 22, layout.sectorsPerFat)
            putLeShort(bytes, 24, 63)
            putLeShort(bytes, 26, 255)
            putLeInt(bytes, 28, partitionPlan.startSector.toInt())
            bytes[36] = 0x80.toByte()
            bytes[38] = 0x29
            putLeInt(bytes, 39, volumeId(layout))
            putAscii(bytes, 43, normalizedLabel(), 11)
            putAscii(bytes, 54, "FAT16   ", 8)
            bytes[510] = 0x55
            bytes[511] = 0xAA.toByte()
        }

    fun firstFatSector(layout: Fat16Layout = layout()): ByteArray =
        ByteArray(layout.sectorSize).also { bytes ->
            bytes[0] = 0xF8.toByte()
            bytes[1] = 0xFF.toByte()
            bytes[2] = 0xFF.toByte()
            bytes[3] = 0xFF.toByte()
        }

    fun firstRootDirSector(layout: Fat16Layout = layout()): ByteArray =
        ByteArray(layout.sectorSize).also { bytes ->
            putAscii(bytes, 0, normalizedLabel(), 11)
            bytes[11] = 0x08
        }

    private fun chooseSectorsPerCluster(
        totalSectors: Long,
        reservedSectors: Int,
        fatCount: Int,
        rootDirSectors: Int,
    ): Int {
        val candidates = intArrayOf(1, 2, 4, 8, 16, 32, 64)
        for (spc in candidates) {
            val spf = calculateSectorsPerFat(totalSectors, 512, spc, reservedSectors, fatCount, rootDirSectors)
            val data = totalSectors - reservedSectors - (fatCount * spf) - rootDirSectors
            val clusters = data / spc
            if (clusters in FAT16_MIN_CLUSTERS..FAT16_MAX_CLUSTERS) return spc
        }
        error("Volume cannot be formatted as FAT16 (supported ~4 MiB to 2 GiB): sectors=$totalSectors")
    }

    private fun calculateSectorsPerFat(
        totalSectors: Long,
        sectorSize: Int,
        sectorsPerCluster: Int,
        reservedSectors: Int,
        fatCount: Int,
        rootDirSectors: Int,
    ): Int {
        var spf = 1L
        repeat(8) {
            val data = (totalSectors - reservedSectors - rootDirSectors - fatCount * spf).coerceAtLeast(0L)
            val clusters = data / sectorsPerCluster
            val neededBytes = (clusters + 2L) * 2L
            val next = (neededBytes + sectorSize - 1L) / sectorSize
            if (next == spf) return spf.toInt()
            spf = next.coerceAtLeast(1L)
        }
        return spf.toInt()
    }

    private fun normalizedLabel(): String =
        label.trim()
            .uppercase()
            .filter { it in 'A'..'Z' || it in '0'..'9' || it == ' ' || it == '_' || it == '-' }
            .ifEmpty { RecoveryVolumeLabel.DEFAULT_LABEL }
            .take(11)
            .padEnd(11, ' ')

    private fun volumeId(layout: Fat16Layout): Int =
        0x5246_0000 or ((layout.totalSectors xor layout.sectorsPerCluster.toLong()).toInt() and 0xffff)

    private fun putAscii(bytes: ByteArray, offset: Int, text: String, length: Int) {
        val ascii = text.padEnd(length, ' ').take(length).toByteArray(Charsets.US_ASCII)
        ascii.copyInto(bytes, offset)
    }

    private fun putLeShort(bytes: ByteArray, offset: Int, value: Int) {
        bytes[offset] = value.toByte()
        bytes[offset + 1] = (value ushr 8).toByte()
    }

    private fun putLeInt(bytes: ByteArray, offset: Int, value: Int) {
        bytes[offset] = value.toByte()
        bytes[offset + 1] = (value ushr 8).toByte()
        bytes[offset + 2] = (value ushr 16).toByte()
        bytes[offset + 3] = (value ushr 24).toByte()
    }

    companion object {
        const val FAT16_MIN_CLUSTERS = 4_085L
        const val FAT16_MAX_CLUSTERS = 65_524L
    }
}

class Fat16Formatter(
    private val blockDevice: SeekableBlockDevice,
) {
    fun format(
        partitionPlan: PartitionPlan,
        label: String = RecoveryVolumeLabel.DEFAULT_LABEL,
        cancellationToken: CancellationToken = CancellationToken.None,
        onProgress: (Progress) -> Unit = {},
    ) {
        val builder = Fat16VolumeBuilder(partitionPlan, label)
        val layout = builder.layout()
        val totalWrites = layout.reservedSectors.toLong() +
            (layout.fatCount.toLong() * layout.sectorsPerFat.toLong()) +
            layout.rootDirSectors.toLong()
        var done = 0L

        fun writeSector(relSector: Long, data: ByteArray) {
            cancellationToken.throwIfCancelled()
            blockDevice.seek((partitionPlan.startSector + relSector) * layout.sectorSize.toLong())
            blockDevice.write(data, 0, data.size)
            done++
            onProgress(Progress(done, totalWrites, Progress.Phase.Writing))
        }

        fun writeZeros(startRelSector: Long, count: Int) {
            val chunkSectors = 128
            val zero = ByteArray(chunkSectors * layout.sectorSize)
            var offset = startRelSector
            var remaining = count
            while (remaining > 0) {
                cancellationToken.throwIfCancelled()
                val batch = minOf(chunkSectors, remaining)
                blockDevice.seek((partitionPlan.startSector + offset) * layout.sectorSize.toLong())
                blockDevice.write(zero, 0, batch * layout.sectorSize)
                offset += batch
                remaining -= batch
                done += batch
                onProgress(Progress(done, totalWrites, Progress.Phase.Writing))
            }
        }

        writeSector(0, builder.bootSector(layout))
        val firstFat = builder.firstFatSector(layout)
        for (fatIndex in 0 until layout.fatCount) {
            val fatStart = layout.reservedSectors.toLong() + fatIndex.toLong() * layout.sectorsPerFat.toLong()
            writeSector(fatStart, firstFat)
            if (layout.sectorsPerFat > 1) {
                writeZeros(fatStart + 1L, layout.sectorsPerFat - 1)
            }
        }
        val rootStart = layout.reservedSectors.toLong() + layout.fatCount.toLong() * layout.sectorsPerFat.toLong()
        writeSector(rootStart, builder.firstRootDirSector(layout))
        if (layout.rootDirSectors > 1) {
            writeZeros(rootStart + 1L, layout.rootDirSectors - 1)
        }
    }
}
