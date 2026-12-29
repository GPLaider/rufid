# Third Party Notices

Rufid is licensed under the GNU General Public License version 3 or later (GPL-3.0-or-later).
The full license text is in `LICENSE` and in the APK at `assets/licenses/GPL-3.0.txt`.
Rufid and bundled components are provided without warranty, express or implied.

For builds made by the current release workflow, visit
https://github.com/GPLaider/rufid/releases
Pick the tag matching the installed Rufid version.
`Rufid-v<version>-source.tar.gz` contains application source, local patches, build scripts, and pinned upstream native inputs in `upstream/` including UEFI:NTFS/GNU-EFI, EfiFs/GRUB, NTFS-3G, wimlib, the Android 7-Zip-JBinding fork and FreeDOS kernel/FreeCOM source zips.
Build toolchains including OpenWatcom are separate prerequisites.
`scripts/payloads/package-release-source.sh` creates source companions.
For source access to prior versions, also see each matching tag and `payloads/payloads.lock`.

## libusboid

Rufid builds libusboid from the vendored source in `vendor/libusboid/`.

Upstream https://github.com/GPLaider/libusboid/tree/273832e717576467fa910adf313d706e7d604907

Commit `273832e717576467fa910adf313d706e7d604907`

Copyright (c) 2026 GPLaider.

Both modules use GPL-3.0-or-later.
The license text is `vendor/libusboid/LICENSE` and `assets/licenses/GPL-3.0.txt`.

On 2026-12-27 Rufid modified `UsbPipe.kt` and `ScsiBlockDevice.kt` to add the
`probeBeforeReset` option and remove a duplicate reset in `waitUntilReady`.
Rufid also added `RufidBotRegressionTest.kt` to the core tests.

On 2026-12-29 Rufid marked AndroidReadQueue, AndroidWriteRequest and their
AndroidUsbPipe callbacks with @RequiresApi(28). AndroidX Annotation 1.11.0
is a compile-only dependency of libusboid-android.

Corresponding source is the vendored `vendor/libusboid/` tree and the upstream URL and commit above.

## Kotlin standard library

The Kotlin standard library is packaged in the APK under the Apache License 2.0.

License text https://www.apache.org/licenses/LICENSE-2.0

Embedded license text `assets/licenses/Apache-2.0.txt`

Source https://github.com/JetBrains/kotlin

Corresponding source is the upstream URL above.

## Build dependencies

- Android SDK USB Host APIs
- JetBrains annotations, packaged through Kotlin runtime metadata
- Android Gradle Plugin
- JUnit 4.13.2, test only and not packaged in the app APK
- Robolectric 4.18.1, test only and not packaged in the app APK
- AndroidX Test libraries, test only and not packaged in the app APK
- Python Pillow, build host only for artwork resizing

## Project artwork

- `artwork/source/rufid-usb-android.png` is user-provided project artwork used to generate launcher, Fastlane, README, and repository preview images.

## Conditional payloads

Payload binaries are not committed to the source repository.
They are built into `payloads/out/` and packaged only when payload packaging is enabled.
When staged payloads are packaged, this notice is staged as `assets/licenses/THIRD_PARTY_NOTICES.txt` and unmodified upstream license files are staged under `assets/licenses/`.
License staging is implemented in `scripts/payloads/stage-licenses.sh` and called once after all payload builds by `scripts/fdroid/stage-source-payloads.sh`.

### UEFI:NTFS

Upstream https://github.com/pbatard/uefi-ntfs.git

Tag `v2.8`

Commit `42de94dce5a0be68aab4e410494bb9d986dbcac4`

UEFI:NTFS is built from the pinned helper source by `scripts/payloads/build-uefi-ntfs.sh`.
The source carries GNU GPL version 2 license text in `payloads/sources/uefi-ntfs/LICENSE.txt`, staged as `assets/licenses/uefi-ntfs-LICENSE.txt`.
The `boot.c` source carries GNU GPL version 2 or later notices.

The build script runs `make` with `SOURCE_DATE_EPOCH=315532800`, creates a FAT16 `uefi-ntfs.img` with `mkfs.vfat`, copies the loader and driver, normalizes FAT timestamps with `scripts/payloads/normalize-fat-timestamps.py`, and writes a SHA-256 sidecar.
No signing step is in the build script.

Corresponding source is the uefi-ntfs source at the URL and commit above, its GNU-EFI submodule below, and the build script in this repository.

### EfiFs and GRUB

