// Drops of ink fall into clear water and open into clouds: a fluid is solved on a grid and carries the ink.
// x goes right and y down; the picture is 1 high, and the water goes on a little past its edges. No pictures.
const LOW = vec2f(-.1778, -.10); const SPAN = vec2f(2.1333, 1.2);
const CELLS = vec2f(768., 432.); const CELL = 1.2 / 432.;
const INK = vec2f(1920., 1080.);
const DROPS = 8u; const TOP = .035;
struct Drop { at: vec2f, age: f32, size: f32, ink: vec3f, push: f32 }
struct Mood { bass: f32, slow: f32, mid: f32, high: f32, kick: f32, since: f32, clock: f32, next: f32, count: f32, set_: f32, fresh: f32, was: f32, level: f32, a: f32, b: f32, c: f32, drops: array<Drop, 8> }

@group(1) @binding(0) var<storage, read_write> mood: Mood;
@group(1) @binding(1) var<storage, read> mood_read: Mood;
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
@group(1) @binding(21) var soft1: texture_2d<f32>;
@group(1) @binding(22) var soft2: texture_2d<f32>;
@group(1) @binding(23) var soft3: texture_2d<f32>;
@group(1) @binding(24) var soft4: texture_2d<f32>;
@group(1) @binding(25) var shade: texture_2d<f32>;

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
fn chance(a: f32, b: f32) -> f32 { return f32(pcg(u32(i32(a) + 4096) + pcg(u32(i32(b) + 4096)))) / 4294967296.; }

// --- ink: four colors to a set, and every song has its own set ---
fn color_of(set_: u32, k: u32) -> vec3f {
    var all = array<u32, 20>(
        0x0a3cffu, 0xff0f7bu, 0xff6a00u, 0x00c9b7u,   // cobalt, magenta, orange, turquoise
        0x6a1cffu, 0xff2a2au, 0xffa600u, 0x0aa0ffu,   // violet, red, amber, sky
        0x00a86bu, 0x1550ffu, 0xff2d9au, 0xffc400u,   // emerald, blue, pink, yellow
        0xff3b14u, 0x8a18ffu, 0x00b4ffu, 0xff1f6eu,   // vermilion, purple, azure, rose
        0xff8a00u, 0x0a50ffu, 0xe0109au, 0x18d060u);  // orange, blue, fuchsia, green
    let v = all[(set_ % 5u) * 4u + k % 4u]; return pow(vec3f(f32(v >> 16u), f32((v >> 8u) & 255u), f32(v & 255u)) / 255., vec3f(2.2));
}

// --- sound: a beat lets a drop fall ---
@compute @workgroup_size(1) fn listen() {
    let dt = clamp(frame.motion.x, 0., .05); var m = mood;
    if (m.count == 0.) { m.count = 1.; m.set_ = 4.; m.since = 9.; m.fresh = 9.; for (var i = 0u; i < DROPS; i++) { m.drops[i].age = 99.; } }
    var low = 0.; for (var i = 0u; i < 6u; i++) { low += spectrum(i) / 6.; }
    var mid = 0.; for (var i = 9u; i < 32u; i++) { mid += spectrum(i) / 23.; }
    var high = 0.; for (var i = 32u; i < 60u; i++) { high += spectrum(i) / 28.; }
    let playing = state(0u);
    // A new song: the water clears, and other colors come.
    if (state(1u) != m.was) { m.was = state(1u); m.set_ += 1.; m.fresh = 0.; m.since = .6; }
    m.fresh += dt; m.clock += dt; m.since += dt;
    let jump = low - m.slow; m.slow += (low - m.slow) * (1. - exp(-dt * 7.)); m.kick *= exp(-dt * 5.);
    let beat = jump > .085 && m.since > .55; let hungry = m.since > 2.2 && low + mid > .10;
    if (jump > .085) { m.kick = max(m.kick, min(1., jump * 5.)); }
    if (playing > .5 && (beat || hungry)) {
        m.since = 0.; let n = m.count; m.count += 1.; let i = u32(n) % DROPS;
        // Across the width by turns, so that clouds stand beside each other.
        let x = .20 + 1.38 * fract(n * .381966 + .10 * chance(n, 3.) + m.set_ * .27); let k = u32(clamp(floor((x - .20) / 1.38 * 3.), 0., 2.)); let strong = clamp(select(.35, .45 + jump * 2.6, beat), .35, 1.);
        m.drops[i] = Drop(vec2f(x, TOP), 0., .012 + .013 * strong, color_of(u32(m.set_), select(k, 3u, chance(n, 8.) > .91)), .55 + .55 * strong);
    }
    for (var i = 0u; i < DROPS; i++) {
        var d = m.drops[i]; d.age += dt;
        if (d.age < 1.6) { d.at.y += dt * d.push * .62 * exp(-d.age * 1.5); d.at.x += dt * .05 * sin(d.age * 5. + f32(i) * 2.); }
        m.drops[i] = d;
    }
    m.bass += (low - m.bass) * (1. - exp(-dt * select(4., 20., low > m.bass))); m.mid += (mid - m.mid) * (1. - exp(-dt * select(4., 16., mid > m.mid))); m.high += (high - m.high) * (1. - exp(-dt * select(5., 20., high > m.high)));
    mood = m;
}

