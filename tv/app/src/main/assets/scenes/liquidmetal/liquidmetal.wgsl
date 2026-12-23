// A pool of liquid metal in a dark studio. Every part of the sound raises its own spike, in rings round the deepest one;
// bass sends waves outward, and beats throw off drops. The metal is a mirror: what it shows is followed ray by ray.
// The pool lies at y = 0, and its picture is a map of heights 5 units wide.
const PI = 3.14159265;
const WIDE = 5.;
const MAP = 768.;
const WAVES = 384.;
const SPIKES = 61u;
const DROPS = 10u;
struct Camera { at: vec3f, zoom: f32, right: vec3f, near: f32, up: vec3f, front: vec3f }
struct Drop { at: vec3f, size: f32, speed: vec3f, life: f32 }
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
@group(1) @binding(4) var<storage, read_write> spikes: array<vec4f, 61>;
@group(1) @binding(5) var<storage, read> spikes_read: array<vec4f, 61>;
@group(1) @binding(6) var<storage, read_write> drops: array<Drop, 10>;
@group(1) @binding(7) var<storage, read> drops_read: array<Drop, 10>;
@group(1) @binding(8) var waves: texture_2d<f32>;
@group(1) @binding(9) var waves_next: texture_storage_2d<rgba16float, write>;
@group(1) @binding(10) var ground: texture_2d<f32>;
@group(1) @binding(11) var ground_next: texture_storage_2d<rgba16float, write>;
@group(1) @binding(12) var tilt: texture_2d<f32>;
@group(1) @binding(13) var tilt_next: texture_storage_2d<rgba16float, write>;
@group(1) @binding(14) var raw: texture_2d<f32>;
@group(1) @binding(15) var linear: sampler;
@group(1) @binding(16) var picture: texture_2d<f32>;
@group(1) @binding(17) var glow1: texture_2d<f32>;
@group(1) @binding(18) var glow2: texture_2d<f32>;
@group(1) @binding(19) var glow3: texture_2d<f32>;
@group(1) @binding(20) var glow4: texture_2d<f32>;
@group(1) @binding(21) var glow5: texture_2d<f32>;
@group(1) @binding(22) var glow6: texture_2d<f32>;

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


fn place_of(k: u32) -> vec2f { // one in the middle, then rings of 6, 12, 18 and 24
    if (k == 0u) { return vec2f(0.); }
    var ring = 1u; var first = 1u;
    while (k >= first + ring * 6u) { first += ring * 6u; ring++; }
    let a = f32(k - first) / f32(ring * 6u) * 2. * PI + f32(ring) * .26;
    return vec2f(cos(a), sin(a)) * f32(ring) * .335;
}
@compute @workgroup_size(1) fn listen() {
    let dt = clamp(frame.motion.x, 0., .05);
    let m = hear(mood, dt); let hit = m.pulse == exp(-dt * 5.5) && m.since == 0.;
    mood = m;
    for (var k = 0u; k < SPIKES; k++) {
        // Deep in the middle, high at the rim; neighbours in a ring share a part and each has some of its own.
        let p = place_of(k); let ring = length(p) / .335;
        let own = hash(i32(k), 3);
        let f = clamp((ring - .4 + own * .9) / 4.6, 0., 1.) * .92;
        let want = select(part_of(f), m.bass * .95 + .45 * m.pulse, k == 0u) * mix(1.05, .60, ring / 4.);
        var s = spikes[k];
        // It is heavy: it swings a little past where it is going.
        let steps = 2; let h = dt / f32(steps);
        for (var i = 0; i < steps; i++) { s.w += ((want - s.z) * 420. - s.w * 24.) * h; s.z += s.w * h; }
        spikes[k] = vec4f(p, clamp(s.z, -.05, 1.25), s.w);
    }
    for (var k = 0u; k < DROPS; k++) {
        var d = drops[k];
        if (d.life > 0.) {
            d.speed.y -= 1.7 * dt; d.at += d.speed * dt; d.life += dt;
            if (d.at.y < .02 && d.speed.y < 0.) { d.life = -1.; }
        } else if (d.life < 0.) { d.life = 0.; }
        if (d.life == 0. && hit && u32(m.beats) % 5u == k % 5u) {
            let r = hash(i32(k), i32(m.beats)); let a = r * 2. * PI + f32(k);
            let from_ = place_of(select(u32(1. + r * 17.), 0u, k < 5u));
            d.at = vec3f(from_.x, .55, from_.y); d.life = 1e-3;
            d.speed = vec3f(cos(a) * .22 * r, 1.25 + .55 * hash(i32(k), i32(m.beats) + 7), sin(a) * .22 * r);
            d.size = .030 + .045 * hash(i32(k) + 5, i32(m.beats));
        }
        drops[k] = d;
    }
    eye = camera();
}