Rufid builds the read-only x64 NTFS boot service driver from [EfiFs v1.13](https://github.com/pbatard/EfiFs/tree/0f1b63b92f61f23fe17697d24df7164f1d13fa1f).
The pinned GRUB submodule is [f10ad08fa2a02dce95774c1b5caee38254b30531](https://gitlab.freedesktop.org/gnu-grub/grub/-/tree/f10ad08fa2a02dce95774c1b5caee38254b30531).
The build applies the upstream EfiFs patches `0001-GRUB-fixes.patch` and `0001-gnu-efi-fixes.patch` to the two submodules before compiling the NTFS target.
The resulting `EFI/RUFUS/NTFS_X64.EFI` is separate from the Android NTFS-3G tools.

The EfiFs and GRUB GPL v3 texts are staged as `efifs-LICENSE.txt` and `grub-COPYING.txt`. The source files carry individual copyright and license notices.
The release source archive includes the driver, both patches and both submodule source trees under `upstream/efifs/`. The EfiFs and GRUB test directories are omitted.

### GNU-EFI

GNU-EFI is the uefi-ntfs submodule pinned at commit `8a45cdb08cfb9653fc5a2fb659487d04a8af4f45`.

GNU-EFI uses multiple licenses per file.
The root `LICENSE` in `payloads/sources/uefi-ntfs/gnu-efi/` assigns GPL-2.0-or-later or BSD-3-Clause to the top, apps, gnuefi, docs, and licenses directories and BSD-3-Clause to the inc and lib directories.
See `gnu-efi-LICENSE.txt` for authoritative file-specific terms, including the special case for `inc/subst/elf.h`.
EDK II derived code is noted as BSD-3-Clause-Patent in `licenses/LICENSE.edk2`.

Staged files under `assets/licenses/` are `gnu-efi-LICENSE.txt`, `gnu-efi-LICENSE-BSD-3-Clause.txt`, `gnu-efi-LICENSE-GPL-2.0-or-later.txt`, `gnu-efi-LICENSE-GPL-3.0-or-later.txt`, `gnu-efi-LICENSE-LGPL-3.0-or-later.txt`, `gnu-efi-LICENSE-edk2.txt`, and `gnu-efi-LICENSE-efilib.txt`.

EfiFs pins a second GNU-EFI source tree at `3cf072ace613e4459a0308b06309f4072cf4aa36`. Both source trees are in the release archive.
License staging checks that the two GNU-EFI revisions have identical license texts before sharing the files listed above.

### NTFS-3G

Upstream https://github.com/tuxera/ntfs-3g.git

Tag `2026.7.7`

Commit `d327833ec1d5eb1358b6f2c37139f10a3460944d`

Rufid builds NTFS-3G `mkntfs` and static `libntfs-3g` from the pinned source with `scripts/payloads/build-ntfs3g-android.sh`.
The script links static `libntfs-3g` into `app/src/main/cpp/rufid_ntfs_stream.c` to produce `librufidntfsstream.so` and packages `mkntfs` as `librufidmkntfs.so`.
The build uses no FUSE and no prebuilt NTFS-3G runtime.
Local build changes configure with `--disable-shared`, `--enable-static`, `--disable-ntfs-3g`, `--disable-crypto`, `--disable-quarantined`, `--without-uuid`, and `--without-hd`, and generate `configure` with `autogen.sh`.
`app/src/main/cpp/rufid_ntfs_stream.c` is a Rufid local source file.

Upstream license files are `payloads/sources/ntfs-3g/COPYING` with GNU GPL version 2 text and `payloads/sources/ntfs-3g/COPYING.LIB` with GNU Library GPL version 2 text.
NTFS-3G source headers carry GPL version 2 or later notices.
Staged files are `ntfs-3g-COPYING.txt` and `ntfs-3g-COPYING.LIB.txt` under `assets/licenses/`.

Corresponding source is NTFS-3G at the URL and commit above, `app/src/main/cpp/rufid_ntfs_stream.c`, and the build script in this repository.

### wimlib

Upstream https://github.com/ebiggers/wimlib.git

Tag `v1.14.5`

Payload lock pin `77e0e2b4896e462a7ec21f59d2092ee4df2d94f4`

The upstream `v1.14.5` tag object resolves to commit `cd5e231c348c255ae5088873b5a66ee0eb96fa07`.

Rufid builds libwim from the pinned source with `scripts/payloads/build-wimlib-android.sh` and links the Rufid JNI wrapper `app/src/main/cpp/rufid_wim_jni.c` into `librufidwim.so`.
Local changes in the build script patch `include/wimlib/glob.h` with `__ANDROID__` glob definitions, patch `src/unix_apply.c` with `RUFID_ANDROID_SKIP_FUTIMES` on Android, and configure with `--disable-static`, `--without-ntfs-3g`, `--without-fuse`, `--without-libcrypto`, and `--without-xml`.

License files are `payloads/sources/wimlib/COPYING`, `payloads/sources/wimlib/COPYING.GPLv3`, and `payloads/sources/wimlib/COPYING.LGPL`, staged as `wimlib-COPYING.txt`, `wimlib-COPYING.GPLv3.txt`, and `wimlib-COPYING.LGPL.txt` under `assets/licenses/`.
`COPYING` states GPLv3-or-later terms for wimlib and an additional LGPLv2.1-or-later option for libwim where not prohibited by a third-party license.
The Rufid Android build uses `--without-ntfs-3g`.

Corresponding source is wimlib at the URL and pinned revision above, `app/src/main/cpp/rufid_wim_jni.c`, and the build script in this repository.

### 7-Zip-JBinding and p7zip

Upstream Java and native source https://github.com/borisbrodski/sevenzipjbinding.git at commit `85d4923741aa85a5c90a6f69c1207c172a49ffa4`

Upstream Android fork https://github.com/omicronapps/7-Zip-JBinding-4Android.git at tag `Release-16.02-2.03` and commit `875f38aac441f41e6eb693177e020e97971dca97`

The separate `sevenzipjbinding` checkout is fetched during the build but is unused. The Android fork is the actual source input.

Rufid builds the Android native library and AAR from the pinned Android fork with `scripts/payloads/build-sevenzipjbinding-android.sh`.
Local changes in the build script update the Android Gradle Plugin from `8.11.2` to `8.13.2`, set `compileSdkVersion` and `targetSdkVersion` to `36`, set `ndkVersion` from the installed NDK, write `local.properties`, and remove RAR and unRAR native source entries from `sevenzipjbinding/CMakeLists.txt` before building.
The RAR source inputs in `Archive/Rar`, `Compress/Rar`, and `Crypto/Rar` are removed from the CMake list and are not built.

`payloads/sources/7-Zip-JBinding-4Android/LICENSE` is GNU LGPL version 2.1.
The p7zip source is GNU LGPL version 2.1 or later for non-RAR components as stated in `p7zip/DOC/License.txt` and `p7zip/DOC/copying.txt`.
The p7zip Lzham directory includes an MIT license file in `p7zip/CPP/7zip/Compress/Lzham/LICENSE`.
Root `License.txt` and p7zip `DOC/License.txt` state that GNU LGPL plus unRAR restriction applies to `CPP/7zip/Compress/Rar*` files and GNU LGPL applies to all other files.
Those RAR inputs are removed from the CMake list and are not built in this project.

Staged files under `assets/licenses/` are `7-Zip-JBinding-4Android-LICENSE.txt`, `7-Zip-JBinding-4Android-7zip-License.txt`, `7-Zip-JBinding-4Android-p7zip-COPYING.txt`, `p7zip-DOC-License.txt`, `p7zip-DOC-copying.txt`, and `p7zip-Lzham-LICENSE.txt`.
Their original paths are under `payloads/sources/7-Zip-JBinding-4Android/`.

Corresponding source is the upstream Java and native source, the Android fork at the URL, tag, and commits above, and the build script in this repository.

### FreeDOS

Upstream package and source input https://www.ibiblio.org/pub/micro/pc-stuff/freedos/files/distributions/1.4/FD14-LiteUSB.zip

Archive SHA-256 `857dcd2ebf9d3d094320154db5fb5b830acba6fb98f981a95a0ca7ab3350338b`

Rufid builds the staged FreeDOS kernel, SYS, FAT boot sector, and FreeCOM from package source archives carried inside the official FreeDOS 1.4 LiteUSB archive.
The archive is used as package and source input.
The first sector of `freedos.img` contains the Free FDISK 1.4.3 boot code
from `BASE/fdisk.zip` in that same source input. Free FDISK is maintained by
Bernd Boeckmann and credits Brian E. Reifsnyder and Bernd Boeckmann.
Its package metadata identifies GNU GPL version 2. The package notice is
staged as `assets/licenses/FreeDOS-FDISK-LSM.txt` alongside the GPL version 2
text in `FreeDOS-kernel-COPYING.txt`. The release source includes the original
`BOOTNORM.ASM` from `SOURCE/FDISK/SOURCES.ZIP`, the package notice and the
GPL version 2 text. NASM assembles this source, and Rufid fills the disk ID
and one active FAT16 partition entry in the resulting sector.

`scripts/payloads/build-freedos-from-source.sh` extracts the package set, verifies source entries with `scripts/payloads/audit-freedos-package-sources.py`, expands sources with `scripts/payloads/prepare-freedos-source-build.py`, patches the SYS makefile link command to add `-fe=sys.com`, substitutes a fixed build timestamp for the kernel, SYS and FreeCOM version strings, builds with OpenWatcom, and assembles the image with `scripts/payloads/assemble-freedos-image.py`.

FreeDOS kernel license text is `payloads/build/freedos-source-build/components/BASE__kernel/kernel/COPYING`, staged as `assets/licenses/FreeDOS-kernel-COPYING.txt`.
FreeCOM license text is `payloads/build/freedos-source-build/components/BASE__freecom/freecom/license`, staged as `assets/licenses/FreeDOS-FreeCOM-license.txt`.
Both files carry GNU GPL version 2 license text.

Corresponding source is the FreeDOS package sources extracted from the archive at the URL and SHA-256 above, the local build and source-preparation scripts in this repository, and the OpenWatcom build toolchain below.

### OpenWatcom

Upstream https://github.com/open-watcom/open-watcom-v2.git

Tag `2026-06-01-Build`

Commit `ec15f83f62ac025b0be76d34d608f18a6c59da20`

Rufid uses OpenWatcom as the source-build toolchain for FreeDOS.
The toolchain is used at build time and is not packaged in the APK.
No OpenWatcom license file is copied into the staged license set by `scripts/payloads/stage-licenses.sh`.

Corresponding source is the OpenWatcom repository at the URL and commit above.
