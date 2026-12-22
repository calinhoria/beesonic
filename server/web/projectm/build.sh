#!/bin/sh
# Builds projectM for the browser into the folder given. Needs Emscripten and CMake.
#   server/web/projectm/build.sh OUTPUT_FOLDER
set -eu
[ $# -eq 1 ] || { sed -n '2,3p' "$0"; exit 2; }
here="$(cd "$(dirname "$0")" && pwd)"
work="${TMPDIR:-/tmp}/beesonic-projectm-web"
emcmake cmake -S "$here" -B "$work" -DCMAKE_BUILD_TYPE=Release >/dev/null
cmake --build "$work" --target projectm_web --parallel
mkdir -p "$1"
cp "$work/projectm_web.js" "$work/projectm_web.wasm" "$here/projectm.js" "$1/"
ls -l "$1"
