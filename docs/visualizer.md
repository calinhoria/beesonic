# Visualizer in the browser

The web player can show the BelViz themes in the cover's place. It needs:

- **https** (or localhost): browsers allow WebGPU nowhere else.
- A browser with **WebGPU**, such as a recent Chrome, Edge or Safari. Not on iPhone or iPad, where it would stop the
  music when the screen turns off.
- The **visualizer folder** on the server, about 100 MB. It is not part of the program; without it everything else works.

Settings → Visualizer says which of these is missing. The [desktop app](desktop-app.md) needs none of them and also has
the MilkDrop presets.

## Make the folder

With [BelViz](https://github.com/calinhoria/belviz) beside this repository:

```sh
../belviz/web/build.sh
scripts/visualizer.sh ../belviz/web/pkg visualizer
```

Copy `visualizer` into the server's data folder (`BEESONIC_DATA`), or set `BEESONIC_VISUALIZER` to where it is. No
restart is needed. The server reads it only when somebody turns the visualizer on, one theme at a time.
