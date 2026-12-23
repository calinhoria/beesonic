// An orb of glowing paint in deep water. The sound leaves it on both sides as a waveform of paint: a fluid is
// solved on a grid, the waveform pushes it, and what is left behind curls, mixes and dissolves. No pictures.
// The orb's middle is 0; y is up; the paint moves in the plane z = 0 and has some depth.
const PI = 3.14159265;
const ORB = .5;
const LOW = vec2f(-2.56, -1.44);   // the fluid's corner
const SPAN = vec2f(5.12, 2.88);
const CELLS = vec2f(512., 288.);
const CELL = .01;
const INK = vec2f(1536., 864.);
const PACE = .62;                  // how fast the waveform travels
const STEP = .0125;                // of the waveform's memory
const KEPT = 256u;

struct Camera { at: vec3f, zoom: f32, right: vec3f, near: f32, up: vec3f, front: vec3f }
struct Mood {
    travel: f32, head: f32, bass: f32, slow: f32, mid: f32, mid_slow: f32, high: f32, pulse: f32,
    since: f32, churn: f32, up: f32, down: f32, clock: f32, size: f32, spare: vec2f,
    eye: Camera, now: array<vec4f, 4>, side: array<vec4f, 2>,
}

@group(1) @binding(0) var<storage, read_write> mood: Mood;
@group(1) @binding(1) var<storage, read> mood_read: Mood;
@group(1) @binding(2) var<storage, read_write> memory: array<vec4f, 256>;
@group(1) @binding(3) var<storage, read_write> shape: array<vec4f, 256>;
@group(1) @binding(21) var<storage, read> shape_read: array<vec4f, 256>;
   // up, down, and how each changes outward
@group(1) @binding(22) var near_ink: texture_2d<f32>;
@group(1) @binding(4) var haze: texture_3d<f32>;
@group(1) @binding(5) var haze_next: texture_storage_3d<rgba16float, write>;
@group(1) @binding(6) var linear: sampler;
@group(1) @binding(7) var tiled: sampler;
@group(1) @binding(8) var water: texture_2d<f32>;
@group(1) @binding(9) var water_next: texture_storage_2d<rgba16float, write>;
@group(1) @binding(10) var press: texture_2d<f32>;
@group(1) @binding(11) var press_next: texture_storage_2d<rgba16float, write>;
@group(1) @binding(12) var ink: texture_2d<f32>;
@group(1) @binding(13) var ink_next: texture_storage_2d<rgba16float, write>;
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

// --- paint: sets of four calm colors, like the keys and knobs of a small synthesizer ---
fn color_of(set_: u32, k: u32) -> vec3f {
    var all = array<u32, 20>(
        0xff3d00u, 0xffeed6u, 0x0a55f5u, 0xffae00u,   // orange, off-white, blue, ochre
        0x08c98eu, 0xff4526u, 0xffe6c2u, 0x6a45f7u,   // mint, coral, cream, violet
        0xffbf00u, 0x00a896u, 0xff4d00u, 0xfbe8cfu,   // yellow, teal, orange, warm white
        0xff3f7fu, 0x0f93f7u, 0xffedbdu, 0xee1c08u,   // pink, sky, cream, red
        0xa9c41cu, 0xffeed6u, 0xff6a00u, 0x173fe3u);  // lime, off-white, apricot, deep blue
    let v = all[(set_ % 5u) * 4u + k % 4u];
    return pow(vec3f(f32(v >> 16u), f32((v >> 8u) & 255u), f32(v & 255u)) / 255., vec3f(2.2));
}
const EVERY = 21.;           // seconds a set stays
fn set_at(clock: f32, k: u32) -> vec3f {
    let n = clock / EVERY; let i = u32(n);
    return mix(color_of(i, k), color_of(i + 1u, k), smoothstep(.72, 1., fract(n)));
}
/// Around the four colors: each has its own area, and they meet softly.
fn paint(q: f32, clock: f32) -> vec3f {
    let f = fract(q) * 4.; let i = u32(f);
    return mix(set_at(clock, i), set_at(clock, i + 1u), smoothstep(.30, .70, fract(f)));
}

