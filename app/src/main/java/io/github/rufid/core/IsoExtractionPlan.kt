package io.github.rufid.core

import io.github.rufid.windows.WindowsIsoPlan

enum class IsoWriteMode {
    RawImage,
    WindowsFat32,
    WindowsNtfsMbr,
    WindowsNtfsGpt,
    WinPeFat32,
    ;

    val displayName: String
        get() = when (this) {
            RawImage -> "Raw / DD"
            WindowsFat32 -> "Windows FAT32"
            WindowsNtfsMbr -> "Windows NTFS MBR"
            WindowsNtfsGpt -> "Windows NTFS GPT"
            WinPeFat32 -> "WinPE FAT32"
        }

    val requiresWindowsInstaller: Boolean
        get() = this != RawImage && this != WinPeFat32

    val verificationKind: VerificationKind
        get() = when (this) {
            RawImage -> VerificationKind.RawBytes
            WindowsFat32,
            WindowsNtfsMbr,
            WindowsNtfsGpt,
            WinPeFat32,
            -> VerificationKind.WindowsStructure
        }
}

enum class VerificationKind {
    RawBytes,
    WindowsStructure,
}

enum class IsoExtractionSupport {
    WindowsInstaller,
    WinPe,
    Unsupported,
}

enum class WindowsInstallerRequirement(val paths: List<String>) {
    BootManager(listOf("bootmgr")),
    X64Loader(listOf("efi/boot/bootx64.efi")),
    InstallImage(listOf("sources/install.wim", "sources/install.esd")),
}

data class IsoFileEntry(
    val path: String,
    val size: Long,
)

data class IsoExtractionPlan(
    val imageName: String,
    val support: IsoExtractionSupport,
    val recommendedMode: IsoWriteMode,
    val targetLayout: String,
    val requiresWimSplit: Boolean,
    val recommendation: String,
    val installImagePath: String? = null,
    val installImageSize: Long? = null,
    val missingWindowsFiles: List<WindowsInstallerRequirement> = emptyList(),
) {
    fun summaryLines(): List<String> {
        val lines = mutableListOf<String>()
        when (support) {
            IsoExtractionSupport.WindowsInstaller -> {
                lines += "Windows installer ISO detected"
                lines += "Mode: ISO extraction"
                lines += "Target layout: $targetLayout"
                lines += "install.wim split required: ${if (requiresWimSplit) "yes" else "no"}"
                if (installImagePath != null && installImageSize != null) {
                    lines += "$installImagePath: ${ByteFormatter.format(installImageSize)}"
                }
            }
            IsoExtractionSupport.WinPe -> {
                lines += "WinPE recovery files detected"
                lines += "Target layout: $targetLayout"
            }
            IsoExtractionSupport.Unsupported -> {
                lines += "ISO extraction not supported for this image yet"
                lines += "Mode: Raw image"
                lines += "Target layout: $targetLayout"
            }
        }
        lines += "Recommendation: $recommendation"
        return lines
    }
}

object IsoExtractionPlanner {
    private val splitInstallImage = Regex("sources/install[0-9]*[.]swm")

    fun plan(imageName: String, entries: List<IsoFileEntry>): IsoExtractionPlan {
        val normalizedEntries = entries.associateBy { it.path.normalizeIsoPath() }
        val missing = WindowsInstallerRequirement.entries.filter { requirement ->
            requirement.paths.none(normalizedEntries::containsKey)
        }
        if (missing.isNotEmpty()) {
            if (WindowsInstallerRequirement.InstallImage in missing && hasWinPeLayout(entries)) {
                return IsoExtractionPlan(
                    imageName = imageName,
                    support = IsoExtractionSupport.WinPe,
                    recommendedMode = IsoWriteMode.WinPeFat32,
                    targetLayout = "FAT32 x64 UEFI recovery",
                    requiresWimSplit = false,
                    recommendation = "Select WinPE FAT32 for x64 UEFI recovery media.",
                    missingWindowsFiles = missing,
                )
            }
            return unsupported(imageName, missing)
        }

        val installImage = WindowsInstallerRequirement.InstallImage.paths.firstNotNullOf(normalizedEntries::get)
        val requiresWimSplit = installImage.path.endsWith("install.wim", ignoreCase = true) &&
            installImage.size > WindowsIsoPlan.FAT32_MAX_FILE_SIZE
        return IsoExtractionPlan(
            imageName = imageName,
            support = IsoExtractionSupport.WindowsInstaller,
            recommendedMode = IsoWriteMode.WindowsFat32,
            targetLayout = "FAT32 UEFI installer",
            requiresWimSplit = requiresWimSplit,
            recommendation = if (requiresWimSplit) {
                "Split install.wim before writing FAT32 media."
            } else {
                "Extract ISO files to a FAT32 UEFI layout."
            },
            installImagePath = installImage.path,
            installImageSize = installImage.size,
        )
    }

    fun preWriteNotice(imageName: String): String? =
        when (ImageClassifier.classify(imageName)) {
            ImageKind.WindowsIsoCandidate,
            ImageKind.Iso,
            -> "Select Raw / DD, an explicit Windows write method or WinPE FAT32. Extraction modes reject unsupported ISO contents and never fall back to raw writing."
            else -> null
        }

    fun rawWriteFinishedMessage(imageName: String): String =
        if (ImageClassifier.classify(imageName).isIso()) {
            "Raw image write finished for $imageName. Use Verify or Inspect USB to confirm the boot media. Android or Windows may offer to format or repair raw ISO media."
        } else {
            "Raw image write finished for $imageName. Use Verify to confirm the copy."
        }

    private fun unsupported(imageName: String, missing: List<WindowsInstallerRequirement>): IsoExtractionPlan =
        IsoExtractionPlan(
            imageName = imageName,
            support = IsoExtractionSupport.Unsupported,
            recommendedMode = IsoWriteMode.RawImage,
            targetLayout = "Raw image",
            requiresWimSplit = false,
            recommendation = "Use Raw image mode.",
            missingWindowsFiles = missing,
        )

    // UEFI recovery media can omit the legacy root bootmgr. Require a complete
    // RAM-disk layout, not just a WIM, an EFI loader or a suggestive ISO name.
    private fun hasWinPeLayout(entries: List<IsoFileEntry>): Boolean {
        // Match the paths the FAT32 writer preserves. The installer check also
        // trims whitespace, which would mistake a directory named " EFI" for "EFI".
        val files = entries.associateBy { it.path.lowercase() }
        if (files.size != entries.size || files.values.any { it.size !in 0..WindowsIsoPlan.FAT32_MAX_FILE_SIZE }) return false
        if (files.keys.any(splitInstallImage::matches)) return false
        fun present(path: String) = (files[path]?.size ?: 0) > 0
        if (!present("efi/boot/bootx64.efi") || !present("efi/microsoft/boot/bcd")) return false
        return (present("boot/boot.sdi") && present("sources/boot.wim")) ||
            (present("sstr/boot.sdi") && files.any { (path, file) ->
                path.substringBeforeLast('/') == "sstr" && path.endsWith(".wim") &&
                    path.length > "sstr/.wim".length && file.size > 0
            })
    }

    private fun ImageKind.isIso(): Boolean =
        this == ImageKind.Iso || this == ImageKind.WindowsIsoCandidate
}
