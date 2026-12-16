# Phone app

Android 8 or newer.

## Install

Download `beesonic-phone-….apk` from the [releases page](https://github.com/calinhoria/beesonic/releases) on the
phone, open it, and allow your browser to install apps when Android asks.

<img src="screenshots/phone-home.png" width="230" alt="Home"> <img src="screenshots/phone-player.png" width="230" alt="Player"> <img src="screenshots/phone-library.png" width="230" alt="Library">

## Sign in

Enter the server address (`http://192.168.1.10:4533`, or your public `https://` address), your username and password.

If you use a public address, also set **Settings → Local address** to the server's address on your home network. The
app uses it whenever it can reach it.

## What you can do

- Browse and search your library, playlists, internet radio and, if the server has it, YouTube. Search can show one kind only (songs, playlists, albums, artists) and lists your recent searches, shared with your other devices.
- Control what plays anywhere: open the device list in the player to move playback to another device.
- Offline mode: keep songs on the phone, in the app's own storage or a folder you choose. Uninstalling the app does
  not remove songs saved in a folder you chose.
- Crossfade between songs.

## Playing on the TV

Open the device list in the player and choose a TV of the home. If nobody has picked it you can **Join session**, to play and queue together with whoever else is there, or **Take over**, which switches it to your account. If somebody else has it you can **Join session** only when they have turned on **Let others at home join my session** (off by default; you can play, skip and add songs, and they can turn it off to send everybody out), or **Ask to take over**: they answer yes or no, and you can ask once in a session. Choosing **This phone** again moves playback back to the phone, and the TV carries on by itself with the queue it had.

A phone is not shown in the device lists of other devices. **Settings → Let other devices play on this phone** changes that.

<img src="screenshots/phone-devices.png" width="230" alt="Device list with the shared TV">

## Build from source

Needs JDK 17 and the Android SDK.

```bash
cd android && ./gradlew assembleDebug
```
