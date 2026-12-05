package io.github.rufid.health

import io.github.rufid.usb.AtaReturnRegisters
import io.github.rufid.usb.AtaSenseDescriptorParser
import io.github.rufid.usb.Scsi
import io.github.rufid.usb.ScsiPassthrough
import java.io.IOException

enum class SatProtocol(val label: String) {
    Sat16("SAT-16 (0x85)"),
    Sat12("SAT-12 (0xA1)"),
}

enum class DriveMediaKind {
    Hdd,
    Ssd,
    Unknown,
}

enum class SmartOverallHealth {
    Passed,
    ThresholdExceeded,
    Unknown,
}

enum class SmartAttributeSeverity {
    Ok,
    Warning,
    Critical,
}

enum class SmartSelfTestMode(val subcommand: Int, val label: String) {
    Short(0x01, "Short self-test"),
    Extended(0x02, "Extended self-test"),
    Conveyance(0x03, "Conveyance self-test"),
    Abort(0x7F, "Abort running self-test"),
}

data class AtaIdentifyInfo(
    val model: String,
    val serial: String,
    val firmware: String,
    val nominalMediaRotationRate: Int,
    val smartSupported: Boolean,
    val smartEnabled: Boolean,
    val totalSectors48: Long,
) {
    val mediaKind: DriveMediaKind
        get() = when {
            nominalMediaRotationRate == 1 -> DriveMediaKind.Ssd
            nominalMediaRotationRate > 1 -> DriveMediaKind.Hdd
            else -> DriveMediaKind.Unknown
        }
}

data class SmartAttribute(
    val id: Int,
    val name: String,
    val flags: Int,
    val currentValue: Int,
    val worstValue: Int,
    val threshold: Int?,
    val rawValue: Long,
    val severity: SmartAttributeSeverity,
) {
    val isPreFail: Boolean get() = (flags and 0x01) != 0
}

data class SmartSelfTestEntry(
    val index: Int,
    val lbaLogByte: Int,
    val statusByte: Int,
    val statusSummary: String,
    val remainingPercent: Int,
    val lifetimeHours: Int,
    val failingLba: Long?,
) {
    val passed: Boolean get() = (statusByte ushr 4) == 0
    val inProgress: Boolean get() = (statusByte ushr 4) == 15
}

data class SatSmartReport(
    val protocol: SatProtocol,
    val identify: AtaIdentifyInfo,
    val overallHealth: SmartOverallHealth,
    val temperatureCelsius: Int?,
    val powerOnHours: Long?,
    val powerCycles: Long?,
    val reallocatedSectors: Long,
    val pendingSectors: Long,
    val uncorrectableSectors: Long,
    val udmaCrcErrors: Long,
    val attributes: List<SmartAttribute>,
    val selfTestLog: List<SmartSelfTestEntry>,
) {
    fun formatReport(redactSerial: Boolean = true): String = buildString {
        appendLine("=== SATA SMART Health Report (${protocol.label}) ===")
        appendLine("Model: ${identify.model}")
        appendLine("Serial: ${if (redactSerial) "[redacted]" else identify.serial}")
        appendLine("Firmware: ${identify.firmware}")
        appendLine("Media: ${identify.mediaKind} (RPM field=${identify.nominalMediaRotationRate})")
        appendLine("SMART Status: $overallHealth")
        temperatureCelsius?.let { appendLine("Temperature: $it °C") }
        powerOnHours?.let { appendLine("Power-On Hours: $it h") }
        powerCycles?.let { appendLine("Power Cycles: $it") }
        appendLine("Reallocated Sectors: $reallocatedSectors")
        appendLine("Current Pending Sectors: $pendingSectors")
        appendLine("Offline Uncorrectable: $uncorrectableSectors")
        appendLine("UDMA CRC Errors: $udmaCrcErrors")
        if (attributes.isNotEmpty()) {
            appendLine()
            appendLine("ID   Name                           Val Wrst Thr  Raw")
            for (attr in attributes) {
                val thr = attr.threshold?.toString()?.padStart(3) ?: "  -"
                appendLine(
                    String.format(
                        "%3d  %-30s %3d  %3d %s  %d [%s]",
                        attr.id,
                        attr.name.take(30),
                        attr.currentValue,
                        attr.worstValue,
                        thr,
                        attr.rawValue,
                        attr.severity,
                    ),
                )
            }
        }
        if (selfTestLog.isNotEmpty()) {
            appendLine()
            appendLine("Self-Test Log (${selfTestLog.size} entries):")
            for (entry in selfTestLog) {
                val lbaText = entry.failingLba?.let { " failingLBA=$it" }.orEmpty()
                appendLine("  #${entry.index}: ${entry.statusSummary} (${entry.lifetimeHours}h, rem=${entry.remainingPercent}%)$lbaText")
            }
        }
    }
}

