#!/usr/bin/env python3
# Packs the engine's fish: python3 tools/model_pack.py <the pack's models folder> app/src/main/assets/aqua
# Needs Pillow and numpy.
#
# The models are from Polyy.AI's "3D Fish Pack", low-poly version (CC0, https://polyyai.itch.io/3d-fish-pack). Each GLB
# becomes <name>.bsm and <name>.jpg (its colours, 512 pixels), so the app needs no model file reader (viz/engine/Model.kt):
#   "BSM1", vertex count, index count (int32)
#   per vertex: position, normal (3 floats each), texture coordinate (2 floats)
#   per index: uint16
# A packed fish is 1 long, along x with its head at +x, y up, centred.
import io
import json
import struct
import sys

import numpy as np
from PIL import Image

# name: the model's file, and how many quarter turns about y bring its head to +x.
FISH = {
    "angelfish": ("24_freshwater_angelfish", 0),
    "betta": ("07_betta", 1),
    "goldfish": ("08_fancy_goldfish", 1),
    "koi": ("06_koi", 1),
    "arowana": ("25_silver_arowana", 1),
}
TEXTURE = 512

COMPONENTS = {5121: np.uint8, 5123: np.uint16, 5125: np.uint32, 5126: np.float32}
WIDTH = {"SCALAR": 1, "VEC2": 2, "VEC3": 3}


def read(path):
    """The one mesh of a GLB: positions, normals, texture coordinates, triangles, and its colour picture."""
    data = open(path, "rb").read()
    length = struct.unpack_from("<I", data, 12)[0]
    doc = json.loads(data[20:20 + length])
    blob = data[20 + length + 8:]

    def view(i):
        v = doc["bufferViews"][i]
        start = v.get("byteOffset", 0)
        return blob[start:start + v["byteLength"]], v.get("byteStride")

    def array(i):
        a = doc["accessors"][i]
        raw, stride = view(a["bufferView"])
        kind, n = COMPONENTS[a["componentType"]], WIDTH[a["type"]]
        step = stride or kind().itemsize * n
        start = a.get("byteOffset", 0)
        rows = [np.frombuffer(raw, kind, n, start + k * step) for k in range(a["count"])]
        return np.stack(rows)

    primitive = doc["meshes"][0]["primitives"][0]
    attributes = primitive["attributes"]
    colour = doc["materials"][primitive["material"]]["pbrMetallicRoughness"]["baseColorTexture"]["index"]
    picture = Image.open(io.BytesIO(view(doc["images"][doc["textures"][colour]["source"]]["bufferView"])[0]))
    return (array(attributes["POSITION"]).astype(np.float32), array(attributes["NORMAL"]).astype(np.float32),
            array(attributes["TEXCOORD_0"]).astype(np.float32), array(primitive["indices"]).ravel().astype(np.int64),
            picture.convert("RGB"))


def pack(path, turns):
    position, normal, uv, index, picture = read(path)
    # Only the vertices some triangle uses.
    used, index = np.unique(index, return_inverse=True)
    position, normal, uv = position[used], normal[used], uv[used]
    for _ in range(turns):
        position = np.stack([position[:, 2], position[:, 1], -position[:, 0]], 1)
        normal = np.stack([normal[:, 2], normal[:, 1], -normal[:, 0]], 1)
    low, high = position.min(0), position.max(0)
    position = (position - (low + high) / 2) / (high[0] - low[0])
    assert len(position) < 65536
    head = b"BSM1" + struct.pack("<ii", len(position), len(index))
    vertices = np.hstack([position, normal, uv]).astype("<f4").tobytes()
    return head + vertices + index.astype("<u2").tobytes(), picture.resize((TEXTURE, TEXTURE), Image.LANCZOS), position, index


def main(src, out):
    for name, (file, turns) in FISH.items():
        mesh, picture, position, index = pack(f"{src}/{file}.glb", turns)
        with open(f"{out}/{name}.bsm", "wb") as f:
            f.write(mesh)
        picture.save(f"{out}/{name}.jpg", quality=92)
        size = position.max(0) - position.min(0)
        print(f"{name}: {len(position)} vertices, {len(index) // 3} triangles, height {size[1]:.2f}, width {size[2]:.2f}")


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2])
