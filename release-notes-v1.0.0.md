# Rufid 1.0.0

Rufid 1.0.0 replaces its USB Mass Storage engine with **libusboid**, the same in-house Kotlin BOT/SCSI engine now used by Ventoid. The bundled libaums library and the native `libusbcommunication` dependency are gone, so the whole Android-to-USB path is GPL Kotlin source in this repository.

## What's changed

- **In-house USB engine**: all 33 USB entry points now run on the vendored [libusboid](vendor/libusboid/) engine (Android USB Host, SCSI Bulk-Only Transport, LUN 0), with no `libusbcommunication` native library and no libaums.
- **Verified writes**: each written batch is synchronized and read back byte-for-byte; a cache-sync preflight refuses a drive that rejects `SYNCHRONIZE CACHE` with `CacheSyncUnsupportedException` before any data changes.
- **Strict transport safety**: strict 13-byte CSW validation, BOT reset recovery, and a faulted-handle latch — an uncertain write stops the handle instead of replaying data. 16-byte commands cover drives larger than 2 TiB.
- **Diagnostics kept intact**: SAT ATA / NVMe bridge pass-through, SMART, surface scan, rescue copy, and guarded bad-sector rewrite continue to use the same engine.
- **Shared maintenance**: libusboid lives at [GPLaider/libusboid](https://github.com/GPLaider/libusboid) under GPL-3.0-or-later; vendor provenance is in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

## Validation scope

- Automated suite: 609 unit tests passing (app + vendored libusboid core and Android modules), Android Lint clean, `shellcheck` clean, and GitHub Actions CI green.
- Virtual USB verification: raw image writes, full re-verification, compressed image handling, and one-byte error detection.
- Physical USB-SATA/NVMe bridge pass-through, real OTG hardware, and PC firmware compatibility remain device-specific verification surfaces.
