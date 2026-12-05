package io.github.rufid.fs

import io.github.rufid.core.CancellationToken
import io.github.rufid.core.SeekableBlockDevice
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Pure-Kotlin read-only exFAT browser and deleted-file recovery engine.
 * Decodes active (`0x85`/`0xC0`/`0xC1`) and deleted (`0x05`/`0x40`/`0x41`)
 * entry sets directly over [SeekableBlockDevice].
 */
class ExFatReadOnlyVolume(
    private val device: SeekableBlockDevice,
    override val partitionStartLba: Long,
) : ReadOnlyVolume {
    override val fileSystem: String = "exFAT"
    override val volumeLabel: String?

    private val bytesPerSector: Int
    private val sectorsPerCluster: Int
    private val clusterSize: Int
    private val fatOffset: Long
    private val clusterHeapOffset: Long
    private val clusterCount: Long
    private val rootCluster: Long

    private data class InternalEntry(
        val entry: VolumeEntry,
        val noFatChain: Boolean,
    )

    init {
        val boot = ReadOnlyVolumeOpener.readSector(device, partitionStartLba)
        val oem = boot.copyOfRange(3, 11).toString(Charsets.US_ASCII)
        if (oem != "EXFAT   ") {
            throw IOException("Not an exFAT boot sector at LBA $partitionStartLba.")
        }
        val bb = ByteBuffer.wrap(boot).order(ByteOrder.LITTLE_ENDIAN)
        bytesPerSector = 1 shl (boot[108].toInt() and 0xff)
        sectorsPerCluster = 1 shl (boot[109].toInt() and 0xff)
        clusterSize = bytesPerSector * sectorsPerCluster
        fatOffset = bb.getInt(80).toLong() and 0xffff_ffffL
        clusterHeapOffset = bb.getInt(88).toLong() and 0xffff_ffffL
        clusterCount = bb.getInt(92).toLong() and 0xffff_ffffL
        rootCluster = bb.getInt(96).toLong() and 0xffff_ffffL
        volumeLabel = readVolumeLabel()
    }

    override fun listDirectory(path: String): List<VolumeEntry> {
        val normalized = path.trim().trim('/')
        var currentCluster = rootCluster
        var noFatChain = false
        if (normalized.isNotEmpty()) {
            for (segment in normalized.split('/').filter { it.isNotEmpty() }) {
                val entries = readDirectory(currentCluster, noFatChain, "", includeDeleted = false)
                val next = entries.firstOrNull { it.entry.isDirectory && it.entry.name.equals(segment, ignoreCase = true) }
                    ?: throw IOException("Directory not found: $path")
                currentCluster = next.entry.startClusterOrRecord
                noFatChain = next.noFatChain
            }
        }
        return readDirectory(currentCluster, noFatChain, normalized, includeDeleted = false)
            .map { it.entry }
            .sortedWith(compareByDescending<VolumeEntry> { it.isDirectory }.thenBy { it.name.lowercase() })
    }

    override fun listDeletedFiles(maxEntries: Int, cancellationToken: CancellationToken): List<VolumeEntry> {
        val found = mutableListOf<VolumeEntry>()
        val queue = ArrayDeque<Triple<Long, Boolean, String>>()
        val visited = HashSet<Long>()
        queue.add(Triple(rootCluster, false, ""))

        while (queue.isNotEmpty() && found.size < maxEntries) {
            cancellationToken.throwIfCancelled()
            val (cluster, noChain, dirPath) = queue.removeFirst()
            if (!visited.add(cluster)) continue
            val entries = readDirectory(cluster, noChain, dirPath, includeDeleted = true)
            for (item in entries) {
                val e = item.entry
                if (e.isDeleted && !e.isDirectory && e.sizeBytes > 0L && e.startClusterOrRecord >= 2L) {
                    found += e
                    if (found.size >= maxEntries) break
                } else if (!e.isDeleted && e.isDirectory && e.startClusterOrRecord >= 2L) {
                    queue.add(Triple(e.startClusterOrRecord, item.noFatChain, e.path))
                }
            }
        }
        return found
    }

    override fun readFile(entry: VolumeEntry, output: OutputStream, cancellationToken: CancellationToken) {
        require(!entry.isDirectory) { "Cannot read directory as file: ${entry.path}" }
        if (entry.sizeBytes <= 0L) return

        val noFatChain = (entry.id and FLAG_NO_FAT_CHAIN) != 0L || entry.isDeleted
        val needed = ((entry.sizeBytes + clusterSize - 1L) / clusterSize.toLong()).toInt()
        val chain = if (noFatChain) {
            (0 until needed).map { entry.startClusterOrRecord + it.toLong() }
                .filter { it in 2L until (clusterCount + 2L) }
        } else {
            followFatChain(entry.startClusterOrRecord, needed + 1)
        }

        var remaining = entry.sizeBytes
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

    private fun readVolumeLabel(): String? {
        val bytes = readCluster(rootCluster)
        var off = 0
        while (off + 32 <= bytes.size) {
            val type = bytes[off].toInt() and 0xff
            if (type == 0x00) break
            if (type == 0x83) {
                val charCount = (bytes[off + 1].toInt() and 0xff).coerceIn(0, 11)
                if (charCount == 0) return null
                return bytes.copyOfRange(off + 2, off + 2 + charCount * 2).toString(Charsets.UTF_16LE)
            }
            off += 32
        }
        return null
    }

    private fun readDirectory(
        startCluster: Long,
        noFatChain: Boolean,
        parentPath: String,
        includeDeleted: Boolean,
    ): List<InternalEntry> {
        val chain = if (noFatChain) {
            listOf(startCluster)
        } else {
            followFatChain(startCluster, 4096)
        }
        val allBytes = ByteArray(chain.size * clusterSize)
        chain.forEachIndexed { idx, c ->
            readCluster(c).copyInto(allBytes, idx * clusterSize)
        }

        val entries = mutableListOf<InternalEntry>()
        var off = 0
        while (off + 32 <= allBytes.size) {
            val type = allBytes[off].toInt() and 0xff
            if (type == 0x00) break

            val isActiveFile = type == 0x85
            val isDeletedFile = type == 0x05
            if (!isActiveFile && !(includeDeleted && isDeletedFile)) {
                off += 32
                continue
            }

            val secondaryCount = allBytes[off + 1].toInt() and 0xff
            if (secondaryCount < 2 || off + (1 + secondaryCount) * 32 > allBytes.size) {
                off += 32
                continue
            }

            val attrs = (allBytes[off + 4].toInt() and 0xff) or ((allBytes[off + 5].toInt() and 0xff) shl 8)
            val isDir = (attrs and 0x0010) != 0

            val streamOff = off + 32
            val streamType = allBytes[streamOff].toInt() and 0xff
            val expectedStream = if (isActiveFile) 0xC0 else 0x40
            val expectedName = if (isActiveFile) 0xC1 else 0x41
            if (streamType != expectedStream) {
                off += 32
                continue
            }

            val secondaryFlags = allBytes[streamOff + 1].toInt() and 0xff
            val entryNoFatChain = (secondaryFlags and 0x02) != 0
            val nameLen = allBytes[streamOff + 3].toInt() and 0xff
            val sbb = ByteBuffer.wrap(allBytes, streamOff, 32).slice().order(ByteOrder.LITTLE_ENDIAN)
            val dataLen = sbb.getLong(8)
            val firstCluster = sbb.getInt(20).toLong() and 0xffff_ffffL

            val nameBuilder = StringBuilder(nameLen)
            for (k in 2..secondaryCount) {
                val nameOff = off + k * 32
                if ((allBytes[nameOff].toInt() and 0xff) != expectedName) break
                val rawChars = allBytes.copyOfRange(nameOff + 2, nameOff + 32).toString(Charsets.UTF_16LE)
                nameBuilder.append(rawChars)
            }
            val name = nameBuilder.toString().take(nameLen).trimEnd('\u0000')
            if (name.isNotEmpty()) {
                val fullPath = if (parentPath.isEmpty()) name else "$parentPath/$name"
                val encodedId = firstCluster or (if (entryNoFatChain) FLAG_NO_FAT_CHAIN else 0L)
                entries += InternalEntry(
                    entry = VolumeEntry(
                        path = fullPath,
                        name = name,
                        isDirectory = isDir,
                        sizeBytes = if (isDir) 0L else dataLen.coerceAtLeast(0L),
                        isDeleted = isDeletedFile,
                        id = encodedId,
                        startClusterOrRecord = firstCluster,
                    ),
                    noFatChain = entryNoFatChain,
                )
            }
            off += (1 + secondaryCount) * 32
        }
        return entries
    }

    private fun followFatChain(startCluster: Long, maxClusters: Int): List<Long> {
        val list = mutableListOf<Long>()
        val seen = HashSet<Long>()
        var current = startCluster
        while (current in 2L until (clusterCount + 2L) && list.size < maxClusters && seen.add(current)) {
            list += current
            val next = readFatEntry(current)
            if (next >= 0xffff_fff8L || next < 2L) break
            current = next
        }
        return list
    }

    private fun readFatEntry(cluster: Long): Long {
        val offset = (partitionStartLba + fatOffset) * bytesPerSector.toLong() + cluster * 4L
        val raw = ReadOnlyVolumeOpener.readBytes(device, offset, 4)
        return ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xffff_ffffL
    }

    private fun readCluster(cluster: Long): ByteArray {
        val lba = partitionStartLba + clusterHeapOffset + (cluster - 2L) * sectorsPerCluster.toLong()
        return ReadOnlyVolumeOpener.readBytes(device, lba * bytesPerSector.toLong(), clusterSize)
    }

    private companion object {
        const val FLAG_NO_FAT_CHAIN = 1L shl 62
    }
}
