package io.github.rufid.health

import io.github.rufid.core.CancellationToken
import io.github.rufid.core.OperationCancelledException
import io.github.rufid.core.SeekableBlockDevice
import java.io.File
import java.io.IOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SurfaceScanRescueAndReallocatorTest {

    @Test
    fun surfaceScannerPinpointsBadSectorsAndStopsOnHighTemp() {
        val dev = FlakyDevice(sectors = 256, hardBadLbas = setOf(42L), transientFailureCounts = mapOf(100L to 2))
        val report = SurfaceScanner(dev).scan(bucketBytes = 16 * 512)

        assertFalse(report.stoppedForTemperature)
        assertEquals(256L, report.scannedSectors)
        assertEquals(listOf(42L, 100L), report.badSectors.map { it.lba })
        assertFalse(report.badSectors.first { it.lba == 42L }.readableOnRetry)
        assertTrue(report.badSectors.first { it.lba == 100L }.readableOnRetry)

        val hotReport = SurfaceScanner(
            blockDevice = dev,
            temperatureProvider = { 65 },
            maxTemperatureCelsius = 60,
        ).scan(bucketBytes = 16 * 512)
        assertTrue(hotReport.stoppedForTemperature)
        assertEquals(0L, hotReport.scannedSectors)
    }

    @Test
    fun rescueCopierSkipsBadSectorsAndResumesFromMapfile() {
        val dev = FlakyDevice(sectors = 64, hardBadLbas = setOf(10L, 45L))
        val dir = File.createTempFile("rufid-rescue", "").also { it.delete(); it.mkdirs() }
        val dst = File(dir, "rescued.img")
        val map = File(dir, "rescued.map")

        // First attempt: cancel mid-way after Pass 1 wrote some chunks
        val token = CancellationToken.active()
        var progressCalls = 0
        assertThrows(OperationCancelledException::class.java) {
            RescueCopier(dev, chunkSectors = 16, sectorRetries = 1).rescue(dst, map, token) {
                progressCalls++
                if (progressCalls >= 2) token.cancel()
            }
        }

        // Resume to completion
        val res = RescueCopier(dev, chunkSectors = 16, sectorRetries = 1).rescue(dst, map)
        assertEquals(64L * 512L, res.totalBytes)
        assertEquals(62L * 512L, res.rescuedBytes)
        assertEquals(2L * 512L, res.badBytes)
        assertEquals(0L, res.remainingBytes)

        val rescuedBytes = dst.readBytes()
        // Good sector 0 matches source; bad sector 10 zero-filled
        assertArrayEquals(dev.sectorData(0), rescuedBytes.copyOfRange(0, 512))
        assertArrayEquals(ByteArray(512), rescuedBytes.copyOfRange(10 * 512, 11 * 512))
        dir.deleteRecursively()
    }

    @Test
    fun badSectorReallocatorRefusesSsdAndRequiresConfirmationAndRespectsZeroFlag() {
        val hddIdentify = AtaIdentifyInfo("WD Blue HDD", "S1", "FW1", nominalMediaRotationRate = 7200, true, true, 128)
        val ssdIdentify = AtaIdentifyInfo("Samsung SSD", "S2", "FW2", nominalMediaRotationRate = 1, true, true, 128)
        val dev = FlakyDevice(sectors = 128, hardBadLbas = setOf(5L))
        val reallocator = BadSectorReallocator(dev)

        // Refuses SSD
        assertThrows(IllegalStateException::class.java) {
            reallocator.buildChallenge(ssdIdentify, listOf(5L))
        }
        // Refuses NVMe
        assertThrows(IllegalStateException::class.java) {
            reallocator.buildChallenge(hddIdentify, listOf(5L), isNvme = true)
        }

        // Valid HDD challenge without allowZeroUnreadable: unreadable sector 5 is skipped, readable sector 7 is rewritten
        val challengeNoZero = reallocator.buildChallenge(hddIdentify, listOf(5L, 7L), allowZeroUnreadable = false)
        assertThrows(IllegalArgumentException::class.java) {
            reallocator.executeConfirmed(hddIdentify, challengeNoZero, typedConfirmation = "0000")
        }
        val resSkip = reallocator.executeConfirmed(hddIdentify, challengeNoZero, typedConfirmation = challengeNoZero.confirmationCode)
        assertEquals(1, resSkip.rewrittenReadableSectors)
        assertEquals(0, resSkip.zeroedUnreadableSectors)
        assertEquals(1, resSkip.skippedUnreadableSectors)

        // With explicit allowZeroUnreadable = true: unreadable sector 5 is zeroed and now readable as zeros
        val challengeZero = reallocator.buildChallenge(hddIdentify, listOf(5L), allowZeroUnreadable = true)
        val resZero = reallocator.executeConfirmed(hddIdentify, challengeZero, typedConfirmation = challengeZero.confirmationCode)
        assertEquals(1, resZero.zeroedUnreadableSectors)
        assertArrayEquals(ByteArray(512), dev.sectorData(5))
    }

    private class FlakyDevice(
        sectors: Int,
        hardBadLbas: Set<Long>,
        transientFailureCounts: Map<Long, Int> = emptyMap(),
    ) : SeekableBlockDevice {
        override val blockSize: Int = 512
        override val sizeBytes: Long = sectors.toLong() * 512L
        private val backing = ByteArray(sectors * 512) { i -> ((i / 512 + i) and 0xff).toByte() }
        private val bad = hardBadLbas.toMutableSet()
        private val transientRemaining = transientFailureCounts.toMutableMap()
        private var pos = 0L

        fun sectorData(lba: Int): ByteArray = backing.copyOfRange(lba * 512, (lba + 1) * 512)

        override fun seek(byteOffset: Long) { pos = byteOffset }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val startLba = pos / 512L
            val count = length / 512
            for (i in 0 until count) {
                val lba = startLba + i
                if (lba in bad) throw IOException("Unrecovered read error at LBA $lba")
                val rem = transientRemaining[lba] ?: 0
                if (rem > 0) {
                    transientRemaining[lba] = rem - 1
                    throw IOException("Transient read error at LBA $lba")
                }
            }
            backing.copyInto(buffer, offset, pos.toInt(), pos.toInt() + length)
            pos += length
            return length
        }

        override fun write(buffer: ByteArray, offset: Int, length: Int) {
            val startLba = pos / 512L
            val count = length / 512
            buffer.copyInto(backing, pos.toInt(), offset, offset + length)
            for (i in 0 until count) {
                bad.remove(startLba + i) // Simulate firmware reallocating rewritten bad sector
            }
            pos += length
        }

        override fun flush() = Unit
        override fun close() = Unit
    }
}
