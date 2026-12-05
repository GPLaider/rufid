#!/usr/bin/env bash
# Verify bundled .so payloads use 16 KiB (0x4000) ELF LOAD alignment,
# required by Android 15+ devices with 16 KiB page sizes.
#
# Usage:
#   scripts/verify/check-native-page-alignment.sh [dir-or-apk ...]
#
# With no arguments, scans payloads/out/jniLibs. An .apk argument is
# scanned by listing its lib/ entries through unzip.
set -euo pipefail

REQUIRED_ALIGN=16384

fail=0
checked=0

check_so() {
  local name="$1" file="$2"
  local bad
  bad="$(readelf -lW "$file" 2>/dev/null \
    | awk '$1 == "LOAD" && strtonum($NF) % '"$REQUIRED_ALIGN"' != 0 { print $NF }')"
  if [[ -n "$bad" ]]; then
    echo "FAIL $name: LOAD alignment ${bad//$'\n'/ }(need 0x$(printf %x "$REQUIRED_ALIGN"))" >&2
    fail=1
  else
    checked=$((checked + 1))
    echo "ok   $name"
  fi
}

check_dir() {
  local dir="$1"
  while IFS= read -r -d '' so; do
    check_so "${so#"$dir"/}" "$so"
  done < <(find "$dir" -type f -name '*.so' -print0 | sort -z)
}

check_apk() {
  local apk="$1" tmp
  tmp="$(mktemp -d)"
  trap 'rm -rf "$tmp"' RETURN
  unzip -qo "$apk" 'lib/*' -d "$tmp"
  check_dir "$tmp"
}

if ! command -v readelf >/dev/null 2>&1; then
  echo "readelf not found (install binutils or use NDK llvm-readelf)." >&2
  exit 2
fi

targets=("$@")
if [[ ${#targets[@]} -eq 0 ]]; then
  targets=("payloads/out/jniLibs")
fi

for target in "${targets[@]}"; do
  if [[ -d "$target" ]]; then
    check_dir "$target"
  elif [[ -f "$target" && "$target" == *.apk ]]; then
    check_apk "$target"
  elif [[ -f "$target" && "$target" == *.so ]]; then
    check_so "$target" "$target"
  else
    echo "SKIP $target (not a directory, .so, or .apk)" >&2
  fi
done

if [[ "$checked" -eq 0 ]]; then
  echo "No .so files found to check." >&2
  exit 2
fi

if [[ "$fail" -ne 0 ]]; then
  echo "Some native libraries are not 16 KiB page aligned." >&2
  exit 1
fi

echo "All $checked native libraries are 16 KiB page aligned."
