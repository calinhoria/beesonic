#!/usr/bin/env python3
# Takes the big painted light bulbs off the Christmas room's tree and garland, and maps where its preset is to put
# small ones: python3 tools/xmas_bulbs.py xmas/room.png app/src/main/assets/xmas   (needs pillow and numpy)
# Writes room.jpg, the painting without the bulbs, and bulbs.png, the map:
#   red = the light's colour (0..4) times 50, plus 40 for one at the front or 20 for one deeper in the branches,
#   green = its number along the strings, blue = 255 at the light, falling evenly to 0 at REACH pixels from it.
# Over the window, right of every light's reach, red = the night sky that snow may show against.
import sys

import numpy as np
from PIL import Image, ImageDraw

REACH = 20.0
art = np.asarray(Image.open(sys.argv[1]).convert("RGB").resize((1536, 864)), dtype=float)
h, w = art.shape[:2]
r, g, b = art[..., 0], art[..., 1], art[..., 2]
Y, X = np.mgrid[0:h, 0:w]
x, y = X / h, Y / h  # screen heights, as in the preset

# The star, the candles, the lanterns and the frame are outside these.
tree = (np.abs(x - 0.281) < (y - 0.09) * 0.42 + 0.02) & (y > 0.095) & (y < 0.775)
garland = (x > 0.46) & (x < 1.35) & (y > 0.358) & (y < 0.50)
lit = (tree | garland) & (r > 228) & (g > 172) & (b > 60) & (r - b > 30)
# The shine on the baubles is not a light.
BAUBLES = [(101, 392), (327, 597), (198, 198), (322, 358), (393, 480), (55, 447), (37, 600), (35, 500), (351, 265),
           (396, 402), (373, 620), (337, 225), (312, 162), (289, 348)]

seen = np.zeros_like(lit)
bulbs = []  # x, y, the painted one's radius
for sy, sx in zip(*np.nonzero(lit)):
    if seen[sy, sx]:
        continue
    seen[sy, sx] = True
    stack, part = [(sy, sx)], []
    while stack:
        cy, cx = stack.pop()
        part.append((cy, cx))
        for ny, nx in ((cy + 1, cx), (cy - 1, cx), (cy, cx + 1), (cy, cx - 1)):
            if 0 <= ny < h and 0 <= nx < w and lit[ny, nx] and not seen[ny, nx]:
                seen[ny, nx] = True
                stack.append((ny, nx))
    ys, xs = np.array(part).T
    wide, tall = xs.max() - xs.min() + 1, ys.max() - ys.min() + 1
    shine = any((xs.mean() - bx) ** 2 + (ys.mean() - by) ** 2 < 24 ** 2 for bx, by in BAUBLES)
    # A bulb is small and round; streaks on the ribbons are not.
    if not shine and 7 <= len(part) <= 420 and max(wide, tall) <= 2.4 * min(wide, tall):
        bulbs.append((xs.mean(), ys.mean(), min(max(np.sqrt(len(part) / np.pi), 3.0), 9.0)))

# Each painted bulb is covered with a patch from beside it: the one whose rim is most like the rim round the bulb.
clean = art.copy()
taken = np.zeros((h, w), dtype=bool)
for bx, by, size in bulbs:
    taken |= np.hypot(X - bx, Y - by) < size + 4
for bx, by, size in sorted(bulbs, key=lambda p: -p[2]):
    hole = int(round(size * 1.7 + 3))
    rim = hole + 5
    cx, cy = int(round(bx)), int(round(by))
    if not (rim <= cx < w - rim and rim <= cy < h - rim):
        continue
    dy, dx = np.mgrid[-rim:rim + 1, -rim:rim + 1]
    d = np.hypot(dx, dy)
    ring = (d > hole) & (d <= rim)
    here = clean[cy - rim:cy + rim + 1, cx - rim:cx + rim + 1]
    best, source = None, None
    for far in (2.0, 2.6, 3.4, 4.4):
        for angle in np.arange(0, 2 * np.pi, np.pi / 12):
            sx, sy = int(cx + np.cos(angle) * hole * far), int(cy + np.sin(angle) * hole * far)
            if not (rim <= sx < w - rim and rim <= sy < h - rim):
                continue
            if taken[sy - rim:sy + rim + 1, sx - rim:sx + rim + 1][d <= hole].any():
                continue
            there = art[sy - rim:sy + rim + 1, sx - rim:sx + rim + 1]
            off = ((there - here)[ring] ** 2).mean() * (1 + 0.1 * far)
            if best is None or off < best:
                best, source = off, there
    if source is None:
        continue
    soft = np.clip((rim - d) / (rim - hole + 2), 0, 1)[..., None]
    here[:] = here * (1 - soft) + source * soft

# More lights deeper in the tree, on the green, well apart from the rest: a real tree has them all through it.
lights = [(bx, by, 40) for bx, by, _ in bulbs]
green = tree & (g > r * 0.95) & (g > b) & (g > 35) & (y > 0.15) & (y < 0.74)
spots = np.argwhere(green)
np.random.default_rng(7).shuffle(spots)
for sy, sx in spots:
    if len(lights) >= 190:
        break
    if all((sx - bx) ** 2 + (sy - by) ** 2 > 27 ** 2 for bx, by, _ in lights):
        lights.append((float(sx), float(sy), 20))

# Numbered along the strings, which climb to the right: the garland from the left, then the tree from the bottom.
lights.sort(key=lambda p: (0, p[0]) if p[0] / h > 0.46 else (1, -(p[1] + 0.45 * p[0])))
colours = []
for i, (bx, by, _) in enumerate(lights):
    near = sorted(range(i), key=lambda j: (lights[j][0] - bx) ** 2 + (lights[j][1] - by) ** 2)[:3]
    free = [c for c in range(5) if c not in {colours[j] for j in near}]
    colours.append(free[(i * 3) % len(free)])

out = np.zeros((h, w, 3), dtype=np.uint8)
best = np.full((h, w), REACH)
for i, (bx, by, depth) in enumerate(lights):
    d = np.hypot(X - bx, Y - by)
    near = d < best
    best[near] = d[near]
    out[near, 0] = colours[i] * 50 + depth
    out[near, 1] = i
    out[near, 2] = np.round(255 * (1 - d[near] / REACH))

# The glass between the curtains, traced on the painting, and of that only what is night blue or snow lit by it.
GLASS = [(1296, 0), (1476, 0), (1483, 80), (1498, 150), (1507, 206), (1530, 262), (1530, 448), (1440, 455), (1400, 470),
         (1220, 470), (1220, 300), (1234, 256), (1252, 208), (1272, 150), (1288, 72)]
glass = Image.new("L", (w, h), 0)
ImageDraw.Draw(glass).polygon(GLASS, fill=255)
night = np.clip((b - g - 8) / 15, 0, 1) * np.clip((b - r - 20) / 23, 0, 1) * (np.asarray(glass) > 0)
side = X >= 1200
out[side, 0] = np.round(night[side] * 255).astype(np.uint8)

Image.fromarray(out).save(sys.argv[2] + "/bulbs.png", optimize=True)
Image.fromarray(np.round(clean).astype(np.uint8)).save(sys.argv[2] + "/room.jpg", quality=90)
print(len(bulbs), "painted bulbs,", len(lights), "lights")
