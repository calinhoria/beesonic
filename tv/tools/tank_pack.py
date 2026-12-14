#!/usr/bin/env python3
# Builds the aquarium's tank, all of it solid:
#   python3 tools/tank_pack.py <downloads> app/src/main/assets/aqua/tank [preview.png]
# Needs Pillow, numpy and meshoptimizer.
#
# <downloads> holds, from Poly Haven (CC0, https://polyhaven.com) at 1k, the glTF of rock_moss_set_01,
# rock_moss_set_02, namaqualand_boulder_05, dry_branches_medium_01, dead_quiver_branch_01, fern_02,
# anthurium_botany_01, calathea_orbifolia_01, nettle_plant and shrub_sorrel_01 (a plant's leaf mask as its
# textures/Alpha.png), and the colour picture ganges_river_pebbles/diff.jpg. The rocks are made lighter for a TV box;
# the gravel bed, more plants, their leaf picture and the picture of light ripples are made here. Each mesh is a BSM1 file (see model_pack.py), already standing where it
# belongs: x right, y up, z away from the eye, in screen heights at z 0, the eye 3 in front (viz/engine/Swim.kt).
import json
import os
import struct
import sys

import meshoptimizer
import numpy as np
from PIL import Image

EYE, MIDDLE = 3.0, 0.8889
rng = np.random.default_rng(7)
UP = np.array([0.0, 1.0, 0.0])


def at(X, Y, z):
    """The point seen at (X, Y) of the 1.7778 x 1 screen, z deep."""
    far = (EYE + z) / EYE
    return np.array([(X - MIDDLE) * far, (0.5 - Y) * far, z])


def floor_y(x, z):
    """The gravel bed: it climbs towards the back and is heaped at the sides."""
    x, z = np.asarray(x, float), np.asarray(z, float)
    side = np.clip((np.abs(x) - 0.35) / 0.65, 0, 1)
    return (-0.455 + 0.075 * np.clip((z + 0.2) / 2.0, 0, 1) + 0.085 * side * side * (3 - 2 * side)
            + 0.010 * np.sin(x * 9.0 + z * 4.0) * np.sin(z * 7.0 - x * 3.0))


def unit(v):
    return v / np.maximum(np.linalg.norm(v, axis=-1, keepdims=True), 1e-9)


class Mesh:
    def __init__(self):
        self.p, self.n, self.t, self.i, self.count = [], [], [], [], 0

    def add(self, position, uv, index, normal=None):
        index = np.asarray(index, np.int64).reshape(-1, 3)
        if normal is None:
            face = np.cross(position[index[:, 1]] - position[index[:, 0]], position[index[:, 2]] - position[index[:, 0]])
            normal = np.zeros_like(position)
            for k in range(3):
                np.add.at(normal, index[:, k], face)
            normal = unit(normal)
        self.p.append(position)
        self.n.append(normal)
        self.t.append(uv)
        self.i.append(index + self.count)
        self.count += len(position)

    def arrays(self):
        return (np.concatenate(self.p).astype("<f4"), np.concatenate(self.n).astype("<f4"),
                np.concatenate(self.t).astype("<f4"), np.concatenate(self.i).ravel())

    def write(self, path):
        p, n, t, i = self.arrays()
        assert len(p) < 65536, (path, len(p))
        with open(path, "wb") as f:
            f.write(b"BSM1" + struct.pack("<ii", len(p), len(i)) + np.hstack([p, n, t]).tobytes() + i.astype("<u2").tobytes())


def grid(rows, cols):
    """Triangles of a (rows+1) x (cols+1) lattice of points, row by row."""
    a = np.arange(rows)[:, None] * (cols + 1) + np.arange(cols)[None, :]
    a = a.ravel()
    return np.concatenate([np.stack([a, a + 1, a + cols + 1], 1), np.stack([a + 1, a + cols + 2, a + cols + 1], 1)])


# ---- Rocks ----

