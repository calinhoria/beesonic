#!/usr/bin/env bash
# Builds libbeesonicbelviz.so, the BelViz engine and the app's bridge to it, and copies BelViz's presets into the app's
# assets. MilkDrop presets are not played by it: projectM does that (build-projectm.sh). Its result is kept in the repository, so building the app needs neither Rust nor the NDK.
#
#   tv/native/build.sh
#
# Needs Rust with the targets aarch64-linux-android and armv7-linux-androideabi, NDK 27, and the belviz folder beside
# beesonic (its presets are taken from BELVIZ_PRESETS, else from its presets/themes).
set -euo pipefail

here="$(cd "$(dirname "$0")" && pwd)"
app="$here/../app/src/main"
presets="${BELVIZ_PRESETS:-$here/../../../belviz/presets/themes}"
sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Library/Android/sdk}}"
ndk="${ANDROID_NDK:-$(ls -d "$sdk"/ndk/27.* 2>/dev/null | sort -V | tail -1)}"
[ -d "$ndk" ] || { echo "No NDK 27 in $sdk/ndk: set ANDROID_NDK" >&2; exit 1; }
bin="$(ls -d "$ndk"/toolchains/llvm/prebuilt/*/bin | head -1)"

export CARGO_TARGET_DIR="${TMPDIR:-/tmp}/beesonicbelviz-build"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$bin/aarch64-linux-android26-clang"
export CARGO_TARGET_ARMV7_LINUX_ANDROIDEABI_LINKER="$bin/armv7a-linux-androideabi26-clang"
export RUSTFLAGS="-Clink-arg=-Wl,-z,max-page-size=16384"
export ANDROID_NDK_HOME="$ndk" ANDROID_NDK_ROOT="$ndk"
cargo build --release --locked --manifest-path "$here/belviz/Cargo.toml" \
  --target aarch64-linux-android --target armv7-linux-androideabi

for pair in arm64-v8a:aarch64-linux-android armeabi-v7a:armv7-linux-androideabi; do
  mkdir -p "$app/jniLibs/${pair%%:*}"
  cp "$CARGO_TARGET_DIR/${pair##*:}/release/libbeesonicbelviz.so" "$app/jniLibs/${pair%%:*}/"
  echo "${pair%%:*}: $(du -h "$app/jniLibs/${pair%%:*}/libbeesonicbelviz.so" | cut -f1)"
done
rsync -a --delete --exclude .DS_Store "$presets/" "$app/assets/belviz/"
# The picture shown for a song without a cover lies a folder above the presets: an app's presets have it beside them.
if [ -f "$presets/../fire-cover.png" ]; then
  cp "$presets/../fire-cover.png" "$app/assets/belviz/"
  perl -pi -e 's#"\.\./fire-cover\.png"#"fire-cover.png"#' "$app"/assets/belviz/*.belviz
fi
# The front panels, for a display in an amplifier.
rsync -a --delete --exclude .DS_Store "$presets/../panels/" "$app/assets/panels/"
# The high-end scenes, each with its own program for the graphics chip.
rsync -a --delete --exclude .DS_Store "$presets/../scenes/" "$app/assets/scenes/"
if grep -l '"\.\./' "$app"/assets/belviz/*.belviz "$app"/assets/panels/*.belviz "$app"/assets/scenes/*.belviz; then echo "these read files outside the presets' folder" >&2; exit 1; fi
echo "presets: $(find "$app/assets/belviz" -maxdepth 1 -name '*.belviz' | wc -l | tr -d ' ')"
