package io.github.rufid.check

import io.github.rufid.core.SeekableBlockDevice
import io.github.rufid.format.Fat32VolumeBuilder
import io.github.rufid.format.UsbRecoveryFormatter
import io.github.rufid.format.UsbRecoveryPlanner
import io.github.rufid.partition.FileSystemType
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FileSystemHealthCheckerTest {

    @Test
    fun validatesCleanFat32AndClearsDirtyFlag() {
        val dev = MemDevice(96L * 1024 * 1024)
        val plan = UsbRecoveryPlanner.create(dev.sizeBytes, 512, FileSystemType.Fat32)
        UsbRecoveryFormatter(dev).reinitialize(plan, label = "HEALTHFAT") {}

        val checker = FileSystemHealthChecker(dev)
        val clean = checker.checkPartition(plan.partitionPlan.startSector)
        assertTrue(clean.isHealthy)
        assertEquals("FAT32", clean.fileSystem)
        assertFalse(clean.dirtyFlagSet)

        // Simulate dirty flag (clear bit 27 in FAT1[1])
        val layout = Fat32VolumeBuilder(plan.partitionPlan, "HEALTHFAT").layout()
        val fat1Entry1Offset = ((plan.partitionPlan.startSector + layout.reservedSectors) * 512L).toInt() + 4
        val bb = ByteBuffer.wrap(dev.bytes).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(fat1Entry1Offset, bb.getInt(fat1Entry1Offset) and 0x0800_0000.inv())

        val dirty = checker.checkPartition(plan.partitionPlan.startSector)
        assertTrue(dirty.dirtyFlagSet)

        assertTrue(checker.clearDirtyFlag(plan.partitionPlan.startSector))
        val cleared = checker.checkPartition(plan.partitionPlan.startSector)
        assertFalse(cleared.dirtyFlagSet)
    }

    @Test
    fun validatesCleanExFatAndClearsDirtyFlag() {
        val dev = MemDevice(128L * 1024 * 1024)
        val plan = UsbRecoveryPlanner.create(dev.sizeBytes, 512, FileSystemType.ExFat)
        UsbRecoveryFormatter(dev).reinitialize(plan, label = "HEALTHEX") {}

        val checker = FileSystemHealthChecker(dev)
        val clean = checker.checkPartition(plan.partitionPlan.startSector)
        assertTrue(clean.isHealthy)
        assertEquals("exFAT", clean.fileSystem)
        assertFalse(clean.dirtyFlagSet)

        // Set exFAT dirty bit (0x0002 at offset 106 of boot sector)
        val bootOff = (plan.partitionPlan.startSector * 512L).toInt()
        dev.bytes[bootOff + 106] = (dev.bytes[bootOff + 106].toInt() or 0x02).toByte()

        val dirty = checker.checkPartition(plan.partitionPlan.startSector)
        assertTrue(dirty.dirtyFlagSet)
        assertTrue(dirty.isHealthy) // Boot checksum skips VolumeFlags (106..107)

        assertTrue(checker.clearDirtyFlag(plan.partitionPlan.startSector))
        assertFalse(checker.checkPartition(plan.partitionPlan.startSector).dirtyFlagSet)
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