def models(folder, name):
    """The meshes of a glTF set as (positions, normals, texture coordinates, triangles)."""
    doc = json.load(open(f"{folder}/{name}/{name}.gltf"))
    blob = open(f"{folder}/{name}/{doc['buffers'][0]['uri']}", "rb").read()
    kinds = {5123: np.uint16, 5125: np.uint32, 5126: np.float32}
    widths = {"SCALAR": 1, "VEC2": 2, "VEC3": 3}

    def array(i):
        a = doc["accessors"][i]
        v = doc["bufferViews"][a["bufferView"]]
        kind, n = kinds[a["componentType"]], widths[a["type"]]
        assert v.get("byteStride") in (None, kind().itemsize * n)
        return np.frombuffer(blob, kind, a["count"] * n, v.get("byteOffset", 0) + a.get("byteOffset", 0)).reshape(-1, n)

    out = []
    for mesh in doc["meshes"]:
        part = mesh["primitives"][0]
        out.append((array(part["attributes"]["POSITION"]).astype(np.float32),
                    array(part["attributes"]["NORMAL"]).astype(np.float32),
                    array(part["attributes"]["TEXCOORD_0"]).astype(np.float32),
                    array(part["indices"]).ravel().astype(np.uint32)))
    skin = next(i["uri"] for i in doc["images"] if "diff" in i["uri"])
    return out, Image.open(f"{folder}/{name}/{skin}").convert("RGB")


def fewer(model, faces):
    """A mesh brought down to about [faces] triangles."""
    p, n, t, index = model
    less = np.zeros(len(index), np.uint32)
    count = meshoptimizer.simplify(less, index, p.copy(), target_index_count=faces * 3, target_error=0.08)
    used, index = np.unique(less[:count], return_inverse=True)
    return p[used], n[used], t[used], index


def scans(folder, name, faces):
    """The scanned rocks of a set, each made lighter, standing on y 0, 1 wide."""
    meshes, skin = models(folder, name)
    out = []
    for model in meshes:
        p, n, t, index = fewer(model, faces)
        low, high = p.min(0), p.max(0)
        p = (p - [(low[0] + high[0]) / 2, low[1], (low[2] + high[2]) / 2]) / max(high[0] - low[0], high[2] - low[2])
        out.append((p, n, t, index.reshape(-1, 3)))
    return out, skin


def foliage(folder, name):
    """The plants of a set, each standing on y 0 and 1 high, and their picture with its leaf mask."""
    meshes, skin = models(folder, name)
    out = []
    for p, n, t, index in meshes:
        low, high = p.min(0), p.max(0)
        foot = p[p[:, 1] < low[1] + 0.12 * (high[1] - low[1])]
        middle = (foot.min(0) + foot.max(0)) / 2
        p = (p - [middle[0], low[1], middle[2]]) / (high[1] - low[1])
        out.append((p, n, t, index.reshape(-1, 3)))
    cut = Image.open(f"{folder}/{name}/textures/Alpha.png")
    cut = cut.convert("L") if cut.mode not in ("I", "I;16") else cut.point(lambda v: v / 256).convert("L")
    picture = skin.resize((512, 512), Image.LANCZOS).convert("RGBA")
    picture.putalpha(cut.resize((512, 512), Image.LANCZOS))
    return out, picture


def yawed(angle):
    c, s = np.cos(angle), np.sin(angle)
    return np.array([[c, 0, s], [0, 1, 0], [-s, 0, c]])


class Many:
    """Meshes of one picture, as many as their 16-bit indices need."""

    def __init__(self):
        self.meshes = [Mesh()]

    def add(self, position, uv, index, normal=None):
        if self.meshes[-1].count + len(position) > 65000:
            self.meshes.append(Mesh())
        self.meshes[-1].add(position, uv, index, normal)

    def plant(self, model, X, z, height, turn, lift=None):
        """A scanned plant at screen column X, [height] high on the screen."""
        p, n, t, index = model
        x = (X - MIDDLE) * (EYE + z) / EYE
        y = float(floor_y(x, z)) - 0.012 if lift is None else lift
        spin = yawed(turn)
        self.add(p @ spin.T * (height * (EYE + z) / EYE) + [x, y, z], t, index, n @ spin.T)


def stand(mesh, rock, X, z, width, turn, squash=1.0, sink=0.12):
    """A rock on the bed at screen column X, [width] wide on the screen."""
    p, n, t, index = rock
    c, s = np.cos(turn), np.sin(turn)
    spin = np.array([[c, 0, s], [0, 1, 0], [-s, 0, c]])
    size = 1.3 * width * (EYE + z) / EYE
    x = (X - MIDDLE) * (EYE + z) / EYE
    q = (p * [1, squash, 1]) @ spin.T * size
    q += [x, float(floor_y(x, z)) - sink * q[:, 1].max(), z]
    mesh.add(q, t, index, unit((n / [1, squash, 1]) @ spin.T))


# ---- Gravel ----

