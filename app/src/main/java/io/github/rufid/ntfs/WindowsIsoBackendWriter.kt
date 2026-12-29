package io.github.rufid.ntfs

import io.github.rufid.core.CancellationToken
import io.github.rufid.core.Progress
import io.github.rufid.core.SeekableBlockDevice
import io.github.rufid.core.SeekableByteSource
import io.github.rufid.core.WindowsInstallerIso
import io.github.rufid.core.WindowsIsoFileSetExtractor
import io.github.rufid.core.WimSplitStrategy
import io.github.rufid.partition.UefiNtfsPartitionTableMode
import io.github.rufid.windows.WindowsCustomizationOptions
import io.github.rufid.windows.WindowsUnattendGenerator
import java.io.File

/**
 * End-to-end callable Windows ISO backend (stage 4B).
 * Explicit mode: FAT32 extraction vs NTFS+UEFI:NTFS (MBR/GPT).
 * UI redesign is stage 6.
 */
class WindowsIsoBackendWriter(
    private val blockDevice: SeekableBlockDevice,
    private val mode: WindowsInstallBackendMode,
    private val imageBuilder: SparseNtfsImageBuilder? = null,
    private val helperImage: ByteArray? = null,
    private val cacheDir: File? = null,
    private val wimSplitStrategy: WimSplitStrategy = io.github.rufid.core.UnsupportedWimSplitStrategy,
    private val customizationOptions: WindowsCustomizationOptions = WindowsCustomizationOptions(),
) {
    fun write(
        source: SeekableByteSource,
        imageName: String,
        cancellationToken: CancellationToken = CancellationToken.None,
        onProgress: (Progress) -> Unit = {},
    ) {
        cancellationToken.throwIfCancelled()
        write(WindowsInstallerIso.read(source, imageName), cancellationToken, onProgress)
    }

    internal fun write(
        iso: WindowsInstallerIso,
        cancellationToken: CancellationToken,
        onProgress: (Progress) -> Unit,
    ) {
        cancellationToken.throwIfCancelled()
        when (mode) {
            WindowsInstallBackendMode.Fat32Extraction -> {
                WindowsIsoFileSetExtractor(blockDevice, wimSplitStrategy, customizationOptions).write(
                    files = iso.files,
                    imageName = iso.plan.imageName,
                    cancellationToken = cancellationToken,
                    onProgress = onProgress,
                )
            }
            WindowsInstallBackendMode.NtfsUefiMbr,
            WindowsInstallBackendMode.NtfsUefiGpt,
            -> {
                val builder = checkNotNull(imageBuilder) { "SparseNtfsImageBuilder required for NTFS backend." }
                val helper = checkNotNull(helperImage) { "UEFI:NTFS helper image required for NTFS backend." }
                val cache = checkNotNull(cacheDir) { "cacheDir required for NTFS backend." }
                val tableMode = mode.partitionTableMode
                    ?: UefiNtfsPartitionTableMode.Mbr
                try {
                    val files = WindowsUnattendGenerator.applyToFiles(iso.files, customizationOptions)
                    // NTFS keeps install.wim unsplit; do not invoke WIM split.
                    UefiNtfsWindowsIsoWriter(
                        blockDevice = blockDevice,
                        imageBuilder = builder,
                        helperImage = helper,
                        cacheDir = cache,
                        mode = tableMode,
                    ).write(files, cancellationToken, onProgress)
                } finally {
                    iso.files.forEach { it.close() }
                }
            }
        }
    }
}
