# Changelog

## Unreleased

- TV: a new pack in the visualizer, Front panels, for a display built into an amplifier or a rack. Thirty panels seen straight on: blue twin meters, a fluorescent display, an oscilloscope, nixie tubes, a flip board, a silver receiver, a cassette deck, a reel-to-reel machine, a gold amplifier, an equalizer whose sliders move, a steampunk machine with glowing oil in glass tubes, a cyberpunk screen, an old radio with a green eye, a clockwork whose wheels turn, a pocket synth, a jukebox, an airplane cockpit, a pinball machine, a submarine sonar, a modular synth and five car stereos: chrome from 1960, a cassette from 1985, dolphins from 1998, copper, and a tuner with flames. The last five are plain, on black: a ring, a ribbon of light, dots, capsules and a watch. Each shows the song, its progress and whether it plays or is paused.
- TV: the High-end scenes pack is on the TV too. Most TVs are too slow for it.
- Web: a new pack in the visualizer, High-end scenes, for fast graphics cards. The first is a fountain: 40 jets play the spectrum, with simulated drops and waves, lamps under the water and a night city behind, filmed by a camera that circles the row and comes close. The second is a disco ball: mirror tiles that reflect the lasers, the lamps and the smoke round them, with a camera that goes in until single tiles fill the picture. The third is an orb of glowing paint in water: the song leaves it as a waveform of liquid paint that curls and dissolves, in strong colors that change as it plays, lit by colored lamps from the sides. Then five more: liquid metal whose spikes are the spectrum, a plasma globe with a thread for every part of the sound, two rows of Tesla coils that strike across the aisle on strong beats, an old table radio with a green eye and a lit dial, and a hi-fi stack with tubes, two meters and a turning record. The last is a marble machine that plays with the song.
- Web: a visualizer in the full player, with the visualizer folder on the server (`docs/visualizer.md`): BelViz's themes, over https in a browser with WebGPU, and the MilkDrop presets drawn by projectM, over http too. V shows it, P changes the pack, ↓ and ↑ go through the presets, R picks one, S searches them in all packs, F fills the window, T shows the song, the time and the temperature over MilkDrop presets, I the frame rate and ? lists the keys. What a key did shows on the picture for a moment. Settings has its preset, how often it changes, quality, a limit of 30 frames a second and the frame rate; the desktop app has the same.
- Web: Settings is grouped by subject. Devices and speakers are one list: a speaker can be shown, hidden for you, or (by an admin) hidden for everyone. The server address shown for other apps is the one the page was opened with.
- Web: ← and → change the song in the full player.
- Server: a scan that cannot read a folder or a file, because of a bad disk or a missing drive, no longer removes its songs, their likes or the imported playlists.
- Server: far less work for the disk that holds the music. The hourly scan, which asked for the date and size of every file, is gone. At start only folders that changed are listed, and only files the library does not know are opened. Deleted songs are removed by a check at 4 in the morning (`BEESONIC_CHECK_AT`), or when one is played and its file is gone. A song whose file changes while the server runs is read again. A music folder on a network drive that does not report changes needs `BEESONIC_SCAN_INTERVAL`; **Scan for changes** compares names too, and **Full rescan** reads every file again, which also finds songs edited while the server was off.
- Server: writes less to the disk. Covers are cut only to the sizes asked for, and with `BEESONIC_YT_TMP` YouTube downloads are fetched and converted in a folder on another disk. A cover left empty when the power or the disk went is made again.
- Web: a song without a cover shows a placeholder in the player.
- A desktop app for Macs with Apple silicon, an early version: the web player in a window, with the visualizer (BelViz themes, MilkDrop on projectM) in the cover's place or filling the window. See `docs/desktop-app.md`.
- Web: the full player has a device picker, a mute button and a volume slider, and the volume sliders follow changes made on other devices. Its queue fits more of each title and shows how much is left, and a long title no longer pushes the player off a narrow screen.
- Settings → Devices on the web and phone: show or hide each device in your device list. BeeSonic TVs and LinkPlay speakers have a gear that opens their settings (a TV's page on the home network).
- Phone: when Android Auto connects while the phone controls a TV, a speaker or the web player, playback moves to the phone. Paused music stays paused, and a device picked during the drive is kept.
- Phone: Settings is split into sections, each on its own page.
- TV: the settings page saves as you change it, and is served while the app runs in the background.
- TV: a song played on the TV from another device brings the app to the screen (Android 10 and later need "display over other apps" allowed).
- Speakers: any UPnP/DLNA media renderer on the home network (a Hisense VIDAA TV, other smart TVs) is found and played on like the LinkPlay and Cast speakers, shared with every account at home. A TV shows the title, artist and cover (MP3s sent to speakers carry a small tag with a square cover); changing songs no longer flashes the TV's last input.
- Speakers (LinkPlay, Google Cast) are the home's, not one account's: every account at home sees them and plays on them. A free speaker is taken by a pick; one somebody is listening on is asked for, and taken at once when none of their devices is on to answer. The physical keys play the library of whoever saved them. Settings → TVs lets an admin free a TV's device id.
- A phone is no longer offered as a play target by the web, the TV or other phones (Settings → "Let other devices play on this phone" turns it back on).
- Each TV has its own guest account, for that TV at home only. When playback moves off a TV that was picked (to your phone, say), the TV goes back to its own account with the queue it had, and plays on by itself from there. Disconnect on the TV does the same.
- Joining: a TV nobody has picked can be joined from the phone's device list, or taken. An account's session on a TV can be joined by others at home only if its owner turns on "Let others at home join my session" (off by default); they can play, pause, skip, seek and add songs, and turning it off sends everybody out. A TV that is somebody's is no longer taken by a pick: ask its owner, who answers yes or no, and an account asks once per session. Disconnect on the TV frees it.
- The server keeps one playback room for each account for as long as it runs, so devices that connect and leave at the same moment can no longer end up in separate rooms.
- Cast: a full playlist push replaces the queue only on a TV nobody has picked. On somebody's account a cast adds songs after the current one.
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
- TV: a visualizer for audio mode, in the player or full screen: animated scenes drawn by BelViz (boomboxes, an island, graffiti, a snowy cabin and more), with the song's title, artist and, in some, its cover in the scene, or MilkDrop presets drawn by projectM (classic 124, full 277), chosen on the settings page. It can start with each song and show its frame rate; the settings page lists the presets with search, starts one at once, and has favorites, play order and how long one stays.
- Lyrics: the server fetches timed lyrics from LRCLIB for songs that have none of their own, keeps them, and serves them to the apps (`-online-lyrics=false` turns it off).
- TV: a QR code on the setup screen and in Settings opens the TV's settings page on your phone.
- TV: visualizer quality (Low, Normal, High, Full), in Settings and on the settings page.
- TV: the visualizer can be limited to 30 frames a second, in Settings and on the settings page.

## 1.0.1-beta

First public release.

- Server for Linux (x86-64, arm64, armv7), macOS and Windows, with installers.
- Web player, Android phone app and Android TV app.
- Playback shared live between devices, crossfade, endless radio mode.
- Shared TV: guest by default, taken over from any account at home.
- Optional YouTube search, playback and downloads.
