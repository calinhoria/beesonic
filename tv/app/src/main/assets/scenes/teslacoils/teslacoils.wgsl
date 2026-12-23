// Two rows of Tesla coils in a wet hall. Every gap between two coils has its own part of the sound: the louder it is, the
// higher the arc. A strong beat throws a bolt across the aisle. The coils are solids met by rays, the arcs are paths in
// space drawn as light, and the floor traces the coils again. The camera walks down the aisle, which has no end.
const PI = 3.14159265;
const SEEN = 12;             // coils in a row that are drawn; the row repeats after them
const GAP = 2.75;            // between two coils
const AISLE = 3.05;          // from the middle to a row
const ARCS = 26u;            // 12 on each side and 2 across
const LIMBS = 9u;            // an arc and its branches
const PARTS = 40u;
const TOP = 3.62;
struct Camera { at: vec3f, zoom: f32, right: vec3f, near: f32, up: vec3f, front: vec3f }
struct Arc { a: vec3f, power: f32, b: vec3f, height: f32, top: vec3f, loud: f32, color: vec3f, seed: f32 }
struct Mood { bass: f32, slow: f32, pulse: f32, beats: f32, since: f32, mid: f32, high: f32, all: f32, left: f32, right: f32, turn: f32, spare: f32 }
fn ease(now: f32, want: f32, up: f32, down: f32, dt: f32) -> f32 { return now + (want - now) * (1. - exp(-dt * select(down, up, want > now))); }
fn hear(was: Mood, dt: f32) -> Mood {
    var m = was;
    var low = 0.; for (var i = 0u; i < 6u; i++) { low += spectrum(i) / 6.; }
    var mid = 0.; for (var i = 9u; i < 34u; i++) { mid += spectrum(i) / 25.; }
    var high = 0.; for (var i = 34u; i < 60u; i++) { high += spectrum(i) / 26.; }
    m.since += dt;
    if (low > m.slow * 1.22 + .05 && low > m.bass + .02 && m.since > .26) { m.pulse = 1.; m.beats += 1.; m.since = 0.; }
    m.pulse *= exp(-dt * 5.5);
    m.slow = ease(m.slow, low, 2.2, 2.2, dt);
    m.bass = ease(m.bass, low, 26., 5., dt);
    m.mid = ease(m.mid, mid, 24., 5., dt);
    m.high = ease(m.high, high, 30., 6., dt);
    m.all = ease(m.all, (low + mid + high) / 3., 1.5, 1.5, dt);
    return m;
}
/// How loud part f of the sound is, 0 the deepest and 1 the highest.
fn part_of(f: f32) -> f32 {
    let at = clamp(f, 0., 1.) * 58.; let i = u32(at);
    return pow(clamp(mix(spectrum(i), spectrum(i + 1u), fract(at)) * (1. + 1.7 * f), 0., 1.), 1.4);
}

@group(1) @binding(0) var<storage, read_write> mood: Mood;
@group(1) @binding(1) var<storage, read> mood_read: Mood;
@group(1) @binding(2) var<storage, read_write> eye: Camera;
@group(1) @binding(3) var<storage, read> eye_read: Camera;
@group(1) @binding(4) var<storage, read_write> arcs: array<Arc, 26>;
@group(1) @binding(5) var<storage, read> arcs_read: array<Arc, 26>;
@group(1) @binding(6) var<storage, read_write> points: array<vec4f, 9594>;
@group(1) @binding(7) var<storage, read> points_read: array<vec4f, 9594>;
@group(1) @binding(8) var lines: texture_2d<f32>;
@group(1) @binding(9) var below: texture_2d<f32>;
@group(1) @binding(10) var halo: texture_2d<f32>;
@group(1) @binding(11) var solid: texture_2d<f32>;
@group(1) @binding(12) var haze_lit: texture_2d<f32>;
@group(1) @binding(13) var linear: sampler;
@group(1) @binding(14) var tiled: sampler;
@group(1) @binding(15) var haze: texture_3d<f32>;
@group(1) @binding(16) var haze_next: texture_storage_3d<rgba16float, write>;
@group(1) @binding(17) var picture: texture_2d<f32>;
@group(1) @binding(18) var glow1: texture_2d<f32>;
@group(1) @binding(19) var glow2: texture_2d<f32>;
@group(1) @binding(20) var glow3: texture_2d<f32>;
@group(1) @binding(21) var glow4: texture_2d<f32>;
@group(1) @binding(22) var glow5: texture_2d<f32>;
@group(1) @binding(23) var glow6: texture_2d<f32>;

// --- chance ---
fn pcg(v: u32) -> u32 {
    let s = v * 747796405u + 2891336453u;
    let w = ((s >> ((s >> 28u) + 4u)) ^ s) * 277803737u;
    return (w >> 22u) ^ w;
}
fn hash(a: i32, b: i32) -> f32 { return f32(pcg(u32(a + 9000) + pcg(u32(b + 9000)))) / 4294967296.; }
fn noise2(p: vec2f) -> f32 {
    let f = fract(p); let i = vec2i(floor(p)); let u = f * f * (3. - 2. * f);
    return mix(mix(hash(i.x, i.y), hash(i.x + 1, i.y), u.x), mix(hash(i.x, i.y + 1), hash(i.x + 1, i.y + 1), u.x), u.y);
}


