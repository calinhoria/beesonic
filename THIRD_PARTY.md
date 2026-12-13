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
(checked by its SHA-256), so the library can be rebuilt, or relinked with a changed projectM, by running that script.
