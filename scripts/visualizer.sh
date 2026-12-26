#!/bin/sh
# Makes the visualizer folder of a server: the browser's engines, BelViz and projectM, and their presets. Put it beside
# the database (BEESONIC_DATA/visualizer), or point BEESONIC_VISUALIZER at it.
#   scripts/visualizer.sh BELVIZ_WEB_FOLDER PROJECTM_WEB_FOLDER OUTPUT_FOLDER
# The first two are what BelViz's web/build.sh and server/web/projectm/build.sh made.
set -eu
[ $# -eq 3 ] || { sed -n '2,5p' "$0"; exit 2; }
presets="$(cd "$(dirname "$0")/.." && pwd)/tv/app/src/main/assets"
mkdir -p "$3"
for f in "$1/belviz.js" "$1/belviz_web.js" "$1/belviz_web_bg.wasm" "$2/projectm.js" "$2/projectm_web.js" "$2/projectm_web.wasm"; do
	cp "$f" "$3/"
	gzip -9 -n -c "$f" >"$3/${f##*/}.gz"
done
rsync -a --delete --exclude .DS_Store "$presets/belviz/" "$3/themes/"
rsync -a --delete --exclude .DS_Store "$presets/panels/" "$3/panels/"
# BelViz's scenes for fast graphics cards and its party themes; web/build.sh puts them beside its engine.
for pack in scenes party; do rsync -a --delete --exclude .DS_Store "$1/$pack/" "$3/$pack/"; done
for pack in milkdrop milkdrop-full; do rsync -a --delete --exclude .DS_Store "$presets/$pack/" "$3/$pack/"; done
du -sh "$3"