// --- noise in space, made once: a value, and a flow that neither gathers nor spreads ---
fn corner(c: vec3i, every: i32, which: u32, f: vec3f) -> f32 {
    let q = (c % every + every) % every;
    let h = pcg(u32(q.x) + pcg(u32(q.y) + pcg(u32(q.z) + which * 977u)));
    let g = vec3f(f32(h & 1023u), f32((h >> 10u) & 1023u), f32((h >> 20u) & 1023u)) / 511.5 - 1.;
    return dot(normalize(g + 1e-4), f);
}
fn gradient_noise(p: vec3f, every: i32, which: u32) -> f32 {
    let i = vec3i(floor(p)); let f = p - floor(p);
    let u = f * f * f * (f * (f * 6. - 15.) + 10.);
    let o = vec2i(0, 1); let z = vec2f(0., 1.);
    return mix(
        mix(mix(corner(i, every, which, f), corner(i + o.yxx, every, which, f - z.yxx), u.x),
            mix(corner(i + o.xyx, every, which, f - z.xyx), corner(i + o.yyx, every, which, f - z.yyx), u.x), u.y),
        mix(mix(corner(i + o.xxy, every, which, f - z.xxy), corner(i + o.yxy, every, which, f - z.yxy), u.x),
            mix(corner(i + o.xyy, every, which, f - z.xyy), corner(i + o.yyy, every, which, f - z.yyy), u.x), u.y), u.z);
}
fn cloudy(p: vec3f, which: u32) -> f32 {
    return gradient_noise(p * 4., 4, which) + .5 * gradient_noise(p * 8., 8, which + 1u) + .25 * gradient_noise(p * 16., 16, which + 2u);
}
@compute @workgroup_size(4, 4, 4) fn make_haze(@builtin(global_invocation_id) id: vec3u) {
    let p = (vec3f(id) + .5) / 64.;
    let e = vec2f(1. / 64., 0.);
    let dx = vec3f(0., cloudy(p + e.xyy, 20u) - cloudy(p - e.xyy, 20u), cloudy(p + e.xyy, 30u) - cloudy(p - e.xyy, 30u));
    let dy = vec3f(cloudy(p + e.yxy, 10u) - cloudy(p - e.yxy, 10u), 0., cloudy(p + e.yxy, 30u) - cloudy(p - e.yxy, 30u));
    let dz = vec3f(cloudy(p + e.yyx, 10u) - cloudy(p - e.yyx, 10u), cloudy(p + e.yyx, 20u) - cloudy(p - e.yyx, 20u), 0.);
    let flow = vec3f(dy.z - dz.y, dz.x - dx.z, dx.y - dy.x) / (2. * e.x) * .12;
    textureStore(haze_next, id, vec4f(cloudy(p, 0u), flow));
}

