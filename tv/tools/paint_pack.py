#!/usr/bin/env python3
"""Packs the painted preset's art (tv/paint) into the app's assets (assets/paint).

The pictures are sheets painted black and white on flat blue (#0000FF), 4 across and 3 down; icons.json says which cell
(0..11, row by row) each one is in, the words that call for it, how it moves and how its card is laid out (viz/Painted.kt
has the meanings). A picture of its own may be given as "file" instead of "sheet" and "cell": add a picture and an entry,
run this, and songs use it. Each becomes <name>.png, red = black paint, green = white paint, cut to what is painted.

strokes.png is a sheet of brush strokes, black on white, 2 across and 4 down: stroke0..7.png, their coverage.
paper.png is paint on paper in grey: paper.png, red = its strokes, green = the same much stronger (the wipe's edge).

  python3 tools/paint_pack.py
"""
import json
import os

from PIL import Image, ImageStat

HERE = os.path.dirname(os.path.abspath(__file__))
SRC = os.path.join(HERE, "..", "paint")
OUT = os.path.join(HERE, "..", "app", "src", "main", "assets", "paint")
MAX_SIDE = 512
STROKE_W = 768
PAPER = (1024, 576)


def levels(channel, low=24, high=232):
    return channel.point(lambda v: max(0, min(255, round((v - low) * 255 / (high - low)))))


def icon(picture):
    """Black paint and white paint of a picture on blue, cut to what is painted."""
    r, g, b = picture.convert("RGB").split()
    ink = levels(b.point(lambda v: 255 - v))
    white = levels(r)
    box = Image.merge("RGB", (ink, white, Image.new("L", picture.size))).getbbox()
    out = Image.merge("RGB", (ink, white, Image.new("L", picture.size))).crop(box)
    out.thumbnail((MAX_SIDE, MAX_SIDE), Image.LANCZOS)
    return out


def cell(sheet, n, across, down):
    w, h = sheet.width // across, sheet.height // down
    return sheet.crop((n % across * w, n // across * h, (n % across + 1) * w, (n // across + 1) * h))


def main():
    os.makedirs(OUT, exist_ok=True)
    with open(os.path.join(SRC, "icons.json")) as f:
        book = json.load(f)
    sheets, icons = {}, []
    for entry in book["icons"]:
        if "file" in entry:
            picture = Image.open(os.path.join(SRC, entry["file"]))
        else:
            name = entry["sheet"]
            sheets.setdefault(name, Image.open(os.path.join(SRC, name + ".png")))
            picture = cell(sheets[name], entry["cell"], 4, 3)
        icon(picture).save(os.path.join(OUT, entry["name"] + ".png"), optimize=True)
        icons.append({k: v for k, v in entry.items() if k not in ("sheet", "cell", "file")})
    strokes = Image.open(os.path.join(SRC, "strokes.png")).convert("L")
    for n in range(8):
        ink = levels(cell(strokes, n, 2, 4).point(lambda v: 255 - v), 60, 200)
        ink = ink.crop(ink.getbbox())
        ink.resize((STROKE_W, round(ink.height * STROKE_W / ink.width)), Image.LANCZOS).save(os.path.join(OUT, f"stroke{n}.png"), optimize=True)
    grey = Image.open(os.path.join(SRC, "paper.png")).convert("L").resize(PAPER, Image.LANCZOS)
    stat = ImageStat.Stat(grey)
    mean, spread = stat.mean[0], stat.stddev[0]
    def spreadto(k):
        return grey.point(lambda v: max(0, min(255, round(128 + (v - mean) * k / spread))))
    Image.merge("RGB", (spreadto(34), spreadto(110), Image.new("L", PAPER))).save(os.path.join(OUT, "paper.png"), optimize=True)
    with open(os.path.join(OUT, "icons.json"), "w") as f:
        json.dump({"strokes": 8, "scenery": book["scenery"], "icons": icons}, f, indent=1, ensure_ascii=False)
    print(len(icons), "pictures,", sum(os.path.getsize(os.path.join(OUT, x)) for x in os.listdir(OUT)) // 1024, "KB")


if __name__ == "__main__":
    main()
