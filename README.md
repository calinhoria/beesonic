<img src="server/web/static/logo.svg" width="96" alt="">

# BeeSonic

Your own music server, with a web player, an Android phone app and an Android TV app that stay in step with each
other: start a song on one and carry on, or steer it, from another.

**Version 1.0.1-beta.** A beta: expect rough edges, and keep a backup of anything you care about.

![Home in the web player](docs/screenshots/web-home.png)

## What it does

- **Server:** one small program for Linux, Raspberry Pi, macOS and Windows. Serves your music folder over the
  OpenSubsonic API, so other Subsonic clients work too.
- **Web player:** built in. Albums, artists, playlists, search, favorites, internet radio, crossfade.
- **Shared playback:** the server holds what is playing. Every device sees it and can control it.
- **Phone app:** library, search, playlists, radio, and offline copies of your songs.
- **TV app:** made for the remote. A shared device: anyone at home picks it from their own phone.
- **YouTube (optional):** search, play and save to your library, if you install the extra tools.

## Get started

1. [Install the server](docs/install-server.md).
2. Open `http://<server>:4533` and sign in.
3. Install the [phone app](docs/phone-app.md) and the [TV app](docs/tv-app.md) from the
   [releases page](https://github.com/calinhoria/beesonic/releases).
4. On a Mac with Apple silicon, try the early [desktop app](docs/desktop-app.md), with a visualizer.

## Screenshots

| Album | Albums |
|---|---|
| ![Album](docs/screenshots/web-album.png) | ![Albums](docs/screenshots/web-albums.png) |

| Playlists | On a phone browser |
|---|---|
| ![Playlists](docs/screenshots/web-playlists.png) | <img src="docs/screenshots/web-mobile.png" width="260" alt="Web player on a phone"> |

### Phone

| Home | Player | Library | Devices |
|---|---|---|---|
| <img src="docs/screenshots/phone-home.png" width="200" alt="Phone home"> | <img src="docs/screenshots/phone-player.png" width="200" alt="Phone player"> | <img src="docs/screenshots/phone-library.png" width="200" alt="Phone library"> | <img src="docs/screenshots/phone-devices.png" width="200" alt="Device list with the shared TV"> |

### TV

| Home | Player |
|---|---|
| ![TV home](docs/screenshots/tv-home.png) | ![TV player](docs/screenshots/tv-player.png) |

| Playlists | Before anyone picks it |
|---|---|
| ![TV playlists](docs/screenshots/tv-playlists.png) | ![TV as guest](docs/screenshots/tv-guest.png) |

The screenshots show a made-up library.

## Repository

| Folder | What is in it |
|---|---|
| [`server/`](server) | Go server and web player |
| [`android/`](android) | Phone app (Kotlin, Compose) |
| [`tv/`](tv) | Android TV app |
| [`desktop/`](desktop) | Desktop app (Rust, Tauri) |
| [`scripts/`](scripts) | Installers for the server |
| [`design/`](design) | Logo and icons |

Building a release: [docs/releasing.md](docs/releasing.md).

## Good to know

- BeeSonic is meant for your home network. To reach it from outside, put it behind a reverse proxy with HTTPS.
- Passwords are kept readable in the database, because Subsonic's token sign-in needs them. Keep the data folder
  private and do not reuse a password.
- YouTube features use third-party tools and may stop working when YouTube changes. Use them only for content you
  are allowed to download, and follow YouTube's terms and your local law.

## License

[GPL-3.0](LICENSE). Third-party components are listed in [THIRD_PARTY.md](THIRD_PARTY.md).
