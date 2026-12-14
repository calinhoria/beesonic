#!/bin/sh
# Compiles the engine's shaders (assets/engine) on this computer with glslc, so a mistake shows before the TV does.
set -e
here=$(cd "$(dirname "$0")" && pwd)
command -v glslc >/dev/null || { echo "glslc not found" >&2; exit 1; }
out=$(mktemp -d "${TMPDIR:-/tmp}/enginelint.XXXXXX")
trap 'rm -rf "$out"' EXIT
bad=0
for f in "$here"/../app/src/main/assets/engine/*.vert "$here"/../app/src/main/assets/engine/*.frag; do
  stage=vertex
  case "$f" in *.frag) stage=fragment ;; esac
  # glslc reads ES from 310 on; what is written is 300.
  sed 's/#version 300 es/#version 310 es/' "$f" > "$out/shader"
  # As it is, for the leaves cut out by their picture (CUT), and for what the tank hides (HIDDEN).
  # The room's: each surface KIND, with what the app can leave out of it.
  builds="PLAIN CUT HIDDEN"
  case "$f" in */room.*) builds="PLAIN SOLID NOFLOOR LITE $(seq -f KIND=%g 0 15)" ;; esac
  for cut in $builds; do
    if ! log=$(glslc -D$cut -fshader-stage=$stage --target-env=opengl -fauto-map-locations -fauto-bind-uniforms -o /dev/null "$out/shader" 2>&1); then
      echo "$(basename "$f") $cut: $log" >&2
      bad=$((bad + 1))
    fi
  done
done
[ "$bad" = 0 ] && echo "ok" || { echo "FAILED $bad" >&2; exit 1; }
