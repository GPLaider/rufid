#!/usr/bin/env bash
set -euo pipefail

if [[ $# -ne 1 ]]; then
  echo "Usage: $0 <tag>" >&2
  exit 2
fi

TAG="$1"
if [[ ! "$TAG" =~ ^[A-Za-z0-9][A-Za-z0-9._-]*$ ]]; then
  echo "Invalid tag: $TAG" >&2
  exit 2
fi

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_ROOT="$(cd "$SCRIPT_DIR/../.." && pwd)"
PAYLOAD_ROOT="$PROJECT_ROOT/payloads"
LOCK_FILE="$PAYLOAD_ROOT/payloads.lock"

if [[ ! -f "$LOCK_FILE" ]]; then
  echo "Missing lock file: $LOCK_FILE" >&2
  exit 1
fi

# shellcheck disable=SC1090
source "$LOCK_FILE"

fail() {
  echo "$*" >&2
  exit 1
}

verify_source() {
  local name="$1"
  local repo="$2"
  local pin="$3"

  [[ -e "$repo/.git" ]] || fail "Missing cloned repository for $name: $repo"

  local head expected
  head="$(git -C "$repo" rev-parse --verify HEAD)"
  expected="$(git -C "$repo" rev-parse --verify "${pin}^{commit}")"
  if [[ "$head" != "$expected" ]]; then
    fail "Commit mismatch for $name: HEAD=$head expected=$expected pin=$pin"
  fi
}

sha256_file() {
  sha256sum "$1" | awk '{print $1}'
}

TMP_DIR="$(mktemp -d)"
trap 'rm -rf "$TMP_DIR"' EXIT

ROOT_NAME="Rufid-${TAG}"
STAGE="$TMP_DIR/$ROOT_NAME"
mkdir -p "$STAGE"

ROOT_ARCHIVE="$PROJECT_ROOT/Rufid-${TAG}-source.tar.gz"
ROOT_CHECKSUM="${ROOT_ARCHIVE}.sha256"

S="$PAYLOAD_ROOT/sources"
UEFI="$S/uefi-ntfs"
GNU_EFI="$UEFI/gnu-efi"
EFIFS="$S/efifs"
WIMLIB="$S/wimlib"
NTFS3G="$S/ntfs-3g"
SEVENZIP_ANDROID="$S/7-Zip-JBinding-4Android"
FREEDOS_TREE="$PAYLOAD_ROOT/out/source-provenance/freedos/source-tree"

verify_source uefi-ntfs "$UEFI" "$UEFI_NTFS_REF"
verify_source efifs "$EFIFS" "$EFIFS_REF"
verify_source wimlib "$WIMLIB" "$WIMLIB_REF"
verify_source ntfs-3g "$NTFS3G" "$NTFS3G_REF"
verify_source 7-Zip-JBinding-4Android "$SEVENZIP_ANDROID" "$SEVENZIP_JBINDING_ANDROID_REF"

verify_gitlink() {
  local parent="$1" path="$2" entry mode type commit
  entry="$(git -C "$parent" ls-tree HEAD -- "$path")"
  read -r mode type commit _ <<<"$entry"
  [[ "$mode $type" == "160000 commit" ]] || fail "Missing gitlink: $parent/$path"
  verify_source "$path" "$parent/$path" "$commit"
}

verify_gitlink "$UEFI" gnu-efi
verify_gitlink "$EFIFS" gnu-efi
verify_gitlink "$EFIFS" grub

UEFI_COMMIT="$(git -C "$UEFI" rev-parse HEAD)"
GNU_EFI_COMMIT="$(git -C "$GNU_EFI" rev-parse HEAD)"
WIMLIB_COMMIT="$(git -C "$WIMLIB" rev-parse HEAD)"
NTFS3G_COMMIT="$(git -C "$NTFS3G" rev-parse HEAD)"
SEVENZIP_ANDROID_COMMIT="$(git -C "$SEVENZIP_ANDROID" rev-parse HEAD)"

FREECOM_REL="BASE__freecom/SOURCE/FREECOM/SOURCES.ZIP"
KERNEL_REL="BASE__kernel/SOURCE/KERNEL/SOURCES.ZIP"
FDISK_REL="BASE__fdisk/SOURCE/FDISK/SOURCES.ZIP"
FREECOM_SRC="$FREEDOS_TREE/$FREECOM_REL"
KERNEL_SRC="$FREEDOS_TREE/$KERNEL_REL"
FDISK_SRC="$FREEDOS_TREE/$FDISK_REL"
[[ -s "$FREECOM_SRC" ]] || fail "Missing or empty FreeCOM source archive: $FREECOM_SRC"
[[ -s "$KERNEL_SRC" ]] || fail "Missing or empty FreeDOS kernel source archive: $KERNEL_SRC"
[[ -s "$FDISK_SRC" ]] || fail "Missing or empty Free FDISK source archive: $FDISK_SRC"
FREECOM_SHA256="$(sha256_file "$FREECOM_SRC")"
KERNEL_SHA256="$(sha256_file "$KERNEL_SRC")"
FDISK_SHA256="$(sha256_file "$FDISK_SRC")"

UPSTREAM="$STAGE/upstream"
mkdir -p "$UPSTREAM"

git -C "$PROJECT_ROOT" archive --format=tar HEAD | tar -xf - -C "$STAGE"

mkdir -p "$UPSTREAM/uefi-ntfs"
git -C "$UEFI" archive --format=tar HEAD | tar -xf - -C "$UPSTREAM/uefi-ntfs"

mkdir -p "$UPSTREAM/uefi-ntfs/gnu-efi"
git -C "$GNU_EFI" archive --format=tar HEAD | tar -xf - -C "$UPSTREAM/uefi-ntfs/gnu-efi"

mkdir -p "$UPSTREAM/efifs"
git -C "$EFIFS" archive --format=tar HEAD -- . ':(exclude)tests' | tar -xf - -C "$UPSTREAM/efifs"
mkdir -p "$UPSTREAM/efifs/gnu-efi" "$UPSTREAM/efifs/grub"
git -C "$EFIFS/gnu-efi" archive --format=tar HEAD | tar -xf - -C "$UPSTREAM/efifs/gnu-efi"
git -C "$EFIFS/grub" archive --format=tar HEAD -- . ':(exclude)tests' | tar -xf - -C "$UPSTREAM/efifs/grub"

mkdir -p "$UPSTREAM/wimlib"
git -C "$WIMLIB" archive --format=tar HEAD -- . ':(exclude)tools/libFuzzer/xml_windows/corpus/dll' \
  | tar -xf - -C "$UPSTREAM/wimlib"

mkdir -p "$UPSTREAM/ntfs-3g"
git -C "$NTFS3G" archive --format=tar HEAD | tar -xf - -C "$UPSTREAM/ntfs-3g"

mkdir -p "$UPSTREAM/7-Zip-JBinding-4Android"
git -C "$SEVENZIP_ANDROID" archive --format=tar HEAD -- . \
  ':(exclude)gradle/wrapper/gradle-wrapper.jar' \
  ':(exclude)sevenzipjbinding/src/androidTest' \
  ':(exclude)sevenzipjbinding/src/main/cpp/p7zip/CPP/ANDROID/Lzham/obj' \
  ':(exclude)sevenzipjbinding/src/main/cpp/p7zip/Utils/CPUTest/PipeLen/MemLat' \
  ':(exclude)sevenzipjbinding/src/main/cpp/p7zip/check/test' \
  ':(exclude)sevenzipjbinding/src/main/cpp/p7zip/contrib/gzip-like_CLI_wrapper_for_7z/check/files.tar' \
  ':(exclude)sevenzipjbinding/src/main/cpp/test/JavaTests/lib' \
  | tar -xf - -C "$UPSTREAM/7-Zip-JBinding-4Android"

mkdir -p "$UPSTREAM/freedos/BASE__freecom/SOURCE/FREECOM"
cp -- "$FREECOM_SRC" "$UPSTREAM/freedos/$FREECOM_REL"

mkdir -p "$UPSTREAM/freedos/BASE__kernel/SOURCE/KERNEL"
cp -- "$KERNEL_SRC" "$UPSTREAM/freedos/$KERNEL_REL"

# BOOTNORM.ASM is self-contained. The nested FDISK ZIP also ships old
# svarlang object files unrelated to the boot code.
FDISK_OUT="$UPSTREAM/freedos/BASE__fdisk/SOURCE/FDISK"
mkdir -p "$FDISK_OUT"
unzip -p "$FDISK_SRC" BOOTNORM.ASM > "$FDISK_OUT/BOOTNORM.ASM"
[[ -s "$FDISK_OUT/BOOTNORM.ASM" ]] || fail "Missing Free FDISK MBR source"
cp -- "$PAYLOAD_ROOT/out/assets/licenses/FreeDOS-FDISK-LSM.txt" "$FDISK_OUT/fdisk.lsm"
cp -- "$PAYLOAD_ROOT/out/assets/licenses/FreeDOS-kernel-COPYING.txt" "$FDISK_OUT/COPYING"

cat > "$UPSTREAM/README.txt" <<EOF
Rufid release source package

This package contains pinned upstream source trees for inspection and local
modification. The scripts in this repository fetch the pinned repositories and
apply local changes during staging. To build a modified version, apply your
changes in the staging scripts or the source trees they use.

Upstream source commits recorded in this package
UEFI_NTFS=$UEFI_COMMIT
GNU_EFI=$GNU_EFI_COMMIT (gitlink from uefi-ntfs)
EFIFS=$EFIFS_REF
EFIFS_GNU_EFI=$(git -C "$EFIFS" rev-parse HEAD:gnu-efi)
EFIFS_GRUB=$(git -C "$EFIFS" rev-parse HEAD:grub)
WIMLIB=$WIMLIB_COMMIT
NTFS3G=$NTFS3G_COMMIT
SEVENZIP_JBINDING_ANDROID=$SEVENZIP_ANDROID_COMMIT

FreeDOS source input archives copied from payloads/out/source-provenance/freedos/source-tree
upstream/freedos/$FREECOM_REL sha256=$FREECOM_SHA256
upstream/freedos/$KERNEL_REL sha256=$KERNEL_SHA256

Free FDISK input: $FDISK_REL sha256=$FDISK_SHA256
Only BOOTNORM.ASM is needed from that ZIP. The source, package notice and
GPLv2 text are under upstream/freedos/BASE__fdisk/SOURCE/FDISK/. Assemble
with nasm -f bin BOOTNORM.ASM -o bootnorm.bin in that directory. The first
440 bytes match the beginning of freedos.img. Rufid fills in the disk
signature and partition table when assembling the image.

The files under upstream/ are unmodified copies of the pinned original
repositories. Read payloads/payloads.lock for the authoritative pinned
repositories and commit references.

The EfiFs and GRUB trees omit tests/ (including filesystem test images). The two
patches in its root are applied to its GRUB and GNU-EFI submodules by
scripts/payloads/build-uefi-ntfs.sh before compiling the x64 NTFS driver.

The wimlib tree omits the binary test fixture tools/libFuzzer/xml_windows/corpus/dll.

The 7-Zip-JBinding-4Android reference tree omits the following non-runtime paths.
gradle/wrapper/gradle-wrapper.jar
sevenzipjbinding/src/androidTest
sevenzipjbinding/src/main/cpp/p7zip/CPP/ANDROID/Lzham/obj (old Android objects and dependency files)
sevenzipjbinding/src/main/cpp/p7zip/Utils/CPUTest/PipeLen/MemLat (compiled CPU test)
sevenzipjbinding/src/main/cpp/p7zip/check/test (upstream test binary and data files)
sevenzipjbinding/src/main/cpp/p7zip/contrib/gzip-like_CLI_wrapper_for_7z/check/files.tar (upstream test archive)
sevenzipjbinding/src/main/cpp/test/JavaTests/lib (prebuilt jars used only by legacy native tests)

The Android fork contains upstream RAR-related sources but the build removes
those CMake entries.

Build-only OpenWatcom and the unused separate sevenzipjbinding source are referenced
by payloads/payloads.lock but are not included in this archive.
EOF

COMMIT_TIME="$(git -C "$PROJECT_ROOT" log -1 --format=%ct HEAD)"

(
  cd "$PROJECT_ROOT"
  TZ=UTC LC_ALL=C tar \
    --sort=name \
    --mtime="@${COMMIT_TIME}" \
    --owner=0 \
    --group=0 \
    --numeric-owner \
    --mode='u=rwX,go=rX' \
    -C "$TMP_DIR" \
    -cf - "$ROOT_NAME" \
    | gzip -n -c > "$ROOT_ARCHIVE"
  sha256sum "Rufid-${TAG}-source.tar.gz" > "Rufid-${TAG}-source.tar.gz.sha256"
)

echo "Created $ROOT_ARCHIVE and $ROOT_CHECKSUM"
