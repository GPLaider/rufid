#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=common.sh
source "$SCRIPT_DIR/common.sh"

need git

fetch_uefi_sources

clone_pinned "$WIMLIB_REPO" "$WIMLIB_REF" "$PAYLOAD_ROOT/sources/wimlib"
clone_pinned "$NTFS3G_REPO" "$NTFS3G_REF" "$PAYLOAD_ROOT/sources/ntfs-3g"
clone_pinned "$SEVENZIP_JBINDING_REPO" "$SEVENZIP_JBINDING_REF" "$PAYLOAD_ROOT/sources/sevenzipjbinding"
clone_pinned "$SEVENZIP_JBINDING_ANDROID_REPO" "$SEVENZIP_JBINDING_ANDROID_REF" "$PAYLOAD_ROOT/sources/7-Zip-JBinding-4Android"

cat > "$PAYLOAD_ROOT/sources/SOURCE_LOCK_SUMMARY.txt" <<EOF
UEFI_NTFS_REF=$UEFI_NTFS_REF
EFIFS_REF=$EFIFS_REF
EFIFS_GNU_EFI_REF=$(git -C "$PAYLOAD_ROOT/sources/efifs" rev-parse HEAD:gnu-efi)
EFIFS_GRUB_REF=$(git -C "$PAYLOAD_ROOT/sources/efifs" rev-parse HEAD:grub)
WIMLIB_REF=$WIMLIB_REF
NTFS3G_REF=$NTFS3G_REF
NTFS3G_TAG=$NTFS3G_TAG
SEVENZIP_JBINDING_REF=$SEVENZIP_JBINDING_REF
SEVENZIP_JBINDING_ANDROID_REF=$SEVENZIP_JBINDING_ANDROID_REF
OPENWATCOM_REF=$OPENWATCOM_REF
EOF

echo "Fetched pinned payload sources under $PAYLOAD_ROOT/sources"
