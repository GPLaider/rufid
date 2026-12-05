package io.github.rufid.health

import io.github.rufid.usb.Scsi
import io.github.rufid.usb.ScsiPassthrough

data class ScsiInquiryInfo(
    val vendor: String,
    val product: String,
    val revision: String,
)

data class BridgeCapabilities(
    val inquiry: ScsiInquiryInfo?,
    val sat16Supported: Boolean,
    val sat12Supported: Boolean,
    val verify10Supported: Boolean,
    val nvmeBridge: NvmeBridgeProtocol?,
) {
    fun formatReport(): String = buildString {
        appendLine("=== USB Bridge Report Card ===")
        if (inquiry != null) {
            appendLine("SCSI INQUIRY: ${inquiry.vendor} ${inquiry.product} (rev ${inquiry.revision})")
        } else {
            appendLine("SCSI INQUIRY: unsupported")
        }
        appendLine("SAT-16 ATA PASS-THROUGH (0x85): ${if (sat16Supported) "SUPPORTED" else "no"}")
        appendLine("SAT-12 ATA PASS-THROUGH (0xA1): ${if (sat12Supported) "SUPPORTED" else "no"}")
        appendLine("SCSI VERIFY(10) (0x2F):         ${if (verify10Supported) "SUPPORTED" else "no (falls back to READ)"}")
        appendLine("NVMe Pass-Through:              ${nvmeBridge?.label ?: "none detected"}")
    }
}

/**
 * Probes which diagnostic SCSI opcodes a connected USB enclosure/bridge forwards.
 * Strictly read-only.
 */
class BridgeReportCard(
    private val passthrough: ScsiPassthrough,
) {
    fun probe(): BridgeCapabilities {
        val inquiry = probeInquiry()
        val smart = SatSmartReader(passthrough)
        val sat16 = runCatching { smart.readIdentify(SatProtocol.Sat16) }.isSuccess
        val sat12 = runCatching { smart.readIdentify(SatProtocol.Sat12) }.isSuccess
        val verify10 = runCatching {
            passthrough.execute(Scsi.verify10(0, 1), null, 0, dataIn = false).passed
        }.getOrDefault(false)
        val nvme = if (!sat16 && !sat12) {
            NvmeUsbBridgeReader(passthrough).detectBridge()
        } else {
            null
        }
        return BridgeCapabilities(
            inquiry = inquiry,
            sat16Supported = sat16,
            sat12Supported = sat12,
            verify10Supported = verify10,
            nvmeBridge = nvme,
        )
    }

    private fun probeInquiry(): ScsiInquiryInfo? {
        val buf = ByteArray(36)
        val res = runCatching { passthrough.execute(Scsi.inquiry(36), buf, 36, dataIn = true) }.getOrNull()
            ?: return null
        if (!res.passed || res.bytesTransferred < 36) return null
        return ScsiInquiryInfo(
            vendor = buf.copyOfRange(8, 16).toString(Charsets.US_ASCII).trim(),
            product = buf.copyOfRange(16, 32).toString(Charsets.US_ASCII).trim(),
            revision = buf.copyOfRange(32, 36).toString(Charsets.US_ASCII).trim(),
        )
    }
}
