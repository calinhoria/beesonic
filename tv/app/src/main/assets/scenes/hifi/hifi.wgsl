// A hi-fi stack at night: a receiver with tubes, a power amplifier with two meters and a record player. The needles have
// the weight of real ones, the tuner's scale carries the spectrum, the tubes glow with the bass and the record turns. All
// of it is solids met by rays; only the walnut is a picture. The front of the stack is at z = 0, the shelf at y = 0.
const PI = 3.14159265;
const RECORD = vec3f(2.86, .575, -.86);
const LAMP = vec3f(4.7, 2.35, -2.7);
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
@group(1) @binding(4) var<storage, read_write> needles: vec4f;
@group(1) @binding(5) var<storage, read> needles_read: vec4f;
@group(1) @binding(6) var solid: texture_2d<f32>;
@group(1) @binding(7) var sharp: texture_2d<f32>;
@group(1) @binding(8) var wood: texture_2d<f32>;
@group(1) @binding(9) var mirrored: texture_2d<f32>;
@group(1) @binding(10) var tiled: sampler;
@group(1) @binding(11) var form: texture_3d<f32>;
@group(1) @binding(12) var form_next: texture_storage_3d<rgba16float, write>;
@group(1) @binding(13) var linear: sampler;
@group(1) @binding(14) var picture: texture_2d<f32>;
@group(1) @binding(15) var glow1: texture_2d<f32>;
@group(1) @binding(16) var glow2: texture_2d<f32>;
@group(1) @binding(17) var glow3: texture_2d<f32>;
@group(1) @binding(18) var glow4: texture_2d<f32>;
@group(1) @binding(19) var glow5: texture_2d<f32>;
@group(1) @binding(20) var glow6: texture_2d<f32>;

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


// --- shapes ---
struct Camera { at: vec3f, zoom: f32, right: vec3f, near: f32, up: vec3f, focus: f32, front: vec3f, blur: f32 }
fn rect(p: vec2f, half_: vec2f, r: f32) -> f32 { let q = abs(p) - half_ + r; return length(max(q, vec2f(0.))) + min(max(q.x, q.y), 0.) - r; }
fn box(p: vec3f, half_: vec3f, r: f32) -> f32 { let q = abs(p) - half_ + r; return length(max(q, vec3f(0.))) + min(max(q.x, max(q.y, q.z)), 0.) - r; }
/// A flat shape d made thick along z, with round edges.
fn thick(d: f32, z: f32, half_: f32, r: f32) -> f32 { let q = vec2f(d, abs(z) - half_) + r; return min(max(q.x, q.y), 0.) + length(max(q, vec2f(0.))) - r; }
fn stick(p: vec3f, a: vec3f, b: vec3f, r: f32) -> f32 { let q = p - a; let d = b - a; return length(q - d * clamp(dot(q, d) / dot(d, d), 0., 1.)) - r; }
fn blend(a: f32, b: f32, k: f32) -> f32 { let h = max(k - abs(a - b), 0.) / k; return min(a, b) - h * h * k * .25; }
fn turn2(p: vec2f, a: f32) -> vec2f { let c = cos(a); let s = sin(a); return vec2f(p.x * c + p.y * s, p.y * c - p.x * s); }
/// The gloss of a surface under one lamp.
fn gloss(n: vec3f, v: vec3f, l: vec3f, rough: f32, f0: vec3f) -> vec3f {
    let h = normalize(l + v); let nl = max(dot(n, l), 0.); let nv = max(dot(n, v), 1e-3); let nh = max(dot(n, h), 0.);
    let a = rough * rough; let a2 = a * a; let d = nh * nh * (a2 - 1.) + 1.; let k = a * .5;
    let f = f0 + (1. - f0) * pow(1. - max(dot(h, v), 0.), 5.);
    return f * nl * a2 / (PI * d * d) / (4. * (nl * (1. - k) + k) * (nv * (1. - k) + k));
}
fn look(at: vec3f, aim: vec3f, zoom: f32, lean: f32) -> Camera {
    var c: Camera; c.at = at; c.front = normalize(aim - at); c.right = normalize(cross(c.front, vec3f(sin(lean), cos(lean), 0.))); c.up = cross(c.right, c.front);
    c.zoom = zoom; c.focus = length(aim - at); return c;
}
fn ray(uv: vec2f) -> vec3f { let c = eye_read; let s = (uv * 2. - 1.) * vec2f(frame.size.x / frame.size.y, -1.) / c.zoom; return normalize(c.front + c.right * s.x + c.up * s.y); }
fn project(p: vec3f) -> vec3f { let c = eye_read; let v = p - c.at; let z = dot(v, c.front); return vec3f(vec2f(dot(v, c.right) * frame.size.y / frame.size.x, dot(v, c.up)) * c.zoom / z, z); }

