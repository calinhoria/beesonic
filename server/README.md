# beesonic

A small, fast, single-binary **OpenSubsonic** server in Go with a built-in web player
(Tailwind + htmx) and **Spotify-Connect-style playback sync** over WebSocket.

## Run

```bash
go run . -music ~/Music -data ./data
```

Installing it as a service, and every option: [../docs/install-server.md](../docs/install-server.md).

## Footprint & stability
- Pure Go (no CGO): `modernc.org/sqlite`, `coder/websocket`, `dhowden/tag` only.
- ~25 MB RSS idle; scanning streams files (5,000 files ≈ 2 s) and commits in batches of 300.
- Media is streamed straight from disk (`http.ServeContent`, ranges); artwork is resized on demand and cached on disk; transcoding (optional, needs `ffmpeg`) is capped at 3 concurrent jobs.
- Text responses gzipped; static assets pre-compressed once at startup; no CDN, no web fonts.

## OpenSubsonic coverage
System, browsing (folders + ID3), album lists, search2/3, genres, now playing, starred, ratings,
scrobble, playlists, bookmarks, play queue (+`getPlayQueueByIndex`), shares, internet radio,
chat, users, lyrics (`.lrc`/embedded, `getLyricsBySongId`), cover art with `size`, stream with
`maxBitRate`/`format`/`timeOffset`, download, scan status/start. Auth: `u`+`p`, `u`+`t`+`s`, `apiKey`.
Extensions: `apiKeyAuthentication`, `formPost`, `songLyrics`, `indexBasedQueue`.
Podcasts, jukebox and video return empty / "not supported".

> Token auth (`t`/`s`) requires the server to know the password, so passwords are stored
> as-is in SQLite. Keep `data/` private and use HTTPS behind a reverse proxy.

## Live sync (`/ws`)
Each user has one authoritative playback state (queue, index, position, shuffle, repeat, volume,
active device). Every open browser tab is a *device*: any device can send commands
(`play`, `pause`, `seek`, `next`, `transfer`, `set_queue`, …); only the active device plays audio and
reports `progress` / `ended`. Pick "Play on…" in the player to hand playback to another device. The
state is persisted and shared with the Subsonic `getPlayQueue` / `savePlayQueue` calls.

## Scan progress
Scans broadcast `{phase, done, total, added, updated, removed, artwork}` ~4×/s over the same
socket; the sidebar and Settings show a live progress bar. `getScanStatus` works for other clients.

## Develop
`make css` rebuilds Tailwind (`web/src/input.css`); templates/static are embedded in the binary.
