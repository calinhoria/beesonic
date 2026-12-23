// A mirror ball in the dark, hit by lasers, with smoke round it. No pictures: the ball is a ray meeting a sphere of flat
// tiles, and what a tile shows is what its own mirror really sees. The lasers reflected by the ball leave from the tile
// they hit, so they sweep and jump as it turns. The ball's radius is 1; y is up.
const PI = 3.14159265;
const ROWS = 34.;
const LASERS = 12u;
const RAYS = 24u;
const BEAMS = 48u;           // lasers, what the ball throws back of them, and thin rays of the two lamps
const LAMP_L = vec3f(-.786, .617, -.05);
const LAMP_R = vec3f(.927, .321, .19);
const CYAN = vec3f(.05, .72, 1.);
const PINK = vec3f(1., .07, .86);
const VIOLET = vec3f(.36, .13, 1.);
const BLUE = vec3f(.07, .22, 1.);
const TEAL = vec3f(.03, 1., .80);

struct Camera { at: vec3f, zoom: f32, right: vec3f, close: f32, up: vec3f, front: vec3f }
struct Beam { at: vec3f, long: f32, dir: vec3f, power: f32, color: vec3f, wide: f32 }
struct Mood { turn: f32, bass: f32, slow: f32, pulse: f32, beats: f32, since: f32, high: f32, all: f32, level: array<vec4f, 4>, eye: Camera, spot: array<vec4f, 9>, spot_color: array<vec4f, 9>, plane: array<vec4f, 48> }

@group(1) @binding(0) var<storage, read_write> beams: array<Beam, 48>;
@group(1) @binding(1) var<storage, read> beams_read: array<Beam, 48>;
@group(1) @binding(2) var<storage, read_write> mood: Mood;
@group(1) @binding(3) var<storage, read> mood_read: Mood;
@group(1) @binding(4) var haze: texture_3d<f32>;
@group(1) @binding(5) var haze_next: texture_storage_3d<rgba16float, write>;
@group(1) @binding(6) var linear: sampler;
@group(1) @binding(7) var tiled: sampler;
@group(1) @binding(8) var smoke_back: texture_2d<f32>;
@group(1) @binding(9) var smoke_front: texture_2d<f32>;
@group(1) @binding(10) var ball: texture_2d<f32>;
@group(1) @binding(11) var picture: texture_2d<f32>;
@group(1) @binding(12) var glow1: texture_2d<f32>;
@group(1) @binding(13) var glow2: texture_2d<f32>;
@group(1) @binding(14) var glow3: texture_2d<f32>;
@group(1) @binding(15) var glow4: texture_2d<f32>;
@group(1) @binding(16) var glow5: texture_2d<f32>;
@group(1) @binding(17) var glow6: texture_2d<f32>;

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

// --- the tiles ---
struct Tile { mid: vec3f, east: vec3f, north: vec3f, normal: vec3f, id: vec2i, size: vec2f }
fn turned(p: vec3f, a: f32) -> vec3f { let c = cos(a); let s = sin(a); return vec3f(p.x * c + p.z * s, p.y, p.z * c - p.x * s); }
fn tile_at(p: vec3f, turn: f32) -> Tile {
    var t: Tile;
    let lat = asin(clamp(p.y, -1., 1.));
    let row = clamp(floor((lat / PI + .5) * ROWS), 0., ROWS - 1.);
    let mid = ((row + .5) / ROWS - .5) * PI;
    let count = max(floor(2. * ROWS * cos(mid) + .5), 5.);
    let shift = hash(i32(row), 71) + turn / (2. * PI) * count;
    let along = atan2(p.x, p.z) / (2. * PI) * count - shift;
    let col = floor(along);
    let a = (col + .5 + shift) / count * 2. * PI;
    t.id = vec2i(i32(row), i32(col - floor(col / count) * count));
    t.mid = vec3f(sin(a) * cos(mid), sin(mid), cos(a) * cos(mid));
    t.east = vec3f(cos(a), 0., -sin(a));
    t.north = cross(t.mid, t.east);
    t.size = vec2f(2. * PI * cos(mid) / count, PI / ROWS);
    // Glued by hand: no two look quite the same way.
    let h = vec2f(hash(t.id.x, t.id.y * 3), hash(t.id.x + 211, t.id.y * 3 + 1)) - .5;
    t.normal = normalize(t.mid + (t.east * h.x + t.north * h.y) * .095);
    return t;
}

