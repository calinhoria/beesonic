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

## Build from source

```bash
cd tv && ./gradlew assembleDebug
```
