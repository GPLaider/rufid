#!/usr/bin/env bash
set -euo pipefail

# Exercise the real Android writer on files, then boot them as QEMU USB disks.
# Requires the payload-enabled debug and androidTest APKs on a disposable AVD.
if [[ $# != 2 || ! "$1" =~ ^emulator-[0-9]+$ ]]; then
  echo "Usage: $0 emulator-<port> <new-results-directory>" >&2
  exit 2
fi
serial="$1"
out="$2"
script_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
code="$(realpath "${OVMF_CODE:-/usr/share/OVMF/OVMF_CODE.fd}")"
vars="$(realpath "${OVMF_VARS:-/usr/share/OVMF/OVMF_VARS.fd}")"
[[ -r "$code" && -r "$vars" ]] || { echo "Set OVMF_CODE and OVMF_VARS." >&2; exit 1; }

device() { adb -s "$serial" "$@"; }
if [[ "$(device shell getprop ro.kernel.qemu)" != 1 ]]; then
  echo "The selected device must be an Android emulator." >&2
  exit 1
fi

mkdir -- "$out"
cd "$out"
mkdir -p tree/EFI/BOOT tree/sources wim
x86_64-w64-mingw32-gcc -Os -ffreestanding -fno-stack-protector -mno-red-zone \
  -shared -nostdlib -s -Wl,--no-insert-timestamp,--subsystem,10,-e,efi_main \
  "$script_dir/efi-boot-marker.c" -o tree/EFI/BOOT/BOOTX64.EFI
echo "Synthetic Rufid boot fixture" > tree/bootmgr
cp tree/bootmgr wim/test.txt
wimlib-imagex capture wim tree/sources/install.wim TEST --compress=none
cp tree/sources/{install,boot}.wim
xorriso -as mkisofs -iso-level 3 -J -R -V RUFID_QA -o synthetic.iso tree
mkdir -p recovery/sources
cp -R tree/bootmgr tree/EFI recovery/
cp tree/sources/boot.wim recovery/sources/
xorriso -as mkisofs -iso-level 3 -J -R -V RUFID_PE -o recovery.iso recovery

# Only the EFI marker is executable. BCD and SDI are opaque test data.
mkdir -p winpe/boot winpe/sources winpe/EFI/Microsoft/Boot
cp -R tree/EFI/BOOT winpe/EFI/
cp tree/sources/boot.wim winpe/sources/
echo "BCD fixture" > winpe/EFI/Microsoft/Boot/BCD
echo "SDI fixture" > winpe/boot/boot.sdi
echo "Keep Unicode recovery filenames" > "winpe/sources/Récupération.txt"
genisoimage -input-charset utf-8 -udf -J -V RUFID_WINPE -o winpe.iso winpe
mkdir -p sstr/SSTR
cp -R winpe/EFI sstr/
cp winpe/boot/boot.sdi sstr/SSTR/
cp winpe/sources/boot.wim sstr/SSTR/Recovery11x64.wim
echo "Keep this recovery configuration" > "sstr/SSTR/Tools With Spaces.ini"
# The primary tree has only 8.3 aliases. The BCD and WIM need their Joliet names.
xorriso -as mkisofs -iso-level 1 -J -R -V RUFID_SSTR -o sstr.iso sstr

pkg=io.github.rufid
scratch="$(device shell run-as "$pkg" mktemp -d /data/user/0/$pkg/cache/boot.XXXXXXXX)"
[[ "$scratch" =~ ^/data/user/0/io\.github\.rufid/cache/boot\.[[:alnum:]]{8}$ ]] || exit 1
trap 'device shell run-as "$pkg" rm -rf "$scratch"' EXIT
for image in synthetic.iso recovery.iso winpe.iso sstr.iso; do
  device shell -T run-as "$pkg" tee "$scratch/$image" < "$image" >/dev/null
done

run_writer() {
  local mode=$1 image=$2 output=$3 expect_failure=$4 iso_hash
  iso_hash="$(sha256sum "$image" | cut -d ' ' -f1)"
  device shell am instrument -w -e class "$pkg.WindowsBackendImageInstrumentationTest" \
    -e mode "$mode" -e iso "$scratch/$image" -e expectedIsoSha256 "$iso_hash" \
    -e expectFailure "$expect_failure" \
    -e outputDir "$scratch" -e sizeBytes 536870912 \
    "$pkg.test/androidx.test.runner.AndroidJUnitRunner" | tee "$output.log"
  grep -F 'OK (1 test)' "$output.log" >/dev/null
  device exec-out run-as "$pkg" cat "$scratch/rufid-$mode.manifest.json" > "$output.manifest.json"
}

reject_before_write() {
  local mode=$1 image=$2 error=$3 prefix="${2%.iso}-$1"
  run_writer "$mode" "$image" "$prefix" true
  jq -e --arg error "java.lang.UnsupportedOperationException: $error" \
    '.status == "failed" and .physicalUsbOpened == false and .progress == [] and .error == $error' \
    "$prefix.manifest.json" >/dev/null
  echo "Rejected $image before writing ($mode)"
}

write_and_boot() {
  local mode=$1 image=$2 prefix=$3 expected rc
  run_writer "$mode" "$image" "$prefix" false
  # Most of the test disk is empty. Keep the ADB transfer small and verify the
  # decompressed bytes against the digest produced on the emulator.
  device exec-out run-as "$pkg" gzip -1 -c "$scratch/rufid-$mode.img" | gzip -dc > "$prefix.img"
  expected="$(jq -er 'select(.status == "success") | .outputSha256' "$prefix.manifest.json")"
  if [[ "$(sha256sum "$prefix.img" | cut -d ' ' -f1)" != "$expected" ]]; then
    echo "Image checksum mismatch for $mode after transfer." >&2
    exit 1
  fi
  device shell run-as "$pkg" rm "$scratch/rufid-$mode.img"

  cp "$vars" "$prefix.vars"
  rc=0
  timeout -k 2s 60s qemu-system-x86_64 -machine q35,accel=tcg -m 512 -smp 2 \
    -drive if=pflash,unit=0,format=raw,file="$code",readonly=on \
    -drive if=pflash,unit=1,format=raw,file="$prefix.vars" \
    -device qemu-xhci -drive if=none,id=testusb,format=raw,snapshot=on,file="$prefix.img" \
    -device usb-storage,drive=testusb,bootindex=1 -nic none -display none -monitor none \
    -serial "file:$prefix.serial" -no-reboot -debugcon "file:$prefix.marker" \
    -device isa-debug-exit,iobase=0xf4,iosize=4 || rc=$?
  # isa-debug-exit returns (42 << 1) | 1 when the marker runs.
  if [[ "$rc" != 85 ]] || ! grep -Fx 'RUFID-EFI-OK' "$prefix.marker" >/dev/null; then
    echo "Boot failed for $mode (exit $rc). See $prefix.serial and $prefix.marker." >&2
    exit 1
  fi
  if [[ "$mode" == ntfs-* ]]; then
    grep -Fi 'EfiFs ntfs driver' "$prefix.serial" >/dev/null || {
      echo "The firmware did not report loading the EfiFs NTFS driver." >&2
      exit 1
    }
  fi
  echo "Booted $image in $mode ($expected)"
}

for mode in fat32 ntfs-mbr ntfs-gpt; do
  for image in recovery.iso winpe.iso sstr.iso; do
    reject_before_write "$mode" "$image" "A Windows installer ISO is required."
  done
  write_and_boot "$mode" synthetic.iso "rufid-$mode"
done

for image in synthetic.iso recovery.iso; do
  reject_before_write winpe-fat32 "$image" "An x64 UEFI WinPE FAT32 ISO is required."
done
for tree in winpe sstr; do
  prefix="rufid-$tree-fat32"
  write_and_boot winpe-fat32 "$tree.iso" "$prefix"
  # First partition LBA at offset 454 of the MBR, 512-byte sectors.
  lba="$(od -An --endian=little -tu4 -j454 -N4 "$prefix.img")"
  while IFS= read -r -d '' file; do
    mcopy -i "$prefix.img@@$((lba * 512))" "::/${file#*/}" - | cmp - "$file"
  done < <(find "$tree" -type f -print0)
  echo "Verified the contents and paths of all $tree files"
done
