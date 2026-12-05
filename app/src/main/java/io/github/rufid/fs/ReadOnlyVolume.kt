package io.github.rufid.fs

import io.github.rufid.core.CancellationToken
import io.github.rufid.core.SeekableBlockDevice
import io.github.rufid.partition.UefiGptCodec
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class PartitionDescriptor(
    val index: Int,
    val tableType: String,
    val startLba: Long,
    val sectorCount: Long,
    val fileSystem: String,
    val label: String?,
)

data class VolumeEntry(
    val path: String,
    val name: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val isDeleted: Boolean,
    val id: Long,
    val startClusterOrRecord: Long,
)

/**
 * Strictly read-only filesystem reader operating directly on a
 * [SeekableBlockDevice] (no root, no full-disk staging copy, zero writes).
 */
interface ReadOnlyVolume {
    val fileSystem: String
    val volumeLabel: String?
    val partitionStartLba: Long

    fun listDirectory(path: String = ""): List<VolumeEntry>
    fun listDeletedFiles(maxEntries: Int = 500, cancellationToken: CancellationToken = CancellationToken.None): List<VolumeEntry>
    fun readFile(
        entry: VolumeEntry,
        output: OutputStream,
        cancellationToken: CancellationToken = CancellationToken.None,
    )
}

object ReadOnlyVolumeOpener {
    fun discoverPartitions(device: SeekableBlockDevice): List<PartitionDescriptor> {
        val blockSize = device.blockSize
        val totalSectors = device.sizeBytes / blockSize.toLong()
        if (totalSectors <= 0L) return emptyList()

        val lba0 = readSector(device, 0L)
        val hasMbrSig = (lba0[510].toInt() and 0xff) == 0x55 && (lba0[511].toInt() and 0xff) == 0xAA

        // Check GPT first (LBA 1 == "EFI PART")
        if (totalSectors > 34L && blockSize == 512) {
            val lba1 = readSector(device, 1L)
            if (lba1.copyOfRange(0, 8).toString(Charsets.US_ASCII) == "EFI PART") {
                val entriesLba = UefiGptCodec.entriesLba(lba1)
                val entryCount = UefiGptCodec.numberOfPartitionEntries(lba1)
                val entrySize = UefiGptCodec.sizeOfPartitionEntry(lba1)
                if (entryCount > 0 && entrySize >= 128 && entriesLba > 0L) {
                    val arrayBytes = readBytes(device, entriesLba * blockSize, entryCount * entrySize)
                    val list = mutableListOf<PartitionDescriptor>()
                    for (i in 0 until entryCount) {
                        val off = i * entrySize
                        if (off + 128 > arrayBytes.size) break
                        var nonZero = false
                        for (k in 0 until 16) {
                            if (arrayBytes[off + k] != 0.toByte()) {
                                nonZero = true
                                break
                            }
                        }
                        if (!nonZero) continue
                        val startLba = UefiGptCodec.getLe64(arrayBytes, off + 32)
                        val endLba = UefiGptCodec.getLe64(arrayBytes, off + 40)
                        if (startLba <= 0L || endLba < startLba || endLba >= totalSectors) continue
                        val (fs, label) = sniffVolume(device, startLba)
                        list += PartitionDescriptor(
                            index = list.size + 1,
                            tableType = "GPT",
                            startLba = startLba,
                            sectorCount = endLba - startLba + 1L,
                            fileSystem = fs,
                            label = label,
                        )
                    }
                    if (list.isNotEmpty()) return list
                }
            }
        }

        // Check MBR partition entries
        if (hasMbrSig) {
            val bb = ByteBuffer.wrap(lba0).order(ByteOrder.LITTLE_ENDIAN)
            val list = mutableListOf<PartitionDescriptor>()
            for (i in 0 until 4) {
                val off = 446 + i * 16
                val type = lba0[off + 4].toInt() and 0xff
                val startLba = bb.getInt(off + 8).toLong() and 0xffff_ffffL
                val count = bb.getInt(off + 12).toLong() and 0xffff_ffffL
                if (type == 0 || type == 0xEE || startLba == 0L || count == 0L) continue
                if (startLba + count > totalSectors) continue
                val (fs, label) = sniffVolume(device, startLba)
                list += PartitionDescriptor(
                    index = list.size + 1,
                    tableType = "MBR",
                    startLba = startLba,
                    sectorCount = count,
                    fileSystem = fs,
                    label = label,
                )
            }
            if (list.isNotEmpty()) return list
        }

        // Fallback: superfloppy filesystem starting at LBA 0
        val (fs0, label0) = sniffVolume(device, 0L)
        if (fs0 != "Unknown") {
            return listOf(PartitionDescriptor(1, "Superfloppy", 0L, totalSectors, fs0, label0))
        }
        return emptyList()
    }

    fun open(device: SeekableBlockDevice, partitionStartLba: Long): ReadOnlyVolume {
        val (fs, _) = sniffVolume(device, partitionStartLba)
        return when (fs) {
            "FAT32" -> Fat32ReadOnlyVolume(device, partitionStartLba)
            "exFAT" -> ExFatReadOnlyVolume(device, partitionStartLba)
            "NTFS" -> NtfsReadOnlyVolume(device, partitionStartLba)
            else -> throw IOException("Unsupported read-only filesystem '$fs' at LBA $partitionStartLba.")
        }
    }

    internal fun sniffVolume(device: SeekableBlockDevice, startLba: Long): Pair<String, String?> {
        val boot = readSector(device, startLba)
        val oem = boot.copyOfRange(3, 11).toString(Charsets.US_ASCII)
        val fat32Tag = boot.copyOfRange(82, 90).toString(Charsets.US_ASCII)
        val fat16Tag = boot.copyOfRange(54, 62).toString(Charsets.US_ASCII)
        return when {
            oem == "EXFAT   " -> "exFAT" to null
            oem == "NTFS    " -> "NTFS" to null
            fat32Tag == "FAT32   " -> "FAT32" to boot.copyOfRange(71, 82).toString(Charsets.US_ASCII).trim().ifEmpty { null }
            fat16Tag.startsWith("FAT16") || fat16Tag.startsWith("FAT12") -> "FAT16" to boot.copyOfRange(43, 54).toString(Charsets.US_ASCII).trim().ifEmpty { null }
            else -> "Unknown" to null
        }
    }

    internal fun readSector(device: SeekableBlockDevice, lba: Long): ByteArray {
        val buf = ByteArray(device.blockSize)
        device.seek(lba * device.blockSize.toLong())
        device.read(buf, 0, buf.size)
        return buf
    }

    internal fun readBytes(device: SeekableBlockDevice, byteOffset: Long, length: Int): ByteArray {
        val bs = device.blockSize.toLong()
        val alignedStart = (byteOffset / bs) * bs
        val lead = (byteOffset - alignedStart).toInt()
        val total = (((lead + length).toLong() + bs - 1L) / bs * bs).toInt()
        val raw = ByteArray(total)
        device.seek(alignedStart)
        device.read(raw, 0, total)
        return raw.copyOfRange(lead, lead + length)
    }
}
