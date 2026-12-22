#!/usr/bin/env bash
# Builds the MilkDrop packs' native library, libbeesonicviz.so (projectM with projectm.patch applied, and the
# app's JNI bridge), for the TV app.
# The result is committed under app/src/main/jniLibs, so building the app itself needs no NDK; run this only to change
# the projectM version or viz.cpp.
#
#   ANDROID_HOME=~/Library/Android/sdk tv/native/build-projectm.sh
#
# Needs the Android NDK (r27 is what it was built with) and CMake 3.22 or newer.
set -euo pipefail

PROJECTM_VERSION=4.1.8
PROJECTM_SHA256=f72135e8b8e5fd807f908537255b41ac7ba4830309265e830cb756535487239e
ABIS=(arm64-v8a armeabi-v7a)

here="$(cd "$(dirname "$0")" && pwd)"
out="$here/../app/src/main/jniLibs"
sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Library/Android/sdk}}"
ndk="${ANDROID_NDK:-$(ls -d "$sdk"/ndk/27.* 2>/dev/null | sort -V | tail -1)}"
[ -d "$ndk" ] || { echo "No NDK 27 in $sdk/ndk: set ANDROID_NDK" >&2; exit 1; }
cmake="$(ls -d "$sdk"/cmake/*/bin/cmake 2>/dev/null | sort -V | tail -1)"
cmake="${cmake:-$(command -v cmake)}"
strip="$(ls "$ndk"/toolchains/llvm/prebuilt/*/bin/llvm-strip | head -1)"

work="${TMPDIR:-/tmp}/beesonicviz-build"
mkdir -p "$work"
tarball="$work/libprojectM-$PROJECTM_VERSION.tar.gz"
if [ ! -f "$tarball" ]; then
  curl -fsSL -o "$tarball" "https://github.com/projectM-visualizer/projectm/releases/download/v$PROJECTM_VERSION/libprojectM-$PROJECTM_VERSION.tar.gz"
fi
echo "$PROJECTM_SHA256  $tarball" | shasum -a 256 -c - >/dev/null || { echo "projectM tarball checksum mismatch" >&2; rm -f "$tarball"; exit 1; }
# A fresh copy each time, with BeeSonic's changes (projectm.patch: song images and values for presets) on top.
src="$work/libprojectM-$PROJECTM_VERSION"
rm -rf "$src"
tar -xzf "$tarball" -C "$work"
patch -d "$src" -p1 --forward --silent < "$here/projectm.patch" || { echo "projectm.patch does not apply to projectM $PROJECTM_VERSION" >&2; exit 1; }

for abi in "${ABIS[@]}"; do
  build="$work/build-$abi"
  "$cmake" -S "$here" -B "$build" -G "Unix Makefiles" \
    -DCMAKE_TOOLCHAIN_FILE="$ndk/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI="$abi" -DANDROID_PLATFORM=android-26 -DANDROID_STL=c++_static \
    -DCMAKE_BUILD_TYPE=Release -DPROJECTM_SRC="$src" >/dev/null
  "$cmake" --build "$build" --target beesonicviz -j "$(getconf _NPROCESSORS_ONLN)" >/dev/null
  mkdir -p "$out/$abi"
  "$strip" --strip-unneeded -o "$out/$abi/libbeesonicviz.so" "$build/libbeesonicviz.so"
  echo "$abi: $(du -h "$out/$abi/libbeesonicviz.so" | cut -f1)"
done
