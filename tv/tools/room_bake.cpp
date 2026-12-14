// Works out the light in the Christmas room, for tools/room_pack.py: for each point asked about, what reaches it from
// the lamps (their shadows soft) and, once bounced, from the rest of the room. Rays against every triangle.
//
//   room_bake in.bin out.bin
// in:  int32 triangles, points, lights; per triangle 9 floats of corners, 3 of colour (linear), 1 of how solid (0-1);
//      per point position, normal (3 floats each), 1 float 1 if it is lit from either side; per light position,
//      colour (3 each), its size (radius) and 1 float 1 if it is the fire.
// out: per point 4 floats: the steady light's red, green, blue, and the fire's strength.
#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <thread>
#include <vector>

struct V { float x, y, z; };
static V operator+(V a, V b) { return {a.x + b.x, a.y + b.y, a.z + b.z}; }
static V operator-(V a, V b) { return {a.x - b.x, a.y - b.y, a.z - b.z}; }
static V operator*(V a, float s) { return {a.x * s, a.y * s, a.z * s}; }
static float dot(V a, V b) { return a.x * b.x + a.y * b.y + a.z * b.z; }
static V cross(V a, V b) { return {a.y * b.z - a.z * b.y, a.z * b.x - a.x * b.z, a.x * b.y - a.y * b.x}; }
static V unit(V a) { float l = std::sqrt(dot(a, a)); return l > 0 ? a * (1 / l) : V{0, 1, 0}; }

struct Triangle { V a, e1, e2, colour; float solid; };
struct Point { V at, normal; float both; };
struct Light { V at, colour; float radius, fire; };
struct Node { V low, high; int left, first, count; };

static std::vector<Triangle> triangles;
static std::vector<Node> nodes;

static void build(int node, int first, int count) {
    V low{1e9f, 1e9f, 1e9f}, high{-1e9f, -1e9f, -1e9f};
    for (int i = first; i < first + count; i++) {
        const Triangle &t = triangles[i];
        for (V p : {t.a, t.a + t.e1, t.a + t.e2}) {
            low = {std::min(low.x, p.x), std::min(low.y, p.y), std::min(low.z, p.z)};
            high = {std::max(high.x, p.x), std::max(high.y, p.y), std::max(high.z, p.z)};
        }
    }
    nodes[node] = {low, high, 0, first, count};
    if (count <= 4) return;
    V size = high - low;
    int axis = size.x > size.y ? (size.x > size.z ? 0 : 2) : (size.y > size.z ? 1 : 2);
    auto middle = [axis](const Triangle &t) { V c = t.a * 3 + t.e1 + t.e2; return axis == 0 ? c.x : axis == 1 ? c.y : c.z; };
    int half = count / 2;
    std::nth_element(triangles.begin() + first, triangles.begin() + first + half, triangles.begin() + first + count,
                     [&](const Triangle &a, const Triangle &b) { return middle(a) < middle(b); });
    int left = (int)nodes.size();
    nodes.resize(left + 2);
    nodes[node].left = left;
    nodes[node].count = 0;
    build(left, first, half);
    build(left + 1, first + half, count - half);
}

struct Random {
    uint32_t s;
    float next() { s ^= s << 13; s ^= s >> 17; s ^= s << 5; return (s >> 8) * (1.0f / 16777216.0f); }
};

// The nearest triangle along a ray within [far], or -1; with [any], the first found. Leaves let some rays through.
static int hit(V from, V way, float &far, bool any, Random &random) {
    V inv{1 / way.x, 1 / way.y, 1 / way.z};
    int stack[64], top = 0, found = -1;
    stack[top++] = 0;
    while (top) {
        const Node &n = nodes[stack[--top]];
        float x0 = (n.low.x - from.x) * inv.x, x1 = (n.high.x - from.x) * inv.x;
        float y0 = (n.low.y - from.y) * inv.y, y1 = (n.high.y - from.y) * inv.y;
        float z0 = (n.low.z - from.z) * inv.z, z1 = (n.high.z - from.z) * inv.z;
        float in = std::max({std::min(x0, x1), std::min(y0, y1), std::min(z0, z1), 0.0f});
        float out = std::min({std::max(x0, x1), std::max(y0, y1), std::max(z0, z1), far});
        if (in > out) continue;
        if (n.count == 0) { stack[top++] = n.left; stack[top++] = n.left + 1; continue; }
        for (int i = n.first; i < n.first + n.count; i++) {
            const Triangle &t = triangles[i];
            V p = cross(way, t.e2);
            float det = dot(t.e1, p);
            if (std::fabs(det) < 1e-12f) continue;
            float inverse = 1 / det;
            V s = from - t.a;
            float u = dot(s, p) * inverse;
            if (u < 0 || u > 1) continue;
            V q = cross(s, t.e1);
            float v = dot(way, q) * inverse;
            if (v < 0 || u + v > 1) continue;
            float d = dot(t.e2, q) * inverse;
            if (d <= 0.002f || d >= far) continue;
            if (t.solid < 1 && random.next() > t.solid) continue;
            far = d;
            found = i;
            if (any) return found;
        }
    }
    return found;
}