// --- the fluid ---
fn place(id: vec2u, size: vec2f) -> vec2f { return LOW + (vec2f(id) + .5) / size * SPAN; }
fn water_at(p: vec2f) -> vec2f { return textureSampleLevel(water, linear, (p - LOW) / SPAN, 0.).xy; }
fn w(c: vec2i) -> vec4f { return textureLoad(water, clamp(c, vec2i(0), vec2i(CELLS) - 1), 0); }
@compute @workgroup_size(8, 8) fn push(@builtin(global_invocation_id) id: vec3u) {
    let dt = clamp(frame.motion.x, 0., .034); let c = vec2i(id.xy); let p = place(id.xy, CELLS);
    var v = water_at(p - water_at(p - water_at(p) * dt * .5) * dt) * exp(-dt * .20);
    // Small whirls are kept alive.
    let curl = w(c).z; let g = vec2f(abs(w(c + vec2i(1, 0)).z) - abs(w(c - vec2i(1, 0)).z), abs(w(c + vec2i(0, 1)).z) - abs(w(c - vec2i(0, 1)).z)); let n = g / (length(g) + .6);
    v += vec2f(n.y, -n.x) * clamp(curl, -18., 18.) * .034 * dt; v /= 1. + max(abs(curl) - 22., 0.) * dt * 1.0;
    // Ink is heavier than the water above and lighter than the water below: it sinks, spreads, and hangs.
    let thick = min(textureSampleLevel(ink, linear, (p - LOW) / SPAN, 0.).a, 1.6);
    v.y += dt * thick * mix(.40, -.16, smoothstep(.38, 1.0, p.y));
    let wander = flow(vec3f(p * .42, frame.time * .017)).yz + .25 * flow(vec3f(p * 1.1, frame.time * .04 + .4)).yz;
    v += dt * wander * (.10 + .9 * mood.mid * mood.mid + .30 * mood.high) * (.25 + thick);
    v *= exp(-dt * .35 * thick);
    for (var i = 0u; i < DROPS; i++) {
        let d = mood.drops[i]; if (d.age > 1.5) { continue; } let q = p - d.at; let r = d.size * 1.25; let k = exp(-dot(q, q) / (r * r)) * smoothstep(1.5, .5, d.age);
        v = mix(v, vec2f(.05 * sin(d.age * 5. + f32(i) * 2.), d.push * 1.15 * exp(-d.age * 1.3)), 1. - exp(-dt * 22. * k));
    }
    // Still at the sides, and quiet under the surface.
    let e = min(p - LOW, LOW + SPAN - p); v *= mix(.86, 1., smoothstep(0., .10, min(e.x, e.y))); if (p.y < .0) { v *= .8; }
    textureStore(water_next, c, vec4f(clamp(v, vec2f(-2.5), vec2f(2.5)), 0., 0.));
}
@compute @workgroup_size(8, 8) fn spread(@builtin(global_invocation_id) id: vec3u) {
    let c = vec2i(id.xy); let d = (w(c + vec2i(1, 0)).x - w(c - vec2i(1, 0)).x + w(c + vec2i(0, 1)).y - w(c - vec2i(0, 1)).y) * .5; textureStore(press_next, c, vec4f(textureLoad(press, c, 0).x * .95, d, 0., 0.));
}
fn pr(c: vec2i) -> f32 { return textureLoad(press, clamp(c, vec2i(0), vec2i(CELLS) - 1), 0).x; }
@compute @workgroup_size(8, 8) fn relax(@builtin(global_invocation_id) id: vec3u) {
    let c = vec2i(id.xy); let d = textureLoad(press, c, 0).y; let p = (pr(c + vec2i(1, 0)) + pr(c - vec2i(1, 0)) + pr(c + vec2i(0, 1)) + pr(c - vec2i(0, 1)) - d) * .25; textureStore(press_next, c, vec4f(p, d, 0., 0.));
}
@compute @workgroup_size(8, 8) fn settle(@builtin(global_invocation_id) id: vec3u) {
    let c = vec2i(id.xy); let even = (w(c + vec2i(1, 0)).xy + w(c - vec2i(1, 0)).xy + w(c + vec2i(0, 1)).xy + w(c - vec2i(0, 1)).xy) * .25;
    let v = mix(w(c).xy, even, .17) - .5 * vec2f(pr(c + vec2i(1, 0)) - pr(c - vec2i(1, 0)), pr(c + vec2i(0, 1)) - pr(c - vec2i(0, 1)));
    let curl = (w(c + vec2i(1, 0)).y - w(c - vec2i(1, 0)).y - w(c + vec2i(0, 1)).x + w(c - vec2i(0, 1)).x) / (2. * CELL); textureStore(water_next, c, vec4f(v, curl, 0.));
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
    let dt = clamp(frame.motion.x, 0., .034); let p = place(id.xy, INK); let v = water_at(p - water_at(p) * dt * .5);
    let back = p - v * dt; let uv = (back - LOW) / SPAN; let e1 = vec2f(1.6, 0.) / INK;
    // Fine ink blurs into the water round it.
    let blur = (textureSampleLevel(ink, linear, uv + e1, 0.) + textureSampleLevel(ink, linear, uv - e1, 0.) + textureSampleLevel(ink, linear, uv + e1.yx, 0.) + textureSampleLevel(ink, linear, uv - e1.yx, 0.)) * .25;
    var d = min(mix(ink_sharp(back), blur, .13), vec4f(3.));
    // It thins out with time; thin ink goes first.
    d *= exp(-dt * (.085 + .17 * d.a + .10 * smoothstep(.20, 0., d.a) + 2.6 * smoothstep(1.6, .2, mood.fresh)));
    for (var i = 0u; i < DROPS; i++) {
        let e = mood.drops[i]; if (e.age > 1.25) { continue; } let q = p - e.at; let r = e.size * (1. + .25 * flow(vec3f(p * 3., e.age * .5)).x); let puff = clamp(.95 + 1.5 * flow(vec3f(p * 5.5 + vec2f(0., -e.age * 1.7), e.age * .35 + f32(i) * .13)).x, .30, 1.45); let k = smoothstep(1.15, .75, length(q) / r) * smoothstep(1.25, .8, e.age);
        d = mix(d, vec4f(e.ink, 1.) * puff * 2.3, 1. - exp(-dt * 30. * k));
        // It leaves a thread behind it, up to the surface.
        let up = clamp(p.y, TOP + .004, e.at.y); let sway = e.at.x + .012 * sin(up * 38. + e.at.x * 60.) * (1. - (up - TOP) / max(e.at.y - TOP, .001)); let thread = length(p - vec2f(sway, up)) / (e.size * .42); d = mix(d, vec4f(e.ink, 1.) * puff * 1.4, (1. - exp(-dt * 9. * exp(-thread * thread * 1.4) * smoothstep(1.25, .6, e.age))));
    }
    let s = min(p - LOW, LOW + SPAN - p); d *= mix(.90, 1., smoothstep(0., .05, min(s.x, s.y))); textureStore(ink_next, vec2i(id.xy), d);
}