def bed():
    mesh = Mesh()
    cols, rows = 96, 56
    z = -1.0 + 3.4 * (np.arange(rows + 1) / rows) ** 1.15
    x = np.linspace(-1.9, 1.9, cols + 1)
    X, Z = np.meshgrid(x, z)
    p = np.stack([X, floor_y(X, Z), Z], 2).reshape(-1, 3)
    index = grid(rows, cols)[:, [0, 2, 1]]
    mesh.add(p, p[:, [0, 2]] * 2.3, index)
    # Loose pebbles in front, where the eye can tell them.
    t = (1 + 5 ** 0.5) / 2
    ico = unit(np.array([[-1, t, 0], [1, t, 0], [-1, -t, 0], [1, -t, 0], [0, -1, t], [0, 1, t], [0, -1, -t], [0, 1, -t],
                         [t, 0, -1], [t, 0, 1], [-t, 0, -1], [-t, 0, 1]], float))
    faces = np.array([[0, 11, 5], [0, 5, 1], [0, 1, 7], [0, 7, 10], [0, 10, 11], [1, 5, 9], [5, 11, 4], [11, 10, 2],
                      [10, 7, 6], [7, 1, 8], [3, 9, 4], [3, 4, 2], [3, 2, 6], [3, 6, 8], [3, 8, 9], [4, 9, 5],
                      [2, 4, 11], [6, 2, 10], [8, 6, 7], [9, 8, 1]])
    for _ in range(600):
        zz = -0.30 + 1.15 * rng.random() ** 1.6
        xx = rng.uniform(-1.0, 1.0) * (EYE + zz) / EYE
        r = rng.uniform(0.007, 0.019) * (1.6 if rng.random() < 0.05 else 1.0)
        shape = ico * [r * rng.uniform(0.9, 1.4), r * rng.uniform(0.55, 0.85), r * rng.uniform(0.9, 1.3)]
        q = shape + [xx, float(floor_y(xx, zz)) + r * 0.25, zz]
        # Each takes its colour from one spot of the gravel picture.
        uv = rng.random(2) + ico[:, [0, 2]] * 0.022
        mesh.add(q, uv, faces, ico)
    return mesh


# ---- The sunken tree ----

def branch(mesh, model, foot, tip, thick=1.0, roll=0.0):
    """A scanned branch (lying along z, thick end at +z) stood from [foot] to [tip]; returns points along it."""
    p, n, t, index = model
    p, n = p.astype(float), n.astype(float)
    low, high = p.min(0), p.max(0)
    length = high[2] - low[2]
    end = p[p[:, 2] > high[2] - 0.06 * length]
    middle = (end.min(0) + end.max(0)) / 2
    # Along the branch is now +y.
    q = np.stack([p[:, 0] - middle[0], high[2] - p[:, 2], p[:, 1] - middle[1]], 1)
    m = np.stack([n[:, 0], -n[:, 2], n[:, 1]], 1)
    reach = np.asarray(tip, float) - foot
    size = np.linalg.norm(reach)
    # The branch's own far end comes to [tip].
    far = q[q[:, 1] > 0.96 * length].mean(0)
    q = (q @ yawed(roll).T) * [thick, 1, thick]
    far = (far @ yawed(roll).T) * [thick, 1, thick]
    q *= size / np.linalg.norm(far)
    a, b = unit(far), unit(reach)
    v, c = np.cross(a, b), float(a @ b)
    k = np.array([[0, -v[2], v[1]], [v[2], 0, -v[0]], [-v[1], v[0], 0]])
    spin = np.eye(3) + k + k @ k / (1 + c)
    q = q @ spin.T + foot
    mesh.add(q, t, index.reshape(-1, 3)[:, :], unit((m @ yawed(roll).T / [thick, 1, thick]) @ spin.T))
    return q


