#!/bin/sh
# Checks .milk presets' shaders and per-frame code with projectM's own parsers, on this computer, the way the TV will
# read them.
# Usage: tools/presetlint.sh [preset.milk ...]   (default: the lyric video pack)
# Needs the projectM source that native/build.sh unpacks: set PROJECTM_SRC, or it is looked for next to build.sh's.
set -e
here=$(cd "$(dirname "$0")" && pwd)
src=${PROJECTM_SRC:?set PROJECTM_SRC to the unpacked projectM 4.1.8 source}
out=${TMPDIR:-/tmp}/beesonic-presetlint
if ! [ "$out" -nt "$here/presetlint.cpp" ]; then
  objects=$out.objects
  mkdir -p "$objects"
  for c in "$src"/vendor/projectm-eval/projectm-eval/*.c "$src"/vendor/projectm-eval/projectm-eval/api/*.c; do
    cc -O1 -w -I"$src/vendor/projectm-eval" -I"$src/vendor/projectm-eval/projectm-eval" -c "$c" -o "$objects/$(basename "$c" .c).o"
  done
  c++ -std=c++17 -O1 -w -I"$src/vendor/hlslparser/src" -I"$src/vendor/projectm-eval" "$here/presetlint.cpp" \
    "$src"/vendor/hlslparser/src/*.cpp "$objects"/*.o -o "$out"
fi
[ $# -gt 0 ] || set -- "$here"/../app/src/main/assets/milkdrop-song/*.milk
header=$src/src/libprojectM/MilkdropPreset/Shaders/PresetShaderHeaderGlsl330.inc
command -v glslc >/dev/null || { echo "glslc not found: the GLSL itself is not compiled" >&2; exec "$out" "$header" "$@"; }
glsl=$(mktemp -d "${TMPDIR:-/tmp}/presetlint-glsl.XXXXXX")
trap 'rm -rf "$glsl"' EXIT
read_=0
PRESETLINT_GLSL=$glsl "$out" "$header" "$@" || read_=1
bad=0
for f in "$glsl"/*.frag; do
  # The version line has to come first; the preset's name was written above it.
  name=$(head -n 1 "$f")
  sed -e 1d -e 's/#version 300 es/#version 310 es/' "$f" > "$f.es"
  if ! log=$(glslc -fshader-stage=fragment --target-env=opengl -fauto-map-locations -fauto-bind-uniforms -o /dev/null "$f.es" 2>&1); then
    echo "${name#// }: the GLSL does not compile" >&2
    echo "$log" | head -n 5 >&2
    bad=$((bad + 1))
  fi
done
[ "$bad" = 0 ] && echo "glsl ok" || echo "glsl FAILED $bad" >&2
[ "$read_" = 0 ] && [ "$bad" = 0 ]
