// A fountain of 40 jets, one for each part of the sound, in a pool at night. Metres and seconds; y is up, the viewer
// looks along -z. Drops fly by gravity and drag, what falls makes waves in the pool, and lamps under the water light it.
const PI = 3.14159265;
const JETS = 40u;
const DROPS = 204800u;
const GRAVITY = 9.81;
const TOP = 2.05;            // of the highest jet
const HALF = 2.72;           // half the width of the row
const BACK = -2.6;           // the pool's far edge
const POOL_AT = vec2f(-4.608, -2.6);
const CELL = .009;
const POOL = vec2i(1024, 640);
const DEEP = .42;
const LAMP = .10;            // depth of the lamps

struct Drop { pos: vec3f, age: f32, vel: vec3f, kind: f32 }  // kind: 0 in a jet, 1 thrown up by a splash, 2 waiting
struct Jet { level: f32, light: f32, speed: f32, flow: f32, color: vec3f, high: f32 }

@group(1) @binding(0) var<storage, read_write> drops: array<Drop>;
@group(1) @binding(1) var<storage, read_write> jets: array<Jet, 40>;
@group(1) @binding(2) var<storage, read_write> impacts: array<atomic<i32>>;
@group(1) @binding(3) var pool: texture_2d<f32>;
@group(1) @binding(4) var pool_next: texture_storage_2d<rgba16float, write>;
@group(1) @binding(5) var<storage, read> drops_read: array<Drop>;
@group(1) @binding(6) var<storage, read> jets_read: array<Jet, 40>;
@group(1) @binding(7) var linear: sampler;
@group(1) @binding(8) var skyline: texture_2d<f32>;
@group(1) @binding(9) var mirror: texture_2d<f32>;
@group(1) @binding(10) var picture: texture_2d<f32>;
@group(1) @binding(11) var glow1: texture_2d<f32>;
@group(1) @binding(12) var glow2: texture_2d<f32>;
@group(1) @binding(13) var glow3: texture_2d<f32>;
@group(1) @binding(14) var glow4: texture_2d<f32>;
@group(1) @binding(15) var glow5: texture_2d<f32>;
@group(1) @binding(16) var glow6: texture_2d<f32>;
@group(1) @binding(17) var<storage, read_write> lights: array<vec4f>;
@group(1) @binding(18) var<storage, read> lights_read: array<vec4f>;
@group(1) @binding(19) var bed_light: texture_2d<f32>;
@group(1) @binding(20) var halo_light: texture_2d<f32>;

// --- chance ---
fn pcg(v: u32) -> u32 {
    let s = v * 747796405u + 2891336453u;
    let w = ((s >> ((s >> 28u) + 4u)) ^ s) * 277803737u;
    return (w >> 22u) ^ w;
}
var<private> seed: u32;
fn rnd() -> f32 { seed = pcg(seed); return f32(seed >> 8u) / 16777216.; }
fn gauss() -> vec2f {
    let r = sqrt(-2. * log(max(rnd(), 1e-6)));
    let a = rnd() * 2. * PI;
    return r * vec2f(cos(a), sin(a));
}
fn hash2(p: vec2f) -> f32 { return f32(pcg(u32(i32(p.x) + 4096) + pcg(u32(i32(p.y) + 4096)))) / 4294967296.; }
fn noise2(p: vec2f) -> f32 {
    let i = floor(p); let f = p - i; let u = f * f * (3. - 2. * f);
    return mix(mix(hash2(i), hash2(i + vec2f(1., 0.)), u.x), mix(hash2(i + vec2f(0., 1.)), hash2(i + vec2f(1., 1.)), u.x), u.y);
}
fn noise1(x: f32, k: f32) -> f32 {
    let i = floor(x); let f = x - i;
    return mix(hash2(vec2f(i, k)), hash2(vec2f(i + 1., k)), f * f * (3. - 2. * f));
}

