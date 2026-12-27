# Rufid 1.1.1

If Rufid stopped with `MASS_STORAGE_RESET` before it could read your USB drive, this update may help. Rufid now checks whether the drive is ready and reads its capacity. If both checks succeed, it skips the initial USB reset.

**Updating Rufid does not require reformatting the drive.** Writing an image still erases the data on the selected drive. Back up important files first.

## What changed

- The new connection sequence applies to standard USB mass storage connections using Bulk-Only Transport (alternate setting 0, LUN 0). Experimental high-throughput modes keep their previous startup sequence.
- Each failed readiness transfer triggers a single recovery attempt. If recovery fails, Rufid stops. It never automatically retries a write whose outcome is unknown.
- The build now checks that the bundled third-party notices match the source.

## Windows installer drives

Choose **WIN FAT32** for UEFI PCs. Rufid can split a large `install.wim` to fit FAT32. The NTFS MBR and GPT options can write the files, but the boot helper in both 1.1.0 and 1.1.1 lacks `\efi\rufus\ntfs_x64.efi`. On PCs that rely on this driver, boot stops before Windows Setup.

## Verification

A simulated Android USB connection verified the command order and cleanup after a failed reset. In a separate test, Rufid created six virtual disks from a synthetic ISO on Android 12 and 16 emulators. Both FAT32 disks launched Memtest86+ in QEMU. All four NTFS disks stopped at the missing driver. We did not test Windows Setup, physical USB drives, PC firmware or Secure Boot for this release.

The source archive is `Rufid-v1.1.1-source.tar.gz`. The APK and source archive each include a separate `.sha256` file.
