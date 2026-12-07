#!/usr/bin/env python3
"""Builds every BeeSonic logo and icon from one description of the mark (a 1024 x 1024 drawing).

The mark was designed with an image model and redrawn here as vectors, so that it is sharp
at any size. Needs rsvg-convert, fontTools and nunito-700.ttf (Nunito Bold, SIL OFL, from Google Fonts) beside this file. Run from anywhere: python3 design/brand/build.py
"""
import pathlib
import subprocess

from fontTools.pens.svgPathPen import SVGPathPen
from fontTools.pens.transformPen import TransformPen
from fontTools.ttLib import TTFont

HERE = pathlib.Path(__file__).resolve().parent
OUT = HERE / "out"
ROOT = HERE.parent.parent
SERVER = ROOT / "server"
PHONE = ROOT / "android/app/src/main/res"
TV = ROOT / "tv/app/src/main/res"

WHITE, HONEY = "#FFFFFF", "#FAAC0B"
VIOLET, INDIGO, NAVY, INK = "#7700E3", "#27029E", "#02016A", "#1A0A5C"


def circle(x, y, r):
    return f"M{x - r},{y} a{r},{r} 0 1,0 {2 * r},0 a{r},{r} 0 1,0 {-2 * r},0 Z"


# (kind, path, stroke width, colour)
HEAD = ("fill", "M418,472 C410,455 408,438 408,420 C408,365 455,321 513,321 C571,321 620,365 620,420 "
        "C620,438 616,455 608,472 C580,458 548,451 513,451 C478,451 446,458 418,472 Z", 0, WHITE)
BALLS = [("fill", circle(391, 241, 32), 0, WHITE), ("fill", circle(633, 241, 32), 0, WHITE)]
STALKS = [("stroke", "M412,243 C450,250 478,285 486,332", 24, WHITE),
          ("stroke", "M612,243 C574,250 546,285 538,332", 24, WHITE)]
BODY = [("fill", "M390,561 Q382,561 383,553 C392,511 442,480 512,480 C582,480 632,511 641,553 Q642,561 634,561 Z", 0, HONEY),
        ("fill", "M393,595 H629 Q641,595 641,607 C641,628 639,643 629,655 H393 C383,643 381,628 381,607 Q381,595 393,595 Z", 0, HONEY),
        ("fill", "M414,685 H608 Q620,685 620,697 C618,716 611,730 600,740 H422 C411,730 404,716 402,697 Q402,685 414,685 Z", 0, HONEY),
        ("fill", "M452,770 H571 Q586,770 580,781 C566,810 541,828 512,828 C483,828 458,810 443,781 Q437,770 452,770 Z", 0, HONEY)]
LEFT = ["M244,376 C188,420 154,475 154,534 C154,595 187,650 243,691",
        "M298,425 C261,453 238,492 238,533 C238,575 261,612 297,639",
        "M356,473 C334,488 320,510 320,532 C320,555 334,577 355,592"]


def mirrored(path):
    """The same curve on the right side (only M and C with absolute points are used for the wings)."""
    out = []
    for token in path.split():
        cmd = token[0] if token[0].isalpha() else ""
        x, y = token[len(cmd):].split(",")
        out.append(f"{cmd}{1024 - int(x)},{y}")
    return " ".join(out)


def mark(arcs=LEFT, width=41):
    wings = [("stroke", p, width, WHITE) for p in arcs] + [("stroke", mirrored(p), width, WHITE) for p in arcs]
    return wings + STALKS + BALLS + [HEAD] + BODY


# For sizes of a few millimetres: fewer, heavier sound waves.
SMALL = mark(arcs=[LEFT[0], "M326,456 C297,475 278,502 278,533 C278,565 297,591 326,610"], width=56)


def svg_shapes(shapes, one_colour=None):
    out = []
    for kind, d, width, colour in shapes:
        colour = one_colour or colour
        if kind == "fill":
            out.append(f'<path d="{d}" fill="{colour}"/>')
        else:
            out.append(f'<path d="{d}" fill="none" stroke="{colour}" stroke-width="{width}" stroke-linecap="round"/>')
    return "".join(out)


