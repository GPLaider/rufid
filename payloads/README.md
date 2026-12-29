# Rufid Payload Pipeline

Rufid does not commit generated binary payloads. Payloads are produced from pinned upstream inputs and staged under `payloads/out/`.

Expected staged outputs:

- `payloads/out/assets/payloads/uefi/uefi-ntfs.img`
- `payloads/out/assets/payloads/dos/freedos.img`
- `payloads/out/assets/payloads/dos/freedos.7z`
- `payloads/out/source-provenance/freedos/FREEDOS_SOURCE_AUDIT.txt`
- `payloads/out/source-provenance/freedos/packages-source-manifest.tsv`
- `payloads/out/jniLibs/<abi>/libwimutils.so`
- `payloads/out/jniLibs/<abi>/librufidwim.so`
- `payloads/out/jniLibs/<abi>/librufidmkntfs.so` (NTFS-3G mkntfs PIE)
- `payloads/out/jniLibs/<abi>/librufidntfsstream.so` (Rufid stream tool + static libntfs-3g)
- `payloads/out/jniLibs/<abi>/lib7-Zip-JBinding.so`

## Check the x64 UEFI helper

On Linux with Git, GNU Make, MinGW-w64 x86-64 GCC and binutils, Python 3,
dosfstools and mtools, run the following from the repository root.

```bash
bash scripts/payloads/build-uefi-ntfs.sh
bash scripts/verify/check-uefi-ntfs.sh payloads/out/assets/payloads/uefi/uefi-ntfs.img
```

This builds UEFI:NTFS and the read-only EfiFs NTFS driver from source. The
standalone check extracts both files from their boot paths and verifies the
x64 EFI application and boot service driver types. Neither file is signed.

## Build Host

Inside the Arch WSL build host:

```bash
./scripts/wsl/arch-rufid-buildhost.sh
./scripts/wsl/install-android-ndk-r29.sh
./scripts/wsl/install-android-sdk-linux.sh

export ANDROID_NDK_HOME=/opt/android/android-ndk-r29
export ANDROID_HOME=/opt/android/sdk
export ANDROID_SDK_ROOT=/opt/android/sdk
export ANDROID_API=24

./scripts/payloads/fetch-sources.sh
./scripts/payloads/build-freedos-from-source.sh
./scripts/payloads/build-uefi-ntfs.sh
./scripts/payloads/build-wimlib-android.sh
# Requires ANDROID_NDK_HOME (any NDK with LLVM toolchain; F-Droid uses metadata ndk).
# Fresh ntfs-3g git needs host libgcrypt20-dev + libgpg-error-dev for AM_PATH_LIBGCRYPT during autogen.
./scripts/payloads/build-ntfs3g-android.sh
./scripts/payloads/build-sevenzipjbinding-android.sh
```

Package staged payloads locally:

```bash
gradle --no-daemon :app:assembleDebug
```

Payload packaging is enabled by default. Use `-Prufid.includePayloads=false` only for source-only developer smoke checks.

`build-freedos.sh` remains as a legacy developer audit helper for the official FreeDOS LiteUSB image. It is not the F-Droid staging path.

`build-freedos-from-source.sh` is the F-Droid path. It uses the official LiteUSB archive only to recover the FreeDOS package set and corresponding source archives, expands the nested `SOURCES.ZIP` files, builds the FreeDOS kernel, FreeCOM, SYS, and FAT boot sector with pinned OpenWatcom v2 tooling, and assembles the bootable FAT16 image from those source-built artifacts.

## F-Droid Source-Staged Hashes

Staged payload builds write authoritative `.sha256` sidecars beside each output.

- `uefi-ntfs.img` source-built reference: `941943fc6cc686ab8ca7fe129004146a68cc943d8b34644de0d8f5ec8f8514c3`. This is the reproducible output of the pinned source build (`SOURCE_DATE_EPOCH=315532800`, `make -B`, Ubuntu 24.04 CI-equivalent MinGW toolchain, no optional driver). It contains an unsigned `boot.efi`, so it is not accepted as a signed Secure Boot payload.
- `uefi-ntfs.img` historical signed reference: `72683fa1250eeea772d3399277b434d4e55ba8dd0dc926e52d817e701fc2eb9e`. This is the legacy signed X64 helper hash pinned by `UefiNtfsSecureBootVerifier`; it is not produced by the source build script.
- `freedos.img` and `freedos.7z`: use the generated `freedos.img.sha256` and `freedos.7z.sha256` sidecars beside the staged files. Previously listed hardcoded values are historical.
- `libwimutils.so`, `librufidwim.so`, and `lib7-Zip-JBinding.so`: generated per ABI by their build scripts; use the `.sha256` sidecar written beside each staged library. Previously listed hardcoded 7-Zip-JBinding values are historical.

The instrumentation tests check written helper bytes separately from signed-payload classification, require the staged helper to match its `.sha256` sidecar and a known reference (with explicit `expectedSourceSha256` only for an alternate source toolchain), and reject changed helpers. These tests do not perform a physical Secure Boot test; a hash pin does not prove that a USB boots with Secure Boot enabled.

The current FreeDOS image and archive are assembled from source-built FreeDOS artifacts. The official FreeDOS 1.4 LiteUSB distribution archive is used as the verified package/source input, with the upstream input hash recorded in `payloads/payloads.lock`.

Current FreeDOS package-source audit:

- package ZIPs audited: `65`
- package ZIPs with `SOURCE/` entries: `65`
- nested `SOURCES.ZIP` archives found: `62`
- final image manifest: `payloads/out/source-provenance/freedos/FREEDOS_SOURCE_BUILD.txt`

The 7-Zip-JBinding Android build removes RAR/unRAR native source entries from the CMake input before compiling.
