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
  local out msg
  if ! out="$(readelf -lW "$file" 2>/dev/null)"; then
    echo "FAIL $name: readelf failed to parse $file" >&2
    fail=1
    return
  fi
  if [[ -z "$out" ]]; then
    echo "FAIL $name: readelf produced no output for $file" >&2
    fail=1
    return
  fi
  # Portable awk: no strtonum/gawk extensions, handles hex and decimal alignments
  # from both GNU readelf and NDK llvm-readelf. Fails closed on malformed or missing LOAD rows.
  if ! msg="$(
    awk -v req="$REQUIRED_ALIGN" '
      function hexval(s,    i, n, c, d, v) {
        n = length(s)
        if (n == 0) return -1
        v = 0
        for (i = 1; i <= n; i++) {
          c = substr(s, i, 1)
          if (c >= "0" && c <= "9") d = c + 0
          else if (c >= "a" && c <= "f") d = index("abcdef", c) + 9
          else if (c >= "A" && c <= "F") d = index("ABCDEF", c) + 9
          else return -1
          v = v * 16 + d
        }
        return v
      }
      function parse_uint(s,    v) {
        if (s ~ /^0[xX][0-9a-fA-F]+$/) {
          v = hexval(substr(s, 3))
        } else if (s ~ /^[0-9]+$/) {
          v = s + 0
        } else {
          return -1
        }
        return v
      }
      function is_uint(s) {
        return s ~ /^(0[xX][0-9a-fA-F]+|[0-9]+)$/
      }
      $1 == "LOAD" {
        rows++
        if (NF < 7) {
          print "malformed LOAD program header (too few fields): " $0
          bad = 1
          next
        }
        for (i = 2; i <= 6; i++) {
          if (!is_uint($i)) {
            print "malformed LOAD program header (bad field " i "): " $0
            bad = 1
            next
          }
        }
        a = $NF
        v = parse_uint(a)
        if (v < 0) {
          print "malformed LOAD alignment (" a "): " $0
          bad = 1
        } else if (v <= 0 || v % req != 0) {
          print "LOAD alignment " a " (need 0x" sprintf("%x", req) "): " $0
          bad = 1
        }
      }
      END {
        if (rows == 0) {
          print "no LOAD program headers found"
          exit 2
        }
        if (bad) exit 1
      }
    ' <<<"$out"
  )"; then
    echo "FAIL $name: ${msg//$'\n'/; } ($file)" >&2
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