// --- sound: it leaves the orb and travels outward ---
@compute @workgroup_size(1) fn listen() {
    let dt = clamp(frame.motion.x, 0., .05);
    var m = mood;
    if (m.size == 0.) { m.size = 1.; m.travel = f32(KEPT) * STEP; m.head = f32(KEPT); }
    var low = 0.; for (var i = 0u; i < 7u; i++) { low += spectrum(i) / 7.; }
    var mid = 0.; for (var i = 9u; i < 32u; i++) { mid += spectrum(i) / 23.; }
    var high = 0.; for (var i = 32u; i < 60u; i++) { high += spectrum(i) / 28.; }
    m.since += dt; m.clock += dt;
    // Peaks are what rises above the last moments; steady sound keeps the ribbon full.
    let kick = max(low - m.slow, 0.); let snap = max(mid - m.mid_slow, 0.) * 1.6 + max(high - m.high, 0.) * .8;
    if (kick > .10 && m.since > .24) { m.pulse = 1.; m.since = 0.; }
    m.pulse *= exp(-dt * 5.);
    m.slow += (low - m.slow) * (1. - exp(-dt * 8.));
    m.mid_slow += (mid - m.mid_slow) * (1. - exp(-dt * 8.));
    m.high += (high - m.high) * (1. - exp(-dt * 6.));
    m.bass += (low - m.bass) * (1. - exp(-dt * select(4., 22., low > m.bass)));
    m.mid += (mid - m.mid) * (1. - exp(-dt * select(4., 18., mid > m.mid)));
    let up = .018 + .10 * pow(m.bass, 1.5) + 3.0 * kick + 1.0 * snap;
    let down = .018 + .10 * pow(m.mid, 1.3) + 2.0 * kick + 2.1 * snap;
    m.up += (up - m.up) * (1. - exp(-dt * select(30., 90., up > m.up)));
    m.down += (down - m.down) * (1. - exp(-dt * select(30., 90., down > m.down)));
    m.churn += dt * (.045 + .20 * m.bass + .14 * m.pulse);
    m.size += (1. + .055 * m.bass + .035 * m.pulse - m.size) * (1. - exp(-dt * 18.));
    m.travel += PACE * dt;
    let head = floor(m.travel / STEP);
    for (var k = 0u; k < 8u; k++) {
        if (m.head >= head) { break; }
        m.head += 1.;
        memory[u32(m.head) % KEPT] = vec4f(m.up, m.down, 0., 0.);
    }
    m.head = head;
    for (var k = 0u; k < 4u; k++) { m.now[k] = vec4f(set_at(m.clock, k), 0.); }
    // Two lamps in the water, one on each side, in colors that go against each other.
    var lamps = array<vec3f, 10>(
        vec3f(.02, .20, 1.), vec3f(1., .16, .01), vec3f(.30, .06, 1.), vec3f(1., .22, .03), vec3f(0., .75, .55), vec3f(1., .10, .02),
        vec3f(.01, .35, 1.), vec3f(1., .03, .28), vec3f(.05, .10, 1.), vec3f(1., .30, .02));
    let turn_ = m.clock / EVERY; let set_ = u32(turn_) % 5u; let to = smoothstep(.72, 1., fract(turn_));
    for (var k = 0u; k < 2u; k++) {
        let c = mix(lamps[set_ * 2u + k], lamps[((set_ + 1u) % 5u) * 2u + k], to);
        m.side[k] = vec4f(c * (.62 + .85 * select(m.mid, m.bass, k == 0u) + .55 * m.pulse), 0.);
    }
    m.eye = camera();
    mood = m;
    // The waveform now, outward from the orb.
    var last = vec2f(0.);
    for (var k = 0u; k < KEPT; k++) {
        let out = f32(k) * STEP;
        let at = m.travel / STEP - f32(k);
        // Each peak stands on a foot that falls off to both sides, so it ends in a point.
        var h = vec2f(0.);
        for (var o = -16; o <= 16; o++) {
            let j = floor(at) + f32(o);
            if (j > m.head || j < m.head - 250.) { continue; }
            let d = abs(j - at) * STEP;
            h = max(h, memory[u32(j) % KEPT].xy * (.90 * exp(-d / .030) + .10 * exp(-d / .10)));
        }
        h = .70 * (1. - exp(-h / .70));
        h += .012;
        // A narrow neck at the orb, and calmer far from it.
        h *= smoothstep(-.02, .30, out) * mix(1., .34, smoothstep(.30, 1.75, out));
        h = max(h, vec2f(.012));
        let slope = select((h - last) / STEP, vec2f(0.), k == 0u);
        shape[k] = vec4f(h, slope);
        last = h;
    }
}
/// The waveform beside the orb at x: height on y's side, and its slope outward.
fn wave_at(x: f32, up: bool) -> vec2f {
    let at = clamp((abs(x) - ORB) / STEP, 0., f32(KEPT) - 2.); let i = u32(at);
    let s = mix(shape[i], shape[i + 1u], fract(at));
    return select(s.yw, s.xz, up);
}

