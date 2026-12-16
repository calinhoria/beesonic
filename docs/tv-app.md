# TV app

Android TV or an Android TV box, Android 8 or newer. Made for the remote.

![Home](screenshots/tv-home.png)

![Player](screenshots/tv-player.png)

## Install

Put `beesonic-tv-….apk` from the [releases page](https://github.com/calinhoria/beesonic/releases) on a USB stick, or
use a "send files" app on the TV, or from a computer:

```bash
adb connect <tv-address>
```

```bash
adb install beesonic-tv-v1.0.1-beta.apk
```

## Set up

Only the server's address is needed. Type it with the remote, or open `http://<tv-address>:8585` in a browser on your
network. That page has all of the TV's settings and asks for nothing: anyone on your network can use it while the app
is open. The TV must be on the same home network as the server.

## A shared device

No password is ever typed on the TV.

- Until someone picks it, the TV plays as a **guest**, with an account of its own that works for this TV at home only: YouTube (if the server has it) and radio. Phones can join its session and cast senders play into it. When playback moves back to a phone, or you choose **Disconnect**, the TV returns to this state with the last queue, and anything it plays is its own.
- Casting to a TV that somebody has picked only adds songs after the current one.
- Choose the TV in the device list of your phone app or web player. It switches to your library at once and stays
  yours until someone else picks it, or until **Settings → Disconnect**.
- Anyone on your home network with an account can take it over.

![The TV before anyone picks it](screenshots/tv-guest.png)

## What you can do

- Home, playlists, search, a full-screen player with cover art and clock.
- A video switch for songs that have a YouTube video, at 480p, 720p or 1080p. The TV streams from YouTube itself.
- Appears in the cast list of the YouTube and YouTube Music apps (can be turned off in Settings).
- Remote keys for play, pause, next and previous work on every screen.
- A MilkDrop visualizer for audio mode (see below).

- A QR code on the setup screen and in Settings: scan it with your phone's camera to open the TV's settings page.

## Visualizer

The settings page also lists the chosen pack's presets: a tap starts one on the TV at once, and the star keeps it as a
favorite. **Play** says which comes with a new song: in order, random from the pack (the default), from all packs or from
the favorites, or only the chosen one (Up and Down still try others until the next song). **Change preset** is how long one stays: by itself (45 seconds, lyric
videos the whole song), only with the song, 15 seconds to 5 minutes, or **Disabled**, which leaves the preset
on screen until another is asked for. These apply as they are changed, without Save.

Turn on **Visualizer** in Settings, or on the TV's settings page in a browser (`http://<tv address>:8585`). In audio
mode, while the TV is the device playing, MilkDrop pictures move with the music where the cover was. **Full screen**
shows them over the whole screen, with the same clock, song details and next-song card as full-screen video.
**Full-screen visualizer** makes every song that starts open it there.

In full screen: up and down change the picture, left and right change the song, OK plays and pauses, Back returns.

The engine is [projectM](https://github.com/projectM-visualizer/projectm). **Visualizer presets** chooses the pack:
Classic (124 MilkDrop presets, the default), Full (277, some heavier), Lyric videos or Now playing. A new preset comes with each
song and, for Classic and Full, every 45 seconds. **Frame rate** shows the frames a second, and the milliseconds of work for each, in a corner, to see how the
TV copes. **Visualizer quality** (Low, Normal, High, Full) sets how fine the picture is drawn: a finer one may move
less smoothly on a small box. It is set for TV boxes: at Normal, a 960x540 picture that the display scales up,
a 32x24 mesh, 30 frames a second (the app's own scenes at every refresh of the screen), and cuts instead of blends between presets. It takes the sound from the app's own
player, so it needs no microphone permission and moves the same at any volume. The visualizer is there on ARM TVs
(nearly all of them); on others the setting says it is not available.

### Now playing

The pack shows the cover, title and artist. **Neon Scope**, **Glass Bars**, **Cover Tunnel** and **Night Deck** add a
classic visualization and a progress bar. **Christmas Room** is a painted living room (`tv/xmas`) with the song engraved
on a plaque on the mantel.

Two aquariums (`tv/aqua`) have no progress bar. In **Planted Aquascape** the cover floats in the middle with the title
and artist under it (Figtree), and five 3D fish (angelfish, betta, goldfish, koi, arowana) swim round them, turning
towards you and away, with a little school of tetras. The tank is all 3D models: a gravel bed, rocks, a sunken tree
and swaying plants, with the lamp's shadows, the waves' light on everything, the water's surface overhead and shafts of
light. It is not a MilkDrop preset but a scene of the app's own engine (`viz/engine`, OpenGL ES 3): a `.scene` file
beside the presets, listed and chosen like them. `tv/tools/tank_pack.py` builds the tank, and
`tv/tools/scene_preview.html` shows it in a browser on a computer, with the same shaders and models. In **Moon Jellyfish** the
jellyfish pulse with the beat and the song is written in the light of plankton (Comfortaa).

### Lyric videos

The pack has nine presets; each song gets one, and Up and Down change it in full screen.

**Liquid Canvas** turns the cover into wet paint in a gilded frame: it smears through its own last frame, ripples on the
bass, and comes partly back at a chorus (the lines the lyrics repeat), never quite clear. The line being sung is painted
into the picture, in the cover's colours with a black border, in Yanone Kaffeesatz. Long lines are shown a phrase at a
time.

**Kinetic Typography** draws each word by itself in Anton, with the cover moving inside the letters, over the cover's
two main colours. Every line is composed differently (stacked, stairs, scattered, one word huge...), its words coming in
one by one and bursting out, leaving fading trails. Between lines the cover becomes a kaleidoscope.

**Painted Lyrics** paints each line on textured paper in the cover's colour: brush strokes with white hand lettering
(Patrick Hand SC) and pictures chosen by the words, in English and Romanian. A picture is added by putting it in
`tv/paint` with its words in `icons.json` and running `tools/paint_pack.py`.

**Parallax Story Lyrics** travels through scenes of flat silhouettes in layers (a forest, a city at night, clouds, a
kaleidoscope), the lines staying where they were written as the camera moves on (Londrina Solid, which has no Ă, Ș or
Ț). A scene is a folder in `tv/story` with its layers and a `scene.json`; `tools/story_pack.py` packs them.

**Tiled Floor** is a glazed floor seen from above. Each line is on a tile of its own, sized to it (Jost); the camera
slides up, down, left or right to the next and zooms to fit it. The tiles take muted colours from the cover's hues, their
opposites and warm neutrals; things lie about between them, with drops of water here and there. The things are one
sheet, `tv/tiles/items.png` (4 x 4 on flat green), packed by `tools/tiles_pack.py`.

**Black Tiles** is a copy of martin's *reflections on black tiles* made for lyrics: the cover and the words go into its
reflections, and for each line the view moves one of four ways and zooms in, the line coming with it (Oswald).

**Water** is a sunny pool seen from above: the cover laid on its floor as a mosaic, caustic light, rings from bass hits and
where each line lands (Baloo 2), floats drifting and a garden round the edge, arranged for each song. The art is
`tv/pool/items.png` (4 x 4 on flat green) and `tv/pool/plants.png` (4 x 4 on flat magenta), packed by
`tools/pool_pack.py`.

**Bee Nation** is a sea at dusk: clouds that come slowly off the horizon and change shape, surf rolling in, rocks
along the near edge, all drawn by the shader. A black and white Bee Nation emblem sits in a circle with eight coloured
spectrum rings round it; it grows and shakes with the lowest notes (about 20 to 130 Hz). The line being sung is under it
(Montserrat). The ring, the pulse, the shake and the particles are a port of [js.nation](https://github.com/caseif/js.nation)
(`viz/Pulse.kt`,
`viz/Specks.kt`). The circle and the particles are drawn over the preset
(`viz/Emblem.kt`) at 720p, so they stay sharp while the sea is drawn small.

**Lyric video** makes a picture from the song itself: its cover blurred and slowly drifting, with a brief smear
now and then and a few seconds in focus now and then, a wave along the bottom in the cover's colours, the title when
nothing is sung, and the line being sung in the middle in brush capitals (Edo SZ), each line fading out before the next
fades in. The song's own number picks what else it gets (light leaks, bokeh, words that light up as they are sung) and
the pace of its wave and colours, so songs differ and the same song always looks the same. Lyrics come from the server:
the song's own (tags or a `.lrc` file), else timed lyrics the server fetched from LRCLIB. Letters the font lacks lose
their accents (Ă, Ș and Ț show as A, S and T). The faint artist and title line at the bottom of full screen stays hidden
with this pack; a key press still shows the song's details.

Presets for it are MilkDrop presets that read what the app hands them, through a patched projectM
(`tv/native/projectm.patch`):

- images, read as `sampler_fc_<name>` (clamped) or `sampler_fw_<name>` (repeated): `songcover` (1024x1024), `songsoft`
  and `songblur` (the cover a little and very blurred), `songpalette` (the cover's main colours, 8x1; alpha is how
  light the cover is), `songtitle` (1024x256), `songlyric` (1024x256: red the letters, blue their shadow, green over red
  the word's number / 32) and `songlyricold` (the line before, while it fades out);
- values `song1`…`song16` in per-frame code: song and line progress, the cover's colours, the song's own number (the
  same song always looks the same), whether a line is sung, words in it and sung so far, and the seconds to the next
  line. `tv/app/src/main/java/com/beesonic/tv/viz/Song.kt` lists them all;
- the picture itself: with its own copy to the screen turned off, projectM leaves a frame in a texture, which the app
  draws with its foreground over it (Bee Nation).

`tv/tools/song_presets.py` writes the pack's presets into `tv/app/src/main/assets/milkdrop-song`, and
`tv/tools/presetlint.sh` checks their shaders with projectM's own parser before they go to a TV (a shader projectM
refuses would show plain feedback instead; on the TV, its error is in `adb logcat -s BeeSonicViz`).

## Build from source

```bash
cd tv && ./gradlew assembleDebug
```

The visualizer's native library is committed under `tv/app/src/main/jniLibs`, so the build needs no NDK. To rebuild it,
for another projectM version or a change to `tv/native/viz.cpp`, install the NDK (r27) and run `tv/native/build.sh`.
