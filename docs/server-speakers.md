# Server-controlled speakers

Set these environment variables on a server on the same trusted LAN as the receivers and restart BeeSonic.

- `BEESONIC_SPEAKER_USER` selects the BeeSonic account that can control the speakers.
- `BEESONIC_SPEAKER_URL` is the server origin reachable by the speaker, for example `http://192.168.1.90:5082`.
- `BEESONIC_LINKPLAY` optionally specifies one LinkPlay speaker by private IPv4 address. A DHCP reservation is recommended.

The first two settings enable Google Cast discovery over IPv4 mDNS. The server uses the default media receiver.
LinkPlay uses the speaker's HTTP control interface. Use these features only on trusted networks. Cast uses
self-signed certificates without device authentication, and LinkPlay commands travel in clear text.

Select the speaker in BeeSonic's device list and start playback. The server owns the queue even when every
controller disconnects. Select another output to stop the speaker. Each track gets a random stream URL
which expires on unload. Audio is sent in its original format. Receiver codec support and seek behavior
vary. Crossfade is unavailable. Restarting the server ends the session.
