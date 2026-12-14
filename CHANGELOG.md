# Changelog

## Unreleased

- Per-account settings: turn YouTube off, or play YouTube songs without saving them to the library.
- TV: an option to show each song in full-screen video when it starts.
- Phone: crossfade on/off, length and curve in Settings.
- TV: black bars around a video of another shape; Settings fits on one screen.
- TV: the next song's progress bar moves smoothly.
- TV: the browser settings page has every setting, and no PIN.
- Search keeps your last 15 searches per account on the server and shows them on the web, phone and TV when the box is empty.
- Search filters on the web, phone and TV: songs, playlists, albums or artists only (songs or playlists on YouTube).
- Phone: Search keeps its results when you come back from a playlist, album or artist.
- Search results have actions on the web, phone and TV: play now, shuffle, play next, add to queue, and download for YouTube songs and playlists.
- Favorite playlists on the web, phone and TV: Home shows your playlists as Favorites (the default when you have some), Added or Last played.
- Phone: the offline download notification goes away when saving is done.
- TV: a MilkDrop visualizer (projectM, classic presets) for audio mode, in the player or full screen, with an option to start each song in it, a choice of two preset packs (classic 124, full 277), an optional frame-rate readout, and on the settings page a preset list that starts one at once, favorites, and a choice of play order.
- Lyrics: the server fetches timed lyrics from LRCLIB for songs that have none of their own, keeps them, and serves them to the apps (`-online-lyrics=false` turns it off).
- TV: a "Lyric videos" visualizer pack of nine presets, one for each song, with the cover's colours: **Lyric video** (brush capitals over the blurred cover), **Liquid Canvas** (the cover as wet paint in a gilded frame, the words painted into it), **Kinetic Typography** (each line composed differently, the cover moving inside the letters, a kaleidoscope between lines), **Painted Lyrics** (brush strokes on painted paper, with pictures that match the words), **Parallax Story Lyrics** (a camera journey through illustrated scenes) and **Tiled Floor** (each line on its own glazed tile, the camera sliding from one to the next over a floor with things lying about). **Black Tiles** adapts martin's *reflections on black tiles* for lyrics: the cover and the words mirrored in its tiles, the view moving and zooming in for each line. **Water** is a sunny pool from above with the cover as a mosaic on its floor, floats, a garden round it and each line splashing in. **Bee Nation** is a sea at dusk with moving clouds and rolling surf, and a Bee Nation emblem in a circle with spectrum rings and particles (ported from js.nation). It changes only with the song, and the artist and title line at the bottom stays hidden.
- TV: a QR code on the setup screen and in Settings opens the TV's settings page on your phone.
- TV: a "Now playing" visualizer pack with the cover, title, artist and progress beside a classic visualization (long titles and artists scroll): **Neon Scope** (a wave with drifting echoes over a grid), **Glass Bars** (spectrum bars with falling peaks), **Cover Tunnel** (rings carrying the wave outward) **Night Deck** (an eighties hi-fi with needle meters and an LED spectrum) and **Christmas Room** (a painted living room: the tree and garland lights shine in five colours, in patterns that step with the music, a fire with sparks burns over a bed of charcoal, snow falls at the window, and the song is engraved on a plaque on the mantel). Two aquariums have no progress bar, the song being part of the water: **Planted Aquascape** (the cover and song in open water, round them five 3D fish and a little school, drawn by the app's own OpenGL engine) and **Moon Jellyfish** (jellyfish pulsing with the beat, the song written in the light of plankton).
- TV: visualizer quality (Low, Normal, High, Full), in Settings and on the settings page.

## 1.0.1-beta

First public release.

- Server for Linux (x86-64, arm64, armv7), macOS and Windows, with installers.
- Web player, Android phone app and Android TV app.
- Playback shared live between devices, crossfade, endless radio mode.
- Shared TV: guest by default, taken over from any account at home.
- Optional YouTube search, playback and downloads.
