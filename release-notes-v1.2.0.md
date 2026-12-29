# Rufid 1.2.0

Choose **WinPE FAT32** for a supported x64 UEFI recovery ISO. If you saw a missing `install.wim` or `install.esd` error in a Windows installer mode, your recovery ISO may intentionally omit both files. Rufid now checks the selected extraction mode against the ISO before claiming the USB interface.

**Writing erases the selected USB drive.** Back up its contents and check the target before confirming.

## Which mode should I use?

- **WinPE FAT32** requires `EFI/BOOT/BOOTX64.EFI` and `EFI/Microsoft/Boot/BCD`. Standard images also need `boot/boot.sdi` and `sources/boot.wim`. SSTR images need `SSTR/boot.sdi` and a WIM directly under `SSTR/`. Each file must be smaller than 4 GiB. Rufid preserves the recovery files without splitting the boot WIM or applying Windows Setup options.
- **WIN FAT32** and the **WIN NTFS** modes still require a Windows installer. Rufid lists missing files and never switches to a raw write automatically. It also recognizes the ISO 9660 spelling `BOOTMGR.;1`.
- **WIN NTFS MBR** and **WIN NTFS GPT** now include the x64 NTFS driver missing from 1.1.1. Secure Boot can block the unsigned boot helper. Use **WIN FAT32** when possible.
- **FreeDOS** now uses an active FAT16 partition and a Free FDISK master boot record for BIOS or legacy boot.

## Verification

On an Android 17 emulator, Rufid wrote synthetic recovery images to virtual disks. The host checked the extracted files by path and content, including a 3.5 GiB WIM. With Secure Boot off, QEMU/OVMF ran an x64 EFI test program from the recovery and Windows installer disks. With Secure Boot on, OVMF rejected the unsigned test program. In a separate BIOS test, SeaBIOS reached the FreeDOS command prompt.

The recovery tests used placeholder BCD and SDI files. Actual WinPE startup, Windows Setup, the ISO reported in [#34](https://github.com/GPLaider/rufid/issues/34), the Galaxy S24 Ultra and physical USB drives remain unverified. The app's **Verify** action checks the WinPE disk structure and required boot paths.

## Downloads

Install `Rufid-v1.2.0.apk` for the GitHub build. The source archive is `Rufid-v1.2.0-source.tar.gz`. Each download has a separate `.sha256` file. F-Droid builds and signs updates independently.
