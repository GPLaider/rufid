# F-Droid

Rufid is listed on F-Droid.

## App Summary

- App ID: `io.github.rufid`
- Module: `app`
- Minimum SDK: 24
- Target SDK: 36
- Build system: Gradle / Kotlin
- Source license: GPL-3.0-or-later
- Upstream repository: `https://github.com/GPLaider/rufid`
- F-Droid package: `https://f-droid.org/packages/io.github.rufid/`
- F-Droid inclusion merge request: `https://gitlab.com/fdroid/fdroiddata/-/merge_requests/40885` (merged)

## Privacy And Network

- No analytics SDK.
- No ad SDK.
- No billing SDK.
- No account system.
- No cloud backend.
- No Firebase or remote crash-reporting SDK.
- `android.permission.INTERNET` is used for direct URL-to-USB streaming and official ISO link workflows.
- Last error reporting is local-only and stored in the app-specific files directory.

## Sensitive Behavior

Rufid writes directly to attached USB mass-storage devices. This is the app's primary purpose.

The app:

- enumerates USB mass-storage hardware through Android USB host APIs
- requests access through Android's standard USB permission flow
- writes raw image bytes to the selected USB target
- can reinitialize a selected USB drive as one FAT32 or exFAT MBR volume after an explicit confirmation plan
- can back up a selected USB device to an Android document
- can inspect and benchmark USB media using read-only operations

An [earlier device test](IMPLEMENTATION_STATUS.md#device-write-test) wrote the packaged FreeDOS image to a `USB SanDisk 3.2Gen1` drive. A PC check confirmed that FreeDOS media replaced the previous contents and partitions. Rufid on a Samsung Z Flip then recovered the same drive as one MBR exFAT volume. This test did not cover FAT32 formatting or destructive capacity testing.

The USB recovery/reinitialize flow is described as metadata quick wipe plus FAT32 or exFAT format. It is not secure erase and not a full-disk wipe.

## Payloads

Rufid's F-Droid path is a full payload build path. It stages the current payload set during the F-Droid `build:` phase instead of publishing a deliberately incomplete APK.

For payload review, Rufid uses the stricter policy in [FDROID_SOURCE_BUILD_POLICY.md](FDROID_SOURCE_BUILD_POLICY.md): source-build payloads inside the F-Droid build when technically feasible, and do not silently fall back to binary redistribution for strict-source targets.

The following payloads apply to the current source tree. Check the tagged source for each F-Droid build. Rufid 1.2.0 adds the read-only EfiFs driver and the FreeDOS disk with an active FAT16 partition.

- FreeDOS BIOS disk with a Free FDISK MBR, a FAT16 boot sector, the kernel, FreeCOM and SYS, all built from source.
- UEFI:NTFS and the read-only EfiFs x64 NTFS driver from pinned source.
- wimlib Android native libraries from pinned upstream source plus the Rufid WIM JNI bridge.
- NTFS-3G `mkntfs` + Rufid stream tool from pinned upstream tag `2026.7.7` (no FUSE; needs host `libgcrypt20-dev` / `libgpg-error-dev` only for `autogen`/`AM_PATH_LIBGCRYPT`).
- 7-Zip-JBinding Android native libraries from pinned upstream source with RAR/unRAR native sources excluded.

Payload binaries are generated under `payloads/out/` and then packaged by Gradle. They are not committed to the source repository and are not extracted from any opaque APK.

The FreeDOS source audit extracts package ZIPs from the release image, verifies that every package ZIP contains corresponding `SOURCE/` entries, and writes `payloads/out/source-provenance/freedos/FREEDOS_SOURCE_AUDIT.txt` plus `packages-source-manifest.tsv`. The current audit checks `65` package ZIPs, all with `SOURCE/` entries, including `62` nested `SOURCES.ZIP` archives. The strict builder expands those nested source archives, uses pinned OpenWatcom v2 tools and NASM to build the kernel, FreeCOM, SYS, FAT boot sector and Free FDISK MBR, then assembles `payloads/out/assets/payloads/dos/freedos.img` from those source-built artifacts.

See [PAYLOAD_SUPPLY_CHAIN.md](PAYLOAD_SUPPLY_CHAIN.md), [payloads/README.md](payloads/README.md), and [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

## Review Notes

- See [recipe maintenance](fdroid/README.md) for the official metadata, checks for tagged releases and the procedure for syncing the local copy.
- F-Droid reviewers should verify the staged payload scripts, payload hashes, FreeDOS package-source audit/source-build manifest, 7-Zip-JBinding RAR/unRAR exclusion, and absence of opaque APK-derived payloads.

## Local F-Droid Smoke Check

```bash
export ANDROID_NDK_HOME=/opt/android/android-ndk-r29
export ANDROID_HOME=/opt/android/sdk
export ANDROID_SDK_ROOT=/opt/android/sdk
export ANDROID_API=24
bash ./scripts/fdroid/stage-source-payloads.sh
gradle --no-daemon :app:assembleRelease
```
