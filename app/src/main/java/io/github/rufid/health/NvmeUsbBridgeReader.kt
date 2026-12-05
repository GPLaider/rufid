package io.github.rufid.health

import io.github.rufid.usb.ScsiPassthrough
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

enum class NvmeBridgeProtocol(val label: String) {
    Realtek("Realtek RTL9210 (0xE6)"),
    JMicron("JMicron JMS583 (0xA1)"),
    ASMedia("ASMedia ASM2362 (0xE6)"),
}

data class NvmeHealthReport(
    val bridgeProtocol: NvmeBridgeProtocol,
    val criticalWarning: Int,
    val temperatureCelsius: Int,
    val availableSparePercent: Int,
    val availableSpareThresholdPercent: Int,
    val percentageUsed: Int,
    val dataUnitsRead: Long,
    val dataUnitsWritten: Long,
    val powerCycles: Long,
    val powerOnHours: Long,
    val unsafeShutdowns: Long,
    val mediaErrors: Long,
    val errorInfoLogEntries: Long,
) {
    val isHealthy: Boolean
        get() = criticalWarning == 0 && mediaErrors == 0L

    fun formatReport(): String = buildString {
        appendLine("=== NVMe Health Log (${bridgeProtocol.label}) ===")
        appendLine("Overall Status: ${if (isHealthy) "HEALTHY" else "WARNING (critical=0x${criticalWarning.toString(16)})"}")
        appendLine("Temperature: $temperatureCelsius °C")
        appendLine("Available Spare: $availableSparePercent% (threshold $availableSpareThresholdPercent%)")
        appendLine("Percentage Used (Wear): $percentageUsed%")
        appendLine("Power-On Hours: $powerOnHours h")
        appendLine("Power Cycles: $powerCycles")
        appendLine("Unsafe Shutdowns: $unsafeShutdowns")
        appendLine("Data Units Read: $dataUnitsRead (x512 KB)")
        appendLine("Data Units Written: $dataUnitsWritten (x512 KB)")
        appendLine("Media & Data Integrity Errors: $mediaErrors")
        appendLine("Error Log Entries: $errorInfoLogEntries")
    }
}

/**
 * Pure-Kotlin NVMe SMART / Health Information Log Page (LID 0x02) reader over
 * common USB-NVMe enclosures (Realtek RTL9210, JMicron JMS583, ASMedia ASM2362),
 * using the open vendor pass-through CDB encodings documented in smartmontools.
 */
