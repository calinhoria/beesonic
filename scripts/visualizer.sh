#!/bin/sh
# Makes the visualizer folder of a server: the browser's BelViz engine and its themes. Put it beside the database
# (BEESONIC_DATA/visualizer), or point BEESONIC_VISUALIZER at it.
#   scripts/visualizer.sh BELVIZ_WEB_FOLDER OUTPUT_FOLDER
# BELVIZ_WEB_FOLDER is what BelViz's web/build.sh made.
set -eu
[ $# -eq 2 ] || { sed -n '2,5p' "$0"; exit 2; }
themes="$(cd "$(dirname "$0")/.." && pwd)/tv/app/src/main/assets/belviz"
mkdir -p "$2"
for f in belviz.js belviz_web.js belviz_web_bg.wasm; do
	cp "$1/$f" "$2/"
	gzip -9 -n -c "$1/$f" >"$2/$f.gz"
done
rsync -a --delete --exclude .DS_Store "$themes/" "$2/themes/"
du -sh "$2"