// --- sound, turning and lasers ---
@compute @workgroup_size(1) fn listen() {
    let dt = clamp(frame.motion.x, 0., .1);
    var m = mood;
    var low = 0.; for (var i = 0u; i < 6u; i++) { low += spectrum(i) / 6.; }
    var high = 0.; for (var i = 34u; i < 60u; i++) { high += spectrum(i) / 26.; }
    var all = 0.; for (var i = 0u; i < 64u; i++) { all += spectrum(i) / 64.; }
    m.since += dt;
    if (low > m.slow * 1.22 + .05 && low > m.bass + .02 && m.since > .26) { m.pulse = 1.; m.beats += 1.; m.since = 0.; }
    m.pulse *= exp(-dt * 5.5);
    m.slow += (low - m.slow) * (1. - exp(-dt * 2.2));
    m.bass += (low - m.bass) * (1. - exp(-dt * select(5., 26., low > m.bass)));
    m.high += (high - m.high) * (1. - exp(-dt * select(6., 30., high > m.high)));
    m.all += (all - m.all) * (1. - exp(-dt * 1.5));
    m.turn = (m.turn + dt * (.085 + .10 * m.all)) % (2. * PI * 4096.);
    for (var k = 0u; k < 16u; k++) {
        let at = f32(k) / 15. * 56.;
        let want = pow(clamp(mix(spectrum(u32(at)), spectrum(u32(at) + 1u), fract(at)) * (1. + 1.6 * f32(k) / 15.), 0., 1.), 1.5);
        let was = m.level[k / 4u][k % 4u];
        m.level[k / 4u][k % 4u] = was + (want - was) * (1. - exp(-dt * select(6., 32., want > was)));
    }
    mood = m;

    // Where each laser meets the ball, as an angle round it seen from the front, how much on our side, and its color.
    var place = array<vec3f, 12>(
        vec3f(2.62, .26, 0.), vec3f(2.86, 1.05, 1.), vec3f(3.02, .16, 3.), vec3f(3.22, .75, 2.), vec3f(3.42, .22, 0.), vec3f(3.80, .95, 4.),
        vec3f(.92, .30, 1.), vec3f(.62, .20, 1.), vec3f(.30, .24, 0.), vec3f(-.05, .30, 1.), vec3f(.50, .95, 4.), vec3f(-.42, .40, 2.));
    var colors = array<vec3f, 5>(CYAN, PINK, VIOLET, BLUE, TEAL);
    let t = frame.time;
    let view = camera();
    mood.eye = view;
    for (var k = 0u; k < LASERS; k++) {
        let q = place[k]; let f = f32(k);
        let level = m.level[k / 4u][k % 4u];
        let a = q.x + .10 * sin(t * (.13 + .017 * f) + f * 2.1);
        let hit = normalize(vec3f(cos(a), sin(a), q.y * mix(1., 2.6, view.close) + .10 * sin(t * .11 + f)));
        let b = q.x * 1. + .16 * sin(t * (.09 + .011 * f) + f * 1.3) + (hash(i32(k), 5) - .5) * .5;
        let start = hit + 11. * normalize(vec3f(cos(b), sin(b) * .8, (hash(i32(k), 9) - .35) * .55));
        let dir = normalize(hit - start);
        let on = .06 + 1.0 * level + .22 * m.pulse * step(.5, hash(i32(k), i32(m.beats)));
        beams[k] = Beam(start, 11., dir, on, colors[u32(q.z)], .0038);
        let tile = tile_at(hit, m.turn);
        beams[k + LASERS] = Beam(hit, 11., reflect(dir, tile.normal), on * .40, colors[u32(q.z)], .0038);
    }
    // Small lamps in the room; every beat moves some of them.
    for (var k = 0; k < 9; k++) {
        let place_of = select(i32(m.beats) + k * 17, 3, k < 4);
        let z = hash(k, place_of) * 1.7 - .95; let a = hash(k + 40, place_of) * 2. * PI;
        let on = select(m.pulse * 2.4, .16 + 1.5 * m.level[u32(k) % 4u][u32(k * 3) % 4u], k < 4);
        mood.spot[k] = vec4f(sin(a) * sqrt(1. - z * z), z, cos(a) * sqrt(1. - z * z), on);
        mood.spot_color[k] = vec4f(mix(colors[k % 3], vec3f(1.), .12) * on, 0.);
    }
    // The lamps are wide: many tiles throw a thin ray of them into the room.
    for (var k = 0u; k < RAYS; k++) {
        let y = 1. - 2. * (f32(k) + .5) / f32(RAYS);
        let around = f32(k) * 2.399963 + m.turn;
        let left = (k & 1u) == 0u;
        let lamp = select(LAMP_R, LAMP_L, left);
        let tile = tile_at(vec3f(sin(around) * sqrt(1. - y * y), y, cos(around) * sqrt(1. - y * y)), m.turn);
        let facing = dot(tile.normal, lamp);
        let on = smoothstep(.05, .35, facing) * (.035 + .16 * m.level[(k % 16u) / 4u][k % 4u] + .10 * m.pulse);
        beams[k + 2u * LASERS] = Beam(tile.mid, 9., reflect(-lamp, tile.normal), on, select(mix(PINK, VIOLET, hash(i32(k), 3)), mix(CYAN, BLUE, hash(i32(k), 3)), left), .010);
    }
    // A ray of the eye passes beam k at |dot(ray, plane)| times one over the sine between them: a quick way to skip it.
    for (var k = 0u; k < BEAMS; k++) {
        let b = beams[k];
        let reach = 9.5 * max(b.wide, 18. / (view.zoom * frame.size.y));
        mood.plane[k] = vec4f(cross(b.dir, view.at - b.at), select(reach, -1., b.power < .006));
    }
}

