package io.github.rufid.partition

import io.github.rufid.core.SeekableBlockDevice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MultiPartitionWriterTest {

    @Test
    fun formatsMultiPartitionGptDiskWithValidPrimaryAndBackupCrcs() {
        val diskBytes = 160L * 1024 * 1024
        val device = MemDevice(diskBytes)
        val plan = MultiPartitionPlanner.create(
            deviceSizeBytes = diskBytes,
            blockSize = 512,
            tableType = PartitionTableType.Gpt,
            specs = listOf(
                MultiPartitionSpec(FileSystemType.Fat16, label = "BOOTPART", sizeBytes = 32L * 1024 * 1024),
                MultiPartitionSpec(FileSystemType.ExFat, label = "DATAPART", sizeBytes = 120L * 1024 * 1024),
            ),
        )

        MultiPartitionFormatter(device).formatAll(plan) {}

        // Protective MBR
        assertEquals(0xEE.toByte(), device.bytes[446 + 4])
        assertEquals(0x55.toByte(), device.bytes[510])
        assertEquals(0xAA.toByte(), device.bytes[511])

        val geom = UefiGptCodec.geometry(diskBytes / 512L)
        val primaryHeader = device.bytes.copyOfRange(512, 1024)
        val primaryEntries = device.bytes.copyOfRange(1024, 1024 + UefiGptCodec.PARTITION_ARRAY_BYTES)
        val backupHeaderOff = (geom.backupHeaderLba * 512L).toInt()
        val backupEntriesOff = (geom.backupEntriesLba * 512L).toInt()
        val backupHeader = device.bytes.copyOfRange(backupHeaderOff, backupHeaderOff + 512)
        val backupEntries = device.bytes.copyOfRange(backupEntriesOff, backupEntriesOff + UefiGptCodec.PARTITION_ARRAY_BYTES)

        assertTrue(UefiGptCodec.verifyPartitionArrayCrcMatchesHeader(primaryHeader, primaryEntries))
        assertTrue(UefiGptCodec.verifyPartitionArrayCrcMatchesHeader(backupHeader, backupEntries))
        assertEquals(2, UefiGptCodec.countOccupiedEntries(primaryEntries))

        // Verify both formatted filesystems are in place
        val p1Boot = (plan.partitions[0].plan.startSector * 512L).toInt()
        assertEquals("FAT16   ", device.bytes.copyOfRange(p1Boot + 54, p1Boot + 62).toString(Charsets.US_ASCII))
        val p2Boot = (plan.partitions[1].plan.startSector * 512L).toInt()
        assertEquals("EXFAT   ", device.bytes.copyOfRange(p2Boot + 3, p2Boot + 11).toString(Charsets.US_ASCII))
    }

    @Test
    fun formatsDualPartitionMbrDisk() {
        val diskBytes = 128L * 1024 * 1024
        val device = MemDevice(diskBytes)
        val plan = MultiPartitionPlanner.create(
            deviceSizeBytes = diskBytes,
            blockSize = 512,
            tableType = PartitionTableType.Mbr,
            specs = listOf(
                MultiPartitionSpec(FileSystemType.Fat16, label = "P1", sizeBytes = 32L * 1024 * 1024, bootable = true),
                MultiPartitionSpec(FileSystemType.Fat32, label = "P2", sizeBytes = 90L * 1024 * 1024),
            ),
        )

        MultiPartitionFormatter(device).formatAll(plan) {}

        assertEquals(0x80.toByte(), device.bytes[446])
        assertEquals(0x0E.toByte(), device.bytes[446 + 4])
        assertEquals(0x00.toByte(), device.bytes[446 + 16])
        assertEquals(0x0C.toByte(), device.bytes[446 + 16 + 4])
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