// --- the surface ---
fn pond(c: vec2i) -> vec4f { return textureLoad(waves, clamp(c, vec2i(0), vec2i(i32(WAVES) - 1)), 0); }
@compute @workgroup_size(8, 8) fn swing(@builtin(global_invocation_id) id: vec3u) {
    let c = vec2i(id.xy); let dt = clamp(frame.motion.x, 0., .02) * .5;
    let p = ((vec2f(id.xy) + .5) / WAVES - .5) * WIDE; let r = length(p);
    let here = pond(c); let cell = WIDE / WAVES;
    let bend = pond(c + vec2i(1, 0)) + pond(c - vec2i(1, 0)) + pond(c + vec2i(0, 1)) + pond(c - vec2i(0, 1)) - 4. * here;
    var v = here.y + .72 * .72 * dt / (cell * cell) * bend.x + bend.y * .10;
    // The spikes stand in it and shake it.
    let ring = exp(-pow((r - 1.35) * 3.6, 2.)) - .84 * exp(-pow((r - 1.65) * 3.6, 2.));
    v += (mood_read.pulse * 1.3 + (mood_read.bass - mood_read.slow) * 2.4) * ring * dt * 5.;
    v -= here.x * 9. * dt;
    v *= exp(-dt * (.9 + 9. * smoothstep(2.1, 2.5, r)));
    let h = clamp((here.x + v * dt) * exp(-dt * .35), -.25, .25);
    textureStore(waves_next, c, vec4f(h, v, 0., 0.));
}
@compute @workgroup_size(8, 8) fn raise(@builtin(global_invocation_id) id: vec3u) {
    let p = ((vec2f(id.xy) + .5) / MAP - .5) * WIDE;
    var h = 0.;
    if (dot(p, p) < 5.8) {
        for (var k = 0u; k < SPIKES; k++) {
            let s = spikes_read[k]; let o = p - s.xy; let d2 = dot(o, o);
            if (d2 > .8) { continue; }
            // Thin at the top, wide at the foot, as metal in a magnet's field.
            let w = .092 + .040 * s.z;
            let r = sqrt(d2 + .00035);
            h += s.z * 1.25 * smoothstep(.8, .3, d2) * (exp(-r / w) * .60 + .40 * exp(-d2 / (w * w * 2.6)));
        }
    }
    let q = p * 1.1;
    let calm = .006 * (sin(q.x * 3.1 + frame.time * .7) * sin(q.y * 2.7 - frame.time * .5) + sin(q.x * 5.3 - q.y * 4.1 + frame.time * .9) * .5);
    textureStore(ground_next, vec2i(id.xy), vec4f(h + textureSampleLevel(waves, linear, p / WIDE + .5, 0.).x + calm, 0., 0., 0.));
}
fn height(p: vec2f) -> f32 {
    let r2 = dot(p, p);
    if (r2 > 6.0) { return 0.; }
    return textureSampleLevel(ground, linear, p / WIDE + .5, 0.).x * smoothstep(6., 4.6, r2);
}
fn high(c: vec2i) -> f32 { return textureLoad(ground, clamp(c, vec2i(0), vec2i(i32(MAP) - 1)), 0).x; }
/// How it leans, measured over a few cells so that it is as smooth as metal.
@compute @workgroup_size(8, 8) fn lean(@builtin(global_invocation_id) id: vec3u) {
    let c = vec2i(id.xy); var g = vec2f(0.); var sum = 0.;
    for (var y = -2; y <= 2; y++) { for (var x = -2; x <= 2; x++) {
        let w = exp(-f32(x * x + y * y) * .35); let h = high(c + vec2i(x, y));
        g += vec2f(f32(x), f32(y)) * w * h; sum += w * f32(x * x);
    } }
    textureStore(tilt_next, c, vec4f(g / sum / (WIDE / MAP), 0., 0.));
}
fn slope(p: vec2f, blur: f32) -> vec3f {
    let r2 = dot(p, p);
    if (r2 > 6.) { return vec3f(0., 1., 0.); }
    let g = textureSampleLevel(tilt, linear, p / WIDE + .5, 0.).xy * smoothstep(6., 4., r2);
    return normalize(vec3f(-g.x, 1., -g.y));
}
/// Distance along the ray to the metal, or -1.
fn meet(at: vec3f, dir: vec3f, steps: i32, near: f32) -> f32 {
    let top = 1.15; let low = -.22;
    var t0 = near; var t1 = 14.;
    if (dir.y < 0.) { t0 = max(t0, (top - at.y) / dir.y); t1 = min(t1, (low - at.y) / dir.y); }
    else { t1 = min(t1, (top - at.y) / max(dir.y, 1e-4)); }
    // Beyond the pool it is flat.
    if (t1 <= t0) { return -1.; }
    var t = t0; var last = t0;
    for (var i = 0; i < steps; i++) {
        let p = at + dir * t; let gap = p.y - height(p.xz);
        if (gap < .0006 * t) {
            var a = last; var b = t;
            for (var j = 0; j < 6; j++) { let m = (a + b) * .5; let q = at + dir * m; if (q.y > height(q.xz)) { a = m; } else { b = m; } }
            return b;
        }
        last = t;
        t += max(gap * .42, .004 + .004 * t);
        if (t > t1) { break; }
    }
    if (dir.y < -1e-3) { let flat = -at.y / dir.y; if (flat > near && flat < 30.) { return max(flat, last); } }
    return -1.;
}
/// Which drop the ray meets first: distance and number.
fn meet_drop(at: vec3f, dir: vec3f) -> vec2f {
    var best = vec2f(1e3, -1.);
    for (var k = 0u; k < DROPS; k++) {
        let d = drops_read[k];
        if (d.life <= 0.) { continue; }
        // It trembles after it tears off.
        let o = at - d.at; let b = dot(o, dir); let e = b * b - dot(o, o) + d.size * d.size;
        if (e > 0.) { let t = -b - sqrt(e); if (t > .001 && t < best.x) { best = vec2f(t, f32(k)); } }
    }
    return best;
}