// --- the row of jets ---
fn nozzle(k: f32) -> vec3f {
    let s = (k + .5) / f32(JETS) * 2. - 1.;
    return vec3f(s * HALF, 0., -1.05 + .85 * s * s);
}
fn jet_at(x: f32) -> f32 { return (x / HALF + 1.) * .5 * f32(JETS) - .5; }
fn row_z(x: f32) -> f32 { let s = x / HALF; return -1.05 + .85 * min(s * s, 2.); }
fn tint(x: f32) -> vec3f {
    // Amber, rose, violet, blue, cyan and round again.
    var c = array<vec3f, 5>(vec3f(1., .50, .13), vec3f(1., .16, .22), vec3f(.52, .16, 1.), vec3f(.10, .34, 1.), vec3f(.08, .82, .90));
    let f = fract(x) * 5.; let i = u32(f);
    return mix(c[i % 5u], c[(i + 1u) % 5u], smoothstep(0., 1., fract(f)));
}

@compute @workgroup_size(1) fn listen() {
    let dt = frame.motion.x;
    for (var k = 0u; k < JETS; k++) {
        let f = f32(k) / f32(JETS - 1u);
        let at = f * 60.; let i = u32(at);
        let heard = mix(spectrum(i), spectrum(i + 1u), fract(at)) * (1.05 + 1.9 * f);
        let want = pow(clamp(heard, 0., 1.), 1.35);
        var j = jets[k];
        j.level += (want - j.level) * (1. - exp(-dt * select(5., 30., want > j.level)));
        j.light += (want - j.light) * (1. - exp(-dt * select(7., 45., want > j.light)));
        j.high = .07 + TOP * j.level;
        j.speed = sqrt(2. * GRAVITY * j.high) * (1. + .035 * j.high);
        j.flow = mix(.30, 1., smoothstep(0., .45, j.level));
        j.color = tint(f * .72 + frame.time * .008);
        jets[k] = j;
    }
}

fn cell_of(p: vec2f) -> i32 {
    let c = vec2i((p - POOL_AT) / CELL);
    if (any(c < vec2i(1)) || any(c >= POOL - 1)) { return -1; }
    return c.y * POOL.x + c.x;
}
fn start(i: u32, part: f32) -> Drop {
    let k = i % JETS;
    let j = jets[k];
    // Water leaves in lumps, faster in the middle of the stream.
    let lump = .93 + .10 * noise1(frame.time * 26., f32(k)) + .02 * rnd();
    let r = sqrt(rnd()); let a = rnd() * 2. * PI;
    let across = r * vec2f(cos(a), sin(a));
    let v = j.speed * lump * (1. - .16 * r * r * r);
    let out = gauss() * (.007 + .012 * rnd()) * v + across * .012 * v;
    var d: Drop;
    d.vel = vec3f(out.x, v, out.y);
    let o = nozzle(f32(k));
    d.pos = vec3f(o.x + across.x * .009, .01, o.z + across.y * .009) + d.vel * part;
    d.age = part;
    d.kind = 0.;
    return d;
}
@compute @workgroup_size(64) fn fly(@builtin(global_invocation_id) id: vec3u) {
    let i = id.x;
    if (i >= DROPS) { return; }
    let dt = min(frame.motion.x, .04);
    if (dt <= 0.) { return; }
    seed = pcg(i ^ (bitcast<u32>(frame.time) * 31u));
    var d = drops[i];
    if (d.age == 0. && d.kind == 0.) { // the very first time
        d.kind = 2.; d.age = -rnd() * 1.3;
    }
    if (d.kind == 2.) {
        d.age += dt;
        if (d.age < 0.) { drops[i] = d; return; }
        d = start(i, min(d.age, dt));
        drops[i] = d;
        lights[i] = vec4f(lit(d.pos, f32(i % JETS)), 0.);
        return;
    }
    // Smaller drops are held back more by the air, and follow it.
    let own = f32(pcg(i * 7u) >> 16u) / 65536.;
    let hold = mix(.035, .30, own * own * own) * select(1., 1.8, d.kind == 1.);
    let wind = vec3f(.16 * sin(frame.time * .21), 0., .06 * sin(frame.time * .13 + 1.));
    let rel = d.vel - wind;
    d.vel += (-hold * length(rel) * rel - vec3f(0., GRAVITY, 0.)) * dt;
    d.vel += vec3f(gauss(), 0.).xzy * .10 * sqrt(dt) * (.3 + own);
    let before = d.pos;
    d.pos += d.vel * dt;
    d.age += dt;
    if (d.pos.y < 0. && d.vel.y < 0.) {
        let hit = mix(before, d.pos, clamp(before.y / max(before.y - d.pos.y, 1e-5), 0., 1.));
        let cell = cell_of(hit.xz);
        let speed = -d.vel.y;
        if (cell >= 0) { atomicAdd(&impacts[cell], i32(speed * select(100., 25., d.kind == 1.))); }
        if (d.kind == 0. && rnd() < .42) {
            let a = rnd() * 2. * PI;
            let side = speed * (.05 + .16 * rnd());
            d.pos = vec3f(hit.x, .003, hit.z);
            d.vel = vec3f(cos(a) * side, speed * (.10 + .30 * rnd() * rnd()), sin(a) * side);
            d.kind = 1.;
        } else {
            // A low jet does not get more water than a high one: its drops wait.
            let flow = jets[i % JETS].flow;
            d.kind = 2.;
            d.age = -max(.02, 1.35 / flow - d.age) * (.55 + .9 * rnd());
        }
    }
    drops[i] = d;
    lights[i] = vec4f(lit(d.pos, f32(i % JETS)), 0.);
}

