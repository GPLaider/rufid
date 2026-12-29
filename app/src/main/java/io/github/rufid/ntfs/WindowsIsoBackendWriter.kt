package io.github.rufid.ntfs

import io.github.rufid.core.CancellationToken
import io.github.rufid.core.Progress
import io.github.rufid.core.SeekableBlockDevice
import io.github.rufid.core.SeekableByteSource
import io.github.rufid.core.WindowsIsoFileSetExtractor
import io.github.rufid.core.WindowsMediaIso
import io.github.rufid.core.WimSplitStrategy
import io.github.rufid.partition.UefiNtfsPartitionTableMode
import io.github.rufid.windows.WindowsCustomizationOptions
import io.github.rufid.windows.WindowsUnattendGenerator
import java.io.File

/** Write the selected Windows installer or WinPE layout after checking the source. */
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
        write(WindowsMediaIso.read(source, imageName, mode.requiredSupport), cancellationToken, onProgress)
    }

    internal fun write(
        iso: WindowsMediaIso,
        cancellationToken: CancellationToken,
        onProgress: (Progress) -> Unit,
    ) {
        cancellationToken.throwIfCancelled()
        require(iso.plan.support == mode.requiredSupport) { "ISO does not match the selected write mode." }
        when (mode) {
            WindowsInstallBackendMode.WinPeFat32 -> {
                WindowsIsoFileSetExtractor(blockDevice).writeWinPe(iso, cancellationToken, onProgress)
            }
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