fn camera() -> Camera {
    let t = frame.time;
    // Four places to look from, with a slow walk between them.
    var at = array<vec3f, 4>(vec3f(-1.20, 1.66, 3.65), vec3f(-.50, 1.10, 2.75), vec3f(.95, 2.45, 2.7), vec3f(1.15, 1.75, 1.75));
    var aim = array<vec3f, 4>(vec3f(.80, 1.10, -.3), vec3f(.05, .74, 0.), vec3f(-.12, 1.76, -.2), vec3f(2.60, .55, -.86));
    let k = t / 15. + .12; let i = u32(k) % 4u; let j = (i + 1u) % 4u; let f = smoothstep(.62, 1., fract(k));
    let target_ = mix(aim[i], aim[j], f); var from_ = mix(at[i], at[j], f) + vec3f(.34 * sin(t * .13), .10 * sin(t * .17 + 1.), .22 * sin(t * .11 + 2.));
    from_ = target_ + (from_ - target_) * max(1., 1.35 * frame.size.y / frame.size.x);
    var c = look(from_, target_, 2.35, .010 * sin(t * .1)); c.blur = .060; return c;
}
@compute @workgroup_size(1) fn listen() {
    let dt = clamp(frame.motion.x, 0., .05); var m = hear(mood, dt); m.turn = (m.turn + dt * 3.49) % (2. * PI); mood = m; eye = camera();
    // Needles are springs with weight: deep sounds move the left one more, voices the right one.
    let a = clamp(1.15 * (m.bass * .72 + m.mid * .38), 0., 1.06); let b = clamp(1.25 * (m.bass * .28 + m.mid * .80 + m.high * .25), 0., 1.06);
    needles.y += ((a - needles.x) * 150. - needles.y * 15.) * dt; needles.x += needles.y * dt; needles.w += ((b - needles.z) * 150. - needles.w * 15.) * dt; needles.z += needles.w * dt;
}
fn can(p: vec3f, r: f32, half_: f32, round: f32) -> f32 { return thick(length(p.xz) - r, p.y, half_, round); } // standing
fn rod(p: vec3f, r: f32, half_: f32, round: f32) -> f32 { return thick(length(p.xy) - r, p.z, half_, round); }  // pointing at the listener
fn first(a: vec2f, d: f32, kind: f32) -> vec2f { return select(a, vec2f(d, kind), d < a.x); }
fn knob(p: vec3f, r: f32) -> f32 { let rib = .0035 * cos(atan2(p.y, p.x) * 44.) * smoothstep(.02, .035, p.z) * smoothstep(.13, .115, p.z); return min(rod(p - vec3f(0., 0., .078), r * .93 + rib, .078, .012), rod(p - vec3f(0., 0., .012), r * 1.10, .014, .006)); }
fn lever(p: vec3f) -> f32 { return min(stick(p, vec3f(0.), vec3f(0., -.030, .095), .0115), length(p - vec3f(0., -.031, .098)) - .015); }
/// Distance and material: 1 brushed front, 2 walnut, 3 turned knob, 4 black, 5 meters, 6 tuner, 7 turned metal, 8 record,
/// 9 punched black metal, 11 handle, 12 side with slots, 13 lamp, 14 inside of a tube.
fn stack(p: vec3f) -> vec2f {
    var d = vec2f(9., 0.); let ax = abs(p.x);
    if (p.y < 1.32) {
        let q = p.xy - vec2f(.05, .735); let w = rect(q, vec2f(.70, .245), .012);
        var face = box(p - vec3f(0., .605, -.030), vec3f(1.30, .525, .030), .008); face = max(face, -max(w, -.045 - p.z)); d = vec2f(face, 1.);
        d = first(d, box(p - vec3f(0., .605, -.72), vec3f(1.25, .50, .66), .01), 12.);
        d = first(d, can(vec3f(ax - 1.02, p.y - .04, abs(p.z + .72) - .52), .105, .048, .01), 7.);
        d = first(d, can(vec3f(ax - .98, p.y - 1.18, abs(p.z + .68) - .48), .12, .05, .01), 7.);
        if (p.z > -.09) {
            if (p.z + .040 < d.x && w < .02) { d = vec2f(p.z + .040, 5.); }
            d = first(d, max(abs(w - .008) - .016, abs(p.z - .002) - .012), 4.); d = first(d, max(abs(q.x) - .014, max(abs(q.y) - .245, p.z - .004)), 4.);
            if (p.y < .5) { let k = min(knob(p - vec3f(-.44, .275, 0.), .118), knob(p - vec3f(.60, .275, 0.), .118)); d = first(d, k, 3.); let s = vec3f(abs(p.x - .08) - .20, p.y - .285, p.z); d = first(d, lever(s), 11.); d = first(d, max(rect(s.xy, vec2f(.021, .048), .02), abs(p.z) - .006), 4.); d = first(d, length(p - vec3f(.08, .29, .0)) - .022, 13.); }
            let h = vec3f(ax - 1.10, p.y - .605, p.z); let grip = blend(box(h - vec3f(0., 0., .165), vec3f(.044, .37, .026), .018), box(vec3f(h.x, abs(h.y) - .335, h.z - .08), vec3f(.044, .034, .095), .014), .03); d = first(d, grip, 11.);
            let s = vec3f(ax - 1.235, abs(p.y - .605) - .46, p.z); d = first(d, max(length(s * vec3f(1., 1., 2.)) - .027, -max(abs(s.x) - .003, .008 - p.z)), 11.);
        }
    }
    if (p.y > 1.05) {
        let q = p.xy - vec2f(-.14, 1.79); let w = rect(q, vec2f(.93, .125), .01);
        var face = box(p - vec3f(0., 1.62, -.030), vec3f(1.22, .37, .030), .007); face = max(face, -max(w, -.05 - p.z)); d = first(d, face, 1.);
        d = first(d, box(vec3f(ax - 1.262, p.y - 1.62, p.z + .70), vec3f(.040, .392, .72), .010), 2.);
        d = first(d, box(p - vec3f(0., 1.60, -.72), vec3f(1.215, .345, .66), .01), 9.);
        d = first(d, box(p - vec3f(.02, 2.14, -1.12), vec3f(.92, .20, .19), .02), 9.); d = first(d, box(p - vec3f(-1.02, 2.08, -.66), vec3f(.15, .15, .15), .012), 4.);
        if (p.y > 1.9) { // sockets and what stands in the tubes
            for (var i = 0; i < 4; i++) { let t = tube(i); let u = p - vec3f(t.x, 1.945, -.50); let r = t.y; d = first(d, can(u - vec3f(0., .02, 0.), r * .92, .022, .006), 4.);
                let plate = can(u - vec3f(0., t.z * .44, 0.), r * .50, t.z * .24, .01); let slot = max(abs(abs(u.x) - r * .2) - r * .06, abs(u.y - t.z * .44) - t.z * .16); d = first(d, min(max(plate, -slot), can(vec3f(u.x, abs(u.y - t.z * .44) - t.z * .27, u.z), r * .66, .006, .003)), 14.); }
        }
        if (p.z > -.09) {
            if (p.z + .045 < d.x && w < .02) { d = vec2f(p.z + .045, 6.); }
            d = first(d, max(abs(w - .006) - .012, abs(p.z) - .008), 4.);
            var k = knob(p - vec3f(1.00, 1.70, 0.), .150);
            if (p.y < 1.62) { k = min(k, min(knob(p - vec3f(-.74, 1.425, 0.), .080), knob(p - vec3f(-.40, 1.435, 0.), .108))); k = min(k, min(knob(p - vec3f(-.07, 1.425, 0.), .076), min(knob(p - vec3f(.19, 1.425, 0.), .076), knob(p - vec3f(.45, 1.425, 0.), .080))));
                let s = vec3f(abs(p.x - .73) - .055, p.y - 1.42, p.z); d = first(d, lever(vec3f(abs(s.x) - .0, s.y, s.z)), 11.); d = first(d, max(rect(s.xy, vec2f(.018, .042), .017), abs(p.z) - .005), 4.);
                d = first(d, max(abs(length(p.xy - vec2f(-1.04, 1.385)) - .030) - .010, abs(p.z) - .012), 7.); d = first(d, max(length(p.xy - vec2f(-1.04, 1.385)) - .021, p.z - .001), 4.); d = first(d, length(p - vec3f(-1.04, 1.515, 0.)) - .024, 13.); }
            d = first(d, k, 3.);
            let s = vec3f(abs(p.x) - 1.175, abs(p.y - 1.62) - .325, p.z); d = first(d, length(s * vec3f(1., 1., 2.)) - .018, 11.);
        }
    }
    return d;
}
fn tube(i: i32) -> vec3f { var t = array<vec3f, 4>(vec3f(-.62, .135, .44), vec3f(.02, .080, .27), vec3f(.27, .080, .27), vec3f(.68, .135, .44)); return t[i]; } // x, radius, height
fn player(p: vec3f) -> vec2f {
    var d = vec2f(box(p - vec3f(2.92, .27, -.86), vec3f(1.06, .150, .84), .018), 2.);
    d = first(d, can(vec3f(abs(p.x - 2.92) - .82, p.y - .055, abs(p.z + .86) - .62), .12, .065, .012), 7.);
    let q = p - RECORD; let r = length(q.xz);
    d = first(d, can(q - vec3f(0., -.075, 0.), .815, .060, .012), 7.);
    d = first(d, can(q - vec3f(0., -.004, 0.), .775, .009, .004), 8.); d = first(d, min(can(q - vec3f(0., .02, 0.), .012, .04, .008), max(length(q - vec3f(0., -.2, 0.)) - .2, r - .02)), 7.);
    // The arm: a pivot, a bent tube, the head and the weight.
    let base = vec3f(3.76, .50, -1.42); d = first(d, can(p - base, .10, .085, .012), 7.); d = first(d, can(p - base - vec3f(0., .15, 0.), .045, .09, .012), 7.);
    let a = vec3f(3.76, .735, -1.42); let b = vec3f(3.62, .735, -.86); let c = vec3f(3.33, .645, -.42);
    d = first(d, blend(stick(p, a, b, .0165), stick(p, b, c, .0165), .02), 7.); d = first(d, stick(p, a, a + (a - b) * .32, .018), 7.); d = first(d, stick(p, a + (a - b) * .22, a + (a - b) * .42, .055), 7.);
    let u = normalize(c - b); let h = p - c - u * .05; let side = normalize(cross(u, vec3f(0., 1., 0.))); let up = cross(side, u); d = first(d, box(vec3f(dot(h, side), dot(h, up) + .012, dot(h, u)), vec3f(.034, .018, .068), .006), 4.);
    d = first(d, can(p - vec3f(2.02, .432, -.24), .055, .018, .006), 7.);
    return d;
}
fn room_of(p: vec3f) -> vec2f { let side = abs(p.x - 1.58); if (p.x < 1.58) { let d = stack(p); return vec2f(min(d.x, side + .2), d.y); } let d = player(p); return vec2f(min(d.x, side + .2), d.y); }
fn normal(p: vec3f) -> vec3f { let e = vec2f(.0009, -.0009); return normalize(e.xyy * room_of(p + e.xyy).x + e.yyx * room_of(p + e.yyx).x + e.yxy * room_of(p + e.yxy).x + e.xxx * room_of(p + e.xxx).x); }
// Its distances, worked out once in cells of 2.5 cm: enough for shadows and for the way up to it.
const LOW = vec3f(-1.42, -.06, -1.80); const SIZE = vec3f(5.50, 2.50, 2.10);
@compute @workgroup_size(4, 4, 4) fn bake(@builtin(global_invocation_id) id: vec3u) { let n = vec3f(textureDimensions(form_next)); textureStore(form_next, id, vec4f(room_of(LOW + (vec3f(id) + .5) / n * SIZE).x, 0., 0., 0.)); }
fn near_(p: vec3f) -> f32 { return textureSampleLevel(form, linear, (p - LOW) / SIZE, 0.).x; }
fn slope_(p: vec3f) -> vec3f { let e = vec2f(.02, -.02); return normalize(e.xyy * near_(p + e.xyy) + e.yyx * near_(p + e.yyx) + e.yxy * near_(p + e.yxy) + e.xxx * near_(p + e.xxx)); }
fn inside(o: vec3f, d: vec3f) -> vec2f { let i = 1. / d; let a = (vec3f(-1.34, 0., -1.74) - o) * i; let b = (vec3f(4.02, 2.38, .24) - o) * i; let n = min(a, b); let f = max(a, b); return vec2f(max(max(n.x, max(n.y, n.z)), 0.), min(f.x, min(f.y, f.z))); }
struct Hit { far: f32, kind: f32 }
fn meet(o: vec3f, d: vec3f, steps: i32) -> Hit {
    let b = inside(o, d); if (b.x > b.y) { return Hit(1e3, 0.); }
    var t = b.x;
    for (var i = 0; i < steps && t < b.y; i++) { let g = near_(o + d * t); if (g > .06) { t += g - .028; continue; } let q = room_of(o + d * t); if (q.x < .0004 * (1. + t)) { return Hit(t, q.y); } t += q.x * .95; }
    return Hit(1e3, 0.);
}
fn shadow(o: vec3f, l: vec3f, far: f32, size: f32) -> f32 {
    let b = inside(o, l); if (b.x > b.y) { return 1.; }
    var t = max(b.x, .03); var s = 1.;
    for (var i = 0; i < 16 && t < min(b.y, far); i++) { let d = near_(o + l * t); s = min(s, .5 + .5 * d / (size * t)); if (s < 0.) { return 0.; } t += clamp(d, .025, .35); }
    s = max(s, 0.); return s * s * (3. - 2. * s);
}
fn heat() -> f32 { return .55 + 1.25 * mood_read.bass + .5 * mood_read.pulse; }
fn soft_box(v: vec3f, at: vec2f, half_: vec2f, soft: vec2f) -> f32 { let q = abs(v.xy - at) - half_; let k = smoothstep(soft, -soft, q); return k.x * k.y * (half_.x / (half_.x + soft.x * .5)) * (half_.y / (half_.y + soft.y * .5)); }
/// What polished things see of the room; rough.x and rough.y smear it sideways and up.
fn room(o: vec3f, r: vec3f, rough: vec2f) -> vec3f {
    let s = rough * .9 + .03; let ahead = smoothstep(-.1, .25, r.z);
    var c = vec3f(1., .80, .62) * 1.15 * soft_box(r, vec2f(-.42, .52), vec2f(.24, .13), s) * ahead;       // a wide shaded lamp behind the listener
    c += vec3f(.45, .62, 1.) * .34 * soft_box(r, vec2f(.62, .30), vec2f(.10, .30), s) * ahead;             // a window
    let to = normalize(LAMP - vec3f(0., .1, 0.) - o); let w = r - to; c += vec3f(1., .42, .10) * 2.0 * exp(-w.x * w.x / (.006 + s.x * s.x) - w.y * w.y / (.003 + s.y * s.y)) / (1. + 9. * max(s.x, s.y)); // the desk lamp
    return c + mix(vec3f(.016, .011, .009), vec3f(.055, .046, .045), smoothstep(-.4, .9, r.y));
}
const DIGITS = array<u32, 10>(0x7B6Fu, 0x2C97u, 0x73E7u, 0x73CFu, 0x5BC9u, 0x79CFu, 0x79EFu, 0x7249u, 0x7BEFu, 0x7BCFu);
/// A number round p = 0, one digit is .6 wide and 1 high.
fn number(p: vec2f, n: i32) -> f32 {
    var count = 1; if (n > 9) { count = 2; } if (n > 99) { count = 3; } let x = p.x / .8 + f32(count) * .5; if (x < 0. || x >= f32(count) || abs(p.y) > .5) { return 0.; }
    let i = i32(x); var v = n; for (var k = count - 1; k > i; k--) { v /= 10; } var all_ = DIGITS; let g = vec2f(fract(x) * 4., (.5 - p.y) * 5.); if (g.x >= 3.) { return 0.; }
    return f32((all_[v % 10] >> u32(14 - i32(g.y) * 3 - i32(g.x))) & 1u);
}
/// One meter, q from -1 to 1 across: amber light from above, blue from below, a printed scale and a needle.
fn meter(q0: vec2f, level: f32, px: f32) -> vec3f {
    let q = q0 * vec2f(.330, .230); let m = mood_read; let on = .62 + .5 * m.all + .25 * m.pulse;
    var c = mix(vec3f(1., .33, .045) * .80, vec3f(1., .46, .16) * .36, smoothstep(.95, -.1, q0.y)); c = mix(c, vec3f(.12, .22, .34) * .42, smoothstep(-.15, -.95, q0.y));
    c += vec3f(.01, .34, 1.) * 1.05 * exp(-dot(q - vec2f(0., -.235), q - vec2f(0., -.235)) * vec2f(70., 0.).x) * (.7 + .8 * m.bass); c *= (1. - .38 * q0.x * q0.x) * on;
    let pivot = vec2f(0., -.33); let u = q - pivot; let r = length(u); let a = atan2(u.x, u.y); let span = .60; let R = .435;
    var ink = 0.; let arc = smoothstep(px, 0., abs(r - R) - .0018) * step(abs(a), span);
    let hot = smoothstep(.22, .23, a / span); 
    let k = (a / span * .5 + .5) * 20.; let i = clamp(round(k), 0., 20.); let big = i32(i) % 2 == 0; let len = select(.014, .026, big);
    ink = max(arc, smoothstep(px, 0., abs(k - i) * span * 2. / 20. * r - select(.0011, .0019, big)) * smoothstep(px, 0., abs(r - R - len * .5) - len * .5));
    ink = max(ink, hot * smoothstep(px, 0., abs(r - R + .008) - .0040) * step(abs(a), span));
    var marks = array<i32, 11>(40, 30, 20, 10, 7, 5, 3, 0, 3, 5, 8); { let ib = clamp(round(k * .5) * 2., 0., 20.); let at = (ib / 20. * 2. - 1.) * span; let o = turn2(u, -at) - vec2f(0., R + .046); ink = max(ink, number(vec2f(o.x, o.y) / .026, marks[i32(ib) / 2]) * smoothstep(.006, .001, px)); }
    ink = max(ink, step(max(abs(q.x) - .02, abs(q.y - .015) - .012), 0.) * 0.);
    c *= 1. - ink * mix(vec3f(.93), vec3f(.35, .93, .97), hot);
    // The needle and its shadow on the paper.
    let at = (clamp(level, 0., 1.06) * 2. - 1.) * span; let n = turn2(u, -at); let s = turn2(u - vec2f(.007, -.007), -at);
    c *= 1. - .35 * smoothstep(.008, .001, abs(s.x)) * smoothstep(.47, .455, s.y); c = mix(c, vec3f(.12, .012, .006), smoothstep(.0021 + px, .0021 - px * .3, abs(n.x)) * smoothstep(.470, .465, n.y));
    c *= mix(.35, 1., smoothstep(1.02, .93, max(abs(q0.x), abs(q0.y)))); return c * 1.15;
}
fn tuner(q: vec2f, px: f32) -> vec3f { // q in units from the middle of the window
    let m = mood_read; var c = vec3f(.0012, .0050, .010); let cyan = vec3f(.03, .62, 1.); let on = .60 + .5 * m.all;
    if (q.x < -.52) { // the small meter for the strength of the signal
        let w = (q - vec2f(-.735, 0.)) / vec2f(.150, .088); let k = max(abs(w.x), abs(w.y)); if (k < 1.) {
            let u = (q - vec2f(-.735, -.135)); let r = length(u); let a = atan2(u.x, u.y); let i = round(a / .11); c = vec3f(1., .42, .08) * (.16 + .20 * exp(-dot(w, w))) * (1.2 + m.all);
            var ink = smoothstep(px, 0., abs(r - .155) - .002) * step(abs(a), .67); ink = max(ink, smoothstep(px, 0., abs(a - i * .11) * r - .0012) * smoothstep(px, 0., abs(r - .166) - .010) * step(abs(i), 6.)); c += vec3f(1., .72, .36) * ink * 1.3;
            let n = turn2(u, -(clamp(m.all * 1.6 + m.pulse * .2, 0., 1.) * 1.2 - .6)); c += vec3f(1., .75, .45) * smoothstep(.0016 + px, .0012, abs(n.x)) * smoothstep(.160, .155, n.y) * step(0., n.y); }
        return c; }
    let x = (q.x + .43) / 1.30; let in_ = smoothstep(0., .005, x) * smoothstep(1., .995, x);
    c += cyan * .035 * exp(-q.y * q.y * 160.) * in_;
    // The spectrum stands on the line of the scale.
    let i = floor(x * 65.); let f = abs(fract(x * 65.) - .5); let loud = part_of((i + .5) / 65.); let bar = smoothstep(.40, .30, f) * smoothstep(loud * .098 + px, loud * .098 - px, abs(q.y)) * in_;
    c += cyan * bar * (.22 + 1.1 * loud) * (1. - .6 * abs(q.y) / .1);
    c += cyan * (smoothstep(px, 0., abs(q.y) - .0022) * 1.5 + .25 * exp(-abs(q.y) * 130.)) * in_ * on;
    let k = x * 60.; let j = round(k); let big = i32(j) % 6 == 3; let len = select(.012, .024, big); var t = smoothstep(px, 0., abs(k - j) / 60. * 1.30 - .0012) * smoothstep(px, 0., abs(abs(q.y) - .010 - len * .5) - len * .5) * in_;
    if (in_ > .5) { let n = clamp(i32(floor(k / 6.)), 0, 9); let o = q - vec2f((f32(n) * 6. + 3.) / 60. * 1.30 - .43, 0.); let top = number(vec2f(o.x, o.y - .062) / .030, 88 + n * 2); let low = number(vec2f(o.x, o.y + .062) / .030, 54 + n * 5); t = max(t, max(top, low) * .85 * smoothstep(.007, .001, px)); }
    c += cyan * t * 1.1 * on;
    let at = .5 + .36 * sin(frame.time * .11) + .06 * sin(frame.time * .31); let nx = abs(q.x - (at * 1.30 - .43)); c += vec3f(1., .38, .05) * (smoothstep(.0035 + px, .0030, nx) * 2.6 + .30 * exp(-nx * 60.)) * smoothstep(.118, .112, abs(q.y)); return c;
}
struct Look { color: vec3f, n: vec3f, rough: vec2f, f0: vec3f, glow: vec3f, along: vec3f, brushed: f32 }
fn wood_at(p: vec3f, n: vec3f) -> vec3f { var uv = p.zy * .5 + .2; uv = vec2f(uv.y * 1.6, uv.x * .55); if (abs(n.y) > .7) { uv = vec2f(p.z * .75 + .3, p.x * .30); } if (abs(n.z) > .7) { uv = vec2f(p.y * .8 + .1, p.x * .30); } return textureSampleLevel(wood, tiled, uv, 0.).rgb; }
fn walnut(t: vec3f) -> vec3f { let g = dot(t, vec3f(.33)); return pow(t, vec3f(2.2)) * vec3f(.34, .215, .135) * mix(.22, 1.9, smoothstep(.34, .56, g)); }
fn surface(p: vec3f, kind: f32, n0: vec3f, px: f32) -> Look {
    var s: Look; s.n = n0; s.f0 = vec3f(.045); s.rough = vec2f(.3); s.glow = vec3f(0.); s.brushed = 0.; s.along = vec3f(1., 0., 0.); let m = mood_read;
    let steel = vec3f(.74, .70, .66);
    if (kind == 1. || kind == 11.) {
        // Brushed along x (the grips along y): the light is drawn out across the lines.
        let grip = kind == 11.; let q = select(p.xy, p.yx, grip); let fine = (noise2(vec2f(q.x * 5., q.y * 900.)) - .5) * (1. - smoothstep(.0008, .004, px)) + .7 * (noise2(vec2f(q.x * 2.3 + 7., q.y * 260.)) - .5) * (1. - smoothstep(.003, .012, px));
        s.f0 = steel * (.88 + .26 * fine); s.along = select(vec3f(1., 0., 0.), vec3f(0., 1., 0.), grip); s.brushed = .85; s.rough = select(vec2f(.10, .52), vec2f(.40, .10), grip); s.n = normalize(n0 + vec3f(0., fine * .05, 0.) * select(1., 0., grip)); s.color = steel * .16;
        if (!grip && n0.z > .8) { // printing: a ring of dots round each knob, and small words as bars
            var ink = 0.; var ks = array<vec3f, 8>(vec3f(-.44, .275, .118), vec3f(.60, .275, .118), vec3f(1.00, 1.70, .150), vec3f(-.74, 1.425, .080), vec3f(-.40, 1.435, .108), vec3f(-.07, 1.425, .076), vec3f(.19, 1.425, .076), vec3f(.45, 1.425, .080));
            for (var i = 0; i < 8; i++) { let u = p.xy - ks[i].xy; if (max(abs(u.x), abs(u.y)) > ks[i].z * 1.4) { continue; } let r = length(u); let a = atan2(u.x, u.y); let j = clamp(round(a / .48), -5., 5.); ink = max(ink, smoothstep(px, 0., abs(a - j * .48) * r - .0022) * smoothstep(px, 0., abs(r - ks[i].z * 1.27) - .009)); }
            s.f0 *= 1. - .85 * ink; s.color *= 1. - ink; }
    } else if (kind == 2.) { let t = wood_at(p, n0); s.color = walnut(t); let g = dot(t, vec3f(.33)); s.rough = vec2f(.20 + .25 * g); s.n = normalize(n0 + (g - .45) * .03); }
    else if (kind == 3.) {
        // The face of a knob is turned: rings, so the light makes two bright fans.
        var ks = array<vec2f, 8>(vec2f(-.44, .275), vec2f(.60, .275), vec2f(1.00, 1.70), vec2f(-.74, 1.425), vec2f(-.40, 1.435), vec2f(-.07, 1.425), vec2f(.19, 1.425), vec2f(.45, 1.425)); var u = vec2f(9.); for (var i = 0; i < 8; i++) { let v = p.xy - ks[i]; if (dot(v, v) < dot(u, u)) { u = v; } }
        let r = length(u); let ring = noise2(vec2f(r * 900., 1.)) * (1. - smoothstep(.0008, .004, px)); s.f0 = steel * (.85 + .25 * ring); s.color = steel * .09; s.brushed = .9; s.rough = vec2f(.34);
        if (n0.z > .7) { s.along = vec3f(-u.y, u.x, 0.) / max(r, 1e-3); } else { s.along = vec3f(0., 0., 1.); s.rough = vec2f(.22); }
        if (n0.z > .7) { let a = sin(u.x * 13. + u.y * 7. + p.y * 3.) * 0. + .6; let v = turn2(u, a); s.f0 *= 1. - .8 * smoothstep(.004 + px, .003, abs(v.x)) * step(0., v.y); }
    } else if (kind == 4.) { s.color = vec3f(.006); s.rough = vec2f(.28); }
    else if (kind == 5.) { let q = p.xy - vec2f(.05, .735); let left = q.x < 0.; let u = vec2f((abs(q.x) - .357) * select(1., -1., left) / .338, q.y / .240); s.color = vec3f(.02); s.rough = vec2f(.6); s.glow = meter(u, select(needles_read.z, needles_read.x, left), px); }
    else if (kind == 6.) { s.color = vec3f(.002); s.rough = vec2f(.5); s.glow = tuner(p.xy - vec2f(-.14, 1.79), px); }
    else if (kind == 7.) {
        s.f0 = vec3f(.80, .79, .78); s.color = vec3f(.03); s.brushed = .6; s.rough = vec2f(.16); let q = p - RECORD; let r = length(q.xz); s.along = vec3f(-n0.z, 0., n0.x);
        if (r > .79 && r < .83 && abs(n0.y) < .5) { // dots on the rim of the platter run past as it turns
            let a = (atan2(q.z, q.x) - m.turn) * 90. / PI; let v = vec2f((fract(a) - .5) * PI / 90. * .815, abs(q.y + .075) - .020); s.f0 *= 1. - .75 * smoothstep(.0085 + px, .0085, length(v)) * smoothstep(.02, .005, px); s.along = vec3f(-q.z, 0., q.x) / r; }
        if (abs(n0.y) > .8) { s.along = vec3f(-q.z, 0., q.x) / max(r, .01); }
    } else if (kind == 8.) {
        let q = p - RECORD; let r = length(q.xz); s.along = vec3f(-q.z, 0., q.x) / max(r, .01); let u = turn2(q.xz, m.turn);
        if (r < .27) { s.color = vec3f(.42, .035, .018) * (.9 + .2 * noise2(u * 40.)); s.rough = vec2f(.45); let ring = smoothstep(px, 0., abs(r - .245) - .002) + smoothstep(px, 0., abs(r - .10) - .0015); var ink = ring; let w = u + vec2f(0., -.165); ink += step(abs(w.x), .11 - .3 * abs(w.y)) * step(abs(abs(w.y) - .018) - .007, 0.) * step(.35, noise2(vec2f(w.x * 90., floor(w.y * 28.) * 3.))); let z = u + vec2f(0., .165); ink += step(abs(z.x), .09) * step(abs(abs(z.y) - .014) - .005, 0.) * step(.4, noise2(vec2f(z.x * 90., floor(z.y * 28.) * 5. + 40.))); s.color = mix(s.color, vec3f(.62, .48, .30), clamp(ink, 0., 1.) * .8); }
        else { s.color = vec3f(.0035); s.f0 = vec3f(.11); s.brushed = 1.; let groove = noise2(vec2f(r * 620., 2.)) * (1. - smoothstep(.001, .005, px)) + noise2(vec2f(r * 64., 5.)); let gap = smoothstep(.004, .001, abs(fract((r - .30) / .092) - .5) * .092); s.rough = vec2f(mix(.16, .05, gap)); s.f0 *= .6 + .55 * groove; s.brushed = mix(1., .25, gap); s.n = normalize(vec3f(.012 * sin(m.turn + 1.), 1., .012 * cos(m.turn))); }
    } else if (kind == 9.) { // black metal with rows of holes
        s.color = vec3f(.014, .013, .013); s.rough = vec2f(.42); var u = p.xz; if (abs(n0.z) > .7) { u = p.xy; } let g = u / .052; let h = vec2f(g.x + .5 * f32(i32(floor(g.y)) & 1), g.y); let hole = smoothstep(.34 + px * 20., .30, length(fract(h) - .5)); if (p.y > 1.96 || abs(n0.y) > .7) { s.color = mix(s.color, vec3f(.0006), hole); s.f0 *= 1. - hole; }
        s.glow = vec3f(1., .33, .05) * hole * .012 * heat();
    } else if (kind == 12.) { // painted steel with slots that let the heat out
        s.f0 = steel * .55; s.color = steel * .05; s.rough = vec2f(.35, .45); s.brushed = .5; s.along = vec3f(0., 0., 1.);
        if (abs(n0.x) > .7) { let u = vec2f(fract((p.z + .02) / .055) - .5, abs(abs(p.y - .605) - .20) ); let slot = smoothstep(.012 + px, .012 - px, abs(u.x) * .055) * smoothstep(.15 + px, .15 - px, u.y) * step(-1.22, p.z) * step(p.z, -.22); s.f0 *= 1. - slot; s.color *= 1. - slot; s.glow = vec3f(1., .30, .04) * slot * .02 * heat(); } }
    else if (kind == 13.) { s.color = vec3f(.2, .05, .0); s.glow = vec3f(1., .30, .03) * (.9 + 2.2 * m.pulse * step(p.y, 1.) + .8 * max(n0.z, 0.)); s.rough = vec2f(.1); }
    else { // the plates in a tube, red hot inside
        s.color = vec3f(.02); s.f0 = vec3f(.30, .28, .27); s.rough = vec2f(.4); var z = 9.; var hgt = .44; for (var i = 0; i < 4; i++) { let t = tube(i); if (abs(p.x - t.x) < abs(z)) { z = p.x - t.x; hgt = t.z; } }
        let y = (p.y - 1.945) / hgt; s.glow = vec3f(1., .27, .035) * heat() * (.018 + .85 * exp(-pow((y - .72) * 26., 2.)) + .60 * exp(-pow((y - .17) * 26., 2.)) + .55 * smoothstep(.75, .3, n0.z) * smoothstep(.2, .3, y) * smoothstep(.7, .6, y)); }
    return s;
}
fn lit_by(o: vec3f, v: vec3f, s: Look, full: bool) -> vec3f {
    var c = s.glow; let warm = vec3f(1., .40, .10);
    var from_ = array<vec3f, 3>(vec3f(-2.2, 3.7, 3.6), LAMP - vec3f(0., .25, -.3), vec3f(.02, 2.20, -.36));
    var light = array<vec3f, 3>(vec3f(1., .82, .64) * 21., warm * 7., warm * .34 * heat());
    for (var i = 0; i < select(1, 3, full); i++) {
        let to = from_[i] - o; let far = length(to); let l = to / far; let nl = dot(s.n, l); if (nl <= 0.) { continue; }
        var sh = 1.; if (i < 2) { sh = shadow(o + s.n * .008, l, far, select(.20, .11, i == 0)); } if (sh <= 0.) { continue; }
        let h = normalize(l + v); let th = dot(s.along, h); let nh = dot(s.n, h);
        // Along the lines a brushed surface is a mirror, across them it spreads.
        let fan = pow(max(1. - th * th, 0.), 110.) * pow(max(nh, 0.), 5.) * sqrt(nl) * .55; let r = max(max(s.rough.x, s.rough.y), .18);
        c += light[i] / (far * far + .06) * sh * (s.color * nl + mix(gloss(s.n, v, l, r, s.f0) * .8, s.f0 * fan, s.brushed));
    }
    // The windows light what stands before them.
    if (o.z > .0 && o.x < 1.4) { let a = vec3f(.05, .735, -.02) - o; let b = vec3f(-.14, 1.79, -.02) - o; c += (s.color + s.f0 * .10) * (vec3f(1., .46, .14) * .055 * (.6 + mood_read.all) / (.03 + dot(a, a)) * max(dot(s.n, normalize(a)) + .15, 0.) + vec3f(.03, .5, 1.) * .012 / (.02 + dot(b, b)) * max(dot(s.n, normalize(b)) + .15, 0.)); }
    let r = reflect(-v, s.n); let f = s.f0 + (max(vec3f(1. - max(s.rough.x, s.rough.y)), s.f0) - s.f0) * pow(1. - max(dot(s.n, v), 0.), 5.);
    return c + room(o, r, s.rough) * f + s.color * mix(vec3f(.02, .013, .010), vec3f(.06, .050, .048), s.n.y * .5 + .5) * 1.6;
}
fn hidden(p: vec3f, n: vec3f) -> f32 { var a = 0.; var k = 1.; for (var i = 1; i <= 4; i++) { let h = .026 * f32(i * i); a += max(h - near_(p + n * h), 0.) * k / h * .34; k *= .8; } return clamp(1. - a, 0., 1.); }
fn paint_solid(o: vec3f, d: vec3f, h: Hit, full: bool) -> vec3f {
    let p = o + d * h.far; var n: vec3f; let shown = h.kind == 5. || h.kind == 6.; if (shown) { n = vec3f(0., 0., 1.); } else if (full) { n = normal(p); } else { n = slope_(p); } let px = length(p - eye_read.at) * 2. / (eye_read.zoom * frame.size.y) * .8; let s = surface(p, h.kind, n, px);
    if (shown) { return s.glow + room(p, reflect(d, n), vec2f(.03)) * (.04 + .96 * pow(1. - max(-d.z, 0.), 5.)); }
    var c = lit_by(p, -d, s, full); if (full) { c = s.glow + (c - s.glow) * hidden(p, n); }
    return c;
}
/// The glass of the tubes, over what stands in them.
struct Glass { c: vec3f, pass_: f32, far: f32 }
fn glass(o: vec3f, d: vec3f, far: f32) -> Glass {
    let iv = 1. / d; let ba = (vec3f(-.77, 1.95, -.65) - o) * iv; let bb_ = (vec3f(.83, 2.42, -.35) - o) * iv; let b0 = min(ba, bb_); let b1 = max(ba, bb_);
    if (max(b0.x, max(b0.y, b0.z)) > min(b1.x, min(b1.y, b1.z))) { return Glass(vec3f(0.), 1., far); }
    var c = vec3f(0.); var pass_ = 1.; var near = far;
    for (var i = 0; i < 4; i++) {
        let t = tube(i); let q = o - vec3f(t.x, 1.96, -.50); let r = t.y; let top = t.z - r; let b = dot(q.xz, d.xz); let a = dot(d.xz, d.xz); let e = b * b - a * (dot(q.xz, q.xz) - r * r); var hit = 1e3; var n = vec3f(0.);
        if (e > 0.) { let k = (-b - sqrt(e)) / a; let y = q.y + d.y * k; if (k > 0. && y > 0. && y < top) { hit = k; n = vec3f(q.x + d.x * k, 0., q.z + d.z * k) / r; } }
        let w = q - vec3f(0., top, 0.); let bb = dot(w, d); let ee = bb * bb - dot(w, w) + r * r; if (ee > 0.) { let k = -bb - sqrt(ee); let y = w.y + d.y * k; if (k > 0. && y >= 0. && k < hit) { hit = k; n = (w + d * k) / r; } }
        if (hit > far) { continue; } near = min(near, hit);
        let p = o + d * hit; let f = .05 + .95 * pow(1. - max(-dot(d, n), 0.), 4.); let silver = smoothstep(.55, .95, n.y) * .75; let edge = pow(1. - max(-dot(d, n), 0.), 2.);
        // Hot air inside: the wires light the whole bulb.
        let y = (p.y - 1.96) / t.z; let mid = dot(n, -d); pass_ *= (1. - silver) * (1. - .35 * edge);
        c = c * (1. - silver) + room(p, reflect(d, n), vec2f(.05)) * (f * 2.6 + silver * 1.1) + vec3f(.10, .075, .06) * edge * edge * .5 + vec3f(1., .30, .05) * heat() * (.028 * mid * mid * exp(-pow((y - .45) * 2.2, 2.)) + .075 * edge * smoothstep(1., .2, y));
    }
    return Glass(c, pass_, near);
}
/// The dark room behind, out of focus: a loudspeaker, a plant, an armchair and a desk lamp.
fn behind(o: vec3f, d: vec3f) -> vec4f {
    let t = (-3.3 - o.z) / min(d.z, -.001); let p = o + d * t; if (d.z > -.01) { return vec4f(.004, .003, .003, 40.); }
    let glow = vec3f(1., .42, .12); let l = p.xy - vec2f(LAMP.x, LAMP.y - .1); var c = vec3f(.010, .0085, .0095) * (.7 + .5 * noise2(p.xy * vec2f(3., .4))) + glow * .050 / (1. + dot(l, l) * 1.3);
    let q = p.xy - vec2f(2.05, 1.15); let s = rect(q, vec2f(.62, 1.15), .03);
    if (s < 0.) { c = vec3f(.0045, .0042, .0045) + glow * .010; if (abs(q.x) > .54) { c = vec3f(.018, .008, .005) * (.6 + glow * 1.2); } let w = length(q - vec2f(0., -.35)); let h = length(q - vec2f(0., .55)); c += vec3f(.030, .024, .024) * (smoothstep(.04, .0, abs(w - .40)) + smoothstep(.03, 0., abs(h - .17)) + .5 * smoothstep(.10, .0, w) + .35 * smoothstep(.36, .20, w) * (.5 + q.y + .35)); }
    let arm = min(rect(p.xy - vec2f(5.1, .55), vec2f(.95, .75), .22), rect(p.xy - vec2f(5.1, .05), vec2f(1.30, .72), .18)); if (arm < 0.) { let b = p.xy - vec2f(5., .75); c = vec3f(.055, .017, .008) * (.16 + .9 * smoothstep(-.5, .6, b.y) * (.4 + .5 * noise2(p.xy * 3.))) * (.4 + 1.1 / (1. + dot(l, l) * .6)); }
    for (var i = 0; i < 15; i++) { // leaves
        let a = -1.3 + f32(i) * .19 + .3 * (hash(i, 3) - .5); let far = .45 + .85 * hash(i, 5); let at = vec2f(3.30, 1.55) + vec2f(sin(a), cos(a) * .85) * far; let u = turn2(p.xy - at, a + .5 * (hash(i, 7) - .3)); let leaf = length(u * vec2f(1., .36)) - .115 * (1. - .35 * clamp(u.y * 2., -1., 1.));
        if (leaf < 0.) { let vein = smoothstep(.012, .0, abs(u.x)); c = vec3f(.004, .011, .005) * (.5 + 1.1 * hash(i, 9)) + glow * vec3f(.35, .5, .12) * .10 / (1. + dot(at - vec2f(LAMP.x, LAMP.y), at - vec2f(LAMP.x, LAMP.y)) * 1.1) * (.3 + smoothstep(-.10, .10, u.x)) + vec3f(.010, .016, .008) * vein; } }
    let shade = max(length(l * vec2f(1., 1.15) - vec2f(0., .02)) - .46, -(l.y + .02)); if (shade < 0.) { c = vec3f(.012, .007, .005) + glow * .10 * smoothstep(-.12, .0, shade) * step(l.x, .1); } if (abs(l.x - .12) < .018 && l.y < 0.) { c = vec3f(.10, .045, .015); }
    let bulb = length((l - vec2f(0., -.035)) * vec2f(1., 6.)) - .43; c += glow * 5.5 * smoothstep(.05, -.08, bulb);
    return vec4f(c, t);
}
/// Records in the open part under the shelf.
fn sleeves(o: vec3f, d: vec3f) -> vec4f {
    let t = (.36 - o.z) / d.z; let p = o + d * t; if (p.y > -.13 || t < 0.) { let k = (.58 - o.z) / d.z; let e = o + d * k; let q = wood_at(vec3f(e.x, e.y, .58), vec3f(0., 0., 1.)); return vec4f(walnut(q) * (.10 + .30 * smoothstep(-.14, .0, e.y)) + vec3f(.05, .025, .012) * smoothstep(-.014, -.004, e.y), k); }
    let x = p.x / .044; let i = i32(floor(x)); let f = fract(x) - .5; let k = hash(i, 21); let tall = -.22 - .05 * hash(i, 23); if (abs(fract(p.x / 1.9 + .22) - .5) > .478) { return vec4f(walnut(wood_at(p, vec3f(1., 0., 0.))) * .12, t); }
    if (p.y > tall) { return vec4f(.0015, .001, .001, t); }
    var tint = array<vec3f, 6>(vec3f(.30, .24, .17), vec3f(.05, .045, .045), vec3f(.26, .06, .03), vec3f(.05, .09, .12), vec3f(.36, .22, .08), vec3f(.13, .12, .11)); let c = tint[i32(k * 5.99)] * (1. - 1.6 * f * f) * smoothstep(.5, .40, abs(f)) * (.65 + .5 * step(.5, noise2(vec2f(f32(i) * 9., p.y * 60.))));
    return vec4f(c * .15 * smoothstep(-1.2, -.1, p.y) * (vec3f(1., .75, .52)), t);
}
fn shelf_normal(p: vec3f) -> vec3f { return normalize(vec3f((noise2(p.xz * vec2f(3., 24.)) - .5) * .010, 1., (noise2(p.xz * vec2f(3., 24.) + 5.) - .5) * .014)); }
/// What the shelf mirrors, in half size: polished wood is never quite sharp.
@fragment fn mirror(@builtin(position) at: vec4f) -> @location(0) vec4f {
    let o = eye_read.at; let d = ray(at.xy / ceil(frame.size * .5)); let down = -o.y / d.y; let p = o + d * down; if (d.y > 0. || p.z > .64 || p.z < -3.3) { return vec4f(0.); }
    if (near_(o + d * down * .97) < -.03) { return vec4f(0.); }
    let r = reflect(d, shelf_normal(p)); let up = meet(p, r, 32); if (up.far > 100.) { return vec4f(0.); }
    return vec4f(max(paint_solid(p, r, up, false) - room(p, r, vec2f(.45)), vec3f(-.2)), 1.);
}
@fragment fn paint(@builtin(position) at: vec4f) -> @location(0) vec4f {
    let o = eye_read.at; let d = ray(at.xy / frame.size); let h = meet(o, d, 72); var out = vec4f(0.);
    if (h.far < 100.) { out = vec4f(paint_solid(o, d, h, true), h.far); }
    else {
        let down = -o.y / d.y; let p = o + d * down; if (d.y > 0. || p.z < -3.3) { out = behind(o, d); }
        else if (p.z > .58) { out = sleeves(o, d); }
        else {
            // The shelf: polished walnut that mirrors the stack.
            let px = down * 2. / (eye_read.zoom * frame.size.y) / max(-d.y, .06); var t = vec3f(0.); for (var i = 0; i < 4; i++) { t += wood_at(vec3f(p.x, 0., p.z + px * (f32(i) - 1.5) * .3), vec3f(0., 1., 0.)) / 4.; }
            var s: Look; s.color = walnut(t); let g = dot(t, vec3f(.33)); s.n = shelf_normal(p); s.f0 = vec3f(.045); s.rough = vec2f(.36 + .20 * g); s.brushed = 0.; s.along = vec3f(1., 0., 0.); s.glow = vec3f(0.);
            var c = lit_by(vec3f(p.x, .001, p.z), -d, s, true); let r = reflect(d, s.n); let f = .05 + .95 * pow(1. - max(-dot(d, s.n), 0.), 5.); let m = textureSampleLevel(mirrored, linear, at.xy / frame.size, 0.); c += (m.rgb * .85 + vec3f(.010, .008, .008) * (1. - m.a)) * f;
            c = max(c, vec3f(0.)) * mix(.22, 1., smoothstep(.0, .16, near_(vec3f(p.x, .06, p.z)))); out = vec4f(c * mix(1., .6, smoothstep(-1.6, -3., p.z)), down);
        }
    }
    let g = glass(o, d, out.w); return vec4f(out.rgb * g.pass_ + g.c, g.far);
}
// --- edges and lens ---
fn luma(c: vec3f) -> f32 { let l = dot(c, vec3f(.3, .6, .1)); return l / (1. + l); }
@fragment fn smooth_edges(@builtin(position) at: vec4f) -> @location(0) vec4f {
    let px = 1. / frame.size; let uv = at.xy * px;
    var m = textureSampleLevel(solid, linear, uv, 0.).rgb;
    // A lone bright dot among darker neighbours is only a mirror too small for this picture.
    let q0 = textureSampleLevel(solid, linear, uv + px * vec2f(1.5, .5), 0.).rgb; let q1 = textureSampleLevel(solid, linear, uv + px * vec2f(-.5, 1.5), 0.).rgb;
    let q2 = textureSampleLevel(solid, linear, uv + px * vec2f(-1.5, -.5), 0.).rgb; let q3 = textureSampleLevel(solid, linear, uv + px * vec2f(.5, -1.5), 0.).rgb;
    m = min(m, max(max(q0, q1), max(q2, q3)) * 1.05);
    let a = luma(textureSampleLevel(solid, linear, uv + px * vec2f(-1., -1.), 0.).rgb); let b = luma(textureSampleLevel(solid, linear, uv + px * vec2f(1., -1.), 0.).rgb);
    let c = luma(textureSampleLevel(solid, linear, uv + px * vec2f(-1., 1.), 0.).rgb); let d = luma(textureSampleLevel(solid, linear, uv + px * vec2f(1., 1.), 0.).rgb);
    let e = luma(m); let low = min(e, min(min(a, b), min(c, d))); let high = max(e, max(max(a, b), max(c, d)));
    if (high - low < .05) { return vec4f(m, 1.); }
    var way = vec2f(-((a + b) - (c + d)), (a + c) - (b + d));
    way = clamp(way / (min(abs(way.x), abs(way.y)) + .02), vec2f(-6.), vec2f(6.)) * px;
    let near = .5 * (textureSampleLevel(solid, linear, uv - way / 6., 0.).rgb + textureSampleLevel(solid, linear, uv + way / 6., 0.).rgb);
    let wide = near * .5 + .25 * (textureSampleLevel(solid, linear, uv - way * .5, 0.).rgb + textureSampleLevel(solid, linear, uv + way * .5, 0.).rgb);
    let l = luma(wide);
    return vec4f(select(wide, near, l < low || l > high), 1.);
}
/// How far out of focus something at distance d is, in parts of the picture's height.
fn unsharp(d: f32) -> f32 { let c = eye_read; return clamp(c.blur * abs(1. / c.focus - 1. / max(d, .05)) - .0008, 0., .030); }
@fragment fn lens(@builtin(position) at: vec4f) -> @location(0) vec4f {
    let uv = at.xy / frame.size; let own = textureLoad(solid, vec2i(at.xy), 0).a; let size = unsharp(own);
    let ratio = vec2f(frame.size.y / frame.size.x, 1.); let first = textureSampleLevel(sharp, linear, uv, 0.).rgb;
    let spin = fract(52.9829189 * fract(dot(at.xy, vec2f(.06711056, .00583715)))) * 6.2832;
    // Anything near may spread over this point, so look as far as the widest blur; few looks where all is sharp.
    var widest = size; for (var i = 0; i < 6; i++) { let a = f32(i) * 1.0472 + spin; widest = max(widest, unsharp(textureSampleLevel(solid, linear, uv + vec2f(cos(a), sin(a)) * .012 * ratio, 0.).a)); }
    if (widest * frame.size.y < .8) { return vec4f(first, 1.); }
    var sum = first; var all_ = 1.; let looks = 17;
    for (var i = 1; i <= looks; i++) {
        let r = sqrt(f32(i) / f32(looks)) * widest; let a = f32(i) * 2.399963 + spin; let q = uv + vec2f(cos(a), sin(a)) * r * ratio;
        let d = textureSampleLevel(solid, linear, q, 0.).a; var w = unsharp(d); if (d > own + .1) { w = min(w, size); }
        let k = smoothstep(r - .0015, r + .0005, w); sum += min(textureSampleLevel(sharp, linear, q, 0.).rgb, vec3f(6.)) * k; all_ += k;
    }
    return vec4f(sum / all_, 1.);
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
