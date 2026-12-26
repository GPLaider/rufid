# Rufid 1.1.0

Rufid 1.1.0 adds interface languages, read-only ISO volume export, and updated WIM and NTFS handling.

## Language choices

The interface is available in English, Korean, Russian, Simplified Chinese, and Spanish. By default the app follows the system language, and you can switch at the top of the app. Android 13 and later per-app language settings also work. Strings are stored offline in the app, with no translation service at runtime. Diagnostics and technical logs may stay in English.

## Read-only ISO volume export

Rufid 1.1.0 adds read-only export of an ISO 9660 volume at offset zero of a USB drive to an `.iso` file through the Android file picker. Only the declared volume length is copied, so padding, later partitions, and trailing data are excluded. It cannot convert ordinary files on a USB drive into an ISO, and complex hybrid layouts may be rejected. The exported file may differ from the original and may not boot. Choose `.img` or `.img.gz` to back up the entire USB drive.

An incomplete read stops the export. Cancelling or interrupting a save can leave the destination as an empty or partial file.

## Official ISO picker

Only Ubuntu Desktop and Linux Mint Cinnamon use direct download links with SHA-256 lookup. Other entries open the publisher's page in the browser, and the page itself is not sent to the USB drive. Direct URL streaming refuses partial HTTP responses, HTML MIME types, and common HTML document prefixes. When a SHA-256 checksum is supplied, Rufid compares the downloaded bytes only after writing them to the USB drive. A mismatch is reported after the write and does not undo or roll back written data.

## WIM and NTFS

WIM and NTFS native libraries are aligned for Android 16 KiB memory pages. EFI timestamps are reproducible, and the UEFI:NTFS helper is built from source and unsigned. Secure Boot compatibility has not been verified.

## Source bundle and notices

Find releases built with this workflow at https://github.com/GPLaider/rufid/releases. The `Rufid-v1.1.0-source.tar.gz` archive contains the app and pinned source inputs, including patches, build scripts, and the FreeDOS source ZIPs. Its `.sha256` file verifies archive integrity. Toolchains are obtained separately, and the source bundle is not a preinstalled build environment. See `THIRD_PARTY_NOTICES.md` for third-party notices and `docs/TRANSLATING.md` for translation notes.
