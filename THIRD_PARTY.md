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

## Models in the Christmas room 3D (TV)

From [Sketchfab](https://sketchfab.com), each under [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/). Changed
for BeeSonic: parts left out, triangles reduced, pictures shrunk and some recoloured (`tv/tools/room_pack.py`), and
packed into `tv/app/src/main/assets/room`.

| Model | Author |
|---|---|
| [Victorian Armchair](https://sketchfab.com/3d-models/none-8ab8caf90a0b4d47ac2dc7911febfa66) | Graham.Jolliffe |
| [Poinsettia](https://sketchfab.com/3d-models/none-fda7545725734682b119b3e29e948437) | thesidekick |
| [Wooden Bookcases with Books](https://sketchfab.com/3d-models/none-d0618ac16b2a4a87b9b6c7d5e6765626) | mtcollings |
| [Curtains](https://sketchfab.com/3d-models/none-e5b01c717dbd4244b861168eddd67375) | Starven38 |
| [Christmas Wreath](https://sketchfab.com/3d-models/none-8492d113a89d48d48363ca3082ec43b4) | xromosev |
| [Christmas Stockings Set | Crafted by jerovdl](https://sketchfab.com/3d-models/none-87e3532f880a4a208cd0236dac5bb937) | Jerovdl |
| [Golden Reindeer](https://sketchfab.com/3d-models/none-3cd06b8582854db1a7dbcdf803719c0f) | Sunshine-artshop |
| [Nutcracker](https://sketchfab.com/3d-models/none-bb182cd70cd244b291ba0e3020f132ce) | julialemke |
| [Stylized Toy Train](https://sketchfab.com/3d-models/none-7e6c696592ee4cb3b7fab42325420079) | Sasha.Vladyka |
| [Grandfather Clock](https://sketchfab.com/3d-models/none-cef39f1bd3df43578236f273f273a873) | longtail |
| [Vintage Double Wooden Doors - 4096px²](https://sketchfab.com/3d-models/none-f2dd02e03ded432eb0ef080de0751b4a) | mark-peters |
| [Antique Three-Seater Sofa](https://sketchfab.com/3d-models/none-d51df89b53e9408e8f690d476ec473cd) | klava88 |
| [Christmas table](https://sketchfab.com/3d-models/none-8078f1b3a6454208a6fef94a802653e1) | alban |
| [Milk and Cookies for Santa](https://sketchfab.com/3d-models/none-eefcd7bca08b4620997cc0234bab1c97) | david.henson |
| [2.5k Followers Christmas Special](https://sketchfab.com/3d-models/none-1fd1cdc4c2d94ecfa8d80a25f1818e8c) | jeandiz |
| [Game Ready | Free Christmas Gifts](https://sketchfab.com/3d-models/none-ad99e7faf07c45d9b57324b4a0e94c53) | Saritasa |
| [Christmas Hot Chocolate With Marshmallow Snowman](https://sketchfab.com/3d-models/none-81604efa22b84f179c9d9331b0df7524) | david.henson |
| [Christmas Tree Balls](https://sketchfab.com/3d-models/none-eaf2f0e1ccaf4d14bdced2abd9571dbc) | julialemke |
| [Vintage Wingback Armchair](https://sketchfab.com/3d-models/none-d606a3eb868d4122855bc7a82d2889a9) | pranavranjan2212 |
| [Tree Decorations](https://sketchfab.com/3d-models/tree-decorations-f0d69842420f4805915f894dadf52f2f) | emilyevans |
| [Christmas Ball](https://sketchfab.com/3d-models/christmas-ball-5bd57db0ec4048378f21afc55f4dbd00) | BlueCrystal500 |
| [Christmas Balls](https://sketchfab.com/3d-models/christmas-balls-ff402c75ce194f3fa553fa7a9ecc4f74) | Criistinaa |
| [Snow Pine Tree and Bush Pack LOWPOLY](https://sketchfab.com/3d-models/none-7afc4ca23dd84adea90dc0ba8506c500) | evan4129 |
| [Monstera Deliciosa Potted Mid-Century plant](https://sketchfab.com/3d-models/none-1ab9bf841df04c07b1819be596327629) | ChubbyPanda |
