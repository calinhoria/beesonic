// A plasma globe. Forty threads leave the electrode, one for each part of the sound: quiet ones stay short, loud ones
// reach the glass and branch. The threads are paths in space, made new for every picture; the globe, its base and the
// table are met by rays. The glass has radius 1 and its middle at 0; the table is at y = FLOOR.
const PI = 3.14159265;
const THREADS = 40u;
const PATHS = 160u;          // each thread and its three branches
const PARTS = 44u;
const FLOOR = -1.10;
const CORE = vec3f(0., -.06, 0.);
struct Camera { at: vec3f, zoom: f32, right: vec3f, near: f32, up: vec3f, front: vec3f }
struct Thread { dir: vec3f, loud: f32, end: vec3f, reach: f32, color: vec3f, wide: f32 }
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
@group(1) @binding(4) var<storage, read_write> threads: array<Thread, 40>;
@group(1) @binding(5) var<storage, read> threads_read: array<Thread, 40>;
@group(1) @binding(6) var<storage, read_write> points: array<vec4f, 7200>;
@group(1) @binding(7) var<storage, read> points_read: array<vec4f, 7200>;
@group(1) @binding(8) var<storage, read_write> lamp: vec4f;
@group(1) @binding(9) var arcs: texture_2d<f32>;
@group(1) @binding(10) var below: texture_2d<f32>;
@group(1) @binding(11) var halo: texture_2d<f32>;
@group(1) @binding(12) var<storage, read> lamp_read: vec4f;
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
fn tone(s: f32, set_: f32) -> vec3f { // from the electrode to the glass
    var a = array<vec3f, 9>(vec3f(.20, .13, 1.), vec3f(.80, .05, .95), vec3f(1., .30, .05),
                            vec3f(.03, .35, 1.), vec3f(.40, .12, 1.), vec3f(1., .08, .50),
                            vec3f(.62, .06, 1.), vec3f(.08, .30, 1.), vec3f(.02, .95, .85));
    let n = u32(set_) % 3u; let to = (n + 1u) % 3u; let f = smoothstep(.75, 1., fract(set_));
    let c0 = mix(a[n * 3u], a[to * 3u], f); let c1 = mix(a[n * 3u + 1u], a[to * 3u + 1u], f); let c2 = mix(a[n * 3u + 2u], a[to * 3u + 2u], f);
    return mix(mix(c0, c1, smoothstep(.10, .55, s)), c2, smoothstep(.68, 1., s));
}
fn color_clock() -> f32 { return frame.time / 26.; }
@compute @workgroup_size(1) fn listen() {
    let dt = clamp(frame.motion.x, 0., .05);
    var m = hear(mood, dt); m.turn += dt * (.5 + .9 * m.all + 1.3 * m.pulse); mood = m;
    eye = camera();
    var light = vec3f(0.);
    for (var k = 0u; k < THREADS; k++) {
        // Spread evenly, but not down into the base.
        let y = 1. - 1.62 * (f32(k) + .5) / f32(THREADS);
        let a = f32(k) * 2.399963 + frame.time * .06;
        var d = vec3f(cos(a) * sqrt(1. - y * y), y, sin(a) * sqrt(1. - y * y));
        d += flow(vec3f(f32(k) * .173, m.turn * .020, .2)).yzw * .24;
        d.y = max(d.y, -.62); d = normalize(d);
        let f = fract(f32(k) * .618034);
        var t = threads[k];
        t.loud = ease(t.loud, part_of(f) + .22 * m.pulse * step(.6, hash(i32(k), i32(m.beats))), 45., 9., dt);
        t.dir = d; t.reach = mix(.74, 1., smoothstep(.02, .30, t.loud));
        t.end = d * .975; t.wide = .0030 + .0075 * t.loud; t.color = tone(1., color_clock());
        threads[k] = t;
        light += tone(.6, color_clock()) * (.04 + t.loud);
    }
    lamp = vec4f(light / f32(THREADS), 0.);
}
/// Slow bends and quick small ones, always smooth, across the way d.
fn sway(d: vec3f, s: f32, id: f32, time: f32) -> vec3f {
    let x = normalize(cross(d, vec3f(.31, .22, .92))); let y = cross(d, x);
    let a = sin(vec4f(4.1, 8.7, 17., 31.) * s - time * vec4f(.31, .55, 1.1, 2.1) + id * vec4f(1., 2.3, 3.7, 5.1)) * vec4f(.088, .034, .010, .0035);
    let b = sin(vec4f(4.9, 7.9, 15., 34.) * s - time * vec4f(.27, .61, 1.3, 1.9) + id * vec4f(1.7, 2.9, 4.3, 6.1)) * vec4f(.088, .034, .010, .0035);
    return x * dot(a, vec4f(1.)) + y * dot(b, vec4f(1.));
}
/// Inside the glass, softly.
fn held(p: vec3f) -> vec3f { let r = length(p); let x = max(r - .86, 0.); return p * ((min(r, .86) + .118 * (1. - exp(-x / .118))) / max(r, 1e-3)); }
/// Point s of a thread, 0 at the electrode and 1 at its end; it wanders most in the middle.
fn along(k: u32, s: f32) -> vec3f {
    let t = threads[k]; let time = mood.turn;
    let r = mix(.155, .975, s * t.reach);
    let start = normalize(t.dir + vec3f(0., .1, 0.));
    var p = CORE * (1. - s) + mix(start, t.dir, s) * r;
    let id = f32(k) * .271;
    let free = sin(PI * min(s * .94, 1.)) * (.65 + .5 * hash(i32(k), 77));
    p += sway(t.dir, s, f32(k) * 7.31, time) * free;
    return held(p);
}
@compute @workgroup_size(8, 5) fn trace(@builtin(global_invocation_id) id: vec3u) {
    let path = id.x; let s = f32(id.y) / f32(PARTS);
    if (path >= PATHS || id.y > PARTS) { return; }
    let k = path % THREADS; let limb = path / THREADS; let t = threads[k];
    var p: vec3f; var power: f32;
    if (limb == 0u) { p = along(k, s); power = 1.; }
    else {
        // A branch leaves its thread on the way and ends beside it, if there is force enough.
        let h = hash(i32(k), i32(limb)); let from_ = .26 + .17 * f32(limb) + .12 * h;
        let root = along(k, from_);
        let side = normalize(cross(t.dir, vec3f(h - .5, hash(i32(k), i32(limb) + 9) - .5, .37)));
        let strong = smoothstep(.04, .45, t.loud);
        var out = normalize(root + (side * (.26 + .22 * h) + t.dir * .55));
        let r0 = length(root); let r1 = mix(r0 + .12, .97, strong);
        p = mix(root, out * r1, s);
        let idn = f32(path) * .37;
        p += (sway(t.dir, s, f32(path) * 5.77, mood.turn) * .75) * sin(PI * min(s, .9));
        p = root + (p - root) * smoothstep(0., .08, s) ; p = held(p);
        power = .75 * strong * (1. - .5 * s) * smoothstep(0., .03, s);
    }
    points[path * (PARTS + 1u) + id.y] = vec4f(p, power * (.10 + 1.75 * t.loud));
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
fn pixels(p: vec3f, whole: vec2f) -> vec2f { return (project(p).xy * vec2f(.5, -.5) + .5) * whole; }
fn thread_piece(v: u32, i: u32, step_: u32, part: f32, wide: f32, floor_: bool) -> Piece {
    let each = PARTS / step_; let path = i / each; let n = (i % each) * step_; let base = path * (PARTS + 1u);
    if (path >= PATHS) { return gone(); }
    var a = points_read[base + n]; var b = points_read[base + n + step_];
    let power = (a.w + b.w) * .5; if (power < .004) { return gone(); }
    let c = tone(clamp((length(a.xyz + b.xyz) * .5 - .16) / .80, 0., 1.), color_clock());
    let whole = floor(frame.size * part);
    if (floor_) { a.y = 2. * FLOOR - a.y; b.y = 2. * FLOOR - b.y; }
    let per = eye_read.zoom * whole.y * .5 / length((a.xyz + b.xyz) * .5 - eye_read.at);
    let t = threads_read[path % THREADS]; let s = f32(n) / f32(PARTS);
    let core = t.wide * .62 * select(1., .62, path >= THREADS) * mix(1.15, .5, s) * per;
    var size = max(core, .62); var light = (mix(c, vec3f(1.), .10) * 1.55) * power * min(core / size, 1.);
    if (wide > 0.) { size = max(wide * per, .7); light = c * power * .17; }
    // Not through the electrode.
    if (!floor_) {
        let at = (a.xyz + b.xyz) * .5; let w = eye_read.at - CORE; let to = at - eye_read.at; let d = normalize(to); let q = dot(w, d);
        if (q * q - dot(w, w) + .0225 > 0. && -q < length(to)) { return gone(); }
    }
    return piece(v, pixels(a.xyz, whole), pixels(b.xyz, whole), size, light, whole);
}
@vertex fn thread_vertex(@builtin(vertex_index) v: u32, @builtin(instance_index) i: u32) -> Piece { return thread_piece(v, i, 1u, 1., 0., false); }
@vertex fn halo_vertex(@builtin(vertex_index) v: u32, @builtin(instance_index) i: u32) -> Piece { return thread_piece(v, i, 2u, .25, .017, false); }
@vertex fn below_vertex(@builtin(vertex_index) v: u32, @builtin(instance_index) i: u32) -> Piece { return thread_piece(v, i, 1u, .5, 0., true); }
/// The end of every thread: a hot spot that spreads on the glass.
struct Spot { @builtin(position) pos: vec4f, @location(0) at: vec2f, @location(1) @interpolate(flat) light: vec3f, @location(2) @interpolate(flat) flat_: f32 }
fn spot(v: u32, i: u32, floor_: bool) -> Spot {
    var p = points_read[i * (PARTS + 1u) + PARTS]; let n = normalize(p.xyz); let near = smoothstep(.70, .95, length(p.xyz));
    let q = vec2f(select(-1., 1., v == 1u || v == 3u || v == 4u), select(-1., 1., v == 2u || v == 3u || v == 5u));
    if (p.w < .01) { return Spot(vec4f(2., 2., 0., 1.), q, vec3f(0.), 1.); }
    let to = normalize(p.xyz - eye_read.at); let thin = max(abs(dot(n, to)), .22);
    if (floor_) { p.y = 2. * FLOOR - p.y; }
    let c = project(p.xyz); let ratio = vec2f(frame.size.x / frame.size.y, 1.);
    var out = vec2f(dot(n, eye_read.right), dot(n, eye_read.up)); out = out / max(length(out), 1e-4);
    let size = (.050 + .055 * near * min(p.w, 1.3)) * eye_read.zoom / c.z;
    let o = out * q.x * size * mix(1., thin, near) + vec2f(-out.y, out.x) * q.y * size;
    return Spot(vec4f(c.xy + o / ratio, 0., 1.), q, tone(1., color_clock()) * (.12 + p.w) * mix(.5, 1., near), near);
}
@vertex fn spot_vertex(@builtin(vertex_index) v: u32, @builtin(instance_index) i: u32) -> Spot { return spot(v, i, false); }
@vertex fn spot_below(@builtin(vertex_index) v: u32, @builtin(instance_index) i: u32) -> Spot { return spot(v, i, true); }
@fragment fn spot_light(o: Spot) -> @location(0) vec4f {
    let r = dot(o.at, o.at); if (r > 1.) { discard; }
    let soft = (1. - r) * (1. - r);
    let star = exp(-abs(o.at.x) * 14.) * exp(-abs(o.at.y) * 3.) * o.flat_;
    return vec4f(o.light * soft * (.10 / (.03 + r) * .55 + star * 2.2) + vec3f(1., .85, .6) * dot(o.light, vec3f(.4)) * exp(-r * 130.) * 2.5, 1.);
}
@fragment fn line_light(o: Piece) -> @location(0) vec4f { return vec4f(o.light * lit(o), 1.); }

fn camera() -> Camera {
    let t = frame.time;
    var c: Camera;
    c.near = .5 - .5 * cos(t * .088);
    let near = c.near * c.near * (3. - 2. * c.near);
    let turn = t * .05 + .4 * sin(t * .043);
    let rise = .10 + .09 * sin(t * .067);
    let far = mix(3.55, 2.40, near);
    let aim = vec3f(0., mix(-.17, -.02, near), 0.) + vec3f(.22 * near * sin(t * .05), 0., 0.);
    let back = normalize(vec3f(sin(turn), rise, cos(turn)));
    c.at = aim + back * far; c.front = -back;
    let lean = .03 * sin(t * .059);
    c.right = normalize(cross(c.front, vec3f(sin(lean), cos(lean), 0.)));
    c.up = cross(c.right, c.front);
    c.zoom = min(3.05, 3.2 * frame.size.x / frame.size.y);
    return c;
}

// --- the base and the stem ---
fn body(p: vec3f) -> vec2f { // distance and what it is
    let r = length(p.xz);
    // A turned foot with two grooves, and a collar that holds the glass.
    var foot = max(r - mix(.80, .66, smoothstep(FLOOR, -.76, p.y)), max(p.y + .80, FLOOR + .015 - p.y));
    foot = max(foot, -(length(vec2f(r - .775, p.y + .985)) - .012));
    let collar = length(vec2f(r - .625, p.y + .795)) - .030;
    let stem = max(r - .062 - .018 * smoothstep(-.55, -.80, p.y), max(p.y + .10, -.9 - p.y));
    let cup = length(vec2f(r - .062, p.y + .19)) - .014;
    var d = vec2f(foot - .012, 1.);
    if (collar < d.x) { d = vec2f(collar, 2.); }
    if (stem < d.x) { d = vec2f(stem, 3.); }
    if (cup < d.x) { d = vec2f(cup, 2.); }
    return d;
}
fn room(r: vec3f) -> vec3f { // a dim room for polished things
    let window = smoothstep(.10, .04, abs(r.x + .55)) * smoothstep(.32, .22, abs(r.y - .42)) * step(0., r.z) + .7 * smoothstep(.05, .02, abs(r.x - .62)) * smoothstep(.45, .3, abs(r.y - .35));
    return vec3f(.010, .010, .016) + vec3f(.85, .80, 1.) * window * .22 + lamp_read.rgb * .10 * max(-r.y + .3, 0.);
}
fn glow_at(p: vec3f, n: vec3f) -> vec3f { // light of all threads on a surface outside or under them
    let o = vec3f(0., .1, 0.) - p; let d2 = dot(o, o);
    return lamp_read.rgb * max(dot(n, o) / sqrt(d2) * .75 + .25, 0.) * 2.4 / (d2 + .15);
}
fn turned(r: vec3f) -> vec3f { let e = eye_read; let a = atan2(e.at.x, e.at.z); let c = cos(a); let s = sin(a); return vec3f(r.x * c - r.z * s, r.y, r.z * c + r.x * s); }
struct Hit { color: vec3f, far: f32 }
fn solid(at: vec3f, dir: vec3f) -> Hit {
    var h = Hit(vec3f(0.), 1e3);
    // It is all inside a short cylinder.
    var t = max(0., (length(at) - 1.45)); 
    for (var i = 0; i < 70; i++) {
        let p = at + dir * t; let d = body(p);
        if (d.x < .0007) {
            let e = vec2f(.0012, 0.);
            let n = normalize(vec3f(body(p + e.xyy).x - body(p - e.xyy).x, body(p + e.yxy).x - body(p - e.yxy).x, body(p + e.yyx).x - body(p - e.yyx).x));
            let r = reflect(dir, n); let f = pow(1. - clamp(-dot(dir, n), 0., 1.), 5.);
            if (d.y == 3.) { h.color = vec3f(.02) + glow_at(p, n) * .05 + tone(.1, color_clock()) * .5 * smoothstep(-.75, -.1, p.y) * mood_read.bass + room(turned(r)) * (.25 + f); }
            else {
                // Turned metal: fine rings spread the light.
                let rings = .8 + .2 * sin(length(p.xz) * 160. + p.y * 160.);
                let tint = select(vec3f(.42, .40, .44), vec3f(.95, .62, .34), d.y == 2.);
                h.color = tint * (glow_at(p, n) * .16 * rings + room(turned(r)) * 1.1 + lamp_read.rgb * .9 * pow(max(dot(r, normalize(vec3f(0., .2, 0.) - p)), 0.), 5.) + .004);
            }
            h.far = t; return h;
        }
        t += d.x * .85;
        if (t > 7.) { break; }
    }
    return h;
}
/// Lamps far behind, out of focus.
fn lights(dir: vec3f) -> vec3f {
    let v = turned(dir); let a = atan2(v.x, -v.z); let h = v.y + .03;
    var c = vec3f(.0022, .0020, .0040);
    for (var i = 0; i < 9; i++) {
        let x = (f32(i) - 4.) * .155 + (hash(i, 3) - .5) * .09; let w = .016 + .022 * hash(i, 5); let up = .05 + .14 * hash(i, 9);
        let kind = array<vec3f, 3>(vec3f(1., .30, .05), vec3f(.55, .10, 1.), vec3f(1., .12, .35)); var k = kind;
        c += k[i % 3] * .06 * smoothstep(w * 1.5, 0., abs(a - x)) * smoothstep(up, up * .3, abs(h - up * .7)) * (.4 + hash(i, 11)) * (.6 + 1.1 * mood_read.all);
    }
    return c;
}
@fragment fn draw(@builtin(position) at: vec4f) -> @location(0) vec4f {
    let c = eye_read; let uv = at.xy / frame.size;
    let s = (uv * 2. - 1.) * vec2f(frame.size.x / frame.size.y, -1.) / c.zoom;
    let dir = normalize(c.front + c.right * s.x + c.up * s.y);
    let m = mood_read; let clock = color_clock(); let pixel = 2. / (c.zoom * frame.size.y);
    // The globe.
    let b = dot(c.at, dir); let miss = sqrt(max(dot(c.at, c.at) - b * b, 0.));
    let inside = miss < 1.; let half_ = sqrt(max(1. - miss * miss, 0.));
    var color = vec3f(0.);
    let h = solid(c.at, dir);
    let down = (FLOOR - c.at.y) / dir.y;
    if (h.far < 100.) { color = h.color; }
    else if (dir.y < 0. && down < 60.) {
        // A polished table.
        let p = c.at + dir * down; let n = normalize(vec3f((noise2(p.xz * 34.) - .5) * .004, 1., (noise2(p.xz * 34. + 7.) - .5) * .004));
        let r = reflect(dir, n); let f = .13 + .87 * pow(1. - clamp(-dot(dir, n), 0., 1.), 5.);
        let grain_ = noise2(p.xz * vec2f(3., 90.)) * .6 + noise2(p.xz * vec2f(9., 260.)) * .4;
        let wood = mix(vec3f(.020, .009, .005), vec3f(.052, .022, .012), grain_);
        let shade = smoothstep(.72, 1.15, length(p.xz));
        let far = down * .010;
        var sum = vec3f(0.);
        for (var k = 0; k < 9; k++) { let a = f32(k) * 2.4; let o = vec2f(cos(a), sin(a) * 2.2) * sqrt(f32(k) / 9.) * .010; sum += textureSampleLevel(below, linear, uv + (r.xz - reflect(dir, vec3f(0., 1., 0.)).xz) * .2 + o, 0.).rgb; }
        let up = solid(p + vec3f(0., .001, 0.), r);
        var mirror = sum / 9. * 1.5 + room(turned(r)) * .3 + (lights(normalize(r + vec3f(0., .012, 0.))) + lights(normalize(r - vec3f(0., .03, 0.)))) * 1.1;
        if (up.far < 50.) { mirror = up.color; }
        // The globe itself, mirrored: its glowing middle.
        color = wood * (glow_at(p, vec3f(0., 1., 0.)) * 9. * shade + .03) + mirror * f * 4.5;
        color *= exp(-max(length(p.xz) - 2.2, 0.) * .35);
    } else { color = lights(dir); }
    if (h.far > 100. || h.far > -b) {
        // The threads; near the rim the glass bends what is behind it.
        let bend = select(0., pow(miss, 9.) * .012, inside);
        let mid = project(vec3f(0.)); let to = uv - (mid.xy * vec2f(.5, -.5) + .5);
        color += textureSampleLevel(arcs, linear, uv - to * bend * 4., 0.).rgb + textureSampleLevel(halo, linear, uv - to * bend * 4., 0.).rgb;
        if (inside) { color += textureSampleLevel(arcs, linear, (mid.xy * vec2f(.5, -.5) + .5) - to * .86, 0.).rgb * .030 * smoothstep(.35, .95, miss); }
    }
    // The electrode: a small ball in its own storm.
    let w = c.at - CORE; let cb = dot(w, dir); let cm = sqrt(max(dot(w, w) - cb * cb, 0.)); let size = .150 * (1. + .10 * m.bass + .05 * m.pulse);
    let hot = tone(.12, clock); let mild = tone(.45, clock);
    if (cm < size && h.far > -cb - .2) {
        let t = -cb - sqrt(size * size - cm * cm); let n = (c.at + dir * t - CORE) / size;
        let q = n * .30 + flow(n * .22 + vec3f(0., m.turn * .10, 0.)).yzw * .10;
        let storm = flow(q * 1.3 + vec3f(0., -m.turn * .05, .3)).x; let vein = pow(max(1. - abs(storm) * 3., 0.), 4.);
        let edge = smoothstep(0., .02, size - cm);
        color = mix(color, (mild * (.16 + .55 * smoothstep(-.4, .5, storm)) + mix(hot, mild, .5) * vein * 1.1 + vec3f(vein * vein * .5)) * (.55 + 1.5 * m.bass + .8 * m.pulse) + mild * pow(cm / size, 3.) * 1.2, edge);
    }
    color += (mix(hot, mild, .5) * .050 / (1. + max(cm - size, 0.) * max(cm - size, 0.) * 130.) + hot * .012 / (1. + cm * cm * 9.)) * (.6 + 1.8 * m.bass + m.pulse) * select(0., 1., inside && h.far > -b);
    if (inside) {
        // Thin gas, lit by the threads.
        color += lamp_read.rgb * half_ * .020;
        // Where a thread meets the glass it spreads.
        let t0 = -b - half_; let front = c.at + dir * t0; let behind = c.at + dir * (-b + half_);
        if (h.far > t0) {
            // The glass: a bright rim, and the room on it.
            let n = front; let r = reflect(dir, n); let f = .035 + .965 * pow(1. - clamp(-dot(dir, n), 0., 1.), 5.);
            let v = turned(r);
            let pane = smoothstep(.05, .0, abs(abs(v.x + .62) - .10) - .075) * smoothstep(.03, .0, abs(abs(v.y - .52) - .13) - .11) * step(0., v.z);
            let long = smoothstep(.03, .0, abs(v.x - .80) - .035) * smoothstep(.2, .0, abs(v.y - .25) - .35);
            color += (vec3f(.8, .85, 1.) * (pane * .35 + long * .8) + room(v) * 2.) * (.03 + f * .8) + lamp_read.rgb * f * .50 + mix(hot, mild, .5) * f * .10;
        }
    }
    let rim = exp(-abs(miss - .994) / max(.0045, pixel * 4.)) * select(0., 1., h.far > 100. || h.far > -b);
    color += (lamp_read.rgb * .55 + vec3f(.05, .05, .08)) * rim * .55 * smoothstep(-.95, -.4, (c.at - dir * b).y);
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
