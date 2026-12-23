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
- A visualizer for audio mode (see below).

- A QR code on the setup screen and in Settings: scan it with your phone's camera to open the TV's settings page.

## Visualizer

Turn on **Visualizer** in Settings, or on the TV's settings page in a browser (`http://<tv address>:8585`). In audio
mode, while the TV is the device playing, an animated scene moves with the music where the cover was. **Full screen**
shows it over the whole screen. **Full-screen visualizer** makes every song that starts open it there. In full screen:
up and down change the scene, left and right change the song, OK plays and pauses, Back returns.

**Visualizer presets** on the settings page chooses the pack: BeeSonic's own themes (the default), front panels,
high-end scenes, or MilkDrop presets in two sizes, classic (124) and full (277, some heavier). The **front panels** are
for a display built into an amplifier or a rack: fifty-six panels with the song, its progress and a play or pause sign. Their
small letters are sharpest at **Quality** Full. The **high-end scenes** need a fast graphics chip and are slow on most TVs. The page lists the chosen pack's presets, with a search box: a tap starts one on the TV at once, and the star keeps it as a
favorite. These apply as they are changed:

- **Play**: which preset comes with a new song: in order, random (the default), random from the favorites, or only the
  chosen one (Up and Down still try others until the next song).
- **Change preset**: how long one stays: by itself (45 seconds), only with the song, 15 seconds to 5 minutes, or
  **Disabled**, which leaves it on screen until another is asked for.
- **Quality**: how fine the picture is drawn, at most as fine as the screen: Low (640x360), Normal (960x540), High
  (1280x720) or Full (1920x1080). A lower one moves more smoothly on a small box.
- **At most 30 frames a second** (off at first): evener on a small box that cannot hold 60, and it stays cooler. A 50 Hz
  screen gets 25.
- **Frame rate** shows the frames a second, and the milliseconds of work for each, in a corner.

BeeSonic's own themes are drawn by BelViz, a project of its own in a folder beside this one, built into
`libbeesonicbelviz.so` through `tv/native/belviz`. It draws with Vulkan, or OpenGL ES where there is none. The MilkDrop
packs are drawn by [projectM](https://github.com/projectM-visualizer/projectm), in `libbeesonicviz.so`; BelViz can
import MilkDrop presets too, but not steadily enough yet, so it is built without that. projectM draws at most 30 frames
a second and shows nothing of the song. Neither engine plays
sound: the app hands them the samples of its own player, so they need no microphone permission and move the same at any
volume. The visualizer is there on ARM TVs (nearly all of them); on others the setting says it is not available. What it
does is in `adb logcat -s BeeSonicBelviz BeeSonicViz`, with the frame rate every ten seconds.

The themes are the `.belviz` files in `tv/app/src/main/assets/belviz`, each with a folder of pictures, shaders and
fonts. They come from BelViz's `presets/themes`: change them there (BelViz has an editor) and run `tv/native/build.sh`.
The MilkDrop presets are in `tv/app/src/main/assets/milkdrop` and `milkdrop-full`.

## Build from source

```bash
cd tv && ./gradlew assembleDebug
```

The visualizer's native libraries and presets are in the repository, so the build needs neither Rust nor the NDK. To
rebuild the themes' engine after a change to BelViz or to `tv/native/belviz`, install Rust and the NDK (r27) and run
`tv/native/build.sh`. projectM is built by `tv/native/build-projectm.sh`, which needs the NDK (r27) and CMake; run it only
to change the projectM version or `tv/native/viz.cpp`.
