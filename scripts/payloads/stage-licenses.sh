#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_ROOT="$(cd "$SCRIPT_DIR/../.." && pwd)"
PAYLOAD_ROOT="$PROJECT_ROOT/payloads"
OUT_DIR="$PAYLOAD_ROOT/out/assets/licenses"
NOTICES_SRC="$PROJECT_ROOT/THIRD_PARTY_NOTICES.md"

entries=(
  "$PAYLOAD_ROOT/sources/uefi-ntfs/LICENSE.txt|uefi-ntfs-LICENSE.txt"
  "$PAYLOAD_ROOT/sources/efifs/LICENSE|efifs-LICENSE.txt"
  "$PAYLOAD_ROOT/sources/efifs/grub/COPYING|grub-COPYING.txt"
  "$PAYLOAD_ROOT/sources/uefi-ntfs/gnu-efi/LICENSE|gnu-efi-LICENSE.txt"
  "$PAYLOAD_ROOT/sources/uefi-ntfs/gnu-efi/licenses/LICENSE.BSD-3-Clause|gnu-efi-LICENSE-BSD-3-Clause.txt"
  "$PAYLOAD_ROOT/sources/uefi-ntfs/gnu-efi/licenses/LICENSE.GPL-2.0-or-later|gnu-efi-LICENSE-GPL-2.0-or-later.txt"
  "$PAYLOAD_ROOT/sources/uefi-ntfs/gnu-efi/licenses/LICENSE.GPL-3.0-or-later|gnu-efi-LICENSE-GPL-3.0-or-later.txt"
  "$PAYLOAD_ROOT/sources/uefi-ntfs/gnu-efi/licenses/LICENSE.LGPL-3.0-or-later|gnu-efi-LICENSE-LGPL-3.0-or-later.txt"
  "$PAYLOAD_ROOT/sources/uefi-ntfs/gnu-efi/licenses/LICENSE.edk2|gnu-efi-LICENSE-edk2.txt"
  "$PAYLOAD_ROOT/sources/uefi-ntfs/gnu-efi/licenses/LICENSE.efilib|gnu-efi-LICENSE-efilib.txt"
  "$PAYLOAD_ROOT/sources/ntfs-3g/COPYING|ntfs-3g-COPYING.txt"
  "$PAYLOAD_ROOT/sources/ntfs-3g/COPYING.LIB|ntfs-3g-COPYING.LIB.txt"
  "$PAYLOAD_ROOT/sources/wimlib/COPYING|wimlib-COPYING.txt"
  "$PAYLOAD_ROOT/sources/wimlib/COPYING.GPLv3|wimlib-COPYING.GPLv3.txt"
  "$PAYLOAD_ROOT/sources/wimlib/COPYING.LGPL|wimlib-COPYING.LGPL.txt"
  "$PAYLOAD_ROOT/sources/7-Zip-JBinding-4Android/LICENSE|7-Zip-JBinding-4Android-LICENSE.txt"
  "$PAYLOAD_ROOT/sources/7-Zip-JBinding-4Android/License.txt|7-Zip-JBinding-4Android-7zip-License.txt"
  "$PAYLOAD_ROOT/sources/7-Zip-JBinding-4Android/sevenzipjbinding/src/main/cpp/COPYING|7-Zip-JBinding-4Android-p7zip-COPYING.txt"
  "$PAYLOAD_ROOT/sources/7-Zip-JBinding-4Android/sevenzipjbinding/src/main/cpp/p7zip/DOC/License.txt|p7zip-DOC-License.txt"
  "$PAYLOAD_ROOT/sources/7-Zip-JBinding-4Android/sevenzipjbinding/src/main/cpp/p7zip/DOC/copying.txt|p7zip-DOC-copying.txt"
  "$PAYLOAD_ROOT/sources/7-Zip-JBinding-4Android/sevenzipjbinding/src/main/cpp/p7zip/CPP/7zip/Compress/Lzham/LICENSE|p7zip-Lzham-LICENSE.txt"
  "$PAYLOAD_ROOT/build/freedos-source-build/components/BASE__kernel/kernel/COPYING|FreeDOS-kernel-COPYING.txt"
  "$PAYLOAD_ROOT/build/freedos-source-build/components/BASE__freecom/freecom/license|FreeDOS-FreeCOM-license.txt"
  "$PAYLOAD_ROOT/build/freedos-package-audit/PKG-INFO/fdisk.lsm|FreeDOS-FDISK-LSM.txt"
  "$NOTICES_SRC|THIRD_PARTY_NOTICES.txt"
)

for entry in "${entries[@]}"; do
  IFS='|' read -r src dest_name <<<"$entry"
  if [[ ! -f "$src" ]]; then
    echo "Missing required license file: $src" >&2
    exit 1
  fi
done

# Both pinned GNU-EFI revisions share these notices. Fail if they diverge.
gnu_efi="$PAYLOAD_ROOT/sources/uefi-ntfs/gnu-efi"
for path in "$gnu_efi"/{LICENSE,licenses/LICENSE.*}; do
  cmp "$path" "$PAYLOAD_ROOT/sources/efifs/gnu-efi/${path#"$gnu_efi/"}"
done

rm -rf "$OUT_DIR"
mkdir -p "$OUT_DIR"

for entry in "${entries[@]}"; do
  IFS='|' read -r src dest_name <<<"$entry"
  cp "$src" "$OUT_DIR/$dest_name"
done

echo "Staged license files under $OUT_DIR"