// --- the camera: the whole ball, then slowly in until single tiles fill the picture, and back ---
fn camera() -> Camera {
    let t = frame.time;
    var c: Camera;
    c.close = smoothstep(.12, .92, .5 - .5 * cos(t * 2. * PI / 66.));
    let far = exp(mix(log(3.30), log(1.56), c.close));
    let turn = .24 * sin(t * .083) - .22 * c.close;
    let rise = mix(-.03, .02, c.close) + .07 * sin(t * .061);
    let back = normalize(vec3f(sin(turn), rise, cos(turn)));
    c.at = back * far;
    let side = normalize(cross(-back, vec3f(0., 1., 0.)));
    let off = .47 * c.close;
    c.front = normalize(-back - side * tan(off) + vec3f(0., .012, 0.));
    let lean = .05 * sin(t * .071) * c.close;
    c.right = normalize(cross(c.front, vec3f(sin(lean), cos(lean), 0.)));
    c.up = cross(c.right, c.front);
    c.zoom = min(2.62, 2.85 * frame.size.x / frame.size.y);
    return c;
}
fn ray(c: Camera, uv: vec2f) -> vec3f {
    let s = (uv * 2. - 1.) * vec2f(frame.size.x / frame.size.y, -1.) / c.zoom;
    return normalize(c.front + c.right * s.x + c.up * s.y);
}
/// Where the ray meets the ball, or passes it closest: what is nearer is in front of the ball, and it has no jump at the rim.
fn parting(c: Camera, dir: vec3f) -> vec2f {
    let b = -dot(c.at, dir);
    let inside = b * b - dot(c.at, c.at) + 1.;
    return vec2f(b - sqrt(max(inside, 0.)), inside);
}

