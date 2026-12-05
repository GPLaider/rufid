package io.github.rufid.ui

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.text.InputType
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import io.github.rufid.archive.ArchiveEntryInfo
import io.github.rufid.core.ByteFormatter
import io.github.rufid.health.AtaIdentifyInfo
import io.github.rufid.health.BadSectorReallocator
import io.github.rufid.health.BridgeReportCard
import io.github.rufid.health.NvmeUsbBridgeReader
import io.github.rufid.health.RescueCopier
import io.github.rufid.health.SatSmartReader
import io.github.rufid.health.SatSmartReport
import io.github.rufid.health.SmartSelfTestMode
import io.github.rufid.health.SurfaceScanReport
import io.github.rufid.health.SurfaceScanner
import io.github.rufid.storage.SafTreeArchiveSink
import io.github.rufid.usb.UsbDeviceOpener
import java.io.File

/**
 * Controller for the HEALTH & RESCUE tab (SectorForge parity):
 * - USB Bridge Report Card (SCSI INQUIRY, SAT-16, SAT-12, VERIFY, NVMe)
 * - SATA SMART & NVMe Health Log viewer (with serial redaction & copy)
 * - Drive self-tests (Short / Conveyance / Extended / Abort)
 * - Read-only Surface Scan & 1 MiB latency map (60 C thermal guard)
 * - Resumable ddrescue-style Rescue Copy with persistent mapfile
 * - Guarded HDD-only Bad-Sector Reallocation Write (matching SectorForge gates)
 */