// --- the fluid ---
fn place(id: vec2u, size: vec2f) -> vec2f { return LOW + (vec2f(id) + .5) / size * SPAN; }
fn water_at(p: vec2f) -> vec2f { return textureSampleLevel(water, linear, (p - LOW) / SPAN, 0.).xy; }
fn w(c: vec2i) -> vec4f { return textureLoad(water, clamp(c, vec2i(0), vec2i(CELLS) - 1), 0); }
fn edge(p: vec2f) -> f32 { let e = min(p - LOW, LOW + SPAN - p); return smoothstep(0., .22, min(e.x, e.y)); }
@compute @workgroup_size(8, 8) fn push(@builtin(global_invocation_id) id: vec3u) {
    let dt = clamp(frame.motion.x, 0., .034);
    let c = vec2i(id.xy); let p = place(id.xy, CELLS);
    let back = p - water_at(p) * dt;
    var v = water_at(back) * exp(-dt * .55);
    // Small whirls are kept alive.
    let curl = w(c).z;
    let g = vec2f(abs(w(c + vec2i(1, 0)).z) - abs(w(c - vec2i(1, 0)).z), abs(w(c + vec2i(0, 1)).z) - abs(w(c - vec2i(0, 1)).z));
    let n = g / (length(g) + .4);
    v += vec2f(n.y, -n.x) * clamp(curl, -14., 14.) * .11 * dt;
    // One that is too tight for the grid is slowed.
    v *= 1. / (1. + max(abs(curl) - 26., 0.) * dt * 1.5);
    let thick = textureSampleLevel(ink, linear, (p - LOW) / SPAN, 0.).a;
    let side = select(-1., 1., p.x > 0.); let above = select(-1., 1., p.y > 0.);
    let h = wave_at(p.x, p.y > 0.);
    let s = abs(p.y) / h.x;
    let beside = smoothstep(ORB - .04, ORB + .02, abs(p.x));
    let inside = smoothstep(1.12, .72, s) * beside;
    // In the waveform the paint moves with it; left alone, it drifts away from the middle and wanders.
    let with_it = vec2f(side * PACE, clamp(-PACE * h.y, -1.3, 1.3) * p.y / max(h.x, .02));
    let wander = flow(vec3f(p * .34, frame.time * .021)).yz * .9 + flow(vec3f(p * 1.1, frame.time * .05 + .4)).yz * .5;
    v += dt * thick * (1. - inside) * (vec2f(side * .10, above * .60) + wander * 1.6);
    v *= exp(-dt * 2.6 * thick * (1. - inside));
    v = mix(v, with_it, 1. - exp(-dt * 13. * inside));
    // Water goes round the orb, which swirls a little.
    let r = length(p);
    let shell = smoothstep(ORB + .03, ORB - .03, r);
    v = mix(v, vec2f(-p.y, p.x) * .3, shell);
    v *= mix(.90, 1., edge(p));
    textureStore(water_next, c, vec4f(clamp(v, vec2f(-4.), vec2f(4.)), 0., 0.));
}
@compute @workgroup_size(8, 8) fn spread(@builtin(global_invocation_id) id: vec3u) {
    let c = vec2i(id.xy);
    let d = (w(c + vec2i(1, 0)).x - w(c - vec2i(1, 0)).x + w(c + vec2i(0, 1)).y - w(c - vec2i(0, 1)).y) * .5;
    textureStore(press_next, c, vec4f(textureLoad(press, c, 0).x * .9, d, 0., 0.));
}
fn pr(c: vec2i) -> f32 { return textureLoad(press, clamp(c, vec2i(0), vec2i(CELLS) - 1), 0).x; }
@compute @workgroup_size(8, 8) fn relax(@builtin(global_invocation_id) id: vec3u) {
    let c = vec2i(id.xy); let d = textureLoad(press, c, 0).y;
    let p = (pr(c + vec2i(1, 0)) + pr(c - vec2i(1, 0)) + pr(c + vec2i(0, 1)) + pr(c - vec2i(0, 1)) - d) * .25;
    let rim = any(c == vec2i(0)) || any(c == vec2i(CELLS) - 1);
    textureStore(press_next, c, vec4f(select(p, 0., rim), d, 0., 0.));
}
@compute @workgroup_size(8, 8) fn settle(@builtin(global_invocation_id) id: vec3u) {
    let c = vec2i(id.xy);
    // The pressure cannot see what alternates from cell to cell: the neighbours even that out.
    let even = (w(c + vec2i(1, 0)).xy + w(c - vec2i(1, 0)).xy + w(c + vec2i(0, 1)).xy + w(c - vec2i(0, 1)).xy) * .25;
    let v = mix(w(c).xy, even, .14) - .5 * vec2f(pr(c + vec2i(1, 0)) - pr(c - vec2i(1, 0)), pr(c + vec2i(0, 1)) - pr(c - vec2i(0, 1)));
    let curl = (w(c + vec2i(1, 0)).y - w(c - vec2i(1, 0)).y - w(c + vec2i(0, 1)).x + w(c - vec2i(0, 1)).x) / (2. * CELL);
    textureStore(water_next, c, vec4f(v, curl, 0.));
}

