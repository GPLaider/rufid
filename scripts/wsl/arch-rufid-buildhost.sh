#!/usr/bin/env bash
set -euo pipefail

if [[ "${EUID}" -ne 0 ]]; then
  if command -v sudo >/dev/null 2>&1; then
    exec sudo -E bash "$0" "$@"
  fi
  echo "Run this script as root, or install sudo first." >&2
  exit 1
fi

if ! command -v pacman >/dev/null 2>&1; then
  echo "This bootstrap expects Arch Linux with pacman." >&2
  exit 1
fi

echo "Initializing Arch package trust and updating base packages..."
pacman-key --init
pacman-key --populate archlinux
pacman -Sy --needed --noconfirm archlinux-keyring
pacman -Syu --needed --noconfirm

echo "Installing Rufid payload/build dependencies..."
pacman -S --needed --noconfirm \
  base-devel \
  bc \
  bison \
  git \
  curl \
  cpio \
  flex \
  wget \
  ca-certificates \
  unzip \
  zip \
  7zip \
  mtools \
  dosfstools \
  nasm \
  rsync \
  python \
  python-pillow \
  jdk21-openjdk \
  libgcrypt \
  libgpg-error \
  cmake \
  ninja \
  clang \
  llvm \
  lld \
  mingw-w64-gcc \
  make \
  autoconf \
  automake \
  libtool \
  pkgconf \
  patch \
  file \
  which \
  android-tools \
  shellcheck

cat <<'MSG'

Arch build host base is ready. From the Rufid project root, run as your usual user

  export JAVA_HOME=/usr/lib/jvm/java-21-openjdk
  gradle_bin="$(bash scripts/install-gradle.sh)"
  export PATH="$gradle_bin:$JAVA_HOME/bin:$PATH"

  bash scripts/wsl/install-android-ndk-r29.sh
  bash scripts/wsl/install-android-sdk-linux.sh
  export ANDROID_NDK_HOME=/opt/android/android-ndk-r29
  export ANDROID_HOME=/opt/android/sdk
  export ANDROID_SDK_ROOT="$ANDROID_HOME"
  bash scripts/fdroid/stage-source-payloads.sh

MSG
