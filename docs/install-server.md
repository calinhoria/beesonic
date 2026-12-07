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
curl -fsSLO https://github.com/calinhoria/beesonic/releases/download/v1.0.0-beta.1/install.sh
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
curl -fsSLO https://github.com/calinhoria/beesonic/releases/download/v1.0.0-beta.1/install.sh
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
iwr https://github.com/calinhoria/beesonic/releases/download/v1.0.0-beta.1/install.ps1 -OutFile install.ps1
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
| `-scan-interval` / `BEESONIC_SCAN_INTERVAL` | `1h` | rescan period, `0` turns it off |
| `BEESONIC_ADMIN_USER`, `BEESONIC_ADMIN_PASSWORD` | `admin`, random | first account, used once |
| `BEESONIC_HOME_HOST` | empty | your home's public name |

## From outside your home

Put it behind a reverse proxy with HTTPS (Caddy, nginx, Apache). It also works under `/beesonic/` on an existing
site. The proxy must pass WebSocket connections for `/ws`, and set `X-Forwarded-For`.

The shared TV is offered only to devices **at home**. If your phone uses your public name while on your home Wi-Fi,
set `--home-host` to that name so the server recognizes it. Behind a proxy that runs on another machine every visitor
looks local, so run the proxy on the same machine as BeeSonic.

## Backup

Copy the data folder while the server is stopped. Your music folder is separate.
