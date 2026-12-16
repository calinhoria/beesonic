# Server-controlled speakers

Set these environment variables on a server on the same trusted LAN as the receivers and restart BeeSonic.

- `BEESONIC_SPEAKER_USER` names the account that holds the speakers when the server starts, and owns the
  physical keys saved before speakers were shared. Every account at home can use the speakers (see below).
- `BEESONIC_SPEAKER_URL` is the server origin reachable by the speaker, for example `http://192.168.1.90:5082`.
- `BEESONIC_LINKPLAY` is optional. It can supply a private IPv4 address as a fallback when multicast is blocked.

The first two settings enable automatic LinkPlay discovery via SSDP, Google Cast discovery via IPv4 mDNS, and
discovery of other UPnP/DLNA media renderers via SSDP (smart TVs such as Hisense VIDAA, DLNA apps). A renderer shows as
"*its name* · DLNA". LinkPlay speakers and TVs running the BeeSonic app are left out, as they are devices already.
Every 30 seconds the server looks for the Wiimu PlayQueue service and verifies LinkPlay devices with
`getStatusEx`. It identifies each speaker by UUID, so a DHCP address change updates the existing output.
After three minutes without announcements, a final direct check determines whether to remove a speaker.
If a network change interrupts a stream, select the rediscovered speaker and resume playback. The server uses the default media receiver.
LinkPlay uses the speaker's HTTP control interface. Use these features only on trusted networks. Cast uses
self-signed certificates without device authentication, and LinkPlay commands travel in clear text.

## Sharing the speakers at home

Every account on the home network sees every speaker in its device list. A speaker plays the session of
whoever picked it last, its holder:

- If the holder is not playing on it (stopped, paused, or playing elsewhere), another account picks it and gets it
  at once. The holder's queue stays, paused.
- If the holder is listening on it, the speaker shows "*name* is listening". A pick sends the holder's devices a
  request, once per holder. If the holder says yes, the speaker moves. If none of the holder's devices is
  on to answer, the speaker moves at once.

Any account at home can read a speaker's settings. Only the holder can change volume, mute, equalizer and stations,
or anyone while the speaker is free. Starting a station or saving a key from a device makes that account the holder.
The physical keys are one set per speaker. Each key plays the song or playlist of the account that saved it, in
that account's session.

## Playback

Select the speaker in BeeSonic's device list and start playback. The server owns the queue even when every
controller disconnects. Select another output to stop the speaker. Each track gets a random stream URL
which expires on unload. Audio is sent in its original format. Receiver codec support and seek behavior
vary. Crossfade is unavailable. Restarting the server ends the session.

## LinkPlay controls on Android

In the device picker, tap the sliders beside a LinkPlay speaker to open its controls without transferring
the queue. Mute and equalizer mode are read back from the speaker. The Audio Pro C5I reports numeric
modes 0 through 6. Equalizer and preset listing require the receiver's UPnP service on port 49152.

Tap the pencil beside one of the four physical buttons on the C5I. Choose the current BeeSonic
song or radio station, or pick a non-empty playlist. Check the button number and confirm the save.
Replacing an assigned button requires an explicit confirmation. The server checks its current label
again before writing. Press the button on the speaker or tap Play in the app to recall it.

BeeSonic presets store a private trigger URL on the speaker. Keep the server address stable and
reachable from the speaker. The server resolves playlist contents at recall time (up to 2,000 tracks)
and starts the selected queue from the beginning. A brief silence during handoff is normal.
Removing a song or playlist may make its preset unavailable. Native radio presets remain independent
of BeeSonic. Their availability depends on the radio provider.

While remote playback is active, BeeSonic publishes a remote Android media session. The hardware
volume keys and speaker slider adjust the receiver. Android decides which session gets the volume
keys in the background. Selecting this phone restores local volume control.