/// Paint at p, sampled so that fine threads stay fine.
fn ink_sharp(p: vec2f) -> vec4f {
    let at = (p - LOW) / SPAN * INK; let mid = floor(at - .5) + .5; let f = at - mid;
    let w0 = f * (-.5 + f * (1. - .5 * f)); let w1 = 1. + f * f * (-2.5 + 1.5 * f);
    let w2 = f * (.5 + f * (2. - 1.5 * f)); let w3 = f * f * (-.5 + .5 * f);
    let w12 = w1 + w2; let t12 = (mid + w2 / w12) / INK; let t0 = (mid - 1.) / INK; let t3 = (mid + 2.) / INK;
    let sum = textureSampleLevel(ink, linear, vec2f(t12.x, t0.y), 0.) * w12.x * w0.y
        + textureSampleLevel(ink, linear, vec2f(t0.x, t12.y), 0.) * w0.x * w12.y
        + textureSampleLevel(ink, linear, t12, 0.) * w12.x * w12.y
        + textureSampleLevel(ink, linear, vec2f(t3.x, t12.y), 0.) * w3.x * w12.y
        + textureSampleLevel(ink, linear, vec2f(t12.x, t3.y), 0.) * w12.x * w3.y;
    let c = vec2i(mid - .5); let e = vec2i(INK) - 1;
    let n0 = textureLoad(ink, clamp(c, vec2i(0), e), 0); let n1 = textureLoad(ink, clamp(c + vec2i(1, 0), vec2i(0), e), 0);
    let n2 = textureLoad(ink, clamp(c + vec2i(0, 1), vec2i(0), e), 0); let n3 = textureLoad(ink, clamp(c + 1, vec2i(0), e), 0);
    // It may be sharper than its neighbours, but not brighter or darker.
    return clamp(sum / (w12.x * w0.y + w0.x * w12.y + w12.x * w12.y + w3.x * w12.y + w12.x * w3.y), min(min(n0, n1), min(n2, n3)), max(max(n0, n1), max(n2, n3)));
}
@compute @workgroup_size(8, 8) fn carry(@builtin(global_invocation_id) id: vec3u) {
    let dt = clamp(frame.motion.x, 0., .034);
    let p = place(id.xy, INK);
    let v = water_at(p - water_at(p) * dt * .5);
    let back = p - v * dt;
    var d = min(ink_sharp(back), vec4f(3.));
    let h = wave_at(p.x, p.y > 0.).x;
    let s = abs(p.y) / h;
    let inside = smoothstep(1.02, .86, s) * smoothstep(ORB - .05, ORB, abs(p.x));
    // Thin paint dissolves first.
    d *= exp(-dt * mix(1.7 + 1.2 * smoothstep(.40, 0., d.a), .25, inside));
    if (inside > 0.) {
        // Colors lie in layers over the peaks, and belong to the moment they left the orb.
        let out = abs(p.x) - ORB;
        let u = mood.travel - out;
        let q = flow(vec3f(u * .42, p.y * .30, .17)).x * .85 + u * .21 + sign(p.y) * s * s * .22 + .10 * flow(vec3f(u * 1.3, p.y * 1.2, .7)).x;
        let c = paint(q, max(mood.clock - out / PACE, 0.));
        let grain = .55 + .60 * smoothstep(-.35, .45, flow(vec3f(u * 1.5, s * .30, .4)).x) + .55 * smoothstep(.80, .97, s);
        d = mix(d, vec4f(c, 1.) * grain, 1. - exp(-dt * 12. * inside));
    }
    d *= smoothstep(ORB - .035, ORB - .005, length(p)) * mix(.93, 1., edge(p));
    textureStore(ink_next, vec2i(id.xy), d);
}