GRADIENT = (f'<linearGradient id="bg" x1="0" y1="0" x2="1024" y2="1024" gradientUnits="userSpaceOnUse">'
            f'<stop offset="0" stop-color="{VIOLET}"/><stop offset="0.5" stop-color="{INDIGO}"/><stop offset="1" stop-color="{NAVY}"/></linearGradient>')


def svg(body, box="0 0 1024 1024", w=1024, h=1024):
    return f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="{box}" width="{w}" height="{h}">{body}</svg>\n'


def icon_svg(radius=0, shapes=None, zoom=1.0):
    inner = svg_shapes(shapes or mark())
    return svg(f'<defs>{GRADIENT}</defs><rect width="1024" height="1024" rx="{radius}" fill="url(#bg)"/>'
               f'<g transform="translate(512 512) scale({zoom}) translate(-512 -518)">{inner}</g>')


def word(text, x, baseline, size, colour):
    """Text as outlines, so that no font is needed where the logo is shown. Returns (svg, width)."""
    font = TTFont(HERE / "nunito-700.ttf")
    glyphs, cmap = font.getGlyphSet(), font.getBestCmap()
    scale = size / font["head"].unitsPerEm
    paths, at = [], x
    for char in text:
        name = cmap[ord(char)]
        pen = SVGPathPen(glyphs)
        glyphs[name].draw(TransformPen(pen, (scale, 0, 0, -scale, at, baseline)))
        paths.append(pen.getCommands())
        at += glyphs[name].width * scale
    return f'<path d="{" ".join(paths)}" fill="{colour}"/>', at - x


def lockup(x, y, size, first):
    """The icon and the name beside it. Returns (svg, total width)."""
    k = size / 1024
    tile = (f'<g transform="translate({x} {y}) scale({k})"><rect width="1024" height="1024" rx="230" fill="url(#bg)"/>'
            f'<g transform="translate(512 512) scale(1.08) translate(-512 -518)">{svg_shapes(mark())}</g></g>')
    text_size = size * 0.72
    left = x + size * 1.24
    bee, w1 = word("Bee", left, y + size * 0.75, text_size, first)
    sonic, w2 = word("Sonic", left + w1, y + size * 0.75, text_size, HONEY)
    return tile + bee + sonic, left + w1 + w2 - x


def write(path, text):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(text)


def png(source, target, w, h=None):
    target.parent.mkdir(parents=True, exist_ok=True)
    subprocess.run(["rsvg-convert", "-w", str(w), "-h", str(h or w), str(source), "-o", str(target)], check=True)


def android(shapes, size_dp, viewport, scale, one_colour=None, centre=(512, 518)):
    """A vector drawable with the mark in the middle of a square viewport."""
    tx, ty = viewport / 2 - centre[0] * scale, viewport / 2 - centre[1] * scale
    lines = [f'<vector xmlns:android="http://schemas.android.com/apk/res/android" android:width="{size_dp}dp" '
             f'android:height="{size_dp}dp" android:viewportWidth="{viewport}" android:viewportHeight="{viewport}">',
             f'    <group android:scaleX="{scale:.5f}" android:scaleY="{scale:.5f}" android:translateX="{tx:.3f}" android:translateY="{ty:.3f}">']
    for kind, d, width, colour in shapes:
        colour = one_colour or colour
        if kind == "fill":
            lines.append(f'        <path android:fillColor="{colour}" android:pathData="{d}" />')
        else:
            lines.append(f'        <path android:strokeColor="{colour}" android:strokeWidth="{width}" '
                         f'android:strokeLineCap="round" android:pathData="{d}" />')
    return "\n".join(lines + ["    </group>", "</vector>", ""])


