package io.github.rufid.fs

import io.github.rufid.core.BootMediaInspection
import io.github.rufid.core.CancellationToken
import io.github.rufid.core.IsoExtractionPlanner
import io.github.rufid.core.IsoExtractionSupport
import io.github.rufid.core.IsoFileEntry
import io.github.rufid.core.SeekableBlockDevice

/** Check the boot file layout without reading WIM contents or traversing unrelated tools. */
internal object WinPeFat32Verifier {
    private val bootDirectories = setOf(
        "efi", "efi/boot", "efi/microsoft", "efi/microsoft/boot", "boot", "sources", "sstr",
    )

    fun matches(
        device: SeekableBlockDevice,
        inspection: BootMediaInspection,
        token: CancellationToken,
    ): Boolean {
        if (!inspection.hasMbrSignature || inspection.partitions.firstOrNull()?.typeHex != "0x0C" ||
            !inspection.bootSector.hasSignature || inspection.bootSector.fileSystem != "FAT32"
        ) return false

        val volume = Fat32ReadOnlyVolume(device, inspection.bootSector.lba)
        val files = mutableListOf<IsoFileEntry>()
        fun collect(directory: String) {
            token.throwIfCancelled()
            for (entry in volume.listDirectory(directory)) {
                if (!entry.isDirectory) {
                    files += IsoFileEntry(entry.path, entry.sizeBytes)
                } else if (entry.path.lowercase() in bootDirectories) {
                    collect(entry.path)
                }
            }
        }
        collect("")
        return IsoExtractionPlanner.plan("USB", files).support == IsoExtractionSupport.WinPe
    }
}
