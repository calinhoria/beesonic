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
| Londrina Solid, Patrick Hand SC, Anton and Yanone Kaffeesatz fonts, from Google Fonts (`tv/app/src/main/assets/fonts`, lyric videos) | TV | OFL-1.1, texts beside them |
| Art of the story and painted lyric videos (`tv/story`, `tv/paint`), generated with ChatGPT images for BeeSonic | TV | part of BeeSonic |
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
title and lyric line) and sixteen values (`song1`…`song16`), and sends shader errors to the Android log.