// --- the pool: height, its speed and foam ---
fn water(c: vec2i) -> vec4f { return textureLoad(pool, clamp(c, vec2i(0), POOL - 1), 0); }
@compute @workgroup_size(8, 8) fn wave_step(@builtin(global_invocation_id) id: vec3u) {
    let c = vec2i(id.xy);
    let dt = min(frame.motion.x, .02) / 3.;
    let here = water(c);
    if (dt <= 0.) { textureStore(pool_next, c, here); return; }
    let l = water(c + vec2i(-1, 0)); let r = water(c + vec2i(1, 0));
    let u = water(c + vec2i(0, -1)); let d = water(c + vec2i(0, 1));
    let sum = l + r + u + d
        + .5 * (water(c + vec2i(-1, -1)) + water(c + vec2i(1, -1)) + water(c + vec2i(-1, 1)) + water(c + vec2i(1, 1)));
    let bend = (sum - 6. * here) / 3.;
    var hit = 0.;
    for (var y = -1; y <= 1; y++) { for (var x = -1; x <= 1; x++) {
        let q = clamp(c + vec2i(x, y), vec2i(0), POOL - 1);
        hit += f32(atomicLoad(&impacts[q.y * POOL.x + q.x])) * .01 / f32(1 + abs(x) + abs(y));
    } }
    let speed = .85;
    var v = here.y + speed * speed * dt / (CELL * CELL) * bend.x + bend.y * .055 - hit * .0095;
    // Waves leave at the viewer's side and come back from the far edge.
    let away = smoothstep(560., 638., f32(c.y)) + smoothstep(90., 0., f32(min(c.x, POOL.x - 1 - c.x)));
    v *= exp(-dt * (.85 + 14. * away));
    let h = clamp((here.x + v * dt) * exp(-dt * .5), -.05, .05);
    let foam = min((here.z + bend.z * .10) * exp(-dt * 1.7) + hit * .016, 1.6);
    textureStore(pool_next, c, vec4f(h, clamp(v, -3., 3.), foam, 0.));
}
@compute @workgroup_size(256) fn settle(@builtin(global_invocation_id) id: vec3u) {
    let i = id.x + id.y * 65536u;
    if (i < u32(POOL.x * POOL.y)) { atomicStore(&impacts[i], 0); }
}

