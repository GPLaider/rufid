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

For Ubuntu 24.04 use the package list in the [release workflow](../.github/workflows/release.yml). The NTFS-3G bootstrap requires both `libgcrypt20-dev` and `libgpg-error-dev`. The [main build instructions](../README.md#build-from-source) cover the SDK and Gradle.

On Arch WSL, run the following from the repository root.

```bash
bash scripts/wsl/arch-rufid-buildhost.sh
export JAVA_HOME=/usr/lib/jvm/java-21-openjdk
gradle_bin="$(bash scripts/install-gradle.sh)"
export PATH="$gradle_bin:$JAVA_HOME/bin:$PATH"
bash scripts/wsl/install-android-ndk-r29.sh
bash scripts/wsl/install-android-sdk-linux.sh

export ANDROID_NDK_HOME=/opt/android/android-ndk-r29
export ANDROID_HOME=/opt/android/sdk
export ANDROID_SDK_ROOT="$ANDROID_HOME"
bash scripts/fdroid/stage-source-payloads.sh
```

Package staged payloads locally:

```bash
gradle --no-daemon :app:assembleDebug
```

Payload packaging is enabled by default. Use `-Prufid.includePayloads=false` only for source-only developer smoke checks.

`build-freedos.sh` remains as a legacy developer audit helper for the official FreeDOS LiteUSB image. It is not the F-Droid staging path.

`build-freedos-from-source.sh` is the F-Droid path. It uses the official LiteUSB archive only to recover the FreeDOS package set and corresponding source archives, expands the nested `SOURCES.ZIP` files, builds the FreeDOS kernel, FreeCOM, SYS, and FAT boot sector with pinned OpenWatcom v2 tooling, then uses NASM to assemble Free FDISK’s MBR. The disk has one active FAT16 partition. See the [BIOS check](../PAYLOAD_SUPPLY_CHAIN.md#freedos-bios-check).

## F-Droid Source-Staged Hashes

Staged payload builds write authoritative `.sha256` sidecars beside each output.

The current 16 MiB `uefi-ntfs.img` contains the unsigned x64 UEFI:NTFS loader and EfiFs NTFS driver. Repeat builds on Ubuntu 24.04 with MinGW-w64 GCC 13 and `SOURCE_DATE_EPOCH=315532800` produced the following SHA-256 values.

| MinGW thread model | Helper image SHA-256 |
| --- | --- |
| Win32 | `a8d7a37226a6b45a8c36f4e8a0c51bc9d832c7c5770c05071385e8132eda4e37` |
| POSIX | `756240016b0e07325a9165a372f7755dee90bdf5b8525240a8f5d4ffa76c3166` |

Earlier helpers had different contents.

- The unsigned 1.1.1 helper lacked the NTFS driver. Its SHA-256 was `941943fc6cc686ab8ca7fe129004146a68cc943d8b34644de0d8f5ec8f8514c3`.
- The legacy signed x64 helper pinned by `UefiNtfsSecureBootVerifier` had SHA-256 `72683fa1250eeea772d3399277b434d4e55ba8dd0dc926e52d817e701fc2eb9e`.

### FreeDOS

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
