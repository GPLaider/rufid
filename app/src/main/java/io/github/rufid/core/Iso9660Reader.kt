package io.github.rufid.core

import java.io.Closeable
import java.io.IOException

interface SeekableByteSource {
    val sizeBytes: Long
    fun readAt(byteOffset: Long, buffer: ByteArray, offset: Int, length: Int): Int
}

class ByteArraySeekableByteSource(
    private val bytes: ByteArray,
) : SeekableByteSource {
    override val sizeBytes: Long = bytes.size.toLong()

    override fun readAt(byteOffset: Long, buffer: ByteArray, offset: Int, length: Int): Int {
        if (byteOffset >= bytes.size) return -1
        val start = byteOffset.toInt()
        val available = bytes.size - start
        val count = minOf(length, available)
        bytes.copyInto(buffer, offset, start, start + count)
        return count
    }
}

data class Iso9660File(
    val path: String,
    val extentSector: Int,
    val size: Long,
)

class ExtractableIsoFile(
    val path: String,
    val size: Long,
    private val reader: (fileOffset: Long, buffer: ByteArray, outputOffset: Int, length: Int) -> Int,
    private val onClose: () -> Unit = {},
) : Closeable {
    fun readAt(fileOffset: Long, buffer: ByteArray, outputOffset: Int, length: Int): Int =
        reader(fileOffset, buffer, outputOffset, length)

    override fun close() = onClose()
}

