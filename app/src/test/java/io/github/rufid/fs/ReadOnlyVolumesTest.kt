package io.github.rufid.fs

import io.github.rufid.core.ByteArraySeekableByteSource
import io.github.rufid.core.MinimalIso9660Image
import io.github.rufid.core.SeekableBlockDevice
import io.github.rufid.core.WindowsIsoExtractor
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadOnlyVolumesTest {

    @Test
    fun browsesFat32TreeAndRecoversDeletedEntry() {
        val bootPayload = "WINDOWS-BOOTMGR-DATA".toByteArray()
        val wimPayload = ByteArray(1536) { (it % 211).toByte() }
        val iso = MinimalIso9660Image()
            .file("bootmgr", bootPayload)
            .file("efi/boot/bootx64.efi", byteArrayOf(0x4D, 0x5A, 0x90.toByte(), 0x00))
            .file("sources/install.wim", wimPayload)
            .build()
        val device = MemDevice(96L * 1024 * 1024)
        WindowsIsoExtractor(device).write(ByteArraySeekableByteSource(iso), "Win11_English_x64.iso") {}

        val parts = ReadOnlyVolumeOpener.discoverPartitions(device)
        assertEquals(1, parts.size)
        assertEquals("FAT32", parts[0].fileSystem)

        val vol = ReadOnlyVolumeOpener.open(device, parts[0].startLba)
        val root = vol.listDirectory("")
        assertTrue(root.any { it.name.equals("bootmgr", ignoreCase = true) && !it.isDirectory })
        assertTrue(root.any { it.name.equals("sources", ignoreCase = true) && it.isDirectory })

        val sources = vol.listDirectory("sources")
        val wimEntry = sources.single { it.name.equals("install.wim", ignoreCase = true) }
        val out = ByteArrayOutputStream()
        vol.readFile(wimEntry, out)
        assertArrayEquals(wimPayload, out.toByteArray())

        // Simulate deleting BOOTMGR by setting its directory entry first byte to 0xE5
        val boot = ReadOnlyVolumeOpener.readSector(device, parts[0].startLba)
        val bb = ByteBuffer.wrap(boot).order(ByteOrder.LITTLE_ENDIAN)
        val reserved = bb.getShort(14).toInt() and 0xffff
        val spf = bb.getInt(36).toLong() and 0xffff_ffffL
        val rootByteOff = ((parts[0].startLba + reserved + 2L * spf) * 512L).toInt()
        var marked = false
        for (slot in 0 until 16) {
            val o = rootByteOff + slot * 32
            val sfn = device.bytes.copyOfRange(o, o + 7).toString(Charsets.US_ASCII)
            if (sfn == "BOOTMGR") {
                device.bytes[o] = 0xE5.toByte()
                marked = true
                break
            }
        }
        assertTrue(marked)

        val deleted = vol.listDeletedFiles()
        assertEquals(1, deleted.size)
        assertEquals("_OOTMGR", deleted[0].name)
        val recovered = ByteArrayOutputStream()
        vol.readFile(deleted[0], recovered)
        assertArrayEquals(bootPayload, recovered.toByteArray())
    }

    @Test
    fun decodesNtfsVolumeBrowseResidentNonResidentAndDeletedMftRecords() {
        val clusterSize = 4096
        val disk = MemDevice(4L * 1024 * 1024)
        val startLba = 0L

        // Build synthetic NTFS VBR at LBA 0
        val vbr = ByteBuffer.wrap(disk.bytes, 0, 512).order(ByteOrder.LITTLE_ENDIAN)
        "NTFS    ".toByteArray().copyInto(disk.bytes, 3)
        vbr.putShort(11, 512) // bytesPerSector
        disk.bytes[13] = 8 // 8 sectors/cluster = 4096 bytes
        vbr.putLong(40, (disk.sizeBytes / 512L)) // totalSectors
        vbr.putLong(48, 4L) // $MFT starts at cluster 4
        disk.bytes[64] = (-10).toByte() // 2^10 = 1024-byte MFT records
        disk.bytes[510] = 0x55
        disk.bytes[511] = 0xAA.toByte()

        val mftBase = 4 * clusterSize // cluster 4 -> 32 records in 8 clusters (clusters 4..11)

        // Record 0 ($MFT): non-resident $DATA covering clusters 4..11 (8 clusters = 32768 bytes = 32 records)
        writeMftRecord(
            disk.bytes,
            mftBase + 0 * 1024,
            inUse = true,
            isDir = false,
            attrs = listOf(
                nonResidentDataAttr(dataSize = 32768L, runBytes = byteArrayOf(0x11, 0x08, 0x04, 0x00)),
            ),
        )

        // Record 3 ($Volume): $VOLUME_NAME "MYNTFS"
        writeMftRecord(
            disk.bytes,
            mftBase + 3 * 1024,
            inUse = true,
            isDir = false,
            attrs = listOf(residentAttr(0x60, "MYNTFS".toByteArray(Charsets.UTF_16LE))),
        )

        // Record 16: Directory "docs" under root (5)
        writeMftRecord(
            disk.bytes,
            mftBase + 16 * 1024,
            inUse = true,
            isDir = true,
            attrs = listOf(fileNameAttr(parentRecord = 5L, name = "docs")),
        )

        // Record 17: Active resident file "docs/note.txt"
        val noteBytes = "Hello from pure-Kotlin NTFS!".toByteArray()
        writeMftRecord(
            disk.bytes,
            mftBase + 17 * 1024,
            inUse = true,
            isDir = false,
            attrs = listOf(
                fileNameAttr(parentRecord = 16L, name = "note.txt"),
                residentAttr(0x80, noteBytes),
            ),
        )

        // Record 18: Deleted non-resident file "docs/photo.bin" stored in cluster 20 (6000 bytes)
        val photoBytes = ByteArray(6000) { (it * 13 and 0xff).toByte() }
        photoBytes.copyInto(disk.bytes, 20 * clusterSize)
        writeMftRecord(
            disk.bytes,
            mftBase + 18 * 1024,
            inUse = false, // DELETED!
            isDir = false,
            attrs = listOf(
                fileNameAttr(parentRecord = 16L, name = "photo.bin"),
                // run: length=2 clusters, offset=+20 (0x14) -> header 0x11, count 0x02, offset 0x14, end 0x00
                nonResidentDataAttr(dataSize = 6000L, runBytes = byteArrayOf(0x11, 0x02, 0x14, 0x00)),
            ),
        )

        val vol = NtfsReadOnlyVolume(disk, startLba)
        assertEquals("MYNTFS", vol.volumeLabel)

        val rootEntries = vol.listDirectory("")
        assertEquals(listOf("docs"), rootEntries.map { it.name })
        assertTrue(rootEntries[0].isDirectory)

        val docsEntries = vol.listDirectory("docs")
        assertEquals(listOf("note.txt"), docsEntries.map { it.name })
        val noteOut = ByteArrayOutputStream()
        vol.readFile(docsEntries[0], noteOut)
        assertArrayEquals(noteBytes, noteOut.toByteArray())

        val deleted = vol.listDeletedFiles()
        assertEquals(1, deleted.size)
        assertEquals("docs/photo.bin", deleted[0].path)
        assertEquals(6000L, deleted[0].sizeBytes)
        val photoOut = ByteArrayOutputStream()
        vol.readFile(deleted[0], photoOut)
        assertArrayEquals(photoBytes, photoOut.toByteArray())
    }

    @Test
    fun decodesNegativeAndSparseNtfsDataRuns() {
        // Run 1: count=2, delta=+10 -> LCN 10..11
        // Run 2: count=3, sparse (offBytes=0) -> LCN -1
        // Run 3: count=1, delta=-4 (0xFC signed byte) -> LCN 6
        val runs = NtfsReadOnlyVolume.decodeDataRuns(
            byteArrayOf(0x11, 0x02, 0x0A, 0x01, 0x03, 0x11, 0x01, 0xFC.toByte(), 0x00),
            0,
            9,
        )
        assertEquals(3, runs.size)
        assertEquals(NtfsReadOnlyVolume.DataRun(2L, 10L), runs[0])
        assertEquals(NtfsReadOnlyVolume.DataRun(3L, -1L), runs[1])
        assertEquals(NtfsReadOnlyVolume.DataRun(1L, 6L), runs[2])
    }

    private fun writeMftRecord(
        disk: ByteArray,
        offset: Int,
        inUse: Boolean,
        isDir: Boolean,
        attrs: List<ByteArray>,
    ) {
        val rec = ByteArray(1024)
        "FILE".toByteArray().copyInto(rec, 0)
        val bb = ByteBuffer.wrap(rec).order(ByteOrder.LITTLE_ENDIAN)
        bb.putShort(4, 48) // USA offset
        bb.putShort(6, 3) // USA count (USN + 2 sectors)
        bb.putShort(20, 56) // first attribute offset
        var flags = 0
        if (inUse) flags = flags or 0x01
        if (isDir) flags = flags or 0x02
        bb.putShort(22, flags.toShort())

        var pos = 56
        for (a in attrs) {
            a.copyInto(rec, pos)
            pos += a.size
        }
        bb.putInt(pos, -1) // end marker 0xFFFFFFFF

        // Apply USA fixup simulation (USN = 0x1234)
        rec[48] = 0x34; rec[49] = 0x12
        rec[50] = rec[510]; rec[51] = rec[511]
        rec[52] = rec[1022]; rec[53] = rec[1023]
        rec[510] = 0x34; rec[511] = 0x12
        rec[1022] = 0x34; rec[1023] = 0x12

        rec.copyInto(disk, offset)
    }

    private fun residentAttr(type: Int, payload: ByteArray): ByteArray {
        val len = ((24 + payload.size + 7) / 8) * 8
        val buf = ByteArray(len)
        val bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(0, type)
        bb.putInt(4, len)
        buf[8] = 0 // resident
        bb.putInt(16, payload.size)
        bb.putShort(20, 24)
        payload.copyInto(buf, 24)
        return buf
    }

    private fun fileNameAttr(parentRecord: Long, name: String): ByteArray {
        val utf16 = name.toByteArray(Charsets.UTF_16LE)
        val body = ByteArray(66 + utf16.size)
        for (i in 0 until 6) {
            body[i] = ((parentRecord ushr (8 * i)) and 0xffL).toByte()
        }
        body[64] = name.length.toByte()
        body[65] = 1 // Win32 namespace
        utf16.copyInto(body, 66)
        return residentAttr(0x30, body)
    }

    private fun nonResidentDataAttr(dataSize: Long, runBytes: ByteArray): ByteArray {
        val len = ((64 + runBytes.size + 7) / 8) * 8
        val buf = ByteArray(len)
        val bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(0, 0x80)
        bb.putInt(4, len)
        buf[8] = 1 // non-resident
        bb.putShort(32, 64) // data runs offset
        bb.putLong(48, dataSize)
        runBytes.copyInto(buf, 64)
        return buf
    }

    private class MemDevice(override val sizeBytes: Long) : SeekableBlockDevice {
        override val blockSize: Int = 512
        val bytes = ByteArray(sizeBytes.toInt())
        private var pos = 0

        override fun seek(byteOffset: Long) { pos = byteOffset.toInt() }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            bytes.copyInto(buffer, offset, pos, pos + length)
            pos += length
            return length
        }
        override fun write(buffer: ByteArray, offset: Int, length: Int) {
            buffer.copyInto(bytes, pos, offset, offset + length)
            pos += length
        }
        override fun flush() = Unit
        override fun close() = Unit
    }
}
