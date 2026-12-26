# Visualizer in the browser

The web player can show the TV's visualizer in the cover's place: the BelViz themes, the front panels, and the MilkDrop presets drawn by
projectM. Not on iPhone or iPad, where it would stop the music when the screen turns off.

| | needs |
|---|---|
| MilkDrop classic (124) and full (277) | WebGL 2, which current browsers have; http is enough |
| BelViz themes, the front panels, the high-end scenes and the party themes | **https** (or localhost) and **WebGPU**, such as a recent Chrome, Edge or Safari |

The front panels are 56 fronts of hi-fi machines and displays with the song, its progress and a play or pause sign.

The high-end scenes are computed and lit as they play: a fountain whose jets are the spectrum, a disco ball with
lasers and smoke, an orb of paint in water that the song leaves as a waveform, liquid metal, a plasma globe, Tesla
coils, an old radio, a hi-fi stack, a marble machine, a drive through a
rainy city at night, and ink in water. They are for a fast graphics card; a lower quality in Settings → Visualizer
makes them lighter.

The 21 party themes are for a projector in a dark room: a wall that breaks into blocks, a tunnel, a mandala, an eye,
neon dancers, five eras (a 1977 disco, a 1985 arcade, a 1992 rave, a 1967 light show, a 1925 ballroom), five places
(Las Vegas, Ibiza, Rio, Tokyo and a Full Moon beach) and six festivals (Untold, Tomorrowland, Coachella, Burning Man,
Glastonbury and Oktoberfest). Press F for the whole window.

All need the **visualizer folder** on the server, about 175 MB. It is not part of the program; without it everything
else works. Settings → Visualizer says what is missing. The [desktop app](desktop-app.md) needs none of this.

A few files of the full pack have mistakes that projectM does not accept. Going through the presets skips them.

## Keys

In the full player:

| Key | |
|---|---|
| V | show or hide |
| P | next pack: BelViz themes, front panels, high-end scenes, party, MilkDrop classic, MilkDrop full |
| ↓ / ↑ | next, previous preset |
| R | random preset |
| S | search the presets of all packs |
| T | show or hide the song, the time and the temperature over MilkDrop presets and scenes |
| I | show or hide the frame rate |
| ← / → | previous, next song |
| ? | show these keys |
| F | fill the window; Esc goes back |

What a key did, such as the new preset's name or the song, shows on the picture for a moment.

The temperature is from [Open-Meteo](https://open-meteo.com), for the city in Settings → Visualizer. Without a city the
server asks [ipwho.is](https://ipwho.is) where its internet address is. Neither is asked while the text is hidden.

## Make the folder

With [BelViz](https://github.com/calinhoria/belviz) beside this repository, and Emscripten and CMake for projectM:

```sh
../belviz/web/build.sh
server/web/projectm/build.sh projectm-web
scripts/visualizer.sh ../belviz/web/pkg projectm-web visualizer
```

Copy `visualizer` into the server's data folder (`BEESONIC_DATA`), or set `BEESONIC_VISUALIZER` to where it is. No
restart is needed. The server reads it only when somebody turns the visualizer on, one preset at a time.