/// Where there is paint nearby, small: the rest of the picture need not look for it.
@fragment fn gather(@builtin(position) at: vec4f) -> @location(0) vec4f {
    var most = 0.;
    for (var y = -5; y <= 5; y++) { for (var x = -5; x <= 5; x++) {
        most = max(most, textureSampleLevel(ink, linear, (at.xy + vec2f(f32(x), f32(y)) * .95) / vec2f(192., 108.), 0.).a);
    } }
    return vec4f(most);
}

// --- the camera ---
fn camera() -> Camera {
    let t = frame.time;
    var c: Camera;
    c.near = .5 - .5 * cos(t * .092);
    let near = c.near * c.near * (3. - 2. * c.near);
    let turn = .42 * sin(t * .113) + .05 * sin(t * .047);
    let rise = .11 * sin(t * .083 + .7);
    let far = mix(3.75, 2.25, near);
    let aim = vec3f(.62 * near * sin(t * .067 + .6), .02 * sin(t * .1), 0.);
    let back = normalize(vec3f(sin(turn), rise, cos(turn)));
    c.at = aim + back * far;
    c.front = -back;
    let lean = .03 * sin(t * .071);
    c.right = normalize(cross(c.front, vec3f(sin(lean), cos(lean), 0.)));
    c.up = cross(c.right, c.front);
    c.zoom = min(3.5, 3.0 * frame.size.x / frame.size.y);
    return c;
}