def sunken_tree(src):
    dry, dry_skin = models(src, "dry_branches_medium_01")
    drift, drift_skin = models(src, "dead_quiver_branch_01")
    # Lighter for the TV.
    thick, long, forked = (fewer(m, 2600) for m in dry)
    thick, long, forked = ((p, n, t, i) for p, n, t, i in (thick, long, forked))
    wood, stumps, marks = Mesh(), Mesh(), []
    for model, foot, tip, wide, roll in [
        # The trunk out of the left corner, its crown, and a long limb over the water.
        (thick, at(0.02, 1.02, 0.55), at(0.13, 0.36, 0.62), 1.25, 0.3),
        (forked, at(0.10, 0.48, 0.62), at(0.50, -0.02, 0.60), 1.5, 0.9),
        (long, at(0.12, 0.40, 0.58), at(0.66, 0.17, 0.40), 1.05, 2.0),
        (forked, at(0.12, 0.44, 0.60), at(0.02, -0.10, 0.62), 1.6, 3.6),
        (long, at(0.06, 0.70, 0.62), at(0.40, 0.48, 0.72), 0.80, 4.4),
        # A smaller one on the right, behind the plants.
        (forked, at(1.66, 0.98, 1.20), at(1.42, 0.24, 1.35), 1.4, 5.3),
        (long, at(1.68, 0.70, 1.20), at(1.80, 0.16, 1.00), 1.0, 1.2),
    ]:
        marks.append(branch(wood, model, foot, tip, wide, roll))
    # Heavy driftwood at the foot.
    old = fewer(drift[0], 3500)
    low, high = old[0].min(0), old[0].max(0)
    for X, z, size, turn, lean in [(0.14, 0.48, 0.34, 0.4, -0.5), (0.34, 0.66, 0.24, 3.4, 1.3)]:
        x = (X - MIDDLE) * (EYE + z) / EYE
        p = (old[0] - [(low[0] + high[0]) / 2, low[1], (low[2] + high[2]) / 2]) / (high[1] - low[1]) * size
        c, sn = np.cos(lean), np.sin(lean)
        spin = yawed(turn) @ np.array([[c, -sn, 0], [sn, c, 0], [0, 0, 1]])
        q = p @ spin.T
        q += [x, float(floor_y(x, z)) - q[:, 1].min() - 0.03, z]
        stumps.add(q, old[2], old[3].reshape(-1, 3), old[1] @ spin.T)
    return wood, dry_skin, stumps, drift_skin, marks


# ---- Plants ----

def curve(points, n):
    """[n] points along a smooth line through [points] (x, y, z, thickness)."""
    q = np.array(points, float)
    q = np.vstack([2 * q[0] - q[1], q, 2 * q[-1] - q[-2]])
    out = []
    for s in np.linspace(0, len(points) - 1, n):
        i = min(int(s), len(points) - 2)
        u = s - i
        a, b, c, d = q[i:i + 4]
        out.append(0.5 * (2 * b + (c - a) * u + (2 * a - 5 * b + 4 * c - d) * u * u + (3 * b - a - 3 * c + d) * u ** 3))
    return np.array(out)


# The leaf picture's columns.
DEEP, GREEN, LIME, OLIVE, RED, WINE, MOSS, DARK = range(8)


def leaf_picture():
    colours = [(30, 100, 42), (74, 150, 40), (150, 190, 46), (104, 128, 36), (180, 62, 40), (140, 30, 52),
               (70, 118, 26), (22, 74, 44)]
    w, h = 64, 512
    u = (np.arange(w) + 0.5) / w
    v = 1 - (np.arange(h) + 0.5) / h  # 0 at the leaf's root
    U, V = np.meshgrid(u, v)
    strips = []
    for c in colours:
        across = np.abs(U - 0.5) * 2
        light = 0.72 + 0.42 * V + 0.10 * across
        light += 0.30 * np.exp(-((U - 0.5) / 0.035) ** 2)  # the midrib
        vein = np.abs(np.sin((V * 15 - across * 3.2) * np.pi))
        light += 0.14 * np.exp(-(vein / 0.16) ** 2) * (1 - across)
        light += 0.05 * np.sin(U * 57 + V * 91) * np.sin(U * 23 - V * 143)
        strips.append(np.clip(light[..., None] * np.array(c), 0, 255))
    return Image.fromarray(np.concatenate(strips, 1).astype(np.uint8))


