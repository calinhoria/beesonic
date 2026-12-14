#!/usr/bin/env python3
"""Packs the tiled floor's things (tiles/items.png, 4 x 4 on flat green) into assets/tiles/items.png.

Each thing is cut out of the green, its edges cleared of green light, and fitted to a 256 x 256 square of a
1024 x 1024 sheet with alpha, in the same order. Their sizes on the floor are TILE_ITEMS (viz/Tiles.kt).

  python3 tools/tiles_pack.py
"""
import os

from PIL import Image, ImageFilter

HERE = os.path.dirname(os.path.abspath(__file__))
SRC = os.path.join(HERE, "..", "tiles", "items.png")
OUT = os.path.join(HERE, "..", "app", "src", "main", "assets", "tiles", "items.png")
CELL, PAD = 256, 6


def cut(picture):
    """The thing alone: see-through where the picture is green."""
    picture = picture.convert("RGB")
    out = []
    for r, g, b in picture.getdata():
        green = g - max(r, b)
        alpha = max(0, min(255, round((110 - green) * 255 / 80)))
        out.append((r, min(g, max(r, b)) if green > 0 else g, b, alpha))
    cut = Image.new("RGBA", picture.size)
    cut.putdata(out)
    # A hair off the edge, where the green shone on it.
    cut.putalpha(cut.getchannel("A").filter(ImageFilter.MinFilter(3)))
    return cut


def main():
    sheet = Image.open(SRC)
    w, h = sheet.width // 4, sheet.height // 4
    atlas = Image.new("RGBA", (CELL * 4, CELL * 4))
    for n in range(16):
        thing = cut(sheet.crop((n % 4 * w, n // 4 * h, (n % 4 + 1) * w, (n // 4 + 1) * h)))
        thing = thing.crop(thing.getchannel("A").point(lambda v: 255 if v > 40 else 0).getbbox())
        k = (CELL - 2 * PAD) / max(thing.size)
        thing = thing.resize((round(thing.width * k), round(thing.height * k)), Image.LANCZOS)
        atlas.paste(thing, (n % 4 * CELL + (CELL - thing.width) // 2, n // 4 * CELL + (CELL - thing.height) // 2))
    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    atlas.save(OUT, optimize=True)
    print(os.path.getsize(OUT) // 1024, "KB")


if __name__ == "__main__":
    main()
