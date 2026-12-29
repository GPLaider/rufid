# Rufid

![Rufid logo](artwork/generated/readme-logo.png)

Rufid is a GPL Android USB image writer for phone-first boot media workflows. It is inspired by familiar desktop USB writer flows, but is not affiliated with Rufus, Ventoy, EtchDroid, or their authors.

The goal is not to clone every Rufus feature. The goal is a clean, auditable Android implementation of practical boot-media workflows, with stronger provenance, no ads, no analytics, no billing SDKs, and no opaque APK-extracted payloads.

## Screenshots

Captured from a Samsung Z Flip test device in dark mode.

| Main flow | URL mode | Official ISO picker |
| --- | --- | --- |
| <img src="docs/assets/rufid-main.png" width="220" alt="Rufid main screen"> | <img src="docs/assets/rufid-url-mode.png" width="220" alt="Rufid URL mode"> | <img src="docs/assets/rufid-official-isos.png" width="220" alt="Rufid official ISO picker"> |

| FreeDOS | Write actions | Tools |
| --- | --- | --- |
| <img src="docs/assets/rufid-freedos.png" width="220" alt="Rufid FreeDOS mode"> | <img src="docs/assets/rufid-write-tools.png" width="220" alt="Rufid write and tools actions"> | <img src="docs/assets/rufid-tools-menu.png" width="220" alt="Rufid tools menu"> |

| Payload status |
| --- |
| <img src="docs/assets/rufid-payload-status.png" width="220" alt="Rufid payload status dialog"> |

| exFAT recovery plan | exFAT recovery result | exFAT inspection |
| --- | --- | --- |
| <img src="docs/assets/rufid-wireless-05-exfat-plan.png" width="220" alt="Rufid exFAT recovery plan"> | <img src="docs/assets/rufid-wireless-06-exfat-running.png" width="220" alt="Rufid exFAT recovery result"> | <img src="docs/assets/rufid-wireless-07-exfat-inspect.png" width="220" alt="Rufid exFAT inspection result"> |

| Device-name label plan | Device-name label result | Device-name label inspection |
| --- | --- | --- |
| <img src="docs/assets/rufid-label-plan.png" width="220" alt="Rufid plan using the selected USB name as volume label"> | <img src="docs/assets/rufid-label-format-result.png" width="220" alt="Rufid recovery result with SanDisk volume label"> | <img src="docs/assets/rufid-label-inspect.png" width="220" alt="Rufid inspection with SanDisk volume label"> |

## Current Features

