#!/bin/sh
# Checks .milk presets' shaders with projectM's own HLSL parser, on this computer, the way the TV will read them.
# Usage: tools/presetlint.sh [preset.milk ...]   (default: the lyric video pack)
# Needs the projectM source that native/build.sh unpacks: set PROJECTM_SRC, or it is looked for next to build.sh's.
set -e
here=$(cd "$(dirname "$0")" && pwd)
src=${PROJECTM_SRC:?set PROJECTM_SRC to the unpacked projectM 4.1.8 source}
out=${TMPDIR:-/tmp}/beesonic-presetlint
[ "$out" -nt "$here/presetlint.cpp" ] || c++ -std=c++17 -O1 -w -I"$src/vendor/hlslparser/src" "$here/presetlint.cpp" "$src"/vendor/hlslparser/src/*.cpp -o "$out"
[ $# -gt 0 ] || set -- "$here"/../app/src/main/assets/milkdrop-song/*.milk
exec "$out" "$src/src/libprojectM/MilkdropPreset/Shaders/PresetShaderHeaderGlsl330.inc" "$@"
