# Android USB BOT compatibility

Some UAS-capable NVMe bridges expose UAS on one alternate setting and USB
Bulk-Only Transport (BOT) on another. Android may bind the kernel UAS driver,
while an app still needs to select and initialize the BOT setting explicitly.

## Open sequence

1. Select an interface with class `0x08`, subclass `0x06`, protocol `0x50`, and
   one bulk IN plus one bulk OUT endpoint.
2. Open the device and `claimInterface()` for that interface. **Hard failure** if
   claim returns false.
3. Call `setInterface()` for the selected BOT alternate setting and **inspect the
   return value**:
   - `alternateSetting != 0`: **hard failure** if `setInterface` returns false
     (non-default alt must be selected).
   - `alternateSetting == 0`: **best-effort** if `setInterface` returns false
     after a successful claim of the same interface (default BOT alt already
     claimed). Still must not ignore the boolean without this policy branch.
4. Unless the opt-in `probeBeforeReset = true` path applies (default
   `alternateSetting == 0` on LUN 0), send BOT reset: `bmRequestType=0x21`,
   `bRequest=0xff`, `wIndex=interface.id`. Zero-length `controlTransfer`:
   **only negative results fail**; report step and `interfaceId`.
5. On the strict path, clear endpoint halt on both endpoints:
   `bmRequestType=0x02`, `bRequest=0x01`, `wValue=0`,
   `wIndex=endpoint.address`. Same zero-length rule; report step and endpoint
   address on failure. A successful opt-in probe skips steps 4-5.
6. Run `TEST UNIT READY`, then `READ CAPACITY`. With `probeBeforeReset = true`,
   these are the bounded probe and validated capacity read with no writes.
   Nonzero alternate settings, nonzero LUNs, transport faults and error recovery
   still use steps 4-5; a failed recovery reset fails closed.
7. On any initialization failure, release the claimed interface and close the
   `UsbDeviceConnection`.

## Transfer rules

- Require exact 31-byte CBW and 13-byte CSW transfers.
- Validate the CSW signature, tag, **unsigned 32-bit residue**, and status.
- Status `PASSED` with **non-zero residue** is **a failure for fixed-size block
  I/O**; fail with command name, residue, and CBW `dataLength`.
- On a stall or phase error, perform BOT reset recovery and clear both halts
  (control results checked as above).
- `TEST UNIT READY` retries are bounded, with one BOT reset recovery per transport error and fail-closed behavior when recovery fails.
- Only a negative synchronous CSW return permits clearing the IN halt and receiving the same status once more. A zero, short or oversized CSW fails. A queued completion must match the expected request and length.
- **Do not re-issue a SCSI WRITE** after an ambiguous CSW loss: DATA OUT may
  already have completed. Surface unknown completion and require media verify
  before any higher-level retry.
- Flush with `SYNCHRONIZE CACHE(10/16)` before releasing the interface.

## Rufid mapping

Rufid's [USB adapter](../app/src/main/java/io/github/rufid/usb/UsbDeviceOpener.kt) opens devices through [libusboid](../vendor/libusboid/). The Android module owns the USB connection. The core module implements Bulk-Only Transport, SCSI commands, status validation and recovery. Ordinary `peak == 0` opens opt into `probeBeforeReset = true`; grouped, extended, paged, direct, peak and large-write modes keep their existing paths.

For local raw images, Rufid reads back each verified batch. The second pass checks the full image against a reopened source. It is enabled by default and required for extended modes. If write completion is uncertain, stop using the handle. Reopen the device and verify its contents before deciding how to proceed. Never replay an ambiguous WRITE automatically.

Before the first verified write, Rufid calls `requireCacheSyncSupported()` once per handle. A drive that rejects SYNCHRONIZE CACHE raises `CacheSyncUnsupportedException` before any byte changes, instead of failing after the first batch was overwritten.

The [transport contract](https://github.com/GPLaider/libusboid/blob/273832e717576467fa910adf313d706e7d604907/docs/USB_BOT_COMPATIBILITY.md) describes cache synchronization, queued reads, and the distinction between ordinary and verified writes. Local differences from upstream commit `273832e717576467fa910adf313d706e7d604907`: the vendored core production files `UsbPipe.kt` and `ScsiBlockDevice.kt` were modified on 2026-12-27 for the opt-in `probeBeforeReset` setting, and `RufidBotRegressionTest.kt` was added to the core tests.

Ventoid's real-device investigation and upstream libaums report:
https://github.com/magnusja/libaums/issues/438
