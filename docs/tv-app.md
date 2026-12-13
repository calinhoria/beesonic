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

- Until someone picks it, the TV plays as a **guest**: YouTube (if the server has it) and radio.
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

Turn on **Visualizer** in Settings, or on the TV's settings page in a browser (`http://<tv address>:8585`). In audio
mode, while the TV is the device playing, MilkDrop pictures move with the music where the cover was. **Full screen**
shows them over the whole screen, with the same clock, song details and next-song card as full-screen video.
**Full-screen visualizer** makes every song that starts open it there.

In full screen: up and down change the picture, left and right change the song, OK plays and pauses, Back returns.

The engine is [projectM](https://github.com/projectM-visualizer/projectm). **Visualizer presets** chooses the pack:
Classic (124 MilkDrop presets, the default) or Full (277, some heavier). A new preset comes with each song and every 45
seconds. **Frame rate** shows the frames a second, and the milliseconds of work for each, in a corner, to see how the
TV copes. It is set for TV boxes: a 960x540 picture that the display scales up,
a 32x24 mesh, 30 frames a second, and cuts instead of blends between presets. It takes the sound from the app's own
player, so it needs no microphone permission and moves the same at any volume. The visualizer is there on ARM TVs
(nearly all of them); on others the setting says it is not available.

## Build from source

```bash
cd tv && ./gradlew assembleDebug
```

The visualizer's native library is committed under `tv/app/src/main/jniLibs`, so the build needs no NDK. To rebuild it,
for another projectM version or a change to `tv/native/viz.cpp`, install the NDK (r27) and run `tv/native/build.sh`.
