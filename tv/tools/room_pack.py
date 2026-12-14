#!/usr/bin/env python3
# Builds the Christmas room the engine flies through, laid out after the painted one (tv/xmas/room.png):
#   python3 tools/room_pack.py <models> app/src/main/assets/room
# Needs Pillow, numpy and meshoptimizer.
#
# <models> holds GLB files downloaded from Sketchfab (all CC BY; authors in THIRD_PARTY.md), named as in MODELS below.
# Walls, floor, fireplace, window, garland and wrapped presents are made here, their pictures cut from the painting.
#
# Out: room.bin (all vertices, then all indices), room.json (which of them is drawn with which picture) and the
# pictures. A vertex is position (3 floats), normal (3 floats), texture coordinates (2 floats). Metres: x right,
# y up, z towards the eye, the fireplace wall at z 0.
import io
import json
import os
import struct
import subprocess
import sys
import tempfile

import meshoptimizer
import numpy as np
from PIL import Image, ImageDraw

rng = np.random.default_rng(11)
HERE = os.path.dirname(os.path.abspath(__file__))
PAINTING = Image.open(f"{HERE}/../xmas/room.png").convert("RGB")
PAINTING = PAINTING.resize((1536, 864), Image.LANCZOS)

# ---- The painting as a plan ----
# The eye that sees the room as the painting shows it: EYE_Z back from the fireplace wall, EYE_Y up, looking straight
# ahead with the horizon at row HORIZON. FOCAL: pixels of the painting for one metre at one metre.
EYE_Y, EYE_Z, HORIZON, FOCAL = 0.86, 4.0, 480, 1278.0


def at(px, py, z):
    """The point seen at pixel (px, py) of the painting, z out from the fireplace wall."""
    s = (EYE_Z - z) / FOCAL
    return np.array([(px - 768) * s, EYE_Y - (py - HORIZON) * s, z])


ROOM_X, ROOM_Y, ROOM_Z = 2.6, 2.8, 6.0


def unit(v):
    return v / np.maximum(np.linalg.norm(v, axis=-1, keepdims=True), 1e-9)


# ---- Parts ----

# What takes the baked light. Flat sheets keep it in the light map, everything else at its corners.
LIT = ("lit", "leaf", "shiny", "wax", "soot", "needles")
MAP, MAP_HIGH, TEXEL = 2048, 512, 0.035
# The room's lamps: where, colour and strength, size, and whether it is the fire (which flickers).
LAMPS = [
    ((0.0, 0.30, 0.34), (1.0, 0.40, 0.09), 0.58, 0.22, 1), ((0.0, 0.42, 0.66), (1.0, 0.44, 0.11), 0.52, 0.32, 1),
    ((-0.73, 1.44, 0.46), (1.0, 0.54, 0.16), 0.15, 0.02, 0), ((0.79, 1.45, 0.46), (1.0, 0.54, 0.16), 0.15, 0.02, 0),
    ((-0.94, 1.36, 0.48), (1.0, 0.52, 0.15), 0.13, 0.03, 0), ((0.98, 1.36, 0.48), (1.0, 0.52, 0.15), 0.13, 0.03, 0),
    ((-1.35, 0.95, 1.45), (1.0, 0.58, 0.22), 0.22, 0.30, 0), ((-1.65, 1.65, 1.35), (1.0, 0.60, 0.26), 0.18, 0.30, 0),
    ((0.25, 2.55, 2.35), (1.0, 0.68, 0.40), 0.55, 0.45, 0),
    ((1.75, 1.75, 0.30), (0.22, 0.42, 1.0), 0.50, 0.30, 0), ((2.40, 1.55, 4.0), (0.22, 0.42, 1.0), 0.45, 0.30, 0),
    ((1.60, 0.82, 1.62), (1.0, 0.50, 0.14), 0.16, 0.03, 0), ((1.63, 1.20, 3.55), (1.0, 0.56, 0.20), 0.36, 0.10, 0),
    ((-1.75, 2.10, 4.9), (1.0, 0.64, 0.34), 0.55, 0.25, 0),
]


def bake(triangles, points, lamps):
    """tools/room_bake.cpp: triangles (13 floats each) and points (7) in, light (4 floats a point) out."""
    build = tempfile.mkdtemp(prefix="room-bake-")
    tool = f"{build}/room_bake"
    subprocess.run(["clang++", "-O3", "-std=c++17", "-ffast-math", f"{HERE}/room_bake.cpp", "-o", tool], check=True)
    table = np.array([[*at_, *(np.array(colour) * power), radius, fire] for at_, colour, power, radius, fire in lamps], "<f4")
    with open(f"{build}/in.bin", "wb") as f:
        f.write(struct.pack("<iii", len(triangles), len(points), len(table)))
        f.write(triangles.astype("<f4").tobytes() + points.astype("<f4").tobytes() + table.tobytes())
    subprocess.run([tool, f"{build}/in.bin", f"{build}/out.bin"], check=True)
    out = np.fromfile(f"{build}/out.bin", "<f4").reshape(-1, 4)
    for name in ("in.bin", "out.bin", "room_bake"):
        os.remove(f"{build}/{name}")
    os.rmdir(build)
    return out


class Scene:
    """Triangles gathered by (group, picture): a group is culled as one, [kind] says how it is shaded."""

    def __init__(self):
        self.parts = {}
        self.pictures = {}
        self.seen = {}
        self.patches = []
        self.shelf = [0, 0, 0]

    def picture(self, name, image, size=None, repeat=False):
        if name not in self.pictures:
            if size:
                image = image.resize(size if isinstance(size, tuple) else (size, size), Image.LANCZOS)
            same = image.mode, image.size, hash(image.tobytes())
            if same in self.seen:
                return self.seen[same]
            self.seen[same] = name
            self.pictures[name] = (image, repeat)
        return name

    def patch(self, corner, across, up):
        """Room in the light map for a flat sheet: its corners' places in it, and the points to light for its texels."""
        nx, ny = (min(max(int(np.ceil(np.linalg.norm(v) / TEXEL)) + 1, 3), 200) for v in (across, up))
        x, y, tall = self.shelf
        if x + nx > MAP:
            x, y, tall = 0, y + tall, 0
        assert y + ny <= MAP_HIGH, "the light map is full"
        self.shelf = [x + nx, y, max(tall, ny)]
        normal = unit(np.cross(across, up))
        # The outermost points stand a little in from the edges, out of the corner's own shadow.
        u = np.clip(np.linspace(0, 1, nx), 0.012 / max(np.linalg.norm(across), 0.03), 1 - 0.012 / max(np.linalg.norm(across), 0.03))
        v = np.clip(np.linspace(0, 1, ny), 0.012 / max(np.linalg.norm(up), 0.03), 1 - 0.012 / max(np.linalg.norm(up), 0.03))
        points = corner + across * u[None, :, None] + up * v[:, None, None]
        self.patches.append((x, y, points.reshape(-1, 3), normal, (ny, nx)))
        low, high = (x + 0.5) / MAP, (x + nx - 0.5) / MAP
        bottom, top = (y + 0.5) / MAP_HIGH, (y + ny - 0.5) / MAP_HIGH
        return np.array([(low, bottom), (high, bottom), (low, top), (high, top)])

    def add(self, group, picture, position, uv, index, normal=None, kind="lit", mapped=None):
        position = np.asarray(position, float)
        index = np.asarray(index, np.int64).reshape(-1, 3)
        if normal is None:
            face = np.cross(position[index[:, 1]] - position[index[:, 0]], position[index[:, 2]] - position[index[:, 0]])
            normal = np.zeros_like(position)
            for k in range(3):
                np.add.at(normal, index[:, k], face)
            normal = unit(normal)
        part = self.parts.setdefault((group, picture, kind), [[], [], [], [], 0, []])
        light = np.zeros((len(position), 4))
        if mapped is not None:
            light = np.hstack([mapped, np.tile([-1.0, 0.0], (len(position), 1))])
        part[5].append(light)
        part[0].append(position)
        part[1].append(np.asarray(normal, float))
        part[2].append(np.asarray(uv, float))
        part[3].append(index + part[4])
        part[4] += len(position)

    def triangles(self):
        return sum(sum(len(i) for i in p[3]) for p in self.parts.values())

    def light(self):
        """Fills in every surface's light: the light map's picture, and the corners of what has none there."""
        triangles, points, wanting = [], [], []
        for (group, picture, kind), part in self.parts.items():
            if kind not in LIT and kind not in ("cover", "coal"):
                continue
            image = self.pictures[picture][0]
            colour = (np.asarray(image.convert("RGB").resize((16, 16)), float).reshape(-1, 3).mean(0) / 255) ** 2
            solid = {"needles": 0.35, "leaf": 0.5}.get(kind, 1.0)
            for k, (p, n, index, lit) in enumerate(zip(part[0], part[1], [i - sum(len(q) for q in part[0][:j]) for j, i in enumerate(part[3])], part[5])):
                corners = p[index].reshape(-1, 9)
                triangles.append(np.hstack([corners, np.tile(colour, (len(corners), 1)), np.full((len(corners), 1), solid)]))
                if kind in LIT and lit[0, 2] >= 0:
                    n = unit(np.asarray(n, float))
                    both = 1.0 if kind in ("needles", "leaf", "shiny") else 0.0
                    points.append(np.hstack([p, n, np.full((len(p), 1), both)]))
                    wanting.append((part, k, len(p)))
        for x, y, where, normal, shape in self.patches:
            points.append(np.hstack([where, np.tile(normal, (len(where), 1)), np.zeros((len(where), 1))]))
        triangles, points = np.concatenate(triangles), np.concatenate(points)
        print(f"lighting {len(points)} points against {len(triangles)} triangles", flush=True)
        light = bake(triangles, points, LAMPS)
        at_ = 0
        for part, k, count in wanting:
            part[5][k] = light[at_:at_ + count]
            at_ += count
        image = np.zeros((MAP_HIGH, MAP, 4))
        for x, y, where, normal, shape in self.patches:
            values = light[at_:at_ + len(where)].reshape(*shape, 4)
            for _ in range(2):                                      # the bounced light's grain
                around = np.pad(values, ((1, 1), (1, 1), (0, 0)), "edge")
                around = (around[:-2] + 2 * around[1:-1] + around[2:]) / 4
                values = (around[:, :-2] + 2 * around[:, 1:-1] + around[:, 2:]) / 4
            at_ += len(where)
            image[y:y + shape[0], x:x + shape[1]] = values
        # Kept as square roots of a quarter: fine steps in the dark, up to four times a lamp's worth.
        packed = (np.clip(np.sqrt(image / 4), 0, 1) * 255 + 0.5).astype(np.uint8)
        return Image.fromarray(packed, "RGBA")

    def write(self, out):
        os.makedirs(out, exist_ok=True)
        image = self.light()
        image.save(f"{out}/light.png")
        print("light map used to row", self.shelf[1] + self.shelf[2], "of", MAP_HIGH)
        vertices, indices, draws = [], [], []
        base = first = 0
        for (group, picture, kind), part in self.parts.items():
            p, n, t = (np.concatenate(part[k]) for k in range(3))
            i = np.concatenate(part[3]).ravel()
            vertices.append(np.hstack([p, n, t, np.concatenate(part[5])]).astype("<f4"))
            indices.append((i + base).astype("<u4"))
            draws.append({"group": group, "picture": picture, "kind": kind, "first": first, "count": len(i),
                          "low": np.round(p.min(0), 3).tolist(), "high": np.round(p.max(0), 3).tolist()})
            base += len(p)
            first += len(i)
        with open(f"{out}/room.bin", "wb") as f:
            f.write(b"".join(v.tobytes() for v in vertices) + b"".join(i.tobytes() for i in indices))
        pictures = {}
        for name, (image, repeat) in self.pictures.items():
            file = name + (".png" if image.mode == "RGBA" else ".jpg")
            image.save(f"{out}/{file}", **({} if image.mode == "RGBA" else {"quality": 88}))
            pictures[name] = {"file": file, "repeat": repeat}
        json.dump({"vertices": base, "indices": first, "pictures": pictures, "draws": draws},
                  open(f"{out}/room.json", "w"), indent=1)
        print(f"{base} vertices, {first // 3} triangles, {len(draws)} draws, {len(pictures)} pictures")


scene = Scene()


def plain(colour, name):
    return scene.picture(name, Image.new("RGB", (8, 8), colour))


def crop(box, size, name, repeat=False):
    return scene.picture(name, PAINTING.crop(box), size, repeat)