fn flow(p: vec3f) -> vec4f { return textureSampleLevel(haze, tiled, p, 0.); }
fn colors(f: f32) -> vec3f {
    var a = array<vec3f, 4>(vec3f(.42, .13, 1.), vec3f(.12, .25, 1.), vec3f(.75, .10, 1.), vec3f(.08, .45, 1.));
    let t = frame.time / 24. + f; let i = u32(t); return mix(a[i % 4u], a[(i + 1u) % 4u], smoothstep(.6, 1., fract(t)));
}
fn camera() -> Camera {
    let t = frame.time;
    var c: Camera;
    let high = .5 - .5 * cos(t * .071); let close = .5 - .5 * cos(t * .113 + .6);
    c.at = vec3f(1.15 * sin(t * .083), mix(1.35, 3.3, high * high), (t * .62) % (f32(SEEN) * GAP));
    c.front = normalize(vec3f(.24 * sin(t * .061 + .4), mix(.13, -.02, high), 1.));
    let lean = .05 * sin(t * .097);
    c.right = normalize(cross(vec3f(sin(lean), cos(lean), 0.), c.front)); c.up = cross(c.front, c.right);
    c.zoom = mix(1.12, 1.55, close * close);
    return c;
}
fn wrapped(i: i32) -> i32 { return ((i % SEEN) + SEEN) % SEEN; }
@compute @workgroup_size(1) fn listen() {
    let dt = clamp(frame.motion.x, 0., .05);
    let m = hear(mood, dt); mood = m; let c = camera(); eye = c;
    let first = i32(floor(c.at.z / GAP - .3));
    for (var side = 0; side < 2; side++) { for (var n = 0; n < SEEN; n++) {
        let i = first + n; let id = wrapped(i); let slot = side * SEEN + id; let x = AISLE * (f32(side) * 2. - 1.);
        var a = arcs[slot];
        let f = fract(f32(id) * .618034 + f32(side) * .31);
        a.loud = ease(a.loud, part_of(f), 60., 7., dt);
        let k = smoothstep(.015, .16, a.loud);
        a.height = .30 + 2.7 * a.loud; a.seed = floor(frame.time * 13. + f32(slot) * .37) + f32(slot) * 97.;
        a.power = k * (.45 + 1.5 * a.loud) * (.82 + .3 * hash(i32(a.seed), 3)) + .05 * step(.72, hash(i32(a.seed), 5));
        a.a = vec3f(x, TOP, f32(i) * GAP + .62); a.b = vec3f(x, TOP, f32(i + 1) * GAP - .62);
        a.top = (a.a + a.b) * .5 + vec3f(-x * .06, a.height, 0.); a.color = colors(f32(id % 3) * .33);
        arcs[slot] = a;
    } }
    for (var k = 0; k < 2; k++) {
        var a = arcs[24 + k];
        let i = first + 2 + i32(hash(i32(m.beats), 40 + k) * 3.); let j = i + i32(hash(i32(m.beats), 50 + k) * 2.99) - 1;
        let on = select(0., 1., m.beats > 0. && (k == 0 || hash(i32(m.beats), 60) > .6));
        a.power = on * 3.0 * exp(-m.since * 8.) * smoothstep(0., .012, m.since); if (a.power < .02) { a.power = 0.; }
        a.a = vec3f(-AISLE + .55, TOP, f32(i) * GAP); a.b = vec3f(AISLE - .55, TOP, f32(j) * GAP); a.height = 1.1 + 1.1 * hash(i32(m.beats), 70 + k);
        a.top = (a.a + a.b) * .5 + vec3f(0., a.height, 0.); a.color = colors(.5); a.seed = m.beats * 31. + f32(k) * 7. + floor(m.since * 14.); a.loud = 1.;
        arcs[24 + k] = a;
    }
}
fn chance3(i: i32, j: i32) -> vec3f { return vec3f(hash(i, j), hash(i + 5077, j), hash(i, j + 7919)) * 2. - 1.; }
fn zig(x: f32, seed: i32) -> vec3f { let i = i32(floor(x)); return mix(chance3(i, seed), chance3(i + 1, seed), fract(x)); }
/// Point s of an arc: a bow with corners of every size. The big ones move slowly, the small ones jump.
fn bow(k: u32, s: f32) -> vec3f {
    let a = arcs[k]; let id = i32(k) * 131; let seed = i32(a.seed); let slow = i32(floor(f32(seed) / 4.));
    let long = length(a.b - a.a);
    var p = mix(a.a, a.b, s) + (a.top - (a.a + a.b) * .5) * 4. * s * (1. - s);
    let free = min(min(s, 1. - s) * 6., 1.) * (.30 + .55 * min(a.height, 2.) * .5) * long / 1.5;
    p += (zig(s * 3.3 + f32(id), slow) * .30 + zig(s * 8., slow + 11) * .17 + zig(s * 19., seed + 23) * .095 + zig(s * 40., seed + 31) * .045) * free * vec3f(.75, .9, .7);
    return p;
}
@compute @workgroup_size(8, 8) fn trace(@builtin(global_invocation_id) id: vec3u) {
    let path = id.x; if (path >= ARCS * LIMBS || id.y > PARTS) { return; }
    let k = path / LIMBS; let limb = path % LIMBS; let a = arcs[k]; let s = f32(id.y) / f32(PARTS);
    var p: vec3f; var power = 0.;
    if (a.power > .004) {
        if (limb == 0u) { p = bow(k, s); power = 1.; }
        else {
            let seed = i32(a.seed); let slow = i32(floor(f32(seed) / 3.)) + i32(limb) * 1013;
            let at = .12 + .76 * hash(slow, 1); let root = bow(k, at);
            var out = chance3(slow, 2) * vec3f(1., .8, .9) + vec3f(0., .35, 0.) + normalize(root - mix(a.a, a.b, .5)) * .9;
            let size = (.30 + .95 * hash(slow, 4)) * (.40 + .62 * min(a.height, 2.4));
            p = root + normalize(out) * size * s + (zig(s * 5., slow + 5) * .20 + zig(s * 13., seed + i32(limb) * 77) * .10 + zig(s * 30., seed + i32(limb) * 99) * .035) * size * min(s * 4., 1.);
            power = .55 * (1. - s) * smoothstep(.05, .5, a.loud) * step(hash(slow, 6), .55 + a.loud);
        }
    }
    points[path * (PARTS + 1u) + id.y] = vec4f(p, power * a.power);
}