- **Write & Boot (`WRITE` tab)**:
  - Raw ISO/IMG and `.img.gz` writes use [libusboid](vendor/libusboid/) to read back each batch. A second pass against the source is on by default and required for extended modes.
  - `READ CHECK` compares reads without writing to the drive. Start with Adaptive. Peak and Direct are experimental on Android 9 and later. A successful read check cannot establish write compatibility.
  - Windows installer ISO extraction to FAT32 (with source-built wimlib `install.wim` splitting) or NTFS MBR/GPT with UEFI:NTFS, plus optional `autounattend.xml` Setup customizations (hardware requirement bypass, online MS account bypass, auto-BitLocker disable, privacy prompt skip).
  - **WIN FAT32** and both **WIN NTFS** modes require `bootmgr`, `efi/boot/bootx64.efi` and either `sources/install.wim` or `sources/install.esd`. Rufid checks these paths before claiming the USB interface and lists any missing files.
  - **WinPE FAT32** extracts an x64 UEFI recovery ISO to a single FAT32 partition. Select it explicitly for media with `EFI/BOOT/BOOTX64.EFI`, `EFI/Microsoft/Boot/BCD` and either `boot/boot.sdi` with `sources/boot.wim` or `SSTR/boot.sdi` with a WIM directly under `SSTR/`. This mode excludes Windows installation images, preserves the recovery files without Setup changes and requires each file to be smaller than 4 GiB. **Verify** checks the partition, FAT32 boot sector and boot file paths. Actual startup depends on the image and firmware.
  - Rufid stops when the ISO does not match the selected extraction mode. Use RAW / DD only when the publisher documents direct USB imaging for that ISO.
  - Choose **WIN FAT32** for UEFI PCs when possible. Rufid 1.1.1 lacks the x64 NTFS boot driver. Builds from this revision include the driver, but Secure Boot may block the unsigned helper. See [virtual boot tests](docs/VIRTUAL_BOOT_VALIDATION.md).
  - Direct URL-to-USB streaming with optional SHA-256 checking. When a SHA-256 value is supplied, Rufid compares the downloaded bytes only after writing them to the USB drive; a mismatch is reported after the write and does not undo or roll back written data. The official ISO picker uses direct download links and SHA-256 lookup only for Ubuntu Desktop and Linux Mint Cinnamon. Other entries open the publisher's page in the browser, and the page itself is not sent to the USB drive. Direct URL streaming rejects partial HTTP responses, HTML MIME types, and common HTML document prefixes.
  - FreeDOS requires BIOS or legacy boot. In [virtual USB tests](PAYLOAD_SUPPLY_CHAIN.md#freedos-bios-check), 1.1.1 stopped before the command prompt. Builds from this revision use an active FAT16 partition.
  - Packaged source-built FreeDOS write mode and raw/gzip (`.img` / `.img.gz`) backup of the entire USB drive. Rufid can also export a supported ISO 9660 volume that starts at offset zero of the drive to an `.iso` file through the Android picker. This read-only export copies only the declared volume length, so trailing data, padding, and later partitions are excluded. It cannot convert ordinary USB files into an ISO, and complex hybrid layouts may be rejected. The exported file may differ from the original or fail to boot; choose `.img` or `.img.gz` to back up the entire USB drive. Incomplete reads stop the export, and cancelling or interrupting a save can leave an empty or partial file.
  - WIM and NTFS native libraries are aligned for Android 16 KiB memory pages. EFI timestamps are reproducible, and the UEFI:NTFS helper is built from source and unsigned. Secure Boot compatibility is not verified.
- **Format & Integrity (`FORMAT` tab)**:
  - Guarded single-partition formatting (FAT16, FAT32, exFAT, and NTFS on MBR or GPT) and dual-partition layout creation with post-write metadata verification.
  - Destructive `F3`-style fake-capacity detection (quick boundary probe with binary search and full sequential scan) plus one-click formatting capped to verified real usable capacity.
  - Read-only FAT32/exFAT metadata health check with explicit opt-in dirty-flag clearing, plus read and write+read benchmarks.
- **Drive Health & Rescue (`HEALTH` tab)**:
  - USB bridge capability report card (`INQUIRY`, SAT-16/SAT-12, `SCSI VERIFY`, NVMe pass-through).
  - SATA SMART health/attributes/self-test log reader (SAT-16/SAT-12) and NVMe-over-USB health log reader (Realtek, ASMedia, JMicron bridges) with serial-number redaction.
  - Read-only surface scanner with per-1 MiB latency buckets and 60 °C thermal stop, plus resumable `ddrescue`-style rescue copy with persistent mapfiles.
  - Guarded HDD-only bad-sector write-back (strictly refuses SSD/NVMe drives, operates only on scan/log-discovered LBAs, requires typed confirmation code, and keeps unreadable-sector zeroing opt-in).
- **Read-Only Browse & Recovery (`RECOVER` tab)**:
  - Pure-Kotlin read-only FAT32, exFAT, and NTFS partition browser and file exporter directly over USB OTG without mounting or modifying the drive.
  - Deleted file recovery from FAT32, exFAT, and NTFS metadata, plus a raw signature carver (`PNG`, `JPG`, `GIF`, `PDF`, `ZIP`, `7z`, `WAV`) exporting safely to Android folders.
- **General**:
  - ZIP and source-built 7-Zip-JBinding archive extraction to a selected Android folder.
  - Local last-error report with no network crash upload and system light/dark mode UI.
  - Android interface in English, Korean, Russian, Simplified Chinese, and Spanish. The default follows the system language, and you can switch at the top of the app or through Android 13+ per-app language settings. Strings are stored offline in the app, with no translation service at runtime. Diagnostics and technical logs may stay in English.

## Safety Model

Rufid performs destructive USB writes only after a user-selected target and an explicit action. It does not request root. It uses Android's USB permission flow and writes through the selected USB mass-storage device.

USB recovery/reinitialize is a guarded destructive action. Rufid shows a plan screen with device name, size, VID/PID, quick-wipe scope, the selected FAT32 or exFAT format plan, the derived volume label, and verification steps, then requires typing `R`. This is not secure erase and not a full-disk wipe; it clears partition/boot metadata needed to make the selected USB usable again and formats a new volume.

The app deliberately avoids:

- ad SDKs
- analytics SDKs
- billing SDKs
- Firebase or external crash-reporting SDKs
- copied third-party app code or package names
- bundled payloads extracted from opaque APKs
- secure erase claims

## Payload Supply Chain

Release and F-Droid builds package the staged payload set by default.

Current staged payload set:

- FreeDOS BIOS disk and archive with a source-built Free FDISK MBR, FAT16 boot sector, kernel, FreeCOM and SYS. The official FreeDOS 1.4 LiteUSB archive is used only as the verified package/source input.
- UEFI:NTFS and the read-only EfiFs x64 NTFS driver from pinned source.
- wimlib Android native libraries and the Rufid WIM JNI bridge for `arm64-v8a`, `armeabi-v7a`, `x86`, and `x86_64`.
- 7-Zip-JBinding Android native libraries for `arm64-v8a`, `armeabi-v7a`, `x86`, and `x86_64`, with RAR/unRAR native sources excluded.

See [PAYLOAD_SUPPLY_CHAIN.md](PAYLOAD_SUPPLY_CHAIN.md), [payloads/README.md](payloads/README.md), and [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

## Build From Source

Use JDK 21, Gradle 8.14.9 and Android SDK Platform 36. Android Gradle Plugin 8.13.2 uses Build Tools 35.0.0 by default. The 7-Zip staging script and release signing also require 36.0.0. On Linux and WSL, the following commands install the pinned Gradle distribution and SDK packages.

```bash
gradle_bin="$(bash scripts/install-gradle.sh)"
export PATH="$gradle_bin:$PATH"
sdkmanager "platforms;android-36" "build-tools;35.0.0" "build-tools;36.0.0"
```

Find releases built with this workflow at https://github.com/GPLaider/rufid/releases. The `Rufid-v1.1.1-source.tar.gz` archive contains the app and pinned source inputs, including patches, build scripts, and the FreeDOS source ZIPs. Its `.sha256` file verifies archive integrity. Toolchains are obtained separately, and the source bundle is not a preinstalled build environment. See [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) for third-party notices.

For a full build on Linux or WSL, install the [payload build dependencies](payloads/README.md#build-host). Set `ANDROID_HOME` to the Android SDK and stage the payloads before running Gradle.

```bash
sdkmanager "ndk;29.0.14206865" "cmake;3.22.1"
export ANDROID_NDK_HOME="$ANDROID_HOME/ndk/29.0.14206865"
bash scripts/fdroid/stage-source-payloads.sh
gradle --no-daemon :app:assembleDebug :app:assembleRelease :app:testDebugUnitTest :app:lintDebug
```

Source-only developer smoke check:

```bash
gradle --no-daemon -Prufid.includePayloads=false :libusboid-core:test :libusboid-android:testDebugUnitTest :libusboid-android:lintDebug :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

The default comparison path uses Kotlin. To build the optional native readback comparator, set `ANDROID_NDK_HOME` and add `-Prufid.nativeReadback=true`. See the [USB transport notes](docs/USB_BOT_COMPATIBILITY.md) for write recovery and verification behavior.

## Device Write Test Before the libusboid Integration

An earlier test installed and launched Rufid on a Samsung Z Flip `SM-F766N`, Android `16`/API `36`, through wireless ADB. Rufid detected a `USB SanDisk 3.2Gen1` drive with `57.3 GiB` capacity, wrote the packaged FreeDOS image to it, and the drive was then checked on a PC. The previous USB contents/partition information were replaced and the drive presented as FreeDOS media. Rufid's read-only inspection also detected FAT16/FreeDOS evidence: `FRDOS5.1`, volume label `FD14-LITE`, boot signature `55 AA`, and a bootable partition.

The same SanDisk drive was then recovered from FreeDOS media into one MBR exFAT volume from Rufid on the Z Flip. Rufid verified the MBR, exFAT main boot sector, checksum sector, and backup boot sector, then read-only inspection reported `OEM: EXFAT` and file system `exFAT`. Rufid 0.1.1 fixes recovery volume-label derivation so USB generation strings such as `3.2Gen1` are not misread as capacity text.

See the [0.2.0 device test record](IMPLEMENTATION_STATUS.md#device-write-test).

## Documentation

- [Implementation snapshot for 0.2.0](IMPLEMENTATION_STATUS.md)
- [Payload supply chain](PAYLOAD_SUPPLY_CHAIN.md)
- [F-Droid notes](FDROID.md)
- [F-Droid recipe maintenance](fdroid/README.md)
- [Asset provenance](ASSET_PROVENANCE.md)
- [Contributing](CONTRIBUTING.md)
- [Security policy](SECURITY.md)
- [Code of conduct](CODE_OF_CONDUCT.md)
- [Virtual Windows boot validation](docs/VIRTUAL_BOOT_VALIDATION.md)
- [FreeDOS BIOS boot checks](PAYLOAD_SUPPLY_CHAIN.md#freedos-bios-check)
- [Translation guide](docs/TRANSLATING.md)
- [Release notes v1.1.1](release-notes-v1.1.1.md)
- [Release notes v1.1.0](release-notes-v1.1.0.md)
- [Release notes v1.0.0](release-notes-v1.0.0.md)
- [Release notes v0.3.0](release-notes-v0.3.0.md)
- [Release notes v0.2.1](release-notes-v0.2.1.md)
- [Release notes v0.1.2](release-notes-v0.1.2.md)
- [Release notes v0.1.1](release-notes-v0.1.1.md)
- [Release notes v0.1.0](release-notes-v0.1.0.md)

## Project Info

- Package: `io.github.rufid`
- App name: `Rufid`
- Version: `1.1.1`
- Minimum Android SDK: 24
- Target Android SDK: 36
- License: `GPL-3.0-or-later`
