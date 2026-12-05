package io.github.rufid.ui

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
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

    fun buildView(): View {
        val container = LinearLayout(host.context).apply {
            orientation = LinearLayout.VERTICAL
        }

        container.addView(kit.panel("Read-only USB browser (FAT32 · exFAT · NTFS)") {
            addView(kit.hintLabel("Browse files on FAT32, exFAT, and NTFS drives directly from Android without mounting or modifying the drive."))
            addView(kit.buttonRow(
                kit.actionButton("SCAN PARTITIONS", RufidButtonTone.Primary) { scanPartitions() },
                kit.actionButton("BROWSE FILES", RufidButtonTone.Secondary) { browseDirectory("") },
            ))
        })

        container.addView(kit.panel("Deleted file recovery (Unerased · read-only)") {
            addView(kit.hintLabel("Recovers deleted FAT32/exFAT/NTFS entries or carves raw files (JPG/PNG/PDF/ZIP/7z/WAV/GIF) into a phone folder. Source USB is never written to."))
            addView(kit.buttonRow(
                kit.actionButton("SCAN DELETED", RufidButtonTone.Primary) { scanDeletedFiles() },
                kit.actionButton("RAW CARVE", RufidButtonTone.Secondary) { runSignatureCarve() },
            ))
            summaryText = kit.bodyText("Scan partitions first, or run Raw Carve on formatted/damaged media.")
            addView(summaryText)
        })

        return container
    }

    private fun scanPartitions() {
        val device = host.requireAuthorizedUsbDevice() ?: return
        host.runIo("Scanning USB partitions") {
            UsbDeviceOpener.open(device).use { blockDevice ->
                val discovered = ReadOnlyVolumeOpener.discoverPartitions(blockDevice)
                partitions = discovered
                selectedPartition = discovered.firstOrNull {
                    it.fileSystem == "NTFS" || it.fileSystem == "FAT32" || it.fileSystem == "exFAT"
                } ?: discovered.firstOrNull()
                currentPath = ""

                val text = if (discovered.isEmpty()) {
                    "No recognized partitions detected on ${device.label}."
                } else {
                    buildString {
                        appendLine("Found ${discovered.size} partition(s) on ${device.label}:")
                        discovered.forEach { p ->
                            val size = ByteFormatter.format(p.sectorCount * blockDevice.blockSize.toLong())
                            appendLine("#${p.index} [${p.tableType}] ${p.fileSystem} ${p.label ?: ""} ($size, LBA ${p.startLba})")
                        }
                    }.trim()
                }
                host.postUi {
                    summaryText.text = text
                    if (discovered.size > 1) {
                        val labels = discovered.map { "#${it.index} ${it.fileSystem} ${it.label ?: ""} (LBA ${it.startLba})" }.toTypedArray()
                        AlertDialog.Builder(host.context)
                            .setTitle("Select Active Partition")
                            .setItems(labels) { _, idx ->
                                selectedPartition = discovered[idx]
                                host.postStatus("Selected partition #${discovered[idx].index} (${discovered[idx].fileSystem}).")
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
            host.postStatus("Scan partitions first.")
            return
        }
        host.runIo("Reading /${path}") {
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
        if (hasParent) items += ".. (Up)"
        entries.forEach { e ->
            items += if (e.isDirectory) "[DIR] ${e.name}" else "${e.name} (${ByteFormatter.format(e.sizeBytes)})"
        }
        if (items.isEmpty()) {
            host.showMessage("${part.fileSystem} /$path", "Directory is empty.")
            return
        }
        AlertDialog.Builder(host.context)
            .setTitle("${part.fileSystem} : /${path}")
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
            .setNegativeButton("Close", null)
            .show()
    }

    private fun extractVolumeEntry(part: PartitionDescriptor, entry: VolumeEntry) {
        val device = host.requireAuthorizedUsbDevice() ?: return
        host.requestExportTree { treeUri ->
            host.runIo("Extracting ${entry.name}") { token ->
                UsbDeviceOpener.open(device).use { blockDevice ->
                    val vol = ReadOnlyVolumeOpener.open(blockDevice, part.startLba)
                    val sink = SafTreeArchiveSink(host.context.contentResolver, treeUri)
                    val outPath = entry.name.ifBlank { "recovered_${entry.id}.bin" }
                    sink.openEntry(ArchiveEntryInfo(outPath, entry.sizeBytes, false)).use { out ->
                        vol.readFile(entry, out, token)
                    }
                    host.postUi {
                        host.showMessage("Extracted", "Saved $outPath (${ByteFormatter.format(entry.sizeBytes)}) to selected folder.")
                    }
                }
            }
        }
    }

    private fun scanDeletedFiles() {
        val device = host.requireAuthorizedUsbDevice() ?: return
        val part = selectedPartition
        if (part == null) {
            host.postStatus("Scan partitions first.")
            return
        }
        host.runIo("Scanning deleted files (${part.fileSystem})") { token ->
            UsbDeviceOpener.open(device).use { blockDevice ->
                val vol = ReadOnlyVolumeOpener.open(blockDevice, part.startLba)
                val deleted = vol.listDeletedFiles(maxEntries = 300, cancellationToken = token)
                host.postUi {
                    summaryText.text = "Found ${deleted.size} recoverable deleted file(s) on ${part.fileSystem} (LBA ${part.startLba})."
                    if (deleted.isEmpty()) {
                        host.showMessage("Deleted File Scan", "No deleted entries found in ${part.fileSystem} metadata. Try RAW CARVE if the drive was reformatted.")
                        return@postUi
                    }
                    val labels = deleted.map { "${it.path} (${ByteFormatter.format(it.sizeBytes)})" }.toTypedArray()
                    AlertDialog.Builder(host.context)
                        .setTitle("Recover Deleted File (${deleted.size})")
                        .setItems(labels) { _, idx ->
                            extractVolumeEntry(part, deleted[idx])
                        }
                        .setNeutralButton("Recover All") { _, _ ->
                            extractAllDeleted(part, deleted)
                        }
                        .setNegativeButton("Close", null)
                        .show()
                }
            }
        }
    }

    private fun extractAllDeleted(part: PartitionDescriptor, entries: List<VolumeEntry>) {
        val device = host.requireAuthorizedUsbDevice() ?: return
        host.requestExportTree { treeUri ->
            host.runIo("Recovering ${entries.size} deleted files") { token ->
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
                        host.postProgress("Recovering: ${idx + 1}/${entries.size}", ((idx + 1) * 100) / entries.size)
                    }
                    host.postUi {
                        host.showMessage("Recovery Complete", "Recovered $ok / ${entries.size} deleted files to selected folder.")
                    }
                }
            }
        }
    }

    private fun runSignatureCarve() {
        val device = host.requireAuthorizedUsbDevice() ?: return
        host.runIo("Carving file signatures (read-only)") { token ->
            UsbDeviceOpener.open(device).use { blockDevice ->
                val carver = SignatureCarver(blockDevice)
                val found = carver.scan(maxResults = 300, cancellationToken = token) { p ->
                    host.postProgress("Raw carve: ${p.percent}% (${ByteFormatter.format(p.bytesDone)})", p.percent)
                }
                host.postUi {
                    summaryText.text = "Raw carve found ${found.size} file candidate(s)."
                    if (found.isEmpty()) {
                        host.showMessage("Raw Signature Carve", "No supported file signatures found.")
                        return@postUi
                    }
                    showCarveResultsDialog(found)
                }
            }
        }
    }

    private fun showCarveResultsDialog(candidates: List<CarvedFileCandidate>) {
        val device = host.requireAuthorizedUsbDevice() ?: return
        val labels = candidates.map { "${it.suggestedFileName} (${ByteFormatter.format(it.sizeBytes)})" }.toTypedArray()
        AlertDialog.Builder(host.context)
            .setTitle("Carved Files (${candidates.size})")
            .setItems(labels) { _, idx ->
                val cand = candidates[idx]
                host.requestExportTree { treeUri ->
                    host.runIo("Extracting ${cand.suggestedFileName}") { token ->
                        UsbDeviceOpener.open(device).use { blockDevice ->
                            val sink = SafTreeArchiveSink(host.context.contentResolver, treeUri)
                            sink.openEntry(ArchiveEntryInfo(cand.suggestedFileName, cand.sizeBytes, false)).use { out ->
                                SignatureCarver(blockDevice).extract(cand, out, token)
                            }
                            host.postUi {
                                host.showMessage("Carved File Saved", "Extracted ${cand.suggestedFileName} (${ByteFormatter.format(cand.sizeBytes)}).")
                            }
                        }
                    }
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }
}