class NvmeUsbBridgeReader(
    private val passthrough: ScsiPassthrough,
) {
    fun readHealthLog(): NvmeHealthReport {
        tryRealtek()?.let { return it }
        tryASMedia()?.let { return it }
        tryJMicron()?.let { return it }
        throw IOException("USB enclosure did not respond to Realtek, ASMedia, or JMicron NVMe SMART pass-through.")
    }

    fun detectBridge(): NvmeBridgeProtocol? = runCatching { readHealthLog().bridgeProtocol }.getOrNull()

    private fun tryRealtek(): NvmeHealthReport? {
        // Realtek RTL9210 GET LOG PAGE (LID=0x02, 512 bytes) via SCSI opcode 0xE6 (16-byte CDB)
        val cdb = ByteArray(16).apply {
            this[0] = 0xE6.toByte()
            this[1] = 0x02 // Admin Get Log Page opcode
            this[3] = 0x02 // LID = SMART / Health Info (0x02)
            this[4] = 0x00 // NUMDL low (127 dwords = 512 bytes - 4)
            this[5] = 0x00
            this[7] = 0x02 // transfer length = 512 (0x0200)
            this[8] = 0x00
        }
        val buf = ByteArray(512)
        val res = runCatching { passthrough.execute(cdb, buf, 512, dataIn = true) }.getOrNull() ?: return null
        if (!res.passed || res.bytesTransferred < 512) return null
        return parseSmartLogPage(buf, NvmeBridgeProtocol.Realtek)
    }

    private fun tryASMedia(): NvmeHealthReport? {
        // ASMedia ASM2362 Admin Get Log Page (LID=0x02, 512 bytes) via opcode 0xE6
        val cdb = ByteArray(16).apply {
            this[0] = 0xE6.toByte()
            this[1] = 0x02 // NVMe Admin Get Log Page
            this[2] = 0x00
            this[3] = 0x02 // LID = 0x02
            this[4] = 0x7F // NUMDL = 127 (128 dwords = 512 bytes)
            this[8] = 0x00
            this[9] = 0x02 // length high
        }
        val buf = ByteArray(512)
        val res = runCatching { passthrough.execute(cdb, buf, 512, dataIn = true) }.getOrNull() ?: return null
        if (!res.passed || res.bytesTransferred < 512) return null
        return parseSmartLogPage(buf, NvmeBridgeProtocol.ASMedia)
    }

    private fun tryJMicron(): NvmeHealthReport? {
        // JMicron JMS583 uses 2-step pass-through: OUT 512-byte NVME command payload (0xA1, subcmd=0x80),
        // then IN 512-byte response payload (0xA1, subcmd=0x82).
        val cmdPayload = ByteArray(512).apply {
            this[0] = 'N'.code.toByte()
            this[1] = 'V'.code.toByte()
            this[2] = 'M'.code.toByte()
            this[3] = 'E'.code.toByte()
            this[8] = 0x02 // Admin Get Log Page
            this[12] = 0xFF.toByte() // NSID = 0xFFFFFFFF
            this[13] = 0xFF.toByte()
            this[14] = 0xFF.toByte()
            this[15] = 0xFF.toByte()
            // CDW10 at offset 48: LID=0x02 | (127 << 16)
            this[48] = 0x02
            this[50] = 0x7F
        }
        val outCdb = ByteArray(12).apply {
            this[0] = 0xA1.toByte()
            this[1] = 0x80.toByte() // protocol = Admin Command OUT
            this[4] = 0x02 // 512 bytes
        }
        val outRes = runCatching { passthrough.execute(outCdb, cmdPayload, 512, dataIn = false) }.getOrNull() ?: return null
        if (!outRes.passed) return null

        val inCdb = ByteArray(12).apply {
            this[0] = 0xA1.toByte()
            this[1] = 0x82.toByte() // protocol = Data IN
            this[4] = 0x02 // 512 bytes
        }
        val buf = ByteArray(512)
        val inRes = runCatching { passthrough.execute(inCdb, buf, 512, dataIn = true) }.getOrNull() ?: return null
        if (!inRes.passed || inRes.bytesTransferred < 512) return null
        return parseSmartLogPage(buf, NvmeBridgeProtocol.JMicron)
    }

    companion object {
        /**
         * Parses a standard 512-byte NVMe SMART / Health Information Log (LID 0x02).
         */
        fun parseSmartLogPage(log: ByteArray, protocol: NvmeBridgeProtocol): NvmeHealthReport? {
            if (log.size < 512) return null
            val bb = ByteBuffer.wrap(log).order(ByteOrder.LITTLE_ENDIAN)
            val criticalWarning = log[0].toInt() and 0xff
            val tempKelvin = bb.getShort(1).toInt() and 0xffff
            // Plausibility guard: valid NVMe drives report 200K..450K (-73C..177C)
            if (tempKelvin !in 200..450) return null
            val tempCelsius = tempKelvin - 273
            val availSpare = log[3].toInt() and 0xff
            val availSpareThreshold = log[4].toInt() and 0xff
            val pctUsed = log[5].toInt() and 0xff
            if (availSpare > 100 || availSpareThreshold > 100) return null

            val dataRead = bb.getLong(32)
            val dataWritten = bb.getLong(48)
            val powerCycles = bb.getLong(112)
            val powerOnHours = bb.getLong(128)
            val unsafeShutdowns = bb.getLong(144)
            val mediaErrors = bb.getLong(160)
            val errorLogEntries = bb.getLong(176)

            return NvmeHealthReport(
                bridgeProtocol = protocol,
                criticalWarning = criticalWarning,
                temperatureCelsius = tempCelsius,
                availableSparePercent = availSpare,
                availableSpareThresholdPercent = availSpareThreshold,
                percentageUsed = pctUsed,
                dataUnitsRead = dataRead,
                dataUnitsWritten = dataWritten,
                powerCycles = powerCycles,
                powerOnHours = powerOnHours,
                unsafeShutdowns = unsafeShutdowns,
                mediaErrors = mediaErrors,
                errorInfoLogEntries = errorLogEntries,
            )
        }
    }
}
