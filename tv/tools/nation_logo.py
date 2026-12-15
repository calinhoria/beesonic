"""The Bee Nation emblem as HLSL, traced from its picture, so that a MilkDrop preset needs no texture file.

The white shapes' outlines are followed (marching squares), thinned to straight edges, and written as one `logo`
function: for a point inside a shape's box it finds the nearest edge and whether the point is inside (even-odd, so
the holes in letters stay holes). Round dots are written as circles. Coordinates are the picture's own, 1024 across.

Needs Pillow.
"""
import math

from PIL import Image

SIZE = 1024


def contours(path):
    """The closed outlines of what is white, as lists of (x, y), found between pixel centres."""
    image = Image.open(path).convert("RGBA")
    assert image.size == (SIZE, SIZE)
    on_black = Image.alpha_composite(Image.new("RGBA", image.size, (0, 0, 0, 255)), image).convert("L")
    px = on_black.load()

    def value(x, y):
        return px[x, y] if 0 <= x < SIZE and 0 <= y < SIZE else 0

    def cross(a, b):
        va, vb = value(*a), value(*b)
        t = (127.5 - va) / (vb - va)
        return a[0] + (b[0] - a[0]) * t + 0.5, a[1] + (b[1] - a[1]) * t + 0.5

    links = {}
    for y in range(-1, SIZE):
        for x in range(-1, SIZE):
            corners = [(x, y), (x + 1, y), (x + 1, y + 1), (x, y + 1)]
            inside = [value(*c) > 127.5 for c in corners]
            if all(inside) or not any(inside):
                continue
            # The cell's sides the outline crosses, each named by its two corners.
            sides = [tuple(sorted((corners[i], corners[(i + 1) % 4]))) for i in range(4) if inside[i] != inside[(i + 1) % 4]]
            for i in range(0, len(sides), 2):
                a, b = sides[i], sides[i + 1]
                links.setdefault(a, []).append(b)
                links.setdefault(b, []).append(a)

    out, seen = [], set()
    for start in links:
        if start in seen:
            continue
        loop, last, here = [], None, start
        while here not in seen:
            seen.add(here)
            loop.append(cross(*here))
            following = [n for n in links[here] if n != last]
            last, here = here, following[0]
        out.append(loop)
    return out


def thin(points, tolerance):
    """Ramer-Douglas-Peucker on an open line."""
    (ax, ay), (bx, by) = points[0], points[-1]
    length = math.hypot(bx - ax, by - ay) or 1e-9
    far, at = 0, 0
    for i in range(1, len(points) - 1):
        d = abs((bx - ax) * (points[i][1] - ay) - (by - ay) * (points[i][0] - ax)) / length
        if d > far:
            far, at = d, i
    if far <= tolerance:
        return [points[0], points[-1]]
    return thin(points[:at + 1], tolerance)[:-1] + thin(points[at:], tolerance)


def thin_loop(loop, tolerance):
    half = max(range(len(loop)), key=lambda i: math.dist(loop[0], loop[i]))
    return thin(loop[:half + 1], tolerance)[:-1] + thin(loop[half:] + loop[:1], tolerance)[:-1]


def within(point, loop):
    x, y = point
    odd = False
    for (ax, ay), (bx, by) in zip(loop, loop[1:] + loop[:1]):
        if (ay > y) != (by > y) and x < ax + (bx - ax) * (y - ay) / (by - ay):
            odd = not odd
    return odd


def area(loop):
    return abs(sum(a[0] * b[1] - b[0] * a[1] for a, b in zip(loop, loop[1:] + loop[:1]))) / 2


def circle(loop):
    """(x, y, radius) if the outline is a round dot."""
    xs, ys = [p[0] for p in loop], [p[1] for p in loop]
    x, y = (min(xs) + max(xs)) / 2, (min(ys) + max(ys)) / 2
    radius = math.sqrt(area(loop) / math.pi)
    round_ = radius < 40 and all(abs(math.dist((x, y), p) - radius) < 1.6 for p in loop)
    return (x, y, radius) if round_ else None


def hlsl(path, tolerance=1.6):
    """The `E` and `logo` functions, and how many edges they hold."""
    loops = sorted((c for c in contours(path) if area(c) > 12), key=area, reverse=True)
    groups = []   # each an outer outline with everything inside it
    for loop in loops:
        home = next((g for g in groups if within(loop[0], g[0])), None)
        if home:
            home.append(loop)
        else:
            groups.append([loop])

    lines = """// One edge of an outline: s.x the squared distance to the nearest so far, s.y turning over at each edge to the right.
float2 E(float2 p, float2 s, float ax, float ay, float bx, float by) {
  float2 v = p - float2(ax, ay);
  float2 e = float2(bx - ax, by - ay);
  float2 n = v - e*saturate(dot(v, e)/max(dot(e, e), 1));
  s.x = min(s.x, dot(n, n));
  if (step(p.y, ay) != step(p.y, by) && (v.x*e.y - e.x*v.y)*e.y < 0) s.y = -s.y;
  return s;
}
// Four edges at once, through five points: MilkDrop reads only so long a shader.
float2 F(float2 p, float2 s, float ax, float ay, float bx, float by, float cx, float cy, float dx, float dy, float fx, float fy) {
  s = E(p, s, ax, ay, bx, by);
  s = E(p, s, bx, by, cx, cy);
  s = E(p, s, cx, cy, dx, dy);
  return E(p, s, dx, dy, fx, fy);
}
// How white the emblem is at p (its picture's own 1024 by 1024), with sharp screen pixels to one of those.
float logo(float2 p, float sharp) {
  float c = 0;
  float2 s;""".split("\n")
    edges = 0
    for group in groups:
        dot = circle(group[0]) if len(group) == 1 else None
        if dot:
            lines.append("  c = max(c, saturate(0.5 + (%.1f - length(p - float2(%.1f, %.1f)))*sharp));" % (dot[2], dot[0], dot[1]))
            continue
        shapes = [[(round(x), round(y)) for x, y in thin_loop(loop, tolerance)] for loop in group]
        xs, ys = [p[0] for p in shapes[0]], [p[1] for p in shapes[0]]
        lines.append("  if (p.x > %d && p.x < %d && p.y > %d && p.y < %d) {" % (min(xs) - 4, max(xs) + 4, min(ys) - 4, max(ys) + 4))
        lines.append("    s = float2(1000000, 1);")
        calls = []
        for shape in shapes:
            closed = shape + shape[:1]
            edges += len(shape)
            for i in range(0, len(shape), 4):
                five = closed[i:i + 5]
                five += five[-1:] * (5 - len(five))      # a short last piece stays on its last point
                calls.append("s=F(p,s,%s);" % ",".join("%d,%d" % point for point in five))
        lines += ["".join(calls[i:i + 2]) for i in range(0, len(calls), 2)]
        lines.append("    c = max(c, saturate(0.5 - sqrt(s.x)*s.y*sharp));")
        lines.append("  }")
    lines += ["  return c;", "}"]
    return "\n".join(lines), edges
