// An old table radio in the evening. Its cabinet, cloth, dial, knobs and lamp are solids met by rays; only the woods
// and the cloth are pictures. The needle and the green eye follow the loudness, the dial is lit by the spectrum all round, and the
// cloth trembles with the bass. The front of the cabinet is at z = 0, the table at y = 0.
const PI = 3.14159265;
const LAMP = vec3f(2.28, 0., -.78);
const SHADE = vec3f(2.28, 2.28, -.78);
// Every place is measured from a straight front and a straight side view of the approved picture.
const DIAL = vec2f(.7695, 1.149);
const TICKS = vec2f(.7664, 1.134);
const HUB = vec2f(.7765, 1.038);
const EYE = vec2f(.111, 1.229);
const CLOTH = vec2f(-.636, 1.183);
const STRAW = vec3f(.80, .86, 1.05);
const DEEP = 1.467; // from the front to the back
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
@group(1) @binding(4) var solid: texture_2d<f32>;
@group(1) @binding(5) var sharp: texture_2d<f32>;
@group(1) @binding(6) var wood: texture_2d<f32>;
@group(1) @binding(7) var roll: texture_2d<f32>;
@group(1) @binding(8) var flank: texture_2d<f32>;
@group(1) @binding(9) var worn: texture_2d<f32>;
@group(1) @binding(10) var cloth: texture_2d<f32>;
@group(1) @binding(11) var planks: texture_2d<f32>;
@group(1) @binding(12) var tiled: sampler;
@group(1) @binding(13) var form: texture_3d<f32>;
@group(1) @binding(14) var form_next: texture_storage_3d<rgba16float, write>;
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
    let near = pow(.5 - .5 * cos(t * .079), 2.); let side = -.60 + .17 * sin(t * .053);
    let wide = max(1., 1.45 * frame.size.y / frame.size.x);
    let far = mix(4.75, 3.75, near) * wide;
    let aim = mix(vec3f(.12, .98, -.50), vec3f(.18, 1.0, -.10), near);
    let at = aim + normalize(vec3f(sin(side), .10 + .09 * sin(t * .067 + 1.), cos(side))) * far;
    var c = look(at, aim, 3.05, .012 * sin(t * .09)); c.blur = .030; return c;
}
@compute @workgroup_size(1) fn listen() {
    let dt = clamp(frame.motion.x, 0., .05); var m = hear(mood, dt);
    // The needle has weight; the eye has none.
    let want = clamp(.06 + 1.05 * (m.bass * .55 + m.mid * .75), 0., 1.); m.right += ((want - m.left) * 95. - m.right * 10.) * dt; m.left += m.right * dt;
    m.spare = ease(m.spare, clamp(.12 + .85 * m.mid + .5 * m.pulse + .4 * m.high, 0., 1.), 40., 9., dt);
    m.turn += dt * (.2 + m.all);
    mood = m; eye = camera();
}
/// Where the needle points: 0 is up.
fn turned() -> f32 { return mood_read.left * 3.4 - 1.7; }
/// The needle always ends just inside the scale.
fn needle_long(a: f32) -> f32 { let q = HUB - DIAL; let b = q.x * sin(a) + q.y * cos(a); return -b + sqrt(b * b - dot(q, q) + .400 * .400); }
/// The outline of the cabinet; its shoulders are a little higher than wide.
fn face(p: vec2f) -> f32 {
    let k = .89; let q = vec2f(abs(p.x) - 1.5, (p.y - 1.896) * k) + .485; let m = max(q, vec2f(0.)); let l = length(m);
    if (l > .001) { return (l - .485) / length(m / l * vec2f(1., k)); } return max(q.x - .485, (q.y - .485) / k);
}
/// The front board, set into the rolled edge.
fn board(p: vec2f) -> f32 { return rect(p - vec2f(.032, .60), vec2f(1.289, 1.132), .38); }
/// The opening for the cloth: its outer upper corner follows the arch.
fn opening(p: vec2f) -> f32 { let q = p - CLOTH; return rect(q, vec2f(.547, .494), select(.095, .205, q.x < 0. && q.y > 0.)); }
/// How far from the middle of the dial, which is a hair higher than wide.
fn around(p: vec2f) -> f32 { return length((p - DIAL) * vec2f(1.018, .98)); }
fn blend_max(a: f32, b: f32, k: f32) -> f32 { return -blend(-a, -b, k); }
/// A bakelite knob: a flange, a ribbed ring and a domed cap. size: flange, ribs, cap; deep: ring, cap.
fn knob(p: vec3f, size: vec3f, deep: vec2f, a: f32) -> f32 {
    let q = length(p.xy); let ang = atan2(p.y, p.x) + a;
    var d = thick(q - size.x, p.z - .004, .020, .014);
    d = min(d, thick(q - size.x * .90, p.z - .018, .014, .008));
    let rib = .07 * size.y * (abs(fract(ang / (2. * PI) * 30.) - .5) - .25);
    d = min(d, thick(q - size.y - rib, p.z - deep.x * .5, deep.x * .5, .010));
    let high = deep.y - deep.x; let dome = length(vec3f(p.xy, (p.z - deep.x) * size.z / high)) - size.z;
    return min(d, dome * min(high / size.z * 1.6, 1.)) * .85;
}
/// Distance and material: 1 wood, 2 cloth, 3 brass, 4 bakelite, 5 dial, 6 eye, 9 feet.
fn radio(p: vec3f) -> vec2f {
    let f = face(p.xy); let b = board(p.xy);
    let body = max(thick(f, p.z + DEEP * .5, DEEP * .5, select(.05, .19, p.z > -.7)), .15 - p.y);
    var d = vec2f(max(body, .0065 - length(vec2f(f, p.z + .188))), select(1., 11., p.z < -.188)); // a seam behind the rolled edge
    let shell = body;
    // The plinth, in two steps, and its feet.
    let q3 = p.xz + vec2f(0., DEEP * .5 - .02); let plan = rect(q3, vec2f(1.529, DEEP * .5 + .025), .11);
    let foot = min(thick(plan, p.y - .1395, .0495, .024), thick(plan + .016, p.y - .203, .019, .012)); if (foot < d.x) { d = vec2f(foot, 12.); }
    let legs = min(thick(rect(vec2f(abs(p.x) - 1.2335, abs(p.z + .7415) - .5485), vec2f(.2065, .165), .05), p.y - .05, .05, .028), box(vec3f(p.x, p.y - .10, p.z + .74), vec3f(1.42, .050, .66), .01)); if (legs < d.x) { d = vec2f(legs, 9.); }
    // Three bakelite fins are bent round each corner.
    if (abs(p.x) > 1.15) {
        let k = min(abs(p.y - 1.056), min(abs(p.y - 1.181), abs(p.y - .929)));
        let fin = blend_max(blend_max(length(vec2f(max(shell, 0.), max(k - .004, 0.))) - .0235, select(1.237, 1.297, p.x > 0.) - abs(p.x), .02), -.544 - p.z, .02); if (fin < d.x) { d = vec2f(fin, 4.); }
    }
    if (p.z < -.20) { return d; }
    d.x = max(d.x, .0095 - length(vec2f(b, p.z)));
    // The openings.
    let c = opening(p.xy); let w = rect(p.xy - EYE, vec2f(.111, .300), .111); let r = around(p.xy);
    let lip = length(vec2f(c - .024, (p.z + .010) * 1.15)) - .025; d.x = blend(d.x, lip, .006);   // no more than a thin round edge
    d.x = blend_max(d.x, -max(c, -.060 - p.z), .008);
    let plate = thick(rect(p.xy - vec2f(.106, 1.225), vec2f(.141, .333), .03), p.z, .008, .005); if (plate < d.x) { d = vec2f(plate, 1.); }
    d.x = max(d.x, -max(w, -.055 - p.z)); d.x = max(d.x, -max(r - .45, -.035 - p.z));
    if (p.z + .040 < d.x && c < .02) { d = vec2f(p.z + .040, 2.); }
    if (p.z + .045 < d.x && w < .02) { d = vec2f(p.z + .045, 6.); }
    if (p.z + .018 < d.x && r < .47) { d = vec2f(p.z + .018, 5.); }
    var brass = length(vec2f(w - .0135, p.z - .012)) - .0150;
    brass = min(brass, length(vec2f(r - .4885, (p.z - .006) * .95)) - .0315);
    brass = min(brass, length(vec2f(r - .4505, p.z + .004)) - .0085);
    let strip = max(abs(p.x - .032) - 1.283, 0.); brass = min(brass, length(vec3f(strip, min(abs(p.y - .614), abs(p.y - .573)), p.z)) - .0068);
    // The hub of the needle sits lower than the middle of the dial.
    let h = length(p.xy - HUB); brass = min(brass, min(thick(h - .078, p.z - .010, .026, .012), thick(h - .062, p.z - .025, .018, .010)));
    if (brass < d.x) { d = vec2f(brass, 3.); }
    let a = turned();
    if (p.y < .80) {
        let v = mood_read.turn; let small = vec3f(.135, .108, .092);
        let k = min(knob(vec3f(p.xy - vec2f(-.378, .438), p.z), small, vec2f(.062, .096), sin(v * .13) * 2.), min(knob(vec3f(p.xy - vec2f(.2055, .549), p.z), vec3f(.220, .176, .153), vec2f(.102, .160), a * .5), knob(vec3f(p.xy - vec2f(.865, .448), p.z), small, vec2f(.062, .096), sin(v * .09 + 2.) * 2.)));
        if (k < d.x) { d = vec2f(k, 4.); }
    }
    return d;
}
fn normal(p: vec3f) -> vec3f {
    let e = vec2f(.0011, -.0011);
    return normalize(e.xyy * radio(p + e.xyy).x + e.yyx * radio(p + e.yyx).x + e.yxy * radio(p + e.yxy).x + e.xxx * radio(p + e.xxx).x);
}
// Its distances, worked out once in cells of 2 cm: enough for shadows and for the way up to it.
const LOW = vec3f(-1.65, -.04, -1.60); const SIZE = vec3f(3.30, 2.02, 1.86);
@compute @workgroup_size(4, 4, 4) fn bake(@builtin(global_invocation_id) id: vec3u) { let n = vec3f(textureDimensions(form_next)); textureStore(form_next, id, vec4f(radio(LOW + (vec3f(id) + .5) / n * SIZE).x, 0., 0., 0.)); }
fn near_(p: vec3f) -> f32 { return textureSampleLevel(form, linear, (p - LOW) / SIZE, 0.).x; }
fn slope_(p: vec3f) -> vec3f { let e = vec2f(.02, -.02); return normalize(e.xyy * near_(p + e.xyy) + e.yyx * near_(p + e.yyx) + e.yxy * near_(p + e.yxy) + e.xxx * near_(p + e.xxx)); }
/// The part of a ray inside the box round the radio.
fn inside(o: vec3f, d: vec3f) -> vec2f {
    let i = 1. / d; let a = (vec3f(-1.54, 0., -1.50) - o) * i; let b = (vec3f(1.54, 1.91, .20) - o) * i; let n = min(a, b); let f = max(a, b);
    return vec2f(max(max(n.x, max(n.y, n.z)), 0.), min(f.x, min(f.y, f.z)));
}
struct Hit { far: f32, kind: f32 }
fn meet(o: vec3f, d: vec3f, steps: i32) -> Hit {
    let b = inside(o, d); if (b.x > b.y) { return Hit(1e3, 0.); }
    var t = b.x;
    for (var i = 0; i < steps && t < b.y; i++) { let g = near_(o + d * t); if (g > .05) { t += g - .022; continue; } let q = radio(o + d * t); if (q.x < .0004 * (1. + t)) { return Hit(t, q.y); } t += q.x * .95; }
    return Hit(1e3, 0.);
}
fn shadow(o: vec3f, l: vec3f, far: f32, size: f32) -> f32 {
    let b = inside(o, l); if (b.x > b.y) { return 1.; }
    var t = max(b.x, .02); var s = 1.;
    for (var i = 0; i < 18 && t < min(b.y, far); i++) { let d = near_(o + l * t) ; s = min(s, .5 + .5 * d / (size * t)); if (s < 0.) { return 0.; } t += clamp(d, .02, .25); }
    s = max(s, 0.); return s * s * (3. - 2. * s);
}
/// The lamp: a turned brass foot, a cloth shade and its fringe. 3 brass, 7 shade, 8 fringe.
fn lamp_shape(p: vec3f) -> vec2f {
    let r = length(p.xz); let y = p.y;
    let foot = .040 + .50 * smoothstep(.085, .060, y) + .40 * smoothstep(.16, .10, y) + .22 * exp(-pow((y - .16) * 9., 2.)) + .085 * exp(-pow((y - .52) * 5., 2.)) + .055 * exp(-pow((y - .80) * 16., 2.)) + .045 * exp(-pow((y - 1.02) * 24., 2.)) + .05 * exp(-pow((y - 1.55) * 6., 2.));
    var d = vec2f(max((r - foot) * .42, max(y - 2.0, -.01 - y)), 3.);
    let a = atan2(p.z, p.x); let panel = .012 * abs(sin(a * 5.));
    let cone = mix(.70, .34, clamp((y - 1.80) / 1.05, 0., 1.)); let shade = max(abs(r - cone - panel) - .008, abs(y - 2.325) - .525) * .8; if (shade < d.x) { d = vec2f(shade, 7.); }
    let band = length(vec2f(r - .715, (y - 1.80) * .7)) - .022; if (band < d.x) { d = vec2f(band, 9.); }
    let fringe = max(abs(r - .705) - .010, abs(y - 1.70) - .10) * .8; if (fringe < d.x) { d = vec2f(fringe, 8.); }
    return d;
}
fn meet_lamp(o: vec3f, d: vec3f) -> Hit {
    let q = o - LAMP; let b = dot(q.xz, d.xz); let f = dot(d.xz, d.xz); let e = b * b - f * (dot(q.xz, q.xz) - .60); if (e < 0.) { return Hit(1e3, 0.); }
    var t = max((-b - sqrt(e)) / f, 0.); let end = (-b + sqrt(e)) / f;
    for (var i = 0; i < 48 && t < end; i++) {
        let p = q + d * t; let s = lamp_shape(p); if (s.x < .0015) {
            // Between the threads of the fringe one can look through.
            if (s.y == 8.) { let a = atan2(p.z, p.x) * 34.; let gap = abs(fract(a + .15 * sin(p.y * 20. + floor(a))) - .5); let knot = smoothstep(.02, .0, abs(p.y - 1.73)); if (gap > .30 + .2 * knot) { t += .03; continue; } }
            return Hit(t, s.y); }
        t += s.x;
    }
    return Hit(1e3, 0.);
}
fn warm() -> vec3f { return vec3f(1., .50, .17) * (.92 + .10 * mood_read.slow + .05 * mood_read.pulse); }
fn dial_glow() -> f32 { return .62 + .75 * mood_read.bass + .25 * mood_read.pulse; }
/// What a polished surface sees of the room.
fn room(o: vec3f, r: vec3f, rough: f32) -> vec3f {
    // The shade of the lamp.
    let to = SHADE - o; let far = length(to); let w = acos(clamp(dot(r, to / far), -1., 1.)); let size = .52 / far;
    var c = warm() * 2.6 * smoothstep(size * (1. + rough * 2.) + rough * .30 + .02, size * (1. - rough) , w) / (1. + rough * 3.);
    // A second lamp in the room, behind the listener, and the window with the moon.
    let v = r - vec3f(0., 0., 0.); let soft = .04 + rough * .5;
    c += vec3f(1., .62, .34) * .55 * smoothstep(soft, -soft * .3, abs(v.x - .55) - .16) * smoothstep(soft, -soft * .3, abs(v.y - .50) - .13) * smoothstep(0., .2, v.z);
    c += vec3f(.30, .46, .85) * .60 * smoothstep(soft, -soft * .3, abs(v.x + .70) - .15) * smoothstep(soft, -soft * .3, abs(v.y - .42) - .22) * (1. - .8 * smoothstep(.02, .0, abs(v.x + .70) - .008) * step(rough, .3));
    return c + mix(vec3f(.016, .009, .006), vec3f(.030, .020, .016), smoothstep(-.3, .8, r.y));
}
/// The colour a surface needs so that, lit and seen through the film curve, it looks like its picture. light: what falls on it.
fn as_seen(t: vec3f, light: vec3f) -> vec3f {
    let y = pow(t, vec3f(2.2)); let a = 2.51 - 2.43 * y; let b = .03 - .59 * y;
    return (sqrt(b * b + .56 * a * y) - b) / (2. * a) / light;
}
/// Laid on from every side the surface faces, one running into the next along the rolled edge.
fn wood_at(p: vec3f, n: vec3f, kind: f32) -> vec3f {
    if (kind == 9. || kind == 12.) { var q = p.xz; if (abs(n.z) > .6) { q = p.xy; } else if (abs(n.x) > .6) { q = p.zy; } return textureSampleLevel(worn, tiled, q * .75 + .3, 0.).rgb; }
    if (kind == 11.) { var q = p.zy; if (abs(n.y) > .75) { q = vec2f(p.z, 1.9 + p.x); } return textureSampleLevel(flank, tiled, vec2f(q.x, -q.y) * .60 + vec2f(.02, .15), 0.).rgb; }
    if (board(p.xy) > 0. && p.y > .23) {
        // On the rolled edge the grain runs across it, all along the arch.
        let q = vec2f(abs(p.x) - 1.015, p.y - 1.351); var along_ = p.y; if (q.y > 0.) { along_ = 1.351 + .515 * atan2(q.y, max(q.x, 0.)); if (q.x < 0.) { along_ = 2.160 - q.x; } }
        return textureSampleLevel(roll, tiled, vec2f(face(p.xy) - p.z, along_ + select(0., .37, p.x > 0.) * step(0., q.x)) * .62, 0.).rgb;
    }
    var w = pow(abs(n), vec3f(6.)); w /= w.x + w.y + w.z; var c = vec3f(0.); var all_ = 0.;
    if (w.z > .02) { c += w.z * textureSampleLevel(wood, tiled, p.xy * .50 + vec2f(.02, .1), 0.).rgb; all_ += w.z; }
    if (w.x > .02) { c += w.x * textureSampleLevel(wood, tiled, p.zy * .50 + vec2f(.3, .5), 0.).rgb; all_ += w.x; }
    if (w.y > .02) { c += w.y * textureSampleLevel(wood, tiled, p.xz * .50 + vec2f(.6, .2), 0.).rgb; all_ += w.y; }
    return c / all_;
}
/// The cloth and how high its straws stand, which is how light they are.
fn cloth_at(p: vec2f) -> vec3f { return textureSampleLevel(cloth, tiled, vec2f(p.x, -p.y) / .76 + .5, 0.).rgb; }
struct Look { color: vec3f, n: vec3f, rough: f32, f0: vec3f, glow: vec3f }
fn surface(p: vec3f, kind: f32, n0: vec3f, pixel: f32) -> Look {
    var s: Look; s.n = n0; s.f0 = vec3f(.045); s.glow = vec3f(0.); let m = mood_read;
    if (kind == 1. || kind == 9. || kind == 11. || kind == 12.) {
        let t = wood_at(p, n0, kind); let g = dot(t, vec3f(.333));
        s.color = as_seen(t, select(vec3f(.41, .37, .31), vec3f(.38, .43, .40), kind == 11.)); if (kind == 9.) { s.color *= 1.6; }
        let wear = noise2(p.xy * 9. + p.z * 7.) * .6 + noise2(p.xy * 41. + p.z * 31.) * .4;
        let e = 2.4 / 1024.; let bump = vec2f(dot(wood_at(p + vec3f(e, 0., e), n0, kind) - t, vec3f(.33)), dot(wood_at(p + vec3f(0., e, 0.), n0, kind) - t, vec3f(.33)));
        s.n = normalize(n0 + vec3f(bump, 0.) * .22 + (vec3f(noise2(p.xy * 5. + p.z * 3.), noise2(p.yx * 5. + 3. + p.z * 3.), .5) - .5) * .018); s.rough = .22 + .14 * wear + .25 * smoothstep(.2, .45, g);
    } else if (kind == 2.) {
        let q = p.xy - CLOTH; let e = .0022; let t = cloth_at(q); let h = dot(t, vec3f(.333));
        // Rings run out from the loudspeaker behind it.
        let far = length(q); let ring = sin(far * 34. - m.turn * 16.) * m.bass * exp(-far * 2.4);
        let g = vec2f(dot(cloth_at(q + vec2f(e, 0.)), vec3f(.333)) - h, dot(cloth_at(q + vec2f(0., e)), vec3f(.333)) - h);
        s.n = normalize(vec3f(-g * 2.2 * (1. - smoothstep(.004, .012, pixel)) - q / max(far, .02) * ring * .22, 1.));
        s.color = pow(t, vec3f(2.2)) * STRAW; s.rough = .55; s.f0 = vec3f(.03);
        s.glow = vec3f(1., .42, .10) * smoothstep(.22, .05, h) * .06 * m.bass * exp(-far * far * 3.);
    } else if (kind == 3.) {
        let tarnish = noise2(p.xy * 11.) * .6 + noise2(p.xy * 47.) * .4; s.color = vec3f(0.); s.f0 = mix(vec3f(1.20, .80, .34), vec3f(.50, .30, .12), smoothstep(.35, .75, tarnish)); s.rough = .24 + .22 * tarnish; s.color = vec3f(.055, .032, .010);
    } else if (kind == 4.) {
        // Bakelite, chipped here and there.
        let t = noise2(p.xy * 23. + p.z * 11.); var q = p.xy; if (abs(n0.z) < .5) { q = p.zy; } let chip = smoothstep(.10, .30, textureSampleLevel(worn, tiled, q * 1.7, 0.).r - .16);
        s.color = mix(vec3f(.024, .0062, .0026) * (.6 + t), vec3f(.36, .10, .018), chip); s.rough = .17 + .12 * t + .4 * chip; s.f0 = vec3f(.055); }
    else if (kind == 10.) { s.color = vec3f(.004, .003, .002); s.rough = .8; s.f0 = vec3f(.004); }
    else if (kind == 5.) {
        // Brushed round the hub and lit from behind, more where its part of the sound is loud; the scale is printed on it.
        let q = p.xy - TICKS; let r = length(q); let a = atan2(q.x, q.y); let u = p.xy - HUB; let ua = atan2(u.x, u.y); let on = dial_glow(); let rim = around(p.xy);
        let part = clamp((a + 2.45) / 4.9, 0., 1.); let loud = part_of(part) * smoothstep(2.62, 2.4, abs(a));
        let sheen = .5 + .5 * cos(2. * ua + .5); let brushed = .90 + .10 * noise2(vec2f(ua * 42., length(u) * 2.)) + .07 * noise2(vec2f(ua * 140., 3.));
        var c = mix(vec3f(1.15, .135, .006), vec3f(1.40, .27, .030), sheen * exp(-dot(u, u) * 5.)) * brushed;
        c = mix(c, vec3f(.72, .080, .004), smoothstep(.29, .450, rim) * .75) * on;
        c += vec3f(1., .24, .02) * loud * .55 * smoothstep(.12, .40, r);
        // Thirteen long marks, five short ones between each two, and a fine line under them.
        let px = pixel * .7; let k = (a + 2.409) / 4.818 * 90.; let i = round(k); let w = abs(k - i) * 4.818 / 90. * r; let big = i32(i) % 5 == 0; var ink = 0.;
        if (i >= 0. && i <= 90.) { let ends = select(vec2f(.3245, .3430), vec2f(select(.322, .300, i32(i) % 45 == 0), .403), big); let wide = select(.0011, .0019, big); ink = smoothstep(wide + px, wide - px * .2, w) * smoothstep(ends.x - px, ends.x + px, r) * smoothstep(ends.y + px, ends.y - px, r); }
        ink = max(ink, .8 * smoothstep(.0014 + px, .0012, abs(r - .3245)) * smoothstep(1.42, 1.38, abs(a)));
        // The needle's shadow.
        let n = turn2(u - vec2f(.012, -.016), -turned()); let sh = smoothstep(.018, .004, abs(n.x)) * smoothstep(-.02, .02, n.y) * smoothstep(.0, -.03, n.y - needle_long(turned()));
        s.color = vec3f(.10, .045, .008) * (1. - ink); s.glow = c * (1. - .95 * ink) * (1. - .45 * sh); s.rough = .6;
        s.n = normalize(vec3f(u * .30, 1.));
    } else {
        // The eye: a green fan in a glass tube, wider when it is louder.
        let q = p.xy - EYE; s.color = vec3f(.006); s.rough = .5; s.glow = vec3f(.004, .006, .003);
        let top = max(q.y - .200, 0.); let tube = length(vec2f(q.x, top)) - .086; let glass = smoothstep(.003, -.003, tube) * smoothstep(-.265, -.255, q.y);
        let up = clamp((q.y + .084) / .238, 0., 1.); let open = .012 + (.022 + .044 * m.spare) * pow(up, 1.1); let arch = .154 - .9 * q.x * q.x * 2.6;
        let fan = smoothstep(.004, -.003, abs(q.x) - open) * smoothstep(-.088, -.080, q.y) * smoothstep(arch + .004, arch - .004, q.y);
        let green = vec3f(.020, .62, .018); let x = q.x / .086;
        s.glow += green * (fan * (.42 + .75 * (1. - up)) * (.8 + .7 * m.spare) + .075 * exp(-dot(q - vec2f(0., .03), q - vec2f(0., .03)) * 40.) * (.6 + m.spare)) * glass;
        s.glow += glass * (vec3f(.03, .045, .03) * pow(abs(x), 7.) + vec3f(.55, .62, .60) * (smoothstep(.020, .008, abs(q.x + .020) ) + .7 * smoothstep(.013, .005, abs(q.x - .022))) * smoothstep(.022, .010, abs(q.y - .235)) * .55 + vec3f(1., .75, .5) * .10 * exp(-pow((x - .74) * 9., 2.)) + vec3f(.5, .6, .7) * .07 * exp(-pow((x + .72) * 9., 2.)));
        // Under it a glass stem and a stepped brass cap.
        if (q.y < -.084) {
            let stem = abs(q.x) < .024 - .008 * smoothstep(-.14, -.09, q.y) && q.y > -.142; if (stem) { let y = q.x / .024; s.glow = vec3f(.05, .06, .03) + green * .10 + vec3f(.5) * .3 * exp(-pow((y + .4) * 5., 2.)); }
            let wide = select(.051, .072, q.y < -.203); let y = q.x / wide;
            if (abs(y) < 1. && q.y < -.140 && q.y > -.268) {
                let edge = smoothstep(.007, 0., min(abs(q.y + .140), min(abs(q.y + .203), abs(q.y + .268))));
                s.n = normalize(vec3f(y, .7 * edge, sqrt(1. - y * y) + .05)); s.f0 = vec3f(1.1, .70, .28); s.rough = .28; s.color = vec3f(.05, .025, .008);
                s.glow = vec3f(.85, .40, .10) * (.10 + .8 * exp(-pow((y - .1) * 3.2, 2.))) * select(.25, 1., q.y > -.203) * .55 + vec3f(.05, .03, .01); }
        }
    }
    return s;
}
fn lit_by(o: vec3f, v: vec3f, s: Look, dark: bool) -> vec3f {
    var c = s.glow;
    // The lamp beside it, a softer one in front, and the moon behind the window.
    var from_ = array<vec3f, 4>(vec3f(2.20, 2.15, -.35), vec3f(2.6, 3.4, 4.2), vec3f(-3.2, 2.9, -1.9), vec3f(-4.6, 2.6, 2.2));
    var light = array<vec3f, 4>(warm() * 5.0, vec3f(1., .86, .68) * 15., vec3f(.30, .47, 1.) * 3.0, vec3f(1., .85, .68) * 7.5);
    for (var i = 0; i < 4; i++) {
        let to = from_[i] - o; let far = length(to); let l = to / far; let nl = dot(s.n, l); if (nl <= 0.) { continue; }
        var sh = 1.; if (dark && i < 2) { sh = shadow(o + s.n * .006, l, far, select(.10, .16, i == 0)); }
        c += light[i] / (far * far + .15) * sh * (s.color * nl + gloss(s.n, v, l, max(s.rough, .16), s.f0) * .8);
    }
    // The dial lights what is before it.
    let to = vec3f(DIAL, .10) - o; let d2 = dot(to, to); c += s.color * vec3f(1., .45, .08) * dial_glow() * .10 * max(to.z * -1. + .12, 0.) / (.05 + d2);
    let r = reflect(-v, s.n); let f = s.f0 + (max(vec3f(1. - s.rough), s.f0) - s.f0) * pow(1. - max(dot(s.n, v), 0.), 5.);
    return c + room(o, r, s.rough) * f + s.color * mix(vec3f(.018, .011, .008), vec3f(.030, .024, .026), s.n.y * .5 + .5) * 2.2;
}
fn hidden(p: vec3f, n: vec3f) -> f32 { var a = 0.; var k = 1.; for (var i = 1; i <= 4; i++) { let h = .022 * f32(i * i); a += (h - near_(p + n * h)) * k / h * .30; k *= .8; } return clamp(1. - a, 0., 1.); }
fn paint_radio(o: vec3f, d: vec3f, h: Hit, full: bool) -> vec3f {
    let p = o + d * h.far; var n: vec3f; if (full) { n = normal(p); } else { n = slope_(p); } let pixel = length(p - eye_read.at) * 2. / (eye_read.zoom * frame.size.y);
    let s = surface(p, h.kind, n, pixel);
    var c = lit_by(p, -d, s, full); if (full) { c = s.glow + (c - s.glow) * hidden(p, n); }
    if (h.kind == 5.) { // the needle, and glass over the dial
        let long = needle_long(turned()); let w = turn2((p + d * ((.014 - p.z) / d.z)).xy - HUB, -turned()); let half_ = mix(.0165, .0018, clamp((w.y - .06) / (long - .06), 0., 1.));
        c = mix(c, vec3f(.006, .004, .003) + .10 * vec3f(1., .6, .3) * smoothstep(half_ * .5, 0., abs(w.x + half_ * .4)), smoothstep(half_ + pixel * .8, half_ - pixel * .5, abs(w.x)) * smoothstep(.0, .01, w.y) * smoothstep(long + .002, long - .002, w.y));
        let q = p.xy - DIAL; let g = normalize(vec3f(q * .55, 1.)); let r = reflect(d, g); c += room(p, r, .04) * (.04 + .96 * pow(1. - max(-dot(d, g), 0.), 5.)) * 1.6; }
    return c;
}
fn paint_lamp(o: vec3f, d: vec3f, h: Hit) -> vec3f {
    let p = o + d * h.far - LAMP; let a = atan2(p.z, p.x);
    if (h.kind == 7.) {
        let y = (p.y - 1.80) / 1.05; let cloth = .82 + .36 * noise2(vec2f(a * 90., p.y * 9.)) * noise2(vec2f(a * 14., p.y * 160.)) + .1 * noise2(vec2f(a * 9., p.y * 12.));
        let rib = smoothstep(.0, .10, abs(sin(a * 5.))); let hot = exp(-pow((y - .36) * 1.9, 2.));
        let inner = step(d.y, 0.) * 0.;
        return warm() * vec3f(1.1, .60, .28) * (.13 + .62 * hot) * cloth * mix(.45, 1., rib) + inner;
    }
    if (h.kind == 8.) { let k = fract(a * 34.); return warm() * (.30 + .75 * smoothstep(1.60, 1.80, p.y)) * (.5 + .8 * hash(i32(floor(a * 34.)), 3)); }
    if (h.kind == 9.) { return warm() * .06; }
    let e = vec2f(.003, 0.); let n = normalize(vec3f(lamp_shape(p + e.xyy).x - lamp_shape(p - e.xyy).x, lamp_shape(p + e.yxy).x - lamp_shape(p - e.yxy).x, lamp_shape(p + e.yyx).x - lamp_shape(p - e.yyx).x));
    let r = reflect(d, n); let up = smoothstep(.1, 1., r.y); let world = p + LAMP;
    var c = vec3f(.86, .54, .20) * (warm() * (1.5 * up * up * up + .05) + room(world, r, .22) * .8);
    let ring = length(p.xz); c += vec3f(.86, .54, .20) * warm() * .13 * max(n.y, 0.) * (.75 + .25 * sin(ring * 240.)); return c * (.55 + .45 * smoothstep(0., .1, p.y));
}
/// The wall far behind, with a window and the moon, and some books.
fn wall(o: vec3f, d: vec3f) -> vec4f {
    let t = (-3.4 - o.z) / d.z; if (d.z >= 0.) { return vec4f(.004, .003, .002, 30.); }
    let p = o + d * t; let w = p.xy - vec2f(-1.75, 2.35); let boards = .7 + .5 * noise2(vec2f(p.x * 5., p.y * .7)) * noise2(vec2f(p.x * 41., p.y * 1.6)); let seam = smoothstep(0., .02, abs(fract(p.x * 1.6) - .5) * .6 - .004);
    var c = vec3f(.042, .0265, .0135) * boards * mix(.3, 1., seam) * (warm() * 2.9 / (1. + dot(p - SHADE, p - SHADE) * .55) + .10);
    let frame_ = rect(w, vec2f(1.10, 1.30), .02); 
    if (frame_ < 0.) {
        let cloud = noise2(w * vec2f(1.3, 2.4) + vec2f(frame.time * .010, 0.)) * .6 + noise2(w * vec2f(3.4, 5.5) + vec2f(frame.time * .018, 3.)) * .4;
        let moon = w - vec2f(.38, .42); let r = length(moon); let disc = smoothstep(.150, .140, r) * (.75 + .35 * noise2(moon * 14.));
        c = vec3f(.010, .017, .040) * (.35 + 1.4 * cloud) + vec3f(.55, .66, .90) * (disc * 1.25 * smoothstep(1.15, .45, cloud) + .10 * exp(-r * 4.) * (.3 + cloud));
        c *= 1. - .75 * smoothstep(.50, .62, noise2(w * 3.) * .5 + noise2(w * 9.) * .3 + .32 - .32 * (w.y + .4)); // trees
        let bars = min(abs(abs(w.x) - .55), min(abs(w.x), min(abs(w.y - .45), abs(w.y + .40)))); c = mix(vec3f(.004, .003, .003), c, smoothstep(.030, .040, bars));
    } else if (frame_ < .11) { c = vec3f(.018, .009, .005) * (1. + warm() * .4); }
    return vec4f(c, t);
}
fn books(o: vec3f, d: vec3f) -> vec4f {
    var best = vec4f(0., 0., 0., 1e3); var at = array<vec3f, 3>(vec3f(-2.42, .12, -1.15), vec3f(-2.36, .34, -1.18), vec3f(-2.55, .52, -1.12)); var size = array<vec3f, 3>(vec3f(.52, .115, .38), vec3f(.44, .10, .33), vec3f(.36, .075, .30));
    var tint = array<vec3f, 3>(vec3f(.030, .040, .022), vec3f(.085, .016, .010), vec3f(.060, .036, .016));
    for (var i = 0; i < 3; i++) {
        let a = .25 - .32 * f32(i); let q = o - at[i]; let u = turn2(q.xz, a); let v = turn2(d.xz, a); let oo = vec3f(u.x, q.y, u.y); let dd = vec3f(v.x, d.y, v.y);
        let k = 1. / dd; let n = -k * oo - abs(k) * size[i]; let f = -k * oo + abs(k) * size[i]; let t0 = max(n.x, max(n.y, n.z)); let t1 = min(f.x, min(f.y, f.z)); if (t0 > t1 || t0 < 0. || t0 > best.w) { continue; }
        let p = oo + dd * t0; var m = vec3f(0.); if (t0 == n.x) { m = vec3f(-sign(dd.x), 0., 0.); } else if (t0 == n.y) { m = vec3f(0., -sign(dd.y), 0.); } else { m = vec3f(0., 0., -sign(dd.z)); }
        var c = tint[i] * (.7 + .6 * noise2(p.xy * 21. + p.z * 13.)); let w = o + d * t0; let sp = turn2(m.xz, -a); let nn = vec3f(sp.x, m.y, sp.y);
        if (abs(m.z) > .5 || m.x > .5) { let e = abs(p.y) / size[i].y; if (e < .74 && m.x > .5) { c = vec3f(.20, .14, .075) * (.6 + .5 * noise2(vec2f(p.z * 3., p.y * 260.))); } else { c += vec3f(.25, .14, .03) * smoothstep(.02, .01, abs(abs(p.x) - size[i].x * .7)); } }
        let l = normalize(vec3f(2.9, 3.6, 4.2) - w); let moon = normalize(vec3f(-3.2, 2.9, -1.9) - w);
        best = vec4f(c * (vec3f(1., .6, .33) * .42 * max(dot(nn, l), 0.) + vec3f(.3, .47, 1.) * .55 * max(dot(nn, moon), 0.) + .035), t0);
    }
    return best;
}
@fragment fn paint(@builtin(position) at: vec4f) -> @location(0) vec4f {
    let o = eye_read.at; let d = ray(at.xy / frame.size);
    let h = meet(o, d, 64); if (h.far < 100.) { return vec4f(paint_radio(o, d, h, true), h.far); }
    let l = meet_lamp(o, d);
    if (l.far < 100.) { return vec4f(paint_lamp(o, d, l), l.far); }
    let b = books(o, d); if (b.w < 100.) { return b; }
    let down = -o.y / d.y;
    if (d.y > 0. || down > (-3.4 - o.z) / min(d.z, -.001)) { return wall(o, d); }
    // The table: old planks, worn where hands were, still polished between.
    let p = o + d * down; let pixel = down * 2. / (eye_read.zoom * frame.size.y); let slope = pixel / max(-d.y, .05);
    var t = vec3f(0.); for (var i = 0; i < 5; i++) { t += textureSampleLevel(planks, tiled, (p.xz + d.xz / length(d.xz) * slope * (f32(i) - 2.) * .2) * .30 + vec2f(.1, .37), 0.).rgb / 5.; }
    let q = p.xz * .30 + vec2f(.1, .37); let e = 1. / 1024.; let g0 = dot(t, vec3f(.33)); let gx = dot(textureSampleLevel(planks, tiled, q + vec2f(e, 0.), 0.).rgb, vec3f(.33)) - g0; let gz = dot(textureSampleLevel(planks, tiled, q + vec2f(0., e), 0.).rgb, vec3f(.33)) - g0;
    var s: Look; s.color = as_seen(t, vec3f(1.12, .98, .84)); s.n = normalize(vec3f(-gx, 5.5, -gz)); s.f0 = vec3f(.045); s.rough = clamp(.18 + .55 * noise2(p.xz * 2.3) * noise2(p.xz * 17.) + .5 * g0, .15, .6); s.glow = vec3f(0.);
    var c = lit_by(vec3f(p.x, .001, p.z), -d, s, true);
    // Its mirror: the radio, the dial and the lamp.
    let r = reflect(d, normalize(vec3f(s.n.x * .8, s.n.y, s.n.z * .8))); let f = .05 + .95 * pow(1. - max(-dot(d, s.n), 0.), 5.); let clean = (1. - s.rough) * (1. - s.rough);
    let hh = meet(p, r, 44); if (hh.far < 100.) { c += paint_radio(p, r, hh, false) * f * clean * 1.5; } else { let ll = meet_lamp(p, r); if (ll.far < 100.) { c += paint_lamp(p, r, ll) * f * clean * 1.5; } else { c += wall(p, r).rgb * f * clean; } }
    // Dark under the radio.
    let under = length(max(abs(p.xz - vec2f(0., -.73)) - vec2f(1.42, .68), vec2f(0.))); c *= mix(.25, 1., smoothstep(-.02, .30, under));
    return vec4f(c, down);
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

/// Dust in the light of the lamp; beats stir it up.
struct Mote { @builtin(position) pos: vec4f, @location(0) at: vec2f, @location(1) @interpolate(flat) light: vec3f, @location(2) @interpolate(flat) far: f32 }
@vertex fn dust_vertex(@builtin(vertex_index) v: u32, @builtin(instance_index) i: u32) -> Mote {
    let k = i32(i); let t = frame.time; let q = vec2f(select(-1., 1., v == 1u || v == 3u || v == 4u), select(-1., 1., v == 2u || v == 3u || v == 5u));
    var p = vec3f(hash(k, 1), hash(k, 2), hash(k, 3)); p = fract(p + vec3f(.006, -.004 - .004 * hash(k, 4), .003) * t * (.5 + hash(k, 5)) + .02 * sin(t * .3 * vec3f(1., 1.3, .7) + f32(k)));
    let w = vec3f(-1.6, .1, -1.0) + p * vec3f(5., 2.9, 2.9) + vec3f(0., .03 * mood_read.bass * hash(k, 6), 0.); let c = project(w); let far = length(w - eye_read.at);
    if (c.z < .4) { return Mote(vec4f(2., 2., 0., 1.), q, vec3f(0.), 0.); }
    let sharp_ = .0035 * eye_read.zoom / c.z; let size = max(sharp_, 1.3 / frame.size.y) + unsharp(far) * 1.6; let to = w - SHADE;
    let light = warm() * (.35 + .65 * hash(k, 7)) * (2.4 / (.5 + dot(to, to))) * (sharp_ * sharp_) / (size * size) * smoothstep(0., .1, p.y) * smoothstep(1., .9, p.y) * (.8 + 1.4 * mood_read.pulse) * 1.4;
    return Mote(vec4f(c.xy + q * size * vec2f(frame.size.y / frame.size.x, 1.) , 0., 1.), q, light, far);
}
@fragment fn dust_light(o: Mote) -> @location(0) vec4f {
    if (o.far > textureLoad(solid, vec2i(o.pos.xy), 0).a) { discard; }
    return vec4f(o.light * smoothstep(1., .3, length(o.at)), 1.);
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