def lattice(cols, rows):
    """Triangles of a (cols+1) x (rows+1) lattice of points, row by row."""
    a = np.arange(rows)[:, None] * (cols + 1) + np.arange(cols)[None, :]
    a = a.ravel()
    return np.concatenate([np.stack([a, a + cols + 1, a + 1], 1), np.stack([a + 1, a + cols + 1, a + cols + 2], 1)])


def sheet(group, picture, corner, across, up, tile=None, kind="lit", uv=None):
    """A flat rectangle from [corner] (its lower left), its picture stretched over it or repeated every [tile] metres."""
    corner, across, up = (np.asarray(v, float) for v in (corner, across, up))
    p = [corner, corner + across, corner + up, corner + across + up]
    w, h = np.linalg.norm(across), np.linalg.norm(up)
    u, v = (w / tile, h / tile) if tile else (1.0, 1.0)
    t = uv or [(0, v), (u, v), (0, 0), (u, 0)]
    mapped = scene.patch(corner, across, up) if kind in LIT and np.linalg.norm(across) * np.linalg.norm(up) > 0.035 else None
    scene.add(group, picture, p, t, [0, 1, 2, 2, 1, 3], kind=kind, mapped=mapped)


def box(group, picture, low, high, tile=None, faces="front back left right top bottom", kind="lit"):
    (x0, y0, z0), (x1, y1, z1) = low, high
    w, h, d = x1 - x0, y1 - y0, z1 - z0
    sides = {"front": ((x0, y0, z1), (w, 0, 0), (0, h, 0)), "back": ((x1, y0, z0), (-w, 0, 0), (0, h, 0)),
             "left": ((x0, y0, z0), (0, 0, d), (0, h, 0)), "right": ((x1, y0, z1), (0, 0, -d), (0, h, 0)),
             "top": ((x0, y1, z1), (w, 0, 0), (0, 0, -d)), "bottom": ((x0, y0, z0), (w, 0, 0), (0, 0, d))}
    for face in faces.split():
        sheet(group, picture, *sides[face], tile=tile, kind=kind)


def tube(group, picture, path, radius, sides=6, kind="lit"):
    """A round rod along [path]; [radius] one number or one per point."""
    path = np.asarray(path, float)
    n = len(path)
    radius = np.broadcast_to(radius, n)
    along = unit(np.gradient(path, axis=0))
    side = unit(np.cross(along, [0.13, 0.99, 0.05]))
    other = np.cross(along, side)
    a = np.linspace(0, 2 * np.pi, sides + 1)
    normal = (side[:, None, :] * np.cos(a)[None, :, None] + other[:, None, :] * np.sin(a)[None, :, None])
    p = path[:, None, :] + normal * radius[:, None, None]
    uv = np.stack(np.meshgrid(a / (2 * np.pi), np.linspace(0, 1, n) * n / 4), axis=2)
    scene.add(group, picture, p.reshape(-1, 3), uv.reshape(-1, 2), lattice(sides, n - 1), normal.reshape(-1, 3), kind)


def ball(group, picture, middle, radius, rings=5, sides=8, kind="lit"):
    a = np.linspace(0, 2 * np.pi, sides + 1)
    b = np.linspace(-np.pi / 2, np.pi / 2, rings + 1)
    normal = np.stack([np.cos(b)[:, None] * np.sin(a)[None, :], np.repeat(np.sin(b)[:, None], sides + 1, 1),
                       np.cos(b)[:, None] * np.cos(a)[None, :]], axis=2)
    uv = np.stack(np.meshgrid(a / (2 * np.pi), 1 - (b + np.pi / 2) / np.pi), axis=2)
    scene.add(group, picture, np.asarray(middle) + normal.reshape(-1, 3) * radius, uv.reshape(-1, 2),
              lattice(sides, rings)[:, ::-1], normal.reshape(-1, 3), kind)


def lathe(group, picture, middle, profile, sides=18, kind="lit"):
    """A turned shape: [profile] as (radius, height) from the bottom up, revolved about the upright through [middle]."""
    a = np.linspace(0, 2 * np.pi, sides + 1)
    points = np.array([[[r * np.sin(t), h, r * np.cos(t)] for t in a] for r, h in profile]) + middle
    uv = np.stack(np.meshgrid(a / (2 * np.pi), np.linspace(0, 1, len(profile))), axis=2)
    heights = np.array([h for _, h in profile])
    radii = np.array([r for r, _ in profile])
    slope = np.gradient(np.stack([radii, heights], 1), axis=0)
    out = unit(np.stack([slope[:, 1], -slope[:, 0]], 1))                  # (away from the axis, up)
    normal = np.stack([out[:, 0:1] * np.sin(a)[None, :], np.repeat(out[:, 1:2], len(a), 1), out[:, 0:1] * np.cos(a)[None, :]], axis=2)
    scene.add(group, picture, points.reshape(-1, 3), uv.reshape(-1, 2), lattice(sides, len(profile) - 1)[:, ::-1], normal.reshape(-1, 3), kind)


def card(group, picture, corners, uv, kind, extra=(0, 0, 0)):
    """Four corners (lower left, lower right, upper left, upper right); [extra] goes where a normal would."""
    scene.add(group, picture, corners, uv, [0, 1, 2, 2, 1, 3], np.tile(np.asarray(extra, float), (4, 1)), kind)


def halo(group, middle, radius, number, colour):
    """A soft light round a point, always turned to the eye; [colour] 0-4 a bulb's, 5 a flame's."""
    card(group, plain((255, 255, 255), "white"), [middle] * 4, [(-1, -1), (1, -1), (-1, 1), (1, 1)], "halo",
         (number, colour, radius))


def flame(group, foot, height, seed):
    card(group, plain((255, 255, 255), "white"), [foot] * 4, [(-1, 0), (1, 0), (-1, 1), (1, 1)], "candle", (seed, 0, height))


def candle(group, foot, height, radius=0.03):
    lathe(group, plain((240, 220, 180), "wax"), foot, [(radius * 1.5, 0), (radius * 1.5, 0.012), (radius, 0.014), (radius, height),
                                                        (0.0, height - 0.004)], 10, "wax")
    top = np.asarray(foot) + [0, height, 0]
    flame(group, top, 0.06, foot[0] * 7.0)
    halo(group, top + [0, 0.028, 0.02], 0.11, foot[0] * 7.0, 5)


def shiny(group, middle, radius, colour):
    ball(group, plain(colour, "bauble%02x%02x%02x" % colour), middle, radius, 8, 12, "shiny")
    lathe(group, plain((214, 170, 70), "gilt"), np.asarray(middle) + [0, radius * 0.92, 0], [(radius * 0.28, 0), (radius * 0.24, radius * 0.3), (0, radius * 0.3)], 8, "shiny")


BAUBLES = []
# Which of BAUBLES is what: the downloaded sets the user picked.
RED, SNOWFLAKE, GLITTER, GOLD, STRIPED_RED, STRIPED_WHITE = range(6)


def pieces(parts):
    """A mesh that holds several balls, cut into them: what shares no points, gathered by where it hangs."""
    (part,) = parts
    key = np.round(part["p"] * 1000 / np.ptp(part["p"], axis=0).max())
    _, back = np.unique(key, axis=0, return_inverse=True)
    index = back.ravel()[part["i"]]
    root = np.arange(back.max() + 1)

    def find(a):
        while root[a] != a:
            root[a] = root[root[a]]
            a = root[a]
        return a

    for a, b, c in index:
        ra = find(a)
        for other in (b, c):
            root[find(other)] = ra
    label = np.array([find(a) for a in index[:, 0]])
    centres = np.array([part["p"][part["i"][label == k]].reshape(-1, 3).mean(0) for k in np.unique(label)])
    counts = np.array([(label == k).sum() for k in np.unique(label)])
    axis = int(np.argmax(np.ptp(centres, axis=0)))
    heads = centres[np.argsort(-counts)]
    mine = [heads[0]]
    for c in heads[1:]:
        if len(mine) < 3 and all(abs(c[axis] - m[axis]) > 0.2 * np.ptp(part["p"][:, axis]) for m in mine):
            mine.append(c)
    which = np.argmin(np.abs(centres[:, axis][:, None] - np.array([m[axis] for m in mine])[None, :]), axis=1)
    out = []
    for k in range(len(mine)):
        chosen = np.isin(label, np.unique(label)[which == k])
        used, again = np.unique(part["i"][chosen], return_inverse=True)
        out.append(dict(part, p=part["p"][used], n=part["n"][used], t=part["t"][used], i=again.reshape(-1, 3)))
    return out


def ready(parts, middle, radius, faces, yaw=0.0, name=""):
    """Parts of one ball, made 1 in radius about its middle and light."""
    out = []
    for part, count in zip(parts, faces):
        p, n, t, index = fewer((part["p"] - middle) / radius, part["n"], part["t"], part["i"], count)
        if part["picture"] is None:
            c = tuple(int(round(255 * np.clip(v, 0, 1) ** (1 / 2.2))) for v in part["factor"][:3])
            picture = plain(c, "c%02x%02x%02x" % c)
        else:
            picture = scene.picture(f"{name}-{len(scene.pictures)}", tinted(part["picture"], part["factor"], size=256))
        out.append((turned(p, yaw), turned(n, yaw), t, index, picture))
    return out


def stock(folder):
    def middle_of(part):
        low, high = part["p"].min(0), part["p"].max(0)
        half = max(high[0] - low[0], high[2] - low[2]) / 2
        return np.array([(low[0] + high[0]) / 2, low[1] + half, (low[2] + high[2]) / 2]), half

    # Three red ones on gold loops.
    trio = pieces(load(f"{folder}/38-decorations.glb"))
    for ball_ in trio:
        middle, half = middle_of(ball_)
        BAUBLES.append(ready([ball_], middle, half, [420], name="trio"))
    while len(BAUBLES) < 3:
        BAUBLES.append(BAUBLES[0])
    # Gold.
    parts = load(f"{folder}/34-baubles.glb")
    ball_ = next(p for p in parts if "kugel_gelb" in p["name"])
    cap = next(p for p in parts if "metall_gelb" in p["name"])
    middle, half = (ball_["p"].min(0) + ball_["p"].max(0)) / 2, np.ptp(ball_["p"][:, 0]) / 2
    ball_ = dict(ball_, picture=None, factor=[0.75, 0.42, 0.04, 1])
    cap = dict(cap, picture=None, factor=[0.62, 0.40, 0.08, 1])
    BAUBLES.append(ready([ball_, cap], middle, half, [140, 40]))
    # Striped: red with gold, white with red.
    parts = {p["mesh"]: p for p in load(f"{folder}/40-striped-balls.glb")}
    for a, b, cap in ((0, 1, 14), (8, 9, 12)):
        two = [parts[f"Object_{a}"], parts[f"Object_{b}"], parts[f"Object_{cap}"]]
        low = np.minimum(two[0]["p"].min(0), two[1]["p"].min(0))
        high = np.maximum(two[0]["p"].max(0), two[1]["p"].max(0))
        half = (high[0] - low[0]) / 2
        BAUBLES.append(ready(two, [(low[0] + high[0]) / 2, low[1] + half, (low[2] + high[2]) / 2], half, [500, 500, 60]))
    # The red one with the white snowflake, turned to show it.
    parts = {p["mesh"]: p for p in load(f"{folder}/39-snow-ball.glb")}
    middle, half = middle_of(parts["Object_0"])
    BAUBLES[SNOWFLAKE] = ready([parts["Object_0"], parts["Object_2"], parts["Object_3"]], middle, half, [220, 900, 60], -np.pi / 2)


def bauble(group, middle, radius, which):
    if not BAUBLES:
        stock(sys.argv[1])
    for p, n, t, index, picture in BAUBLES[which]:
        scene.add(group, picture, p * radius + middle, t, index, n, "shiny")


def flaked_ball():
    """A red glass ball's picture: white snowflakes and dots round its middle."""
    image = Image.new("RGB", (512, 256), (176, 16, 14))
    draw = ImageDraw.Draw(image)
    for k in range(4):
        flake(draw, 64 + 128 * k, 138, 44, (255, 246, 236), 5)
        flake(draw, 128 * k, 92, 20, (255, 246, 236), 3)
        for dx, dy in ((22, 70), (96, 72), (128, 190), (30, 196), (100, 200), (64, 56)):
            draw.ellipse((128 * k + dx - 4, dy - 4, 128 * k + dx + 4, dy + 4), fill=(255, 246, 236))
    return scene.picture("flaked", image, repeat=True)