// --- the ink at four softnesses: big shapes and folds are read from them ---
fn less(t: texture_2d<f32>, at: vec4f) -> vec4f { let px = 1. / vec2f(textureDimensions(t)); let uv = at.xy * 2. * px; return (textureSampleLevel(t, linear, uv, 0.) * 4. + textureSampleLevel(t, linear, uv + px * 1.5, 0.) + textureSampleLevel(t, linear, uv - px * 1.5, 0.) + textureSampleLevel(t, linear, uv + px * vec2f(1.5, -1.5), 0.) + textureSampleLevel(t, linear, uv - px * vec2f(1.5, -1.5), 0.)) / 8.; }
@fragment fn soften1(@builtin(position) at: vec4f) -> @location(0) vec4f { return less(ink, at); }
@fragment fn soften2(@builtin(position) at: vec4f) -> @location(0) vec4f { return less(soft1, at); }
@fragment fn soften3(@builtin(position) at: vec4f) -> @location(0) vec4f { return less(soft2, at); }
@fragment fn soften4(@builtin(position) at: vec4f) -> @location(0) vec4f { return less(soft3, at); }
// How much light gets here from the left, from the right and from above.
@fragment fn dim(@builtin(position) at: vec4f) -> @location(0) vec4f {
    let uv = at.xy / vec2f(480., 270.); var sum = vec3f(0.); let j = fract(52.98 * fract(dot(at.xy, vec2f(.06711, .00584))));
    for (var i = 0; i < 14; i++) { let s = (f32(i) + .4 + .6 * j) * .013; sum.x += textureSampleLevel(soft2, linear, uv + vec2f(-.80, -.42) * s, 0.).a; sum.y += textureSampleLevel(soft2, linear, uv + vec2f(.80, -.25) * s, 0.).a; sum.z += textureSampleLevel(soft2, linear, uv + vec2f(.05, -1.3) * s, 0.).a; }
    return vec4f(exp(-sum * vec3f(.90, .90, .62)), 1.);
}