class Plants:
    """Leaves in as many meshes as their 16-bit indices need."""

    def __init__(self):
        self.meshes = [Mesh()]

    def add(self, *a):
        if self.meshes[-1].count > 64000:
            self.meshes.append(Mesh())
        self.meshes[-1].add(*a)

    def leaf(self, root, way, length, width, colour, droop=0.0, fold=0.25, segments=7, pointed=0.6):
        """A blade from [root] towards [way], bending down by [droop] as it goes, creased along its middle."""
        way = unit(np.asarray(way, float))
        s = np.linspace(0, 1, segments + 1)
        heading = unit(way[None, :] - UP * (droop * s ** 1.5)[:, None])
        path = root + np.concatenate([[np.zeros(3)], np.cumsum(heading[1:] * (length / segments), axis=0)])
        side = np.cross(heading, UP + [0.0, 0.0, 0.9])
        side = unit(side)
        face = unit(np.cross(side, heading))
        half = width / 2 * np.maximum(np.sin(np.pi * np.clip(s * 0.92 + 0.04, 0, 1)) ** pointed, 0.04)
        half[-1] = width * 0.02
        cols = [-1.0, 0.0, 1.0]
        p = np.stack([path + side * (half * c)[:, None] - face * (half * fold * abs(c))[:, None] for c in cols], 1)
        u = (colour + 0.5 + np.array(cols) * 0.46) / 8
        uv = np.stack(np.broadcast_arrays(u[None, :], 0.03 + 0.94 * s[:, None]), 2)
        self.add(p.reshape(-1, 3), uv.reshape(-1, 2), grid(segments, 2))

    def around(self, lean, angle):
        return np.array([np.cos(angle) * lean, 1.0, np.sin(angle) * lean])

    def ribbons(self, X, z, top, colour, count, spread=0.05, width=0.020):
        """Eelgrass: long narrow blades from one patch, up to screen height [top]."""
        for _ in range(count):
            zz = z + rng.uniform(-0.08, 0.08)
            base = at(X + rng.uniform(-spread, spread), 0.9, zz)
            base[1] = floor_y(base[0], zz) - 0.01
            height = (at(X, top, zz)[1] - base[1]) * rng.uniform(0.65, 1.0)
            self.leaf(base, self.around(rng.uniform(0.02, 0.16), rng.uniform(0, 6.3)), height * 1.04,
                      width * rng.uniform(0.7, 1.25), colour, droop=rng.uniform(0.0, 0.22), fold=0.15, segments=10, pointed=0.3)

    def stems(self, X, z, top, colour, count, spread=0.06, size=0.052):
        """Stem plants: upright stalks with whorls of leaves, paler at the tips."""
        for _ in range(count):
            zz = z + rng.uniform(-0.07, 0.07)
            base = at(X + rng.uniform(-spread, spread), 0.9, zz)
            base[1] = floor_y(base[0], zz) - 0.01
            height = (at(X, top, zz)[1] - base[1]) * rng.uniform(0.6, 1.0)
            lean = np.array([rng.uniform(-0.12, 0.12), 1.0, rng.uniform(-0.08, 0.08)])
            tip = base + lean * height
            limbs = curve([[*base, 0.005], [*((base + tip) / 2 + [rng.uniform(-0.02, 0.02), 0, 0]), 0.004], [*tip, 0.002]], 40)
            # The stalk.
            ring = np.linspace(0, 2 * np.pi, 4)
            off = np.stack([np.cos(ring), np.zeros(4), np.sin(ring)], 1)
            p = limbs[::5, None, :3] + off[None] * limbs[::5, None, 3:]
            uv = np.broadcast_to([(colour + 0.5) / 8, 0.15], (p.shape[0], 4, 2))
            self.add(p.reshape(-1, 3), uv.reshape(-1, 2).copy(), grid(p.shape[0] - 1, 3))
            turn = rng.uniform(0, 6.3)
            step = size * 0.52
            for k in range(int(height / step)):
                f = (k + 1) * step / height
                if f > 1:
                    break
                root = limbs[min(int(f * 39), 39), :3]
                turn += 1.57 + rng.uniform(-0.2, 0.2)
                for a in (turn, turn + np.pi):
                    way = np.array([np.cos(a), 0.55 + 0.5 * f, np.sin(a)])
                    young = LIME if colour == GREEN and f > 0.82 else colour
                    self.leaf(root, way, size * rng.uniform(0.8, 1.2) * (1.1 - 0.35 * f), size * 0.34, young,
                              droop=0.5, segments=4)

    def rosette(self, X, z, length, colour, count, width=0.075, lift=0.0):
        """Broad leaves on stalks from one crown (sword plants, anubias)."""
        base = at(X, 0.9, z)
        base[1] = floor_y(base[0], z) + lift
        for k in range(count):
            a = k * 2.4 + rng.uniform(-0.3, 0.3)
            inner = k / count
            way = self.around(1.15 - inner * 0.95, a)
            reach = length * rng.uniform(0.75, 1.15)
            neck = base + unit(way) * reach * 0.34
            self.leaf(base, neck - base, np.linalg.norm(neck - base), 0.011, DEEP if colour != RED else WINE,
                      segments=3, pointed=0.05)
            self.leaf(neck, way, reach * 0.70, width * rng.uniform(0.8, 1.15), colour, droop=rng.uniform(0.35, 0.85),
                      fold=0.22, segments=9, pointed=0.75)

    def tuft(self, centre, spread, count, size, colour):
        """Small leaves close together: carpet plants and moss."""
        for _ in range(count):
            off = rng.normal(0, 1, 3) * spread
            way = np.array([rng.uniform(-1, 1), rng.uniform(0.2, 1.3), rng.uniform(-1, 1)])
            self.leaf(centre + off, way, size * rng.uniform(0.7, 1.3), size * 0.62, colour, droop=0.3, segments=2)


