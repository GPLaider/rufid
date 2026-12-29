#!/usr/bin/env bash
# Print just the bin directory so callers can add it to PATH or GITHUB_PATH.
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
properties="$root/gradle/wrapper/gradle-wrapper.properties"
archive="$(sed -n 's|^distributionUrl=.*/||p' "$properties")"
checksum="$(sed -n 's/^distributionSha256Sum=//p' "$properties")"
if [[ ! "$archive" =~ ^gradle-[0-9]+\.[0-9]+(\.[0-9]+)?-bin\.zip$ ||
      ! "$checksum" =~ ^[0-9a-f]{64}$ ]]; then
  echo "Expected a stable Gradle binary distribution and SHA-256 in $properties." >&2
  exit 1
fi

base="${1:-$HOME/.local/share/rufid}"
mkdir -p "$base"
base="$(cd "$base" && pwd)"
tmp="$(mktemp -d "$base/.gradle-install.XXXXXXXX")"
trap 'rm -rf "$tmp"' EXIT
curl -fsSL --retry 3 -o "$tmp/$archive" "https://services.gradle.org/distributions/$archive"
printf '%s  %s\n' "$checksum" "$tmp/$archive" | sha256sum -c - >&2
unzip -q "$tmp/$archive" -d "$tmp"

name="${archive%-bin.zip}"
if [[ -d "$base/$name" ]]; then
  diff -qr --no-dereference "$tmp/$name" "$base/$name" >&2 || {
    echo "Existing $base/$name differs from the verified distribution." >&2
    exit 1
  }
else
  mv -T "$tmp/$name" "$base/$name"
fi
test -x "$base/$name/bin/gradle"
printf '%s\n' "$base/$name/bin"
