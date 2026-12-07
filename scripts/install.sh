#!/bin/sh
# Installs the BeeSonic server on Linux (Raspberry Pi included) or macOS and starts it at boot.
#
#   sh install.sh --music /path/to/Music [--port 4533] [--youtube] [--home-host name] [--binary ./beesonic]
#   sh install.sh --uninstall            (the library and the data are kept)
#
# Linux: a systemd service run by its own user (needs sudo). macOS: a LaunchAgent of the current user (no sudo).
# Running it again updates the program and keeps the data.
set -eu

REPO="${BEESONIC_REPO:-calinhoria/beesonic}"
VERSION="${BEESONIC_VERSION:-v1.0.0-beta.1}"
MUSIC="" PORT=4533 YOUTUBE=0 HOME_HOST="" BINARY="" UNINSTALL=0

die() { echo "error: $*" >&2; exit 1; }
say() { echo "==> $*"; }
usage() { sed -n '2,8p' "$0" | sed 's/^# \{0,1\}//'; }

while [ $# -gt 0 ]; do
	case "$1" in
	--music) MUSIC="${2:?}"; shift 2 ;;
	--port) PORT="${2:?}"; shift 2 ;;
	--youtube) YOUTUBE=1; shift ;;
	--home-host) HOME_HOST="${2:?}"; shift 2 ;;
	--binary) BINARY="${2:?}"; shift 2 ;;
	--version) VERSION="${2:?}"; shift 2 ;;
	--uninstall) UNINSTALL=1; shift ;;
	-h | --help) usage; exit 0 ;;
	*) die "unknown option $1 (see --help)" ;;
	esac
done

case "$(uname -s)" in
Linux) OS=linux ;;
Darwin) OS=darwin ;;
*) die "this script is for Linux and macOS; on Windows use install.ps1" ;;
esac
case "$(uname -m)" in
x86_64 | amd64) ARCH=amd64 ;;
aarch64 | arm64) ARCH=arm64 ;;
armv7l | armv6l) ARCH=arm ;;
*) die "unsupported processor $(uname -m)" ;;
esac

SUDO=""
if [ "$OS" = linux ]; then
	command -v systemctl >/dev/null || die "systemd is needed; elsewhere, run the binary yourself or use Docker"
	[ "$(id -u)" = 0 ] || SUDO=sudo
	BIN=/usr/local/bin/beesonic DATA=/var/lib/beesonic UNIT=/etc/systemd/system/beesonic.service
else
	BASE="$HOME/Library/Application Support/BeeSonic"
	BIN="$BASE/beesonic" DATA="$BASE/data" LOG="$HOME/Library/Logs/BeeSonic.log"
	UNIT="$HOME/Library/LaunchAgents/net.beesonic.server.plist"
fi

if [ "$UNINSTALL" = 1 ]; then
	if [ "$OS" = linux ]; then
		$SUDO systemctl disable --now beesonic 2>/dev/null || true
		$SUDO rm -f "$UNIT" "$BIN"
		$SUDO systemctl daemon-reload
	else
		launchctl bootout "gui/$(id -u)" "$UNIT" 2>/dev/null || true
		rm -f "$UNIT" "$BIN"
	fi
	say "Removed. Your music and $DATA are untouched."
	exit 0
fi

[ -n "$MUSIC" ] || die "say where the music is: --music /path/to/Music"
[ -d "$MUSIC" ] || die "$MUSIC is not a folder"
MUSIC=$(cd "$MUSIC" && pwd)
case "$PORT" in *[!0-9]* | "") die "--port must be a number" ;; esac
case "$MUSIC$HOME_HOST" in *'"'* | *'<'* | *'&'*) die "the music path and home host cannot contain \" < &" ;; esac

TMP=$(mktemp -d)
trap 'rm -rf "$TMP"' EXIT

if [ -z "$BINARY" ]; then
	command -v curl >/dev/null || die "curl is needed to download the release"
	FILE="beesonic-server-$OS-$ARCH.tar.gz"
	URL="https://github.com/$REPO/releases/download/$VERSION"
	say "Downloading $FILE ($VERSION)"
	curl -fsSL -o "$TMP/$FILE" "$URL/$FILE" || die "could not download $URL/$FILE"
	curl -fsSL -o "$TMP/SHA256SUMS" "$URL/SHA256SUMS" || die "could not download the checksums"
	WANT=$(awk -v f="$FILE" '$2 == f { print $1 }' "$TMP/SHA256SUMS")
	if command -v sha256sum >/dev/null; then HAVE=$(sha256sum "$TMP/$FILE" | awk '{print $1}')
	else HAVE=$(shasum -a 256 "$TMP/$FILE" | awk '{print $1}'); fi
	[ -n "$WANT" ] && [ "$WANT" = "$HAVE" ] || die "checksum of $FILE does not match"
	tar -xzf "$TMP/$FILE" -C "$TMP"
	BINARY="$TMP/beesonic"
fi
[ -f "$BINARY" ] || die "$BINARY not found"

FRESH=0
[ -f "$DATA/beesonic.db" ] || FRESH=1

