package io.github.rufid.ntfs

import io.github.rufid.core.IsoExtractionSupport
import io.github.rufid.partition.UefiNtfsPartitionTableMode

/** The selected mode determines both the accepted ISO layout and the output filesystem. */
enum class WindowsInstallBackendMode {
    /** Existing FAT32 extraction path; large install.wim may split. */
    Fat32Extraction,

    /** NTFS data volume + UEFI:NTFS helper, MBR 0x07+0xEF. install.wim unsplit. */
    NtfsUefiMbr,

    /** NTFS data volume + UEFI:NTFS helper, protective GPT. install.wim unsplit. */
    NtfsUefiGpt,

    /** x64 UEFI recovery media. Keep all source files unchanged. */
    WinPeFat32,
    ;

    internal val requiredSupport: IsoExtractionSupport
        get() = if (this == WinPeFat32) IsoExtractionSupport.WinPe else IsoExtractionSupport.WindowsInstaller

    val usesNtfs: Boolean
        get() = this == NtfsUefiMbr || this == NtfsUefiGpt

    val partitionTableMode: UefiNtfsPartitionTableMode?
        get() = when (this) {
            Fat32Extraction, WinPeFat32 -> null
            NtfsUefiMbr -> UefiNtfsPartitionTableMode.Mbr
            NtfsUefiGpt -> UefiNtfsPartitionTableMode.Gpt
        }

    /** NTFS keeps install.wim whole; FAT32 may split. */
    val keepInstallWimUnsplit: Boolean
        get() = usesNtfs
}
