# Third-party components

| Component | Used in | License |
|---|---|---|
| [NewPipeExtractor](https://github.com/TeamNewPipe/NewPipeExtractor) v0.26.5, patched for older Android (`tv/newpipe-patch`, jar in `tv/localrepo`) | TV | GPL-3.0 |
| AndroidX, Jetpack Compose, Media3 | phone, TV | Apache-2.0 |
| Kotlin and kotlinx.coroutines | phone, TV | Apache-2.0 |
| OkHttp | phone, TV | Apache-2.0 |
| Coil | phone, TV | Apache-2.0 |
| ZXing core (QR codes) | TV | Apache-2.0 |
| BelViz, built into `libbeesonicbelviz.so` by `tv/native/build.sh`, with [wgpu and naga](https://github.com/gfx-rs/wgpu) and the other Rust crates in `tv/native/belviz/Cargo.lock` | TV | crates: MIT, Apache-2.0 and similar, each as it states |
| [BelViz](https://github.com/calinhoria/belviz), projectM 4.1.8 (static), [Tauri](https://tauri.app) and the other Rust crates in `desktop/src-tauri/Cargo.lock`, with the TV's presets | desktop | BelViz: GPL-3.0; projectM: LGPL-2.1; crates: MIT, Apache-2.0, MPL-2.0 and similar, each as it states |
| [projectM](https://github.com/projectM-visualizer/projectm) 4.1.8, built into `libbeesonicviz.so` by `tv/native/build-projectm.sh` | TV | LGPL-2.1 |
| projectM 4.1.8, built into `projectm_web.wasm` by `server/web/projectm/build.sh` with [Emscripten](https://emscripten.org), for the server's visualizer folder | server | LGPL-2.1; Emscripten: MIT |
| MilkDrop presets (`tv/app/src/main/assets/milkdrop` and `milkdrop-full`), by the authors named in each file name | TV | as shared by their authors with MilkDrop and projectM |
| Berkshire Swash, Bungee, Caveat Brush, Cinzel Decorative, Forum, Lobster, Michroma, Milonga, Modak, New Rocker, Pacifico, Pirata One, Protest Revolution, Racing Sans One, Righteous, Rubik Wet Paint, Saira Stencil One, Sedgwick Ave Display, Tilt Neon, Uncial Antiqua and VT323 fonts, from Google Fonts (`tv/app/src/main/assets/belviz`) | TV | OFL-1.1, texts beside them |
| Afacad Flux, Albert Sans, Anton, Archivo, Bangers, Barlow Condensed, Big Shoulders, Bricolage Grotesque, Caveat Brush, Chakra Petch, DM Sans, Doto, DSEG7, Epilogue, Familjen Grotesk, Figtree, Funnel Display, Gabarito, Gantari, Geist, Geologica, Golos Text, Hanken Grotesk, Host Grotesk, IBM Plex Mono, Instrument Sans, Jersey 10, Jersey 15, Jost, Kumbh Sans, Lato, League Spartan, M PLUS 1 Code, Manrope, Montserrat, Mulish, Nunito, Nunito Sans, Onest, Orbitron, Outfit, Overpass, Oxanium, Plus Jakarta Sans, Poppins, Public Sans, Quicksand, Red Hat Display, Reddit Sans, Rethink Sans, Rubik, Saira, Schibsted Grotesk, Sora, Unbounded, Urbanist, Wix Madefor Display and Work Sans fonts, some changed and renamed (`tv/app/src/main/assets/panels`) | TV | OFL-1.1, texts beside them |
| Pictures of the visualizer presets (`tv/app/src/main/assets/belviz`, `panels` and the woods in `scenes/oldradio`), generated with ChatGPT images | TV | part of BeeSonic |
| Temperature from [Open-Meteo](https://open-meteo.com), and the place of an internet address from [ipwho.is](https://ipwho.is) | server, TV | CC BY 4.0; as published by ipwho.is |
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

projectM is linked statically into `libbeesonicviz.so`. Its source is the release tarball named in
`tv/native/build-projectm.sh` (checked by its SHA-256) with the changes in `tv/native/projectm.patch` applied, so the
library can be rebuilt, or relinked with a changed projectM, by running that script. The browser's `projectm_web.wasm`
is the same release unchanged, rebuilt or relinked with `server/web/projectm/build.sh`.
