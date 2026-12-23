// Marbles that play the song: they hop from bar to bar down an endless wall and land on the beat, ride a wire rail into the
// next world, and light every bar they hit as loudly as the music is just then. A wind-up dinosaur dances to them.
// Everything is computed. The wall is z = 0; places are counted from the step the first marble is on, so numbers stay small.
const PI = 3.14159265;
const STEP = .62;    // from bar to bar
const FALL = .20;    // how steep the runs go down
const APART = 1.32;  // from the upper run to the lower one
const BALL = .128;
const KEY = vec3f(.50, .62, .60);
const TOY = .47;     // size of the dinosaur
struct Beat { step: f32, part: f32, rate: f32, head: f32, tick: f32, heap: f32, trust: f32, swing: f32, lean: f32, a: f32, b: f32, c: f32, past: array<f32, 512>, before: array<f32, 64>, score: array<f32, 64> }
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
@group(1) @binding(4) var<storage, read_write> beat: Beat;
@group(1) @binding(5) var<storage, read> beat_read: Beat;
@group(1) @binding(6) var<storage, read_write> now: vec4f;
@group(1) @binding(7) var<storage, read> now_read: vec4f;
@group(1) @binding(8) var<storage, read_write> bars: array<Tone, 64>;
@group(1) @binding(9) var<storage, read> bars_read: array<Tone, 64>;
@group(1) @binding(10) var<storage, read_write> balls: array<vec4f, 11>;
@group(1) @binding(11) var<storage, read> balls_read: array<vec4f, 11>;
@group(1) @binding(12) var solid: texture_2d<f32>;
@group(1) @binding(13) var sharp: texture_2d<f32>;
@group(1) @binding(14) var covers: texture_2d<f32>;
@group(1) @binding(15) var ways: texture_2d<f32>;
@group(1) @binding(16) var linear: sampler;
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