// --- the camera ---
struct Camera { at: vec3f, right: vec3f, up: vec3f, front: vec3f, zoom: f32 }
fn camera() -> Camera {
    let t = frame.time;
    var c: Camera;
    // It circles the row, comes close and goes back, rises and sinks, each at its own pace. The city is a picture of
    // 130 degrees, so it never turns past its edges.
    let turn = .43 * sin(t * .105) + .09 * sin(t * .043);
    let close = .5 - .5 * cos(t * .079);
    let far = mix(5.9, 2.9, close * close * (3. - 2. * close));
    let aim = vec3f(1.25 * close * sin(t * .067), mix(.86, .60, close), -.80);
    c.at = aim + vec3f(sin(turn) * far, mix(.30, .16, close) + .22 * sin(t * .061 + 1.), cos(turn) * far);
    c.front = normalize(aim - c.at);
    let lean = .022 * sin(t * .089);
    c.right = normalize(cross(c.front, vec3f(sin(lean), cos(lean), 0.)));
    c.up = cross(c.right, c.front);
    // Narrow screens see the whole row too.
    c.zoom = min(3.05, 1.70 * frame.size.x / frame.size.y);
    return c;
}
fn project(c: Camera, p: vec3f) -> vec4f { // clip space, and the distance in w
    let v = p - c.at;
    let z = dot(v, c.front);
    return vec4f(dot(v, c.right) * c.zoom * frame.size.y / frame.size.x, dot(v, c.up) * c.zoom, 0., z);
}
fn city(dir: vec3f) -> vec3f {
    let az = atan2(dir.x, -dir.z); let el = asin(clamp(dir.y, -1., 1.));
    let v = textureSampleLevel(skyline, linear, vec2f(.5 + az / 2.268928, (.872665 - el) / 1.117011), 0.).rgb;
    let e = pow(v, vec3f(2.2));
    return e / (1.004 - e) * .15;
}