# YouTube search, streaming and downloads need Python tools and ffmpeg; they go in their own environment.
youtube_tools() {
	command -v python3 >/dev/null || die "--youtube needs python3"
	command -v ffmpeg >/dev/null || die "--youtube needs ffmpeg (apt install ffmpeg / brew install ffmpeg)"
	say "Installing yt-dlp, ytmusicapi and mutagen"
	$1 python3 -m venv "$DATA/venv" || die "could not make a Python environment (apt install python3-venv)"
	$1 "$DATA/venv/bin/pip" install --quiet --upgrade pip yt-dlp ytmusicapi mutagen
}

if [ "$OS" = linux ]; then
	say "Installing the program and the service"
	id beesonic >/dev/null 2>&1 || $SUDO useradd --system --home-dir "$DATA" --shell /usr/sbin/nologin beesonic
	$SUDO mkdir -p "$DATA"
	$SUDO chown beesonic:beesonic "$DATA"
	$SUDO install -m 755 "$BINARY" "$BIN"
	AS_SERVICE="$SUDO runuser -u beesonic --"
	[ -n "$SUDO" ] || AS_SERVICE="runuser -u beesonic --"
	[ "$YOUTUBE" = 0 ] || youtube_tools "$AS_SERVICE"
	# Downloads are saved next to the music, so the service needs write access there when it can have it.
	GROUP=$(stat -c %G "$MUSIC")
	{
		echo "[Unit]"
		echo "Description=BeeSonic music server"
		echo "After=network-online.target"
		echo "Wants=network-online.target"
		echo
		echo "[Service]"
		echo "User=beesonic"
		echo "Group=beesonic"
		[ "$GROUP" = root ] || echo "SupplementaryGroups=$GROUP"
		echo "UMask=0002"
		echo "Environment=\"BEESONIC_MUSIC=$MUSIC\" BEESONIC_DATA=$DATA BEESONIC_ADDR=:$PORT"
		[ -z "$HOME_HOST" ] || echo "Environment=\"BEESONIC_HOME_HOST=$HOME_HOST\""
		[ ! -x "$DATA/venv/bin/yt-dlp" ] || echo "Environment=PATH=$DATA/venv/bin:/usr/local/bin:/usr/bin:/bin"
		echo "ExecStart=$BIN"
		echo "Restart=on-failure"
		echo "RestartSec=3"
		echo "NoNewPrivileges=true"
		echo "ProtectSystem=strict"
		echo "PrivateTmp=true"
		echo "ReadWritePaths=$DATA \"-$MUSIC\""
		echo
		echo "[Install]"
		echo "WantedBy=multi-user.target"
	} >"$TMP/beesonic.service"
	$SUDO install -m 644 "$TMP/beesonic.service" "$UNIT"
	$SUDO systemctl daemon-reload
	$SUDO systemctl enable --quiet beesonic
	$SUDO systemctl restart beesonic
	if ! $AS_SERVICE ls "$MUSIC" >/dev/null 2>&1; then
		echo "warning: the service cannot read $MUSIC. Give the 'beesonic' user access, for example:" >&2
		echo "         sudo setfacl -R -m u:beesonic:rwX \"$MUSIC\"   (and x on every folder above it)" >&2
	fi
else
	say "Installing the program and the LaunchAgent"
	mkdir -p "$DATA" "$(dirname "$UNIT")" "$(dirname "$LOG")"
	install -m 755 "$BINARY" "$BIN"
	xattr -d com.apple.quarantine "$BIN" 2>/dev/null || true
	[ "$YOUTUBE" = 0 ] || youtube_tools ""
	PATHS="/opt/homebrew/bin:/usr/local/bin:/usr/bin:/bin"
	[ ! -x "$DATA/venv/bin/yt-dlp" ] || PATHS="$DATA/venv/bin:$PATHS"
	cat >"$UNIT" <<PLIST
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0"><dict>
	<key>Label</key><string>net.beesonic.server</string>
	<key>ProgramArguments</key><array><string>$BIN</string></array>
	<key>EnvironmentVariables</key><dict>
		<key>BEESONIC_MUSIC</key><string>$MUSIC</string>
		<key>BEESONIC_DATA</key><string>$DATA</string>
		<key>BEESONIC_ADDR</key><string>:$PORT</string>
		<key>BEESONIC_HOME_HOST</key><string>$HOME_HOST</string>
		<key>PATH</key><string>$PATHS</string>
	</dict>
	<key>RunAtLoad</key><true/>
	<key>KeepAlive</key><true/>
	<key>StandardOutPath</key><string>$LOG</string>
	<key>StandardErrorPath</key><string>$LOG</string>
</dict></plist>
PLIST
	launchctl bootout "gui/$(id -u)" "$UNIT" 2>/dev/null || true
	launchctl bootstrap "gui/$(id -u)" "$UNIT"
fi

say "Waiting for the server"
i=0
until curl -fs -o /dev/null "http://127.0.0.1:$PORT/login"; do
	i=$((i + 1))
	[ $i -lt 60 ] || die "it did not start; see $([ "$OS" = linux ] && echo 'journalctl -u beesonic' || echo "$LOG")"
	sleep 1
done
say "BeeSonic is running: http://localhost:$PORT"
if [ "$FRESH" = 1 ]; then
	if [ "$OS" = linux ]; then FIRST=$($SUDO journalctl -u beesonic --no-pager | grep "created admin user" | tail -1 || true)
	else FIRST=$(grep "created admin user" "$LOG" | tail -1 || true); fi
	[ -z "$FIRST" ] || echo "    First sign-in: ${FIRST#*created }"
fi
