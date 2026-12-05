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
import io.github.rufid.check.FakeCapacityReport
import io.github.rufid.check.FakeCapacityTester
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

    fun buildView(): View {
        val container = LinearLayout(host.context).apply {
            orientation = LinearLayout.VERTICAL
        }

        container.addView(kit.panel("Format & partition") {
            addView(kit.hintLabel("Select partition table and filesystem, then confirm with R before erasing."))
            tableMbrBtn = kit.actionButton("MBR", RufidButtonTone.Primary) { selectTable(PartitionTableType.Mbr) }
            tableGptBtn = kit.actionButton("GPT", RufidButtonTone.Secondary) { selectTable(PartitionTableType.Gpt) }
            addView(kit.buttonRow(tableMbrBtn, tableGptBtn))

            fsFat32Btn = kit.actionButton("FAT32", RufidButtonTone.Primary) { selectFs(FileSystemType.Fat32) }
            fsExFatBtn = kit.actionButton("exFAT", RufidButtonTone.Secondary) { selectFs(FileSystemType.ExFat) }
            fsFat16Btn = kit.actionButton("FAT16", RufidButtonTone.Secondary) { selectFs(FileSystemType.Fat16) }
            fsNtfsBtn = kit.actionButton("NTFS", RufidButtonTone.Secondary) { selectFs(FileSystemType.Ntfs) }
            addView(kit.buttonRow(fsFat32Btn, fsExFatBtn))
            addView(kit.buttonRow(fsFat16Btn, fsNtfsBtn))

            labelInput = EditText(host.context).apply {
                hint = "Volume label (optional, auto from drive name)"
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
                kit.actionButton("FORMAT DRIVE", RufidButtonTone.Danger) { confirmSingleFormat(usableLimitBytes = null) },
                kit.actionButton("DUAL PARTITION", RufidButtonTone.Secondary) { promptDualPartition() },
            ))
        })

        container.addView(kit.panel("Drive verification & counterfeit check") {
            addView(kit.hintLabel("Quick/Full capacity tests write deterministic tagged sectors (DESTRUCTIVE). Filesystem check is read-only."))
            addView(kit.buttonRow(
                kit.actionButton("FAKE TEST (QUICK)", RufidButtonTone.Danger) { confirmFakeCapacityTest(full = false) },
                kit.actionButton("FAKE TEST (FULL)", RufidButtonTone.Danger) { confirmFakeCapacityTest(full = true) },
            ))
            addView(kit.buttonRow(
                kit.actionButton("CHECK FAT/exFAT", RufidButtonTone.Primary) { runFilesystemCheck() },
                kit.actionButton("WRITE+READ BENCH", RufidButtonTone.Danger) { confirmWriteReadBenchmark() },
            ))
            summaryText = kit.bodyText("No format or integrity check run yet.")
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
        val capText = usableLimitBytes?.let { "capped to real usable ${ByteFormatter.format(it)}" } ?: "full drive"

        val input = EditText(host.context).apply {
            hint = "Type R to confirm"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
            setSingleLine(true)
        }
        AlertDialog.Builder(host.context)
            .setTitle("Format ${selectedFs.displayName()} (${selectedTable.name})")
            .setMessage(
                "Target: ${device.label}\n" +
                    "Layout: ${selectedTable.name} / ${selectedFs.displayName()} ($capText)\n" +
                    "Label: $label\n\n" +
                    "ALL data on this drive will be erased. Type R to proceed.",
            )
            .setView(input)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Format") { _, _ ->
                if (!ReinitializeConfirmation.accepts(input.text?.toString().orEmpty())) {
                    host.postStatus("Format cancelled: confirmation R did not match.")
                    return@setPositiveButton
                }
                host.runIo("Formatting ${selectedFs.displayName()}") { token ->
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
                            host.postProgress("Formatting ${selectedFs.displayName()}: ${p.percent}%", p.percent)
                        }
                        val doneMsg = "Formatted ${device.label} as ${selectedTable.name} ${selectedFs.displayName()} ($label), verified."
                        host.postUi {
                            summaryText.text = doneMsg
                            host.showMessage("Format complete", doneMsg)
                        }
                    }
                }
            }
            .show()
    }

    private fun promptDualPartition() {
        val device = host.requireAuthorizedUsbDevice() ?: return
        val input = EditText(host.context).apply {
            hint = "First partition size in MiB (e.g. 256)"
            inputType = InputType.TYPE_CLASS_NUMBER
            setText("256")
            setSingleLine(true)
        }
        AlertDialog.Builder(host.context)
            .setTitle("Dual Partition (${selectedTable.name}: FAT32 + exFAT)")
            .setMessage("Creates Partition 1 (FAT32) of the specified size and Partition 2 (exFAT) filling the rest of ${device.label}. ALL data will be erased.")
            .setView(input)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Create & Format") { _, _ ->
                val p1MiB = input.text?.toString()?.trim()?.toLongOrNull() ?: 256L
                host.runIo("Creating dual-partition layout") { token ->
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
                            host.postProgress("Multi-partition format: ${p.percent}%", p.percent)
                        }
                        val msg = "Created 2 ${selectedTable.name} partitions on ${device.label}: FAT32 (${ByteFormatter.format(p1Bytes)}) + exFAT."
                        host.postUi {
                            summaryText.text = msg
                            host.showMessage("Multi-partition complete", msg)
                        }
                    }
                }
            }
            .show()
    }

    private fun confirmFakeCapacityTest(full: Boolean) {
        val device = host.requireAuthorizedUsbDevice() ?: return
        val modeName = if (full) "Full sequential capacity test" else "Quick boundary capacity probe"
        AlertDialog.Builder(host.context)
            .setTitle(modeName)
            .setMessage("Target: ${device.label}\n\nThis test WRITES deterministic verification sectors across the drive to detect fake/counterfeit capacity. Existing data will be destroyed.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Run Test") { _, _ ->
                host.runIo(modeName) { token ->
                    UsbDeviceOpener.open(device).use { blockDevice ->
                        val tester = FakeCapacityTester(blockDevice)
                        val report = if (full) {
                            tester.fullTest(cancellationToken = token) { p ->
                                host.postProgress("$modeName (${p.phase}): ${p.percent}%", p.percent)
                            }
                        } else {
                            tester.quickProbe(cancellationToken = token) { p ->
                                host.postProgress("$modeName (${p.phase}): ${p.percent}%", p.percent)
                            }
                        }
                        lastFakeReport = report
                        val msg = buildString {
                            appendLine("Verdict: ${report.verdict}")
                            appendLine("Reported: ${ByteFormatter.format(report.reportedSizeBytes)}")
                            appendLine("Verified usable: ${ByteFormatter.format(report.verifiedUsableBytes)}")
                            appendLine(report.detail)
                        }
                        host.postUi {
                            summaryText.text = msg.trim()
                            if (!report.isGenuine && report.verifiedUsableBytes >= 64L * 1024 * 1024) {
                                AlertDialog.Builder(host.context)
                                    .setTitle("Counterfeit Capacity Detected")
                                    .setMessage("$msg\nFormat a safe partition capped to the verified usable size?")
                                    .setNegativeButton("Close", null)
                                    .setPositiveButton("Format True Size") { _, _ ->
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
        host.runIo("Checking FAT/exFAT metadata") { token ->
            UsbDeviceOpener.open(device).use { blockDevice ->
                val parts = ReadOnlyVolumeOpener.discoverPartitions(blockDevice)
                val target = parts.firstOrNull { it.fileSystem == "FAT32" || it.fileSystem == "exFAT" }
                    ?: throw IllegalStateException("No FAT32 or exFAT partition found on ${device.label}.")
                val checker = FileSystemHealthChecker(blockDevice)
                val report = checker.checkPartition(target.startLba, token)
                val text = buildString {
                    appendLine("Partition #${target.index} (${target.tableType}, LBA ${target.startLba})")
                    appendLine("Filesystem: ${report.fileSystem}  Label: ${report.volumeLabel ?: "-"}")
                    appendLine("Healthy: ${report.isHealthy}  Dirty flag: ${report.dirtyFlagSet}")
                    appendLine()
                    report.findings.forEach { appendLine("[${it.severity}] ${it.message}") }
                }
                host.postUi {
                    summaryText.text = text.trim()
                    if (report.dirtyFlagSet) {
                        AlertDialog.Builder(host.context)
                            .setTitle("Filesystem Check")
                            .setMessage("$text\nClear the 'not safely removed' dirty flag now?")
                            .setNegativeButton("Close", null)
                            .setPositiveButton("Clear Dirty Flag") { _, _ ->
                                host.runIo("Clearing dirty flag") {
                                    UsbDeviceOpener.open(device).use { dev ->
                                        val cleared = FileSystemHealthChecker(dev).clearDirtyFlag(target.startLba)
                                        host.postUi {
                                            host.showMessage("Dirty Flag", if (cleared) "Volume dirty flag cleared." else "Dirty flag was already clear.")
                                        }
                                    }
                                }
                            }
                            .show()
                    } else {
                        host.showMessage("Filesystem Check", text)
                    }
                }
            }
        }
    }

    private fun confirmWriteReadBenchmark() {
        val device = host.requireAuthorizedUsbDevice() ?: return
        AlertDialog.Builder(host.context)
            .setTitle("Destructive Write+Read Benchmark")
            .setMessage("Writes up to 64 MiB at the start of ${device.label}, flushes, and reads it back. Existing partitions on this drive will be overwritten.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Run Benchmark") { _, _ ->
                host.runIo("Write+Read benchmark") { token ->
                    UsbDeviceOpener.open(device).use { blockDevice ->
                        val res = WriteReadBenchmark(blockDevice).run(cancellationToken = token) { p ->
                            host.postProgress("Benchmark (${p.phase}): ${p.percent}%", p.percent)
                        }
                        val msg = "Write: ${ByteFormatter.format(res.writeResult.bytesPerSecond)}/s\n" +
                            "Read:  ${ByteFormatter.format(res.readResult.bytesPerSecond)}/s"
                        host.postUi {
                            summaryText.text = msg
                            host.showMessage("Write+Read Benchmark", msg)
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