// --- drops ---
/// Light of the lamps in the water at p.
fn lit(p: vec3f, near: f32) -> vec3f {
    var sum = vec3f(0.);
    let base = i32(near);
    for (var o = -4; o <= 4; o++) {
        let k = base + o;
        if (k < 0 || k >= i32(JETS)) { continue; }
        let j = jets[k];
        let off = p.xz - nozzle(f32(k)).xz;
        let y = max(p.y, 0.) + LAMP;
        let wide = .045 + .16 * y;
        let beam = exp(-dot(off, off) / (wide * wide)) / (.10 + .62 * y + .30 * y * y);
        let round = .05 / (.05 + dot(off, off) + y * y);
        sum += j.color * (.10 + 1.7 * j.light) * (beam + .5 * round);
    }
    return sum;
}
struct Seen { @builtin(position) pos: vec4f, @location(0) local: vec2f, @location(1) len: f32, @location(2) light: vec4f }
fn drop_at(v: u32, i: u32, flip: f32, pixels: f32) -> Seen {
    var out: Seen;
    out.pos = vec4f(2., 2., 0., 1.);
    let d = drops_read[i];
    if (d.kind == 2.) { return out; }
    let c = camera();
    let p = vec3f(d.pos.x, d.pos.y * flip, d.pos.z);
    // The shutter is open for a ninetieth of a second.
    let q = p - vec3f(d.vel.x, d.vel.y * flip, d.vel.z) * min(.011, d.age);
    let a = project(c, p); let b = project(c, vec3f(q.x, select(min(q.y, 0.), max(q.y, 0.), flip > 0.), q.z));
    if (a.w < .3) { return out; }
    let screen = frame.size * .5 * pixels;
    let pa = a.xy / a.w * screen; let pb = b.xy / b.w * screen;
    let own = pcg(i * 13u + 5u);
    let r1 = f32(own & 1023u) / 1023.; let r2 = f32((own >> 10u) & 1023u) / 1023.;
    // The stream leaves whole and tears apart on its way.
    let whole = exp(-d.age * 5.) * select(1., 0., d.kind == 1. || d.vel.y < 0.);
    var radius = mix(.0014, .0040, r1 * r1 * r1) * select(1. + .9 * whole, .8, d.kind == 1.);
    let real = radius * c.zoom * screen.y / a.w;
    let px = max(real, .55);
    let along = pa - pb; let len = length(along);
    let axis = select(vec2f(0., 1.), along / max(len, 1e-4), len > 1e-3);
    let corner = vec2f(select(-1., 1., (v & 1u) == 1u), select(-1., 1., v == 2u || v == 3u || v == 5u));
    let pad = px * 1.6 + .5;
    let local = vec2f(corner.x * pad, select(-pad, len + pad, corner.y > 0.));
    let at = pb + axis * local.y + vec2f(axis.y, -axis.x) * local.x;
    out.pos = vec4f(at / screen, 0., 1.);
    out.local = local / px;
    out.len = len / px;
    // The same light, spread over the streak.
    let spread = real * real / (px * (px + .64 * len));
    let turn = sin(d.age * mix(20., 90., r2) + r1 * 60.);
    let glint = .35 + 11. * pow(max(turn, 0.), 24.) * r2 * r2;
    let view = normalize(p - c.at);
    let light = lights_read[i].rgb * (2.5 * glint) + city(vec3f(view.x, .10 + .2 * r2, view.z)) * .5;
    out.light = vec4f(light, .8) * spread;
    return out;
}
fn streak(s: Seen) -> vec4f {
    let y = s.local.y - clamp(s.local.y, 0., s.len);
    let r2 = s.local.x * s.local.x + y * y;
    let c = exp(-1.4 * r2);
    return s.light * c;
}
const QUAD = array<u32, 6>(0u, 1u, 2u, 2u, 1u, 3u);
@vertex fn drop_vertex(@builtin(vertex_index) v: u32, @builtin(instance_index) i: u32) -> Seen {
    var q = QUAD;
    return drop_at(q[v], i, 1., 1.);
}
@vertex fn mirror_vertex(@builtin(vertex_index) v: u32, @builtin(instance_index) i: u32) -> Seen {
    var q = QUAD;
    return drop_at(q[v], i, -1., .5);
}
@fragment fn drop_light(s: Seen) -> @location(0) vec4f { return streak(s); }

// --- light of the lamps in the pool, seen from above: on the bed, and in the water ---
fn pool_power(k: u32) -> vec3f { return jets_read[k].color * (.09 + 1.5 * jets_read[k].light); }
fn pool_place(at: vec4f) -> vec2f { return POOL_AT + at.xy / vec2f(256., 160.) * vec2f(POOL) * CELL; }
@fragment fn bed_map(@builtin(position) at: vec4f) -> @location(0) vec4f {
    let p = pool_place(at);
    var sum = vec3f(0.);
    for (var k = 0u; k < JETS; k++) { let b = p - nozzle(f32(k)).xz; sum += pool_power(k) / (.10 + dot(b, b) * 3.5); }
    return vec4f(sum, 1.);
}
@fragment fn halo_map(@builtin(position) at: vec4f) -> @location(0) vec4f {
    let p = pool_place(at);
    var sum = vec3f(0.);
    for (var k = 0u; k < JETS; k++) {
        let m = p - nozzle(f32(k)).xz;
        sum += pool_power(k) * (exp(-dot(m, m) * 26.) + .10 / (.12 + dot(m, m) * 3.));
    }
    return vec4f(sum, 1.);
}
fn on_map(t: texture_2d<f32>, p: vec2f) -> vec3f { return textureSampleLevel(t, linear, (p - POOL_AT) / (vec2f(POOL) * CELL), 0.).rgb; }

