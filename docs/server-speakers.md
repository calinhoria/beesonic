# Server-controlled speakers

Set these environment variables on a server on the same trusted LAN as the receivers and restart BeeSonic.

- `BEESONIC_SPEAKER_USER` selects the BeeSonic account that can control the speakers.
- `BEESONIC_SPEAKER_URL` is the server origin reachable by the speaker, for example `http://192.168.1.90:5082`.
- `BEESONIC_LINKPLAY` is optional. It can supply a private IPv4 address as a fallback when multicast is blocked.

The first two settings enable automatic LinkPlay discovery via SSDP and Google Cast discovery via IPv4 mDNS.
Every 30 seconds the server looks for the Wiimu PlayQueue service and verifies LinkPlay devices with
`getStatusEx`. It identifies each speaker by UUID, so a DHCP address change updates the existing output.
After three minutes without announcements, a final direct check determines whether to remove a speaker.
If a network change interrupts a stream, select the rediscovered speaker and resume playback. The server uses the default media receiver.
LinkPlay uses the speaker's HTTP control interface. Use these features only on trusted networks. Cast uses
self-signed certificates without device authentication, and LinkPlay commands travel in clear text.

Select the speaker in BeeSonic's device list and start playback. The server owns the queue even when every
controller disconnects. Select another output to stop the speaker. Each track gets a random stream URL
which expires on unload. Audio is sent in its original format. Receiver codec support and seek behavior
vary. Crossfade is unavailable. Restarting the server ends the session.

## LinkPlay controls on Android

In the device picker, tap the sliders beside a LinkPlay speaker to open its controls without transferring
the queue. Mute and equalizer mode are read back from the speaker. The Audio Pro C5I reports numeric
modes 0 through 6. The panel lists the hardware preset slots and disables empty slots. Playing a saved
station replaces the speaker's current stream and leaves the BeeSonic queue intact. Tap Stop to stop
a preset started here. Station availability depends on the radio provider. This panel does not write
or erase presets. Equalizer and preset listing require the receiver's UPnP service on port 49152.
