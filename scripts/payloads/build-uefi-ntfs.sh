#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=common.sh
source "$SCRIPT_DIR/common.sh"

for tool in git make tar dd mkfs.vfat mcopy mmd touch x86_64-w64-mingw32-gcc; do
  need "$tool"
done

src="$PAYLOAD_ROOT/sources/uefi-ntfs"
efifs="$PAYLOAD_ROOT/sources/efifs"
out_file="$PAYLOAD_ROOT/out/assets/payloads/uefi/uefi-ntfs.img"
image_size_kib="${RUFID_UEFI_NTFS_IMAGE_KIB:-16384}"
export SOURCE_DATE_EPOCH=315532800 TZ=UTC

if [[ -n "${RUFID_EFI_DRIVER_DIR:-}" ]]; then
  echo "Remove RUFID_EFI_DRIVER_DIR. Rufid now builds its NTFS driver from pinned source." >&2
  exit 1
fi
if [[ ! -e "$src/gnu-efi/.git" || ! -e "$efifs/gnu-efi/.git" || ! -e "$efifs/grub/.git" ]]; then
  fetch_uefi_sources
fi

# Export the pinned trees into an empty directory. Never pick up a stale EFI
# binary, a dirty checkout or patches from an earlier driver build.
tmp_dir="$(mktemp -d)"
trap 'rm -rf "$tmp_dir"' EXIT
export_tree() {
  mkdir -p "$3"
  git -C "$1" archive "$2" | tar -xf - -C "$3"
}
boot_src="$tmp_dir/uefi-ntfs"
driver_src="$tmp_dir/efifs"
boot_gnu_efi="$(git -C "$src" rev-parse "$UEFI_NTFS_REF:gnu-efi")"
driver_gnu_efi="$(git -C "$efifs" rev-parse "$EFIFS_REF:gnu-efi")"
grub="$(git -C "$efifs" rev-parse "$EFIFS_REF:grub")"
export_tree "$src" "$UEFI_NTFS_REF" "$boot_src"
export_tree "$src/gnu-efi" "$boot_gnu_efi" "$boot_src/gnu-efi"
export_tree "$efifs" "$EFIFS_REF" "$driver_src"
export_tree "$efifs/gnu-efi" "$driver_gnu_efi" "$driver_src/gnu-efi"
export_tree "$efifs/grub" "$grub" "$driver_src/grub"

# Use EfiFs's own GNU-EFI build patches and compile just its read-only NTFS driver.
git -C "$driver_src/grub" apply --no-index ../0001-GRUB-fixes.patch
git -C "$driver_src/gnu-efi" apply --no-index ../0001-gnu-efi-fixes.patch
# Upstream's version check only strips -win32. Debian also ships -posix.
version="$(x86_64-w64-mingw32-gcc -dumpversion)"
IFS=. read -r major minor _ <<<"${version%%-*}"
make_args=(ARCH=x64 CROSS_COMPILE=x86_64-w64-mingw32- GCCVERSION="$major" GCCMINOR="${minor:-0}")
make -j1 -C "$boot_src" "${make_args[@]}"
# Keep EfiFs from embedding the absolute build path in GRUB_FILE.
make -j1 -C "$driver_src" "${make_args[@]}" DRIVER_MAKEFILE=../Make.common FILESYSTEMS=ntfs

bootloader="$boot_src/boot.efi"
driver="$driver_src/src/ntfs_x64.efi"
touch -c -d "@$SOURCE_DATE_EPOCH" "$bootloader" "$driver"

image="$tmp_dir/uefi-ntfs.img"
dd if=/dev/zero of="$image" bs=1024 count="$image_size_kib" status=none
mkfs_args=(-F 16 -n UEFI_NTFS -i 52554649)
if mkfs.vfat --help 2>&1 | grep -- '--invariant' >/dev/null; then
  mkfs_args+=(--invariant)
fi
mkfs.vfat "${mkfs_args[@]}" "$image" >/dev/null
mmd -i "$image" ::/EFI ::/EFI/BOOT ::/EFI/RUFUS
mcopy -m -i "$image" "$bootloader" ::/EFI/BOOT/BOOTX64.EFI
mcopy -m -i "$image" "$driver" ::/EFI/RUFUS/NTFS_X64.EFI

python_bin="${PYTHON:-}"
if [[ -z "$python_bin" ]]; then
  if command -v python3 >/dev/null 2>&1; then
    python_bin=python3
  else
    python_bin=python
  fi
fi
"$python_bin" "$SCRIPT_DIR/normalize-fat-timestamps.py" "$image"
bash "$SCRIPT_DIR/../verify/check-uefi-ntfs.sh" "$image" "$bootloader" "$driver"

mkdir -p "$(dirname "$out_file")"
mv "$image" "$out_file"
write_sha256_sidecar "$out_file"
cat > "$out_file.source.txt" <<EOF
Source: $UEFI_NTFS_REPO
Ref: $UEFI_NTFS_REF
GNU-EFI: $boot_gnu_efi
Driver: $EFIFS_REPO
Driver ref: $EFIFS_REF
Driver GNU-EFI: $driver_gnu_efi
Driver GRUB: $grub
EFI/BOOT/BOOTX64.EFI: $(sha256_file "$bootloader")
EFI/RUFUS/NTFS_X64.EFI: $(sha256_file "$driver")
SOURCE_DATE_EPOCH: $SOURCE_DATE_EPOCH
Output: payloads/uefi/uefi-ntfs.img
EOF

echo "Built $out_file"