// --- smoke ---
fn flow(p: vec3f) -> vec4f { return textureSampleLevel(haze, tiled, p, 0.); }
fn density(p: vec3f) -> f32 {
    let t = frame.time;
    // It rises slowly, is carried along, and folds.
    var q = p * vec3f(.21, .17, .21) + vec3f(t * .0042, -t * .0085, t * .002);
    q += flow(q * .55).yzw * .085;
    q += flow(q * 1.45 + vec3f(0., -t * .004, 0.)).yzw * .034;
    let n = flow(q * 1.25).x;
    if (n < .021) { return .006; }
    let folds = flow(q * 2.3 + .37).x;
    let veil = max(1. - abs(folds) * 2.2, 0.);
    let low = .10 + .90 * smoothstep(.75, -.95, p.y + .5 * n);
    let body = smoothstep(.02, .50, n);
    let v2 = veil * veil;
    return body * (.035 + 6.5 * v2 * v2 * v2 * veil) * low + .006;
}
fn lamps_in_smoke(p: vec3f) -> vec3f {
    let m = mood_read.bass;
    let l = p - vec3f(-2.3, -.75, .1); let r = p - vec3f(2.3, -.75, .1);
    let u = p - vec3f(-2.8, 1.5, -.3); let v = p - vec3f(2.6, 1.4, -.3);
    return (BLUE * .66 + CYAN * .19) * (.22 + .80 * m) / (.45 + dot(l, l) * 1.1)
        + (VIOLET * .70 + PINK * .20) * (.22 + .80 * m) / (.45 + dot(r, r) * 1.1)
        + CYAN * .05 / (.4 + dot(u, u)) + PINK * .05 / (.4 + dot(v, v));
}
fn grain(at: vec2f) -> f32 { return fract(52.9829189 * fract(dot(at + 5.588238 * f32(u32(frame.time * 60.) % 64u), vec2f(.06711056, .00583715)))); }
fn march(c: Camera, dir: vec3f, near: f32, far: f32, steps: i32, jitter: f32) -> vec4f {
    let dt = (far - near) / f32(steps);
    var light = vec3f(0.); var left = 1.;
    if (near > far) { return vec4f(0.); }
    for (var i = 0; i < steps; i++) {
        let p = c.at + dir * (near + (f32(i) + jitter) * dt);
        let d = density(p);
        let stop = exp(-d * dt * .85);
        light += left * (1. - stop) * lamps_in_smoke(p);
        left *= stop;
    }
    return vec4f(light, 1. - left);
}
@fragment fn back_smoke(@builtin(position) at: vec4f) -> @location(0) vec4f {
    let c = mood_read.eye;
    let dir = ray(c, at.xy / (frame.size * .5));
    let part = parting(c, dir);
    if (part.y > .12) { return vec4f(0.); }
    let start = -dot(c.at, dir);
    return march(c, dir, start, start + 2.5, 36, grain(at.xy));
}
@fragment fn front_smoke(@builtin(position) at: vec4f) -> @location(0) vec4f {
    let c = mood_read.eye;
    let dir = ray(c, at.xy / (frame.size * .3333));
    let to = parting(c, dir).x;
    let s = march(c, dir, max(to - 1.7, .12), to, 9, grain(at.xy + 31.));
    return s * .55;
}

// --- lasers ---
/// Light of beam k along a ray that ends at far. pixel: how wide a pixel is at distance 1.
fn beam_light(k: u32, start: vec3f, dir: vec3f, far: f32, hidden: f32, pixel: f32) -> vec3f {
    let b = beams_read[k];
    let w = start - b.at;
    let across = dot(dir, b.dir);
    let sin2 = max(1. - across * across, 1e-4);
    let apart = dot(w, cross(dir, b.dir));
    let widest = max(b.wide, pixel * 9.);
    if (b.power < .006 || apart * apart > 90. * widest * widest * sin2) { return vec3f(0.); }
    let along = clamp((dot(w, b.dir) - across * dot(w, dir)) / sin2, 0., b.long);
    let t = dot(b.at + b.dir * along - start, dir);
    if (t <= .02) { return vec3f(0.); }
    let miss = b.at + b.dir * along - start - dir * t;
    let wide = max(b.wide, pixel * t * .85);
    let d2 = dot(miss, miss) / (wide * wide);
    // A bright core and the smoke lit beside it.
    let core = exp(-d2 * 1.4) * b.wide / wide;
    let soft = .0105 * max(1. / (1. + d2 * .06) - .157, 0.);
    if (core + soft < .0008) { return vec3f(0.); }
    let p = b.at + b.dir * along;
    let dusty = .42 + 1.5 * smoothstep(-.35, .7, flow(p * .55 + vec3f(0., -frame.time * .02, 0.)).x);
    let near = select(hidden, 1., t < far);
    let lens_near = smoothstep(.0, .9, t);
    let ends = smoothstep(11., 3., select(b.long - along, along, k >= LASERS));
    return mix(b.color, vec3f(1.), .05 * core) * (b.power * near * (core * 1.9 + soft) * dusty * min(inverseSqrt(sin2), 2.5) * ends * lens_near);
}

