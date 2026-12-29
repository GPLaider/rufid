#!/usr/bin/env bash
set -euo pipefail

if [[ $# != 1 && $# != 3 ]]; then
  echo "Usage: $0 <helper.img> [<boot.efi> <ntfs_x64.efi>]" >&2
  exit 2
fi

image="$1"
tmp_dir="$(mktemp -d)"
trap 'rm -rf "$tmp_dir"' EXIT
export LC_ALL=C

check_efi() {
  local path="$1" subsystem="$2" expected="$3"
  local actual="$tmp_dir/${path##*/}"
  mcopy -i "$image" "::/$path" "$actual"
  if [[ -n "$expected" ]]; then
    cmp "$expected" "$actual"
  fi
  local headers
  headers="$(x86_64-w64-mingw32-objdump -p "$actual")"
  if ! grep -F 'file format pei-x86-64' <<<"$headers" >/dev/null ||
     ! grep -E "^Subsystem[[:space:]]+0*${subsystem}[[:space:]]" <<<"$headers" >/dev/null; then
    echo "$path must be an x64 EFI binary with PE subsystem 0x$subsystem." >&2
    exit 1
  fi
}

# These are the removable-media entry point and the exact fallback driver
# path used by UEFI:NTFS when the firmware has no built-in NTFS support.
check_efi EFI/BOOT/BOOTX64.EFI a "${2:-}"
check_efi EFI/RUFUS/NTFS_X64.EFI b "${3:-}"
echo "Verified x64 EFI application and NTFS boot service driver in $image"
