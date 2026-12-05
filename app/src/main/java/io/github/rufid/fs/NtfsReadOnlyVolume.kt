package io.github.rufid.fs

import io.github.rufid.core.CancellationToken
import io.github.rufid.core.SeekableBlockDevice
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Pure-Kotlin strictly read-only NTFS volume browser and deleted-file recovery
 * engine operating directly over [SeekableBlockDevice] (no root, no FUSE, no
 * copying multi-GB USB drives to phone storage).
 *
 * Parses VBR -> `$MFT` data runs -> USA fixups -> `$FILE_NAME` (0x30),
 * `$VOLUME_NAME` (0x60), and resident/non-resident `$DATA` (0x80).
 */
class NtfsReadOnlyVolume(
    private val device: SeekableBlockDevice,
    override val partitionStartLba: Long,
    private val maxMftRecordsToScan: Int = 65_536,
) : ReadOnlyVolume {
    override val fileSystem: String = "NTFS"
    override val volumeLabel: String?

    private val bytesPerSector: Int
    private val sectorsPerCluster: Int
    private val clusterSize: Int
    private val mftRecordSize: Int
    private val totalClusters: Long
    private val mftDataRuns: List<DataRun>
    private val mftTotalRecords: Long

    data class DataRun(
        val clusterCount: Long,
        /** Logical cluster number, or `-1L` for sparse/zero runs. */
        val startLcn: Long,
    )

    private data class ParsedMftRecord(
        val recordNumber: Long,
        val inUse: Boolean,
        val isDirectory: Boolean,
        val parentRecord: Long,
        val name: String,
        val dataSize: Long,
        val residentData: ByteArray?,
        val dataRuns: List<DataRun>,
    )

    init {
        val boot = ReadOnlyVolumeOpener.readSector(device, partitionStartLba)
        val oem = boot.copyOfRange(3, 11).toString(Charsets.US_ASCII)
        if (oem != "NTFS    ") {
            throw IOException("Not an NTFS boot sector at LBA $partitionStartLba.")
        }
        val bb = ByteBuffer.wrap(boot).order(ByteOrder.LITTLE_ENDIAN)
        bytesPerSector = bb.getShort(11).toInt() and 0xffff
        sectorsPerCluster = boot[13].toInt() and 0xff
        clusterSize = bytesPerSector * sectorsPerCluster
        val totalSectors = bb.getLong(40)
        totalClusters = if (sectorsPerCluster > 0) totalSectors / sectorsPerCluster.toLong() else 0L
        val mftStartCluster = bb.getLong(48)
        val rawClustersPerMft = boot[64].toInt() // signed
        mftRecordSize = if (rawClustersPerMft < 0) {
            1 shl (-rawClustersPerMft)
        } else {
            rawClustersPerMft * clusterSize
        }
        require(mftRecordSize in 512..65536) { "Unsupported NTFS MFT record size: $mftRecordSize" }

        // Read MFT record 0 ($MFT) to extract the complete $MFT runlist
        val mft0Raw = ReadOnlyVolumeOpener.readBytes(
            device,
            partitionStartLba * bytesPerSector.toLong() + mftStartCluster * clusterSize.toLong(),
            mftRecordSize,
        )
        val mft0 = parseMftRecord(0L, mft0Raw)
            ?: throw IOException("Invalid NTFS \$MFT record 0 at cluster $mftStartCluster.")
        mftDataRuns = mft0.dataRuns.ifEmpty {
            listOf(DataRun(clusterCount = 1L, startLcn = mftStartCluster))
        }
        mftTotalRecords = (mft0.dataSize / mftRecordSize.toLong()).coerceAtLeast(16L)
        volumeLabel = readVolumeNameRecord()
    }

    override fun listDirectory(path: String): List<VolumeEntry> {
        val records = scanMftRecords(includeDeleted = false, CancellationToken.None)
        val byRecord = records.associateBy { it.recordNumber }
        val childrenByParent = records.groupBy { it.parentRecord }

        val normalized = path.trim().trim('/')
        var currentDirRecord = ROOT_RECORD
        if (normalized.isNotEmpty()) {
            for (segment in normalized.split('/').filter { it.isNotEmpty() }) {
                val child = childrenByParent[currentDirRecord]
                    ?.firstOrNull { it.isDirectory && it.name.equals(segment, ignoreCase = true) }
                    ?: throw IOException("NTFS directory not found: $path")
                currentDirRecord = child.recordNumber
            }
        }

        val children = childrenByParent[currentDirRecord].orEmpty()
        return children
            .filter { it.recordNumber != currentDirRecord }
            .map { rec ->
                val fullPath = if (normalized.isEmpty()) rec.name else "$normalized/${rec.name}"
                VolumeEntry(
                    path = fullPath,
                    name = rec.name,
                    isDirectory = rec.isDirectory,
                    sizeBytes = if (rec.isDirectory) 0L else rec.dataSize,
                    isDeleted = false,
                    id = rec.recordNumber,
                    startClusterOrRecord = rec.recordNumber,
                )
            }
            .sortedWith(compareByDescending<VolumeEntry> { it.isDirectory }.thenBy { it.name.lowercase() })
            .also { _ -> byRecord.size }
    }

    override fun listDeletedFiles(maxEntries: Int, cancellationToken: CancellationToken): List<VolumeEntry> {
        val all = scanMftRecords(includeDeleted = true, cancellationToken)
        val byRec = all.associateBy { it.recordNumber }
        val result = mutableListOf<VolumeEntry>()

        for (rec in all) {
            if (!rec.inUse && !rec.isDirectory && rec.dataSize > 0L && (rec.residentData != null || rec.dataRuns.isNotEmpty())) {
                val path = reconstructPath(rec, byRec)
                result += VolumeEntry(
                    path = path,
                    name = rec.name,
                    isDirectory = false,
                    sizeBytes = rec.dataSize,
                    isDeleted = true,
                    id = rec.recordNumber,
                    startClusterOrRecord = rec.recordNumber,
                )
                if (result.size >= maxEntries) break
            }
        }
        return result
    }

    override fun readFile(entry: VolumeEntry, output: OutputStream, cancellationToken: CancellationToken) {
        require(!entry.isDirectory) { "Cannot read NTFS directory as file: ${entry.path}" }
        val raw = readMftRecordBytes(entry.startClusterOrRecord)
            ?: throw IOException("MFT record ${entry.startClusterOrRecord} out of range.")
        val rec = parseMftRecord(entry.startClusterOrRecord, raw)
            ?: throw IOException("Failed to parse MFT record ${entry.startClusterOrRecord}.")

        if (rec.residentData != null) {
            output.write(rec.residentData)
            output.flush()
            return
        }

        var remaining = rec.dataSize
        val zeroCluster = ByteArray(clusterSize)
        val partitionBaseBytes = partitionStartLba * bytesPerSector.toLong()
        for (run in rec.dataRuns) {
            var c = 0L
            while (c < run.clusterCount && remaining > 0L) {
                cancellationToken.throwIfCancelled()
                val toWrite = minOf(remaining, clusterSize.toLong()).toInt()
                if (run.startLcn < 0L) {
                    output.write(zeroCluster, 0, toWrite)
                } else {
                    val lcn = run.startLcn + c
                    if (lcn >= totalClusters && totalClusters > 0L) {
                        throw IOException("NTFS data run references cluster $lcn beyond volume ($totalClusters).")
                    }
                    val data = ReadOnlyVolumeOpener.readBytes(device, partitionBaseBytes + lcn * clusterSize.toLong(), clusterSize)
                    output.write(data, 0, toWrite)
                }
                remaining -= toWrite
                c++
            }
            if (remaining <= 0L) break
        }
        output.flush()
    }

    private fun readVolumeNameRecord(): String? {
        val raw = readMftRecordBytes(3L) ?: return null // $Volume
        val fixed = applyFixup(raw) ?: return null
        val bb = ByteBuffer.wrap(fixed).order(ByteOrder.LITTLE_ENDIAN)
        var off = bb.getShort(20).toInt() and 0xffff
        while (off + 16 <= fixed.size) {
            val attrType = bb.getInt(off)
            if (attrType == -1 || attrType == 0) break
            val attrLen = bb.getInt(off + 4)
            if (attrLen <= 0 || off + attrLen > fixed.size) break
            if (attrType == ATTR_VOLUME_NAME && fixed[off + 8].toInt() == 0) {
                val valLen = bb.getInt(off + 16)
                val valOff = bb.getShort(off + 20).toInt() and 0xffff
                if (valLen > 0 && off + valOff + valLen <= fixed.size) {
                    return fixed.copyOfRange(off + valOff, off + valOff + valLen).toString(Charsets.UTF_16LE).trim()
                }
            }
            off += attrLen
        }
        return null
    }

    private fun scanMftRecords(includeDeleted: Boolean, cancellationToken: CancellationToken): List<ParsedMftRecord> {
        val limit = minOf(mftTotalRecords, maxMftRecordsToScan.toLong())
        val list = mutableListOf<ParsedMftRecord>()
        for (recNum in FIRST_USER_RECORD until limit) {
            cancellationToken.throwIfCancelled()
            val raw = readMftRecordBytes(recNum) ?: break
            val parsed = parseMftRecord(recNum, raw) ?: continue
            if (!parsed.inUse && !includeDeleted) continue
            if (parsed.name.isEmpty() || parsed.name.startsWith("$")) continue
            list += parsed
        }
        return list
    }

    private fun readMftRecordBytes(recordNumber: Long): ByteArray? {
        val byteOffsetInMft = recordNumber * mftRecordSize.toLong()
        var currentMftOffset = 0L
        val partitionBase = partitionStartLba * bytesPerSector.toLong()

        for (run in mftDataRuns) {
            val runBytes = run.clusterCount * clusterSize.toLong()
            if (byteOffsetInMft < currentMftOffset + runBytes) {
                if (run.startLcn < 0L) return null
                val offsetInRun = byteOffsetInMft - currentMftOffset
                val diskOffset = partitionBase + run.startLcn * clusterSize.toLong() + offsetInRun
                return ReadOnlyVolumeOpener.readBytes(device, diskOffset, mftRecordSize)
            }
            currentMftOffset += runBytes
        }
        return null
    }

    private fun parseMftRecord(recordNumber: Long, raw: ByteArray): ParsedMftRecord? {
        val bytes = applyFixup(raw) ?: return null
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val flags = bb.getShort(22).toInt() and 0xffff
        val inUse = (flags and 0x0001) != 0
        val isDir = (flags and 0x0002) != 0

        var bestName = ""
        var bestNamespace = -1
        var parentRecord = ROOT_RECORD
        var dataSize = 0L
        var residentData: ByteArray? = null
        var dataRuns: List<DataRun> = emptyList()

        var off = bb.getShort(20).toInt() and 0xffff
        while (off + 16 <= bytes.size) {
            val attrType = bb.getInt(off)
            if (attrType == -1 || attrType == 0) break
            val attrLen = bb.getInt(off + 4)
            if (attrLen < 16 || off + attrLen > bytes.size) break
            val nonResident = bytes[off + 8].toInt() and 0xff
            val nameLen = bytes[off + 9].toInt() and 0xff

            if (attrType == ATTR_FILE_NAME && nonResident == 0) {
                val valLen = bb.getInt(off + 16)
                val valOff = bb.getShort(off + 20).toInt() and 0xffff
                val base = off + valOff
                if (valLen >= 66 && base + 66 <= off + attrLen) {
                    val parentRef = readLe48(bytes, base)
                    val fnChars = bytes[base + 64].toInt() and 0xff
                    val namespace = bytes[base + 65].toInt() and 0xff
                    val nameByteEnd = base + 66 + fnChars * 2
                    if (nameByteEnd <= off + attrLen) {
                        val decoded = bytes.copyOfRange(base + 66, nameByteEnd).toString(Charsets.UTF_16LE)
                        // Prefer Win32(1) / Win32&DOS(3) / POSIX(0) over pure DOS(2) short names
                        val score = when (namespace) {
                            1, 3 -> 3
                            0 -> 2
                            else -> 1
                        }
                        if (score > bestNamespace) {
                            bestNamespace = score
                            bestName = decoded
                            parentRecord = parentRef
                        }
                    }
                }
            } else if (attrType == ATTR_DATA && nameLen == 0) {
                if (nonResident == 0) {
                    val valLen = bb.getInt(off + 16)
                    val valOff = bb.getShort(off + 20).toInt() and 0xffff
                    if (valLen >= 0 && off + valOff + valLen <= off + attrLen) {
                        dataSize = valLen.toLong()
                        residentData = bytes.copyOfRange(off + valOff, off + valOff + valLen)
                    }
                } else if (off + 56 <= off + attrLen) {
                    val runOff = bb.getShort(off + 32).toInt() and 0xffff
                    dataSize = bb.getLong(off + 48).coerceAtLeast(0L)
                    if (runOff in 32 until attrLen) {
                        dataRuns = decodeDataRuns(bytes, off + runOff, off + attrLen)
                    }
                }
            }
            off += attrLen
        }

        return ParsedMftRecord(
            recordNumber = recordNumber,
            inUse = inUse,
            isDirectory = isDir,
            parentRecord = parentRecord,
            name = bestName,
            dataSize = dataSize,
            residentData = residentData,
            dataRuns = dataRuns,
        )
    }

    private fun applyFixup(raw: ByteArray): ByteArray? {
        if (raw.size < 48) return null
        if (raw[0] != 'F'.code.toByte() || raw[1] != 'I'.code.toByte() || raw[2] != 'L'.code.toByte() || raw[3] != 'E'.code.toByte()) {
            return null
        }
        val copy = raw.copyOf()
        val bb = ByteBuffer.wrap(copy).order(ByteOrder.LITTLE_ENDIAN)
        val usaOffset = bb.getShort(4).toInt() and 0xffff
        val usaCount = bb.getShort(6).toInt() and 0xffff
        if (usaCount < 2 || usaOffset + usaCount * 2 > copy.size) return copy

        val usnLo = copy[usaOffset]
        val usnHi = copy[usaOffset + 1]
        for (i in 1 until usaCount) {
            val sectorEnd = i * bytesPerSector - 2
            if (sectorEnd + 2 > copy.size) break
            if (copy[sectorEnd] == usnLo && copy[sectorEnd + 1] == usnHi) {
                copy[sectorEnd] = copy[usaOffset + i * 2]
                copy[sectorEnd + 1] = copy[usaOffset + i * 2 + 1]
            }
        }
        return copy
    }

    private fun reconstructPath(rec: ParsedMftRecord, all: Map<Long, ParsedMftRecord>): String {
        val parts = mutableListOf(rec.name)
        var parent = rec.parentRecord
        var depth = 0
        while (parent != ROOT_RECORD && depth < 32) {
            val p = all[parent] ?: break
            parts.add(0, p.name)
            if (p.parentRecord == parent) break
            parent = p.parentRecord
            depth++
        }
        return parts.joinToString("/")
    }

    private fun readLe48(bytes: ByteArray, offset: Int): Long {
        var v = 0L
        for (i in 0 until 6) {
            v = v or ((bytes[offset + i].toLong() and 0xffL) shl (8 * i))
        }
        return v
    }

    companion object {
        private const val ROOT_RECORD = 5L
        private const val FIRST_USER_RECORD = 16L
        private const val ATTR_FILE_NAME = 0x30
        private const val ATTR_VOLUME_NAME = 0x60
        private const val ATTR_DATA = 0x80

        fun decodeDataRuns(bytes: ByteArray, start: Int, end: Int): List<DataRun> {
            val runs = mutableListOf<DataRun>()
            var pos = start
            var currentLcn = 0L
            while (pos < end) {
                val header = bytes[pos++].toInt() and 0xff
                if (header == 0) break
                val lenBytes = header and 0x0f
                val offBytes = (header ushr 4) and 0x0f
                if (lenBytes == 0 || lenBytes > 8 || offBytes > 8 || pos + lenBytes + offBytes > end) break

                var clusterCount = 0L
                for (i in 0 until lenBytes) {
                    clusterCount = clusterCount or ((bytes[pos + i].toLong() and 0xffL) shl (8 * i))
                }
                pos += lenBytes

                if (offBytes == 0) {
                    runs += DataRun(clusterCount = clusterCount, startLcn = -1L)
                } else {
                    var delta = 0L
                    for (i in 0 until offBytes) {
                        delta = delta or ((bytes[pos + i].toLong() and 0xffL) shl (8 * i))
                    }
                    // Sign-extend delta
                    val signBit = 1L shl (offBytes * 8 - 1)
                    if ((delta and signBit) != 0L) {
                        delta = delta or (-1L shl (offBytes * 8))
                    }
                    pos += offBytes
                    currentLcn += delta
                    runs += DataRun(clusterCount = clusterCount, startLcn = currentLcn)
                }
            }
            return runs
        }
    }
}