// --- what a mirror sees ---
fn lamp_colors(n: vec3f) -> vec3f { return CYAN * max(dot(n, LAMP_L), 0.) + mix(PINK, VIOLET, .25) * max(dot(n, LAMP_R), 0.); }
fn room(p: vec3f, r: vec3f) -> vec3f {
    // Smoke before a lamp marbles its light.
    let marble = .45 + 1.25 * smoothstep(-.45, .55, flow(r * 2.6 + p * .35 + vec3f(0., -frame.time * .01, 0.)).x);
    let l = acos(clamp(dot(r, LAMP_L), -1., 1.)); let q = acos(clamp(dot(r, LAMP_R), -1., 1.));
    let kick = .75 + .9 * mood_read.bass + .8 * mood_read.pulse;
    var sum = mix(CYAN, vec3f(1.), .35) * (15. * smoothstep(.115, .075, l) * kick + .42 * exp(-l * l * 11.)) + CYAN * vec3f(1., .8, .8) * .035 * exp(-l * l * 1.8);
    sum += mix(PINK, vec3f(1.), .35) * (15. * smoothstep(.115, .075, q) * kick) + PINK * (.60 * exp(-q * q * 11.)) + mix(PINK, VIOLET, .5) * .045 * exp(-q * q * 1.8);
    // Light from behind draws the rim.
    sum += marble * marble * (CYAN * .40 + .10) * pow(max(dot(r, normalize(vec3f(-.52, .05, -.85))), 0.), 14.) * 1.2;
    sum += marble * marble * (VIOLET * .45 + PINK * .2 + .06) * pow(max(dot(r, normalize(vec3f(.52, -.05, -.85))), 0.), 14.) * 1.4;
    sum += VIOLET * .035 * pow(max(-r.y, 0.), 2.);
    for (var k = 0; k < 9; k++) {
        let lamp = mood_read.spot[k];
        let d = 2. - 2. * dot(r, lamp.xyz);
        if (d > .3 || lamp.w < .01) { continue; }
        sum += mood_read.spot_color[k].rgb * marble * (smoothstep(.0169, .0025, d) + .10 * exp(-d * 14.));
    }
    // The smoke in front of the mirror.
    let s1 = p + r * .9; let s2 = p + r * 2.;
    sum += lamps_in_smoke(s1) * density(s1) * .55 + lamps_in_smoke(s2) * density(s2) * .85;
    return sum;
}