// --- light ---
fn slope(t: texture_2d<f32>, uv: vec2f, e: f32) -> vec2f { let h = vec2f(e, 0.); return vec2f(textureSampleLevel(t, linear, uv + h.xy, 0.).a - textureSampleLevel(t, linear, uv - h.xy, 0.).a, textureSampleLevel(t, linear, uv + h.yx * 1.7778, 0.).a - textureSampleLevel(t, linear, uv - h.yx * 1.7778, 0.).a); }
fn cloud(uv: vec2f) -> vec4f {
    let d = textureSampleLevel(ink, linear, uv, 0.); if (d.a < .002) { return vec4f(0.); }
    let s1 = textureSampleLevel(soft1, linear, uv, 0.); let s3 = textureSampleLevel(soft3, linear, uv, 0.); let s4 = textureSampleLevel(soft4, linear, uv, 0.);
    // The ink swells towards the eye where there is much of it: large billows with small ones on them.
    let g = slope(ink, uv, .0011) * .22 + slope(soft1, uv, .0022) * .55 + slope(soft2, uv, .0046) * 1.1 + slope(soft3, uv, .0095) * 1.5 + slope(soft4, uv, .018) * 1.2; let n = normalize(vec3f(-g * 2.9, .50));
    let far = textureSampleLevel(shade, linear, uv, 0.).rgb; let west = normalize(vec3f(-.78, -.42, .34)); let east = normalize(vec3f(.80, -.28, .30)); let above = normalize(vec3f(.05, -.90, .42));
    var color = d.rgb / max(d.a, 1e-3); let most = max(color.r, max(color.g, color.b)); color -= .75 * min(color.r, min(color.g, color.b)); color *= most / max(max(color.r, max(color.g, color.b)), 1e-3);
    let body = 1. - exp(-d.a * 2.5); 
    // Folds lie lower than what is round them.
    let fold = clamp(.50 + (d.a - s3.a) * 1.7 + (s1.a - s4.a) * 1.0, .04, 1.8);
    let wrap = vec3f(clamp((dot(n, west) + .22) / 1.22, 0., 1.), clamp((dot(n, east) + .22) / 1.22, 0., 1.), clamp((dot(n, above) + .15) / 1.15, 0., 1.)); let lamp = vec3f(1.55, 1.40, .85) * (1. + vec3f(.45 * mood_read.bass + .35 * mood_read.kick, .45 * mood_read.mid + .35 * mood_read.kick, .5 * mood_read.high));
    var lit = dot(wrap * wrap * far, lamp) * fold; 
    // Light from behind comes through where it is thin.
    let thin = exp(-d.a * 2.1) * smoothstep(0., .12, d.a); let rim = pow(1. - clamp(n.z, 0., 1.), 2.2); lit += .030 + thin * .42 * (.5 + .5 * far.z) + rim * .42 * max(far.x, far.y);
    // Deep ink is richer, and a bright fold turns a little lighter.
    let rich = mix(color, color * color * 1.25, .45 * clamp(s3.a - .3, 0., 1.)); let gloss = pow(clamp(dot(n, normalize(vec3f(-.45, -.55, .72))), 0., 1.), 22.) * far.x * .10 * body;
    return vec4f((rich * lit * 2.15 + mix(color, vec3f(1.), .35) * gloss) * body, body);
}
fn lens_ray(at: vec2f) -> vec2f { let near = 1. - .035 * (1. - cos(frame.time * .07)); return (at - .5) * near + .5 + vec2f(.010 * sin(frame.time * .053), .0); }
fn uv_of(at: vec2f) -> vec2f { return (at * vec2f(1.77778, 1.) - LOW) / SPAN; }
@fragment fn draw(@builtin(position) at: vec4f) -> @location(0) vec4f {
    let screen = at.xy / frame.size; var p = lens_ray(screen); let t = frame.time;
    // The surface, seen from below: it moves, and mirrors the ink.
    let level = TOP + .010 * flow(vec3f(p.x * .55, t * .022, .2)).x + .004 * sin(p.x * 23. + t * 1.1); let over = level - p.y; var c = vec3f(.0010, .0013, .0024) * (1.2 - p.y);
    // Older clouds farther back, large and dim.
    let back = (p - vec2f(.5, .45)) * .70 + vec2f(.5 + .02 * sin(t * .05), .43); let b = textureSampleLevel(soft4, linear, uv_of(vec2f(1. - back.x, back.y)), 0.); c += b.rgb * .055 * smoothstep(.02, .3, p.y);
    if (over > 0.) {
        let ripple = vec2f(flow(vec3f(p.x * 1.2, over * 9., t * .05)).x, flow(vec3f(p.x * 2.1 + .4, over * 14., t * .07)).x); let m = vec2f(p.x + ripple.x * .05, level + over * 4.5 + abs(ripple.y) * .10); let s = textureSampleLevel(soft2, linear, uv_of(m), 0.); let s2 = textureSampleLevel(soft4, linear, uv_of(m + vec2f(0., .16)), 0.); let sheen = smoothstep(-.10, .42, ripple.y + ripple.x * .5);
        c += (s.rgb * .55 + s2.rgb * 1.5) * (.12 + 1.0 * sheen * sheen) + vec3f(.012, .015, .022) * sheen * sheen;
    } else { let k = cloud(uv_of(p)); c = c * (1. - k.a) + k.rgb; let line = exp(over / .0022); let s = textureSampleLevel(soft4, linear, uv_of(vec2f(p.x, p.y + .15)), 0.); c += line * (s.rgb * .75 + vec3f(.010, .012, .018)); }
    // The drop itself, while it falls, with a few bubbles.
    let q0 = p * vec2f(1.77778, 1.);
    for (var i = 0u; i < DROPS; i++) {
        let e = mood_read.drops[i]; if (e.age > 1.4) { continue; } let q = (q0 - e.at) / e.size; let r = length(q); let here = smoothstep(1., .55, e.age);
        let v = smoothstep(1.04, .96, r) * here; if (v > 0.) { let z = sqrt(max(1. - r * r, 0.)); let n = vec3f(q, z); let spot = smoothstep(.86, .95, dot(n, normalize(vec3f(-.5, -.55, .67)))); c = mix(c, e.ink * (.22 + 1.1 * pow(1. - z, 2.) + .9 * max(dot(n, normalize(vec3f(.6, .5, .3))), 0.)) + vec3f(1.) * spot * .8, v); }
        for (var j = 0; j < 9; j++) { let f = f32(j); let h1 = chance(f, e.at.x * 97. + 1.); let h2 = chance(f + 20., e.at.x * 97. + 1.); let grow = e.age * (.6 + h1); let o = vec2f(e.at.x + (h1 - .5) * .085 * (1. - exp(-grow * 5.)), TOP + .012 + (.02 + .085 * h2) * (1. - exp(-grow * 5.)) - .05 * max(grow - .4, 0.)); let size = .0011 + .0028 * h2 * h2; let r2 = length(q0 - o); let ring = smoothstep(.0011, 0., abs(r2 - size)) + .6 * smoothstep(size * .5, 0., length(q0 - o + vec2f(size * .3))); c += (mix(e.ink, vec3f(1.), .45)) * ring * .55 * smoothstep(1.4, .7, e.age) * smoothstep(0., .06, e.age) * step(TOP, o.y); }
    }
    return vec4f(max(c, vec3f(0.)), 1.);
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