def flake_bauble(group, middle, radius):
    """A red snowflake ball under its gold cap."""
    middle = np.asarray(middle, float)
    ball(group, flaked_ball(), middle, radius, 10, 16, "shiny")
    gold = plain((230, 176, 62), "gilt-cap")
    lathe(group, gold, middle + [0, radius * 0.93, 0], [(radius * 0.34, 0), (radius * 0.34, radius * 0.14), (radius * 0.24, radius * 0.16),
                                                        (radius * 0.24, radius * 0.30), (0.0, radius * 0.31)], 10, "shiny")


def star(group, middle, reach):
    """A thick five-pointed star, each arm folded down its middle so the gold catches two ways."""
    middle = np.asarray(middle, float)
    light, deep = plain((255, 214, 104), "star-light"), plain((222, 148, 38), "star-deep")
    around = [middle + np.array([np.sin(k * np.pi / 5), np.cos(k * np.pi / 5), 0]) * reach * (1.0 if k % 2 == 0 else 0.42) for k in range(10)]
    for face in (1, -1):
        peak = middle + [0, 0, face * reach * 0.30]
        for k in range(10):
            a, b = around[k], around[(k + 1) % 10]
            scene.add(group, light if (k % 2 == 0) == (face > 0) else deep, [peak, a, b], np.zeros((3, 2)), [[0, 1, 2]], kind="glow")


def cone(group, foot, height, seed):
    """A pine cone: scales spiralling up, smaller towards the tip."""
    brown = plain((104, 60, 30), "cone")
    tip = plain((150, 100, 60), "conetip")
    for k in range(34):
        u = k / 34
        a = k * 2.39996 + seed
        wide = height * 0.36 * np.sin(np.pi * (0.15 + 0.8 * u))
        out = np.array([np.cos(a), 0.0, np.sin(a)])
        side = np.array([-np.sin(a), 0.0, np.cos(a)]) * height * 0.11
        root = np.asarray(foot) + [0, height * u, 0]
        end = root + out * wide + [0, height * 0.13, 0]
        scene.add(group, brown if k % 3 else tip, [root - side * 0.5, root + side * 0.5, end + side * 0.7, end - side * 0.7],
                  np.zeros((4, 2)), [[0, 1, 2], [0, 2, 3]], kind="leaf")


def timber(colour, name):
    grain = np.asarray(Image.fromarray(rng.uniform(0, 255, (48, 6)).astype(np.uint8)).resize((128, 128), Image.BICUBIC), float)
    return scene.picture(name, Image.fromarray(np.clip(np.array(colour) * (1 + (grain - 128) / 520)[..., None], 0, 255).astype(np.uint8)), repeat=True)


# ---- Downloaded models ----

COMPONENTS = {5120: np.int8, 5121: np.uint8, 5122: np.int16, 5123: np.uint16, 5125: np.uint32, 5126: np.float32}
WIDTH = {"SCALAR": 1, "VEC2": 2, "VEC3": 3, "VEC4": 4, "MAT4": 16}


def quaternion(q):
    x, y, z, w = q
    return np.array([[1 - 2 * (y * y + z * z), 2 * (x * y - z * w), 2 * (x * z + y * w)],
                     [2 * (x * y + z * w), 1 - 2 * (x * x + z * z), 2 * (y * z - x * w)],
                     [2 * (x * z - y * w), 2 * (y * z + x * w), 1 - 2 * (x * x + y * y)]])


def load(path):
    """A GLB as parts: positions and normals where its nodes put them, texture coordinates, triangles, the material's
    colour picture (or None), its colour factor and its name."""
    data = open(path, "rb").read()
    length = struct.unpack_from("<I", data, 12)[0]
    doc = json.loads(data[20:20 + length])
    blob = data[20 + length + 8:]

    def view(i):
        v = doc["bufferViews"][i]
        return v.get("byteOffset", 0), v["byteLength"], v.get("byteStride")

    def array(i):
        a = doc["accessors"][i]
        kind, n = COMPONENTS[a["componentType"]], WIDTH[a["type"]]
        start, _, stride = view(a["bufferView"])
        start += a.get("byteOffset", 0)
        size = kind().itemsize * n
        stride = stride or size
        raw = np.frombuffer(blob, np.uint8, stride * (a["count"] - 1) + size, start)
        rows = np.lib.stride_tricks.as_strided(raw, (a["count"], size), (stride, 1))
        out = np.ascontiguousarray(rows).view(kind).reshape(a["count"], n)
        if a.get("normalized"):
            out = out / np.iinfo(kind).max
        return out

    pictures = {}

    def picture(texture):
        source = doc["textures"][texture]["source"]
        if source not in pictures:
            start, size, _ = view(doc["images"][source]["bufferView"])
            pictures[source] = Image.open(io.BytesIO(blob[start:start + size]))
        return pictures[source]

    parts = []

    def walk(i, above):
        node = doc["nodes"][i]
        if "matrix" in node:
            local = np.array(node["matrix"], float).reshape(4, 4).T
        else:
            local = np.eye(4)
            local[:3, :3] = quaternion(node.get("rotation", (0, 0, 0, 1))) * node.get("scale", (1, 1, 1))
            local[:3, 3] = node.get("translation", (0, 0, 0))
        world = above @ local
        if "mesh" in node:
            turn = world[:3, :3]
            for primitive in doc["meshes"][node["mesh"]]["primitives"]:
                if primitive.get("mode", 4) != 4:
                    continue
                at_ = primitive["attributes"]
                p = array(at_["POSITION"]).astype(float) @ turn.T + world[:3, 3]
                n = unit(array(at_["NORMAL"]).astype(float) @ np.linalg.inv(turn)) if "NORMAL" in at_ else None
                t = array(at_["TEXCOORD_0"]).astype(float) if "TEXCOORD_0" in at_ else np.zeros((len(p), 2))
                index = array(primitive["indices"]).ravel().astype(np.int64) if "indices" in primitive else np.arange(len(p))
                index = index.reshape(-1, 3)
                if np.linalg.det(turn) < 0:
                    index = index[:, ::-1]
                material = doc["materials"][primitive["material"]] if "material" in primitive else {}
                rough = material.get("pbrMetallicRoughness", {})
                gloss = material.get("extensions", {}).get("KHR_materials_pbrSpecularGlossiness", {})
                texture = rough.get("baseColorTexture") or gloss.get("diffuseTexture")
                factor = rough.get("baseColorFactor") or gloss.get("diffuseFactor") or [1, 1, 1, 1]
                parts.append({"p": p, "n": n, "t": t, "i": index, "name": material.get("name", ""), "mesh": doc["meshes"][node["mesh"]].get("name", ""),
                              "picture": picture(texture["index"]) if texture else None, "factor": factor,
                              "alpha": material.get("alphaMode", "OPAQUE")})
        for child in node.get("children", []):
            walk(child, world)

    for root in doc["scenes"][doc.get("scene", 0)]["nodes"]:
        walk(root, np.eye(4))
    return parts


def fewer(p, n, t, index, faces):
    """A mesh brought down to about [faces] triangles: first its points that are the same are made one."""
    key = np.round(np.hstack([p * 2000 / max(np.ptp(p, axis=0).max(), 1e-9), t * 1024]), 0)
    _, first, back = np.unique(key, axis=0, return_index=True, return_inverse=True)
    p, t = p[first], t[first]
    n = n[first] if n is not None else None
    index = back.ravel()[index.ravel()].astype(np.uint32)
    if len(index) // 3 > faces:
        out = np.zeros(len(index), np.uint32)
        positions = p.astype(np.float32).copy()
        count = meshoptimizer.simplify(out, index, positions, target_index_count=faces * 3, target_error=0.03)
        index = out[:count].copy()
        if count // 3 > faces * 2:
            # Many small loose pieces stop the careful way: the rough one does not care.
            out = np.zeros(len(index), np.uint32)
            count = meshoptimizer.simplify_sloppy(out, index, positions, target_index_count=faces * 3, target_error=0.05)
            index = out[:count].copy()
    used, index = np.unique(index, return_inverse=True)
    return p[used], None if n is None else n[used], t[used], index.reshape(-1, 3)


def turned(v, yaw):
    c, s = np.cos(yaw), np.sin(yaw)
    return v @ np.array([[c, 0, -s], [0, 1, 0], [s, 0, c]])


def place(parts, foot, height=None, width=None, depth=None, yaw=0.0, tip=0.0):
    """Moves a model so it stands with the middle of its base on [foot], turned by [yaw] about the upright (and tipped
    by [tip] about x first), made [height] high, [width] wide or [depth] deep: given more than one, each its own way."""
    everything = []
    for part in parts:
        p = part["p"]
        if tip:
            c, s = np.cos(tip), np.sin(tip)
            tipping = np.array([[1, 0, 0], [0, c, s], [0, -s, c]])
            p = p @ tipping
            part["n"] = None if part["n"] is None else part["n"] @ tipping
        part["p"] = p
        everything.append(p)
    everything = np.concatenate(everything)
    low, high = everything.min(0), everything.max(0)
    size = np.maximum(high - low, 1e-9)
    given = [(0, width), (1, height), (2, depth)]
    scales = [want / size[k] for k, want in given if want]
    stretch = np.full(3, scales[0])
    for k, want in given:
        if want:
            stretch[k] = want / size[k]
    for part in parts:
        p = (part["p"] - [(low[0] + high[0]) / 2, low[1], (low[2] + high[2]) / 2]) * stretch
        part["p"] = turned(p, yaw) + foot
        if part["n"] is not None:
            part["n"] = turned(unit(part["n"] / stretch), yaw)
    return parts


def tinted(image, factor, tint=None, size=512):
    """A model's picture, small, coloured by its factor and, asked, recoloured: its light and dark kept, [tint]'s hue."""
    if image is None:
        image = Image.new("RGB", (8, 8), "white")
    cut = image.mode in ("RGBA", "LA", "P")
    image = image.convert("RGBA" if cut else "RGB")
    if max(image.size) > size:
        image = image.resize((size, size), Image.LANCZOS)
    pixels = np.asarray(image, float) / 255
    colour = pixels[..., :3]
    # The factor is in linear light, the picture as seen.
    colour = colour * np.clip(np.asarray(factor[:3], float), 0, 1) ** (1 / 2.2)
    if tint == "greens to red":
        green = (colour[..., 1] > colour[..., 0] * 1.12) & (colour[..., 1] >= colour[..., 2] * 0.95)
        light = colour @ [0.3, 0.6, 0.1]
        red = np.clip(np.stack([light * 1.25 + 0.02, light * 0.14, light * 0.22], -1), 0, 1)        # wine, as painted
        colour = np.where(green[..., None], red, colour)
    elif tint is not None:
        light = colour @ [0.3, 0.6, 0.1]
        colour = np.clip(light[..., None] / max(light.mean(), 0.05) * (np.asarray(tint) / 255), 0, 1)
    pixels = np.dstack([colour, pixels[..., 3:]]) if cut else colour
    return Image.fromarray((pixels * 255 + 0.5).astype(np.uint8))


