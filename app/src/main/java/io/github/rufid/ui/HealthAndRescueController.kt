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
import io.github.rufid.R
import io.github.rufid.archive.ArchiveEntryInfo
import io.github.rufid.core.ByteFormatter
import io.github.rufid.health.AtaIdentifyInfo
import io.github.rufid.health.BadSectorReallocator
import io.github.rufid.health.BadSectorWriteChallenge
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

    private fun string(resId: Int, vararg args: Any): String = host.context.getString(resId, *args)

    private fun selfTestLabel(mode: SmartSelfTestMode): String = when (mode) {
        SmartSelfTestMode.Short -> string(R.string.ctr_selftest_short)
        SmartSelfTestMode.Extended -> string(R.string.ctr_selftest_extended)
        SmartSelfTestMode.Conveyance -> string(R.string.ctr_selftest_conveyance)
        SmartSelfTestMode.Abort -> string(R.string.ctr_selftest_abort)
    }

    private fun badSectorWritePrompt(
        challenge: BadSectorWriteChallenge,
        allowZeroUnreadable: Boolean,
    ): String = string(
        R.string.ctr_bad_write_prompt,
        challenge.driveModel,
        challenge.driveSizeBytes,
        challenge.targetLbas.size,
        string(
            if (allowZeroUnreadable) R.string.ctr_bad_write_prompt_zero_yes
            else R.string.ctr_bad_write_prompt_zero_no,
        ),
        challenge.confirmationCode,
    )

    fun buildView(): View {
        val container = LinearLayout(host.context).apply {
            orientation = LinearLayout.VERTICAL
        }

        container.addView(kit.panel(string(R.string.ctr_health_panel_title)) {
            addView(kit.hintLabel(string(R.string.ctr_health_panel_hint)))
            addView(kit.buttonRow(
                kit.actionButton(string(R.string.ctr_action_read_smart), RufidButtonTone.Primary) { readHealthReport() },
                kit.actionButton(string(R.string.ctr_action_bridge_card), RufidButtonTone.Secondary) { runBridgeReportCard() },
            ))
            addView(kit.buttonRow(
                kit.actionButton(string(R.string.ctr_action_self_test), RufidButtonTone.Secondary) { promptSelfTest() },
                kit.actionButton(string(R.string.ctr_action_copy_report), RufidButtonTone.Secondary) { copyLastReport() },
            ))
            addView(kit.checkOption(string(R.string.ctr_option_redact_serial), checked = true) { redactSerial = it })
        })

        container.addView(kit.panel(string(R.string.ctr_rescue_panel_title)) {
            addView(kit.hintLabel(string(R.string.ctr_rescue_panel_hint)))
            addView(kit.buttonRow(
                kit.actionButton(string(R.string.ctr_action_surface_scan), RufidButtonTone.Primary) { runSurfaceScan() },
                kit.actionButton(string(R.string.ctr_action_rescue_copy), RufidButtonTone.Primary) { runResumableRescueCopy() },
            ))
            addView(kit.buttonRow(
                kit.actionButton(string(R.string.ctr_action_bad_sector_write), RufidButtonTone.Danger) { promptGuardedBadSectorWrite() },
            ))
            reportPreview = kit.bodyText(string(R.string.ctr_health_report_initial))
            addView(reportPreview)
        })

        return container
    }

    private fun runBridgeReportCard() {
        val device = host.requireAuthorizedUsbDevice() ?: return
        host.runIo(string(R.string.ctr_progress_probe_bridge)) {
            UsbDeviceOpener.open(device).use { blockDevice ->
                val caps = BridgeReportCard(blockDevice).probe()
                val text = caps.formatReport()
                lastReportText = text
                host.postUi {
                    reportPreview.text = text.trim()
                    host.showMessage(string(R.string.ctr_dialog_bridge_title), text)
                }
            }
        }
    }

    private fun readHealthReport() {
        val device = host.requireAuthorizedUsbDevice() ?: return
        host.runIo(string(R.string.ctr_progress_read_smart)) {
            UsbDeviceOpener.open(device).use { blockDevice ->
                val sata = runCatching { SatSmartReader(blockDevice).readSmartReport() }.getOrNull()
                if (sata != null) {
                    lastSmartReport = sata
                    lastIsNvme = false
                    val text = sata.formatReport(redactSerial = redactSerial)
                    lastReportText = text
                    host.postUi {
                        reportPreview.text = text.trim()
                        host.showMessage(string(R.string.ctr_dialog_sata_smart_title), text)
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
                    host.showMessage(string(R.string.ctr_dialog_nvme_health_title), text)
                }
            }
        }
    }

    private fun promptSelfTest() {
        val device = host.requireAuthorizedUsbDevice() ?: return
        val modes = SmartSelfTestMode.entries
        val labels = modes.map { selfTestLabel(it) }.toTypedArray()
        AlertDialog.Builder(host.context)
            .setTitle(string(R.string.ctr_selftest_title))
            .setItems(labels) { _, which ->
                val mode = modes[which]
                val label = selfTestLabel(mode)
                host.runIo(label) {
                    UsbDeviceOpener.open(device).use { blockDevice ->
                        SatSmartReader(blockDevice).executeSelfTest(mode)
                        host.postUi {
                            host.showMessage(label, string(R.string.ctr_selftest_command_sent, device.label))
                        }
                    }
                }
            }
            .show()
    }

    private fun runSurfaceScan() {
        val device = host.requireAuthorizedUsbDevice() ?: return
        host.runIo(string(R.string.ctr_progress_surface_scan, device.label)) { token ->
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
                    host.postProgress(
                        string(R.string.ctr_progress_surface_scan_percent, p.percent, p.bytesDone, p.bytesTotal),
                        p.percent,
                    )
                }
                lastScanReport = report
                val text = buildString {
                    appendLine(string(R.string.ctr_surface_summary_header))
                    appendLine(string(R.string.ctr_surface_summary_scanned, report.scannedSectors))
                    appendLine(
                        string(
                            R.string.ctr_surface_summary_method,
                            string(
                                if (report.usedScsiVerify) R.string.ctr_method_scsi_verify
                                else R.string.ctr_method_block_read,
                            ),
                        ),
                    )
                    appendLine(
                        string(
                            R.string.ctr_surface_summary_latency,
                            report.averageLatencyMs,
                            report.maxLatencyMs,
                            report.latencyBuckets.size,
                        ),
                    )
                    report.peakTemperatureCelsius?.let {
                        appendLine(string(R.string.ctr_surface_summary_peak_temp, it))
                    }
                    if (report.stoppedForTemperature) {
                        appendLine(string(R.string.ctr_surface_summary_thermal_stop))
                    }
                    appendLine(string(R.string.ctr_surface_summary_bad_sectors, report.badSectors.size))
                    report.badSectors.take(20).forEach { b ->
                        appendLine(string(R.string.ctr_surface_bad_sector_row, b.lba, b.detail))
                    }
                }
                lastReportText = text
                host.postUi {
                    reportPreview.text = text.trim()
                    host.showMessage(string(R.string.ctr_dialog_surface_scan_complete), text)
                }
            }
        }
    }

    private fun runResumableRescueCopy() {
        val device = host.requireAuthorizedUsbDevice() ?: return
        host.requestExportTree { treeUri ->
            host.runIo(string(R.string.ctr_progress_rescue_copy)) { token ->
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
                        host.postProgress(
                            string(
                                R.string.ctr_progress_rescue_phase,
                                kit.phaseLabel(p.phase),
                                p.percent,
                                ByteFormatter.format(p.bytesDone),
                            ),
                            p.percent,
                        )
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

                val msg = buildString {
                    appendLine(
                        string(
                            R.string.ctr_rescue_report_rescued,
                            ByteFormatter.format(res.rescuedBytes),
                            ByteFormatter.format(res.totalBytes),
                        ),
                    )
                    appendLine(
                        string(
                            R.string.ctr_rescue_report_bad,
                            ByteFormatter.format(res.badBytes),
                            res.badSectorRanges.size,
                        ),
                    )
                    append(string(R.string.ctr_rescue_report_exported))
                }
                lastReportText = msg
                host.postUi {
                    reportPreview.text = msg
                    host.showMessage(string(R.string.ctr_dialog_rescue_complete), msg)
                }
            }
        }
    }

    private fun promptGuardedBadSectorWrite() {
        val device = host.requireAuthorizedUsbDevice() ?: return
        val smart = lastSmartReport
        if (lastIsNvme || smart == null) {
            host.showMessage(
                string(R.string.ctr_dialog_bad_write_refused_title),
                string(R.string.ctr_message_bad_write_refused),
            )
            return
        }
        val identify: AtaIdentifyInfo = smart.identify

        host.runIo(string(R.string.ctr_progress_prepare_bad_write)) {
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
                        text = string(R.string.ctr_option_zero_unreadable)
                        isChecked = false
                    }
                    val codeInput = EditText(host.context).apply {
                        hint = string(R.string.ctr_hint_type_code, previewChallenge.confirmationCode)
                        inputType = InputType.TYPE_CLASS_NUMBER
                        setSingleLine(true)
                    }
                    dialogLayout.addView(zeroBox)
                    dialogLayout.addView(codeInput)

                    val dialog = AlertDialog.Builder(host.context)
                        .setTitle(string(R.string.ctr_dialog_bad_write_title))
                        .setMessage(badSectorWritePrompt(previewChallenge, zeroBox.isChecked))
                        .setView(dialogLayout)
                        .setNegativeButton(string(R.string.ctr_action_cancel), null)
                        .setPositiveButton(string(R.string.ctr_action_execute)) { _, _ ->
                            val allowZero = zeroBox.isChecked
                            val typed = codeInput.text?.toString().orEmpty()
                            val finalChallenge = previewChallenge.copy(allowZeroUnreadable = allowZero)
                            host.runIo(string(R.string.ctr_progress_bad_write)) { token ->
                                UsbDeviceOpener.open(device).use { dev ->
                                    val runner = BadSectorReallocator(dev, SatSmartReader(dev))
                                    val res = runner.executeConfirmed(
                                        identify = identify,
                                        challenge = finalChallenge,
                                        typedConfirmation = typed,
                                        isNvme = lastIsNvme,
                                        cancellationToken = token,
                                    ) { p ->
                                        host.postProgress(
                                            string(R.string.ctr_progress_bad_write_percent, p.bytesDone, p.bytesTotal),
                                            p.percent,
                                        )
                                    }
                                    val msg = buildString {
                                        appendLine(string(R.string.ctr_bad_write_attempted, res.attemptedSectors))
                                        appendLine(string(R.string.ctr_bad_write_rewritten, res.rewrittenReadableSectors))
                                        appendLine(string(R.string.ctr_bad_write_zeroed, res.zeroedUnreadableSectors))
                                        appendLine(string(R.string.ctr_bad_write_skipped, res.skippedUnreadableSectors))
                                        appendLine(string(R.string.ctr_bad_write_failed, res.failedSectors))
                                        res.smartBefore?.let { b ->
                                            appendLine(
                                                string(
                                                    R.string.ctr_bad_write_smart_before,
                                                    b.reallocatedSectors,
                                                    b.pendingSectors,
                                                    b.uncorrectableSectors,
                                                ),
                                            )
                                        }
                                        res.smartAfter?.let { a ->
                                            appendLine(
                                                string(
                                                    R.string.ctr_bad_write_smart_after,
                                                    a.reallocatedSectors,
                                                    a.pendingSectors,
                                                    a.uncorrectableSectors,
                                                ),
                                            )
                                        }
                                    }
                                    lastReportText = msg
                                    host.postUi {
                                        reportPreview.text = msg.trim()
                                        host.showMessage(string(R.string.ctr_dialog_bad_write_complete), msg)
                                    }
                                }
                            }
                        }
                        .create()
                    zeroBox.setOnCheckedChangeListener { _, checked ->
                        dialog.findViewById<TextView>(android.R.id.message)?.text =
                            badSectorWritePrompt(previewChallenge, checked)
                    }
                    dialog.show()
                }
            }
        }
    }

    private fun copyLastReport() {
        if (lastReportText.isBlank()) {
            host.postStatus(string(R.string.ctr_status_no_report))
            return
        }
        val cm = host.context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(string(R.string.ctr_clipboard_report_label), lastReportText))
        host.postStatus(string(R.string.ctr_status_report_copied))
    }
}