// --- lines of light ---
struct Piece { @builtin(position) pos: vec4f, @location(0) @interpolate(flat) ends: vec4f, @location(1) @interpolate(flat) light: vec3f, @location(2) @interpolate(flat) size: f32, @location(3) @interpolate(flat) far: f32 }
fn gone() -> Piece { return Piece(vec4f(2., 2., 0., 1.), vec4f(0.), vec3f(0.), 1., 0.); }
/// A box round the piece from a to b, in pixels of the target; size is the width of its light.
fn piece(v: u32, a: vec2f, b: vec2f, size: f32, light: vec3f, whole: vec2f) -> Piece {
    let long = length(b - a); var way = vec2f(1., 0.); if (long > 1e-4) { way = (b - a) / long; }
    let x = select(-1., 1., v == 1u || v == 3u || v == 4u); let y = select(-1., 1., v == 2u || v == 3u || v == 5u);
    let p = (a + b) * .5 + way * x * (long * .5 + size * 2.7) + vec2f(-way.y, way.x) * y * size * 2.7;
    return Piece(vec4f(p / whole * vec2f(2., -2.) + vec2f(-1., 1.), 0., 1.), vec4f(a, b), light, size, 0.);
}
fn erf(x: f32) -> f32 { return sign(x) * sqrt(max(1. - exp(-x * x * (1.2732 + .14 * x * x) / (1. + .14 * x * x)), 0.)); }
/// A soft dot drawn along the whole piece: pieces that follow each other add up to one line without joints.
fn lit(o: Piece) -> f32 {
    let q = o.pos.xy - o.ends.xy; let along_ = o.ends.zw - o.ends.xy; let long = length(along_);
    let k = .70711 / o.size;
    if (long < .01) { return 0.; }
    let way = along_ / long; let t = dot(q, way); let d = dot(q, vec2f(-way.y, way.x)) * k;
    return max(exp(-d * d) - .0263, 0.) * .5 * (erf(t * k) - erf((t - long) * k));
}
fn project(p: vec3f) -> vec3f {
    let c = eye_read; let v = p - c.at; let z = dot(v, c.front);
    return vec3f(vec2f(dot(v, c.right) * frame.size.y / frame.size.x, dot(v, c.up)) * c.zoom / z, z);
}
fn stretch(v: u32, a: vec3f, b: vec3f, wide: f32, least: f32, light: vec3f, whole: vec2f) -> Piece {
    let pa = project(a); let pb = project(b); if (min(pa.z, pb.z) < .15) { return gone(); }
    let per = eye_read.zoom * whole.y * .5 / pa.z; let core = wide * per; let size = max(core, least);
    var o = piece(v, (pa.xy * vec2f(.5, -.5) + .5) * whole, (pb.xy * vec2f(.5, -.5) + .5) * whole, size, light * min(core / size, 1.), whole);
    o.far = length(a - eye_read.at); return o;
}
fn arc_piece(v: u32, i: u32, step_: u32, part: f32, wide: f32, under: bool) -> Piece {
    let each = PARTS / step_; let path = i / each; let n = (i % each) * step_; let base = path * (PARTS + 1u);
    if (path >= ARCS * LIMBS) { return gone(); }
    var a = points_read[base + n]; var b = points_read[base + n + step_]; let power = (a.w + b.w) * .5; if (power < .004) { return gone(); }
    if (under) { a.y = -a.y; b.y = -b.y; }
    let k = path / LIMBS; let arc = arcs_read[k]; let main = path % LIMBS == 0u; let far = length(a.xyz - eye_read.at);
    let air = exp(-far * .035); let whole = floor(frame.size * part);
    let size = select(.009, .017, main) * (.7 + .5 * min(arc.power, 2.)) * select(1., 1.8, k >= 24u);
    if (wide > 0.) { return stretch(v, a.xyz, b.xyz, wide, .7, arc.color * power * .34 * air, whole); }
    return stretch(v, a.xyz, b.xyz, size, .60, (arc.color * 1.6 + select(vec3f(.12), vec3f(.95, .85, 1.1), main)) * power * 1.9 * air, whole);
}
@vertex fn arc_vertex(@builtin(vertex_index) v: u32, @builtin(instance_index) i: u32) -> Piece { return arc_piece(v, i, 1u, 1., 0., false); }
@vertex fn halo_vertex(@builtin(vertex_index) v: u32, @builtin(instance_index) i: u32) -> Piece { return arc_piece(v, i, 2u, .25, .085, false); }
@vertex fn below_vertex(@builtin(vertex_index) v: u32, @builtin(instance_index) i: u32) -> Piece { return arc_piece(v, i, 1u, .5, 0., true); }
/// Embers that fall from the rings and jump on the floor.
fn ember(v: u32, i: u32, part: f32, under: bool) -> Piece {
    let k = i / 26u; let n = i32(i % 26u); let arc = arcs_read[k]; let id = i32(k) * 71 + n;
    let life = 1.5 + .5 * hash(id, 1); let clock = frame.time / life + hash(id, 2); let age = fract(clock) * life; let turn = i32(floor(clock)) % 5000;
    let h = chance3(id, turn); if (hash(id, turn + 9) > arc.loud * 2.4 + .02) { return gone(); }
    let x = arc.a.x; let end = select(arc.a, arc.b, n % 2 == 0);
    let start = vec3f(x - sign(x) * (.55 + .4 * hash(id, turn + 3)) , TOP - .25, end.z + h.z * .35);
    let push = vec3f(h.x * .28, .3 + .5 * h.y, h.z * .28); let g = 5.2;
    var p = array<vec3f, 2>();
    for (var e = 0; e < 2; e++) {
        let t = max(age - f32(e) * .028, 0.);
        let land = (push.y + sqrt(push.y * push.y + 2. * g * start.y)) / g;
        var q = start + push * t - vec3f(0., .5 * g * t * t, 0.);
        if (t > land) { let u = t - land; let w = 1.3 + h.y; q = vec3f(start.x + push.x * land + h.z * u * 1.5, max(w * u - .5 * g * u * u, .01), start.z + push.z * land + h.x * u * 1.5); }
        p[e] = q; if (under) { p[e].y = -q.y; }
    }
    let far = length(p[0] - eye_read.at);
    return stretch(v, p[1], p[0], .0065, .55, vec3f(1., .42, .10) * 5. * (1. - age / life) * exp(-far * .05), floor(frame.size * part));
}
@vertex fn ember_vertex(@builtin(vertex_index) v: u32, @builtin(instance_index) i: u32) -> Piece { return ember(v, i, 1., false); }
@vertex fn ember_below(@builtin(vertex_index) v: u32, @builtin(instance_index) i: u32) -> Piece { return ember(v, i, .5, true); }
@fragment fn line_light(o: Piece) -> @location(0) vec4f {
    let d = textureLoad(solid, vec2i(o.pos.xy), 0).a; if (o.far > d + .25) { discard; }
    return vec4f(o.light * lit(o), 1.);
}
@fragment fn soft_light(o: Piece) -> @location(0) vec4f { return vec4f(o.light * lit(o), 1.); }

