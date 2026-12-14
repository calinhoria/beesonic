#!/usr/bin/env python3
"""Packs the water preset's art into assets/pool: tv/pool/items.png (4 x 4 floats on flat green) and
tv/pool/plants.png (4 x 4 plants on flat magenta), each cut out of its colour and fitted to a 256 x 256 square of a
1024 x 1024 sheet with alpha, in the same order.

  python3 tools/pool_pack.py
"""
import os

from PIL import Image, ImageFilter

HERE = os.path.dirname(os.path.abspath(__file__))
SRC = os.path.join(HERE, "..", "pool")
OUT = os.path.join(HERE, "..", "app", "src", "main", "assets", "pool")
CELL, PAD = 256, 4


def cut(picture, magenta):
    """The thing alone: see-through where the picture is the key colour, its edges cleared of that light."""
    picture = picture.convert("RGB")
    out = []
    for r, g, b in picture.getdata():
        key = min(r, b) - g if magenta else g - max(r, b)
        alpha = max(0, min(255, round((110 - key) * 255 / 80)))
        if key > 0:
            r, g, b = (r - key, g, b - key) if magenta else (r, max(r, b), b)
        out.append((r, g, b, alpha))
    result = Image.new("RGBA", picture.size)
    result.putdata(out)
    result.putalpha(result.getchannel("A").filter(ImageFilter.MinFilter(3)))
    return result


def pack(name, magenta):
    sheet = Image.open(os.path.join(SRC, name + ".png"))
    w, h = sheet.width // 4, sheet.height // 4
    atlas = Image.new("RGBA", (CELL * 4, CELL * 4))
    for n in range(16):
        thing = cut(sheet.crop((n % 4 * w, n // 4 * h, (n % 4 + 1) * w, (n // 4 + 1) * h)), magenta)
        thing = thing.crop(thing.getchannel("A").point(lambda v: 255 if v > 40 else 0).getbbox())
        k = (CELL - 2 * PAD) / max(thing.size)
        thing = thing.resize((round(thing.width * k), round(thing.height * k)), Image.LANCZOS)
        atlas.paste(thing, (n % 4 * CELL + (CELL - thing.width) // 2, n // 4 * CELL + (CELL - thing.height) // 2))
    os.makedirs(OUT, exist_ok=True)
    atlas.save(os.path.join(OUT, name + ".png"), optimize=True)
    print(name, os.path.getsize(os.path.join(OUT, name + ".png")) // 1024, "KB")


if __name__ == "__main__":
    pack("items", False)
    pack("plants", True)
