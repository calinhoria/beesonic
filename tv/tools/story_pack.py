#!/usr/bin/env python3
"""Packs the story preset's art (tv/story) into the app's assets (assets/story).

Each scene is a folder in tv/story with a scene.json and up to four layer pictures, far.png, mid.png, near.png and
front.png: black shapes on white, any size (they are fitted to SCENE_W x SCENE_H). The four become the R, G, B and A of
one 1024x683 picture (about a texel for each pixel the TV draws), stored as raw RGBA rows compressed with zlib (<scene>.rgba.z), so the app can hand it to the GPU as it is,
with no colour handling in between. A layer that is missing is empty.

scene.json (all optional):
  start     true: a journey may begin here
  tone      "main" or "second": the cover colour the scene is painted in (the second is the one most unlike the main)
  sky       "dusk", "night" or "none" (none: the far tone)
  moon      true: a moon low in the sky, behind everything
  rain      true: thin rain over the scene
  fog       0..1: a band of light haze behind the near layers
  windows   a layer whose white holes (shapes enclosed by black) are lit windows: they become the near layer, drawn light
  kaleido   true: the scene is seen through a kaleidoscope
  move      how the camera moves while the scene is on: drift, push (slowly in), sink (slowly down), rise, right
  text      where lyric lines may go: centre, upper-left, lower, right, huge (one or two words, across the screen)
  actors    actors that may cross the scene (tv/story/actors)
  enter     how the scene may be come into: dolly (through the scene before), pan-down, pan-up, pan-right, kaleido, cut
  next      the scenes that may come after it

Actors are pictures in tv/story/actors, named in actors.json with their path (run: along the ground, fly: across the
sky), speed (screen widths a second) and size (of the screen's height). An actor may move: "flock" names a picture with
two frames side by side (wings up, wings down), and a flock of "count" of it is made, each bird in both frames, half of
them a beat behind the others, so they flap as they fly. Up to 16 cells go in one 1024x1024 atlas, four in each channel,
as 512x512 cells; a moving actor takes two.

  python3 tools/story_pack.py
"""
import json
import os
import random
import zlib

from PIL import Image, ImageDraw, ImageFilter

HERE = os.path.dirname(os.path.abspath(__file__))
SRC = os.path.join(HERE, "..", "story")
OUT = os.path.join(HERE, "..", "app", "src", "main", "assets", "story")
SCENE_W, SCENE_H = 1024, 683
LAYERS = ["far", "mid", "near", "front"]
ATLAS, CELL = 1024, 512
MOVES = {"drift", "push", "sink", "rise", "right"}
TEXTS = {"centre", "upper-left", "lower", "right", "huge"}
ENTERS = {"dolly", "pan-down", "pan-up", "pan-right", "kaleido", "cut"}


def mask(path, size):
    """The black shapes of a picture as 0..255, fitted to cover [size], with soft edges kept."""
    picture = Image.open(path).convert("L")
    w, h = size
    scale = max(w / picture.width, h / picture.height)
    picture = picture.resize((round(picture.width * scale), round(picture.height * scale)), Image.LANCZOS)
    left, top = (picture.width - w) // 2, (picture.height - h) // 2
    picture = picture.crop((left, top, left + w, top + h))
    # Dark is shape; grey edges stay part way, anything near white is nothing.
    return picture.point(lambda v: max(0, min(255, round((200 - v) * 255 / 150))))


def windows(shape):
    """Splits a layer whose lit windows are white holes: the layer with its holes filled, and the holes alone."""
    solid = shape.point(lambda v: 255 if v > 127 else 0)
    outside = solid.copy()
    # Everything white that the edges reach is outside; what is left white is enclosed.
    for x in range(0, outside.width, 16):
        for y in (0, outside.height - 1):
            if outside.getpixel((x, y)) == 0:
                ImageDraw.floodfill(outside, (x, y), 128)
    for y in range(0, outside.height, 16):
        for x in (0, outside.width - 1):
            if outside.getpixel((x, y)) == 0:
                ImageDraw.floodfill(outside, (x, y), 128)
    holes = outside.point(lambda v: 255 if v == 0 else 0)
    filled = shape.copy()
    filled.paste(255, mask=holes)
    return filled, holes.filter(ImageFilter.GaussianBlur(0.8))


def save(path, image):
    with open(path, "wb") as f:
        f.write(zlib.compress(image.tobytes(), 9))