// --- light ---
fn grain(at: vec2f) -> f32 { return fract(52.9829189 * fract(dot(at + 5.588238 * f32(u32(frame.time * 60.) % 64u), vec2f(.06711056, .00583715)))); }
fn mean_color() -> vec3f { return (mood_read.now[0].rgb + mood_read.now[1].rgb + mood_read.now[2].rgb + mood_read.now[3].rgb) * .25; }
/// Paint along a ray, up to far: it has more depth where there is more of it, and no layer is the same as the next.
fn paint_light(c: Camera, dir: vec3f, far: f32, jitter: f32) -> vec4f {
    let deep = .15;
    let a = (-deep - c.at.z) / dir.z; let b = (deep - c.at.z) / dir.z;
    let t0 = max(min(a, b), .05); let t1 = min(max(a, b), far);
    var light = vec3f(0.); var left = 1.;
    if (t1 <= t0) { return vec4f(0.); }
    let mid = (c.at + dir * (-c.at.z / dir.z)).xy;
    if (textureSampleLevel(near_ink, linear, (mid - LOW) / SPAN, 0.).a < .004) { return vec4f(0.); }
    let n = 16; let dt = (max(a, b) - t0) / f32(n);
    for (var i = 0; i < n; i++) {
        let t = t0 + (f32(i) + .47 + .06 * jitter) * dt;
        if (t > t1 || left < .02) { break; }
        let p = c.at + dir * t;
        let bend = flow(vec3f(p.xy * .23, p.z * .8 + frame.time * .006)).yz + .28 * flow(vec3f(p.xy * .55, p.z * .9 + frame.time * .01)).yz;
        let q = p.xy + bend * p.z * 1.35;
        let uv = (q - LOW) / SPAN;
        if (any(uv < vec2f(0.)) || any(uv > vec2f(1.))) { continue; }
        let d = textureSampleLevel(ink, linear, uv, 0.);
        // The waveform itself: silk with a bright hem.
        let out = (abs(q.x) - ORB) / STEP;
        var hem = 0.; var silk = 0.;
        if (out > -2.) {
            let k = u32(clamp(out, 0., 254.));
            let m = mix(shape_read[k], shape_read[k + 1u], fract(clamp(out, 0., 254.)));
            let h = select(m.y, m.x, q.y > 0.); let slope = select(m.w, m.z, q.y > 0.);
            // Distance to the edge, not height over it: steep sides get no thicker hem.
            let gap = (h - abs(q.y)) / sqrt(1. + slope * slope);
            hem = exp(-gap * gap / .000055) + .5 * exp(-abs(gap) / .022) * step(0., gap);
            silk = smoothstep(-.004, .006, gap) * (.45 + .55 * exp(-abs(q.y) / .05));
        }
        if (d.a < .003) { continue; }
        let thick = .042 + .055 * min(d.a, 1.4);
        hem *= smoothstep(.003, .22, d.a);
        let body = (d.a + hem * .8) * exp(-p.z * p.z / (thick * thick));
        // Lit from above, and by itself.
        let over = textureSampleLevel(ink, linear, uv + vec2f(-.0022, .0052), 0.).a;
        let lit = clamp(.62 + (d.a - over) * 1.5 + p.z * 1.6, .22, 1.7);
        // Edges that face a lamp take its color.
        let slant = (textureSampleLevel(ink, linear, uv + vec2f(.0045, 0.), 0.).a - d.a) * 2.6;
        let from_side = mood_read.side[0].rgb * max(slant - .02, 0.) + mood_read.side[1].rgb * max(-slant - .02, 0.);
        let stop = exp(-body * dt * 26.);
        light += left * (1. - stop) * d.rgb / max(d.a, 1e-3) * (lit * (.36 + .60 * min(d.a, 1.5)) + 1.15 * hem + .55 * silk) + left * (1. - stop) * min(from_side, vec3f(1.8)) * .80;
        left *= stop;
    }
    return vec4f(light, 1. - left);
}
fn water_light(c: Camera, dir: vec3f, uv: vec2f) -> vec3f {
    let tone = mix(vec3f(.006, .040, .060), mean_color() * vec3f(.03, .06, .07), .25);
    let high = dir.y * .5 + .5;
    var sum = tone * (.12 + 1.1 * pow(high, 3.) );
    // Light falls in from the surface.
    let from_top = vec2f(dir.x / (1.35 - dir.y), dir.y);
    let t = frame.time;
    var shafts = 0.;
    shafts += smoothstep(-.05, .75, flow(vec3f(from_top.x * 1.7 + t * .004, t * .009, .3)).x);
    shafts += .7 * smoothstep(-.05, .7, flow(vec3f(from_top.x * 4.3 - t * .006, t * .012, .6)).x);
    sum += tone * shafts * smoothstep(-.35, .5, dir.y) * 2.0;
    // The side lamps, somewhat behind the paint: soft cones with streaks.
    let p = c.at.xy + dir.xy * ((-.7 - c.at.z) / dir.z);
    for (var k = 0; k < 2; k++) {
        let s = select(1., -1., k == 0);
        let o = vec2f(4.1 - p.x * s, p.y - .35);
        let far = length(o); let angle = o.y / max(o.x, .05);
        let streak = .55 + .75 * smoothstep(-.3, .6, flow(vec3f(angle * .55 + f32(k) * .37, t * .010, .8)).x);
        let cone = exp(-pow(angle + .12, 2.) * 3.2) * smoothstep(0., .4, o.x);
        sum += mood_read.side[k].rgb * cone * streak * .52 / (.35 + far * far * .30) * exp(-far * .28);
    }
    return sum;
}
fn cell_hash(c: vec3f) -> vec4f {
    let h = pcg(u32(i32(c.x) + 4096) + pcg(u32(i32(c.y) + 4096) + pcg(u32(c.z)))); let g = pcg(h);
    return vec4f(f32(h & 65535u), f32(h >> 16u), f32(g & 65535u), f32(g >> 16u)) / 65535.;
}
/// Dust in the water, and a few bubbles rising: worked out for each pixel, in planes at different depths.
fn motes(c: Camera, dir: vec3f, far: f32) -> vec3f {
    var sum = vec3f(0.);
    let pixel = 2. / (c.zoom * frame.size.y);
    for (var k = 0; k < 6; k++) {
        let z = 1.1 - f32(k) * .55;
        let t = (z - c.at.z) / dir.z;
        if (t < .15 || t > far) { continue; }
        let p = c.at.xy + dir.xy * t;
        let bubbles = k == 2 || k == 4;
        let size = select(.17, .42, bubbles);
        let drift = vec2f(.012 * sin(frame.time * .13 + f32(k)), select(.010, .115, bubbles) * frame.time);
        let g = (p - drift) / size; let cell = floor(g);
        let h = cell_hash(vec3f(cell, f32(k)));
        let o = (g - cell - .2 - .6 * h.xy) * size;
        if (bubbles) {
            if (h.z > .30) { continue; }
            let r = .005 + .011 * h.w * h.w; let d = length(o);
            let ring = smoothstep(pixel * t * 1.5, 0., abs(d - r)) + .8 * smoothstep(r * .35, 0., length(o - vec2f(-.35, .4) * r));
            sum += ring * (.06 + .20 * exp(-dot(p, p) * .7)) * mix(mean_color(), vec3f(1.), .4);
        } else {
            let blur = max(abs(z) * .0065, .0016) + pixel * t; let d = length(o);
            sum += exp(-d * d / (blur * blur)) * h.z * h.z * .0000022 / (blur * blur) * mix(mean_color(), vec3f(.7), .5) * (.35 + 2. * exp(-dot(p, p) * .8)) * (.6 + .4 * sin(frame.time * h.w + h.x * 40.));
        }
    }
    return sum;
}
/// Marbled paint inside the orb, on a sphere of radius r.
fn marble(p: vec3f, r: f32) -> vec4f {
    let m = mood_read.churn;
    let a = m * .55; let s = sin(a); let co = cos(a);
    var q = vec3f(p.x * co + p.z * s, p.y, p.z * co - p.x * s) * .165 + r * .11;
    q += flow(q * .55 + vec3f(0., m * .055, 0.)).yzw * .120;
    q += flow(q * 1.10 + vec3f(m * .04, 0., .3)).yzw * .042;
    q += flow(q * 2.3 + vec3f(0., -m * .03, .6)).yzw * .010;
    let n = flow(q).x; let f = flow(q * 2.1 + .4).x;
    let thread = pow(max(1. - abs(f) * 2.2, 0.), 5.);
    let c = paint(n * 1.15 + f * .05 + mood_read.clock * .012 + r * .15, mood_read.clock);
    return vec4f(c * (.50 + .30 * smoothstep(-.4, .5, f) + 1.05 * thread), clamp(.50 + .45 * smoothstep(-.35, .35, n + .5 * f) + .3 * thread, 0., 1.));
}
fn orb_light(p: vec3f, dir: vec3f) -> vec3f {
    let n = normalize(p); let size = ORB * mood_read.size;
    let face = -dot(n, dir);
    let inward = refract(dir, n, 1. / 1.16);
    var sum = vec3f(0.); var left = 1.;
    // Veils of paint one behind another.
    for (var k = 0; k < 6; k++) {
        let r = size * (1. - .02 - f32(k) * .125);
        let b = dot(p, inward); let e = b * b - dot(p, p) + r * r;
        if (e <= 0.) { break; }
        let q = p + inward * (-b - sqrt(e));
        let v = marble(q / size, f32(k) * .35);
        let deep = 1. - f32(k) * .10;
        let shade = .34 + .70 * dot(normalize(q), normalize(vec3f(-.35, .75, .55)));
        sum += left * v.a * v.rgb * max(deep * shade + .22, .10);
        left *= 1. - v.a * .72;
    }
    let core = mix(mean_color(), vec3f(1., .9, .8), .15) * (.35 + .9 * mood_read.bass + .7 * mood_read.pulse);
    sum += left * core * pow(max(face, 0.), 3.);
    sum *= .92 + .35 * mood_read.bass + .25 * mood_read.pulse;
    // The side lamps wrap round it, strongest at its edge.
    let round = pow(1. - clamp(face, 0., 1.), 1.6);
    let west = max(dot(n, normalize(vec3f(-.92, .12, .28))), 0.); let east = max(dot(n, normalize(vec3f(.92, .12, .28))), 0.);
    sum += mood_read.side[0].rgb * west * west * (.14 + 1.9 * round) + mood_read.side[1].rgb * east * east * (.14 + 1.9 * round);
    // A thin glass skin.
    let fresnel = .03 + .97 * pow(1. - clamp(face, 0., 1.), 4.5);
    let r = reflect(dir, n);
    let window = smoothstep(.80, .97, dot(r, normalize(vec3f(-.30, .88, .36)))) * (.6 + .4 * smoothstep(-.3, .4, flow(r * .8 + frame.time * .01).x));
    let side = mix(mood_read.side[0].rgb, mood_read.side[1].rgb, smoothstep(-.35, .35, n.x));
    sum += fresnel * (side * .85 + .10) + window * vec3f(.80, .90, .95) * .60;
    // Where the paint leaves.
    let neck = exp(-(1. - abs(n.x)) * 26.);
    return sum + side * neck * (.4 + 1.2 * mood_read.pulse);
}
@fragment fn draw(@builtin(position) at: vec4f) -> @location(0) vec4f {
    let c = mood_read.eye;
    let s = (at.xy / frame.size * 2. - 1.) * vec2f(frame.size.x / frame.size.y, -1.) / c.zoom;
    let dir = normalize(c.front + c.right * s.x + c.up * s.y);
    let size = ORB * mood_read.size;
    let b = dot(c.at, dir); let miss = sqrt(max(dot(c.at, c.at) - b * b, 0.));
    let pixel = 2. * -b / (c.zoom * frame.size.y);
    let cover = clamp((size - miss) / pixel + .5, 0., 1.);
    let hit = -b - sqrt(max(size * size - miss * miss, 0.));
    var color = water_light(c, dir, at.xy / frame.size);
    // The orb lights the water round it.
    let halo = mix(mean_color(), vec3f(.02, .30, .60), .70) * (.32 + 1.1 * mood_read.bass + .8 * mood_read.pulse);
    let away = max(miss - size, 0.);
    color += halo * (.040 / (1. + away * away * 22.) + .055 * exp(-away * 9.));
    color += motes(c, dir, select(99., hit, cover > .5));
    if (cover > 0.) { color = mix(color, orb_light(c.at + dir * hit, dir), cover); }
    let ink_ = paint_light(c, dir, select(99., hit, cover > .5), grain(at.xy));
    color = color * (1. - ink_.a) + ink_.rgb * (1.05 + .35 * mood_read.bass);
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
