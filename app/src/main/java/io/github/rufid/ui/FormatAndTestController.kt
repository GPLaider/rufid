package io.github.rufid.ui

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.os.Build
import android.text.InputType
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import io.github.rufid.R
import io.github.rufid.check.CheckSeverity
import io.github.rufid.check.FakeCapacityReport
import io.github.rufid.check.FakeCapacityTester
import io.github.rufid.check.FakeCapacityVerdict
import io.github.rufid.check.FileSystemHealthChecker
import io.github.rufid.core.ByteFormatter
import io.github.rufid.core.ReinitializeConfirmation
import io.github.rufid.core.WriteReadBenchmark
import io.github.rufid.format.RecoveryVolumeLabel
import io.github.rufid.format.UsbRecoveryFormatter
import io.github.rufid.format.UsbRecoveryPlanner
import io.github.rufid.format.displayName
import io.github.rufid.fs.ReadOnlyVolumeOpener
import io.github.rufid.ntfs.NativeStandaloneNtfsFormatter
import io.github.rufid.ntfs.NtfsNativeTools
import io.github.rufid.ntfs.RealNtfsProcessLauncher
import io.github.rufid.partition.FileSystemType
import io.github.rufid.partition.MultiPartitionFormatter
import io.github.rufid.partition.MultiPartitionPlanner
import io.github.rufid.partition.MultiPartitionSpec
import io.github.rufid.partition.PartitionTableType
import io.github.rufid.usb.UsbDeviceOpener
import java.io.File

/**
 * Controller for the FORMAT & INTEGRITY tab:
 * - Single-partition format (FAT32 / exFAT / FAT16 / NTFS on MBR or GPT)
 * - Dual-partition layout (MBR or GPT)
 * - Fake capacity tester (quick probe + full sequential test + real-capacity recovery)
 * - Read-only FAT32/exFAT metadata health check & opt-in dirty flag clear
 * - Destructive sequential write+read benchmark
 */
