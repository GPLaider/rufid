# Rufid 0.3.0

Rufid 0.3.0 expands Rufid into a modular 4-tab GPL Android USB toolkit (`WRITE`, `FORMAT`, `HEALTH`, `RECOVER`) using pure Kotlin and the existing source-built payload set, with no new third-party native dependencies.

## Write & Boot (`WRITE`)

- Optional Windows Setup `autounattend.xml` customizations for FAT32 and NTFS UEFI:NTFS modes (hardware requirement bypass, online Microsoft account bypass / `BypassNRO`, automatic BitLocker disable, and OOBE privacy prompt skip).
- Optional automatic read-back verification after raw and `.img.gz` image writes.
- Compressed gzip backup (`.img.gz`) and auto-detected `.img.gz` restore.
- Direct URL streaming SHA-256 verification with automatic official checksum manifest lookup (`SHA256SUMS` / `sha256sum.txt` / `.sha256`) and expanded official rescue/diagnostic ISO entries.

## Format & Integrity (`FORMAT`)

- Pure-Kotlin FAT16 formatter, GPT single- and multi-partition layout writer (Protective MBR + primary/backup GPT CRCs), and standalone NTFS partition formatting via existing source-built `librufidmkntfs.so`.
- FAT32 root-directory volume-label entry (`0x08`) matching the boot-sector label for clean `fsck.fat` validation.
- Destructive `F3`-style fake-capacity verification (quick boundary probe with binary search and full sequential scan) plus one-click formatting capped to verified usable capacity.
- Read-only FAT32/exFAT metadata health check with explicit opt-in dirty-flag clearing, plus destructive write+read throughput benchmarking.

## Drive Health & Rescue (`HEALTH`)

- Low-level SCSI BOT pass-through with SAT-16 / SAT-12 ATA IDENTIFY, SMART attributes/thresholds/status, self-test logs, and drive self-test execution (Short, Conveyance, Extended, Abort), with serial-number redaction for shared reports.
- NVMe-over-USB health log reader for Realtek RTL9210, ASMedia ASM2362, and JMicron JMS583 enclosures plus a USB Bridge Report Card.
- Read-only surface scanner (SCSI `VERIFY` with `READ` fallback, 1 MiB latency buckets, 60 °C thermal safeguard) and resumable `ddrescue`-style rescue copy with persistent mapfiles.
- Guarded HDD-only bad-sector write-back (refuses SSD/NVMe drives, restricts targets to scan/log-discovered LBAs, requires typed confirmation code, and keeps unreadable-sector zeroing opt-in).

## Read-Only Browse & Recovery (`RECOVER`)

- Pure-Kotlin read-only FAT32, exFAT, and NTFS partition browser and file exporter directly over USB OTG without mounting or modifying the drive.
- Deleted file recovery from FAT32 (`0xE5`), exFAT, and NTFS `$MFT` metadata, plus raw signature carving (`PNG`, `JPG`, `GIF`, `PDF`, `ZIP`, `7z`, `WAV`) exporting safely to user-selected Android SAF folders.

## Toolchain & Compatibility

- Upgraded build toolchain to AGP 8.13.2, Kotlin 2.4.20, Gradle 8.14.3, Android SDK 36, and JDK 11 bytecode while preserving minSdk 24 compatibility (including API 24 process helpers in `NtfsNativeTools`).
- Added GitHub Actions CI (`testDebugUnitTest`, `lintDebug`, `shellcheck`), Dependabot, and a 16 KiB native ELF alignment verification script.

## Validation Scope

- Automated suite: 35 suites / 145 unit tests passing, 0 Kotlin compiler warnings, 0 Android Lint errors, `shellcheck` clean.
- Host OS cross-verification (Linux): Rufid-formatted FAT16, FAT32, exFAT, and GPT dual-partition images passed `fdisk`/`gdisk`, `fsck.fat`, `fsck.exfat`, and real Linux kernel loop mounts; pure-Kotlin FAT32, exFAT, and NTFS readers/undelete engines recovered active and real OS-deleted files created by `mkfs.vfat`, `mkfs.exfat`, and `mkntfs`+`ntfs-3g` with byte-exact SHA-256 matches.
- Physical USB-SATA/NVMe bridge pass-through and real-PC firmware compatibility remain device-specific community verification surfaces.