def put(group, parts, faces, tint=None, size=512, kind="lit", skip=()):
    """Adds a placed model, its triangles shared out to [faces] by area."""
    parts = [p for p in parts if not any(word in p["name"] or word in p["mesh"] for word in skip)]
    alike = {}
    for part in parts:
        key = part["name"], id(part["picture"]), tuple(part["factor"])
        if key not in alike:
            alike[key] = dict(part, p=[], n=[], t=[], i=[], at=0)
        one = alike[key]
        one["p"].append(part["p"])
        one["n"].append(part["n"] if part["n"] is not None else np.tile([0.0, 0, 1], (len(part["p"]), 1)))
        one["t"].append(part["t"])
        one["i"].append(part["i"] + one["at"])
        one["at"] += len(part["p"])
    parts = [dict(one, **{k: np.concatenate(one[k]) for k in "pnti"}) for one in alike.values()]
    areas = []
    for part in parts:
        a = part["p"][part["i"][:, 0]]
        areas.append(np.linalg.norm(np.cross(part["p"][part["i"][:, 1]] - a, part["p"][part["i"][:, 2]] - a), axis=1).sum())
    weight = np.sqrt(np.asarray(areas) * np.asarray([len(p["i"]) for p in parts]))
    for k, part in enumerate(parts):
        share = max(int(faces * weight[k] / weight.sum()), 12)
        p, n, t, index = fewer(part["p"], part["n"], part["t"], part["i"], share)
        if len(index) == 0:
            continue
        colour = tint(part) if callable(tint) else tint
        if part["picture"] is None and (colour is None or colour == "greens to red"):
            c = tuple(int(round(255 * np.clip(v, 0, 1) ** (1 / 2.2))) for v in part["factor"][:3])
            if colour == "greens to red" and c[1] > c[0] * 1.12:
                c = (min(c[1] + 40, 255), c[1] // 5, c[1] // 4)
            picture = plain(c, "c%02x%02x%02x" % c)
        else:
            image = tinted(part["picture"], part["factor"], colour, size)
            name = f"{group}-{len(scene.pictures)}"
            picture = scene.picture(name, image)
        scene.add(group, picture, p, t, index, n, kind)


# ---- The room itself ----

def planks():
    """A polished board floor, the boards running away from the eye."""
    image = np.zeros((256, 256, 3))
    for k in range(6):
        left, right = k * 256 // 6, (k + 1) * 256 // 6
        grain = np.asarray(Image.fromarray(rng.uniform(0, 255, (6, 24)).astype(np.uint8)).resize((right - left, 256), Image.BICUBIC), float)
        image[:, left:right] = np.array([92, 44, 22]) * rng.uniform(0.82, 1.12) * (1 + (grain - 128) / 640)[..., None]
        image[:, left:left + 2] *= 0.55
        end = int(rng.integers(20, 236))
        image[end:end + 2, left:right] *= 0.55
    return Image.fromarray(np.clip(image, 0, 255).astype(np.uint8))


BRICK_TILE = 0.72, 0.36           # metres the brick picture covers: four bricks across, four courses up


def bricks():
    """Terracotta fire bricks in even courses: thin mortar, a soft bevel, each brick barely its own shade."""
    image = Image.new("RGB", (1024, 512), (54, 27, 18))
    draw = ImageDraw.Draw(image)
    for row in range(4):
        shift = 128 if row % 2 else 0
        shades = rng.uniform(0.90, 1.08, 4)
        for k in range(5):
            x0, y0 = k * 256 - shift + 5, row * 128 + 5
            x1, y1 = x0 + 246, y0 + 118
            base = np.array([104, 44, 22]) * shades[k % 4]
            for inset, shade in ((0, 0.80), (4, 1.14), (9, 1.0)):
                draw.rounded_rectangle((x0 + inset, y0 + inset, x1 - (inset if inset < 9 else 6), y1 - (inset if inset < 9 else 8)), 10,
                                       fill=tuple(int(v) for v in np.clip(base * shade, 0, 255)))
    mottle = np.asarray(Image.fromarray(rng.uniform(0, 255, (16, 32)).astype(np.uint8)).resize((1024, 512), Image.BICUBIC), float)
    out = np.clip(np.asarray(image, float) * (1 + (mottle - 128) / 1100)[..., None], 0, 255).astype(np.uint8)
    return Image.fromarray(out).resize((512, 256), Image.LANCZOS)


def brickwork(group, picture, corner, across, up, kind="lit", upright=False):
    """A sheet of brick whose courses line up with its neighbours': its picture is placed by where it is in the room.
    [upright] stands the bricks on end, as over an opening."""
    corner, across, up = (np.asarray(v, float) for v in (corner, across, up))
    uv = []
    for p in (corner, corner + across, corner + up, corner + across + up):
        flat = np.linalg.norm(up[[0, 2]]) > np.linalg.norm(up[1:2])          # a floor: across and back
        u = p[0] if abs(across[0]) >= abs(across[2]) else p[2]
        v = p[2] if flat else -p[1]
        if upright:
            u, v = v, u
        uv.append((u / BRICK_TILE[0], v / BRICK_TILE[1]))
    sheet(group, picture, corner, across, up, kind=kind, uv=uv)


def shell():
    wall = plain((74, 42, 38), "wall")
    floor = scene.picture("floor", planks(), repeat=True)
    ceiling = plain((66, 38, 30), "ceiling")
    wood = timber((86, 48, 30), "beam")
    x, y, z = ROOM_X, ROOM_Y, ROOM_Z
    sheet("shell", floor, (-x, 0, z), (2 * x, 0, 0), (0, 0, -z), tile=1.1)
    sheet("shell", ceiling, (-x, y, 0), (2 * x, 0, 0), (0, 0, z))
    sheet("shell", wall, (-x, 0, 0), (2 * x, 0, 0), (0, y, 0))
    sheet("shell", wall, (x, 0, z), (-2 * x, 0, 0), (0, y, 0))
    sheet("shell", wall, (-x, 0, z), (0, 0, -z), (0, y, 0))
    sheet("shell", wall, (x, 0, 0), (0, 0, z), (0, y, 0))
    # Skirting and the beam under the ceiling.
    for height, thick in ((0.0, 0.10), (y - 0.09, 0.09)):
        box("shell", wood, (-x, height, 0), (x, height + thick, 0.025), tile=0.6, faces="front top bottom")
        box("shell", wood, (-x, height, z - 0.025), (x, height + thick, z), tile=0.6, faces="back top bottom")
        box("shell", wood, (-x, height, 0), (-x + 0.025, height + thick, z), tile=0.6, faces="right top bottom")
        box("shell", wood, (x - 0.025, height, 0), (x, height + thick, z), tile=0.6, faces="left top bottom")


def painted_wood(colour, name):
    """Paint over wood: nearly one colour, the grain only just showing."""
    grain = np.asarray(Image.fromarray(rng.uniform(0, 255, (48, 6)).astype(np.uint8)).resize((128, 128), Image.BICUBIC), float)
    return scene.picture(name, Image.fromarray(np.clip(np.array(colour) * (1 + (grain - 128) / 2600)[..., None], 0, 255).astype(np.uint8)), repeat=True)


def fireplace():
    cream = painted_wood((212, 190, 150), "cream")
    shade = painted_wood((188, 162, 122), "cream-shade")
    brown = timber((66, 30, 14), "mantelwood")
    brick = scene.picture("brick", bricks(), repeat=True)
    soot = plain((34, 18, 12), "soot")
    front = 0.42

    def block(px0, px1, py0, py1, z0, z1, picture=cream, tile=0.7, faces="front left right top bottom"):
        a, b = at(px0, py1, front), at(px1, py0, front)
        box("fireplace", picture, (a[0], a[1], z0), (b[0], b[1], z1), tile=tile, faces=faces)

    # The two pillars: a plinth, a fluted shaft and a capital.
    for x0 in (458, 1020):
        block(x0, x0 + 86, 520, 768, 0, front)
        block(x0 - 6, x0 + 92, 736, 768, front, front + 0.045)
        block(x0 - 2, x0 + 88, 728, 736, front, front + 0.030)
        block(x0 - 4, x0 + 90, 520, 534, front, front + 0.040)
        block(x0, x0 + 86, 534, 546, front, front + 0.022)
        for k in range(4):                                           # the ribs between the flutes
            px = x0 + 14 + k * 17
            block(px, px + 7, 556, 718, front, front + 0.016, shade)
    # The frieze over the opening, its panel framed where the name plate hangs.
    block(458, 1106, 372, 520, 0, front - 0.02)
    for a, b, c, d in ((500, 1066, 380, 388), (500, 1066, 500, 508), (500, 508, 388, 500), (1058, 1066, 388, 500)):
        block(a, b, c, d, front - 0.02, front + 0.008, shade)
    for x0 in (458, 1070):                                           # a square rosette above each pillar
        block(x0 + 2, x0 + 34, 424, 464, front - 0.02, front + 0.012, shade)
    block(448, 1116, 505, 520, 0, front + 0.02)
    # The top: brown, the shelf standing out over two mouldings.
    block(436, 1128, 342, 360, 0, front + 0.095, brown)
    block(446, 1118, 360, 370, 0, front + 0.06, brown)
    block(452, 1112, 370, 379, 0, front + 0.035, brown)
    for k in range(33):                                              # little teeth under the shelf
        px = 462 + k * 19.7
        block(px, px + 9, 379, 385, front - 0.02, front + 0.012, brown)
    # The hearth: a low bed of brick.
    a, b = at(492, 792, front), at(1114, 768, front)
    brickwork("fireplace", brick, (a[0], b[1], front + 0.22), (b[0] - a[0], 0, 0), (0, 0, -(front + 0.22)))
    brickwork("fireplace", brick, (a[0], a[1], front + 0.22), (b[0] - a[0], 0, 0), (0, b[1] - a[1], 0))
    for x, way in ((a[0], 1), (b[0], -1)):
        edge = front + 0.22 if way > 0 else 0.0
        brickwork("fireplace", brick, (x, a[1], edge), (0, 0, -way * (front + 0.22)), (0, b[1] - a[1], 0))
    # The face round the opening: brick, with a course stood on end over it.
    lo, hi, head, foot = 586, 972, 556, 768
    face = front - 0.035

    def wall(px0, px1, py0, py1, upright=False):
        a, b = at(px0, py1, face), at(px1, py0, face)
        brickwork("fireplace", brick, a, (b[0] - a[0], 0, 0), (0, b[1] - a[1], 0), upright=upright)

    wall(544, lo, 520, foot)
    wall(hi, 1020, 520, foot)
    wall(lo, hi, 520, head, upright=True)
    a, b = at(lo, foot, face), at(hi, head, face)
    x0, x1, y0, y1, z1, z0 = a[0], b[0], a[1], b[1], face - 0.09, 0.02
    # The opening's own depth.
    brickwork("fireplace", brick, (x0, y0, face), (0, 0, z1 - face), (0, y1 - y0, 0))
    brickwork("fireplace", brick, (x1, y0, z1), (0, 0, face - z1), (0, y1 - y0, 0))
    brickwork("fireplace", brick, (x0, y1, face), (x1 - x0, 0, 0), (0, 0, z1 - face))
    inset = 0.11
    brickwork("firebox", brick, (x0 + inset, y0, z0), (x1 - x0 - 2 * inset, 0, 0), (0, y1 - y0, 0), kind="soot")
    brickwork("firebox", brick, (x0, y0, z1), (inset, 0, z0 - z1), (0, y1 - y0, 0), kind="soot")
    brickwork("firebox", brick, (x1 - inset, y0, z0), (inset, 0, z1 - z0), (0, y1 - y0, 0), kind="soot")
    brickwork("firebox", brick, (x0, y0 + 0.002, z1), (x1 - x0, 0, 0), (0, 0, z0 - z1), kind="soot")
    sheet("firebox", soot, (x0, y1, z0), (x1 - x0, 0, 0), (0, 0, z1 - z0), kind="soot")
    # As the MilkDrop preset draws it: tongues behind the charcoal heap, smaller ones licking up out of it. A card's
    # texture coordinates are places on the painting (in screen heights), which is what the flames are worked out from.
    def fire_card(group, picture, kind, z, x0, y0, x1, y1, uv=None, extra=(0, 0, 0)):
        corners = [at(x0 * 864, y1 * 864, z), at(x1 * 864, y1 * 864, z), at(x0 * 864, y0 * 864, z), at(x1 * 864, y0 * 864, z)]
        card(group, picture, corners, uv or [(x0, y1), (x1, y1), (x0, y0), (x1, y0)], kind, extra)

    white = plain((255, 255, 255), "white")
    # Smooth random values, two of them, repeating: 64 across, for the flames' eddies (room.frag).
    grains = [np.asarray(Image.fromarray(np.pad(rng.integers(0, 256, (64, 64)).astype(np.uint8), 2, "wrap")).resize((272, 272), Image.BICUBIC))[8:264, 8:264] for _ in range(2)]
    scene.picture("noise", Image.fromarray(np.dstack([grains[0], grains[1], grains[0]])), repeat=True)
    coals = scene.picture("coals", Image.open(f"{HERE}/../app/src/main/assets/xmas/coals.png").convert("RGBA"))
    # The logs' ends and lumps of charcoal behind the heap, so it has a body from the side.
    lump = plain((28, 16, 12), "lump")
    for k in range(70):
        middle = at(rng.uniform(650, 910), rng.uniform(748, 766), 0.0)
        ball("firebox", lump, [middle[0] * 1.02, y0 + rng.uniform(0.012, 0.05), rng.uniform(0.05, 0.15)],
             rng.uniform(0.018, 0.042), 3, 6, "coal")
    fire_card("fire-back", white, "fire", 0.07, 0.69, 0.60, 1.115, 0.895, extra=(0, 0, 0))
    fire_card("fire-coals", coals, "coals", 0.17, 0.732, 0.786, 1.072, 0.886, uv=[(0, 1), (1, 1), (0, 0), (1, 0)])
    fire_card("fire-front", white, "fire", 0.19, 0.69, 0.60, 1.115, 0.895, extra=(1, 0, 0))


def sprite(parts, high, yaw):
    """Model [parts] seen level from the front, turned by [yaw]: an RGBA picture [high] pixels tall, its leaves cut by
    their picture's mask, lit from above and the left."""
    points = np.concatenate([turned(p["p"], yaw) for p in parts])
    low, top = points.min(0), points.max(0)
    scale = high / (top[1] - low[1])
    wide = int((top[0] - low[0]) * scale) + 2
    image = np.zeros((high, wide, 4))
    depth = np.full((high, wide), -np.inf)
    light = unit(np.array([-0.5, 0.75, 0.45]))
    for part in parts:
        p = turned(part["p"], yaw)
        x, y, z = (p[:, 0] - low[0]) * scale, (top[1] - p[:, 1]) * scale, p[:, 2]
        skin = None
        if part["picture"] is not None:
            skin = np.asarray(part["picture"].convert("RGBA").resize((512, 512)), float) / 255
        flat = np.clip(np.asarray(part["factor"][:3], float), 0, 1) ** (1 / 2.2)
        normals = turned(part["n"], yaw) if part["n"] is not None else None
        for tri in part["i"]:
            tx, ty = x[tri], y[tri]
            x0, x1 = max(int(tx.min()), 0), min(int(tx.max()) + 2, wide)
            y0, y1 = max(int(ty.min()), 0), min(int(ty.max()) + 2, high)
            area = (ty[1] - ty[2]) * (tx[0] - tx[2]) + (tx[2] - tx[1]) * (ty[0] - ty[2])
            if x1 <= x0 or y1 <= y0 or abs(area) < 1e-9:
                continue
            gx, gy = np.meshgrid(np.arange(x0, x1) + 0.5, np.arange(y0, y1) + 0.5)
            a = ((ty[1] - ty[2]) * (gx - tx[2]) + (tx[2] - tx[1]) * (gy - ty[2])) / area
            b = ((ty[2] - ty[0]) * (gx - tx[2]) + (tx[0] - tx[2]) * (gy - ty[2])) / area
            w = np.stack([a, b, 1 - a - b], -1)
            inside = (w >= -0.001).all(-1)
            if not inside.any():
                continue
            here = w @ z[tri]
            if skin is None:
                colour = np.zeros(gx.shape + (4,)) + [*flat, 1.0]
            else:
                uv = w @ part["t"][tri]
                colour = skin[(uv[..., 1] % 1 * 511).astype(int), (uv[..., 0] % 1 * 511).astype(int)].copy()
            if normals is not None:
                n = unit(normals[tri].mean(0))
                colour[..., :3] *= 0.62 + 0.55 * abs(float(n @ light))
            keep = inside & (colour[..., 3] > 0.45) & (here > depth[y0:y1, x0:x1])
            image[y0:y1, x0:x1][keep] = colour[keep]
            image[y0:y1, x0:x1, 3][keep] = 1.0
            depth[y0:y1, x0:x1][keep] = here[keep]
    return Image.fromarray((np.clip(image, 0, 1) * 255).astype(np.uint8))


def moonlit(tree, far, sky):
    """A tree under the night sky: cooled, its snow kept bright, [far] of it lost in the air."""
    pixels = np.asarray(tree, float)
    colour, mask = pixels[..., :3], pixels[..., 3:]
    light = (colour @ [0.3, 0.6, 0.1])[..., None] / 255
    shade = np.array([10, 26, 52]) + (np.array([70, 110, 150]) - [10, 26, 52]) * np.clip(light * 1.9, 0, 1)
    snow = np.clip((light - 0.42) * 2.6, 0, 1)
    colour = shade * (1 - snow) + np.array([200, 219, 250]) * snow
    colour = colour * (1 - far) + np.asarray(sky) * far
    return Image.fromarray(np.dstack([colour, mask]).astype(np.uint8))


def night(folder):
    """The view from the window: a clear night, a moon, snowy hills and firs (the downloaded pines) near and far."""
    wide, high = 512, 896
    y = np.linspace(0, 1, high)[:, None, None]
    sky = np.array([6, 16, 48]) + (np.array([48, 98, 168]) - [6, 16, 48]) * np.clip(y * 1.5, 0, 1) ** 1.5
    image = Image.fromarray(sky.repeat(wide, 1).astype(np.uint8)).convert("RGBA")
    draw = ImageDraw.Draw(image)
    for _ in range(260):
        x, h, b = rng.uniform(0, wide), rng.uniform(0, high * 0.5), int(rng.uniform(120, 245))
        draw.point((x, h), fill=(b, b, 255, 255))
    glow = np.zeros((high, wide))
    gy, gx = np.mgrid[0:high, 0:wide]
    far = np.hypot(gx - 118, gy - 130)
    halo_ = np.exp(-far / 46) * 90 + np.clip(27 - far, 0, 1) * 255
    image = Image.fromarray(np.clip(np.asarray(image, float) + halo_[..., None] * [0.82, 0.88, 1.0, 0], 0, 255).astype(np.uint8))

    pines = load(f"{folder}/43-snow-pines.glb")
    trees = [[p for p in pines if p["mesh"].startswith(k)] for k in ("SnowTree1_", "SnowTree2_", "SnowTree1.001_")]
    cache = {}

    def fir(which, tall, yaw, x, foot, haze):
        key = which, tall, yaw
        if key not in cache:
            cache[key] = sprite(trees[which], tall, yaw)
        tree = moonlit(cache[key], haze, (44, 86, 150))
        image.alpha_composite(tree, (int(x - tree.width / 2), int(foot - tree.height)))

    def drift(top, wobble, colour, lit):
        nonlocal image
        x = np.arange(wide)
        line = top + wobble * np.sin(x * 0.011 + top) + wobble * 0.4 * np.sin(x * 0.037 + top * 2)
        below = np.clip((gy - line[None, :]) / 1.5, 0, 1)
        deep = np.clip((gy - line[None, :]) / 90, 0, 1)[..., None]
        grain = np.asarray(Image.fromarray(rng.uniform(0, 255, (56, 32)).astype(np.uint8)).resize((wide, high), Image.BICUBIC), float)
        snow = np.array(lit) * (1 - deep) + np.array(colour) * deep + (grain[..., None] - 128) / 14
        layer = np.dstack([np.clip(snow, 0, 255), below * 255]).astype(np.uint8)
        image.alpha_composite(Image.fromarray(layer))

    for k in range(46):                                       # the far wood on the hill
        fir(k % 3, int(rng.uniform(64, 110)), k % 4 * 1.57, k * 12 + rng.uniform(-10, 10), 610 + rng.uniform(-22, 26), 0.62)
    drift(622, 14, (56, 92, 148), (108, 144, 196))
    for k, (x, tall) in enumerate(((40, 190), (150, 150), (235, 210), (330, 160), (500, 180))):
        fir(k % 3, tall, k * 1.3, x, 700 + (k % 2) * 16, 0.30)
    drift(712, 16, (96, 134, 190), (164, 194, 236))
    fir(1, 560, 0.6, 402, 836, 0.04)                          # the two the painting shows
    fir(0, 420, 2.3, 150, 806, 0.10)
    fir(2, 170, 0.0, 278, 820, 0.06)
    drift(805, 12, (148, 180, 226), (214, 230, 252))
    return image.convert("RGB")


def window():
    frame = plain((74, 40, 26), "frame")
    view = scene.picture("night", night(sys.argv[1]))

    def pane(origin, across, out, wide, low, high, columns, rows):
        """A window on a wall: [origin] its left end on the floor, [across] along the wall, [out] into the room."""
        origin, across, out = (np.asarray(v, float) for v in (origin, across, out))
        up = np.array([0.0, 1, 0])
        sheet("window", view, origin + up * low + out * 0.012, across * wide, up * (high - low), kind="night")

        def bar(u0, u1, v0, v1, deep):
            corners = [origin + across * u + up * v + out * d for u in (u0, u1) for v in (v0, v1) for d in (0.0, deep)]
            low_, high_ = np.min(corners, axis=0), np.max(corners, axis=0)
            box("window", frame, low_, high_)

        for k in range(columns + 1):
            u, t = wide * k / columns, 0.05 if k in (0, columns) else 0.022
            bar(u - t / 2, u + t / 2, low, high, 0.07 if k in (0, columns) else 0.04)
        for k in range(rows + 1):
            v, t = low + (high - low) * k / rows, 0.05 if k in (0, rows) else 0.022
            bar(0, wide, v - t / 2, v + t / 2, 0.07 if k in (0, rows) else 0.04)
        bar(-0.08, wide + 0.08, low - 0.08, low - 0.03, 0.15)
        white = plain((214, 228, 250), "drift")

        def drift(u0, u1, v, thick, deep):
            """A lumpy ridge of snow lying from [u0] to [u1] at height [v], fuller at its ends."""
            count = max(int((u1 - u0) / 0.02), 5)
            u = np.linspace(u0, u1, count)
            t = (u - u0) / (u1 - u0)
            lumps = np.convolve(rng.uniform(0.45, 1.3, count + 4), np.ones(5) / 5, "valid")
            radius = thick * lumps * (1.0 + 0.9 * np.abs(2 * t - 1) ** 4) * np.clip(np.minimum(t, 1 - t) * 14, 0.15, 1)
            path = origin + across * u[:, None] + up * (v + radius * 0.35)[:, None] + out * deep
            tube("window", white, path, radius, 7, "snow")

        for k in range(rows):
            v = low + (high - low) * k / rows + (0.025 if k == 0 else 0.011)
            for c in range(columns):
                drift(wide * c / columns + 0.012, wide * (c + 1) / columns - 0.012, v, 0.016 if k else 0.028, 0.024)
        drift(-0.08, wide + 0.08, low - 0.03, 0.026, 0.10)
        drift(-0.02, wide + 0.02, high + 0.02, 0.020, 0.07)

    low, high = at(1214, 500, 0.0), at(1500, 0, 0.0)
    pane((low[0], 0, 0), (1, 0, 0), (0, 0, 1), high[0] - low[0], low[1], high[1], 3, 4)
    pane((ROOM_X, 0, 3.4), (0, 0, 1), (-1, 0, 0), 1.2, 0.75, 2.2, 3, 4)


def painted_bulbs():
    """The preset's bulbs (tv/app/src/main/assets/xmas/bulbs.png): each one's pixel, number, colour and depth."""
    image = np.asarray(Image.open(f"{HERE}/../app/src/main/assets/xmas/bulbs.png").convert("RGB")).astype(int)
    r, g, b = image[..., 0], image[..., 1], image[..., 2]
    ys, xs = np.nonzero(b > 0)
    keys = r[ys, xs] * 256 + g[ys, xs]
    out = []
    for key in np.unique(keys):
        mine = keys == key
        y, x = ys[mine], xs[mine]
        near = b[y, x] >= b[y, x].max() - 6
        out.append((x[near].mean(), y[near].mean(), int(g[y[0], x[0]]), int(r[y[0], x[0]] // 50),
                    min((r[y[0], x[0]] % 50) / 50 * 1.25, 1.0)))
    return out


def lights(radius_at):
    """Puts the bulbs on the tree (its radius at a height) and along the garland."""
    colours = ((255, 70, 45), (60, 235, 90), (80, 140, 255), (255, 185, 40), (255, 80, 200))
    axis_x = at(245, 400, 0.6)[0]
    for px, py, number, colour, near in painted_bulbs():
        tree = not (px > 405 and 300 < py < 470) and px < 500
        z = 0.6 if tree else 0.57
        for _ in range(3 if tree else 0):
            point = at(px, py, z)
            r = radius_at(point[1])
            z = 0.6 + near * np.sqrt(max(r * r - (point[0] - axis_x) ** 2, 0.0)) + 0.02
        point = at(px, py, z)
        group = "tree-lights" if tree else "garland"
        picture = plain(colours[colour % 5], "bulb%d" % (colour % 5))
        ball(group, picture, point, 0.011, 3, 6, "bulb")
        part = scene.parts[(group, picture, "bulb")]
        part[1][-1] = np.tile([number, colour, 0.0], (len(part[1][-1]), 1))
        halo(group + "-glow", point + [0, 0, 0.012], 0.055, number, colour)


def spray_picture(name, green, tip):
    """One flat spray of fir: a twig, side twigs and many needles, cut out."""
    big = Image.new("RGBA", (1024, 512), (0, 0, 0, 0))
    draw = ImageDraw.Draw(big)

    def twig(x, y, angle, length, needle, thick):
        steps = int(length / 9)
        for k in range(steps):
            u = k / steps
            px, py = x + np.cos(angle) * length * u, y + np.sin(angle) * length * u
            for side in (-1, 1):
                a = angle + side * rng.uniform(0.55, 1.05)
                reach = needle * (1.0 - 0.45 * u) * rng.uniform(0.8, 1.15)
                mix = rng.uniform(0, 1) * (0.35 + 0.65 * u)
                colour = tuple(int(g + (t - g) * mix) for g, t in zip(green, tip))
                draw.line((px, py, px + np.cos(a) * reach, py + np.sin(a) * reach), fill=colour + (255,), width=8)
        draw.line((x, y, x + np.cos(angle) * length, y + np.sin(angle) * length), fill=(74, 48, 24, 255), width=thick)

    for u, side in ((0.16, -1), (0.24, 1), (0.42, -1), (0.52, 1), (0.66, -1), (0.74, 1)):
        twig(20 + 960 * u, 256, side * rng.uniform(0.55, 0.75), 330 * (1.1 - u), 62, 7)
    twig(20, 256, 0.0, 950, 82, 11)
    return scene.picture(name, big.resize((256, 128), Image.LANCZOS))


def sprigs(group, path, count, length, shade):
    """Fir sprays along [path], each leaning its own way out of it."""
    path = np.asarray(path, float)
    sprays = [spray_picture("spray%d" % k, g, t) for k, (g, t) in enumerate((((22, 70, 34), (70, 130, 52)), ((16, 54, 30), (44, 100, 50)), ((34, 80, 30), (106, 150, 56))))]
    along = np.linspace(0, len(path) - 1, count)
    for k, s_ in enumerate(along):
        i = min(int(s_), len(path) - 2)
        start = path[i] + (path[i + 1] - path[i]) * (s_ - i) + rng.uniform(-0.02, 0.02, 3)
        way = unit(path[i + 1] - path[i] + 1e-9)
        out = unit(way * rng.choice((-1, 1)) * 1.3 + rng.normal(0, 0.5, 3) + [0, -0.22, 0.30])
        side = unit(np.cross(out, unit(rng.normal(0, 0.5, 3) + [0, 0.25, 1.0])))
        reach = length * rng.uniform(0.8, 1.2)
        a, b, half = start - out * reach * 0.12, start + out * reach, side * reach * 0.27
        sag = np.array([0, -reach * 0.10, 0])
        scene.add(group, sprays[k % 3], [a - half, b - half + sag, a + half, b + half + sag], [(0, 0), (1, 0), (0, 1), (1, 1)],
                  [[0, 1, 2], [2, 1, 3]], kind="needles")


def garland():
    front = 0.50
    top = [at(px, py, front) for px, py in ((430, 352), (520, 340), (640, 346), (768, 342), (900, 347), (1040, 340), (1130, 352))]
    drops = [[at(px, py, front) for px, py in ((446, 345), (428, 395), (434, 450), (430, 478))],
             [at(px, py, front) for px, py in ((1116, 345), (1138, 400), (1130, 462), (1136, 496))]]
    sprigs("garland", top, 380, 0.145, 0)
    for path, count in ((drops[0], 90), (drops[1], 105)):
        sprigs("garland", path, count, 0.125, 0)
    berry = plain((196, 16, 22), "berry")
    for px, py in ((478, 338), (592, 345), (668, 336), (880, 344), (962, 336), (1082, 345), (436, 412), (1134, 420)):
        for _ in range(6):
            ball("garland", berry, at(px + rng.uniform(-13, 13), py + rng.uniform(-9, 9), front + 0.085), 0.0125, 4, 7, "shiny")
    for k, px in enumerate((522, 620, 770, 918, 1030)):
        bauble("garland", at(px, 356 + 7 * (k % 2), front + 0.075), 0.029, (GOLD, STRIPED_RED, GOLD, RED, SNOWFLAKE)[k])
    for k, (px, py) in enumerate(((548, 350), (708, 347), (832, 351), (995, 349), (430, 388), (1138, 372), (434, 462), (1128, 472))):
        cone("garland", at(px, py, front + 0.08) + [0, -0.025, 0], 0.085, k)
    for px, py in ((452, 362), (1112, 362)):
        flake_bauble("garland", at(px, py + 14, front + 0.09), 0.036)


def wrapping(name, paper, ribbon, flakes):
    """A present's paper, a ribbon down its middle, and the ribbon's own picture."""
    image = Image.new("RGB", (128, 128), paper)
    draw = ImageDraw.Draw(image)
    if flakes:
        for _ in range(16):
            x, y, r = rng.uniform(0, 128), rng.uniform(0, 128), rng.uniform(5, 11)
            for k in range(6):
                a = k * np.pi / 3
                draw.line((x, y, x + r * np.cos(a), y + r * np.sin(a)), fill=flakes, width=2)
    draw.rectangle((54, 0, 74, 128), fill=ribbon)
    return scene.picture(name, image), plain(ribbon, "ribbon-" + name)


def present(px, py_top, py_floor, width_px, z, yaw, paper):
    """A wrapped box standing where the painting has it, with its bow."""
    picture, ribbon = paper
    low = at(px, py_floor, z)
    w = width_px * (EYE_Z - z) / FOCAL
    h = at(px, py_top, z)[1] - low[1]
    d = w * 0.7
    corners = lambda dx, dy, dz: turned(np.array([dx, dy, dz]), yaw) + [low[0], 0, z - d / 2]
    for a, across, up in (((-w / 2, 0, d / 2), (w, 0, 0), (0, h, 0)), ((w / 2, 0, -d / 2), (-w, 0, 0), (0, h, 0)),
                          ((-w / 2, 0, -d / 2), (0, 0, d), (0, h, 0)), ((w / 2, 0, d / 2), (0, 0, -d), (0, h, 0)),
                          ((-w / 2, h, d / 2), (w, 0, 0), (0, 0, -d))):
        sheet("presents", picture, corners(*a), turned(np.array(across), yaw), turned(np.array(up), yaw))
    knot = corners(0, h + 0.012, 0)
    for side in (-1, 1):
        loop = [knot + turned(np.array([side * w * 0.22 * np.sin(t), 0.075 * np.sin(t) ** 2 * (1 if t < np.pi / 2 else 0.6),
                                        0.03 * np.sin(2 * t)]), yaw) for t in np.linspace(0, np.pi, 9)]
        tube("presents", ribbon, loop, 0.014, 5)
        tail = [knot, knot + turned(np.array([side * w * 0.2, 0.0, d * 0.35]), yaw), knot + turned(np.array([side * w * 0.28, -0.05, d * 0.53]), yaw)]
        tube("presents", ribbon, tail, 0.012, 5)
    ball("presents", ribbon, knot, 0.024, 3, 6)


def presents(folder):
    """The downloaded set under the tree, where the painting has its presents, and again round the room."""
    for px, py, z, width, yaw in ((215, 850, 1.05, 1.05, 0.15), (425, 800, 0.62, 0.55, 2.4), (-40, 868, 1.3, 0.7, -0.6)):
        foot = at(px, py, z)
        put("presents", place(load(f"{folder}/32-gift-set.glb"), (foot[0], 0, z), width=width, yaw=yaw), 2200, size=512)
    put("presents-far", place(load(f"{folder}/32-gift-set.glb"), (1.7, 0, 5.0), width=0.9, yaw=1.0), 1200, size=256)


def lantern(group, foot, high):
    """The candle lantern the user picked (six panes, a domed cap with stars, a ring handle), in antique brass."""
    foot = np.asarray(foot, float)
    brass = plain((112, 82, 40), "brass")
    gilt = plain((228, 182, 84), "gilt")
    wide = high * 0.21
    lathe(group, brass, foot, [(0.0, 0.0), (wide * 1.15, 0.002), (wide * 1.15, high * 0.05), (wide, high * 0.08), (0.0, high * 0.08)], 12, "shiny")
    for k in range(6):
        a = k * np.pi / 3 + 0.25
        out = np.array([np.sin(a), 0, np.cos(a)]) * wide * 0.92
        tube(group, brass, [foot + out + [0, high * 0.07, 0], foot + out + [0, high * 0.60, 0]], high * 0.016, 5, "shiny")
    lathe(group, brass, foot, [(wide * 1.12, high * 0.58), (wide * 1.2, high * 0.61), (wide * 0.95, high * 0.70), (wide * 0.5, high * 0.74),
                               (wide * 0.62, high * 0.78), (wide * 0.45, high * 0.84), (0.0, high * 0.86)], 12, "shiny")
    for k in range(5):
        a = k * 2 * np.pi / 5
        ball(group, gilt, foot + [np.sin(a) * wide * 0.82, high * 0.675, np.cos(a) * wide * 0.82], high * 0.018, 3, 5, "glow")
    ring = [foot + [np.cos(t) * wide * 0.5, high * 0.86 + np.sin(t) * high * 0.14, 0] for t in np.linspace(0, np.pi, 11)]
    tube(group, brass, ring, high * 0.012, 5, "shiny")
    lathe(group, plain((244, 226, 186), "wax"), foot, [(wide * 0.42, high * 0.08), (wide * 0.42, high * 0.27), (0.0, high * 0.27)], 10, "wax")
    flame(group, foot + [0, high * 0.28, 0], high * 0.24, foot[0] * 5.0)
    halo(group + "-glow", foot + [0, high * 0.37, 0.05], high * 0.7, foot[0] * 5.0, 5)


def mantel():
    candle("mantel", at(515, 349, 0.36), 0.14)
    candle("mantel", at(1046, 349, 0.36), 0.15)
    candle("mantel", at(545, 349, 0.24), 0.08, 0.022)
    candle("mantel", at(1018, 349, 0.24), 0.09, 0.022)
    # The little wooden tree with its star.
    pale = timber((214, 170, 112), "pale")
    foot = at(995, 349, 0.34)
    box("mantel", pale, foot + [-0.07, 0, -0.05], foot + [0.07, 0.035, 0.05], tile=0.1)
    for k, (wide, low) in enumerate(((0.075, 0.055), (0.060, 0.11), (0.044, 0.165))):
        lathe("mantel", pale, foot, [(0.012, low - 0.02), (wide, low), (0.0, low + 0.085)], 10, "shiny")
    gold = plain((255, 196, 72), "gilt2")
    for k in range(5):
        a = k * 2 * np.pi / 5
        out = np.array([np.sin(a), np.cos(a), 0])
        side = np.array([np.cos(a), -np.sin(a), 0]) * 0.011
        middle = foot + [0, 0.272, 0.01]
        scene.add("mantel", gold, [middle - side, middle + out * 0.034, middle + side], np.zeros((3, 2)), [[0, 1, 2]], kind="glow")
    halo("mantel-glow", foot + [0, 0.272, 0.03], 0.08, 3, 5)
    # The block the deer stands on.
    foot = at(568, 349, 0.34)
    box("mantel", pale, foot + [-0.09, 0, -0.05], foot + [0.09, 0.035, 0.05], tile=0.1)
    cone("mantel", at(455, 349, 0.38), 0.08, 3)
    cone("mantel", at(1112, 349, 0.38), 0.07, 5)


def frame():
    """The painting's slim golden frame with the cover in it."""
    low, high = at(618, 308, 0.05), at(946, 8, 0.05)
    gold = np.linspace(0, 1, 64)[None, :]
    colour = np.array([150, 96, 30]) + (np.array([255, 214, 120]) - [150, 96, 30]) * (0.5 + 0.5 * np.sin(gold * 7.0))[..., None]
    gilt = scene.picture("frame-gold", Image.fromarray(np.repeat(colour, 8, 0).astype(np.uint8)), repeat=True)
    for inset, wide, deep in ((0.0, 0.016, 0.052), (0.016, 0.020, 0.036), (0.036, 0.008, 0.046)):
        x0, y0, x1, y1 = low[0] + inset, low[1] + inset, high[0] - inset, high[1] - inset
        for a, b in (((x0, y0), (x1, y0 + wide)), ((x0, y1 - wide), (x1, y1)), ((x0, y0), (x0 + wide, y1)), ((x1 - wide, y0), (x1, y1))):
            box("frame", gilt, (a[0], a[1], 0.0), (b[0], b[1], deep), tile=0.35, faces="front left right top bottom")
    inner = 0.044
    sheet("cover", plain((12, 20, 40), "cover"), (low[0] + inner, low[1] + inner, 0.02), (high[0] - low[0] - 2 * inner, 0, 0),
          (0, high[1] - low[1] - 2 * inner, 0), kind="cover")


def plaque():
    """The preset's brass name plate on the frieze; the song's title and artist are drawn onto it as it plays."""
    brass = scene.picture("plaque", Image.open(f"{HERE}/../app/src/main/assets/xmas/plaque.png").convert("RGBA").resize((1024, 213)))
    low, high = at(548, 502, 0.445), at(1018, 405, 0.445)
    sheet("plaque", brass, (low[0], low[1], 0.445), (high[0] - low[0], 0, 0), (0, high[1] - low[1], 0), kind="cover")


def flake(draw, x, y, r, colour, wide=2):
    for k in range(6):
        a = k * np.pi / 3
        tip = x + r * np.cos(a), y + r * np.sin(a)
        draw.line((x, y, *tip), fill=colour, width=wide)
        for u in (0.45, 0.72):
            root = x + r * u * np.cos(a), y + r * u * np.sin(a)
            for turn in (-0.8, 0.8):
                draw.line((*root, root[0] + r * 0.26 * np.cos(a + turn), root[1] + r * 0.26 * np.sin(a + turn)), fill=colour, width=max(wide - 1, 1))


def carpet():
    """The painting's rug: deep red, cream bands of small knots round it, snowflakes in rows."""
    wide, high = 768, 576
    base = np.array([104, 13, 18], float)
    image = Image.new("RGB", (wide, high), tuple(int(v) for v in base))
    draw = ImageDraw.Draw(image)
    cream, rose = (188, 152, 116), (146, 56, 44)
    for inset, thick in ((10, 5), (30, 3), (70, 3), (88, 5)):
        draw.rectangle((inset, inset, wide - inset, high - inset), outline=cream, width=thick)
    for x in range(50, wide - 40, 26):
        for y in (50, high - 50):
            flake(draw, x, y, 12, cream, 2)
    for y in range(76, high - 70, 26):
        for x in (50, wide - 50):
            flake(draw, x, y, 12, cream, 2)
    for row, y in enumerate(range(140, high - 110, 74)):
        for k, x in enumerate(range(140 + 48 * (row % 2), wide - 110, 96)):
            flake(draw, x, y, 34 if (row + k) % 2 else 19, cream if (row + k) % 3 else rose, 3)
    pile = np.asarray(Image.fromarray(rng.uniform(0, 255, (288, 384)).astype(np.uint8)).resize((wide, high), Image.BICUBIC), float)
    return Image.fromarray(np.clip(np.asarray(image, float) * (1 + (pile - 128) / 340)[..., None], 0, 255).astype(np.uint8))


def rug():
    picture = scene.picture("carpet", carpet())
    sheet("rug", picture, (-1.17, 0.006, 2.47), (2.09, 0, 0), (0, 0, -1.59))
    fringe = plain((206, 170, 130), "fringe")
    for x in np.arange(-1.16, 0.91, 0.022):
        for z, way in ((0.88, -1), (2.47, 1)):
            a, b = np.array([x, 0.005, z]), np.array([x + 0.009, 0.005, z])
            tip = np.array([x + rng.uniform(-0.004, 0.012), 0.004, z + way * rng.uniform(0.025, 0.038)])
            scene.add("rug", fringe, [a, b, tip], np.zeros((3, 2)), [[0, 1, 2]], np.tile([0.0, 1, 0], (3, 1)))


def ivy_leaf(name, colour):
    """One ivy leaf, its stalk at the top: heart-shaped, pale along the veins."""
    big = Image.new("RGBA", (256, 256), (0, 0, 0, 0))
    draw = ImageDraw.Draw(big)
    half = [(128, 34), (168, 14), (204, 30), (206, 76), (250, 104), (212, 128), (214, 152), (176, 162), (152, 200), (128, 248)]
    draw.polygon(half + [(256 - x, y) for x, y in half[::-1]], fill=colour + (255,))
    vein = tuple(min(int(v * 1.7) + 14, 255) for v in colour) + (255,)
    draw.line((128, 40, 128, 228), fill=vein, width=6)
    for k in range(3):
        for side in (-1, 1):
            draw.line((128, 74 + 36 * k, 128 + side * (84 - 18 * k), 100 + 46 * k), fill=vein, width=3)
    return scene.picture(name, big.resize((128, 128), Image.LANCZOS))


def plants(folder):
    """Ivy trailing where the painting has it, and a monstera in its stand by the chair."""
    leaves = [ivy_leaf("ivy%d" % k, c) for k, c in enumerate(((30, 82, 44), (46, 104, 46), (22, 66, 48), (66, 112, 40)))]
    stem = plain((48, 62, 28), "ivystem")
    # (painting x, where its tip ends, depth from the wall)
    for px, end, z in ((34, 262, 0.42), (70, 200, 0.46), (104, 130, 0.40), (10, 150, 0.36),
                       (398, 96, 0.10), (432, 168, 0.12), (478, 122, 0.09), (505, 158, 0.13), (548, 70, 0.10),
                       (1018, 78, 0.10), (1044, 150, 0.12), (1090, 104, 0.09), (1124, 168, 0.13), (1160, 60, 0.10),
                       (1268, 66, 0.30), (1330, 40, 0.34)):
        tip = at(px, end, z)
        top = np.array([tip[0] + rng.uniform(-0.05, 0.05), ROOM_Y - 0.08, z])
        count = max(int((top[1] - tip[1]) / 0.035), 6)
        u = np.linspace(0, 1, count)
        sway = rng.uniform(0, 6.3)
        path = top + (tip - top) * u[:, None]
        path[:, 0] += 0.035 * np.sin(u * 9.0 + sway) * u
        path[:, 2] += 0.020 * np.sin(u * 7.0 + sway * 2)
        tube("vines", stem, path, 0.0028, 3, "needles")
        for k, at_ in enumerate(path):
            for _ in range(2 if rng.uniform() < 0.55 else 1):
                size = rng.uniform(0.052, 0.082) * (1.0 - 0.35 * u[k] ** 3)
                side = 1 if (k + _) % 2 else -1
                lean = side * rng.uniform(0.35, 1.1)
                down = np.array([np.sin(lean), -np.cos(lean), rng.uniform(-0.1, 0.45)])
                down = unit(down)
                across = unit(np.cross(down, unit([rng.uniform(-0.7, 0.7), rng.uniform(-0.2, 0.5), 1.0])))
                base = at_ + [side * 0.012, 0, rng.uniform(0.0, 0.035)]
                half, long_ = across * size * 0.5, down * size
                scene.add("vines", leaves[rng.integers(0, 4)], [base - half, base + half, base - half + long_, base + half + long_],
                          [(0, 0), (1, 0), (0, 1), (1, 1)], [[0, 1, 2], [2, 1, 3]], kind="needles")
    put("plant", place(load(f"{folder}/47-monstera.glb"), (2.22, 0, 1.95), height=1.25), 4200, size=256, kind="needles")


def side_table(folder):
    wood = timber((96, 44, 20), "tablewood")
    foot = at(1455, 790, 1.45)
    top = foot[1]
    foot = np.array([foot[0], 0.0, 1.45])
    lathe("table", wood, foot, [(0.0, top - 0.045), (0.205, top - 0.045), (0.225, top - 0.022), (0.215, top), (0.0, top)], 24, "shiny")
    lathe("table", wood, foot, [(0.028, 0.09), (0.055, 0.12), (0.03, 0.18), (0.062, 0.24), (0.028, top * 0.72), (0.045, top - 0.07), (0.10, top - 0.045)], 14, "shiny")
    for k in range(3):
        a = k * 2 * np.pi / 3 + 0.5
        out = np.array([np.sin(a), 0, np.cos(a)])
        tube("table", wood, [foot + [0, 0.13, 0], foot + out * 0.09 + [0, 0.09, 0], foot + out * 0.17 + [0, 0.02, 0], foot + out * 0.21 + [0, 0.016, 0]],
             [0.03, 0.024, 0.018, 0.022], 7, "shiny")
    # The glowing glass with its gold lattice.
    lattice_ = Image.new("RGB", (128, 64), (255, 176, 72))
    draw = ImageDraw.Draw(lattice_)
    for k in range(-4, 20):
        draw.line((k * 16, 0, k * 16 + 64, 64), fill=(150, 92, 28), width=3)
        draw.line((k * 16, 0, k * 16 - 64, 64), fill=(150, 92, 28), width=3)
    glass = scene.picture("lattice", lattice_)
    where = np.array([at(1424, 700, 1.45)[0], top, 1.47])
    lathe("table", glass, where, [(0.0, 0.001), (0.040, 0.002), (0.047, 0.095)], 16, "glow")
    lathe("table", plain((214, 170, 70), "gilt"), where, [(0.050, 0.093), (0.050, 0.104), (0.044, 0.104)], 16, "shiny")
    halo("table-glow", where + [0, 0.06, 0.05], 0.14, 1, 5)
    where = np.array([at(1494, 700, 1.43)[0], top, 1.40])
    lathe("table", plain((206, 152, 52), "pot"), where, [(0.0, 0.0), (0.048, 0.002), (0.068, 0.105), (0.072, 0.115), (0.060, 0.115)], 16, "shiny")
    return where + [0, 0.085, 0], top


def dining(folder):
    """A table laid for Christmas on the right of the room, out of the painting's view, and its chairs."""
    cx, cz, high = 1.63, 3.55, 0.74
    half_w, half_l = 0.46, 0.82
    wood = timber((104, 50, 22), "tablewood")
    cloth = scene.picture("cloth", cloth_picture(), repeat=True)
    top = np.array([cx, high, cz])
    box("dining", cloth, top + [-half_w, -0.035, -half_l], top + [half_w, 0.0, half_l], tile=0.5, faces="top front back left right")
    for x0, z0, across in ((-half_w, half_l, (2 * half_w, 0, 0)), (half_w, -half_l, (-2 * half_w, 0, 0)),
                           (-half_w, -half_l, (0, 0, 2 * half_l)), (half_w, half_l, (0, 0, -2 * half_l))):
        sheet("dining", cloth, top + [x0, -0.20, z0], across, (0, 0.17, 0), tile=0.5)
    for dx in (-half_w + 0.08, half_w - 0.08):
        for dz in (-half_l + 0.1, half_l - 0.1):
            lathe("dining", wood, (cx + dx, 0.0, cz + dz), [(0.025, 0), (0.035, 0.05), (0.022, 0.12), (0.045, 0.45), (0.03, 0.55), (0.045, high - 0.03)], 10, "shiny")

    # The spread of food in the middle, running along the table.
    food = load(f"{folder}/25-table.glb")
    put("dining", place(food, (cx, high, cz + 0.05), width=0.52), 6000, size=512)
    milk = load(f"{folder}/26-milk-and-cookies.glb")
    put("dining", place(milk, (cx - 0.27, high, cz - 0.55), height=0.19), 1800, size=256)
    mugs = load(f"{folder}/33-chocolate.glb")
    put("dining", place(mugs, (cx + 0.27, high, cz + 0.55), width=0.20, yaw=0.6), 1800, size=256)

    china = plain((236, 232, 224), "china")
    gilt = plain((214, 170, 70), "gilt")
    glass = plain((150, 20, 40), "wine")
    for dx, dz, turn in ((-0.31, -0.30, 1), (-0.31, 0.32, 1), (0.31, -0.30, -1), (0.31, 0.32, -1), (0.0, -0.66, 0), (0.0, 0.66, 0)):
        middle = top + [dx, 0.0, dz]
        lathe("dining", china, middle, [(0.0, 0.004), (0.07, 0.006), (0.11, 0.016)], 16, "shiny")
        lathe("dining", gilt, middle, [(0.108, 0.0155), (0.117, 0.018)], 16, "shiny")
        beside = middle + [0.02 * turn, 0, 0.15 if turn else -0.0] + ([0.16, 0, 0.0] if not turn else [0, 0, 0])
        lathe("dining", china, beside, [(0.03, 0.002), (0.004, 0.006), (0.004, 0.055)], 8, "shiny")
        lathe("dining", glass, beside, [(0.004, 0.055), (0.030, 0.075), (0.034, 0.105), (0.030, 0.13)], 10, "shiny")
    # A cake with berries, a bowl of fruit, two bottles and the candles.
    cake = top + [0.02, 0.0, -0.52]
    lathe("dining", china, cake, [(0.05, 0.0), (0.02, 0.03), (0.02, 0.05), (0.13, 0.062)], 18, "shiny")
    lathe("dining", plain((246, 240, 228), "icing"), cake, [(0.10, 0.062), (0.10, 0.145), (0.088, 0.158), (0.0, 0.16)], 18, "shiny")
    for k in range(9):
        a = k * 2 * np.pi / 9
        ball("dining", plain((188, 18, 26), "berry2"), cake + [0.072 * np.cos(a), 0.168, 0.072 * np.sin(a)], 0.014, 4, 6, "shiny")
    bowl = top + [-0.04, 0.0, 0.62]
    lathe("dining", gilt, bowl, [(0.05, 0.0), (0.035, 0.02), (0.10, 0.055), (0.125, 0.085)], 18, "shiny")
    fruit = [plain(c, "fruit%d" % k) for k, c in enumerate(((236, 132, 20), (176, 22, 28), (140, 170, 40)))]
    for k in range(9):
        a, r = k * 2.4, 0.062 if k < 7 else 0.0
        ball("dining", fruit[k % 3], bowl + [r * np.cos(a), 0.092 + (0.05 if k >= 7 else 0.0), r * np.sin(a)], 0.038, 6, 10, "shiny")
    for dx, dz, colour in ((0.24, -0.02, (30, 74, 44)), (-0.25, 0.08, (74, 16, 26))):
        lathe("dining", plain(colour, "bottle%02x%02x" % colour[:2]), top + [dx, 0, dz],
              [(0.0, 0.0), (0.042, 0.002), (0.042, 0.18), (0.015, 0.235), (0.014, 0.30), (0.0, 0.30)], 14, "shiny")
    for dz, tall in ((-0.22, 0.20), (0.30, 0.17)):
        candle("dining", top + [0.0, 0.0, dz], tall, 0.022)

    for dx, dz, yaw in ((-0.66, -0.34, -np.pi / 2), (-0.66, 0.42, -np.pi / 2), (0.66, -0.34, np.pi / 2), (0.66, 0.42, np.pi / 2),
                        (0.0, -1.05, 0.0), (0.0, 1.05, np.pi)):
        chair = load(f"{folder}/05-armchair.glb")
        put("chairs", place(chair, (cx + dx, 0, cz + dz), height=1.02, width=0.56, depth=0.52, yaw=yaw), 1100,
            tint=(100, 24, 28), size=256)


def cloth_picture():
    """A deep red cloth with a fine gold check."""
    y, x = np.mgrid[0:128, 0:128]
    image = np.array([138, 20, 26])[None, None, :] * (0.92 + 0.08 * (((x // 8) + (y // 8)) % 2))[..., None]
    lines = ((x % 64) < 3) | ((y % 64) < 3)
    image = np.where(lines[..., None], np.array([206, 158, 66]), image)
    return Image.fromarray(np.clip(image, 0, 255).astype(np.uint8))


def walls():
    """What hangs on the walls the painting never showed."""
    gilt = scene.picture("frame-gold", None) if "frame-gold" in scene.pictures else plain((200, 150, 60), "gilt3")
    views = [crop((1214, 0, 1500, 500), (128, 192), "art-night"), crop((20, 280, 420, 760), (128, 160), "art-tree")]

    def picture(origin, across, out, wide, high, art):
        origin, across, out = (np.asarray(v, float) for v in (origin, across, out))
        up = np.array([0.0, 1, 0])
        sheet("walls", art, origin + out * 0.03, across * wide, up * high)
        for u0, u1, v0, v1 in ((-0.05, wide + 0.05, -0.05, 0.0), (-0.05, wide + 0.05, high, high + 0.05), (-0.05, 0.0, 0, high), (wide, wide + 0.05, 0, high)):
            corners = [origin + across * u + up * v + out * d for u in (u0, u1) for v in (v0, v1) for d in (0.0, 0.05)]
            box("walls", gilt, np.min(corners, axis=0), np.max(corners, axis=0))

    sheet("walls", scene.pictures and "night", (-ROOM_X + 0.012, 0.95, 3.62), (0, 0, -1.44), (0, 1.38, 0), kind="night")
    picture((ROOM_X, 1.25, 2.0), (0, 0, 1), (-1, 0, 0), 0.6, 0.85, views[0])
    picture((0.95, 1.35, ROOM_Z), (-1, 0, 0), (0, 0, -1), 0.55, 0.72, views[1])
    picture((-0.45, 1.35, ROOM_Z), (-1, 0, 0), (0, 0, -1), 0.55, 0.72, views[0])
    # Swags of fir with their lights along the beam, on the walls behind and to the right.
    for a, b in (((-2.3, 2.45, ROOM_Z - 0.06), (2.3, 2.45, ROOM_Z - 0.06)), ((ROOM_X - 0.06, 2.45, 0.6), (ROOM_X - 0.06, 2.45, 5.6))):
        a, b = np.array(a), np.array(b)
        path = [a + (b - a) * u - [0, 0.20 * np.sin(np.pi * (u * 4 % 1)), 0] for u in np.linspace(0, 1, 33)]
        sprigs("walls", path, 260, 0.13, 0)
        for k, p_ in enumerate(path[1:-1]):
            colours = ((255, 70, 45), (60, 235, 90), (80, 140, 255), (255, 185, 40), (255, 80, 200))
            toward = np.array([0, -0.03, -0.09]) if p_[2] > 5.8 else np.array([-0.09, -0.03, 0])
            picture_ = plain(colours[k % 5], "bulb%d" % (k % 5))
            ball("walls-lights", picture_, p_ + toward, 0.016, 3, 6, "bulb")
            part = scene.parts[("walls-lights", picture_, "bulb")]
            part[1][-1] = np.tile([k, k % 5, 0.0], (len(part[1][-1]), 1))
            halo("walls-glow", p_ + toward * 1.1, 0.07, k, k % 5)


def models(folder):
    def model(name):
        return load(f"{folder}/{name}.glb") if os.path.exists(f"{folder}/{name}.glb") else None

    # The tree: where the painting has it, from the floor to the star.
    tree = model("31-tree-c") or model("02-tree-a")
    if tree:
        # Its own presents are left out: ours stand where the painting has them.
        tree = [p_ for p_ in tree if not any(w in (p_["name"] + p_["mesh"]).lower() for w in ("gift", "earth", "barrel", "star", "stand"))]
        top = at(245, 12, 0.6)
        for part in tree:
            if "Leaf" in part["name"] or "Tree_Material" in part["name"]:
                part["factor"] = [part["factor"][0] * 0.30, part["factor"][1] * 0.42, part["factor"][2] * 0.36, 1]
        put("tree", place(tree, (top[0], 0.02, 0.6), height=top[1] - 0.02, width=1.45, depth=1.2), 30000, size=512, kind="needles")
        points = np.concatenate([p_["p"] for p_ in tree])
        away = np.hypot(points[:, 0] - top[0], points[:, 2] - 0.6)

        def radius_at(h):
            band = np.abs(points[:, 1] - h) < 0.09
            return float(np.percentile(away[band], 92)) if band.sum() > 20 else 0.1
    else:
        def radius_at(h):
            return max(0.05, 0.7 * (1 - h / 2.3))
    lights(radius_at)
    for k, (px, py, size) in enumerate(((200, 196, 17), (338, 226, 10), (352, 265, 12), (101, 392, 19), (396, 402, 16), (55, 446, 14),
                                        (322, 358, 14), (326, 596, 21), (373, 620, 11), (38, 598, 14), (34, 500, 12), (393, 480, 17))):
        y = at(px, py, 0.9)[1]
        dx = at(px, py, 0.9)[0] - at(245, py, 0.9)[0]
        z = 0.6 + np.sqrt(max(radius_at(y) ** 2 - dx * dx, 0.01))
        bauble("tree-baubles", at(px, py, z), size * 1.12 * (EYE_Z - z) / FOCAL, (RED, GOLD, STRIPED_WHITE, SNOWFLAKE, STRIPED_RED, GOLD, GLITTER, SNOWFLAKE, GOLD, STRIPED_RED, RED, GLITTER)[k])
    # Gold drops and cones among the balls.
    gold = plain((236, 180, 58), "drop")

    def on_tree(px, py, out=0.02):
        y = at(px, py, 0.9)[1]
        dx = at(px, py, 0.9)[0] - at(245, py, 0.9)[0]
        return at(px, py, 0.6 + np.sqrt(max(radius_at(y) ** 2 - dx * dx, 0.01)) + out)

    for px, py in ((232, 190), (150, 340), (352, 420), (90, 530), (290, 540), (205, 455)):
        c = on_tree(px, py)
        lathe("tree-baubles", gold, c + [0, -0.085, 0], [(0.0, 0), (0.008, 0.022), (0.004, 0.034), (0.017, 0.058), (0.006, 0.072), (0.011, 0.082), (0.0, 0.09)], 8, "shiny")
    for k, (px, py) in enumerate(((300, 180), (130, 420), (340, 520), (60, 590), (240, 330))):
        cone("tree-baubles", on_tree(px, py), 0.075, k)
    # The star.
    middle = at(245, 40, 0.62)
    star("tree-star", middle, 0.11)
    for px, py, r in ((262, 214, 0.046), (168, 372, 0.052), (300, 470, 0.056)):
        y = at(px, py, 0.9)[1]
        dx = at(px, py, 0.9)[0] - at(245, py, 0.9)[0]
        flake_bauble("tree-baubles", at(px, py, 0.6 + np.sqrt(max(radius_at(y) ** 2 - dx * dx, 0.01)) + r * 0.6), r)
    halo("tree-glow", middle + [0, 0, 0.06], 0.17, 3, 5)
    chair = model("35-wingback")
    if chair:
        foot = at(1345, 862, 0.9)
        put("armchair", place(chair, (foot[0] - 0.02, 0, 0.82), height=1.22, width=0.98, yaw=-0.55), 7000, tint="greens to red", size=512)
    pot, table_top = side_table(folder)
    flower = model("07-poinsettia")
    if flower:
        put("table", place(flower, pot, height=0.24), 3000, size=256)
    mugs = model("33-chocolate")
    if mugs:
        put("table", place(mugs, (pot[0] - 0.09, table_top, 1.58), width=0.19), 2500, size=256)
    rug()
    plaque()
    books = model("09-bookcases")
    if books:
        tall = [p for p in books if "Small" not in p["mesh"]]
        foot = at(62, 700, 0.2)
        put("books-near", place(tall, (foot[0], 0, 0.2), height=2.35, width=0.85, depth=0.32), 2500)
        put("books-far", place(model("09-bookcases"), (-ROOM_X + 0.2, 0, 1.3), height=2.2, width=1.5, depth=0.36, yaw=np.pi / 2), 3500)
    if model("11-curtains"):
        teal = lambda part: (20, 104, 98) if "Foreground" in part["name"] else None
        foot = at(1340, 700, 0.14)
        put("curtains", place(model("11-curtains"), (foot[0], 0.10, 0.14), height=2.55, width=1.40, tip=np.pi / 2), 5000, tint=teal, size=256,
            skip=("CurtainMain",))
        put("curtains-far", place(model("11-curtains"), (ROOM_X - 0.12, 0.3, 4.0), height=2.2, width=1.7, yaw=-np.pi / 2, tip=np.pi / 2), 4000,
            tint=teal, size=256, skip=("CurtainMain",))
    stockings = model("15-stockings")
    if stockings:
        # Each is two parts, the stocking and its loop: two hang at each end, clear of the name plate.
        hung = [stockings[k:k + 2] for k in range(0, len(stockings) - 1, 2)]
        for one, px in zip(hung, (494, 556, 1010, 1072)):
            top = at(px, 510, 0.50)
            put("stockings", place(one, (top[0], top[1] - 0.25, 0.50 + 0.004 * (px % 3)), height=0.25), 600, size=256)
    for px in (468, 1090):
        lantern("mantel", at(px, 349, 0.36), 0.29)
    dining(folder)
    # Further round the room, once they are there.
    for name, group, foot, how, faces in (
            ("18-reindeer", "mantel", at(568, 349, 0.34) + [0, 0.035, 0], {"height": 0.31, "yaw": 1.35}, 2500),
            ("19-nutcracker", "mantel", at(955, 349, 0.3), {"height": 0.24}, 1800),
            ("14-wreath", "wreaths", (ROOM_X - 0.08, 1.35, 2.95), {"height": 0.7, "yaw": -np.pi / 2}, 2500),
            ("14-wreath", "wreaths", (0.2, 1.45, ROOM_Z - 0.08), {"height": 0.75, "yaw": np.pi}, 2500),
            ("21-toy-train", "train", (-1.35, 0.0, 1.75), {"width": 0.45, "yaw": 0.6}, 3000),
            ("22-clock", "clock", (-ROOM_X + 0.25, 0, 4.9), {"height": 2.15, "yaw": np.pi / 2}, 3000),
            ("23-door", "door", (-ROOM_X + 0.05, 0, 2.9), {"height": 2.25, "yaw": np.pi / 2}, 1500),
            ("24-sofa", "sofa", (-0.2, 0, ROOM_Z - 0.55), {"width": 2.2, "yaw": np.pi}, 5000)):
        parts = model(name)
        if parts:
            put(group, place(parts, foot, **how), faces, size=256, tint=None)


if __name__ == "__main__":
    shell()
    fireplace()
    window()
    garland()
    mantel()
    frame()
    walls()
    presents(sys.argv[1])
    plants(sys.argv[1])
    models(sys.argv[1])
    scene.write(sys.argv[2])
