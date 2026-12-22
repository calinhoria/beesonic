# Desktop app

The server's web player in a window of its own, with a visualizer. An early version, for **Macs with Apple silicon**
(M1 or later). Windows and Linux are planned; until then, use the web player in a browser there.

## Install

1. Download `BeeSonic_…_aarch64.dmg` from the [releases](https://github.com/calinhoria/beesonic/releases) (named "BeeSonic desktop").
2. Open it and drag BeeSonic to Applications.
3. The app is not signed with an Apple certificate, so macOS stops the first start. Open **System Settings → Privacy &
   Security**, scroll down and choose **Open Anyway**.
4. Type your server's address, with its path if it has one, such as `http://192.168.1.10:4533` or
   `https://music.example/beesonic/`, and sign in. The app remembers it; **Server → Change Server…** asks again.

The visualizer needs a server built from `main` on 22 December 2026 or later (newer than 1.0.1-beta).

## Visualizer

Open the full player. The buttons under the controls turn the visualizer on, pick another preset and fill the window
(Esc or a double-click goes back). The **Visualizer** menu has every preset by name: BelViz themes, MilkDrop classic
and MilkDrop full. It draws only while this computer plays. Settings → Visualizer has the quality,
a limit of 30 frames a second, the frame rate and how often the preset changes.

| Keys | |
|---|---|
| ⇧⌘V | show or hide |
| ⇧⌘F | fill the window |
| ⇧⌘→ / ⇧⌘← | next / previous preset |
| ⇧⌘R | random preset |

In the full player the [web player's keys](visualizer.md#keys) work too, such as V, P, S, F and the arrows.

## Build

Needs Rust, CMake, Xcode's command line tools and Node.

```sh
cd desktop/src-tauri
cargo run                          # try it
npx @tauri-apps/cli@2 build        # target/release/bundle/dmg
```
