#!/usr/bin/env bash
# Install the SDK packages the emulator job needs, trying up to 3 times.
#
# The runner image sometimes fails to unpack a system image
# ("Error on ZipFile unknown archive") and the emulator then cannot open
# port 5554. A second sdkmanager run usually succeeds, so a failed try
# removes the partial image and tries again.
#
# Usage: install_sdk_packages.sh [package ...]
# Env: ANDROID_HOME or ANDROID_SDK_ROOT (SDK folder), SDKMANAGER (sdkmanager path).
set -uo pipefail

SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [ -z "$SDK" ]; then
  echo "install_sdk_packages: ANDROID_HOME or ANDROID_SDK_ROOT is not set" >&2
  exit 2
fi

SDKMANAGER="${SDKMANAGER:-$SDK/cmdline-tools/latest/bin/sdkmanager}"
if [ ! -x "$SDKMANAGER" ]; then
  echo "install_sdk_packages: sdkmanager not found at $SDKMANAGER" >&2
  exit 2
fi

if [ "$#" -gt 0 ]; then
  PACKAGES=("$@")
else
  PACKAGES=("platform-tools" "emulator" "system-images;android-30;default;x86_64")
fi

# Accept the licenses before the first try; a hang on the license prompt looks the
# same as a download fault from outside, and its exit code is not a download result.
IMAGE_GLOB="$SDK/system-images/android-30/*/*/system.img"
MAX_TRIES=3
LOG="$(mktemp -t sdkmanager.XXXXXX.log)"
trap 'rm -f "$LOG"' EXIT

# Accept the licenses before the first try; a hang on the license prompt looks the
# same as a download fault from outside, and its exit code is not a download result.
yes | "$SDKMANAGER" --licenses >"$LOG" 2>&1 || true

for ((try = 1; try <= MAX_TRIES; try++)); do
  echo "SDK package install, try $try of $MAX_TRIES"
  if "$SDKMANAGER" "${PACKAGES[@]}" </dev/null >"$LOG" 2>&1 \
    && compgen -G "$IMAGE_GLOB" > /dev/null; then
    echo "SDK packages installed: ${PACKAGES[*]}"
    exit 0
  fi
  echo "Try $try failed. sdkmanager output:"
  cat "$LOG" >&2
  # A half unpacked image stops the next try from succeeding.
  rm -rf "$SDK/system-images/android-30"
  rm -rf "$SDK/.temp" "$SDK/.knownPackages"
done

echo "install_sdk_packages: SDK packages not installed after $MAX_TRIES tries: ${PACKAGES[*]}" >&2
exit 1