def planting(marks):
    plants = Plants()
    # Far back: a thicket at either side, low across the middle where the cover hangs.
    for X, top, colour, n in [(0.02, 0.10, DARK, 16), (0.24, 0.34, DEEP, 14), (0.44, 0.45, DARK, 10),
                              (1.34, 0.46, DARK, 10), (1.54, 0.30, DEEP, 14), (1.74, 0.12, DARK, 16)]:
        plants.ribbons(X, 1.75, top, colour, n * 2, 0.09, 0.028)
    for X in np.linspace(0.55, 1.22, 8):
        plants.ribbons(X, 1.9, 0.72 + rng.uniform(-0.03, 0.04), DARK, 9, 0.06, 0.018)
    # Stem plants in front of them.
    for X, z, top, colour, n in [(0.31, 1.35, 0.36, GREEN, 9), (0.47, 1.15, 0.50, GREEN, 7), (0.19, 1.05, 0.55, RED, 8),
                                 (0.58, 1.45, 0.70, OLIVE, 6), (1.36, 1.15, 0.52, GREEN, 7), (1.58, 1.25, 0.34, GREEN, 8),
                                 (1.70, 0.80, 0.10, RED, 9), (1.25, 1.50, 0.72, OLIVE, 6), (1.47, 0.85, 0.62, LIME, 8),
                                 (0.36, 0.70, 0.68, LIME, 7), (1.74, 0.45, 0.45, GREEN, 6)]:
        plants.stems(X, z, top, colour, n)
    plants.ribbons(0.80, 1.30, 0.80, GREEN, 12, 0.05, 0.014)
    plants.ribbons(1.12, 1.45, 0.76, OLIVE, 10, 0.05, 0.014)
    # Broad leaves.
    plants.rosette(1.30, 0.75, 0.17, RED, 16, 0.040)
    plants.rosette(0.50, 0.55, 0.13, WINE, 11, 0.034)
    plants.rosette(0.02, 0.15, 0.24, RED, 10, 0.050)
    # The carpet along the front and between the stones.
    for _ in range(170):
        z = rng.uniform(-0.05, 1.3)
        X = rng.uniform(-0.05, 1.83)
        if abs(X - 0.92) < 0.45 and z < 0.45 and rng.random() < 0.82:
            continue  # bare gravel in front of the middle
        p = at(X, 0.9, z)
        p[1] = floor_y(p[0], z) + 0.008
        plants.tuft(p, np.array([0.022, 0.004, 0.022]), int(rng.integers(5, 11)), 0.020,
                    [GREEN, LIME, GREEN, OLIVE][int(rng.integers(4))])
    # Moss on the tree's limbs: a mesh of its own, which does not sway off them.
    moss = Plants()
    for q in marks[:5]:
        tops = q[rng.integers(0, len(q), 40)]
        for point in tops:
            if point[1] > -0.25:
                moss.tuft(point + [0, 0.006, -0.01], np.array([0.012, 0.005, 0.012]), int(rng.integers(4, 9)), 0.014, MOSS)
    return plants.meshes, moss.meshes[0]


# ---- Light ripples ----

def ripples(size=256, cells=7):
    """A picture that tiles: the bright net that waves throw on whatever is under them."""
    points = rng.random((cells, cells, 2))
    U, V = np.meshgrid((np.arange(size) + 0.5) / size * cells, (np.arange(size) + 0.5) / size * cells)
    U = U + 0.22 * np.sin(V / cells * 2 * np.pi * 3)
    V = V + 0.22 * np.sin(U / cells * 2 * np.pi * 2)
    best = np.full((2, size, size), 9.0)
    for di in (-2, -1, 0, 1, 2):
        for dj in (-2, -1, 0, 1, 2):
            i, j = np.floor(U).astype(int) + di, np.floor(V).astype(int) + dj
            q = points[j % cells, i % cells]
            d = np.hypot(U - i - q[..., 0], V - j - q[..., 1])
            low = np.minimum(best[0], d)
            best = np.stack([low, np.minimum(best[1], np.maximum(best[0], d))])
    edge = np.clip(1 - (best[1] - best[0]) / 0.42, 0, 1)
    return Image.fromarray((edge ** 2.6 * 255).astype(np.uint8), "L")