def scenes():
    out = []
    for name in sorted(os.listdir(SRC)):
        folder = os.path.join(SRC, name)
        if name == "actors" or not os.path.isfile(os.path.join(folder, "scene.json")):
            continue
        with open(os.path.join(folder, "scene.json")) as f:
            meta = json.load(f)
        layers = {}
        for layer in LAYERS:
            path = os.path.join(folder, layer + ".png")
            layers[layer] = mask(path, (SCENE_W, SCENE_H)) if os.path.isfile(path) else Image.new("L", (SCENE_W, SCENE_H), 0)
        if meta.get("windows") in LAYERS:
            layers[meta["windows"]], layers["near"] = windows(layers[meta["windows"]])
        save(os.path.join(OUT, name + ".rgba.z"), Image.merge("RGBA", [layers[l] for l in LAYERS]))
        assert meta.get("move", "drift") in MOVES, f"{name}: move"
        assert set(meta.get("text", ["centre"])) <= TEXTS, f"{name}: text"
        assert set(meta.get("enter", ["cut"])) <= ENTERS, f"{name}: enter"
        out.append({
            "name": name,
            "file": f"story/{name}.rgba.z",
            "start": bool(meta.get("start", False)),
            "tone": meta.get("tone", "main"),
            "sky": meta.get("sky", "dusk"),
            "moon": bool(meta.get("moon", False)),
            "rain": bool(meta.get("rain", False)),
            "fog": float(meta.get("fog", 0)),
            "glow": meta.get("windows") in LAYERS,
            "kaleido": bool(meta.get("kaleido", False)),
            "move": meta.get("move", "drift"),
            "text": meta.get("text", ["centre"]),
            "actors": meta.get("actors", []),
            "enter": meta.get("enter", ["cut"]),
            "next": meta.get("next", []),
        })
    names = {s["name"] for s in out}
    for s in out:
        s["next"] = [n for n in s["next"] if n in names] or [n for n in sorted(names) if n != s["name"]][:1]
    return out


def flock(path, count, seed):
    """Two frames of a flock from a two-frame picture of one bird: the same birds in the same places, wings by turns."""
    sheet = Image.open(path).convert("L")
    half = sheet.width // 2
    frames = [mask_of(sheet.crop((0, 0, half, sheet.height))), mask_of(sheet.crop((half, 0, sheet.width, sheet.height)))]
    # Lined up on the beak (the rightmost point of a bird flying right), one box round both, so the body stays put.
    boxes = [f.getbbox() or (0, 0, 1, 1) for f in frames]
    shift = [boxes[0][2] - b[2] for b in boxes]
    box = (min(b[0] + d for b, d in zip(boxes, shift)), min(b[1] for b in boxes), boxes[0][2], max(b[3] for b in boxes))
    frames = [f.crop((box[0] - d, box[1], box[2] - d, box[3])) for f, d in zip(frames, shift)]
    w, h = CELL, CELL * 2 // 3
    out = [Image.new("L", (w, h), 0), Image.new("L", (w, h), 0)]
    rnd = random.Random(seed)
    placed = []
    for i in range(count):
        scale = rnd.uniform(0.07, 0.16)
        bw = max(4, round(w * scale)); bh = max(4, round(bw * frames[0].height / frames[0].width))
        for _ in range(40):
            x, y = rnd.randint(0, w - bw), rnd.randint(0, h - bh)
            if all(abs(x - px) > (bw + pw) * 0.6 or abs(y - py) > (bh + ph) * 0.6 for px, py, pw, ph in placed):
                break
        placed.append((x, y, bw, bh))
        for k in range(2):
            bird = frames[(k + i) % 2].resize((bw, bh), Image.LANCZOS)
            out[k].paste(255, (x, y), bird)
    return out


def mask_of(picture):
    return picture.point(lambda v: max(0, min(255, round((200 - v) * 255 / 150))))


def actors():
    path = os.path.join(SRC, "actors", "actors.json")
    if not os.path.isfile(path):
        return []
    with open(path) as f:
        meta = json.load(f)
    channels = [Image.new("L", (ATLAS, ATLAS), 0) for _ in range(4)]
    out = []
    cell = 0
    for name, a in sorted(meta.items()):
        if a.get("flock"):
            picture = os.path.join(SRC, "actors", a["flock"])
            if not os.path.isfile(picture):
                continue
            shapes = flock(picture, int(a.get("count", 10)), name)
        else:
            picture = os.path.join(SRC, "actors", name + ".png")
            if not os.path.isfile(picture):
                continue
            shapes = [mask(picture, (CELL, CELL * 2 // 3))]
        if cell + len(shapes) > 16:
            break
        index = cell
        for shape in shapes:
            c = cell % 4
            channels[cell // 4].paste(shape, ((c % 2) * CELL, (c // 2) * CELL + CELL // 6))
            cell += 1
        out.append({"name": name, "index": index, "frames": len(shapes), "path": a.get("path", "fly"),
                    "speed": float(a.get("speed", 0.08)), "size": float(a.get("size", 0.4))})
    save(os.path.join(OUT, "actors.rgba.z"), Image.merge("RGBA", channels))
    return out


def main():
    os.makedirs(OUT, exist_ok=True)
    for old in os.listdir(OUT):
        if old.endswith(".rgba.z"):
            os.remove(os.path.join(OUT, old))
    index = {"sceneWidth": SCENE_W, "sceneHeight": SCENE_H, "atlas": ATLAS, "actorsFile": "story/actors.rgba.z",
             "scenes": scenes(), "actors": actors()}
    with open(os.path.join(OUT, "scenes.json"), "w") as f:
        json.dump(index, f, indent=1)
        f.write("\n")
    print(f"{len(index['scenes'])} scenes, {len(index['actors'])} actors")


if __name__ == "__main__":
    main()