// --- the ball, and the rod it hangs from ---
fn rod(c: Camera, dir: vec3f, radius: f32, low: f32, high: f32) -> vec4f { // normal's x and z, distance, cover
    let a = dot(dir.xz, dir.xz);
    let b = dot(c.at.xz, dir.xz) / a;
    let t = -b;
    let miss = length(c.at.xz + dir.xz * t);
    let pixel = t * 2. / (c.zoom * frame.size.y);
    let hit = t - sqrt(max(radius * radius - miss * miss, 0.) / a);
    let y = c.at.y + dir.y * hit;
    let n = (c.at.xz + dir.xz * hit) / radius;
    return vec4f(n, hit, smoothstep(pixel, -pixel, miss - radius) * smoothstep(-pixel, pixel, y - low) * smoothstep(-pixel, pixel, high - y));
}
@fragment fn draw_ball(@builtin(position) at: vec4f) -> @location(0) vec4f {
    let c = mood_read.eye;
    let dir = ray(c, at.xy / frame.size);
    let part = parting(c, dir);
    let pixel = 2. / (c.zoom * frame.size.y);
    let p = normalize(c.at + dir * part.x);
    let dx = dpdx(p); let dy = dpdy(p);
    var color = vec3f(0.); var cover = 0.;
    // How far inside the rim, in pixels.
    let rim = (1. - sqrt(max(1. - part.y, 0.))) / (pixel * part.x);
    if (part.y > 0.) {
        cover = clamp(rim + .5, 0., 1.);
        let bass = mood_read.bass; let turn = mood_read.turn;
        let t = tile_at(p, turn);
        let seed = hash(t.id.x + 500, t.id.y);
        var q = vec2f(dot(p - t.mid, t.east), dot(p - t.mid, t.north));
        let e = vec2f(abs(dot(dx, t.east)) + abs(dot(dy, t.east)), abs(dot(dx, t.north)) + abs(dot(dy, t.north))) * .75 + 1e-5;
        // Cut and set by hand.
        let skew = (seed - .5) * .05;
        q = vec2f(q.x + q.y * skew, q.y - q.x * skew);
        let half_size = t.size * .5 - .0021 - .0014 * vec2f(hash(t.id.x, t.id.y + 900), hash(t.id.x + 77, t.id.y + 900));
        let in2 = half_size - abs(q);
        let glass2 = clamp(in2 / e + .5, vec2f(0.), vec2f(1.));
        var glass = glass2.x * glass2.y;
        var inner = min(in2.x, in2.y);
        let near_e = select(e.y, e.x, in2.x < in2.y);
        // A few corners are broken off.
        let chip_id = hash(t.id.x + 31, t.id.y + 31);
        if (chip_id < .16) {
            let sign2 = vec2f(select(-1., 1., chip_id < .08), select(-1., 1., fract(chip_id * 50.) < .5));
            let k = half_size - q * sign2;
            let broken = (k.x + k.y * (.6 + 5. * chip_id)) - .010 - .006 * noise2(q * 520.);
            glass *= clamp(broken / max(e.x, e.y) + .5, 0., 1.);
            inner = min(inner, broken * .8);
        }
        let lit = lamp_colors(t.mid) * (.7 +   .8 * bass) + (CYAN * max(-p.x, 0.) + VIOLET * max(p.x, 0.)) * .15 + .012;
        // Glue between the tiles.
        if (glass < 1.) {
            let rough = noise2(q * 900. + vec2f(t.id) * 7.);
            color = lit * (.004 + .018 * rough * rough);
        }
        if (glass > 0.) {
            let r = reflect(dir, t.normal);
            var seen = room(p, r) * (.62 + .38 * hash(t.id.x + 9, t.id.y + 19));
            for (var k = 0u; k < LASERS + 6u; k++) { seen += beam_light(k, p, r, 99., 1., pixel * 1.3) * .75; }
            // Dust and wiped marks catch the lamps.
            let g = q * 330. + vec2f(t.id) * 13.;
            let speck = hash(i32(floor(g.x)) + 3000, i32(floor(g.y)) + 3000);
            let there = smoothstep(.45, .12, length(fract(g) - .5 - (speck - .985) * 9.));
            let fine = smoothstep(.0045, .0012, max(e.x, e.y));
            let dust = select(0., there, speck > .975) * fine * (.10 + .5 * fract(speck * 7919.));
            let smear = pow(noise2(q * vec2f(60., 26.) + seed * 90.), 2.) * .030 + .004;
            seen = seen * .93 + lit * (dust + smear);
            // The cut edge looks elsewhere, and shines.
            let toward = select(vec2f(0., sign(q.y)), vec2f(sign(q.x), 0.), in2.x < in2.y);
            let tilt = normalize(t.normal + (t.east * toward.x + t.north * toward.y) * .55);
            let edge_wide = .0013;
            let edge = clamp((edge_wide - inner) / near_e + .5, 0., 1.) * min(1., edge_wide / near_e * 1.3);
            var edge_light = vec3f(0.);
            if (edge > .01) { edge_light = room(p, reflect(dir, tilt)) * .55 + lit * (.06 + 1.1 * pow(noise2(q * 260. + seed * 40.), 3.)); }
            seen = mix(seen, edge_light, edge * .8);
            // Where the lasers land.
            for (var k = LASERS; k < 2u * LASERS; k++) {
                let b = beams_read[k];
                let o = p - b.at; let d2 = dot(o, o);
                seen += b.color * b.power * (3. * exp(-d2 * 9000.) + .05 * exp(-d2 * 260.) + .010 / (.02 + d2 * 9.));
            }
            color = mix(color, seen, glass);
        }
    }
    // Rod and cap.
    var steel = array<vec3f, 3>(vec3f(.0165, 1.045, 9.), vec3f(.078, .97, 1.048), vec3f(.046, 1.040, 1.074));
    var far = select(40., part.x, part.y > 0.);
    for (var k = 0; k < 3; k++) {
        let s = steel[k];
        let h = rod(c, dir, s.x, s.y, s.z);
        if (h.w > 0. && (h.z < far || part.y <= 0.)) {
            let n = normalize(vec3f(h.x, .03, h.y));
            let where_ = c.at + dir * h.z;
            let r = reflect(dir, n);
            let shine = .22 * CYAN * pow(max(dot(r, normalize(vec3f(-.8, .2, .4))), 0.), 5.) + .30 * mix(PINK, vec3f(1.), .3) * pow(max(dot(r, normalize(vec3f(.8, .1, .4))), 0.), 9.)
                + .32 * pow(max(dot(r, normalize(vec3f(.12, .1, 1.))), 0.), 40.) + .012;
            color = mix(color * cover, shine * smoothstep(3.2, 1., where_.y), h.w); cover = max(cover, h.w); color /= max(cover, 1e-3);
            far = min(far, h.z);
        }
    }
    return vec4f(color * cover, select(-cover, far, cover > .995));
}
/// The fourth channel is the distance, or at the rim how much is covered, below zero.
fn cover_of(a: f32) -> f32 { return select(-a, 1., a > 0.); }

