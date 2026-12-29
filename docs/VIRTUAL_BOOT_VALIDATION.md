# Virtual Windows boot validation

## Source-built NTFS driver validation, 2026-12-29

These results apply to the source revision that adds EfiFs, after the 1.1.1 release.
The tests used Android 12 (API 31) and 16 (API 36) x86-64 AVDs, the production
Windows writer, 512 MiB file-backed disks, QEMU 11.1.4 with TCG, and x64
OVMF with Secure Boot disabled.

| Android | WIN FAT32 | NTFS MBR | NTFS GPT |
| --- | --- | --- | --- |
| 12 | EFI marker ran | EfiFs loaded and marker ran | EfiFs loaded and marker ran |
| 16 | EFI marker ran | EfiFs loaded and marker ran | EfiFs loaded and marker ran |

The synthetic ISO has a small WIM and an x64 EFI test program. Its ISO 9660
boot manager name is `BOOTMGR.;1`. The app now treats the empty extension as
part of the ISO encoding. The host compared the SHA-256 of each transferred
disk with the digest recorded on Android, then attached the disk as USB mass
storage. Each success required both the marker text and the expected QEMU exit
code. For NTFS, the serial logs also identified EfiFs 1.13 and the WININSTALL volume.

In a separate control run with the same boot program, removing only
`EFI/RUFUS/NTFS_X64.EFI` from copies of the MBR and GPT images reproduced
the missing-driver error in both layouts. Neither copy reached the marker.

### Secure Boot control

The same six images were also booted with QEMU's x64 Q35 machine, SMM and
the Fedora OVMF Secure Boot profile with Microsoft certificates enrolled
(`31-edk2-ovmf-2m-raw-x64-sb-enrolled.json`). Each run used a fresh copy of
the profile's variable store. Firmware reported `Access Denied` for all six
USB boot attempts. Neither the EFI marker nor the EfiFs driver ran.

On NTFS, the first EFI program is the unsigned UEFI:NTFS loader. On FAT32,
the first program in this test is the unsigned marker itself. This result
does not predict whether a signed Windows bootloader will run from FAT32.
Prefer **WIN FAT32** when possible. Windows Setup, physical USB drives and
real PC firmware remain untested in these runs.

### Repeat the marker test with Secure Boot off

Use a disposable Android emulator with the payload-enabled debug and test APKs
installed. The Linux host needs ADB, MinGW-w64 x86-64 GCC, wimlib-imagex, xorriso,
jq, gzip, QEMU and OVMF. Set `OVMF_CODE` and `OVMF_VARS` to matching firmware
files if they are outside `/usr/share/OVMF/`. Use a fresh output directory
and allow at least 1.6 GiB per emulator for disk images and test logs.

```bash
gradle --no-daemon :app:assembleDebug :app:assembleDebugAndroidTest
adb -s emulator-5554 install -r -t app/build/outputs/apk/debug/app-debug.apk
adb -s emulator-5554 install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
bash scripts/verify/check-virtual-boot.sh emulator-5554 /tmp/rufid-boot-qa
```

Run the script once per emulator with its own serial number and destination.
For each layout it first checks that an ISO with `sources/boot.wim` and no
`sources/install.wim` or `sources/install.esd` is rejected before the writer
reports any progress. It then writes the installer fixture and checks the
EFI marker. The unit test in `UsbDeviceOpenerTest` separately checks that
the app rejects the boot-only fixture before it claims the USB interface.
It uses app-private scratch files, boots QEMU with a fresh copy of the firmware
variables for each disk and keeps the manifests, disk images and logs on the host.
The EFI marker is for this test only and is never packaged in the app.

## Historical 1.1.1 validation

Rufid 1.1.1 includes a UEFI:NTFS helper without `\efi\rufus\ntfs_x64.efi`. On ARM64 emulators running Android 12 and 16, Rufid’s Windows writer created six disk image files. QEMU 11.1.3 presented each image as USB mass storage to an x86-64 virtual machine running EDK II firmware with Secure Boot off. The input was a synthetic ISO with Memtest86+ 9.20 at `EFI/BOOT/bootx64.efi`.

| Android | Mode | Result |
| --- | --- | --- |
| 12 | FAT32 | Memtest86+ ran |
| 16 | FAT32 | Memtest86+ ran |
| 12 | NTFS MBR | Boot stopped at the missing `\efi\rufus\ntfs_x64.efi` |
| 16 | NTFS MBR | Boot stopped at the missing `\efi\rufus\ntfs_x64.efi` |
| 12 | NTFS GPT | Boot stopped at the missing `\efi\rufus\ntfs_x64.efi` |
| 16 | NTFS GPT | Boot stopped at the missing `\efi\rufus\ntfs_x64.efi` |

No real Windows Setup, physical USB, PC firmware or Secure Boot test was performed on 1.1.1.

## Historical 0.2.0 validation

The results below are from Rufid 0.2.0, which used a different UEFI:NTFS helper.

Rufid 0.2.0 was validated through the Android production Windows backend using a regular-file block device inside an Android Studio x86_64 Pixel AVD. The host did not create substitute disk images.

## Input

- Windows ISO size: `8,177,616,896` bytes
- ISO SHA-256: `9f39a222ad4a96bd5bbb18afe7b5eed583dd18622b225dbab478c363c4019642`
- Files/directories: `1,064` / `103`
- `sources/install.wim`: `7,252,676,087` bytes
- `install.wim` SHA-256: `9dd32fdecdee4208d73d04713d7cea525050cbb8dddc51ab62880c57bddc21d3`

## AVD-produced images

| Mode | Bytes | SHA-256 | QEMU/OVMF result |
| --- | ---: | --- | --- |
| FAT32 | 12,884,901,888 | `111d3c31ec6a3b061e9de7bd948386526408b4b4c85463c6fdbee2271184834a` | Windows Setup |
| NTFS MBR | 12,884,901,888 | `64109c92f07f5eccd23087ae67d2425f515a1d64f10b271cafc76d1ef34ad943` | UEFI:NTFS, Windows Setup |
| NTFS GPT | 12,884,901,888 | `c9b5282a38fd9b7fff6e0f57d29288cc62d46d1368611cd0b2050d28134ca737` | UEFI:NTFS, Windows Setup |

FAT32 replaced `install.wim` with two verified files:

- `install.swm`: `3,363,524,985` bytes, SHA-256 `4d0c9c4726c04fc796bd26db7f372355df1a196cfb09c8e5e340768220c155c0`
- `install2.swm`: `3,853,460,828` bytes, SHA-256 `99da2585782546a4765b1be8f97c6948ea97e55fc62557a9d49c7fc77416ea11`

The NTFS images matched all `1,064` source files by path, size, and SHA-256. GPT primary/backup headers, partition arrays, boundaries, and CRCs were read back independently.

## Secure Boot control

Microsoft-key OVMF variables reported Secure Boot enabled. A known unsigned EFI payload ran with Secure Boot disabled and was rejected with `Access Denied` / `Security Violation` when enforcement was enabled. Under the same Secure Boot configuration, the signed UEFI:NTFS and Windows boot chain reached Windows Setup.

## Boundary

This validation proves the Android production backend, generated filesystem layouts, QEMU USB mass-storage presentation, OVMF boot path, and virtual Secure Boot enforcement. It does not prove physical Android USB Host/BOT behavior, flash-drive compatibility, power stability, or compatibility with real PC firmware.
