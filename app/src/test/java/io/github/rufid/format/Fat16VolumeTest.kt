package io.github.rufid.format

import io.github.rufid.core.SeekableBlockDevice
import io.github.rufid.partition.FileSystemType
import io.github.rufid.partition.PartitionTableType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Fat16VolumeTest {

    @Test
    fun formatsFat16WithMatchingBootAndRootVolumeLabel() {
        val device = MemDevice(32L * 1024 * 1024)
        val plan = UsbRecoveryPlanner.create(
            deviceSizeBytes = device.sizeBytes,
            blockSize = 512,
            fileSystemType = FileSystemType.Fat16,
            tableType = PartitionTableType.Mbr,
        )
        UsbRecoveryFormatter(device).reinitialize(plan, label = "LEGACYDOS") {}

        // MBR partition 1 type should be 0x0E (FAT16 LBA)
        assertEquals(0x0E.toByte(), device.bytes[446 + 4])

        val bootOffset = (plan.partitionPlan.startSector * 512L).toInt()
        assertEquals("FAT16   ", device.bytes.copyOfRange(bootOffset + 54, bootOffset + 62).toString(Charsets.US_ASCII))
        assertEquals("LEGACYDOS  ", device.bytes.copyOfRange(bootOffset + 43, bootOffset + 54).toString(Charsets.US_ASCII))

        val layout = Fat16VolumeBuilder(plan.partitionPlan, "LEGACYDOS").layout()
        val rootOffset = ((plan.partitionPlan.startSector + layout.reservedSectors + layout.fatCount * layout.sectorsPerFat) * 512L).toInt()
        assertEquals("LEGACYDOS  ", device.bytes.copyOfRange(rootOffset, rootOffset + 11).toString(Charsets.US_ASCII))
        assertEquals(0x08.toByte(), device.bytes[rootOffset + 11])
        assertTrue(device.flushed)
    }

    private class MemDevice(override val sizeBytes: Long) : SeekableBlockDevice {
        override val blockSize: Int = 512
        val bytes = ByteArray(sizeBytes.toInt())
        var flushed = false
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
        override fun flush() { flushed = true }
        override fun close() = Unit
    }
}