// --- a coil ---
fn slab(p: vec3f, r: f32, half_: f32, round: f32) -> f32 { let d = vec2f(length(p.xz) - r, abs(p.y) - half_) + round; return min(max(d.x, d.y), 0.) + length(max(d, vec2f(0.))) - round; }
fn stick(p: vec3f, a: vec3f, b: vec3f, r: f32) -> f32 { let q = p - a; let d = b - a; return length(q - d * clamp(dot(q, d) / dot(d, d), 0., 1.)) - r; }
/// Distance to the coil and its material: 1 steel, 2 copper, 3 dark iron, 4 cage.
fn coil(p: vec3f) -> vec2f {
    let r = length(p.xz);
    var d = vec2f(length(vec2f(r - .66, (p.y - TOP + .28) * 1.12)) - .285, 1.);
    d.x = min(d.x, slab(p - vec3f(0., TOP - .30, 0.), .62, .10, .04));
    d.x = min(d.x, min(slab(p - vec3f(0., 3.02, 0.), .50, .035, .012), slab(p - vec3f(0., 1.30, 0.), .56, .055, .015)));
    let wind = max(r - .440, abs(p.y - 2.16) - .86); if (wind < d.x) { d = vec2f(wind, 2.); }
    let a = abs(p.xz); let q = vec3f(a.x, p.y, a.y);
    let box = q - vec3f(0., .09, 0.) - vec3f(.88, .07, .88);
    var iron = length(max(box, vec3f(0.))) + min(max(box.x, max(box.y, box.z)), 0.) - .015;
    iron = min(iron, slab(p - vec3f(0., .22, 0.), .70, .07, .015));
    iron = min(iron, slab(p - vec3f(0., 1.17, 0.), .72, .06, .015));
    iron = min(iron, stick(q, vec3f(.82, .14, .82), vec3f(.47, 1.17, .47), .045));
    iron = min(iron, length(q - vec3f(.76, .18, .30)) - .05);
    if (iron < d.x) { d = vec2f(iron, 3.); }
    let cage = max(r - .56, abs(p.y - .7) - .45); if (cage < d.x) { d = vec2f(cage, 4.); }
    return d;
}
struct Hit { far: f32, kind: f32, p: vec3f, id: i32, side: f32 }
/// Only one row can be met by a ray that starts between them; its coils are tried from near to far.
fn meet(at: vec3f, dir: vec3f, steps: i32) -> Hit {
    var h = Hit(1e3, 0., vec3f(0.), 0, sign(dir.x));
    let first = i32(floor(eye_read.at.z / GAP - .3)); let flat_ = dot(dir.xz, dir.xz);
    for (var n = 0; n <= SEEN; n++) {
        let mid = vec3f(h.side * AISLE, 0., f32(first + n) * GAP); let o = at - mid;
        // A drum round the whole coil.
        let b = dot(o.xz, dir.xz); let c = dot(o.xz, o.xz) - 1.27; let e = b * b - flat_ * c; if (e < 0.) { continue; }
        let q = sqrt(e); var t0 = max((-b - q) / flat_, 0.); var t1 = (-b + q) / flat_;
        let y0 = (0. - o.y) / dir.y; let y1 = (3.75 - o.y) / dir.y; t0 = max(t0, min(y0, y1)); t1 = min(t1, max(y0, y1));
        var t = t0;
        for (var i = 0; i < steps && t < t1; i++) {
            let p = o + dir * t; let d = coil(p);
            if (d.x < .0006 * (1. + t)) { h.far = t; h.kind = d.y; h.p = p; h.id = first + n; return h; }
            t += d.x * .94;
        }
    }
    return h;
}
/// How near a ray passes a line, as an angle.
fn aside(o: vec3f, d: vec3f, a: vec3f, b: vec3f) -> f32 {
    let u = b - a; let w = o - a; let ud = dot(u, d); let uu = dot(u, u);
    let s = clamp((dot(w, u) - dot(w, d) * ud) / max(uu - ud * ud, 1e-4), 0., 1.);
    let q = a + u * s - o; let t = dot(q, d); if (t < .02) { return 9.; }
    return length(q - d * t) / t;
}
fn shade(h: Hit, dir: vec3f, m: Mood) -> vec3f {
    let e = vec2f(.0018, 0.); let p = h.p; let world = p + vec3f(h.side * AISLE, 0., f32(h.id) * GAP);
    var n = normalize(vec3f(coil(p + e.xyy).x - coil(p - e.xyy).x, coil(p + e.yxy).x - coil(p - e.yxy).x, coil(p + e.yyx).x - coil(p - e.yyx).x));
    let far = h.far; let pixel = far * 2. / (eye_read.zoom * frame.size.y);
    var turn_ = 0.; var groove = 1.;
    if (h.kind == 2. && abs(n.y) < .5) { // wound wire
        let x = p.y * 2. * PI * 27.; let clear_ = 1. - smoothstep(.25, 1.2, pixel * 27. * 2.);
        turn_ = cos(x) * .75 * clear_; n = normalize(n + vec3f(0., turn_, 0.)); groove = mix(.62, .30 + .70 * smoothstep(-1., .3, sin(x)), clear_);
    }
    let r = reflect(dir, n); let slot = select(0, SEEN, h.side > 0.);
    var soft = vec3f(0.); var sharp = vec3f(0.);
    for (var k = 0; k < 5; k++) {
        var i = slot + wrapped(h.id - 1 + k); if (k == 2) { i = SEEN - slot + wrapped(h.id - 1); } if (k > 2) { i = 21 + k; }
        let a = arcs_read[i]; if (a.power < .01) { continue; }
        // An arc that belongs to the far end of the row is not here.
        if (abs((a.a.z + a.b.z) * .5 - world.z) > GAP * 2.6) { continue; }
        let to = a.top - world; let d2 = dot(to, to); let l = to / sqrt(d2);
        soft += mix(a.color, vec3f(.4, .4, .7), .3) * a.power * max(dot(n, l) * .8 + .2, 0.) / (.8 + d2) * 5.;
        let w = min(aside(world, r, a.a, a.top), aside(world, r, a.top, a.b));
        let wide = select(.030, .12, h.kind == 2.); sharp += (a.color + .12) * a.power * wide / (wide * .35 + w * w * 6.);
        if (h.kind == 2.) { // the wire draws lights out along the coil
            let f = normalize(n.xz) - 0.; let v = normalize(l.xz - normalize(dir.xz)); sharp += (a.color + .1) * a.power * pow(max(dot(f, v), 0.), 60.) * 1.2 / (1. + d2 * .1);
        }
    }
    let f = pow(1. - clamp(-dot(dir, n), 0., 1.), 5.);
    // Warm lamps at the feet of the coils light the copper from both sides.
    let hot = .45 + .9 * m.bass + .5 * m.pulse;
    let side_ = normalize(vec2f(-h.side * .75, -.65)); let other = normalize(vec2f(-h.side * .2, -1.) + vec2f(-h.side * .9, .9));
    let nx = normalize(n.xz + 1e-5); let vx = normalize(dir.xz);
    let streak = pow(max(dot(nx, normalize(side_ - vx)), 0.), 90.) + .55 * pow(max(dot(nx, normalize(other - vx)), 0.), 60.);
    if (h.kind == 2.) {
        let metal_ = vec3f(1., .34, .09);
        let foot = .35 + .65 * exp(-(p.y - 1.2) * .7);
        return metal_ * groove * (soft * .28 + sharp * .40 + hot * vec3f(1., .62, .32) * (.10 * max(dot(nx, side_) + .5, 0.) + streak * 1.25) * foot * 1.3);
    }
    if (h.kind == 1.) {
        // Spun steel: rings round the axis widen the light across them.
        let spun = .85 + .15 * sin(atan2(length(p.xz) - .66, p.y - TOP + .28) * 60.) * (1. - smoothstep(.002, .010, pixel));
        let floor_ = smoothstep(.1, -.5, r.y);
        return vec3f(.66, .68, .76) * spun * (soft * .13 + sharp * 1.5 + vec3f(.05, .055, .085) * pow(max(1. - abs(r.y - .12) * 1.3, 0.), 4.) + vec3f(.010, .010, .018) * (1. + r.y) + vec3f(1., .38, .12) * hot * (.10 * floor_ * smoothstep(-1., -.2, r.y) + .05 * streak)) + sharp * f * .4;
    }
    if (h.kind == 4.) {
        // A lamp behind a net of six-cornered holes.
        let a = atan2(p.z, p.x) * .56 * 13.; var q = vec2f(a, p.y * 13.);
        let c = vec2f(1., 1.7320508); let q0 = abs(fract(q / c) - .5) * c; let q1 = abs(fract(q / c + .5) - .5) * c;
        let near = min(max(q0.x, dot(q0, vec2f(.5, .8660254))), max(q1.x, dot(q1, vec2f(.5, .8660254))));
        let hole = mix(.6, smoothstep(.43, .36, near), 1. - smoothstep(.16, .55, pixel * 13.));
        let y = (p.y - .55) / .19; let coil_ = .6 + .4 * sin(p.y * 75.) * (1. - smoothstep(.004, .012, pixel));
        let lamp = vec3f(1., .36, .07) * (3.0 * exp(-y * y * 1.7) * coil_ * pow(max(-dot(n, normalize(vec3f(dir.x, 0., dir.z))), 0.), 1.5) + .035) * hot;
        return lamp * hole + (soft * .05 + .002) * (1. - hole);
    }
    let warm = vec3f(1., .40, .10) * hot * .055 * exp(-length(p.xz) * .5) * (.4 + max(n.y, 0.) + .8 * streak);
    return vec3f(.13, .13, .14) * (soft * .22 + sharp * .55 + warm * 3.0) + vec3f(.0010);
}
fn puddle(p: vec2f) -> f32 { return smoothstep(.44, .60, noise2(p * .55 + 3.) * .62 + noise2(p * 1.5) * .27 + noise2(p * 5.) * .11); }
/// Rings of drops that fall into the puddles.
fn rings(p: vec2f) -> vec2f {
    var g = vec2f(0.);
    for (var k = 0; k < 2; k++) {
        let q = p * .62 + f32(k) * 17.3; let c = vec2i(floor(q)); let life = 2.2; let clock = frame.time / life + hash(c.x + 91 * k, c.y); let age = fract(clock); let turn = i32(floor(clock)) % 997;
        let mid = .3 + .4 * vec2f(hash(c.x, c.y + turn), hash(c.x + turn, c.y)); let d = fract(q) - mid; let r = length(d); let front = age * .30;
        g += d / max(r, .01) * sin((r - front) * 150.) * exp(-(r - front) * (r - front) * 2600.) * (1. - age) * (1. - age);
    }
    return g;
}
@fragment fn paint(@builtin(position) at: vec4f) -> @location(0) vec4f { // color and distance
    let c = eye_read; let m = mood_read; let uv = at.xy / frame.size;
    let s = (uv * 2. - 1.) * vec2f(frame.size.x / frame.size.y, -1.) / c.zoom; let dir = normalize(c.front + c.right * s.x + c.up * s.y);
    let h = meet(c.at, dir, 60); let down = -c.at.y / dir.y;
    if (h.far < 900.) { return vec4f(shade(h, dir, m), h.far); }
    if (dir.y >= -.002 || down > 70.) { return vec4f(0., 0., 0., 900.); }
    // The wet floor.
    let p = c.at + dir * down; let z = p.z + 0.; let loop_ = vec2f(p.x, z % (f32(SEEN) * GAP)); // the same after every round
    let wet = puddle(loop_); let near = exp(-down * .12);
    let rough = vec2f(noise2(loop_ * 17.) - .5, noise2(loop_ * 17. + 9.) - .5) + .7 * vec2f(noise2(loop_ * 47.) - .5, noise2(loop_ * 47. + 5.) - .5) * near;
    let bend = rough * mix(.085, .004, wet) * near + rings(p.xz) * .030 * wet * near;
    let n = normalize(vec3f(bend.x, 1., bend.y)); let r = reflect(dir, n);
    let f = .05 + .95 * pow(1. - clamp(-dot(dir, n), 0., 1.), 5.);
    let seam = min(smoothstep(.0, .02 + down * .001, abs(p.x) - .004), smoothstep(0., .02 + down * .002, abs(fract(z / (GAP * 2.)) - .5) * GAP * 2. - .004));
    let stone = vec3f(.055, .054, .060) * (.45 + .9 * noise2(loop_ * 6.) * noise2(loop_ * 31.) + .4 * noise2(loop_ * 1.7)) * mix(1., .35, wet) * mix(.3, 1., seam);
    var light = vec3f(0.);
    for (var k = 0u; k < ARCS; k++) { let a = arcs_read[k]; let to = a.top - p; let d2 = dot(to, to); light += a.color * a.power * to.y / sqrt(d2) / (1. + d2) * 4.5; }
    // Feet of the coils give it a warm rim.
    let q = vec2f(abs(p.x) - AISLE, (fract(z / GAP + .5) - .5) * GAP); light += vec3f(1., .36, .08) * (.5 + m.bass) * .42 * exp(-max(length(q) - .8, 0.) * 2.6);
    let dark = smoothstep(.75, 1.05, max(abs(q.x), abs(q.y)));
    var mirror = vec3f(0.); let over = meet(p + vec3f(0., .002, 0.), r, 34); if (over.far < 900.) { mirror = shade(over, r, m); }
    // The arcs, drawn out by rough stone and clear in water.
    let plain = reflect(dir, vec3f(0., 1., 0.)); let off = vec2f(dot(r - plain, c.right) * frame.size.y / frame.size.x, dot(r - plain, vec3f(0., 1., 0.)) - (r.z - plain.z) * .5) * c.zoom * .5;
    var sum = vec3f(0.); let spread = mix(.050, .0025, wet); let start = fract(sin(dot(at.xy, vec2f(12.99, 78.2))) * 43758.5);
    for (var i = 0; i < 9; i++) { let y = (f32(i) + start) / 9. * 2. - 1.; sum += textureSampleLevel(below, linear, uv + off * vec2f(1., 1.) + vec2f(0., y * spread), 0.).rgb; }
    mirror += sum / 9. * 1.1;
    let color = stone * light * 2.4 * mix(.4, 1., dark) + mirror * min(f * mix(2.1, 4.2, wet), .85) * mix(.4, 1., seam);
    return vec4f(color, down);
}
/// Mist in the hall, lit by the arcs.
@fragment fn fog(@builtin(position) at: vec4f) -> @location(0) vec4f {
    let c = eye_read; let uv = at.xy / floor(frame.size * .25);
    let s = (uv * 2. - 1.) * vec2f(frame.size.x / frame.size.y, -1.) / c.zoom; let dir = normalize(c.front + c.right * s.x + c.up * s.y);
    let end = min(textureSampleLevel(solid, linear, uv, 0.).a, 34.);
    let start = fract(sin(dot(at.xy, vec2f(12.99, 78.2)) + fract(frame.time) * 9.) * 43758.5);
    var sum = vec3f(0.); var clear_ = 1.; let steps = 14;
    for (var i = 0; i < steps; i++) {
        let x = (f32(i) + start) / f32(steps); let t = x * x * end + .3; let dt = 2. * x * end / f32(steps);
        let p = c.at + dir * t; let q = vec3f(p.x, p.y, p.z % (f32(SEEN) * GAP));
        let cloud = clamp(.12 + 1.05 * flow(q * vec3f(.045, .07, 1. / GAP / 8.) + vec3f(frame.time * .006, -frame.time * .004, 0.)).x + .35 * flow(q * vec3f(.13, .16, 1. / GAP / 3.) - vec3f(0., frame.time * .012, 0.)).x, 0., 1.8);
        let thick = .027 * cloud * (1. + 1.6 * exp(-p.y * 1.3));
        var light = vec3f(.0030, .0030, .0085);
        for (var k = 0u; k < ARCS; k++) { let a = arcs_read[k]; let to = a.top - vec3f(0., .4, 0.) - p; light += a.color * a.power / (.45 + pow(dot(to, to), 1.25)) * .58; }
        let foot = vec2f(abs(p.x) - AISLE, (fract(p.z / GAP + .5) - .5) * GAP); light += vec3f(1., .36, .08) * .020 * (.6 + mood_read.bass) * exp(-dot(foot, foot) * 1.1 - p.y * 1.4);
        sum += clear_ * light * thick * dt * 3.2; clear_ *= exp(-thick * dt * 1.1);
    }
    return vec4f(sum, clear_);
}
@fragment fn draw(@builtin(position) at: vec4f) -> @location(0) vec4f {
    let uv = at.xy / frame.size; let base = textureLoad(solid, vec2i(at.xy), 0);
    var color = base.rgb; if (base.a > 800.) { color = vec3f(0.); }
    let e = .75 / (frame.size * .25); var mist = vec4f(0.);
    mist += textureSampleLevel(haze_lit, linear, uv + vec2f(e.x, e.y), 0.); mist += textureSampleLevel(haze_lit, linear, uv + vec2f(-e.x, e.y), 0.);
    mist += textureSampleLevel(haze_lit, linear, uv + vec2f(e.x, -e.y), 0.); mist += textureSampleLevel(haze_lit, linear, uv - vec2f(e.x, e.y), 0.); mist *= .25;
    color = color * mist.a + mist.rgb;
    color += textureSampleLevel(lines, linear, uv, 0.).rgb + textureSampleLevel(halo, linear, uv, 0.).rgb;
    return vec4f(color, 1.);
}