// What the lamps give a surface at [at] facing [n]: rgb steady, w the fire's strength.
static void lamps(const std::vector<Light> &lights, V at, V n, bool both, int tries, Random &random, float out[4]) {
    for (const Light &l : lights) {
        V d = l.at - at;
        float squared = dot(d, d);
        float facing = dot(n, unit(d));
        if (both) facing = 0.25f + 0.75f * std::fabs(facing);
        if (facing <= 0) continue;
        float power = facing / (squared + l.radius * l.radius + 0.12f);
        float strongest = std::max({l.colour.x, l.colour.y, l.colour.z}) * power;
        if (strongest < 0.0015f) continue;
        int seen = 0;
        for (int k = 0; k < tries; k++) {
            V o{random.next() * 2 - 1, random.next() * 2 - 1, random.next() * 2 - 1};
            V to = l.at + o * l.radius - at;
            float far = std::sqrt(dot(to, to)) - 0.01f;
            if (hit(at, unit(to), far, true, random) < 0) seen++;
        }
        float share = power * seen / tries;
        if (l.fire > 0.5f) out[3] += share * (l.colour.x * 0.5f + l.colour.y * 0.35f + l.colour.z * 0.15f);
        else { out[0] += l.colour.x * share; out[1] += l.colour.y * share; out[2] += l.colour.z * share; }
    }
}

int main(int argc, char **argv) {
    if (argc != 3) return 2;
    FILE *in = std::fopen(argv[1], "rb");
    if (!in) return 2;
    auto read = [in](void *to, size_t bytes) { if (std::fread(to, 1, bytes, in) != bytes) std::exit(3); };
    int32_t count[3];
    read(count, sizeof count);
    triangles.resize(count[0]);
    for (Triangle &t : triangles) {
        float f[13];
        read(f, sizeof f);
        V a{f[0], f[1], f[2]};
        t = {a, V{f[3], f[4], f[5]} - a, V{f[6], f[7], f[8]} - a, {f[9], f[10], f[11]}, f[12]};
    }
    std::vector<Point> points(count[1]);
    read(points.data(), points.size() * sizeof(Point));
    std::vector<Light> lights(count[2]);
    read(lights.data(), lights.size() * sizeof(Light));
    std::fclose(in);
    nodes.reserve(triangles.size() * 2);
    nodes.resize(1);
    build(0, 0, (int)triangles.size());

    std::vector<float> result(points.size() * 4, 0.0f);
    std::atomic<size_t> next{0};
    auto work = [&]() {
        for (size_t start; (start = next.fetch_add(256)) < points.size();) {
            for (size_t i = start; i < std::min(start + 256, points.size()); i++) {
                Random random{(uint32_t)(i * 2654435761u) | 1u};
                const Point &p = points[i];
                V n = unit(p.normal);
                bool both = p.both > 0.5f;
                V at = p.at + n * 0.006f;
                float *out = &result[i * 4];
                lamps(lights, at, n, both, 12, random, out);
                // One bounce, and the dim of corners: what the rays meet sends on the light it has.
                const int rays = 144;
                float got[4] = {0, 0, 0, 0};
                float open = 0;
                for (int k = 0; k < rays; k++) {
                    V side = unit(cross(std::fabs(n.y) < 0.9f ? V{0, 1, 0} : V{1, 0, 0}, n));
                    V other = cross(n, side);
                    float r = std::sqrt((k + random.next()) / rays), a = 6.2831853f * random.next();
                    V way = side * (r * std::cos(a)) + other * (r * std::sin(a)) + n * std::sqrt(std::max(0.0f, 1 - r * r));
                    if (both && (k & 1)) way = way - n * (2 * dot(way, n));
                    float far = 9.0f;
                    int t = hit(at, way, far, false, random);
                    open += t < 0 ? 1.0f : std::min(far / 0.6f, 1.0f);
                    if (t < 0) continue;
                    const Triangle &face = triangles[t];
                    V m = unit(cross(face.e1, face.e2));
                    if (dot(m, way) > 0) m = m * -1;
                    float there[4] = {0, 0, 0, 0};
                    lamps(lights, at + way * far + m * 0.006f, m, false, 1, random, there);
                    got[0] += face.colour.x * there[0];
                    got[1] += face.colour.y * there[1];
                    got[2] += face.colour.z * there[2];
                    got[3] += (face.colour.x * 0.5f + face.colour.y * 0.35f + face.colour.z * 0.15f) * there[3];
                }
                float ambient = open / rays;
                for (int c = 0; c < 4; c++) out[c] += got[c] / rays * 1.6f;
                out[0] += 0.017f * ambient;
                out[1] += 0.012f * ambient;
                out[2] += 0.016f * ambient;
            }
        }
    };
    std::vector<std::thread> threads;
    for (unsigned k = 0; k < std::max(1u, std::thread::hardware_concurrency()); k++) threads.emplace_back(work);
    for (auto &t : threads) t.join();
    FILE *out = std::fopen(argv[2], "wb");
    if (!out) return 2;
    std::fwrite(result.data(), sizeof(float), result.size(), out);
    std::fclose(out);
    return 0;
}
