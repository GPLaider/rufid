package io.github.rufid.health

import io.github.gplaider.libusboid.BulkOnlyConstants
import io.github.rufid.usb.Scsi
import io.github.rufid.usb.ScsiPassthrough
import io.github.rufid.usb.ScsiTransferResult
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SatSmartAndNvmeTest {

    @Test
    fun parsesSat16IdentifySmartAttributesThresholdsStatusAndSelfTestLog() {
        val bridge = FakeSatBridge(supportSat16 = true, thresholdExceeded = false, isSsd = false)
        val report = SatSmartReader(bridge).readSmartReport()

        assertEquals(SatProtocol.Sat16, report.protocol)
        assertEquals("WDC WD20EZBX", report.identify.model)
        assertEquals("WD-12345678", report.identify.serial)
        assertEquals(DriveMediaKind.Hdd, report.identify.mediaKind)
        assertEquals(SmartOverallHealth.Passed, report.overallHealth)
        assertEquals(38, report.temperatureCelsius)
        assertEquals(1234L, report.powerOnHours)
        assertEquals(5L, report.reallocatedSectors)
        assertEquals(2L, report.pendingSectors)
        assertEquals(1, report.selfTestLog.size)
        assertEquals(123456L, report.selfTestLog.first().failingLba)

        val redacted = report.formatReport(redactSerial = true)
        assertFalse(redacted.contains("WD-12345678"))
        assertTrue(redacted.contains("[redacted]"))
    }

    @Test
    fun fallsBackToSat12AndDetectsSsdAndThresholdExceeded() {
        val bridge = FakeSatBridge(supportSat16 = false, thresholdExceeded = true, isSsd = true)
        val report = SatSmartReader(bridge).readSmartReport()

        assertEquals(SatProtocol.Sat12, report.protocol)
        assertEquals(DriveMediaKind.Ssd, report.identify.mediaKind)
        assertEquals(SmartOverallHealth.ThresholdExceeded, report.overallHealth)
    }

    @Test
    fun parsesNvmeSmartLogPageViaRealtekBridge() {
        val log = ByteArray(512)
        val bb = ByteBuffer.wrap(log).order(ByteOrder.LITTLE_ENDIAN)
        log[0] = 0x00 // critical warning
        bb.putShort(1, (273 + 41).toShort()) // 41 C
        log[3] = 100 // available spare 100%
        log[4] = 10 // spare threshold 10%
        log[5] = 7 // percentage used 7%
        bb.putLong(32, 50000L) // data units read
        bb.putLong(48, 30000L) // data units written
        bb.putLong(112, 42L) // power cycles
        bb.putLong(128, 888L) // power on hours
        bb.putLong(144, 3L) // unsafe shutdowns
        bb.putLong(160, 0L) // media errors

        val nvmeBridge = object : ScsiPassthrough {
            override fun execute(commandBlock: ByteArray, data: ByteArray?, dataLength: Int, dataIn: Boolean): ScsiTransferResult {
                if ((commandBlock[0].toInt() and 0xff) == 0xE6 && data != null && dataLength >= 512) {
                    log.copyInto(data, 0, 0, 512)
                    return ScsiTransferResult(BulkOnlyConstants.CSW_STATUS_PASSED, 0L, 512, null)
                }
                return ScsiTransferResult(BulkOnlyConstants.CSW_STATUS_FAILED, dataLength.toLong(), 0, null)
            }
        }

        val report = NvmeUsbBridgeReader(nvmeBridge).readHealthLog()
        assertEquals(NvmeBridgeProtocol.Realtek, report.bridgeProtocol)
        assertTrue(report.isHealthy)
        assertEquals(41, report.temperatureCelsius)
        assertEquals(100, report.availableSparePercent)
        assertEquals(7, report.percentageUsed)
        assertEquals(888L, report.powerOnHours)
    }

    @Test
    fun probesBridgeReportCardCapabilities() {
        val bridge = FakeSatBridge(supportSat16 = true, thresholdExceeded = false, isSsd = false)
        val caps = BridgeReportCard(bridge).probe()

        assertNotNull(caps.inquiry)
        assertEquals("JMicron", caps.inquiry!!.vendor)
        assertTrue(caps.sat16Supported)
        assertTrue(caps.verify10Supported)
    }

    private class FakeSatBridge(
        private val supportSat16: Boolean,
        private val thresholdExceeded: Boolean,
        private val isSsd: Boolean,
    ) : ScsiPassthrough {
        override fun execute(
            commandBlock: ByteArray,
            data: ByteArray?,
            dataLength: Int,
            dataIn: Boolean,
        ): ScsiTransferResult {
            val opcode = commandBlock[0].toInt() and 0xff
            if (opcode == Scsi.INQUIRY && data != null) {
                "JMicron ".toByteArray().copyInto(data, 8)
                "Tech Bridge     ".toByteArray().copyInto(data, 16)
                "0100".toByteArray().copyInto(data, 32)
                return ScsiTransferResult(BulkOnlyConstants.CSW_STATUS_PASSED, 0L, 36, null)
            }
            if (opcode == Scsi.VERIFY_10) {
                return ScsiTransferResult(BulkOnlyConstants.CSW_STATUS_PASSED, 0L, 0, null)
            }
            if (opcode == Scsi.ATA_PASSTHROUGH_16 && !supportSat16) {
                return ScsiTransferResult(BulkOnlyConstants.CSW_STATUS_FAILED, dataLength.toLong(), 0, null)
            }
            if (opcode != Scsi.ATA_PASSTHROUGH_16 && opcode != Scsi.ATA_PASSTHROUGH_12) {
                return ScsiTransferResult(BulkOnlyConstants.CSW_STATUS_FAILED, dataLength.toLong(), 0, null)
            }

            val ataCmd = if (opcode == Scsi.ATA_PASSTHROUGH_16) commandBlock[14].toInt() and 0xff else commandBlock[9].toInt() and 0xff
            val ataFeat = if (opcode == Scsi.ATA_PASSTHROUGH_16) commandBlock[4].toInt() and 0xff else commandBlock[3].toInt() and 0xff

            if (ataCmd == 0xEC && data != null) {
                buildIdentifySector(isSsd).copyInto(data, 0, 0, 512)
                return ScsiTransferResult(BulkOnlyConstants.CSW_STATUS_PASSED, 0L, 512, null)
            }
            if (ataCmd == 0xB0 && ataFeat == 0xD0 && data != null) {
                buildSmartDataSector().copyInto(data, 0, 0, 512)
                return ScsiTransferResult(BulkOnlyConstants.CSW_STATUS_PASSED, 0L, 512, null)
            }
            if (ataCmd == 0xB0 && ataFeat == 0xD1 && data != null) {
                buildThresholdsSector().copyInto(data, 0, 0, 512)
                return ScsiTransferResult(BulkOnlyConstants.CSW_STATUS_PASSED, 0L, 512, null)
            }
            if (ataCmd == 0xB0 && ataFeat == 0xD5 && data != null) {
                buildSelfTestLogSector().copyInto(data, 0, 0, 512)
                return ScsiTransferResult(BulkOnlyConstants.CSW_STATUS_PASSED, 0L, 512, null)
            }
            if (ataCmd == 0xB0 && ataFeat == 0xDA) {
                val sense = ByteArray(22)
                sense[0] = 0x72 // Descriptor format sense
                sense[1] = 0x01 // Recovered error
                sense[7] = 14
                sense[8] = 0x09 // ATA Return Descriptor
                sense[9] = 0x0C
                sense[17] = if (thresholdExceeded) 0xF4.toByte() else 0x4F
                sense[19] = if (thresholdExceeded) 0x2C else 0xC2.toByte()
                return ScsiTransferResult(BulkOnlyConstants.CSW_STATUS_FAILED, 0L, 0, sense)
            }
            return ScsiTransferResult(BulkOnlyConstants.CSW_STATUS_PASSED, 0L, 0, null)
        }

        private fun buildIdentifySector(ssd: Boolean): ByteArray = ByteArray(512).also { b ->
            putAtaString(b, 10, 10, "WD-12345678")
            putAtaString(b, 23, 4, "1A01")
            putAtaString(b, 27, 20, "WDC WD20EZBX")
            b[82 * 2] = 0x01 // SMART supported
            b[85 * 2] = 0x01 // SMART enabled
            val rpm = if (ssd) 1 else 7200
            b[217 * 2] = (rpm and 0xff).toByte()
            b[217 * 2 + 1] = ((rpm ushr 8) and 0xff).toByte()
        }

        private fun buildSmartDataSector(): ByteArray = ByteArray(512).also { b ->
            putAttr(b, 0, id = 5, flags = 0x0033, value = 100, worst = 100, raw = 5L)
            putAttr(b, 1, id = 9, flags = 0x0032, value = 99, worst = 99, raw = 1234L)
            putAttr(b, 2, id = 12, flags = 0x0032, value = 100, worst = 100, raw = 77L)
            putAttr(b, 3, id = 194, flags = 0x0022, value = 112, worst = 100, raw = 38L)
            putAttr(b, 4, id = 197, flags = 0x0012, value = 100, worst = 100, raw = 2L)
        }

        private fun buildThresholdsSector(): ByteArray = ByteArray(512).also { b ->
            b[2] = 5; b[3] = 10
            b[14] = 9; b[15] = 0
        }

        private fun buildSelfTestLogSector(): ByteArray = ByteArray(512).also { b ->
            val off = 2
            b[off] = 0x01
            b[off + 1] = 0x71 // Read element failed, 10% remaining
            b[off + 2] = (1200 and 0xff).toByte()
            b[off + 3] = ((1200 ushr 8) and 0xff).toByte()
            val lba = 123456L
            b[off + 5] = (lba and 0xff).toByte()
            b[off + 6] = ((lba ushr 8) and 0xff).toByte()
            b[off + 7] = ((lba ushr 16) and 0xff).toByte()
            b[off + 8] = ((lba ushr 24) and 0xff).toByte()
        }

        private fun putAttr(b: ByteArray, idx: Int, id: Int, flags: Int, value: Int, worst: Int, raw: Long) {
            val off = 2 + idx * 12
            b[off] = id.toByte()
            b[off + 1] = (flags and 0xff).toByte()
            b[off + 2] = ((flags ushr 8) and 0xff).toByte()
            b[off + 3] = value.toByte()
            b[off + 4] = worst.toByte()
            for (k in 0 until 6) {
                b[off + 5 + k] = ((raw ushr (8 * k)) and 0xffL).toByte()
            }
        }

        private fun putAtaString(b: ByteArray, startWord: Int, words: Int, text: String) {
            val padded = text.padEnd(words * 2, ' ')
            for (i in 0 until words) {
                val off = (startWord + i) * 2
                b[off + 1] = padded[i * 2].code.toByte()
                b[off] = padded[i * 2 + 1].code.toByte()
            }
        }
    }
}