// --- glow of the lens: halves going down, soft sums coming up ---
fn half_of(t: texture_2d<f32>, at: vec4f) -> vec4f {
    let px = 1. / vec2f(textureDimensions(t));
    let uv = at.xy * 2. * px;
    var sum = textureSampleLevel(t, linear, uv, 0.) * 4.;
    sum += textureSampleLevel(t, linear, uv + px, 0.) + textureSampleLevel(t, linear, uv - px, 0.);
    sum += textureSampleLevel(t, linear, uv + px * vec2f(1., -1.), 0.) + textureSampleLevel(t, linear, uv - px * vec2f(1., -1.), 0.);
    return min(sum / 8., vec4f(60.));
}
fn double_of(t: texture_2d<f32>, at: vec4f) -> vec4f {
    let px = 1. / vec2f(textureDimensions(t));
    let uv = at.xy * .5 * px;
    var sum = vec4f(0.);
    for (var y = -1; y <= 1; y++) { for (var x = -1; x <= 1; x++) {
        sum += textureSampleLevel(t, linear, uv + px * vec2f(f32(x), f32(y)), 0.) * f32((2 - abs(x)) * (2 - abs(y)));
    } }
    return sum / 16. * .92;
}
@fragment fn down1(@builtin(position) p: vec4f) -> @location(0) vec4f { return half_of(picture, p); }
@fragment fn down2(@builtin(position) p: vec4f) -> @location(0) vec4f { return half_of(glow1, p); }
@fragment fn down3(@builtin(position) p: vec4f) -> @location(0) vec4f { return half_of(glow2, p); }
@fragment fn down4(@builtin(position) p: vec4f) -> @location(0) vec4f { return half_of(glow3, p); }
@fragment fn down5(@builtin(position) p: vec4f) -> @location(0) vec4f { return half_of(glow4, p); }
@fragment fn down6(@builtin(position) p: vec4f) -> @location(0) vec4f { return half_of(glow5, p); }
@fragment fn up5(@builtin(position) p: vec4f) -> @location(0) vec4f { return double_of(glow6, p); }
@fragment fn up4(@builtin(position) p: vec4f) -> @location(0) vec4f { return double_of(glow5, p); }
@fragment fn up3(@builtin(position) p: vec4f) -> @location(0) vec4f { return double_of(glow4, p); }
@fragment fn up2(@builtin(position) p: vec4f) -> @location(0) vec4f { return double_of(glow3, p); }
@fragment fn up1(@builtin(position) p: vec4f) -> @location(0) vec4f { return double_of(glow2, p); }