# ---- A look at it on the computer ----

def preview(meshes, path, w=1280, h=720):
    depth = np.full((h, w), np.inf)
    out = np.zeros((h, w, 3))
    out[:] = np.linspace([20, 92, 82], [4, 40, 36], h)[:, None, :]
    sun = unit(np.array([-0.30, 0.90, -0.35]))
    for mesh, picture in meshes:
        p, n, t, i = mesh.arrays()
        tex = np.asarray(picture.convert("RGBA"), float)
        th, tw = tex.shape[:2]
        wz = EYE + p[:, 2]
        sx = (MIDDLE + p[:, 0] * EYE / wz) / 1.7778 * w
        sy = (0.5 - p[:, 1] * EYE / wz) * h
        for tri in i.reshape(-1, 3):
            x, y = sx[tri], sy[tri]
            x0, x1 = max(int(x.min()), 0), min(int(x.max()) + 1, w)
            y0, y1 = max(int(y.min()), 0), min(int(y.max()) + 1, h)
            if x0 >= x1 or y0 >= y1:
                continue
            area = (x[1] - x[0]) * (y[2] - y[0]) - (x[2] - x[0]) * (y[1] - y[0])
            if abs(area) < 1e-6:
                continue
            X, Y = np.meshgrid(np.arange(x0, x1) + 0.5, np.arange(y0, y1) + 0.5)
            a = ((x[1] - X) * (y[2] - Y) - (x[2] - X) * (y[1] - Y)) / area
            b = ((x[2] - X) * (y[0] - Y) - (x[0] - X) * (y[2] - Y)) / area
            c = 1 - a - b
            inside = (a >= 0) & (b >= 0) & (c >= 0)
            if not inside.any():
                continue
            k = np.stack([a[inside], b[inside], c[inside]], 1) / wz[tri]
            far = 1 / k.sum(1)
            k *= far[:, None]
            yy, xx = np.nonzero(inside)
            yy, xx = yy + y0, xx + x0
            uv = k @ t[tri]
            colour = tex[(np.floor(uv[:, 1] * th).astype(int)) % th, (np.floor(uv[:, 0] * tw).astype(int)) % tw]
            near = (far < depth[yy, xx]) & (colour[:, 3] > 90)
            if not near.any():
                continue
            k, yy, xx, far, colour = k[near], yy[near], xx[near], far[near], colour[near, :3]
            normal = unit(k @ n[tri])
            lit = 0.55 + 0.75 * np.abs(normal @ sun)
            fog = np.clip((far - EYE) * 0.30, 0, 0.62)[:, None]
            depth[yy, xx] = far
            out[yy, xx] = np.clip(colour * lit[:, None], 0, 255) * (1 - fog) + np.array([6, 66, 58]) * fog
    Image.fromarray(out.astype(np.uint8)).save(path)