// --- the studio ---
fn strip(p: vec2f, half_: vec2f, soft: f32) -> f32 {
    let d = abs(p) - half_; let o = max(d, vec2f(0.));
    // A bright tube, and the wall round it that it lights.
    return smoothstep(soft, -soft, d.x) * smoothstep(soft, -soft, d.y) + .055 * exp(-dot(o, o) * 1.3) + .014 * exp(-length(o) * .55);
}
/// Long lamps hang in the dark: a ray leaving p sees them where it crosses their planes. soft: how blurred.
fn studio(p: vec3f, r: vec3f, soft: f32) -> vec3f {
    let m = mood_read; let t = frame.time;
    var sum = vec3f(.0035, .004, .006) * (1. + 2. * max(r.y, 0.));
    let loud = .65 + 1.0 * m.bass + .7 * m.pulse;
    // Left: orange. Right: magenta. Behind: cyan. Above: a white one, broken in panes.
    if (r.x < -.01) { let k = (-4.2 - p.x) / r.x; let q = p + r * k; let s = soft * k + .10;
        sum += vec3f(1., .17, .008) * 5. * loud * strip(vec2f(q.z + .3 + .8 * sin(t * .11), q.y - 1.5), vec2f(3.1, .34), s)
             + vec3f(1., .26, .02) * 2.6 * strip(vec2f(q.z + 1.2, q.y - 3.4), vec2f(2.2, .16), s); }
    if (r.x > .01) { let k = (4.2 - p.x) / r.x; let q = p + r * k; let s = soft * k + .10;
        sum += vec3f(1., .03, .62) * 5. * (.65 + 1.1 * m.mid + .7 * m.pulse) * strip(vec2f(q.z + .3 - .8 * sin(t * .09), q.y - 1.6), vec2f(3.1, .34), s)
             + vec3f(.55, .06, 1.) * 2.6 * strip(vec2f(q.z + 1.4, q.y - 3.6), vec2f(2.0, .16), s); }
    if (r.z < -.01) { let k = (-5.2 - p.z) / r.z; let q = p + r * k; let s = soft * k + .12;
        sum += vec3f(.02, .72, 1.) * 5.5 * (.6 + 1.6 * m.high + .5 * m.pulse) * strip(vec2f(q.x + 1.3 * sin(t * .07), q.y - 2.1), vec2f(2.7, .20), s)
             + vec3f(.03, .42, 1.) * 1.6 * strip(vec2f(q.x - 1.2, q.y - 4.2), vec2f(1.6, .14), s); }
    if (r.y > .05) { let k = (4.6 - p.y) / r.y; let q = p + r * k; let s = soft * k + .10;
        let pane = strip(vec2f(abs(q.x) - 1.15, q.z - .8), vec2f(.55, 1.5), s);
        sum += vec3f(.80, .90, 1.) * 1.9 * pane; }
    if (r.z > .01) { let k = (6. - p.z) / r.z; let q = p + r * k;
        sum += vec3f(.75, .85, 1.) * .55 * strip(vec2f(abs(q.x) - 2.2, q.y - 2.4), vec2f(.25, 1.6), soft * k + .25); }
    return sum;
}
fn metal(p: vec3f, dir: vec3f, n: vec3f) -> vec3f { // how much of each color it gives back
    let c = 1. - clamp(-dot(dir, n), 0., 1.);
    return mix(vec3f(.80, .82, .86), vec3f(1.), pow(c, 5.));
}

