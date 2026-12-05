package io.github.rufid.check

import io.github.rufid.core.SeekableBlockDevice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FakeCapacityTesterTest {

    @Test
    fun quickAndFullTestsConfirmGenuineDevice() {
        val dev = GenuineDevice(8L * 1024 * 1024)
        val tester = FakeCapacityTester(dev, runNonce = 12345L)

        val quick = tester.quickProbe()
        assertTrue(quick.isGenuine)
        assertEquals(dev.sizeBytes, quick.verifiedUsableBytes)

        val full = tester.fullTest(chunkSectors = 256)
        assertTrue(full.isGenuine)
        assertEquals(dev.sizeBytes, full.verifiedUsableBytes)
    }

    @Test
    fun detectsWraparoundCounterfeitAndFindsRealBoundary() {
        // Claims 16 MiB, physically wraps modulo 4 MiB
        val fake = WraparoundDevice(reportedBytes = 16L * 1024 * 1024, physicalBytes = 4L * 1024 * 1024)
        val report = FakeCapacityTester(fake, runNonce = 999L).quickProbe()

        assertFalse(report.isGenuine)
        assertEquals(FakeCapacityVerdict.CounterfeitWraparound, report.verdict)
        assertEquals(4L * 1024 * 1024, report.verifiedUsableBytes)
    }

    @Test
    fun detectsBlackHolePastRealCapacityAndFindsBoundary() {
        // Claims 16 MiB, drops writes past 6 MiB and reads zeros
        val blackHole = BlackHoleDevice(reportedBytes = 16L * 1024 * 1024, realBytes = 6L * 1024 * 1024)
        val report = FakeCapacityTester(blackHole, runNonce = 777L).quickProbe()

        assertFalse(report.isGenuine)
        assertEquals(FakeCapacityVerdict.CorruptedOrUnwritable, report.verdict)
        assertEquals(6L * 1024 * 1024, report.verifiedUsableBytes)
    }

    private class GenuineDevice(override val sizeBytes: Long) : SeekableBlockDevice {
        override val blockSize: Int = 512
        private val bytes = ByteArray(sizeBytes.toInt())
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

    private class WraparoundDevice(
        reportedBytes: Long,
        private val physicalBytes: Long,
    ) : SeekableBlockDevice {
        override val blockSize: Int = 512
        override val sizeBytes: Long = reportedBytes
        private val backing = ByteArray(physicalBytes.toInt())
        private var pos = 0L

        override fun seek(byteOffset: Long) { pos = byteOffset }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            for (i in 0 until length) {
                buffer[offset + i] = backing[((pos + i) % physicalBytes).toInt()]
            }
            pos += length
            return length
        }
        override fun write(buffer: ByteArray, offset: Int, length: Int) {
            for (i in 0 until length) {
                backing[((pos + i) % physicalBytes).toInt()] = buffer[offset + i]
            }
            pos += length
        }
        override fun flush() = Unit
        override fun close() = Unit
    }

    private class BlackHoleDevice(
        reportedBytes: Long,
        private val realBytes: Long,
    ) : SeekableBlockDevice {
        override val blockSize: Int = 512
        override val sizeBytes: Long = reportedBytes
        private val backing = ByteArray(realBytes.toInt())
        private var pos = 0L

        override fun seek(byteOffset: Long) { pos = byteOffset }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            for (i in 0 until length) {
                val p = pos + i
                buffer[offset + i] = if (p < realBytes) backing[p.toInt()] else 0
            }
            pos += length
            return length
        }
        override fun write(buffer: ByteArray, offset: Int, length: Int) {
            for (i in 0 until length) {
                val p = pos + i
                if (p < realBytes) backing[p.toInt()] = buffer[offset + i]
            }
            pos += length
        }
        override fun flush() = Unit
        override fun close() = Unit
    }
}
