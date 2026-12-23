# Installing the server

| System | Processor | Release file |
|---|---|---|
| Linux | x86-64 | `beesonic-server-linux-amd64.tar.gz` |
| Raspberry Pi 5 (and 3/4 with a 64-bit system) | arm64 | `beesonic-server-linux-arm64.tar.gz` |
| Raspberry Pi with a 32-bit system | armv7 | `beesonic-server-linux-arm.tar.gz` |
| macOS | Apple silicon / Intel | `beesonic-server-darwin-arm64.tar.gz` / `-amd64` |
| Windows 10/11 | x86-64 / ARM | `beesonic-server-windows-amd64.zip` / `-arm64` |

The installers download the right file from the releases page and check its checksum. Running one again updates the
program and keeps your data.

## Linux and Raspberry Pi

Needs systemd (Raspberry Pi OS, Debian, Ubuntu, Fedora…).

```bash
curl -fsSLO https://github.com/calinhoria/beesonic/releases/download/v1.0.1-beta/install.sh
```

```bash
sh install.sh --music /home/pi/Music
```

It asks for your `sudo` password, creates a `beesonic` user and service, and prints the first sign-in.

- Logs: `journalctl -u beesonic -f`
- Data: `/var/lib/beesonic`
- If it says it cannot read your music folder, give the `beesonic` user access to it, for example with
  `sudo setfacl -R -m u:beesonic:rwX /home/pi/Music` and `sudo setfacl -m u:beesonic:x /home/pi`.

## macOS

```bash
curl -fsSLO https://github.com/calinhoria/beesonic/releases/download/v1.0.1-beta/install.sh
```

```bash
sh install.sh --music ~/Music
```

No `sudo`: it runs as you, from the time you sign in.

- Logs: `~/Library/Logs/BeeSonic.log`
- Data: `~/Library/Application Support/BeeSonic/data`
- macOS may ask whether BeeSonic may read your Music, Documents or external disks. Allow it, then run
  **Scan for changes** in the web player.

## Windows

In PowerShell (as Administrator if you want the firewall opened for you):

```powershell
iwr https://github.com/calinhoria/beesonic/releases/download/v1.0.1-beta/install.ps1 -OutFile install.ps1
```

```powershell
powershell -ExecutionPolicy Bypass -File .\install.ps1 -Music D:\Music
```

It starts when you sign in to Windows.

- Logs: `%LOCALAPPDATA%\BeeSonic\beesonic.log`
- Data: `%LOCALAPPDATA%\BeeSonic\data`

## Docker

```bash
docker build -t beesonic server
```

```bash
docker run -d -p 4533:4533 -v /path/to/Music:/music -v beesonic-data:/data beesonic
```

## Options

| Installer (Linux, macOS) | Windows | Meaning |
|---|---|---|
| `--music DIR` | `-Music DIR` | your music folder (required) |
| `--port N` | `-Port N` | default 4533 |
| `--youtube` | `-YouTube` | also install the YouTube tools |
| `--home-host NAME` | `-HomeHost NAME` | your home's public name, see below |
| `--uninstall` | `-Uninstall` | remove the program; music and data stay |

Give the same options again when you update.

## YouTube (optional)

Needs Python 3 and ffmpeg already installed (`sudo apt install ffmpeg python3-venv`, `brew install ffmpeg python`,
or `winget install Gyan.FFmpeg Python.Python.3.13`). Then add `--youtube` / `-YouTube`. The installer puts
`yt-dlp`, `ytmusicapi` and `mutagen` in their own Python environment inside the data folder. Run it again to update
them. YouTube support on Windows is the least tested.

ffmpeg alone also enables transcoding for clients that ask for a lower bit rate.

## Running it by hand

```bash
./beesonic -music ~/Music -data ./data
```

| Flag / variable | Default | Meaning |
|---|---|---|
| `-music` / `BEESONIC_MUSIC` | `./music` | folder(s), comma separated |
| `-data` / `BEESONIC_DATA` | `./data` | database and artwork cache |
| `-addr` / `BEESONIC_ADDR` | `:4533` | listen address |
| `-check-at` / `BEESONIC_CHECK_AT` | `04:00` | time of the daily check that takes deleted songs out of the library, `off` turns it off |
| `-scan-interval` / `BEESONIC_SCAN_INTERVAL` | `0` | look for new files this often, such as `1h`. Only needed for a network folder: a local one reports its new files by itself |
| `BEESONIC_ADMIN_USER`, `BEESONIC_ADMIN_PASSWORD` | `admin`, random | first account, used once |
| `BEESONIC_HOME_HOST` | empty | your home's public name |
| `BEESONIC_YT_TMP` | the data folder | where YouTube downloads are fetched and converted, such as on a USB disk to spare an SD card |

## Android box or phone (Termux, unofficial)

An Android TV box that stays on all day can run the server too, inside [Termux](https://termux.dev). This is not a
supported setup: the server builds and starts on Android, but it has not been run there for long.

1. Build it for Android on a computer with Go (the releases do not include it):

   ```bash
   cd server && CGO_ENABLED=0 GOOS=android GOARCH=arm64 go build -trimpath -ldflags "-s -w" -o beesonic-android .
   ```

   Use this build, not the Linux one: inside Termux the Linux build may not find the DNS servers. Only 64-bit
   (arm64) devices have been tried.
2. Install Termux from F-Droid or its GitHub releases; the Google Play version is out of date. On a TV box, sideload
   it.
3. In Termux, run `termux-setup-storage` and allow access. Copy `beesonic-android` to the device's Download folder,
   then:

   ```bash
   cp ~/storage/downloads/beesonic-android ~/beesonic && chmod +x ~/beesonic
   termux-wake-lock
   ~/beesonic -music ~/storage/shared/Music -data ~/beesonic-data
   ```

   The first start prints the admin password. Open `http://<box address>:4533` from another device. The TV app on
   the same box can use `http://127.0.0.1:4533`.
4. To start it after a reboot, add the Termux:Boot app and put the two last commands in
   `~/.termux/boot/beesonic.sh`. Turn off battery optimization for Termux, or Android may stop it.

YouTube needs `pkg install ffmpeg python nodejs` plus the Python tools listed above, and has not been tried on
Android. Without them the library, the web player and live sync work as usual.

## From outside your home

Put it behind a reverse proxy with HTTPS (Caddy, nginx, Apache). It also works under `/beesonic/` on an existing
site. The proxy must pass WebSocket connections for `/ws`, and set `X-Forwarded-For`.

The shared TV is offered only to devices **at home**. If your phone uses your public name while on your home Wi-Fi,
set `--home-host` to that name so the server recognizes it. Behind a proxy that runs on another machine every visitor
looks local, so run the proxy on the same machine as BeeSonic.

## Backup

Copy the data folder while the server is stopped. Your music folder is separate.