class Iso9660Reader(
    private val source: SeekableByteSource,
) {
    fun listFiles(preferJoliet: Boolean = false): List<Iso9660File> {
        val primary = readSector(16)
        require(primary[0].toInt() == 1 && primary.decodeAscii(1, 5) == "CD001") {
            "Primary ISO9660 volume descriptor not found."
        }
        // 8.3 aliases can shorten Microsoft and the WIM names referenced by
        // the recovery BCD. Use a single Joliet tree when one is available.
        val joliet = if (preferJoliet) jolietDescriptor() else null
        val root = DirectoryRecord.parse(joliet ?: primary, 156)
        val files = mutableListOf<Iso9660File>()
        readDirectory(root, prefix = "", files, joliet != null, mutableSetOf())
        return files.sortedBy { it.path }
    }

    private fun jolietDescriptor(): ByteArray? {
        for (sector in 17 until 32) {
            if ((sector + 1L) * ISO_SECTOR_SIZE > source.sizeBytes) break
            val descriptor = readSector(sector)
            if (descriptor.decodeAscii(1, 5) != "CD001") break
            when (descriptor[0].toInt() and 0xff) {
                255 -> break
                2 -> if (descriptor.decodeAscii(88, 3) in setOf("%/@", "%/C", "%/E")) return descriptor
            }
        }
        return null
    }

    fun readFile(file: Iso9660File, buffer: ByteArray, fileOffset: Long, outputOffset: Int, length: Int): Int {
        if (fileOffset >= file.size) return -1
        val count = minOf(length.toLong(), file.size - fileOffset).toInt()
        readFully(file.extentSector.toLong() * ISO_SECTOR_SIZE + fileOffset, buffer, outputOffset, count)
        return count
    }

    private fun readDirectory(
        record: DirectoryRecord,
        prefix: String,
        files: MutableList<Iso9660File>,
        joliet: Boolean,
        visited: MutableSet<Int>,
    ) {
        require(record.isDirectory && record.size <= MAX_DIRECTORY_BYTES && visited.add(record.extentSector)) {
            "Invalid or repeated ISO directory: $prefix"
        }
        checkExtent(record)
        val bytes = ByteArray(record.size.toInt())
        readFully(record.extentSector.toLong() * ISO_SECTOR_SIZE, bytes, 0, bytes.size)
        var offset = 0
        while (offset < bytes.size) {
            val length = bytes[offset].toInt() and 0xff
            if (length == 0) {
                offset = ((offset / ISO_SECTOR_SIZE) + 1) * ISO_SECTOR_SIZE
                continue
            }
            val entry = DirectoryRecord.parse(bytes, offset, joliet)
            val name = normalizeEntryName(entry, joliet)
            if (name.isNotBlank() && name != "." && name != "..") {
                require('/' !in name && '\\' !in name) { "Invalid ISO file identifier." }
                val path = if (prefix.isBlank()) name else "$prefix/$name"
                if (entry.isDirectory) {
                    readDirectory(entry, path, files, joliet, visited)
                } else {
                    checkExtent(entry)
                    require(entry.flags and 0x80 == 0) { "Unsupported multi-extent ISO file: $path" }
                    files += Iso9660File(path = path, extentSector = entry.extentSector, size = entry.size)
                }
            }
            offset += length
        }
    }

    private fun checkExtent(record: DirectoryRecord) {
        val start = record.extentSector.toLong() * ISO_SECTOR_SIZE
        require(record.size == 0L || (start >= 0 && start + record.size <= source.sizeBytes)) {
            "ISO entry extends beyond the source image: ${record.name}"
        }
    }

    private fun readSector(sector: Int): ByteArray =
        ByteArray(ISO_SECTOR_SIZE).also { readFully(sector.toLong() * ISO_SECTOR_SIZE, it, 0, it.size) }

    private fun readFully(byteOffset: Long, buffer: ByteArray, offset: Int, length: Int) {
        var done = 0
        while (done < length) {
            val read = source.readAt(byteOffset + done, buffer, offset + done, length - done)
            if (read <= 0) throw IOException("ISO source ended early at ${byteOffset + done}")
            done += read
        }
    }

    private fun normalizeEntryName(entry: DirectoryRecord, joliet: Boolean): String =
        when (val name = entry.name) {
            "\u0000" -> "."
            "\u0001" -> ".."
            else -> {
                val identifier = if (joliet) name.removeSuffix(";1") else name.substringBefore(';').lowercase()
                // ISO 9660 can encode an empty file extension as a dot, e.g. BOOTMGR.;1.
                if (joliet || entry.isDirectory) identifier else identifier.removeSuffix(".")
            }
        }

    private data class DirectoryRecord(
        val extentSector: Int,
        val size: Long,
        val flags: Int,
        val name: String,
    ) {
        val isDirectory: Boolean
            get() = flags and 0x02 != 0

        companion object {
            fun parse(bytes: ByteArray, offset: Int, joliet: Boolean = false): DirectoryRecord {
                val length = bytes[offset].toInt() and 0xff
                require(length >= 34 && offset + length <= bytes.size) { "Invalid ISO directory record." }
                val nameLength = bytes[offset + 32].toInt() and 0xff
                require(nameLength in 1..(length - 33)) { "Invalid ISO file identifier length." }
                val nameBytes = bytes.copyOfRange(offset + 33, offset + 33 + nameLength)
                // The current and parent special identifiers are single bytes in both trees.
                val name = if (joliet && nameLength > 1) {
                    require(nameLength % 2 == 0) { "Invalid Joliet file identifier." }
                    String(nameBytes, Charsets.UTF_16BE)
                } else {
                    nameBytes.decodeToString()
                }
                return DirectoryRecord(
                    extentSector = readLeInt(bytes, offset + 2),
                    size = readLeUInt(bytes, offset + 10),
                    flags = bytes[offset + 25].toInt() and 0xff,
                    name = name,
                )
            }

            private fun readLeInt(bytes: ByteArray, offset: Int): Int =
                (bytes[offset].toInt() and 0xff) or
                    ((bytes[offset + 1].toInt() and 0xff) shl 8) or
                    ((bytes[offset + 2].toInt() and 0xff) shl 16) or
                    ((bytes[offset + 3].toInt() and 0xff) shl 24)

            private fun readLeUInt(bytes: ByteArray, offset: Int): Long =
                (bytes[offset].toInt() and 0xff).toLong() or
                    ((bytes[offset + 1].toInt() and 0xff).toLong() shl 8) or
                    ((bytes[offset + 2].toInt() and 0xff).toLong() shl 16) or
                    ((bytes[offset + 3].toInt() and 0xff).toLong() shl 24)
        }
    }

    private fun ByteArray.decodeAscii(offset: Int, length: Int): String =
        copyOfRange(offset, offset + length).decodeToString()

    private companion object {
        const val ISO_SECTOR_SIZE = 2048
        const val MAX_DIRECTORY_BYTES = 16 * 1024 * 1024
    }
}