// --- pool, stone and city ---
fn surface(p: vec2f) -> vec4f { return textureSampleLevel(pool, linear, (p - POOL_AT) / (vec2f(POOL) * CELL), 0.); }
fn slope(p: vec2f, far: f32) -> vec3f { // slope and curvature
    let e = CELL * max(1., far * .16);
    let l = surface(p - vec2f(e, 0.)).x; let r = surface(p + vec2f(e, 0.)).x;
    let u = surface(p - vec2f(0., e)).x; let d = surface(p + vec2f(0., e)).x;
    let h = surface(p).x;
    return vec3f(vec2f(r - l, d - u) / (2. * e), (l + r + u + d - 4. * h) / (e * e));
}
fn stone(p: vec2f) -> f32 {
    let slab = vec2f(p.x / .62, p.y / .5);
    let g = abs(fract(slab) - .5);
    let joint = smoothstep(.5, .488, max(g.x, g.y * .985));
    return (.55 + .30 * noise2(p * 9.) + .22 * noise2(p * 47.) + .14 * noise2(p * 190.)) * (.8 + .3 * hash2(floor(slab))) * mix(.25, 1., joint);
}
/// Light of all jets on a surface at p that looks along n.
fn from_jets(p: vec3f, n: vec3f) -> vec3f {
    var sum = vec3f(0.);
    for (var k = 0u; k < JETS; k += 2u) {
        let j = jets_read[k];
        let to = nozzle(f32(k) + .5) + vec3f(0., .12 + .35 * j.high, 0.) - p;
        let d2 = dot(to, to);
        sum += j.color * (.06 + j.light) * (.25 + j.high) * max(dot(n, to) / sqrt(d2), 0.) / (d2 + .05);
    }
    return sum * .30;
}
@fragment fn ground(@builtin(position) at: vec4f) -> @location(0) vec4f {
    let c = camera();
    let s = (at.xy / frame.size * 2. - 1.) * vec2f(1., -1.) * vec2f(frame.size.x / frame.size.y, 1.) / c.zoom;
    let dir = normalize(c.front + c.right * s.x + c.up * s.y);
    var color = vec3f(0.);
    let edge = c.at + dir * ((BACK - c.at.z) / dir.z);   // where the ray meets the far edge
    let t = -c.at.y / min(dir.y, -1e-4);
    let p = c.at + dir * t;
    if (dir.y < 0. && p.z > BACK) {
        let far = t;
        let w = surface(p.xz);
        let g = slope(p.xz, far);
        // Wind draws fine ripples the simulation is too coarse for.
        let e = p.xz * vec2f(21., 34.) + vec2f(frame.time * 1.1, frame.time * .7);
        let fine = vec2f(noise2(e + .35) - noise2(e - .35), noise2(e.yx + 7.35) - noise2(e.yx + 6.65)) * .022;
        let n = normalize(vec3f(-g.x - fine.x, 1., -g.y - fine.y));
        let cosine = clamp(-dot(dir, n), .02, 1.);
        let fresnel = .02 + .98 * pow(1. - cosine, 5.);
        // What the surface mirrors: the city, and the jets if they are in front of it.
        var r = reflect(dir, n);
        r.y = abs(r.y);
        var back = city(r);
        var reach = (row_z(p.x) - p.z) / min(r.z, -.05);
        reach = (row_z(p.x + r.x * max(reach, 0.)) - p.z) / min(r.z, -.05);
        if (reach > 0.) {
            let q = p + r * reach;
            let m = project(c, vec3f(q.x, -q.y, q.z));
            let uv = m.xy / m.w * vec2f(.5, -.5) + .5;
            let soft = .0007 * vec2f(1., 3.);
            let seen = textureSampleLevel(mirror, linear, uv, 0.) * .4
                + (textureSampleLevel(mirror, linear, uv + soft, 0.) + textureSampleLevel(mirror, linear, uv - soft, 0.)
                + textureSampleLevel(mirror, linear, uv + soft * vec2f(-1., 1.), 0.) + textureSampleLevel(mirror, linear, uv + soft * vec2f(1., -1.), 0.)) * .15;
            back = back * (1. - min(seen.a, .8)) + seen.rgb;
        }
        // And what is under it.
        let into = refract(dir, n, 1. / 1.333);
        let long = DEEP / max(-into.y, .1);
        let bed = p.xz + into.xz * long;
        let lamp_at = p.xz + into.xz * (LAMP / max(-into.y, .1));
        let mid = p.xz + into.xz * long * .4;
        let bright = clamp(1. - slope(bed, 1.).z * .035, .25, 5.);
        let tile = bed / .058;
        let tg = abs(fract(tile) - .5);
        let floor_color = (vec3f(.022, .060, .078) + vec3f(.035, .07, .08) * pow(hash2(floor(tile)), 2.)) * mix(.35, 1., smoothstep(.5, .46, max(tg.x, tg.y)));
        let on_bed = on_map(bed_light, bed);
        let halo = on_map(halo_light, mid);
        let on_foam = on_map(halo_light, p.xz);
        // Four lamps round each nozzle.
        let nearest = clamp(round(jet_at(lamp_at.x)), 0., f32(JETS - 1u));
        let q = abs(lamp_at - nozzle(nearest).xz) - .030;
        let lamps = pool_power(u32(nearest)) * smoothstep(.019, .010, length(q));
        let absorb = exp(-long * vec3f(1.5, .42, .30));
        var under = floor_color * on_bed * bright * absorb * .9 + halo * vec3f(.030, .060, .072) + lamps * 7.;
        under += floor_color * .02;
        color = mix(under, back, fresnel);
        let lace = smoothstep(.25, .85, noise2(p.xz * 70. + g.xy * 3.) * .6 + noise2(p.xz * 160.) * .4 + w.z * .55 - .18);
        let foam = clamp(w.z * 1.1, 0., .85) * lace;
        color = mix(color, on_foam * .55 + vec3f(.012), foam);
    } else if (dir.y < 0. && edge.y < .10 && edge.y >= 0.) {
        let rough = stone(vec2f(edge.x, edge.y * 2. + .1));
        color = rough * vec3f(.17, .16, .165) * (from_jets(edge, vec3f(0., 0., 1.)) + .02);
        // Wet near the water, and light from the waves plays on it.
        let ripple = clamp(1. - slope(vec2f(edge.x, BACK + .10 + edge.y), 2.).z * .05, .3, 4.);
        color *= mix(.45, 1., smoothstep(.0, .05, edge.y)) * ripple;
    } else {
        let u = c.at + dir * ((.10 - c.at.y) / min(dir.y, -1e-4));
        if (dir.y < 0. && u.z > BACK - .46) {
            let rough = stone(u.xz);
            let n = normalize(vec3f((noise2(u.xz * 60.) - .5) * .05, 1., (noise2(u.xz * 60. + 9.) - .5) * .05));
            let wet = smoothstep(.35, .7, noise2(u.xz * 3.1) + .25 * noise2(u.xz * 15.));
            let shine = .03 + .97 * pow(1. - clamp(-dot(dir, n), 0., 1.), 5.);
            var r = reflect(dir, n); r.y = abs(r.y);
            color = rough * vec3f(.17, .16, .165) * mix(1., .5, wet) * (from_jets(u, vec3f(0., 1., 0.)) + .02) + city(r) * shine * mix(.10, .75, wet);
        } else {
            color = city(dir);
        }
    }
    // Fine spray hangs in the light over each jet.
    let through = c.at + dir * ((-.8 - c.at.z) / dir.z);
    var mist = vec3f(0.);
    if (through.y > 0. || dir.y < 0.) {
        let h = max(through.y, 0.);
        let mid = i32(round(jet_at(through.x)));
        for (var k = max(mid - 4, 0); k <= min(mid + 4, i32(JETS) - 1); k++) {
            let j = jets_read[k];
            let x = through.x - nozzle(f32(k)).x;
            let wide = .11 + .10 * h;
            mist += j.color * j.light * exp(-x * x / (wide * wide)) * exp(-h / (.18 + .55 * j.high)) * smoothstep(j.high * 1.35 + .1, j.high * .5, h);
        }
        mist *= smoothstep(-.35, .05, through.y);
    }
    return vec4f(color + mist * .075, 1.);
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
