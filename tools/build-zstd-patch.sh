#!/usr/bin/env bash
# Rebuilds app/src/main/jniLibs/<abi>/libzstdpatch.so from the zstd release, so the bundled
# library can be reproduced and its checksums checked. Requires cmake and the Android NDK.
#
# Usage: tools/build-zstd-patch.sh <ndk-dir> [zstd-version]
#   <ndk-dir>      the NDK that has build/cmake/android.toolchain.cmake
#   zstd-version   defaults to 1.5.7
#
# Downloads the zstd source into a throwaway folder, builds the four Android ABIs with 16 KB
# segments, strips them and writes them into app/src/main/jniLibs. Prints the sha256 of each.
set -euo pipefail

NDK=${1:?usage: tools/build-zstd-patch.sh <ndk-dir> [zstd-version]}
VERSION=${2:-1.5.7}
HERE=$(cd -P "$(dirname "$0")/.." && pwd)
CPP="$HERE/app/src/main/cpp"
WORK=$(mktemp -d "${TMPDIR:-/tmp}/zstdpatch.XXXXXX")

command -v cmake >/dev/null || { echo "cmake is required" >&2; exit 2; }
[ -f "$NDK/build/cmake/android.toolchain.cmake" ] || { echo "no android.toolchain.cmake under $NDK" >&2; exit 2; }

curl -fsSL -o "$WORK/zstd.tar.gz" \
  "https://github.com/facebook/zstd/releases/download/v$VERSION/zstd-$VERSION.tar.gz"
tar -xzf "$WORK/zstd.tar.gz" -C "$WORK"

STRIP="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip"
for abi in arm64-v8a armeabi-v7a x86 x86_64; do
  cmake -S "$CPP" -B "$WORK/build-$abi" \
    -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI="$abi" -DANDROID_PLATFORM=21 \
    "-DZSTD_SOURCE_DIR=$WORK/zstd-$VERSION/lib" >/dev/null
  cmake --build "$WORK/build-$abi" -j"$(nproc)" >/dev/null
  mkdir -p "$HERE/app/src/main/jniLibs/$abi"
  "$STRIP" -o "$HERE/app/src/main/jniLibs/$abi/libzstdpatch.so" \
    "$WORK/build-$abi/libzstdpatch.so"
  sha256sum "$HERE/app/src/main/jniLibs/$abi/libzstdpatch.so"
done
echo "zstd $VERSION rebuilt into app/src/main/jniLibs"