// --- keeping time ---
fn ago(i: i32) -> f32 { return beat.past[(i32(beat.head) - i + 1024) & 511]; }
/// Finds the tempo in the last seconds of sound and lets the steps run with it, gently pulled onto the beat.
@compute @workgroup_size(1) fn listen() {
    let dt = clamp(frame.motion.x, 0., .05); var m = hear(mood, dt); mood = m;
    var rise = 0.; for (var i = 0u; i < 60u; i++) { let v = spectrum(i); rise += max(v - beat.before[i], 0.) * select(.5, 1.6, i < 8u); beat.before[i] = v; }
    beat.heap += rise; beat.tick += dt;
    for (var i = 0; i < 3 && beat.tick >= .02; i++) { beat.tick -= .02; beat.head = f32((i32(beat.head) + 1) & 511); beat.past[i32(beat.head)] = beat.heap; beat.heap = 0.; }
    if (beat.rate < .5) { beat.rate = 2.; beat.step = 8.; }
    var mean = 0.; for (var i = 0; i < 400; i++) { mean += ago(i) / 400.; }
    var own = 1e-4; for (var j = 0; j < 300; j++) { let a = ago(j) - mean; own += a * a; }
    var best = 0.; var at = 25;
    // A third of the tempos is looked at in every picture.
    beat.b = f32((i32(beat.b) + 1) % 3); beat.c = min(beat.c + dt, 60.); let learn = max(.4, 2. / (1. + .25 * beat.c));
    for (var l = 19 + i32(beat.b); l <= 45; l += 3) {
        var sum = 0.; for (var j = 0; j < 300; j++) { let a = ago(j) - mean; sum += a * (ago(j + l) + .5 * ago(j + 2 * l) + .5 * ago(j + 4 * l) - 2. * mean); }
        let w = log2(f32(l) / 26.) / .55; beat.score[l] = ease(beat.score[l], sum / own * exp(-.5 * w * w), learn, learn, min(dt * 3., .15)); }
    for (var l = 19; l <= 45; l++) { if (beat.score[l] > best) { best = beat.score[l]; at = l; } }
    // Another tempo has to be clearly better before it takes over.
    let held = i32(beat.a); if (held > 19 && held < 45 && abs(at - held) > 1) { var h = held; for (var l = held - 1; l <= held + 1; l++) { if (beat.score[l] > beat.score[h]) { h = l; } } if (h > 19 && h < 45 && beat.score[h] * mix(1.03, 1.35, smoothstep(5., 14., beat.c)) > best) { at = h; best = beat.score[h]; } }
    beat.a = f32(at);
    if (at > 19 && at < 45 && best > .08) {
        let a = beat.score[at - 1]; let b = beat.score[at + 1]; let long = f32(at) + .5 * (a - b) / min(a - 2. * best + b, -1e-4);
        beat.rate = mix(beat.rate, 50. / long, 1. - exp(-dt * 1.6));
        var top = -1.; var since = 0.;
        for (var q = 0; q < at; q++) { var sum = 0.; for (var j = 0; j < 7; j++) { let i = q + i32(round(f32(j) * long)); sum += ago(i) + .5 * (ago(i + 1) + ago(max(i - 1, 0))); } sum *= 1. + .22 * beat.trust * cos((f32(q) / long - beat.part) * 2. * PI); if (sum > top) { top = sum; since = f32(q); } }
        beat.trust = ease(beat.trust, smoothstep(.08, .30, best), 1.5, 1.5, dt);
        let off = ((since * .02 + beat.tick) * beat.rate - beat.part) * 2. * PI; beat.swing = ease(beat.swing, cos(off), 3., 3., dt); beat.lean = ease(beat.lean, sin(off), 3., 3., dt);
    } else { beat.trust = ease(beat.trust, 0., 1., 1., dt); }
    beat.part += dt * beat.rate * (1. + clamp(atan2(beat.lean, beat.swing + 1e-5) / (2. * PI) * 1.6, -.4, .4) * beat.trust);
    for (var i = 0; i < 2 && beat.part >= 1.; i++) { beat.part -= 1.; beat.step += 1.; }
    now = vec4f(beat.step, beat.part, beat.rate, 0.); eye = camera(m);
}
// --- the way down ---
fn world_of(k: i32) -> i32 { return (k >> 6) & 3; }
fn in_world(k: i32) -> i32 { return k & 63; }
fn no_bar(k: i32) -> bool { return in_world(k) >= 57; }
struct Tone { at: vec3f, tilt: vec2f, hit: vec3f, age: f32, kind: f32, dip: f32, swing: vec2f }
fn slot(k: i32, run: i32) -> i32 { return clamp(k - i32(now_read.x) + 9, 0, 31) + run * 32; }
struct Bar { at: vec3f, tilt: f32, kind: f32 } // kind 1 lacquer, 2 graphite, 3 gold disc, 4 glass
fn bar(k: i32, run: i32, here: i32) -> Bar {
    let x = f32(k - here) * STEP; let w = world_of(k); let h = hash(k, 11 + run); var b: Bar;
    b.at = vec3f(x, -FALL * x - f32(run) * APART + (h - .5) * .12, .50); b.tilt = (hash(k, 21 + run) - .5) * .10; b.kind = select(1., 2., run == 1);
    if (w == 1) { let odd = ((k + run) & 1) == 1; b.kind = select(3., 4., odd); b.at.y += select(.07, -.07, odd); b.tilt = select(-.12, .10, odd) + b.tilt; }
    if (w == 2) { b.tilt = select(.13, -.13, (k & 1) == 0) + b.tilt * .5; b.kind = 1.; }
    if (w == 3) { b.kind = 1.; }
    return b;
}
/// The rail between two worlds, s counted in steps from its beginning (0..6).
fn rail(s: f32, x: f32, run: i32) -> vec3f { let q = clamp(s / 6., 0., 1.); let e = smoothstep(0., .18, q) * smoothstep(1., .82, q); return vec3f(x, -FALL * x - f32(run) * APART + .04 - .17 * sin(q * 4. * PI) * e, .50 + .17 * sin(q * 2. * PI)); }
/// Where a marble rests on step k.
fn rest(k: i32, run: i32, here: i32) -> vec3f { if (no_bar(k)) { return rail(f32(in_world(k) - 57), f32(k - here) * STEP, run) + vec3f(0., BALL * .86, 0.); } let b = bar(k, run, here); return b.at + vec3f(0., BALL + select(.042, .03, b.kind == 3.), select(0., .08, b.kind == 3.)); }
struct Runner { run: i32, ahead: f32, tint: i32 }
fn runner(i: i32) -> Runner { var a = array<vec2f, 4>(vec2f(0., 0.), vec2f(0., 5.5), vec2f(1., 2.), vec2f(1., 7.5)); return Runner(i32(a[i].x), a[i].y, i); }
/// Marble i, late steps ago.
fn marble(i: i32, late: f32, t: vec4f) -> vec3f {
    let r = runner(i); let u = t.y + r.ahead - late; let k = i32(floor(u)) + i32(t.x); let f = u - floor(u); let here = i32(t.x); let z = in_world(k);
    if (z >= 57 && z < 63) { return rail(f32(z - 57) + f, (f32(k - here) + f) * STEP, r.run) + vec3f(0., BALL * .86, 0.); }
    let a = rest(k, r.run, here); let b = rest(k + 1, r.run, here); let high = .27 + .17 * hash(k, 31 + r.run);
    return mix(a, b, f) + vec3f(0., 4. * high * f * (1. - f), 0.);
}
fn marble_tint(i: i32, k: i32) -> vec3f {
    var c = array<vec3f, 16>(vec3f(.02, .10, 1.), vec3f(1., .22, .01), vec3f(1., .02, .46), vec3f(1., .62, .01), vec3f(.01, .75, 1.), vec3f(1., .02, .10), vec3f(1., .02, .22), vec3f(.02, .55, 1.),
        vec3f(1., .04, .03), vec3f(1., .60, .02), vec3f(.05, .30, 1.), vec3f(1., .10, .35), vec3f(.02, 1., .45), vec3f(.35, .08, 1.), vec3f(.01, .65, .90), vec3f(1., .28, .03));
    return c[world_of(k) * 4 + i];
}
fn tint_now(i: i32) -> vec3f { let r = runner(i); return marble_tint(i, i32(now_read.x + floor(now_read.y + r.ahead))); }
/// The light in a bar that was hit, and how long ago that was in steps.
fn strike(k: i32, run: i32) -> vec4f {
    var c = vec3f(0.); var last = 99.; let m = mood_read;
    for (var i = run * 2; i < run * 2 + 2; i++) { let r = runner(i); let age = now_read.x + now_read.y + r.ahead - f32(k); if (age < 0. || age > 6.) { continue; } last = min(last, age); c += marble_tint(i, k) * exp(-age * 1.7) * smoothstep(-.001, .03, age); }
    let loud = select(.55 + 1.5 * m.mid + .7 * m.high, .55 + 1.5 * m.bass, run == 1);
    return vec4f(c * loud, last);
}
fn struck(k: i32, run: i32) -> vec4f { let b = bars_read[slot(k, run)]; return vec4f(b.hit, b.age); }
@compute @workgroup_size(1) fn lay() {
    let here = i32(now_read.x);
    for (var i = 0; i < 64; i++) {
        let k = here + (i & 31) - 9; let run = i >> 5; let b = bar(k, run, here); let h = strike(k, run); let fade = exp(-h.w * 2.6); var t: Tone; t.at = b.at; t.tilt = vec2f(cos(b.tilt), sin(b.tilt)); t.hit = h.rgb; t.age = h.w; t.kind = select(b.kind, 0., no_bar(k));
        t.dip = .035 * fade * cos(h.w * 17.); let a = fade * .22 * sin(h.w * 13.); t.swing = vec2f(cos(a), sin(a)); bars[i] = t;
    }
    let r_ = i32(now_read.x) + 3;
    let dark = 1. + 3.5 * mix(f32(world_of(r_) == 1), f32(world_of(r_ + 7) == 1), smoothstep(56., 63., f32(in_world(r_)) + now_read.y));
    for (var i = 0; i < 4; i++) { balls[i] = vec4f(marble(i, 0., now_read), 0.); balls[i + 4] = vec4f(tint_now(i), 0.); }
    let d = dance(); balls[8] = vec4f(toy_place(here), dark); balls[9] = vec4f(cos(d.turn), sin(d.turn), d.sway, d.bob); balls[10] = vec4f(d.lift, cos(d.key), sin(d.key), 0.);
}
fn turned(p: vec2f, t: vec2f) -> vec2f { return vec2f(p.x * t.x + p.y * t.y, p.y * t.x - p.x * t.y); }
fn toy_step() -> i32 { let k = i32(now_read.x) + 3; return ((k - 14 + 16) >> 5) * 32 + 14; }
fn toy_at(here: i32) -> vec3f { return balls_read[8].xyz; }
fn toy_place(here: i32) -> vec3f { let k = toy_step(); let x = f32(k - here) * STEP; return vec3f(x, -FALL * x + .82, .66); }
fn camera(m: Mood) -> Camera {
    let t = frame.time; let shape = frame.size.x / frame.size.y; let u = beat.part; let k = i32(beat.step) + 3; let d = f32(((k - 14 + 16) >> 5) * 32 + 14) - beat.step - u - 3.2;
    let toy = smoothstep(9., 5., abs(d)); let wide = max(1., .88 / shape);
    let x = u * STEP + select(1.9, .9, shape < 1.); let aim = vec3f(x, -FALL * x - .52 + .74 * toy, .38);
    let side = -.30 + .13 * sin(t * .071); let up = .30 + .09 * sin(t * .053 + 1.); let far = (5.5 + .4 * sin(t * .043 + 2.) + 1.35 * toy) * wide;
    var c = look(aim + normalize(vec3f(sin(side), up, cos(side))) * far, aim, 3.6, .012 * sin(t * .061)); c.blur = .022; return c;
}
// --- the dinosaur, measured from a drawing of him from three sides; his feet stand at y = 0 ---
fn egg(p: vec3f, r: vec3f) -> f32 { let k = length(p / r); return k * (k - 1.) / max(length(p / (r * r)), 1e-4); }
fn cap3(p: vec3f, a: vec3f, b: vec3f, ra: f32, rb: f32) -> f32 { let q = p - a; let d = b - a; let h = clamp(dot(q, d) / dot(d, d), 0., 1.); return length(q - d * h) - mix(ra, rb, h); }
fn first(a: vec2f, d: f32, kind: f32) -> vec2f { return select(a, vec2f(d, kind), d < a.x); }
struct Dance { turn: f32, sway: f32, bob: f32, lift: f32, key: f32 }
fn dance() -> Dance {
    let u = now_read.y; let k = i32(now_read.x); let s = f32(k & 1) + u; let m = mood_read; let big = .45 + .75 * m.all + .4 * m.bass;
    let round_ = f32(k & 15) + u; let spin = 2. * PI * smoothstep(2., 6.5, round_);
    return Dance(-.38 + .42 * sin(2. * PI * (round_ / 8.)) * .8 + spin, sin(PI * s) * .13 * big, (.5 - .5 * cos(2. * PI * u)) * .11 * big, sin(PI * s), (f32(k & 63) + u) * .55);
}
/// 20 skin, 21 orange, 22 cream, 23 brass, 24 steel, 25 rubber, 26 mouth, 27 teeth, 28 drum, 29 ring
fn toy(world: vec3f) -> vec2f {
    let da = balls_read[9]; let db = balls_read[10]; var p = world / TOY; let r = length(p.xz);
    // The music box under him.
    var d = vec2f(thick(r - 1.00, p.y + .045, .045, .02), 23.);
    d = first(d, thick(r - .94, p.y + .30, .23, .02), 28.); d = first(d, thick(r - .985, abs(p.y + .30) - .215, .030, .015), 23.); d = first(d, thick(r - .80, p.y + .57, .05, .02), 23.);
    let a = atan2(p.x, p.z); let bead = (fract(a / (2. * PI) * 44.) - .5) * 2. * PI / 44. * .97; d = first(d, length(vec3f(bead, r - .955, abs(p.y + .30) - .160)) - .024, 23.);
    d = first(d, box(p - vec3f(0., -.62, -.72), vec3f(.13, .07, .68), .03), 23.); d = first(d, box(p - vec3f(0., -.72, -1.36), vec3f(.20, .34, .035), .02), 23.);
    if (p.y < -.02) { return vec2f(d.x * TOY, d.y); }
    let c = da.x; let s = da.y; p = vec3f(p.x * c - p.z * s, p.y, p.x * s + p.z * c);
    p.y -= da.w * smoothstep(.1, .5, p.y); p.x -= da.z * smoothstep(.1, 1.8, p.y) * 1.6; let side = select(-1., 1., p.x > 0.);
    let up = max(side * db.x, 0.); let q = vec3f(abs(p.x), p.yz);
    // Body, head and jaw.
    var skin = egg(p - vec3f(0., .60, .03), vec3f(.42, .42, .41)); skin = blend(skin, egg(p - vec3f(0., .93, .0), vec3f(.32, .36, .31)), .16);
    skin = blend(skin, cap3(p, vec3f(0., .50, -.18), vec3f(0., .36, -.58), .31, .165), .12); skin = blend(skin, cap3(p, vec3f(0., .36, -.58), vec3f(0., .46, -.97), .165, .025), .10);
    let nod = p - vec3f(0., 1.25, 0.); let h = vec3f(nod.x, nod.y, nod.z) + vec3f(0., 1.25, 0.);
    var head = egg(h - vec3f(0., 1.50, -.10), vec3f(.425, .355, .36)); head = blend(head, egg(h - vec3f(0., 1.515, .27), vec3f(.335, .205, .33)), .14); head = blend(head, egg(h - vec3f(0., 1.255, .20), vec3f(.34, .185, .30)), .10);
    let open = max(egg(h - vec3f(0., 1.445, .50), vec3f(.225, .20, .32)), h.y - 1.435 + .25 * h.x * h.x);
    skin = blend(skin, head, .07); d = first(d, max(skin, .012 - open * .9), 20.);
    if (h.z > .1) { d = first(d, max(skin + .035, max(-(open + .02), -.1)), 26.); d = first(d, egg(h - vec3f(0., 1.265, .36), vec3f(.13, .05, .17)), 26.);
        let tooth = min(cap3(q, vec3f(.112, 1.445, .515), vec3f(.112, 1.385, .505), .038, .010), cap3(q, vec3f(.082, 1.255, .465), vec3f(.082, 1.315, .475), .032, .010)); d = first(d, tooth, 27.); }
    // Legs and feet; he lifts one after the other.
    let l = q - vec3f(0., .20 * up, .10 * up); var leg = egg(l - vec3f(.345, .40, -.05), vec3f(.195, .285, .245)); leg = blend(leg, cap3(l, vec3f(.33, .30, -.04), vec3f(.325, .12, -.03), .16, .145), .06); leg = blend(leg, max(egg(l - vec3f(.323, .085, .0), vec3f(.170, .115, .215)), -l.y), .05);
    d.x = blend(d.x, leg, .035); if (leg < d.x + .01 && d.y != 23.) { d.y = 20.; }
    let toe = vec3f(abs(l.x - .323) - .055, l.y - .058, l.z - .175); d = first(d, min(egg(vec3f(abs(l.x - .323) - .105, toe.y, l.z - .155), vec3f(.050, .058, .062)), egg(vec3f(l.x - .323, toe.yz), vec3f(.052, .060, .062))), 22.);
    // Arms swing against each other.
    let wave = side * db.x * .10; let hand = vec3f(.52, 1.06 + wave, .17 + .04 * up); let arm = blend(cap3(q, vec3f(.27, .93, .03), vec3f(.425, .885 + wave * .4, .10), .115, .115), cap3(q, vec3f(.425, .885 + wave * .4, .10), hand, .115, .092), .05); let was = d.x; d.x = blend(d.x, arm, .05); if (arm < was) { d.y = 20.; }
    let pad = q - hand - vec3f(.0, .082, .035); d = first(d, min(length(pad) - .026, min(length(pad - vec3f(-.048, -.018, .008)) - .024, length(pad - vec3f(.046, -.022, .008)) - .024)), 22.);
    // Spikes down his back.
    if (p.z < .05) {
        var spike = array<vec4f, 8>(vec4f(1.930, -.24, .145, .125), vec4f(1.690, -.430, .135, .125), vec4f(1.385, -.455, .125, .115), vec4f(1.10, -.375, .115, .105), vec4f(.855, -.385, .100, .10), vec4f(.635, -.560, .085, .085), vec4f(.530, -.740, .066, .066), vec4f(.485, -.895, .050, .05));
        var e = 9.; for (var i = 0; i < 8; i++) { let v = spike[i]; e = min(e, length((p - vec3f(0., v.x, v.y)) * vec3f(v.z / v.w, 1., 1.)) - v.z); } d = first(d, e * .92, 21.);
        // The key turns while he dances.
        let k = p - vec3f(0., .66, -.44); let axis = normalize(vec3f(0., .66, -.75)); let far = dot(k, axis); let flat_ = k - axis * far; let e2 = cross(axis, vec3f(1., 0., 0.)); let w = turned(vec2f(flat_.x, dot(flat_, e2)), db.yz);
        var key = min(thick(length(w) - .042, far - .22, .24, .01), thick(length(w) - .065, abs(far - .22) - .05, .022, .008)); let ring = vec2f(length(vec2f(abs(w.x) - .125, far - .56)) - .105, w.y); key = min(key, thick(abs(ring.x) - .042, ring.y, .032, .014)); d = first(d, key, 23.);
    }
    // Headphones.
    let ear = q - vec3f(0., 1.40, -.16); let er = length(ear.yz); d = first(d, thick(er - .200, ear.x - .445, .045, .03), 25.); d = first(d, thick(er - .185, ear.x - .535, .050, .022), 24.); d = first(d, length(vec2f(er - .183, ear.x - .535)) - .021, 29.);
    let band = vec2f(length(vec2f(p.x, p.y - 1.44)) - .515, p.z + .16 - (p.y - 1.44) * .32); if (p.y > 1.44) { d = first(d, rect(band, vec2f(.017, .055), .014), 24.); }
    return vec2f(d.x * TOY * .80, d.y);
}
// --- everything on the wall ---
fn tone(q: vec3f, b: Tone) -> vec2f {
    let kind = b.kind;
    if (kind == 3.) {
        // A gold disc on a stem swings when it is hit.
        let c = turned(q.xy, b.swing); let v = vec3f(c.x, c.y, q.z); let r = length(v.xz); let face = .045 * exp(-r * r * 170.) - .30 * r * r;
        var d = vec2f(max(abs(v.y - face) - .007, r - .285) * .72, 3.); d = first(d, thick(length(v.xz) - .022, v.y - .055, .016, .006), 5.);
        let stem = min(max(length(q.xz) - .012, max(q.y, -.27 - q.y)), max(length(vec2f(q.x, q.y + .26)) - .012, q.z)); d = first(d, stem, 5.); return first(d, thick(length(vec2f(q.x, q.y + .26)) - .045, q.z + .49, .014, .006), 5.);
    }
    let v = q + vec3f(0., b.dip, 0.); let glass = kind == 4.;
    var d = vec2f(box(v, select(vec3f(.262, .044, .265), vec3f(.275, .036, .105), glass), select(.032, .010, glass)), kind);
    let x = abs(v.x) - .165; let long = select(.27, .11, glass);
    d = first(d, max(length(vec3f(x, v.y - .040, (abs(v.z - .0) - long * .62))) - .023, -v.y), 5.);
    if (v.z < 0.) { d = first(d, max(length(vec2f(x, v.y)) - .0115, v.z + long * .8), 5.); d = first(d, thick(length(vec2f(x, v.y)) - .036, q.z + .492, .014, .006), 5.); }
    return d;
}
fn rails(p: vec3f, run: i32, s: f32) -> f32 {
    let c = rail(s, p.x, run); let e = .02; let n = rail(s + e / STEP, p.x + e, run); let lean = 1. / length(vec2f(n.y - c.y, e) / e); let side = 1. / length(vec2f(n.z - c.z, e) / e);
    let y = (p.y - c.y) * lean; let z = (p.z - c.z) * side; let ends = max(-.12 - s, s - 6.12) * STEP;
    var d = max(length(vec2f(y, abs(z) - .072)) - .0125, ends);
    let b = (fract(s * 2.) - .5) * STEP / 2.; d = min(d, max(max(length(vec2f(b, y + .018)) - .010, abs(z) - .075), ends));
    let f = (fract(s) - .5) * STEP; let post = max(length(vec2f(f, y + .018)) - .0115, p.z - c.z + .05); d = min(d, max(min(post, thick(length(vec2f(f, y + .018)) - .038, p.z - .012, .014, .006)), ends)); return d * .8;
}
fn things(p: vec3f, with_toy: bool) -> vec2f { return everything(p, with_toy, .05); }
fn everything(p: vec3f, with_toy: bool, slack: f32) -> vec2f {
    var d = vec2f(.6, 0.); let here = i32(now_read.x); let f = p.x / STEP; let near = round(f); let s = f + now_read.x;
    for (var run = 0; run < 2; run++) {
        let off = abs(p.y + FALL * p.x + f32(run) * APART + .05) - .36; if (off > slack + .04) { d.x = min(d.x, off); continue; }
        for (var j = 0; j < 2; j++) {
            // The next bar is too far away to matter from most places.
            if (j == 1) { let gap = .30 - abs(f - near) * STEP; if (gap > min(slack, d.x)) { d.x = min(d.x, gap); continue; } }
            let k = i32(near) + here + select(0, select(-1, 1, f > near), j == 1); let b = bars_read[slot(k, run)]; if (b.kind == 0.) { continue; }
            let q = p - b.at; let e = tone(vec3f(turned(q.xy, b.tilt), q.z), b); if (e.x < d.x) { d = e; }
        }
        let zone = f32(in_world(i32(floor(s)))) + fract(s); if (zone > 56.) { let e = rails(p, run, zone - 57.); if (e < d.x) { d = vec2f(e, 5.); } }
    }
    if (with_toy) { let q = p - toy_at(here); let far = length(q - vec3f(0., .38, 0.)) - .86; if (far > slack) { d.x = min(d.x, far); } else { let e = toy(q); if (e.x < d.x) { d = e; } } }
    return d;
}
fn normal(p: vec3f, toy_: bool) -> vec3f { let e = vec2f(.0012, -.0012); return normalize(e.xyy * things(p + e.xyy, toy_).x + e.yyx * things(p + e.yyx, toy_).x + e.yxy * things(p + e.yxy, toy_).x + e.xxx * things(p + e.xxx, toy_).x); }
/// Whether a ray comes near the dinosaur.
fn meets_toy(o: vec3f, d: vec3f, room_: f32) -> bool { let q = toy_at(0) + vec3f(0., .38, 0.) - o; let far = q - d * max(dot(q, d), 0.); return dot(far, far) < (.88 + room_) * (.88 + room_); }
fn toy_near(x: f32) -> bool { return abs(x - toy_at(i32(now_read.x)).x) < 2.6; }
fn shadow(o: vec3f, soft: f32) -> f32 {
    let l = normalize(KEY); let with_toy = meets_toy(o, l, .05); let high = select(.86, 1.40, with_toy); var t = .03; var s = 1.;
    for (var i = 0; i < 24; i++) { let p = o + l * t; if (p.z > high) { break; } let d = everything(p, with_toy, .28).x; s = min(s, .5 + .5 * d / (soft * (t + .10))); if (s < .005) { return 0.; } t += clamp(d, .028, select(.24, .15, with_toy)); }
    for (var i = 0; i < 4; i++) { let q = balls_read[i].xyz - o; let far = dot(q, l); if (far > 0.) { let d = length(q - l * far) - BALL; s = min(s, max(.5 + .5 * d / (soft * (far + .10)), .22)); } }
    s = clamp(s, 0., 1.); return s * s * (3. - 2. * s);
}
/// Coloured light from the bars just hit and from the marbles.
fn glows(p: vec3f, n: vec3f, reach: f32) -> vec3f {
    var c = vec3f(0.); let here = i32(now_read.x); let near = i32(round(p.x / STEP)) + here;
    for (var run = 0; run < 2; run++) { for (var k = near - 2; k <= near + 2; k++) {
        let i = slot(k, run); if (bars_read[i].age > 3.5) { continue; } let q = bars_read[i].at + vec3f(0., .05, .0) - p; let r = dot(q, q); if (r > 2.89) { continue; } c += bars_read[i].hit * (.35 + .65 * max(dot(n, q) / sqrt(r), 0.)) * (.30 / (.05 + r * reach)) * smoothstep(1.7, .6, sqrt(r)); } }
    for (var i = 0; i < 4; i++) { let q = balls_read[i].xyz - p; let r = dot(q, q); c += balls_read[i + 4].rgb * (.4 + .6 * max(dot(n, q) / sqrt(r), 0.)) * .035 * night() / (.04 + r * reach); }
    return c;
}
/// How dark the world is where we look: marbles glow more there.
fn night() -> f32 { return balls_read[8].w; }
struct Place { paint: vec3f, key: f32 }
fn place_of(w: i32, g: f32) -> Place {
    if (w == 0) { return Place(mix(vec3f(.185, .105, .240), vec3f(.47, .165, .110), smoothstep(0., 1., g)), 1.); }
    if (w == 1) { return Place(mix(vec3f(.020, .024, .200), vec3f(.060, .020, .170), g), .42); }
    if (w == 2) { return Place(mix(vec3f(.05, .36, .23), vec3f(.03, .27, .30), g), .95); }
    return Place(mix(vec3f(.42, .125, .260), vec3f(.26, .13, .38), g), 1.);
}
fn place_at(x: f32) -> Place {
    let s = now_read.x + x / STEP; let k = i32(floor(s)); let z = f32(in_world(k)) + fract(s); let a = place_of(world_of(k), z / 57.); let b = place_of((world_of(k) + 1) & 3, 0.); let f = smoothstep(56.5, 63.5, z);
    return Place(mix(a.paint, b.paint, f), mix(a.key, b.key, f));
}
/// Light on the wall, for a picture three eighths as large: colour from the bars, and the shadow in a.
fn wall_point(o: vec3f, d: vec3f) -> vec3f { return o - d * (o.z / d.z); }
@fragment fn cover(@builtin(position) at: vec4f) -> @location(0) vec4f {
    let p = wall_point(eye_read.at, ray(at.xy / ceil(frame.size * .375))); return vec4f(glows(p, vec3f(0., 0., 1.), 3.2), shadow(vec3f(p.xy, .004), .13));
}
/// The studio round it: a large soft window up on the right, a strip on the left, and the wall itself.
fn room(p: vec3f, r: vec3f, rough: f32) -> vec3f {
    let w = place_at(p.x + r.x * .4); let e = .06 + rough * .7;
    let a = normalize(vec3f(.42, .72, .55)); let t = normalize(cross(vec3f(0., 1., 0.), a)); let b = cross(a, t); let q = vec2f(dot(r, t), dot(r, b));
    var c = vec3f(1., .95, .88) * 3.4 * smoothstep(e, -e * .5, abs(q.x) - .30) * smoothstep(e, -e * .5, abs(q.y) - .17) * step(0., dot(r, a)) / (1. + rough * 2.);
    c += vec3f(.75, .85, 1.) * 1.5 * smoothstep(e, -e * .5, abs(r.x + .72) - .07) * smoothstep(e, -e * .5, abs(r.y - .25) - .45) * smoothstep(-.1, .2, r.z) / (1. + rough * 2.);
    c *= mix(.35, 1., w.key); return c + w.paint * w.key * mix(.30, .75, smoothstep(.3, -.6, r.z)) + vec3f(.05, .05, .06) * (.6 + .6 * r.y);
}
/// Turned metal gathers light in streaks that run from its middle.
fn streaks(q: vec2f, v: vec3f) -> f32 { let a = atan2(q.y, q.x) - .9 - v.x * 1.5; let b = cos(a); return pow(b * b, 14.) + .45 * pow(1. - b * b, 22.) + .10; }
struct Look { color: vec3f, rough: f32, f0: vec3f, glow: vec3f }
fn candy(i: i32) -> vec3f { var c = array<vec3f, 8>(vec3f(.74, .050, .065), vec3f(.76, .105, .34), vec3f(.34, .15, .66), vec3f(.32, .55, .012), vec3f(.012, .34, .58), vec3f(.05, .52, .32), vec3f(.68, .54, .30), vec3f(.80, .24, .010)); return c[i & 7]; }
fn surface(p: vec3f, kind: f32) -> Look {
    var s = Look(vec3f(.5), .25, vec3f(.045), vec3f(0.)); let here = i32(now_read.x);
    if (kind < 5.) {
        let run = select(0, 1, abs(p.y + FALL * p.x + APART) < abs(p.y + FALL * p.x)); let k = i32(round(p.x / STEP)) + here; let w = world_of(k); let b = bars_read[slot(k, run)]; let hit = vec4f(b.hit, b.age); let q = p - b.at;
        // Each bar also has its own part of the sound and shimmers with it.
        let own = part_of(hash(k, 41)) ; let middle = exp(-dot(q.xz, q.xz) * 9.);
        if (kind == 1.) {
            s.color = candy(i32(hash(k, 51) * 2.) * 3 + k); if (w == 2) { s.color = select(vec3f(.62, .115, .030), vec3f(.085, .032, .014), run == 1); } if (w == 3) { let dark = ((k * 5 + run * 2) % 7) < 2; s.color = select(vec3f(.56, .47, .31), vec3f(.012, .011, .014), dark); }
            s.rough = .20; s.glow = s.color * own * .30 + hit.rgb * (.55 + 1.7 * middle);
        } else if (kind == 2.) { let g = noise2(p.xz * 90.) * .5 + noise2(p.xz * 31.) * .5; s.color = vec3f(.030, .031, .037) * (.7 + .6 * g); s.rough = .34 + .12 * g; s.f0 = vec3f(.06); s.glow = hit.rgb * (.45 + 2.2 * middle) + vec3f(.05, .06, .09) * own; }
        else if (kind == 3.) { let r = length(q.xz); let groove = noise2(vec2f(r * 260., 2.)) * .6 + noise2(vec2f(r * 90., 5.)) * .4; s.color = vec3f(.05, .028, .006); s.f0 = vec3f(1.10, .66, .20) * (.72 + .45 * groove); s.rough = .20 + .16 * groove; s.glow = hit.rgb * (.25 + 1.4 * middle) * (.6 + .8 * groove) + vec3f(1., .52, .13) * (streaks(q.xz, normalize(eye_read.at - p)) * (.55 + .5 * groove) * mix(.5, .8, place_at(p.x).key) + own * .12); }
        else { let near_ = vec3f(.275, .036, .105) - abs(vec3f(turned(q.xy, b.tilt), q.z)); let edge = smoothstep(.020, .006, near_.x + near_.y + near_.z - min(near_.x, min(near_.y, near_.z)) - max(near_.x, max(near_.y, near_.z))); s.color = vec3f(.03); s.rough = .06; s.glow = hit.rgb * (.9 + 1.2 * middle) + vec3f(.55, .75, 1.) * (.015 + .22 * own + .55 * edge * mix(.6, 1., place_at(p.x).key)); s.f0 = vec3f(.09); }
        return s;
    }
    if (kind == 5.) { s.color = vec3f(.02); s.f0 = vec3f(.66, .67, .70); s.rough = .20; return s; }
    let t = (p - toy_at(here)) / TOY; let da = balls_read[9]; let c = da.x; let sn = da.y;
    if (kind == 28.) {
        // Cream drum with little brass notes.
        s.color = vec3f(.80, .70, .52); s.rough = .3; let a = (atan2(t.x, t.z) + now_read.x * 0.) / (2. * PI) * 7.; let i = floor(a); let q = vec2f((a - i - .5) * .50, (t.y + .30 + .04 * sin(i * 2.4)) * .60); let ball = length((q + vec2f(.03, .06)) * vec2f(.8, 1.1)) - .032; let stem = max(abs(q.x - .004) - .008, abs(q.y - .0) - .065); let flag = max(abs(q.y - .060 + .55 * (q.x - .004)) - .012, abs(q.x - .035) - .032);
        let ink = smoothstep(.004, -.004, min(ball, min(stem, flag))); if (ink > .5) { s.color = vec3f(.05, .03, .01); s.f0 = vec3f(1., .66, .26); s.rough = .25; } return s; }
    if (kind == 23.) { let r = length(t.xz); s.color = vec3f(.05, .03, .01); s.f0 = vec3f(1.05, .68, .26); s.rough = .22 + .10 * noise2(vec2f(r * 140., 3.)); if (t.y > -.03 && t.y < .01) { s.glow = vec3f(1., .52, .13) * streaks(t.xz, normalize(eye_read.at - p)) * (.45 + .4 * noise2(vec2f(r * 90., 3.))) * mix(.5, .8, place_at(p.x).key); } return s; }
    if (kind == 24.) { s.color = vec3f(.03); s.f0 = vec3f(.70, .71, .74); s.rough = .24; s.glow = vec3f(.10, .10, .11); return s; }
    if (kind == 25.) { s.color = vec3f(.045, .048, .060); s.rough = .45; return s; }
    if (kind == 21. || kind == 29.) { s.color = vec3f(1., .235, .012); s.rough = .16; return s; }
    if (kind == 22.) { s.color = vec3f(.88, .76, .52); s.rough = .22; return s; }
    if (kind == 27.) { s.color = vec3f(.92, .90, .84); s.rough = .12; return s; }
    if (kind == 26.) { s.color = select(vec3f(.42, .020, .030), vec3f(.90, .16, .20), t.y - da.w < 1.325); s.rough = .22; return s; }
    // His skin: teal, with a cream belly, eyes shut from smiling and pink cheeks.
    var q = vec3f(t.x * c - t.z * sn, t.y, t.x * sn + t.z * c); q.y -= da.w * smoothstep(.1, .5, q.y); q.x -= da.z * smoothstep(.1, 1.8, q.y) * 1.6; let m = vec3f(abs(q.x), q.yz);
    s.color = vec3f(.022, .345, .300); s.rough = .15;
    let belly = length(vec2f(q.x / .285, (q.y - .635) / .405)); if (belly < 1. && q.z > .12) { s.color = vec3f(.86, .72, .46); let bend = q.y + .10 * q.x * q.x; var line = 9.; for (var i = 0; i < 4; i++) { line = min(line, abs(bend - (.385 + .160 * f32(i)))); } s.color *= mix(.55, 1., smoothstep(.004, .012, line)) * mix(.6, 1., smoothstep(1., .975, belly)); }
    if (q.z < -.42 && q.y < .37 + .10 * (-q.z - .42)) { s.color = vec3f(.86, .72, .46); }
    if (q.y > 1.2) {
        let e = m - vec3f(.305, 1.545, .235); let across = dot(e, normalize(vec3f(.62, 0., -.78))); let eye_ = abs(length(vec2f(across, e.y * .95)) - .056) - .0125;
        s.color = mix(vec3f(.006, .008, .010), s.color, max(smoothstep(-.003, .003, eye_), step(e.y, -.004))); s.color = mix(vec3f(.92, .26, .27), s.color, smoothstep(.056, .064, length(m - vec3f(.365, 1.395, .19))));
        s.color *= mix(.25, 1., smoothstep(.010, .022, length(m.xy - vec2f(.090, 1.600)) + step(q.z, .2)));
    }
    return s;
}
fn lit_by(p: vec3f, n: vec3f, v: vec3f, s: Look, full: bool) -> vec3f {
    let l = normalize(KEY); let w = place_at(p.x); var sh = 1.; if (full && dot(n, l) > 0.) { sh = shadow(p + n * .006, .10); }
    var dark = 1.; if (full) { let toy_ = distance(p, toy_at(0) + vec3f(0., .38, 0.)) < 1.1; let a = things(p + n * .05, toy_).x; let b = things(p + n * .13, toy_).x; dark = clamp(.25 + .45 * a / .05 + .30 * b / .13, 0., 1.) * mix(.6, 1., smoothstep(0., .25, p.z)); }
    let sun = vec3f(1., .93, .84) * 2.3 * w.key; var c = s.glow + (s.color * max(dot(n, l), 0.) * .9 + min(gloss(n, v, l, max(s.rough, .2), s.f0), vec3f(1.5)) * .5) * sun * sh;
    c += s.color * dark * ((vec3f(.20, .21, .26) * (.65 + .35 * n.y)) * mix(.4, 1., w.key) + w.paint * w.key * .35 * max(-n.z * .5 + .5, 0.)); c += s.color * glows(p, n, 5.) * .9 * dark;
    let f = s.f0 + (max(vec3f(1. - s.rough), s.f0) - s.f0) * pow(1. - max(dot(n, v), 0.), 5.); let r = reflect(-v, n);
    return c + (room(p, r, s.rough) + glows(p + r * .25, r, 5.) * .5) * f * mix(.35, 1., dark);
}
fn wall_color(p: vec3f, uv: vec2f) -> vec3f {
    let w = place_at(p.x); let grain = noise2(p.xy * 140. + vec2f(now_read.x * STEP * 140., 0.) * 0.) * .5 + noise2(p.xy * 47.) * .5; let k = textureSampleLevel(covers, linear, uv, 0.);
    let fall = 1. + .14 * (p.y + FALL * p.x + .6) ; let light = vec3f(1., .94, .86) * (.86 * mix(.10, 1., k.a)) * fall + vec3f(.17, .18, .24);
    return w.paint * (.965 + .07 * grain) * (light * w.key * 1.12 + k.rgb * 2.6) + k.rgb * vec3f(.30) ;
}
/// A glass marble with coloured ribbons wound inside it.
fn glass_ball(o: vec3f, d: vec3f, i: i32, t: f32, at: vec3f) -> vec3f {
    let p = o + d * t; let n = (p - at) / BALL; let tint = balls_read[i + 4].rgb; let inside = refract(d, n, 1. / 1.5); let long = -2. * dot(inside, n); let roll = f32(i) * 1.7 - (now_read.x % 64. + now_read.y) * 2. * PI * 50. / 64.;
    var c = vec3f(0.); var left = 1.; let steps = 15;
    for (var j = 0; j < steps; j++) {
        var q = n + inside * long * (f32(j) + .5) / f32(steps); let xy = turn2(q.xy, roll); q = vec3f(xy, q.z); let zz = turn2(q.xz, .5); q = vec3f(zz.x, q.y, zz.y);
        let r = length(q.yz); let a = atan2(q.z, q.y) * 3. + q.x * 5.; let ribbon = smoothstep(.25, .80, sin(a)) * smoothstep(.90, .80, length(q)) * smoothstep(.26, .40, r);
        let light = .55 + .45 * dot(normalize(q + .001), vec3f(.5, .62, .6)); c += left * ribbon * tint * light * .60; left *= 1. - ribbon * .45;
    }
    let out_at = n + inside * long; var leave = refract(inside, -out_at, 1.5); if (dot(leave, leave) < .5) { leave = reflect(inside, -out_at); }
    let b = at + out_at * BALL; var seen = room(b, leave, .1) * .55; if (leave.z < -.05) { let w = b - leave * (b.z / leave.z); let e = place_at(clamp(w.x, -9., 9.)); seen = e.paint * e.key * .95 + glows(vec3f(w.xy, 0.), vec3f(0., 0., 1.), 3.2) * .3; }
    let shine = pow(max(dot(-out_at, -normalize(KEY)), 0.), 6.); // light gathered at the far side
    c += left * seen * mix(vec3f(1.), tint, .25) + tint * shine * .5 + tint * .10 * night();
    let f = .04 + .96 * pow(1. - max(dot(-d, n), 0.), 5.); return c * (1. - f) + room(p, reflect(d, n), .02) * min(f * 1.4, 1.);
}
struct Hit { far: f32, kind: f32 }
fn meet(o: vec3f, d: vec3f, begin: f32, steps: i32) -> Hit {
    let last = o.z / -d.z; let w = o + d * last; let toy_ = meets_toy(o, d, .0); let high = select(.86, 1.42, toy_); var t = max((high - o.z) / d.z, begin);
    for (var i = 0; i < steps && t < last; i++) { let q = things(o + d * t, toy_); if (q.x < .0011) { return Hit(t, q.y); } t += q.x * .92; }
    return Hit(1e3, 0.);
}
/// How far every block of 8 by 8 points is empty, so that the picture itself starts close to things.
@fragment fn clear_way(@builtin(position) at: vec4f) -> @location(0) vec4f {
    let o = eye_read.at; let d = ray(at.xy * 8. / frame.size); let last = o.z / -d.z; let wide = 6.6 * 2. / frame.size.y / eye_read.zoom; let toy_ = meets_toy(o, d, .06); var t = max((select(.88, 1.44, toy_) - o.z) / d.z, 0.) * .985;
    for (var i = 0; i < 48; i++) { let q = everything(o + d * t, toy_, .09).x; if (q < wide * t * 1.15) { return vec4f(max(t - wide * t * .3, 0.)); } t += (q - wide * t) * .92; if (t > last * 1.02) { return vec4f(1e3); } }
    return vec4f(t);
}
@fragment fn paint(@builtin(position) at: vec4f) -> @location(0) vec4f {
    let o = eye_read.at; let uv = at.xy / frame.size; let d = ray(uv); let begin = textureLoad(ways, min(vec2i(at.xy) / 8, vec2i(textureDimensions(ways)) - 1), 0).x; var h = Hit(1e3, 0.); if (begin < 100.) { h = meet(o, d, begin, 64); } var out: vec4f;
    if (h.far < 100.) {
        let p = o + d * h.far; let n = normal(p, h.kind >= 20.); let s = surface(p, h.kind); var c = lit_by(p, n, -d, s, true);
        if (h.kind == 4.) { let w = wall_point(p, normalize(d + vec3f(-n.xy * .25, 0.))); c += (wall_color(w, uv) * .72) * vec3f(.85, .95, 1.); }
        out = vec4f(c, h.far);
    } else { let p = wall_point(o, d); out = vec4f(wall_color(p, uv), -o.z / d.z); }
    for (var i = 0; i < 4; i++) { let m = balls_read[i].xyz; let q = o - m; let b = dot(q, d); let e = b * b - dot(q, q) + BALL * BALL; if (e > 0.) { let t = -b - sqrt(e); if (t < out.a) { out = vec4f(glass_ball(o, d, i, t, m), t); } } }
    return out;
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

// --- light behind the marbles and sparks where they land ---
@vertex fn trail_vertex(@builtin(vertex_index) v: u32, @builtin(instance_index) i: u32) -> Piece {
    let n = i32(i) / 36; let j = f32(i32(i) % 36); let a = marble(n, j / 36. * 1.15 + .02, now_read); let b = marble(n, (j + 1.) / 36. * 1.15 + .02, now_read); let ca = project(a); let cb = project(b); if (min(ca.z, cb.z) < .3) { return gone(); }
    let size = max(.017 * (1. - j / 40.) * eye_read.zoom / ca.z * frame.size.y * .5, .8); let fade = pow(1. - j / 36., 1.8);
    var o = piece(v, (ca.xy * vec2f(.5, -.5) + .5) * frame.size, (cb.xy * vec2f(.5, -.5) + .5) * frame.size, size, (tint_now(n) * 1.3 + .05) * fade * (.9 + .35 * night()), frame.size); o.far = length(a - eye_read.at); return o;
}
@vertex fn spark_vertex(@builtin(vertex_index) v: u32, @builtin(instance_index) i: u32) -> Piece {
    let n = i32(i) / 30; let k = i32(i) % 30; let r = runner(n); let u = now_read.y + r.ahead; let here = i32(now_read.x); let at = i32(floor(u)) + here - select(0, 1, k >= 15); let age = (now_read.x + u - f32(at)) / max(now_read.z, .5);
    if (no_bar(at) || age > .75) { return gone(); }
    let id = at * 40 + k; let a = hash(id, 61 + n) * 2. * PI; let speed = .35 + 1.0 * hash(id, 62 + n); let go = vec3f(cos(a) * speed * .8, (.55 + .9 * hash(id, 63 + n)) , sin(a) * speed * .6); let base = rest(at, r.run, here) - vec3f(0., BALL, 0.);
    let p = base + go * age + vec3f(0., -2.3 * age * age, 0.); let b = p - (go + vec3f(0., -4.6 * age, 0.)) * .026; let ca = project(p); let cb = project(b); if (min(ca.z, cb.z) < .3) { return gone(); }
    let loud = .4 + mood_read.pulse + select(mood_read.mid, mood_read.bass, r.run == 1); let size = max(.0026 * eye_read.zoom / ca.z * frame.size.y * .5, .75);
    var o = piece(v, (ca.xy * vec2f(.5, -.5) + .5) * frame.size, (cb.xy * vec2f(.5, -.5) + .5) * frame.size, size, mix(marble_tint(n, at), vec3f(1., .8, .5), .35) * loud * 2.6 * pow(max(1. - age / .75, 0.), 1.5) * (.5 + .4 * night()), frame.size); o.far = length(p - eye_read.at); return o;
}
@fragment fn line_light(o: Piece) -> @location(0) vec4f { if (o.far > textureLoad(solid, vec2i(o.pos.xy), 0).a + .06) { discard; } return vec4f(o.light * lit(o), 1.); }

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