/**
 * Pure-Kotlin SAT (`ATA PASS-THROUGH(16)` / `ATA PASS-THROUGH(12)`) client
 * for reading ATA IDENTIFY, SMART attributes/thresholds/status, self-test logs,
 * and triggering drive-resident self-tests over USB-SATA bridges.
 */
class SatSmartReader(
    private val passthrough: ScsiPassthrough,
) {
    fun detectProtocol(): SatProtocol? {
        for (protocol in listOf(SatProtocol.Sat16, SatProtocol.Sat12)) {
            if (runCatching { readIdentify(protocol) }.isSuccess) {
                return protocol
            }
        }
        return null
    }

    fun readSmartReport(preferredProtocol: SatProtocol? = null): SatSmartReport {
        val protocol = preferredProtocol ?: detectProtocol()
            ?: throw IOException("USB bridge does not respond to SAT-16 or SAT-12 ATA IDENTIFY.")
        val identify = readIdentify(protocol)
        if (!identify.smartSupported) {
            throw IOException("Drive '${identify.model}' reports SMART is not supported.")
        }

        val smartData = readSmartDataPage(protocol)
        val thresholds = runCatching { readSmartThresholdsPage(protocol) }.getOrNull()
        val overallHealth = runCatching { readSmartReturnStatus(protocol) }.getOrDefault(SmartOverallHealth.Unknown)
        val selfTests = runCatching { readSelfTestLog(protocol) }.getOrDefault(emptyList())

        val attributes = parseSmartAttributes(smartData, thresholds)
        val byId = attributes.associateBy { it.id }

        val temp = extractTemperature(byId[194] ?: byId[190])
        val poh = byId[9]?.rawValue?.and(0xffff_ffffL)
        val cycles = byId[12]?.rawValue
        val reallocated = byId[5]?.rawValue ?: 0L
        val pending = byId[197]?.rawValue ?: 0L
        val uncorrectable = byId[198]?.rawValue ?: 0L
        val crc = byId[199]?.rawValue ?: 0L

        val effectiveHealth = when {
            overallHealth == SmartOverallHealth.ThresholdExceeded -> SmartOverallHealth.ThresholdExceeded
            attributes.any { it.isPreFail && it.threshold != null && it.threshold > 0 && it.currentValue <= it.threshold } -> {
                SmartOverallHealth.ThresholdExceeded
            }
            overallHealth == SmartOverallHealth.Passed -> SmartOverallHealth.Passed
            else -> SmartOverallHealth.Passed
        }

        return SatSmartReport(
            protocol = protocol,
            identify = identify,
            overallHealth = effectiveHealth,
            temperatureCelsius = temp,
            powerOnHours = poh,
            powerCycles = cycles,
            reallocatedSectors = reallocated,
            pendingSectors = pending,
            uncorrectableSectors = uncorrectable,
            udmaCrcErrors = crc,
            attributes = attributes,
            selfTestLog = selfTests,
        )
    }

    fun executeSelfTest(mode: SmartSelfTestMode, preferredProtocol: SatProtocol? = null) {
        val protocol = preferredProtocol ?: detectProtocol()
            ?: throw IOException("USB bridge does not support SAT pass-through.")
        val cdb = buildAtaCdb(
            protocol = protocol,
            feature = ATA_SMART_EXEC_OFFLINE,
            sectorCount = 0,
            lbaLow = mode.subcommand,
            lbaMid = SMART_LBA_MID,
            lbaHigh = SMART_LBA_HIGH,
            command = ATA_CMD_SMART,
            ataProtocol = PROTO_NON_DATA,
            dataIn = false,
            ckCond = false,
            hasData = false,
        )
        val result = passthrough.execute(cdb, null, 0, dataIn = false)
        if (!result.passed) {
            throw IOException("Drive rejected ${mode.label} (CSW=${result.cswStatus}).")
        }
    }

    fun readIdentify(protocol: SatProtocol): AtaIdentifyInfo {
        val buf = ByteArray(512)
        val cdb = buildAtaCdb(
            protocol = protocol,
            feature = 0,
            sectorCount = 1,
            lbaLow = 0,
            lbaMid = 0,
            lbaHigh = 0,
            command = ATA_CMD_IDENTIFY,
            ataProtocol = PROTO_PIO_DATA_IN,
            dataIn = true,
            ckCond = false,
            hasData = true,
        )
        val result = passthrough.execute(cdb, buf, 512, dataIn = true)
        if (!result.passed || result.bytesTransferred < 512) {
            throw IOException("ATA IDENTIFY failed via ${protocol.label}: status=${result.cswStatus} bytes=${result.bytesTransferred}")
        }
        return parseIdentify(buf)
    }

    private fun readSmartDataPage(protocol: SatProtocol): ByteArray {
        val buf = ByteArray(512)
        val cdb = buildAtaCdb(
            protocol = protocol,
            feature = ATA_SMART_READ_VALUES,
            sectorCount = 1,
            lbaLow = 0,
            lbaMid = SMART_LBA_MID,
            lbaHigh = SMART_LBA_HIGH,
            command = ATA_CMD_SMART,
            ataProtocol = PROTO_PIO_DATA_IN,
            dataIn = true,
            ckCond = false,
            hasData = true,
        )
        val result = passthrough.execute(cdb, buf, 512, dataIn = true)
        if (!result.passed || result.bytesTransferred < 512) {
            throw IOException("SMART READ DATA failed via ${protocol.label}: status=${result.cswStatus}")
        }
        return buf
    }

    private fun readSmartThresholdsPage(protocol: SatProtocol): Map<Int, Int> {
        val buf = ByteArray(512)
        val cdb = buildAtaCdb(
            protocol = protocol,
            feature = ATA_SMART_READ_THRESHOLDS,
            sectorCount = 1,
            lbaLow = 0,
            lbaMid = SMART_LBA_MID,
            lbaHigh = SMART_LBA_HIGH,
            command = ATA_CMD_SMART,
            ataProtocol = PROTO_PIO_DATA_IN,
            dataIn = true,
            ckCond = false,
            hasData = true,
        )
        val result = passthrough.execute(cdb, buf, 512, dataIn = true)
        if (!result.passed || result.bytesTransferred < 512) {
            return emptyMap()
        }
        return parseThresholds(buf)
    }

    private fun readSmartReturnStatus(protocol: SatProtocol): SmartOverallHealth {
        val cdb = buildAtaCdb(
            protocol = protocol,
            feature = ATA_SMART_RETURN_STATUS,
            sectorCount = 0,
            lbaLow = 0,
            lbaMid = SMART_LBA_MID,
            lbaHigh = SMART_LBA_HIGH,
            command = ATA_CMD_SMART,
            ataProtocol = PROTO_NON_DATA,
            dataIn = false,
            ckCond = true,
            hasData = false,
        )
        val result = passthrough.execute(cdb, null, 0, dataIn = false)
        val regs = AtaSenseDescriptorParser.parse(result.senseBytes)
        return interpretSmartReturnRegisters(regs)
    }

    private fun readSelfTestLog(protocol: SatProtocol): List<SmartSelfTestEntry> {
        val buf = ByteArray(512)
        val cdb = buildAtaCdb(
            protocol = protocol,
            feature = ATA_SMART_READ_LOG,
            sectorCount = 1,
            lbaLow = 0x06, // SMART Self-Test Log address
            lbaMid = SMART_LBA_MID,
            lbaHigh = SMART_LBA_HIGH,
            command = ATA_CMD_SMART,
            ataProtocol = PROTO_PIO_DATA_IN,
            dataIn = true,
            ckCond = false,
            hasData = true,
        )
        val result = passthrough.execute(cdb, buf, 512, dataIn = true)
        if (!result.passed || result.bytesTransferred < 512) return emptyList()
        return parseSelfTestLog(buf)
    }

    private fun buildAtaCdb(
        protocol: SatProtocol,
        feature: Int,
        sectorCount: Int,
        lbaLow: Int,
        lbaMid: Int,
        lbaHigh: Int,
        command: Int,
        ataProtocol: Int,
        dataIn: Boolean,
        ckCond: Boolean,
        hasData: Boolean,
    ): ByteArray = when (protocol) {
        SatProtocol.Sat16 -> Scsi.ataPassthrough16(
            feature = feature,
            sectorCount = sectorCount,
            lbaLow = lbaLow,
            lbaMid = lbaMid,
            lbaHigh = lbaHigh,
            command = command,
            protocol = ataProtocol,
            tDirIn = dataIn,
            ckCond = ckCond,
            hasData = hasData,
        )
        SatProtocol.Sat12 -> Scsi.ataPassthrough12(
            feature = feature,
            sectorCount = sectorCount,
            lbaLow = lbaLow,
            lbaMid = lbaMid,
            lbaHigh = lbaHigh,
            command = command,
            protocol = ataProtocol,
            tDirIn = dataIn,
            ckCond = ckCond,
            hasData = hasData,
        )
    }

    companion object {
        private const val ATA_CMD_IDENTIFY = 0xEC
        private const val ATA_CMD_SMART = 0xB0
        private const val ATA_SMART_READ_VALUES = 0xD0
        private const val ATA_SMART_READ_THRESHOLDS = 0xD1
        private const val ATA_SMART_EXEC_OFFLINE = 0xD4
        private const val ATA_SMART_READ_LOG = 0xD5
        private const val ATA_SMART_RETURN_STATUS = 0xDA
        private const val SMART_LBA_MID = 0x4F
        private const val SMART_LBA_HIGH = 0xC2
        private const val PROTO_NON_DATA = 3
        private const val PROTO_PIO_DATA_IN = 4

        fun parseIdentify(data: ByteArray): AtaIdentifyInfo {
            require(data.size >= 512)
            val serial = decodeAtaString(data, 10, 10)
            val firmware = decodeAtaString(data, 23, 4)
            val model = decodeAtaString(data, 27, 20)
            val word82 = getLe16(data, 82 * 2)
            val word85 = getLe16(data, 85 * 2)
            val rpm = getLe16(data, 217 * 2)
            val lba48 = getLe16(data, 100 * 2).toLong() or
                (getLe16(data, 101 * 2).toLong() shl 16) or
                (getLe16(data, 102 * 2).toLong() shl 32) or
                (getLe16(data, 103 * 2).toLong() shl 48)
            val lba28 = getLe16(data, 60 * 2).toLong() or (getLe16(data, 61 * 2).toLong() shl 16)
            return AtaIdentifyInfo(
                model = model.ifEmpty { "Unknown SATA Drive" },
                serial = serial,
                firmware = firmware,
                nominalMediaRotationRate = rpm,
                smartSupported = (word82 and 0x0001) != 0,
                smartEnabled = (word85 and 0x0001) != 0,
                totalSectors48 = if (lba48 > 0L) lba48 else lba28,
            )
        }

        fun parseThresholds(data: ByteArray): Map<Int, Int> {
            val map = LinkedHashMap<Int, Int>()
            for (i in 0 until 30) {
                val off = 2 + i * 12
                val id = data[off].toInt() and 0xff
                if (id == 0) continue
                map[id] = data[off + 1].toInt() and 0xff
            }
            return map
        }

        fun parseSmartAttributes(data: ByteArray, thresholds: Map<Int, Int>?): List<SmartAttribute> {
            val list = mutableListOf<SmartAttribute>()
            for (i in 0 until 30) {
                val off = 2 + i * 12
                val id = data[off].toInt() and 0xff
                if (id == 0) continue
                val flags = getLe16(data, off + 1)
                val value = data[off + 3].toInt() and 0xff
                val worst = data[off + 4].toInt() and 0xff
                var raw = 0L
                for (b in 0 until 6) {
                    raw = raw or ((data[off + 5 + b].toLong() and 0xffL) shl (8 * b))
                }
                val threshold = thresholds?.get(id)
                val severity = classifySeverity(id, flags, value, threshold, raw)
                list += SmartAttribute(
                    id = id,
                    name = ATTRIBUTE_NAMES[id] ?: "Attribute_$id",
                    flags = flags,
                    currentValue = value,
                    worstValue = worst,
                    threshold = threshold,
                    rawValue = raw,
                    severity = severity,
                )
            }
            return list
        }

        fun parseSelfTestLog(data: ByteArray): List<SmartSelfTestEntry> {
            if (data.size < 512) return emptyList()
            val list = mutableListOf<SmartSelfTestEntry>()
            for (i in 0 until 21) {
                val off = 2 + i * 24
                val lbaLow = data[off].toInt() and 0xff
                val statusByte = data[off + 1].toInt() and 0xff
                val hours = getLe16(data, off + 2)
                if (lbaLow == 0 && statusByte == 0 && hours == 0) continue
                val statusCode = statusByte ushr 4
                val remaining = (statusByte and 0x0f) * 10
                val failingLbaRaw = (data[off + 5].toLong() and 0xffL) or
                    ((data[off + 6].toLong() and 0xffL) shl 8) or
                    ((data[off + 7].toLong() and 0xffL) shl 16) or
                    ((data[off + 8].toLong() and 0xffL) shl 24)
                val failingLba = if (statusCode in 1..8 && failingLbaRaw != 0xffff_ffffL) failingLbaRaw else null
                list += SmartSelfTestEntry(
                    index = i + 1,
                    lbaLogByte = lbaLow,
                    statusByte = statusByte,
                    statusSummary = describeSelfTestStatus(statusCode),
                    remainingPercent = remaining,
                    lifetimeHours = hours,
                    failingLba = failingLba,
                )
            }
            return list
        }

        fun interpretSmartReturnRegisters(regs: AtaReturnRegisters?): SmartOverallHealth = when {
            regs == null -> SmartOverallHealth.Unknown
            regs.lbaMid == 0x4F && regs.lbaHigh == 0xC2 -> SmartOverallHealth.Passed
            regs.lbaMid == 0xF4 && regs.lbaHigh == 0x2C -> SmartOverallHealth.ThresholdExceeded
            else -> SmartOverallHealth.Unknown
        }

        private fun classifySeverity(
            id: Int,
            flags: Int,
            value: Int,
            threshold: Int?,
            raw: Long,
        ): SmartAttributeSeverity {
            val isPreFail = (flags and 0x01) != 0
            if (threshold != null && threshold > 0 && value <= threshold) {
                return if (isPreFail) SmartAttributeSeverity.Critical else SmartAttributeSeverity.Warning
            }
            return when (id) {
                5, 197, 198 -> when {
                    raw >= 100L -> SmartAttributeSeverity.Critical
                    raw > 0L -> SmartAttributeSeverity.Warning
                    else -> SmartAttributeSeverity.Ok
                }
                194, 190 -> {
                    val temp = (raw and 0xffL).toInt()
                    when {
                        temp >= 60 -> SmartAttributeSeverity.Critical
                        temp >= 50 -> SmartAttributeSeverity.Warning
                        else -> SmartAttributeSeverity.Ok
                    }
                }
                199 -> if (raw > 0L) SmartAttributeSeverity.Warning else SmartAttributeSeverity.Ok
                else -> SmartAttributeSeverity.Ok
            }
        }

        private fun extractTemperature(attr: SmartAttribute?): Int? {
            if (attr == null) return null
            val lowByte = (attr.rawValue and 0xffL).toInt()
            return if (lowByte in 1..100) lowByte else null
        }

        private fun describeSelfTestStatus(code: Int): String = when (code) {
            0 -> "Completed without error"
            1 -> "Aborted by host"
            2 -> "Interrupted by host reset"
            3 -> "Fatal/unknown test failure"
            4 -> "Failed (unknown element)"
            5 -> "Failed (electrical element)"
            6 -> "Failed (servo/seek element)"
            7 -> "Failed (read element)"
            8 -> "Failed (handling damage)"
            15 -> "Self-test in progress"
            else -> "Status code $code"
        }

        private fun decodeAtaString(data: ByteArray, startWord: Int, wordCount: Int): String {
            val chars = CharArray(wordCount * 2)
            for (i in 0 until wordCount) {
                val byteOff = (startWord + i) * 2
                // ATA strings are byte-swapped per 16-bit word
                chars[i * 2] = (data[byteOff + 1].toInt() and 0xff).toChar()
                chars[i * 2 + 1] = (data[byteOff].toInt() and 0xff).toChar()
            }
            return String(chars).trim()
        }

        private fun getLe16(data: ByteArray, offset: Int): Int =
            (data[offset].toInt() and 0xff) or ((data[offset + 1].toInt() and 0xff) shl 8)

        private val ATTRIBUTE_NAMES = mapOf(
            1 to "Raw_Read_Error_Rate",
            3 to "Spin_Up_Time",
            4 to "Start_Stop_Count",
            5 to "Reallocated_Sector_Ct",
            7 to "Seek_Error_Rate",
            9 to "Power_On_Hours",
            10 to "Spin_Retry_Count",
            12 to "Power_Cycle_Count",
            177 to "Wear_Leveling_Count",
            187 to "Reported_Uncorrect",
            188 to "Command_Timeout",
            190 to "Airflow_Temperature_Cel",
            192 to "Power-Off_Retract_Count",
            193 to "Load_Cycle_Count",
            194 to "Temperature_Celsius",
            196 to "Reallocated_Event_Count",
            197 to "Current_Pending_Sector",
            198 to "Offline_Uncorrectable",
            199 to "UDMA_CRC_Error_Count",
            231 to "SSD_Life_Left",
            233 to "Media_Wearout_Indicator",
            241 to "Total_LBAs_Written",
            242 to "Total_LBAs_Read",
        )
    }
}