fn camera() -> Camera {
    let t = frame.time;
    var c: Camera;
    c.near = .5 - .5 * cos(t * .096);
    let near = c.near * c.near * (3. - 2. * c.near);
    let turn = t * .075 + .25 * sin(t * .05);
    let rise = mix(.36, .27, near) + .10 * sin(t * .071);
    let far = mix(3.35, 2.05, near);
    let aim = vec3f(0., mix(.20, .30, near), 0.);
    let back = normalize(vec3f(sin(turn), rise, cos(turn)));
    c.at = aim + back * far; c.front = -back;
    let lean = .04 * sin(t * .06);
    c.right = normalize(cross(c.front, vec3f(sin(lean), cos(lean), 0.)));
    c.up = cross(c.right, c.front);
    c.zoom = min(2.35, 2.35 * frame.size.x / frame.size.y);
    return c;
}
/// The lamps turn with the camera, slowly behind it, so they always light it from the sides.
fn hall(v: vec3f, a: f32) -> vec3f { let c = cos(a); let s = sin(a); return vec3f(v.x * c - v.z * s, v.y, v.z * c + v.x * s); }
fn light_of(p: vec3f, r: vec3f, soft: f32) -> vec3f {
    let e = eye_read; let a = atan2(e.at.x, e.at.z) * 1.;
    return studio(hall(p, a), hall(r, a), soft);
}
fn seen(at: vec3f, dir: vec3f, pixel: f32) -> vec3f {
    let d = meet_drop(at, dir);
    var t = meet(at, dir, 110, .02);
    var n: vec3f; var p: vec3f;
    if (d.y >= 0. && (t < 0. || d.x < t)) { t = d.x; p = at + dir * t; n = normalize(p - drops_read[u32(d.y)].at); }
    else if (t > 0.) { p = at + dir * t; n = slope(p.xz, max(.0045, pixel * t * .7)); }
    else { return light_of(at, dir, .01) * .0; }
    let spread = pixel * t * 6. + .006 + .10 * pow(1. - clamp(-dot(dir, n), 0., 1.), 4.);
    var tint = metal(p, dir, n);
    var r = reflect(dir, n);
    // A second mirror, and what the third would show.
    let q = p + n * .010;
    let d2 = meet_drop(q, r); let t2 = meet(q, r, 40, .030);
    var light: vec3f;
    if (d2.y >= 0. && (t2 < 0. || d2.x < t2)) {
        let p2 = q + r * d2.x; let n2 = normalize(p2 - drops_read[u32(d2.y)].at);
        light = light_of(p2, reflect(r, n2), .09) * tint;
    } else if (t2 > 0. && r.y < .9) {
        let p2 = q + r * t2; let n2 = slope(p2.xz, .010); var r2 = reflect(r, n2); r2.y = abs(r2.y);
        light = light_of(p2, r2, .07 + spread) * tint * metal(p2, r, n2) * .92;
    } else { light = light_of(p, r, spread) * tint; }
    // Far off the pool ends in the dark.
    return light * exp(-max(length(p.xz) - 1.9, 0.) * 1.0);
}
@fragment fn draw(@builtin(position) at: vec4f) -> @location(0) vec4f {
    let c = eye_read; let pixel = 2. / (c.zoom * frame.size.y);
    let s = (at.xy / frame.size * 2. - 1.) * vec2f(frame.size.x / frame.size.y, -1.) / c.zoom;
    let dir = normalize(c.front + c.right * s.x + c.up * s.y);
    return vec4f(min(seen(c.at, dir, pixel), vec3f(24.)), 1.);
}
// Edges of mirrors in mirrors are hard: neighbours that differ much are blended along them.
fn luma(c: vec3f) -> f32 { return sqrt(dot(c / (1. + c), vec3f(.3, .55, .15))); }
@fragment fn smooth_edges(@builtin(position) at: vec4f) -> @location(0) vec4f {
    let px = 1. / frame.size; let uv = at.xy * px;
    var m = textureSampleLevel(raw, linear, uv, 0.).rgb;
    // A lone bright dot among darker neighbours is only a mirror too small for this picture.
    let q0 = textureSampleLevel(raw, linear, uv + px * vec2f(1.5, .5), 0.).rgb; let q1 = textureSampleLevel(raw, linear, uv + px * vec2f(-.5, 1.5), 0.).rgb;
    let q2 = textureSampleLevel(raw, linear, uv + px * vec2f(-1.5, -.5), 0.).rgb; let q3 = textureSampleLevel(raw, linear, uv + px * vec2f(.5, -1.5), 0.).rgb;
    m = min(m, max(max(q0, q1), max(q2, q3)) * 1.05);
    let a = luma(textureSampleLevel(raw, linear, uv + px * vec2f(-1., -1.), 0.).rgb); let b = luma(textureSampleLevel(raw, linear, uv + px * vec2f(1., -1.), 0.).rgb);
    let c = luma(textureSampleLevel(raw, linear, uv + px * vec2f(-1., 1.), 0.).rgb); let d = luma(textureSampleLevel(raw, linear, uv + px * vec2f(1., 1.), 0.).rgb);
    let e = luma(m); let low = min(e, min(min(a, b), min(c, d))); let high = max(e, max(max(a, b), max(c, d)));
    if (high - low < .05) { return vec4f(m, 1.); }
    var way = vec2f(-((a + b) - (c + d)), (a + c) - (b + d));
    way = clamp(way / (min(abs(way.x), abs(way.y)) + .02), vec2f(-6.), vec2f(6.)) * px;
    let near = .5 * (textureSampleLevel(raw, linear, uv - way / 6., 0.).rgb + textureSampleLevel(raw, linear, uv + way / 6., 0.).rgb);
    let wide = near * .5 + .25 * (textureSampleLevel(raw, linear, uv - way * .5, 0.).rgb + textureSampleLevel(raw, linear, uv + way * .5, 0.).rgb);
    let l = luma(wide);
    return vec4f(select(wide, near, l < low || l > high), 1.);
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