def android_logo():
    """The rounded tile with the mark, for the sign-in screens."""
    inner = android(mark(), 96, 1024, 1.08).split("\n", 1)[1].rsplit("</vector>", 1)[0]
    tile = ("M230,0 H794 C921,0 1024,103 1024,230 V794 C1024,921 921,1024 794,1024 H230 C103,1024 0,921 0,794 "
            "V230 C0,103 103,0 230,0 Z")
    return ('<vector xmlns:android="http://schemas.android.com/apk/res/android" xmlns:aapt="http://schemas.android.com/aapt" '
            'android:width="96dp" android:height="96dp" android:viewportWidth="1024" android:viewportHeight="1024">\n'
            f'    <path android:pathData="{tile}">\n        <aapt:attr name="android:fillColor">\n'
            f'            <gradient android:type="linear" android:startX="0" android:startY="0" android:endX="1024" android:endY="1024" '
            f'android:startColor="{VIOLET}" android:centerColor="{INDIGO}" android:endColor="{NAVY}" />\n'
            '        </aapt:attr>\n    </path>\n' + inner + "</vector>\n")


ANDROID_BG = f'''<shape xmlns:android="http://schemas.android.com/apk/res/android">
    <gradient android:angle="315" android:startColor="{VIOLET}" android:centerColor="{INDIGO}" android:endColor="{NAVY}" />
</shape>
'''

ADAPTIVE = '''<?xml version="1.0" encoding="utf-8"?>
<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@drawable/ic_launcher_bg" />
    <foreground android:drawable="@drawable/ic_launcher_fg" />
    <monochrome android:drawable="@drawable/ic_launcher_mono" />
</adaptive-icon>
'''


def main():
    write(OUT / "icon.svg", icon_svg())
    write(OUT / "icon-rounded.svg", icon_svg(radius=230, zoom=1.08))
    write(OUT / "mark.svg", svg(svg_shapes(mark())))
    write(OUT / "mark-white.svg", svg(svg_shapes(mark(), WHITE)))
    write(OUT / "favicon.svg", icon_svg(radius=230, shapes=SMALL, zoom=1.16))
    for name, first in (("logo-dark.svg", WHITE), ("logo-light.svg", INK)):
        body, width = lockup(0, 0, 256, first)
        write(OUT / name, svg(f"<defs>{GRADIENT}</defs>{body}", f"0 0 {width:.0f} 256", round(width), 256))
    png(OUT / "icon.svg", OUT / "icon-1024.png", 1024)
    png(OUT / "icon.svg", OUT / "icon-512.png", 512)
    png(OUT / "mark.svg", OUT / "mark-1024.png", 1024)

    # Web
    static = SERVER / "web/static"
    write(static / "favicon.svg", (OUT / "favicon.svg").read_text())
    write(static / "logo.svg", (OUT / "icon-rounded.svg").read_text())
    png(OUT / "icon.svg", static / "apple-touch-icon.png", 180)

    # Phone and TV launchers: the mark stays inside the middle 66 of 108 units, which every launcher shape shows.
    for res in (PHONE, TV):
        write(res / "drawable/ic_launcher_bg.xml", ANDROID_BG)
        write(res / "drawable/ic_launcher_fg.xml", android(mark(), 108, 108, 0.082))
        write(res / "drawable/ic_launcher_mono.xml", android(mark(), 108, 108, 0.082, WHITE))
        write(res / "mipmap-anydpi-v26/ic_launcher.xml", ADAPTIVE)
        write(res / "drawable/ic_stat.xml", android(SMALL, 24, 24, 0.0295, WHITE))
        write(res / "drawable/logo.xml", android_logo())

    # TV banner, 320 x 180.
    body, width = lockup(0, 0, 82, WHITE)
    banner = (f'<defs>{GRADIENT}<linearGradient id="back" x1="0" y1="0" x2="320" y2="180" gradientUnits="userSpaceOnUse">'
              f'<stop offset="0" stop-color="{INDIGO}"/><stop offset="1" stop-color="#0B0B0E"/></linearGradient></defs>'
              f'<rect width="320" height="180" fill="url(#back)"/>'
              f'<g transform="translate(160 90) scale({min(1, 280 / width):.4f}) translate({-width / 2:.1f} -41)">{body}</g>')
    write(OUT / "tv-banner.svg", svg(banner, "0 0 320 180", 320, 180))
    png(OUT / "tv-banner.svg", TV / "drawable-xhdpi/banner.png", 320, 180)
    png(OUT / "tv-banner.svg", OUT / "tv-banner.png", 640, 360)


if __name__ == "__main__":
    main()