def main(src, out, look=None):
    meshes = []
    for old in os.listdir(out):
        os.remove(f"{out}/{old}")

    def keep(name, mesh, picture, file=None, tint=(1, 1, 1)):
        mesh.write(f"{out}/{name}.bsm")
        if file:
            picture = Image.fromarray(np.clip(np.asarray(picture, float) * tint, 0, 255).astype(np.uint8))
            picture.save(f"{out}/{file}.jpg", quality=90)
        meshes.append((mesh, picture))
        print(f"{name}: {mesh.count} vertices, {sum(len(i) for i in mesh.i)} triangles")

    set1, skin1 = scans(src, "rock_moss_set_01", 1500)
    set2, skin2 = scans(src, "rock_moss_set_02", 1300)
    boulders, skin3 = scans(src, "namaqualand_boulder_05", 3000)

    rocks = Mesh()
    for k, X, z, width, turn in [(0, 0.34, 0.30, 0.22, 0.4), (1, 0.52, 0.62, 0.16, 2.1), (3, 0.24, 0.70, 0.20, 4.0),
                                 (2, 0.62, 1.05, 0.11, 1.0), (4, 1.50, 0.35, 0.26, 3.3), (5, 1.74, 0.55, 0.24, 5.2),
                                 (1, 1.27, 1.05, 0.12, 0.9)]:
        stand(rocks, set1[k], X, z, width, turn)
    keep("rocks1", rocks, skin1, "rocks1", (1.15, 1.10, 0.92))
    rocks = Mesh()
    for k, X, z, width, turn in [(0, 0.44, -0.02, 0.13, 1.1), (1, 0.09, -0.05, 0.18, 2.8), (2, 1.34, 0.12, 0.10, 0.2),
                                 (3, 1.72, -0.05, 0.17, 4.4), (4, 1.14, 0.95, 0.08, 2.0), (5, 0.72, 1.25, 0.09, 5.0),
                                 (6, 0.96, -0.12, 0.05, 1.7), (2, 0.68, 0.05, 0.045, 3.9), (0, 1.58, 0.90, 0.16, 0.7)]:
        stand(rocks, set2[k], X, z, width, turn, sink=0.18)
    keep("rocks2", rocks, skin2, "rocks2")
    big = Mesh()
    stand(big, boulders[0], 0.05, 0.95, 0.42, 0.5, squash=1.25)
    stand(big, boulders[0], 1.66, 1.20, 0.38, 3.6, squash=1.1)
    keep("boulder", big, skin3, "boulder")

    gravel = Image.open(f"{src}/ganges_river_pebbles/diff.jpg").convert("RGB").resize((1024, 1024), Image.LANCZOS)
    keep("bed", bed(), gravel, "bed", (0.80, 0.72, 0.58))
    wood, dry_skin, stumps, drift_skin, marks = sunken_tree(src)
    keep("wood", wood, dry_skin.resize((1024, 1024), Image.LANCZOS), "wood", (1.45, 1.10, 0.78))
    keep("drift", stumps, drift_skin.resize((512, 512), Image.LANCZOS), "drift", (0.78, 0.62, 0.45))

    def grow(name, short, places):
        sorts, picture = foliage(src, name)
        # Scanned in daylight and darker than aquarium leaves.
        colour = np.clip(np.asarray(picture, float) * [1.35, 1.45, 1.05, 1.0], 0, 255)
        picture = Image.fromarray(colour.astype(np.uint8), "RGBA")
        picture.save(f"{out}/{short}.png")
        many = Many()
        for k, X, z, height in places:
            many.plant(sorts[k % len(sorts)], X, z, height, rng.uniform(0, 6.3))
        for k, mesh in enumerate(many.meshes):
            keep(f"cut_{short}{k}", mesh, picture)

    grow("fern_02", "fern", [(0, 0.30, 0.50, 0.17), (1, 0.00, 0.30, 0.20), (2, 0.46, 0.85, 0.11), (0, 1.76, 0.45, 0.22),
                             (1, 1.42, 1.00, 0.17), (3, 1.25, 1.30, 0.09), (1, 0.14, 0.90, 0.20), (2, 1.58, 0.15, 0.10)])
    grow("anthurium_botany_01", "anthurium", [(5, 0.17, 0.22, 0.31), (4, 1.64, 0.30, 0.36), (3, 0.54, 1.10, 0.17)])
    grow("calathea_orbifolia_01", "calathea", [(0, 0.03, 0.12, 0.22), (1, 1.47, 0.62, 0.22), (2, 0.39, 0.42, 0.13),
                                               (0, 1.75, 0.05, 0.26), (3, 1.30, 0.50, 0.11)])
    grow("nettle_plant", "nettle", [(0, 0.27, 1.30, 0.50), (1, 0.44, 1.15, 0.36), (2, 1.40, 1.25, 0.44),
                                    (0, 1.57, 1.00, 0.56), (1, 1.73, 1.35, 0.72), (4, 0.03, 1.25, 0.66),
                                    (3, 0.62, 1.55, 0.22), (2, 1.22, 1.55, 0.20)])
    carpet = []
    while len(carpet) < 80:
        z, X = rng.uniform(-0.05, 1.3), rng.uniform(-0.05, 1.83)
        if abs(X - 0.92) < 0.45 and z < 0.45 and rng.random() < 0.85:
            continue  # bare gravel in front of the middle
        carpet.append((int(rng.integers(11)), X, z, rng.uniform(0.030, 0.060)))
    grow("shrub_sorrel_01", "sorrel", carpet)

    leaves = leaf_picture()
    leaves.save(f"{out}/leaves.jpg", quality=92)
    swaying, moss = planting(marks)
    keep("moss", moss, leaves)
    for k, mesh in enumerate(swaying):
        keep(f"plants{k}", mesh, leaves)
    ripples().save(f"{out}/ripples.jpg", quality=92)
    if look:
        preview(meshes, look)


if __name__ == "__main__":
    main(*sys.argv[1:])