/// Smoke is drawn smaller, each pixel with its own steps: nine neighbours together have them all.
fn softly(t: texture_2d<f32>, uv: vec2f) -> vec4f {
    let px = 1. / vec2f(textureDimensions(t));
    var sum = vec4f(0.);
    for (var y = -1; y <= 1; y++) { for (var x = -1; x <= 1; x++) { sum += textureSampleLevel(t, linear, uv + vec2f(f32(x), f32(y)) * px, 0.); } }
    return sum / 9.;
}
// --- everything together: the lens blurs what is out of focus, then smoke and lasers ---
@fragment fn together(@builtin(position) at: vec4f) -> @location(0) vec4f {
    let c = mood_read.eye;
    let uv = at.xy / frame.size;
    let dir = ray(c, uv);
    let part = parting(c, dir);
    let pixel = 2. / (c.zoom * frame.size.y);
    let here = textureLoad(ball, vec2i(at.xy), 0);
    var color = here.rgb; var cover = cover_of(here.a);
    let lens = c.close * c.close * .0050 * frame.size.y;
    let focus = parting(c, normalize(c.front + c.right * .04)).x;
    let softness = min(abs(1. - focus / part.x) * lens * 2.6, lens * 1.25);
    // Only where something is out of focus: the ball away from the middle, and just outside its rim.
    if (lens > .6 && softness > .6 && part.y > -.12) {
        let reach = lens * 1.25;
        var sum = vec4f(0.); var weight = 0.;
        let spin = grain(at.xy) * 2. * PI;
        for (var i = 0; i < 26; i++) {
            let r = sqrt((f32(i) + .5) / 26.) * reach;
            let a = f32(i) * 2.399963 + spin;
            let o = vec2f(cos(a), sin(a)) * r;
            let s = textureLoad(ball, clamp(vec2i(at.xy + o), vec2i(0), vec2i(frame.size) - 1), 0);
            let full = cover_of(s.a);
            let z = select(part.x, s.a, s.a > 0.);
            let blur = min(abs(1. - focus / z) * lens * 2.6, reach);
            let w = smoothstep(-1., 1., blur - r) / (1. + blur * blur);
            sum += vec4f(min(s.rgb, vec3f(24.)), full) * w; weight += w;
        }
        let blurred = sum / max(weight, 1e-4);
        let k = smoothstep(.6, 1.8, softness);
        color = mix(color, blurred.rgb, k); cover = mix(cover, blurred.a, k);
    }
    let back = softly(smoke_back, uv);
    color += (back.rgb + vec3f(.0011, .0010, .0020)) * (1. - cover);
    for (var k = 0u; k < BEAMS; k++) {
        let plane = mood_read.plane[k];
        if (abs(dot(dir, plane.xyz)) > plane.w) { continue; }
        color += beam_light(k, c.at, dir, part.x, 1. - cover, pixel);
    }
    let front = softly(smoke_front, uv);
    color = color * (1. - front.a) + front.rgb;
    // A laser that lands facing us dazzles the lens.
    for (var k = LASERS; k < 2u * LASERS; k++) {
        let b = beams_read[k];
        let v = b.at - c.at; let z = dot(v, c.front);
        let face = smoothstep(.02, .30, dot(normalize(-v), b.at));
        if (z < .1 || face <= 0.) { continue; }
        let s = vec2f(dot(v, c.right), dot(v, c.up)) / z * c.zoom;
        let o = (uv * 2. - 1.) * vec2f(frame.size.x / frame.size.y, -1.) - s;
        let d = length(o);
        if (d > .45) { continue; }
        let a = atan2(o.y, o.x) + f32(k);
        let spikes = pow(abs(cos(a * 4.)), 60.) + .6 * pow(abs(cos(a * 7. + 1.)), 90.) + .25 * pow(abs(cos(a * 13. + 2.)), 40.);
        let size = .040 + .075 * c.close;
        color += mix(b.color, vec3f(1.), .5 * exp(-d * 90.)) * b.power * face * (.9 * exp(-d * d / (.00012 + .0002 * c.close)) + spikes * exp(-d / size) * .6 + .06 * exp(-d / (size * 1.4)));
    }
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
