package io.github.rufid.ui

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import io.github.rufid.R
import io.github.rufid.archive.ArchiveEntryInfo
import io.github.rufid.core.ByteFormatter
import io.github.rufid.fs.PartitionDescriptor
import io.github.rufid.fs.ReadOnlyVolumeOpener
import io.github.rufid.fs.VolumeEntry
import io.github.rufid.recover.CarvedFileCandidate
import io.github.rufid.recover.SignatureCarver
import io.github.rufid.storage.SafTreeArchiveSink
import io.github.rufid.usb.UsbDeviceOpener

/**
 * Controller for the BROWSE & RECOVER tab (Unerased + Safe In-App NTFS/FAT32/exFAT Browse):
 * - Strictly read-only on USB media; exports recovered/browsed files to user-selected SAF folder.
 */
@SuppressLint("SetTextI18n")
class BrowseAndRecoverController(
    private val host: RufidHostCallbacks,
) {
    private val kit = RufidUiKit(host.context, host.palette)
    private var partitions: List<PartitionDescriptor> = emptyList()
    private var selectedPartition: PartitionDescriptor? = null
    private var currentPath: String = ""

    private lateinit var summaryText: TextView

    private fun string(resId: Int, vararg args: Any): String = host.context.getString(resId, *args)

    fun buildView(): View {
        val container = LinearLayout(host.context).apply {
            orientation = LinearLayout.VERTICAL
        }

        container.addView(kit.panel(string(R.string.ctr_browse_panel_title)) {
            addView(kit.hintLabel(string(R.string.ctr_browse_panel_hint)))
            addView(kit.buttonRow(
                kit.actionButton(string(R.string.ctr_action_scan_partitions), RufidButtonTone.Primary) { scanPartitions() },
                kit.actionButton(string(R.string.ctr_action_browse_files), RufidButtonTone.Secondary) { browseDirectory("") },
            ))
        })

        container.addView(kit.panel(string(R.string.ctr_recovery_panel_title)) {
            addView(kit.hintLabel(string(R.string.ctr_recovery_panel_hint)))
            addView(kit.buttonRow(
                kit.actionButton(string(R.string.ctr_action_scan_deleted), RufidButtonTone.Primary) { scanDeletedFiles() },
                kit.actionButton(string(R.string.ctr_action_raw_carve), RufidButtonTone.Secondary) { runSignatureCarve() },
            ))
            summaryText = kit.bodyText(string(R.string.ctr_recovery_summary_initial))
            addView(summaryText)
        })

        return container
    }

    private fun scanPartitions() {
        val device = host.requireAuthorizedUsbDevice() ?: return
        host.runIo(string(R.string.ctr_progress_scanning_partitions)) {
            UsbDeviceOpener.open(device).use { blockDevice ->
                val discovered = ReadOnlyVolumeOpener.discoverPartitions(blockDevice)
                partitions = discovered
                selectedPartition = discovered.firstOrNull {
                    it.fileSystem == "NTFS" || it.fileSystem == "FAT32" || it.fileSystem == "exFAT"
                } ?: discovered.firstOrNull()
                currentPath = ""

                val text = if (discovered.isEmpty()) {
                    string(R.string.ctr_status_no_partitions, device.label)
                } else {
                    buildString {
                        appendLine(string(R.string.ctr_scan_partitions_header, device.label, discovered.size))
                        discovered.forEach { p ->
                            val size = ByteFormatter.format(p.sectorCount * blockDevice.blockSize.toLong())
                            appendLine(
                                string(
                                    R.string.ctr_partition_row,
                                    p.index,
                                    p.tableType,
                                    p.fileSystem,
                                    p.label ?: "",
                                    size,
                                    p.startLba,
                                ),
                            )
                        }
                    }.trim()
                }
                host.postUi {
                    summaryText.text = text
                    if (discovered.size > 1) {
                        val labels = discovered.map {
                            string(R.string.ctr_partition_choice, it.index, it.fileSystem, it.label ?: "", it.startLba)
                        }.toTypedArray()
                        AlertDialog.Builder(host.context)
                            .setTitle(string(R.string.ctr_select_partition_title))
                            .setItems(labels) { _, idx ->
                                selectedPartition = discovered[idx]
                                host.postStatus(
                                    string(R.string.ctr_status_partition_selected, discovered[idx].index, discovered[idx].fileSystem),
                                )
                            }
                            .show()
                    }
                }
            }
        }
    }

    private fun browseDirectory(path: String) {
        val device = host.requireAuthorizedUsbDevice() ?: return
        val part = selectedPartition
        if (part == null) {
            host.postStatus(string(R.string.ctr_status_scan_first))
            return
        }
        host.runIo(string(R.string.ctr_progress_reading_path, path)) {
            UsbDeviceOpener.open(device).use { blockDevice ->
                val vol = ReadOnlyVolumeOpener.open(blockDevice, part.startLba)
                val entries = vol.listDirectory(path)
                currentPath = path
                host.postUi { showDirectoryDialog(part, path, entries) }
            }
        }
    }

    private fun showDirectoryDialog(part: PartitionDescriptor, path: String, entries: List<VolumeEntry>) {
        val items = mutableListOf<String>()
        val hasParent = path.isNotEmpty()
        if (hasParent) items += string(R.string.ctr_choice_parent_folder)
        entries.forEach { e ->
            items += if (e.isDirectory) {
                string(R.string.ctr_entry_directory, e.name)
            } else {
                string(R.string.ctr_entry_file, e.name, ByteFormatter.format(e.sizeBytes))
            }
        }
        if (items.isEmpty()) {
            host.showMessage(
                string(R.string.ctr_dialog_path_title, part.fileSystem, path),
                string(R.string.ctr_message_directory_empty),
            )
            return
        }
        AlertDialog.Builder(host.context)
            .setTitle(string(R.string.ctr_dialog_path_title, part.fileSystem, path))
            .setItems(items.toTypedArray()) { _, which ->
                if (hasParent && which == 0) {
                    val parent = path.substringBeforeLast('/', "")
                    browseDirectory(parent)
                } else {
                    val entry = entries[if (hasParent) which - 1 else which]
                    if (entry.isDirectory) {
                        browseDirectory(entry.path)
                    } else {
                        extractVolumeEntry(part, entry)
                    }
                }
            }
            .setNegativeButton(string(R.string.ctr_action_close), null)
            .show()
    }

    private fun extractVolumeEntry(part: PartitionDescriptor, entry: VolumeEntry) {
        val device = host.requireAuthorizedUsbDevice() ?: return
        host.requestExportTree { treeUri ->
            host.runIo(string(R.string.ctr_progress_extracting_name, entry.name)) { token ->
                UsbDeviceOpener.open(device).use { blockDevice ->
                    val vol = ReadOnlyVolumeOpener.open(blockDevice, part.startLba)
                    val sink = SafTreeArchiveSink(host.context.contentResolver, treeUri)
                    val outPath = entry.name.ifBlank { "recovered_${entry.id}.bin" }
                    sink.openEntry(ArchiveEntryInfo(outPath, entry.sizeBytes, false)).use { out ->
                        vol.readFile(entry, out, token)
                    }
                    host.postUi {
                        host.showMessage(
                            string(R.string.ctr_dialog_extracted_title),
                            string(R.string.ctr_message_file_saved, outPath, ByteFormatter.format(entry.sizeBytes)),
                        )
                    }
                }
            }
        }
    }

    private fun scanDeletedFiles() {
        val device = host.requireAuthorizedUsbDevice() ?: return
        val part = selectedPartition
        if (part == null) {
            host.postStatus(string(R.string.ctr_status_scan_first))
            return
        }
        host.runIo(string(R.string.ctr_progress_scanning_deleted, part.fileSystem)) { token ->
            UsbDeviceOpener.open(device).use { blockDevice ->
                val vol = ReadOnlyVolumeOpener.open(blockDevice, part.startLba)
                val deleted = vol.listDeletedFiles(maxEntries = 300, cancellationToken = token)
                host.postUi {
                    summaryText.text = string(
                        R.string.ctr_status_deleted_found,
                        part.fileSystem,
                        part.startLba,
                        deleted.size,
                    )
                    if (deleted.isEmpty()) {
                        host.showMessage(
                            string(R.string.ctr_dialog_deleted_scan_title),
                            string(R.string.ctr_message_no_deleted, part.fileSystem),
                        )
                        return@postUi
                    }
                    val labels = deleted.map {
                        string(R.string.ctr_entry_file, it.path, ByteFormatter.format(it.sizeBytes))
                    }.toTypedArray()
                    AlertDialog.Builder(host.context)
                        .setTitle(string(R.string.ctr_dialog_recover_deleted_title, deleted.size))
                        .setItems(labels) { _, idx ->
                            extractVolumeEntry(part, deleted[idx])
                        }
                        .setNeutralButton(string(R.string.ctr_action_recover_all)) { _, _ ->
                            extractAllDeleted(part, deleted)
                        }
                        .setNegativeButton(string(R.string.ctr_action_close), null)
                        .show()
                }
            }
        }
    }

    private fun extractAllDeleted(part: PartitionDescriptor, entries: List<VolumeEntry>) {
        val device = host.requireAuthorizedUsbDevice() ?: return
        host.requestExportTree { treeUri ->
            host.runIo(string(R.string.ctr_progress_recovering_deleted, entries.size)) { token ->
                UsbDeviceOpener.open(device).use { blockDevice ->
                    val vol = ReadOnlyVolumeOpener.open(blockDevice, part.startLba)
                    val sink = SafTreeArchiveSink(host.context.contentResolver, treeUri)
                    var ok = 0
                    entries.forEachIndexed { idx, entry ->
                        token.throwIfCancelled()
                        val safeName = "recovered/${idx + 1}_${entry.name.replace('/', '_')}"
                        runCatching {
                            sink.openEntry(ArchiveEntryInfo(safeName, entry.sizeBytes, false)).use { out ->
                                vol.readFile(entry, out, token)
                            }
                            ok++
                        }
                        host.postProgress(
                            string(R.string.ctr_progress_recovering_count, idx + 1, entries.size),
                            ((idx + 1) * 100) / entries.size,
                        )
                    }
                    host.postUi {
                        host.showMessage(
                            string(R.string.ctr_dialog_recovery_complete_title),
                            string(R.string.ctr_message_recovery_complete, ok, entries.size),
                        )
                    }
                }
            }
        }
    }

    private fun runSignatureCarve() {
        val device = host.requireAuthorizedUsbDevice() ?: return
        host.runIo(string(R.string.ctr_progress_carving)) { token ->
            UsbDeviceOpener.open(device).use { blockDevice ->
                val carver = SignatureCarver(blockDevice)
                val found = carver.scan(maxResults = 300, cancellationToken = token) { p ->
                    host.postProgress(
                        string(R.string.ctr_progress_raw_carve, p.percent, ByteFormatter.format(p.bytesDone)),
                        p.percent,
                    )
                }
                host.postUi {
                    summaryText.text = string(R.string.ctr_status_raw_carve_found, found.size)
                    if (found.isEmpty()) {
                        host.showMessage(
                            string(R.string.ctr_dialog_raw_carve_title),
                            string(R.string.ctr_message_no_signatures),
                        )
                        return@postUi
                    }
                    showCarveResultsDialog(found)
                }
            }
        }
    }

    private fun showCarveResultsDialog(candidates: List<CarvedFileCandidate>) {
        val device = host.requireAuthorizedUsbDevice() ?: return
        val labels = candidates.map {
            string(R.string.ctr_entry_file, it.suggestedFileName, ByteFormatter.format(it.sizeBytes))
        }.toTypedArray()
        AlertDialog.Builder(host.context)
            .setTitle(string(R.string.ctr_dialog_carved_files_title, candidates.size))
            .setItems(labels) { _, idx ->
                val cand = candidates[idx]
                host.requestExportTree { treeUri ->
                    host.runIo(string(R.string.ctr_progress_extracting_name, cand.suggestedFileName)) { token ->
                        UsbDeviceOpener.open(device).use { blockDevice ->
                            val sink = SafTreeArchiveSink(host.context.contentResolver, treeUri)
                            sink.openEntry(ArchiveEntryInfo(cand.suggestedFileName, cand.sizeBytes, false)).use { out ->
                                SignatureCarver(blockDevice).extract(cand, out, token)
                            }
                            host.postUi {
                                host.showMessage(
                                    string(R.string.ctr_dialog_carved_saved_title),
                                    string(
                                        R.string.ctr_message_carved_saved,
                                        cand.suggestedFileName,
                                        ByteFormatter.format(cand.sizeBytes),
                                    ),
                                )
                            }
                        }
                    }
                }
            }
            .setNegativeButton(string(R.string.ctr_action_close), null)
            .show()
    }
}