@SuppressLint("SetTextI18n")
class HealthAndRescueController(
    private val host: RufidHostCallbacks,
) {
    private val kit = RufidUiKit(host.context, host.palette)
    private var redactSerial: Boolean = true
    private var lastSmartReport: SatSmartReport? = null
    private var lastScanReport: SurfaceScanReport? = null
    private var lastIsNvme: Boolean = false
    private var lastReportText: String = ""

    private lateinit var reportPreview: TextView

    fun buildView(): View {
        val container = LinearLayout(host.context).apply {
            orientation = LinearLayout.VERTICAL
        }

        container.addView(kit.panel("Drive health & SMART (read-only)") {
            addView(kit.hintLabel("Reads SMART via SAT-16/SAT-12 or NVMe bridge pass-through. Never writes unless bad-sector write-back is explicitly confirmed."))
            addView(kit.buttonRow(
                kit.actionButton("READ SMART / NVME", RufidButtonTone.Primary) { readHealthReport() },
                kit.actionButton("BRIDGE CARD", RufidButtonTone.Secondary) { runBridgeReportCard() },
            ))
            addView(kit.buttonRow(
                kit.actionButton("SELF-TEST", RufidButtonTone.Secondary) { promptSelfTest() },
                kit.actionButton("COPY REPORT", RufidButtonTone.Secondary) { copyLastReport() },
            ))
            addView(kit.checkOption("Redact serial number in reports", checked = true) { redactSerial = it })
        })

        container.addView(kit.panel("Surface scan & failing-drive rescue") {
            addView(kit.hintLabel("Surface scan uses SCSI VERIFY (fallback READ) with 60 °C thermal stop. Rescue copy skips bad spans first and resumes via mapfile."))
            addView(kit.buttonRow(
                kit.actionButton("SURFACE SCAN", RufidButtonTone.Primary) { runSurfaceScan() },
                kit.actionButton("RESCUE COPY", RufidButtonTone.Primary) { runResumableRescueCopy() },
            ))
            addView(kit.buttonRow(
                kit.actionButton("BAD-SECTOR WRITE (HDD)", RufidButtonTone.Danger) { promptGuardedBadSectorWrite() },
            ))
            reportPreview = kit.bodyText("No drive health report captured yet.")
            addView(reportPreview)
        })

        return container
    }

    private fun runBridgeReportCard() {
        val device = host.requireAuthorizedUsbDevice() ?: return
        host.runIo("Probing USB bridge") {
            UsbDeviceOpener.open(device).use { blockDevice ->
                val caps = BridgeReportCard(blockDevice).probe()
                val text = caps.formatReport()
                lastReportText = text
                host.postUi {
                    reportPreview.text = text.trim()
                    host.showMessage("USB Bridge Report Card", text)
                }
            }
        }
    }

    private fun readHealthReport() {
        val device = host.requireAuthorizedUsbDevice() ?: return
        host.runIo("Reading drive SMART health") {
            UsbDeviceOpener.open(device).use { blockDevice ->
                val sata = runCatching { SatSmartReader(blockDevice).readSmartReport() }.getOrNull()
                if (sata != null) {
                    lastSmartReport = sata
                    lastIsNvme = false
                    val text = sata.formatReport(redactSerial = redactSerial)
                    lastReportText = text
                    host.postUi {
                        reportPreview.text = text.trim()
                        host.showMessage("SATA SMART Health", text)
                    }
                    return@use
                }

                val nvme = NvmeUsbBridgeReader(blockDevice).readHealthLog()
                lastSmartReport = null
                lastIsNvme = true
                val text = nvme.formatReport()
                lastReportText = text
                host.postUi {
                    reportPreview.text = text.trim()
                    host.showMessage("NVMe Health Log", text)
                }
            }
        }
    }

    private fun promptSelfTest() {
        val device = host.requireAuthorizedUsbDevice() ?: return
        val modes = SmartSelfTestMode.entries
        val labels = modes.map { it.label }.toTypedArray()
        AlertDialog.Builder(host.context)
            .setTitle("Run Drive Self-Test")
            .setItems(labels) { _, which ->
                val mode = modes[which]
                host.runIo(mode.label) {
                    UsbDeviceOpener.open(device).use { blockDevice ->
                        SatSmartReader(blockDevice).executeSelfTest(mode)
                        host.postUi {
                            host.showMessage(mode.label, "Command sent to ${device.label}. Re-read SMART after test finishes to inspect the self-test log.")
                        }
                    }
                }
            }
            .show()
    }

    private fun runSurfaceScan() {
        val device = host.requireAuthorizedUsbDevice() ?: return
        host.runIo("Surface scanning ${device.label}") { token ->
            UsbDeviceOpener.open(device).use { blockDevice ->
                val smartReader = SatSmartReader(blockDevice)
                val tempProvider: () -> Int? = {
                    runCatching { smartReader.readSmartReport().temperatureCelsius }.getOrNull()
                }
                val report = SurfaceScanner(
                    blockDevice = blockDevice,
                    passthrough = blockDevice,
                    temperatureProvider = tempProvider,
                    maxTemperatureCelsius = 60,
                ).scan(cancellationToken = token) { p ->
                    host.postProgress("Surface scan: ${p.percent}% (${p.bytesDone}/${p.bytesTotal} sectors)", p.percent)
                }
                lastScanReport = report
                val text = buildString {
                    appendLine("=== Surface Scan Summary ===")
                    appendLine("Scanned sectors: ${report.scannedSectors}")
                    appendLine("Method: ${if (report.usedScsiVerify) "SCSI VERIFY" else "Block READ"}")
                    appendLine("Latency avg/max: ${report.averageLatencyMs} ms / ${report.maxLatencyMs} ms (${report.latencyBuckets.size} buckets)")
                    report.peakTemperatureCelsius?.let { appendLine("Peak temperature: $it °C") }
                    if (report.stoppedForTemperature) appendLine("STOPPED: drive reached thermal safety limit (60 °C).")
                    appendLine("Bad/retried sectors: ${report.badSectors.size}")
                    report.badSectors.take(20).forEach { b ->
                        appendLine("  LBA ${b.lba}: ${b.detail}")
                    }
                }
                lastReportText = text
                host.postUi {
                    reportPreview.text = text.trim()
                    host.showMessage("Surface Scan Complete", text)
                }
            }
        }
    }

    private fun runResumableRescueCopy() {
        val device = host.requireAuthorizedUsbDevice() ?: return
        host.requestExportTree { treeUri ->
            host.runIo("Resumable rescue copy") { token ->
                val rescueDir = File(host.context.filesDir, "rescue").also { it.mkdirs() }
                val safeKey = "${device.device.vendorId}_${device.device.productId}"
                val stageImg = File(rescueDir, "rescue_$safeKey.img")
                val mapFile = File(rescueDir, "rescue_$safeKey.map")

                val res = UsbDeviceOpener.open(device).use { blockDevice ->
                    RescueCopier(blockDevice).rescue(
                        destinationFile = stageImg,
                        mapfile = mapFile,
                        cancellationToken = token,
                    ) { p ->
                        host.postProgress("Rescue (${p.phase}): ${p.percent}% (${ByteFormatter.format(p.bytesDone)})", p.percent)
                    }
                }

                // Export rescued image and mapfile to selected SAF folder
                val sink = SafTreeArchiveSink(host.context.contentResolver, treeUri)
                sink.openEntry(ArchiveEntryInfo("rescue_$safeKey.img", stageImg.length(), false)).use { out ->
                    stageImg.inputStream().use { it.copyTo(out, 256 * 1024) }
                }
                sink.openEntry(ArchiveEntryInfo("rescue_$safeKey.map", mapFile.length(), false)).use { out ->
                    mapFile.inputStream().use { it.copyTo(out) }
                }

                val msg = "Rescued: ${ByteFormatter.format(res.rescuedBytes)} / ${ByteFormatter.format(res.totalBytes)}\n" +
                    "Unrecoverable bad bytes: ${ByteFormatter.format(res.badBytes)} (${res.badSectorRanges.size} spans)\n" +
                    "Exported image + mapfile to selected folder."
                lastReportText = msg
                host.postUi {
                    reportPreview.text = msg
                    host.showMessage("Rescue Copy Complete", msg)
                }
            }
        }
    }

    private fun promptGuardedBadSectorWrite() {
        val device = host.requireAuthorizedUsbDevice() ?: return
        val smart = lastSmartReport
        if (lastIsNvme || smart == null) {
            host.showMessage(
                "Bad-Sector Write Refused",
                "Read SATA SMART first to confirm an HDD target. Bad-sector writes are refused on SSD/NVMe drives and when drive identity is unknown.",
            )
            return
        }
        val identify: AtaIdentifyInfo = smart.identify

        host.runIo("Preparing bad-sector write challenge") {
            UsbDeviceOpener.open(device).use { blockDevice ->
                val reallocator = BadSectorReallocator(blockDevice, SatSmartReader(blockDevice))
                val lbas = reallocator.extractDiscoveredLbas(lastScanReport, smart)
                val previewChallenge = reallocator.buildChallenge(identify, lbas, allowZeroUnreadable = false, isNvme = lastIsNvme)

                host.postUi {
                    val dialogLayout = LinearLayout(host.context).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(kit.dp(16), kit.dp(8), kit.dp(16), kit.dp(4))
                    }
                    val zeroBox = CheckBox(host.context).apply {
                        text = "Overwrite unreadable sectors with zeros (DESTRUCTIVE)"
                        isChecked = false
                    }
                    val codeInput = EditText(host.context).apply {
                        hint = "Type ${previewChallenge.confirmationCode}"
                        inputType = InputType.TYPE_CLASS_NUMBER
                        setSingleLine(true)
                    }
                    dialogLayout.addView(zeroBox)
                    dialogLayout.addView(codeInput)

                    AlertDialog.Builder(host.context)
                        .setTitle("Guarded Bad-Sector Write (HDD Only)")
                        .setMessage(previewChallenge.promptMessage())
                        .setView(dialogLayout)
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Execute") { _, _ ->
                            val allowZero = zeroBox.isChecked
                            val typed = codeInput.text?.toString().orEmpty()
                            val finalChallenge = previewChallenge.copy(allowZeroUnreadable = allowZero)
                            host.runIo("Bad-sector write-back") { token ->
                                UsbDeviceOpener.open(device).use { dev ->
                                    val runner = BadSectorReallocator(dev, SatSmartReader(dev))
                                    val res = runner.executeConfirmed(
                                        identify = identify,
                                        challenge = finalChallenge,
                                        typedConfirmation = typed,
                                        isNvme = lastIsNvme,
                                        cancellationToken = token,
                                    ) { p ->
                                        host.postProgress("Bad-sector write: ${p.bytesDone}/${p.bytesTotal}", p.percent)
                                    }
                                    val msg = buildString {
                                        appendLine("Attempted: ${res.attemptedSectors}")
                                        appendLine("Rewritten readable sectors: ${res.rewrittenReadableSectors}")
                                        appendLine("Zeroed unreadable sectors: ${res.zeroedUnreadableSectors}")
                                        appendLine("Skipped unreadable sectors: ${res.skippedUnreadableSectors}")
                                        appendLine("Failed: ${res.failedSectors}")
                                        res.smartBefore?.let { b ->
                                            appendLine("SMART before: reallocated=${b.reallocatedSectors}, pending=${b.pendingSectors}, uncorrectable=${b.uncorrectableSectors}")
                                        }
                                        res.smartAfter?.let { a ->
                                            appendLine("SMART after:  reallocated=${a.reallocatedSectors}, pending=${a.pendingSectors}, uncorrectable=${a.uncorrectableSectors}")
                                        }
                                    }
                                    lastReportText = msg
                                    host.postUi {
                                        reportPreview.text = msg.trim()
                                        host.showMessage("Bad-Sector Write Complete", msg)
                                    }
                                }
                            }
                        }
                        .show()
                }
            }
        }
    }

    private fun copyLastReport() {
        if (lastReportText.isBlank()) {
            host.postStatus("No report available to copy yet.")
            return
        }
        val cm = host.context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("Rufid Health Report", lastReportText))
        host.postStatus("Health report copied to clipboard.")
    }
}
