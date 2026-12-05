package io.github.rufid.fs

import io.github.rufid.core.CancellationToken
import io.github.rufid.core.SeekableBlockDevice
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Pure-Kotlin read-only FAT32 browser and deleted-file (`0xE5`) recovery engine.
 * Supports both 8.3 short names and UTF-16LE long filenames (LFN).
 */
class Fat32ReadOnlyVolume(
    private val device: SeekableBlockDevice,
    override val partitionStartLba: Long,
) : ReadOnlyVolume {
    override val fileSystem: String = "FAT32"
    override val volumeLabel: String?

    private val bytesPerSector: Int
    private val sectorsPerCluster: Int
    private val clusterSize: Int
    private val reservedSectors: Int
    private val fatCount: Int
    private val sectorsPerFat: Long
    private val rootCluster: Long
    private val fatStartLba: Long
    private val dataStartLba: Long
    private val maxCluster: Long

    init {
        val boot = ReadOnlyVolumeOpener.readSector(device, partitionStartLba)
        val bb = ByteBuffer.wrap(boot).order(ByteOrder.LITTLE_ENDIAN)
        val tag = boot.copyOfRange(82, 90).toString(Charsets.US_ASCII)
        if (tag != "FAT32   ") {
            throw IOException("Not a FAT32 boot sector at LBA $partitionStartLba.")
        }
        bytesPerSector = bb.getShort(11).toInt() and 0xffff
        sectorsPerCluster = boot[13].toInt() and 0xff
        clusterSize = bytesPerSector * sectorsPerCluster
        reservedSectors = bb.getShort(14).toInt() and 0xffff
        fatCount = boot[16].toInt() and 0xff
        val totalSectors = bb.getInt(32).toLong() and 0xffff_ffffL
        sectorsPerFat = bb.getInt(36).toLong() and 0xffff_ffffL
        rootCluster = bb.getInt(44).toLong() and 0xffff_ffffL
        fatStartLba = partitionStartLba + reservedSectors.toLong()
        dataStartLba = fatStartLba + fatCount.toLong() * sectorsPerFat
        val dataSectors = (totalSectors - reservedSectors - fatCount.toLong() * sectorsPerFat).coerceAtLeast(0L)
        maxCluster = (dataSectors / sectorsPerCluster.toLong()) + 1L
        volumeLabel = boot.copyOfRange(71, 82).toString(Charsets.US_ASCII).trim().ifEmpty { null }
    }

    override fun listDirectory(path: String): List<VolumeEntry> {
        val normalized = path.trim().trim('/')
        var currentCluster = rootCluster
        if (normalized.isNotEmpty()) {
            for (segment in normalized.split('/').filter { it.isNotEmpty() }) {
                val entries = readDirEntries(currentCluster, "", includeDeleted = false)
                val next = entries.firstOrNull { it.isDirectory && it.name.equals(segment, ignoreCase = true) }
                    ?: throw IOException("Directory not found: $path")
                currentCluster = next.startClusterOrRecord
            }
        }
        return readDirEntries(currentCluster, normalized, includeDeleted = false)
            .sortedWith(compareByDescending<VolumeEntry> { it.isDirectory }.thenBy { it.name.lowercase() })
    }

    override fun listDeletedFiles(maxEntries: Int, cancellationToken: CancellationToken): List<VolumeEntry> {
        val found = mutableListOf<VolumeEntry>()
        val queue = ArrayDeque<Pair<Long, String>>()
        val visited = HashSet<Long>()
        queue.add(rootCluster to "")

        while (queue.isNotEmpty() && found.size < maxEntries) {
            cancellationToken.throwIfCancelled()
            val (cluster, dirPath) = queue.removeFirst()
            if (!visited.add(cluster)) continue
            val entries = readDirEntries(cluster, dirPath, includeDeleted = true)
            for (e in entries) {
                if (e.isDeleted && !e.isDirectory && e.sizeBytes > 0L && e.startClusterOrRecord >= 2L) {
                    found += e
                    if (found.size >= maxEntries) break
                } else if (!e.isDeleted && e.isDirectory && e.startClusterOrRecord >= 2L) {
                    queue.add(e.startClusterOrRecord to e.path)
                }
            }
        }
        return found
    }

    override fun readFile(entry: VolumeEntry, output: OutputStream, cancellationToken: CancellationToken) {
        require(!entry.isDirectory) { "Cannot read directory as file: ${entry.path}" }
        if (entry.sizeBytes <= 0L) return

        var remaining = entry.sizeBytes
        val chain = if (entry.isDeleted) {
            val neededClusters = ((entry.sizeBytes + clusterSize - 1L) / clusterSize.toLong()).toInt()
            (0 until neededClusters).map { entry.startClusterOrRecord + it.toLong() }
                .filter { it in 2L..maxCluster }
        } else {
            followClusterChain(entry.startClusterOrRecord, maxClusters = ((entry.sizeBytes + clusterSize - 1L) / clusterSize.toLong()).toInt() + 1)
        }

        for (cluster in chain) {
            cancellationToken.throwIfCancelled()
            if (remaining <= 0L) break
            val data = readCluster(cluster)
            val toWrite = minOf(remaining, data.size.toLong()).toInt()
            output.write(data, 0, toWrite)
            remaining -= toWrite
        }
        output.flush()
    }

    private fun readDirEntries(startCluster: Long, parentPath: String, includeDeleted: Boolean): List<VolumeEntry> {
        val chain = followClusterChain(startCluster, maxClusters = 4096)
        val result = mutableListOf<VolumeEntry>()
        val activeLfn = mutableListOf<String>()
        val deletedLfn = mutableListOf<String>()

        for (cluster in chain) {
            val bytes = readCluster(cluster)
            var off = 0
            while (off + 32 <= bytes.size) {
                val first = bytes[off].toInt() and 0xff
                if (first == 0x00) return result

                val attr = bytes[off + 11].toInt() and 0xff
                val isDeleted = first == 0xE5

                // LFN entry
                if (attr == 0x0F) {
                    val part = decodeLfnPart(bytes, off)
                    if (isDeleted) {
                        deletedLfn.add(0, part)
                        activeLfn.clear()
                    } else {
                        activeLfn.add(0, part)
                        deletedLfn.clear()
                    }
                    off += 32
                    continue
                }

                // Skip volume label entries
                if ((attr and 0x08) != 0) {
                    activeLfn.clear()
                    deletedLfn.clear()
                    off += 32
                    continue
                }

                val isDir = (attr and 0x10) != 0
                val sfn = decodeShortName(bytes, off, isDeleted)
                val name = if (isDeleted) {
                    if (deletedLfn.isNotEmpty()) deletedLfn.joinToString("") else sfn
                } else {
                    if (activeLfn.isNotEmpty()) activeLfn.joinToString("") else sfn
                }
                activeLfn.clear()
                deletedLfn.clear()

                if (name == "." || name == ".." || name.isEmpty()) {
                    off += 32
                    continue
                }

                val bb = ByteBuffer.wrap(bytes, off, 32).slice().order(ByteOrder.LITTLE_ENDIAN)
                val highCluster = bb.getShort(20).toLong() and 0xffffL
                val lowCluster = bb.getShort(26).toLong() and 0xffffL
                val firstCluster = (highCluster shl 16) or lowCluster
                val fileSize = bb.getInt(28).toLong() and 0xffff_ffffL

                if (!isDeleted || includeDeleted) {
                    val fullPath = if (parentPath.isEmpty()) name else "$parentPath/$name"
                    result += VolumeEntry(
                        path = fullPath,
                        name = name,
                        isDirectory = isDir,
                        sizeBytes = if (isDir) 0L else fileSize,
                        isDeleted = isDeleted,
                        id = firstCluster,
                        startClusterOrRecord = firstCluster,
                    )
                }
                off += 32
            }
        }
        return result
    }

    private fun followClusterChain(startCluster: Long, maxClusters: Int): List<Long> {
        val list = mutableListOf<Long>()
        val seen = HashSet<Long>()
        var current = startCluster
        while (current in 2L..maxCluster && list.size < maxClusters && seen.add(current)) {
            list += current
            val next = readFatEntry(current)
            if (next >= 0x0ffffff8L || next < 2L) break
            current = next
        }
        return list
    }

    private fun readFatEntry(cluster: Long): Long {
        val byteOffset = fatStartLba * bytesPerSector.toLong() + cluster * 4L
        val raw = ReadOnlyVolumeOpener.readBytes(device, byteOffset, 4)
        return (ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).int.toLong()) and 0x0fff_ffffL
    }

    private fun readCluster(cluster: Long): ByteArray {
        val lba = dataStartLba + (cluster - 2L) * sectorsPerCluster.toLong()
        return ReadOnlyVolumeOpener.readBytes(device, lba * bytesPerSector.toLong(), clusterSize)
    }

    private fun decodeShortName(bytes: ByteArray, off: Int, isDeleted: Boolean): String {
        val rawName = bytes.copyOfRange(off, off + 8)
        if (isDeleted) rawName[0] = '_'.code.toByte()
        val base = rawName.toString(Charsets.US_ASCII).trimEnd(' ')
        val ext = bytes.copyOfRange(off + 8, off + 11).toString(Charsets.US_ASCII).trimEnd(' ')
        return if (ext.isEmpty()) base else "$base.$ext"
    }

    private fun decodeLfnPart(bytes: ByteArray, off: Int): String {
        val offsets = intArrayOf(1, 3, 5, 7, 9, 14, 16, 18, 20, 22, 24, 28, 30)
        val sb = StringBuilder(13)
        for (o in offsets) {
            val ch = (bytes[off + o].toInt() and 0xff) or ((bytes[off + o + 1].toInt() and 0xff) shl 8)
            if (ch == 0x0000 || ch == 0xFFFF) break
            sb.append(ch.toChar())
        }
        return sb.toString()
    }
}