@SuppressLint("SetTextI18n")
class FormatAndTestController(
    private val host: RufidHostCallbacks,
) {
    private val kit = RufidUiKit(host.context, host.palette)
    private var selectedTable: PartitionTableType = PartitionTableType.Mbr
    private var selectedFs: FileSystemType = FileSystemType.Fat32
    private var lastFakeReport: FakeCapacityReport? = null

    private lateinit var tableMbrBtn: Button
    private lateinit var tableGptBtn: Button
    private lateinit var fsFat32Btn: Button
    private lateinit var fsExFatBtn: Button
    private lateinit var fsFat16Btn: Button
    private lateinit var fsNtfsBtn: Button
    private lateinit var labelInput: EditText
    private lateinit var summaryText: TextView

    private fun string(resId: Int, vararg args: Any): String = host.context.getString(resId, *args)

    private fun tableLabel(table: PartitionTableType): String = when (table) {
        PartitionTableType.Mbr -> string(R.string.ctr_table_mbr)
        PartitionTableType.Gpt -> string(R.string.ctr_table_gpt)
    }

    private fun verdictLabel(verdict: FakeCapacityVerdict): String = when (verdict) {
        FakeCapacityVerdict.Genuine -> string(R.string.ctr_verdict_genuine)
        FakeCapacityVerdict.CounterfeitWraparound -> string(R.string.ctr_verdict_counterfeit)
        FakeCapacityVerdict.CorruptedOrUnwritable -> string(R.string.ctr_verdict_corrupted)
    }

    private fun severityLabel(severity: CheckSeverity): String = when (severity) {
        CheckSeverity.Ok -> string(R.string.ctr_severity_ok)
        CheckSeverity.Warning -> string(R.string.ctr_severity_warning)
        CheckSeverity.Error -> string(R.string.ctr_severity_error)
    }

    fun buildView(): View {
        val container = LinearLayout(host.context).apply {
            orientation = LinearLayout.VERTICAL
        }

        container.addView(kit.panel(string(R.string.ctr_format_panel_title)) {
            addView(kit.hintLabel(string(R.string.ctr_format_panel_hint)))
            tableMbrBtn = kit.actionButton(string(R.string.ctr_table_mbr), RufidButtonTone.Primary) { selectTable(PartitionTableType.Mbr) }
            tableGptBtn = kit.actionButton(string(R.string.ctr_table_gpt), RufidButtonTone.Secondary) { selectTable(PartitionTableType.Gpt) }
            addView(kit.buttonRow(tableMbrBtn, tableGptBtn))

            fsFat32Btn = kit.actionButton(string(R.string.ctr_fs_fat32), RufidButtonTone.Primary) { selectFs(FileSystemType.Fat32) }
            fsExFatBtn = kit.actionButton(string(R.string.ctr_fs_exfat), RufidButtonTone.Secondary) { selectFs(FileSystemType.ExFat) }
            fsFat16Btn = kit.actionButton(string(R.string.ctr_fs_fat16), RufidButtonTone.Secondary) { selectFs(FileSystemType.Fat16) }
            fsNtfsBtn = kit.actionButton(string(R.string.ctr_fs_ntfs), RufidButtonTone.Secondary) { selectFs(FileSystemType.Ntfs) }
            addView(kit.buttonRow(fsFat32Btn, fsExFatBtn))
            addView(kit.buttonRow(fsFat16Btn, fsNtfsBtn))

            labelInput = EditText(host.context).apply {
                hint = string(R.string.ctr_volume_label_hint)
                setSingleLine(true)
                textSize = 14f
                setTextColor(kit.ui.text)
                setHintTextColor(kit.ui.muted)
                background = kit.roundedDrawable(kit.ui.field, kit.ui.stroke, kit.dp(8))
                setPadding(kit.dp(12), kit.dp(8), kit.dp(12), kit.dp(8))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = kit.dp(10) }
            }
            addView(labelInput)

            addView(kit.buttonRow(
                kit.actionButton(string(R.string.ctr_action_format_drive), RufidButtonTone.Danger) { confirmSingleFormat(usableLimitBytes = null) },
                kit.actionButton(string(R.string.ctr_action_dual_partition), RufidButtonTone.Secondary) { promptDualPartition() },
            ))
        })

        container.addView(kit.panel(string(R.string.ctr_verify_panel_title)) {
            addView(kit.hintLabel(string(R.string.ctr_verify_panel_hint)))
            addView(kit.buttonRow(
                kit.actionButton(string(R.string.ctr_action_fake_quick), RufidButtonTone.Danger) { confirmFakeCapacityTest(full = false) },
                kit.actionButton(string(R.string.ctr_action_fake_full), RufidButtonTone.Danger) { confirmFakeCapacityTest(full = true) },
            ))
            addView(kit.buttonRow(
                kit.actionButton(string(R.string.ctr_action_check_fat), RufidButtonTone.Primary) { runFilesystemCheck() },
                kit.actionButton(string(R.string.ctr_action_benchmark), RufidButtonTone.Danger) { confirmWriteReadBenchmark() },
            ))
            summaryText = kit.bodyText(string(R.string.ctr_verify_summary_initial))
            addView(summaryText)
        })

        renderButtons()
        return container
    }

    private fun selectTable(table: PartitionTableType) {
        selectedTable = table
        renderButtons()
    }

    private fun selectFs(fs: FileSystemType) {
        selectedFs = fs
        renderButtons()
    }

    private fun renderButtons() {
        kit.applyTone(tableMbrBtn, if (selectedTable == PartitionTableType.Mbr) RufidButtonTone.Primary else RufidButtonTone.Secondary)
        kit.applyTone(tableGptBtn, if (selectedTable == PartitionTableType.Gpt) RufidButtonTone.Primary else RufidButtonTone.Secondary)
        kit.applyTone(fsFat32Btn, if (selectedFs == FileSystemType.Fat32) RufidButtonTone.Primary else RufidButtonTone.Secondary)
        kit.applyTone(fsExFatBtn, if (selectedFs == FileSystemType.ExFat) RufidButtonTone.Primary else RufidButtonTone.Secondary)
        kit.applyTone(fsFat16Btn, if (selectedFs == FileSystemType.Fat16) RufidButtonTone.Primary else RufidButtonTone.Secondary)
        kit.applyTone(fsNtfsBtn, if (selectedFs == FileSystemType.Ntfs) RufidButtonTone.Primary else RufidButtonTone.Secondary)
    }

    private fun confirmSingleFormat(usableLimitBytes: Long?) {
        val device = host.requireAuthorizedUsbDevice() ?: return
        val customLabel = labelInput.text?.toString()?.trim().orEmpty()
        val label = if (customLabel.isNotEmpty()) {
            RecoveryVolumeLabel.fromDeviceLabel(customLabel)
        } else {
            RecoveryVolumeLabel.fromDeviceLabel(device.label)
        }
        val capText = usableLimitBytes?.let {
            string(R.string.ctr_size_cap_usable, ByteFormatter.format(it))
        } ?: string(R.string.ctr_size_cap_full_drive)
        val tableName = tableLabel(selectedTable)
        val fsName = selectedFs.displayName()

        val input = EditText(host.context).apply {
            hint = string(R.string.ctr_confirm_type_r)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
            setSingleLine(true)
        }
        AlertDialog.Builder(host.context)
            .setTitle(string(R.string.ctr_format_confirm_title, fsName, tableName))
            .setMessage(
                string(
                    R.string.ctr_format_confirm_message,
                    device.label,
                    tableName,
                    fsName,
                    capText,
                    label,
                ),
            )
            .setView(input)
            .setNegativeButton(string(R.string.ctr_action_cancel), null)
            .setPositiveButton(string(R.string.ctr_action_format)) { _, _ ->
                if (!ReinitializeConfirmation.accepts(input.text?.toString().orEmpty())) {
                    host.postStatus(string(R.string.ctr_status_format_cancelled_r))
                    return@setPositiveButton
                }
                host.runIo(string(R.string.ctr_progress_formatting, fsName)) { token ->
                    UsbDeviceOpener.open(device).use { blockDevice ->
                        val plan = UsbRecoveryPlanner.create(
                            deviceSizeBytes = blockDevice.sizeBytes,
                            blockSize = blockDevice.blockSize,
                            fileSystemType = selectedFs,
                            tableType = selectedTable,
                            usableSizeLimitBytes = usableLimitBytes,
                        )
                        val ntfsFormatter = buildNtfsFormatter()
                        UsbRecoveryFormatter(blockDevice, ntfsFormatter).reinitialize(plan, label, token) { p ->
                            host.postProgress(
                                string(R.string.ctr_progress_formatting_percent, fsName, p.percent),
                                p.percent,
                            )
                        }
                        val doneMsg = string(
                            R.string.ctr_message_format_complete,
                            device.label,
                            tableName,
                            fsName,
                            label,
                        )
                        host.postUi {
                            summaryText.text = doneMsg
                            host.showMessage(string(R.string.ctr_dialog_format_complete_title), doneMsg)
                        }
                    }
                }
            }
            .show()
    }

    private fun promptDualPartition() {
        val device = host.requireAuthorizedUsbDevice() ?: return
        val input = EditText(host.context).apply {
            hint = string(R.string.ctr_dual_size_hint)
            inputType = InputType.TYPE_CLASS_NUMBER
            setText("256")
            setSingleLine(true)
        }
        AlertDialog.Builder(host.context)
            .setTitle(string(R.string.ctr_dual_title, tableLabel(selectedTable)))
            .setMessage(string(R.string.ctr_dual_message, device.label))
            .setView(input)
            .setNegativeButton(string(R.string.ctr_action_cancel), null)
            .setPositiveButton(string(R.string.ctr_action_create_format)) { _, _ ->
                val p1MiB = input.text?.toString()?.trim()?.toLongOrNull() ?: 256L
                host.runIo(string(R.string.ctr_progress_dual_create)) { token ->
                    UsbDeviceOpener.open(device).use { blockDevice ->
                        val p1Bytes = p1MiB.coerceAtLeast(64L) * 1024L * 1024L
                        val remaining = (blockDevice.sizeBytes - p1Bytes - 4L * 1024 * 1024).coerceAtLeast(32L * 1024 * 1024)
                        val plan = MultiPartitionPlanner.create(
                            deviceSizeBytes = blockDevice.sizeBytes,
                            blockSize = blockDevice.blockSize,
                            tableType = selectedTable,
                            specs = listOf(
                                MultiPartitionSpec(FileSystemType.Fat32, label = "BOOT", sizeBytes = p1Bytes, bootable = true),
                                MultiPartitionSpec(FileSystemType.ExFat, label = "DATA", sizeBytes = remaining),
                            ),
                        )
                        MultiPartitionFormatter(blockDevice, buildNtfsFormatter()).formatAll(plan, token) { p ->
                            host.postProgress(
                                string(R.string.ctr_progress_dual_percent, p.percent),
                                p.percent,
                            )
                        }
                        val msg = string(
                            R.string.ctr_message_dual_complete,
                            tableLabel(selectedTable),
                            device.label,
                            ByteFormatter.format(p1Bytes),
                        )
                        host.postUi {
                            summaryText.text = msg
                            host.showMessage(string(R.string.ctr_dialog_dual_complete_title), msg)
                        }
                    }
                }
            }
            .show()
    }

    private fun confirmFakeCapacityTest(full: Boolean) {
        val device = host.requireAuthorizedUsbDevice() ?: return
        val modeName = string(if (full) R.string.ctr_fake_mode_full else R.string.ctr_fake_mode_quick)
        AlertDialog.Builder(host.context)
            .setTitle(modeName)
            .setMessage(string(R.string.ctr_fake_confirm_message, device.label))
            .setNegativeButton(string(R.string.ctr_action_cancel), null)
            .setPositiveButton(string(R.string.ctr_action_run_test)) { _, _ ->
                host.runIo(modeName) { token ->
                    UsbDeviceOpener.open(device).use { blockDevice ->
                        val tester = FakeCapacityTester(blockDevice)
                        val report = if (full) {
                            tester.fullTest(cancellationToken = token) { p ->
                                host.postProgress(
                                    string(R.string.ctr_progress_mode_phase_percent, modeName, kit.phaseLabel(p.phase), p.percent),
                                    p.percent,
                                )
                            }
                        } else {
                            tester.quickProbe(cancellationToken = token) { p ->
                                host.postProgress(
                                    string(R.string.ctr_progress_mode_phase_percent, modeName, kit.phaseLabel(p.phase), p.percent),
                                    p.percent,
                                )
                            }
                        }
                        lastFakeReport = report
                        val msg = buildString {
                            appendLine(string(R.string.ctr_fake_report_verdict, verdictLabel(report.verdict)))
                            appendLine(string(R.string.ctr_fake_report_reported, ByteFormatter.format(report.reportedSizeBytes)))
                            appendLine(string(R.string.ctr_fake_report_verified, ByteFormatter.format(report.verifiedUsableBytes)))
                            appendLine(report.detail)
                        }.trim()
                        host.postUi {
                            summaryText.text = msg
                            if (!report.isGenuine && report.verifiedUsableBytes >= 64L * 1024 * 1024) {
                                AlertDialog.Builder(host.context)
                                    .setTitle(string(R.string.ctr_dialog_counterfeit_title))
                                    .setMessage(string(R.string.ctr_dialog_counterfeit_message, msg))
                                    .setNegativeButton(string(R.string.ctr_action_close), null)
                                    .setPositiveButton(string(R.string.ctr_action_format_true_size)) { _, _ ->
                                        confirmSingleFormat(usableLimitBytes = report.verifiedUsableBytes)
                                    }
                                    .show()
                            } else {
                                host.showMessage(modeName, msg)
                            }
                        }
                    }
                }
            }
            .show()
    }

    private fun runFilesystemCheck() {
        val device = host.requireAuthorizedUsbDevice() ?: return
        host.runIo(string(R.string.ctr_progress_fs_check)) { token ->
            UsbDeviceOpener.open(device).use { blockDevice ->
                val parts = ReadOnlyVolumeOpener.discoverPartitions(blockDevice)
                val target = parts.firstOrNull { it.fileSystem == "FAT32" || it.fileSystem == "exFAT" }
                    ?: throw IllegalStateException(string(R.string.ctr_error_no_fat_exfat, device.label))
                val checker = FileSystemHealthChecker(blockDevice)
                val report = checker.checkPartition(target.startLba, token)
                val text = buildString {
                    appendLine(string(R.string.ctr_fs_check_partition, target.index, target.tableType, target.startLba))
                    appendLine(string(R.string.ctr_fs_check_volume, report.fileSystem, report.volumeLabel ?: "-"))
                    appendLine(
                        string(
                            R.string.ctr_fs_check_flags,
                            string(if (report.isHealthy) R.string.ctr_value_yes else R.string.ctr_value_no),
                            string(if (report.dirtyFlagSet) R.string.ctr_value_yes else R.string.ctr_value_no),
                        ),
                    )
                    appendLine()
                    report.findings.forEach {
                        appendLine(string(R.string.ctr_fs_check_finding, severityLabel(it.severity), it.message))
                    }
                }.trim()
                host.postUi {
                    summaryText.text = text
                    if (report.dirtyFlagSet) {
                        AlertDialog.Builder(host.context)
                            .setTitle(string(R.string.ctr_dialog_fs_check_title))
                            .setMessage(string(R.string.ctr_fs_check_dirty_prompt, text))
                            .setNegativeButton(string(R.string.ctr_action_close), null)
                            .setPositiveButton(string(R.string.ctr_action_clear_dirty)) { _, _ ->
                                host.runIo(string(R.string.ctr_progress_clear_dirty)) {
                                    UsbDeviceOpener.open(device).use { dev ->
                                        val cleared = FileSystemHealthChecker(dev).clearDirtyFlag(target.startLba)
                                        host.postUi {
                                            host.showMessage(
                                                string(R.string.ctr_dialog_dirty_title),
                                                string(
                                                    if (cleared) R.string.ctr_message_dirty_cleared
                                                    else R.string.ctr_message_dirty_clear_noop,
                                                ),
                                            )
                                        }
                                    }
                                }
                            }
                            .show()
                    } else {
                        host.showMessage(string(R.string.ctr_dialog_fs_check_title), text)
                    }
                }
            }
        }
    }

    private fun confirmWriteReadBenchmark() {
        val device = host.requireAuthorizedUsbDevice() ?: return
        AlertDialog.Builder(host.context)
            .setTitle(string(R.string.ctr_benchmark_title))
            .setMessage(string(R.string.ctr_benchmark_message, device.label))
            .setNegativeButton(string(R.string.ctr_action_cancel), null)
            .setPositiveButton(string(R.string.ctr_action_run_benchmark)) { _, _ ->
                host.runIo(string(R.string.ctr_progress_benchmark)) { token ->
                    UsbDeviceOpener.open(device).use { blockDevice ->
                        val res = WriteReadBenchmark(blockDevice).run(cancellationToken = token) { p ->
                            host.postProgress(
                                string(R.string.ctr_progress_benchmark_phase_percent, kit.phaseLabel(p.phase), p.percent),
                                p.percent,
                            )
                        }
                        val msg = string(
                            R.string.ctr_benchmark_result,
                            ByteFormatter.format(res.writeResult.bytesPerSecond),
                            ByteFormatter.format(res.readResult.bytesPerSecond),
                        )
                        host.postUi {
                            summaryText.text = msg
                            host.showMessage(string(R.string.ctr_dialog_benchmark_title), msg)
                        }
                    }
                }
            }
            .show()
    }

    private fun buildNtfsFormatter(): NativeStandaloneNtfsFormatter {
        val ctx = host.context
        val extractDir = File(ctx.filesDir, "ntfs-tools").also { it.mkdirs() }
        val nativeDir = File(ctx.applicationInfo.nativeLibraryDir)
        return NativeStandaloneNtfsFormatter(
            nativeLibraryDir = extractDir,
            cacheDir = ctx.cacheDir,
            launcher = RealNtfsProcessLauncher.forAndroid(ctx.cacheDir),
            toolResolver = { name ->
                NtfsNativeTools.resolveFromContext(
                    nativeLibraryDir = nativeDir,
                    apkPath = ctx.applicationInfo.sourceDir,
                    extractDir = extractDir,
                    name = name,
                    preferredAbis = Build.SUPPORTED_ABIS,
                )
            },
        )
    }
}
