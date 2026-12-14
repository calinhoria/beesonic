# Third-party components

| Component | Used in | License |
|---|---|---|
| [NewPipeExtractor](https://github.com/TeamNewPipe/NewPipeExtractor) v0.26.5, patched for older Android (`tv/newpipe-patch`, jar in `tv/localrepo`) | TV | GPL-3.0 |
| AndroidX, Jetpack Compose, Media3 | phone, TV | Apache-2.0 |
| Kotlin and kotlinx.coroutines | phone, TV | Apache-2.0 |
| OkHttp | phone, TV | Apache-2.0 |
| Coil | phone, TV | Apache-2.0 |
| ZXing core (QR codes) | TV | Apache-2.0 |
| [projectM](https://github.com/projectM-visualizer/projectm) 4.1.8, built into `libbeesonicviz.so` by `tv/native/build.sh` | TV | LGPL-2.1 |
| MilkDrop presets (`tv/app/src/main/assets/milkdrop` and `milkdrop-full`), by the authors named in each file name | TV | as shared by their authors with MilkDrop and projectM |
| Edo SZ font by Vic Fieger (`tv/app/src/main/assets/fonts`, lyric videos) | TV | freeware; terms to be confirmed |
| Fish models (angelfish, betta, fancy goldfish, koi, silver arowana) from [Polyy.AI's 3D Fish Pack](https://polyyai.itch.io/3d-fish-pack), low-poly version, AI-assisted; repacked by `tv/tools/model_pack.py` (`tv/app/src/main/assets/aqua`) | TV | CC0-1.0 |
| Aquarium rocks, sunken branches, plants and gravel picture from [Poly Haven](https://polyhaven.com): rock_moss_set_01 and 02, namaqualand_boulder_05, dry_branches_medium_01, dead_quiver_branch_01, fern_02, anthurium_botany_01, calathea_orbifolia_01, nettle_plant, shrub_sorrel_01, ganges_river_pebbles; made lighter and recoloured by `tv/tools/tank_pack.py` (`tv/app/src/main/assets/aqua/tank`) | TV | CC0-1.0 |
| Londrina Solid, Patrick Hand SC, Anton, Yanone Kaffeesatz, Jost, Oswald, Baloo 2, Montserrat, Barlow Condensed, Quicksand, Raleway, Doto, Dancing Script, Figtree and Comfortaa fonts, from Google Fonts (`tv/app/src/main/assets/fonts`, lyric videos and now playing presets) | TV | OFL-1.1, texts beside them |
| Spectrum ring, size pulse, shake and particles of [js.nation](https://github.com/caseif/js.nation) by Max Roncace and Nathan Cook, ported to Kotlin (`tv/app/src/main/java/com/beesonic/tv/viz/Pulse.kt` and `Specks.kt`, the Bee Nation preset) | TV | LGPL-2.1, used here under the GPL-3.0 (LGPL-2.1 section 3) |
| Art of the story, painted, tiled floor and water lyric videos, the Christmas room preset and the Bee Nation emblem (`tv/story`, `tv/paint`, `tv/tiles`, `tv/pool`, `tv/xmas`, `tv/app/src/main/assets/emblem`), generated with ChatGPT images for BeeSonic | TV | part of BeeSonic |
| Lyrics from [LRCLIB](https://lrclib.net), fetched by the server and kept in its database | server | as published by LRCLIB |
| desugar_jdk_libs | TV | GPL-2.0 with Classpath Exception |
| Stack Blur algorithm by Mario Klingemann (`BlurTransformation.kt`) | TV | MIT |
| [htmx](https://htmx.org) (`web/static/htmx.min.js`) | server | 0BSD |
| Tailwind CSS (generated `app.css`) | server | MIT |
| coder/websocket | server | ISC |
| dhowden/tag | server | BSD-2-Clause |
| fsnotify, golang.org/x, modernc.org/sqlite | server | BSD-3-Clause |
| Nunito (outlines in the wordmark) | design | SIL OFL 1.1 |

Optional tools installed separately for YouTube: yt-dlp (Unlicense), ytmusicapi (MIT), mutagen (GPL-2.0+), ffmpeg
(LGPL/GPL).

The modified NewPipeExtractor's source is the upstream tag plus the changes made by `tv/newpipe-patch/PatchNewPipe.java`.

projectM is linked statically into `libbeesonicviz.so`. Its source is the release tarball named in `tv/native/build.sh`
(checked by its SHA-256) with the changes in `tv/native/projectm.patch` applied, so the library can be rebuilt, or
relinked with a changed projectM, by running that script. The patch lets the app hand presets images (the song's cover,
title and lyric line) and values (`song1`…`song48`), lets the app draw a preset's picture itself (to lay more over it),
and sends shader errors to the Android log.
