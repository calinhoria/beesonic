// A drive through a city at night, in the rain. The towers are the spectrum, and the wet road mirrors everything.
// Nothing is a picture: every ray is followed to the lamps, the cars, the walls and the towers.
// Metres; the camera is at x = EYE.x, z = 0 and looks along +z; the road comes towards it.
const EYE = vec3f(-.9, 1.55, 0.);
const ZOOM = 1.28;
const LEVEL = .535;                // where the horizon is, from the top
const WALL = 7.3; const TALL = .82;
const LAMPS = 13; const APART = 25.;
const CARS = 7;
struct Drive { travel: f32, speed: f32, bass: f32, slow: f32, kick: f32, high: f32, bend: f32, turn: f32, clock: f32, since: f32, flash: f32, level: f32, bands: array<vec4f, 11>, lamps: array<vec4f, 26>, cars: array<vec4f, 7> }

@group(1) @binding(0) var<storage, read_write> drive: Drive;
@group(1) @binding(1) var<storage, read> drive_read: Drive;
@group(1) @binding(2) var mirror: texture_2d<f32>;
@group(1) @binding(3) var linear: sampler;
@group(1) @binding(14) var picture: texture_2d<f32>;
@group(1) @binding(15) var glow1: texture_2d<f32>;
@group(1) @binding(16) var glow2: texture_2d<f32>;
@group(1) @binding(17) var glow3: texture_2d<f32>;
@group(1) @binding(18) var glow4: texture_2d<f32>;
@group(1) @binding(19) var glow5: texture_2d<f32>;
@group(1) @binding(20) var glow6: texture_2d<f32>;

fn pcg(v: u32) -> u32 { let s = v * 747796405u + 2891336453u; let w = ((s >> ((s >> 28u) + 4u)) ^ s) * 277803737u; return (w >> 22u) ^ w; }
fn chance(a: f32, b: f32) -> f32 { return f32(pcg(u32(i32(a) + 40000) + pcg(u32(i32(b) + 40000)))) / 4294967296.; }
fn sq(x: f32) -> f32 { return x * x; }
fn noise(p: vec2f) -> f32 {
    let i = floor(p); let f = p - i; let u = f * f * (3. - 2. * f);
    return mix(mix(chance(i.x, i.y), chance(i.x + 1., i.y), u.x), mix(chance(i.x, i.y + 1.), chance(i.x + 1., i.y + 1.), u.x), u.y);
}

// --- sound ---
@compute @workgroup_size(1) fn listen() {
    let dt = clamp(frame.motion.x, 0., .05); var m = drive;
    if (m.speed == 0.) { m.speed = 26.; m.since = 9.; }
    var low = 0.; for (var i = 0u; i < 6u; i++) { low += spectrum(i) / 6.; }
    var high = 0.; for (var i = 34u; i < 60u; i++) { high += spectrum(i) / 26.; }
    var all_ = 0.; for (var i = 0u; i < 60u; i++) { all_ += spectrum(i) / 60.; }
    let jump = low - m.slow; m.since += dt;
    if (jump > .09 && m.since > .26) { m.kick = 1.; m.since = 0.; }
    m.kick *= exp(-dt * 4.2);
    m.slow += (low - m.slow) * (1. - exp(-dt * 7.));
    m.bass += (low - m.bass) * (1. - exp(-dt * select(4., 20., low > m.bass)));
    m.high += (high - m.high) * (1. - exp(-dt * select(5., 22., high > m.high)));
    m.level += (all_ - m.level) * (1. - exp(-dt * 1.2));
    // In silence it rolls on slowly.
    m.speed += (7. + 34. * smoothstep(.02, .34, m.level) - m.speed) * (1. - exp(-dt * .7));
    m.travel += m.speed * dt * (1. + .25 * m.kick); m.clock += dt * m.speed / 32.;
    m.bend = .00085 * sin(m.clock * .083 + 3.6) + .00055 * sin(m.clock * .047 + 4.);
    m.turn += (m.bend * 260. - m.turn) * (1. - exp(-dt * .6));
    m.flash = m.kick;
    for (var i = 0u; i < 44u; i++) {
        let c = 1. + f32(i) * 1.36; let k = u32(c); let v = clamp(mix(spectrum(k), spectrum(k + 1u), fract(c)) * (1.05 + .036 * f32(i)), 0., 1.);
        let old = m.bands[i / 4u][i % 4u]; m.bands[i / 4u][i % 4u] = old + (v - old) * (1. - exp(-dt * select(4.5, 20., v > old)));
    }
    for (var k = 0; k < LAMPS; k++) { m.lamps[k * 2] = place_lamp(m, k, true); m.lamps[k * 2 + 1] = place_lamp(m, k, false); }
    for (var k = 0; k < CARS; k++) { m.cars[k] = place_car(m, k); }
    drive = m;
}
fn band(i: i32) -> f32 { let k = u32(clamp(i, 0, 43)); return drive_read.bands[k / 4u][k % 4u]; }
fn middle(z: f32) -> f32 { return drive_read.bend * z * z; }

// --- the city ---
fn tower_ink(h: f32) -> vec3f { if (h < .40) { return vec3f(.004, .42, .72); } if (h < .72) { return vec3f(.86, .010, .36); } return vec3f(1., .27, .014); }
/// Far towers by the slope of a ray: low notes in the middle, high ones to both sides.
fn city(s: vec2f, px: f32) -> vec3f {
    let x = s.x + drive_read.turn * .35;
    // The town's light in the low clouds.
    var c = vec3f(.0012, .0016, .0032) + vec3f(.040, .014, .024) * exp(-max(s.y, 0.) * 5.5) * (.45 + .5 * drive_read.level) + vec3f(.004, .007, .014) * exp(-max(s.y, 0.) * 2.8);
    c *= .80 + .40 * noise(vec2f(x * 2.6 + 7., s.y * 5. - drive_read.clock * .03));
    if (s.y < 0.) { return vec3f(.0035, .003, .0042); }
    // Three rows, the far one first.
    for (var row = 0; row < 3; row++) {
        let r = f32(row); let wide = select(select(.074, .050, row == 1), .034, row == 0); let g = x / wide + r * .37; let n = floor(g); let h1 = chance(n, 11. + r); let h2 = chance(n, 23. + r); let h3 = chance(n, 37. + r);
        let f = (g - n - .5 - (h3 - .5) * .3) * wide; let half = wide * (.17 + .19 * h1);
        let far = abs(n * wide); let hill = exp(-far * far * 1.7); let sings = row == 1; let v = band(i32(abs(n)) * 2 + select(0, 1, n < 0.));
        var tall = .03 + .13 * h2 * h2 + .05 * hill;
        if (sings) { tall = .06 + .10 * h2 + (.10 + .42 * h3) * hill; }
        if (row == 2) { tall = .02 + (.05 + .34 * h2) * smoothstep(.55, 1.5, far) + .035 * h3; }
        let solid = smoothstep(px, -px, abs(f) - half) * smoothstep(px, -px, s.y - tall); if (solid <= 0. && !(sings && s.y < tall + .05)) { continue; }
        var face = vec3f(.0035, .0042, .0065) * (1. + r * .3) + vec3f(.010, .005, .008) * exp(-s.y * 14.);
        // Windows.
        let one = vec2f(half * 2. / 5., .0088); let w = vec2f((f + half) / one.x, s.y / one.y); let id = floor(w); let q = abs(w - id - .5) * one; let glass = smoothstep(px, -px, max(q.x - one.x * .36, q.y - one.y * .28));
        let on = chance(id.x + n * 13., id.y + r * 77.); let some = step(.90 - .05 * h3, on) * select(1., .55, row == 0);
        face += glass * some * mix(vec3f(.15, .085, .035), vec3f(.05, .09, .13), step(.96, on)) * (.5 + .5 * h2);
        if (sings) {
            let ink = tower_ink(h1); let top = .012 + (tall - .012) * clamp(v * 1.55, 0., 1.); let lit = smoothstep(.0045, -.0045, floor(s.y / one.y) * one.y - top) * step(.02, v);
            // The whole floor is lit, in one strip.
            let strip = smoothstep(px, -px, q.y - one.y * .27) * smoothstep(px, -px, abs(f) - half * .86); face += ink * lit * strip * (.34 + 1.25 * v * v + .35 * drive_read.kick * hill) * (.72 + .28 * on);
            face += ink * lit * .035;
            c += ink * .030 * v * exp(-max(abs(f) - half, 0.) / .016) * smoothstep(tall + .05, tall - .06, s.y);
        }
        c = mix(c, face, solid);
        // A red light on the high ones.
        if (tall > .20 && !sings || sings && h2 > .4) { let d = length(vec2f(f, s.y - tall - .003)); c += vec3f(1., .03, .02) * (exp(-d * d / (px * px * 2.5 + .0000022)) * (.35 + .65 * step(.5, fract(drive_read.clock * .45 + h1)))); }
        // Mist between the rows.
        c = mix(c, vec3f(.020, .014, .021), .42 * exp(-s.y * 17.));
    }
    return c;
}

// --- lights along the road ---
fn lamp_ink(left: bool) -> vec3f { return select(vec3f(.82, .92, 1.05), vec3f(1., .40, .07), left); }
struct Lamp { at: vec3f, foot: vec2f, ink: vec3f }
fn lamp(k: i32, left: bool) -> Lamp { let l = drive_read.lamps[k * 2 + select(1, 0, left)]; return Lamp(l.xyz, vec2f(l.w, l.z), lamp_ink(left)); }
fn place_lamp(m: Drive, k: i32, left: bool) -> vec4f { let off = select(.5, 0., left) * APART; let z = (f32(k) + 1.) * APART - (m.travel + off) % APART - 10.; let c = m.bend * z * z; let s = select(1., -1., left); return vec4f(c + s * 5.3, 9., z, c + s * 8.3); }
/// A light seen past a ray: how bright its glow is there.
fn halo(o: vec3f, d: vec3f, at: vec3f, r: f32) -> vec2f { let to = at - o; let a = dot(to, d); if (a < .5) { return vec2f(0.); } let miss = dot(to, to) - a * a; return vec2f(1. / (1. + miss / (r * r)), a); }

struct Car { at: vec3f, h: f32 }
fn car(k: i32) -> Car { let c = drive_read.cars[k]; return Car(c.xyz, c.w); }
fn place_car(m: Drive, k: i32) -> vec4f {
    // The farthest first.
    var z = array<f32, 7>(150., 118., 88., 66., 47., 31., 15.5); var lane = array<f32, 7>(0., 1., -1., 1., 0., -1., 1.); var roam = array<f32, 7>(20., 16., 14., 10., 9., 7., 3.6);
    let f = f32(k); let at = z[k] + roam[k] * sin(m.clock * (.16 + .023 * f) + f * 2.1); return vec4f(m.bend * at * at + lane[k] * 3.75 + .16 * sin(m.clock * .3 + f), 0., at, f);
}
fn slab(q: vec2f, half: vec2f, r: f32) -> f32 { let d = abs(q) - half + r; return length(max(d, vec2f(0.))) + min(max(d.x, d.y), 0.) - r; }
fn passing(z: f32, left: bool) -> f32 { let off = select(.5, 0., left) * APART; let u = fract((z + 10. + drive_read.travel + off) / APART + .5) - .5; let d = u * APART; return exp(-d * d / 26.); }

/// What a ray meets above the road.
fn world(o: vec3f, d: vec3f, px: f32) -> vec3f {
    let s = d.xy / max(d.z, .02); var c = city(s, px / max(d.z, .3));
    let flash = 1. + .55 * drive_read.flash;
    // Traffic the other way, behind the wall.
    if (s.x < .25 && abs(s.y) < .30) { for (var k = 0; k < 10; k++) {
        let f = f32(k); let z = 6. + 235. * (1. - fract(f * .1037 + drive_read.travel / 235. * .9 + drive_read.clock * .115 + .06 * chance(f, 3.))); let x = middle(z) - 11.2 - 3.6 * floor(chance(f, 5.) * 2.);
        for (var j = -1; j <= 1; j += 2) {
            let at = vec3f(x + .68 * f32(j), .72, z); let to = at - o; let a = to.z / d.z; if (d.z < .05 || a < 1.) { continue; } let q = o + d * a - at;
            // Smeared by its speed.
            let smear = min(.12 + 5.5 / z, .9); let e = vec2f(max(abs(q.x) - smear, 0.), q.y); let r2 = dot(e, e); let size = .10 + px * z; c += vec3f(.80, .90, 1.) * (2.6 * exp(-r2 / (size * size)) * min(1., .012 / (size * size) + .35) + .040 / (.10 + r2)) * exp(-z * .006) * smoothstep(5., 16., z);
        }
    } }
    // Lamps: a mast, an arm, and the light itself.
    for (var k = LAMPS - 1; k >= 0; k--) { for (var j = 0; j < 2; j++) {
        let left = j == 0; let l = lamp(k, left); if (l.at.z < .8) { continue; } let fog = exp(-l.at.z * .0068);
        let a = l.at.z / max(d.z, .02); let q = o + d * a; let w = px * a;
        if (d.z > .05 && abs(q.x - l.at.x) < 3.4 + w * 2.) {
            let mast = abs(q.x - l.foot.x) - .085; let up = q.y; let arm_x = clamp((q.x - l.foot.x) / (l.at.x - l.foot.x), 0., 1.); let arm_y = 8.0 + 1.1 * sqrt(arm_x) ; 
            let body = max(smoothstep(w, -w, mast) * step(up, 8.05), smoothstep(w, -w, abs(up - arm_y) - .06) * step(0., (q.x - l.foot.x) * sign(l.at.x - l.foot.x)) * step((q.x - l.at.x) * sign(l.at.x - l.foot.x), 0.)) * step(0., up);
            let edge_ = clamp((q.x - l.foot.x) / .085 * sign(l.at.x - l.foot.x), -1., 1.); c = mix(c, l.ink * (.010 + .085 * smoothstep(1., 8.5, up) * (.5 + .5 * edge_)) * fog, body * min(1., 40. / l.at.z));
            let head = slab(q.xy - l.at.xy - vec2f(0., .05), vec2f(.62, .10), .08); c += l.ink * 15. * flash * smoothstep(w, -w, head) * fog;
        }
        let g = halo(o, d, l.at, .55); let g2 = halo(o, d, l.at - vec3f(0., 1.1, 0.), 2.4); c += l.ink * flash * fog * (g.x * .55 + g2.x * g2.x * .115) * smoothstep(.8, 7., l.at.z);
        // The cone below it, in the rain.
        if (d.z > .05) { let below = l.at.y - q.y; if (below > 0.) { let x = (q.x - l.at.x) / (.5 + below * .62); c += l.ink * .020 * flash * fog * exp(-x * x * 2.2) * exp(-below * .28) * min(1., l.at.z / 12.); } }
    } }
    // Walls: where a ray meets a side that bends with the road.
    for (var j = 0; j < 2; j++) {
        let left = j == 0; let side = select(WALL, -WALL, left); let A = drive_read.bend * d.z * d.z; let B = -d.x; let C = side - o.x; var t = -1.;
        if (abs(A) < 1e-6) { t = -C / B; } else { let q = B * B - 4. * A * C; if (q > 0.) { let r = sqrt(q); let t1 = (-B - r) / (2. * A); let t2 = (-B + r) / (2. * A); t = min(t1, t2); if (t < 0.) { t = max(t1, t2); } } }
        if (t < .1 || t > 420. || o.y + d.y * t > TALL + .34) { continue; } let p = o + d * t; if (p.y < 0. || p.y > TALL + .34) { continue; }
        let w = px * t; let z = p.z; let near_lamp = passing(z, left); let other = passing(z, !left); let ink = lamp_ink(left); let u = z + drive_read.travel; let fog = exp(-z * .010);
        // Its marks run into lines.
        let run = noise(vec2f(u * .35, p.y * 26.)) * .5 + noise(vec2f(u * .05, p.y * 70. + 9.)) * .5; let wall_ = smoothstep(w, -w, p.y - TALL);
        var face = ink * (.012 + .105 * near_lamp) * (.35 + .9 * run) * (.45 + .55 * p.y / TALL) + lamp_ink(!left) * .012 * other;
        face += ink * (.10 + .85 * near_lamp) * smoothstep(.030 + w, .0, abs(p.y - TALL + .035)) * .55; face += vec3f(.55, .015, .01) * drive_read.bass * .055 * exp(-abs(z - car(6).at.z) / 5.) * select(1., .15, left);
        c = mix(c, face * fog + vec3f(.014, .010, .013) * (1. - fog), wall_);
        // A rail on top.
        let rail = smoothstep(w, -w, abs(p.y - TALL - .24) - .035); c = mix(c, (ink * (.03 + .75 * near_lamp) * (.6 + .4 * run)) * fog, rail * min(1., 60. / z));
    }
    // Cars, the farthest first.
    for (var k = 0; k < CARS; k++) {
        let m = car(k); let a = (m.at.z - o.z) / max(d.z, .02); if (d.z < .05) { break; } let fog = exp(-m.at.z * .0075); let w = px * a; let p = o + d * a; let q = vec2f(p.x - m.at.x, p.y); if (q.y > 4.5 || abs(q.x) > 6. + m.at.z * .02) { continue; }
        let left_light = passing(m.at.z + 1., true); let right_light = passing(m.at.z + 1., false); let over_ = lamp_ink(true) * left_light + lamp_ink(false) * right_light;
        // The side that shows.
        let side = m.at.x + select(.90, -.90, m.at.x > o.x); let ts = (side - o.x) / select(d.x, 1e-4, abs(d.x) < 1e-4); let ps = o + d * ts; let along = (ps.z - m.at.z) / 4.5;
        if (ts > 0. && along > 0. && along < 1. && ps.y > .16) {
            let roof = mix(.98, mix(1.43, .92, smoothstep(.52, .78, along)), smoothstep(-.02, .20, along)) - .18 * smoothstep(.86, 1., along); let inside = smoothstep(w, -w, ps.y - roof); let wheel = min(length(vec2f(ps.z - m.at.z - .85, ps.y - .33)), length(vec2f(ps.z - m.at.z - 3.65, ps.y - .33)));
            let window = smoothstep(w, -w, max(abs(along - .42) - .27, max(ps.y - roof + .10, .98 - ps.y))); let sweep = passing(ps.z, m.at.x < o.x);
            var body = vec3f(.0045, .0042, .0050) + over_ * .010 + lamp_ink(m.at.x < o.x) * (.16 * exp(-sq((ps.y - .93) / .035)) + .10 * exp(-sq((ps.y - roof + .02) / .03))) * sweep;
            body = mix(body, vec3f(.002) + over_ * .02, window); body = mix(body, vec3f(.0015) + vec3f(.012) * smoothstep(.23, .20, wheel) * step(.17, wheel), smoothstep(.35, .33, wheel)); c = mix(c, body * fog + (1. - fog) * vec3f(.012, .009, .012), inside);
        }
        let lower = slab(q - vec2f(0., .63), vec2f(.92, .37), .16); let t = clamp((q.y - .90) / .53, 0., 1.); let cabin = max(abs(q.x) - mix(.80, .60, t * t), abs(q.y - 1.12) - .31); let tyre = slab(vec2f(abs(q.x) - .70, q.y - .19), vec2f(.12, .20), .04); let shape = min(min(lower, cabin), tyre);
        let solid = smoothstep(w, -w, shape); let brake = .75 + 1.1 * drive_read.bass + 1.6 * drive_read.kick;
        // Thin lamps, and a strip between them.
        let red = slab(vec2f(abs(q.x) - .67, q.y - .80 - .05 * (abs(q.x) - .67)), vec2f(.185, .045), .03); let strip = slab(q - vec2f(0., .805), vec2f(.50, .011), .01);
        if (solid > 0.) {
            var body = vec3f(.0040, .0036, .0042) + over_ * (.012 + .10 * exp(-sq((q.y - .97) / .028)) + .20 * exp(-sq((q.y - 1.405) / .022)));
            let window = smoothstep(w, -w, max(cabin + .085, .985 - q.y)); body = mix(body, vec3f(.0025, .003, .004) + over_ * .035 * smoothstep(.95, 1.4, q.y), window);
            let plate = smoothstep(w, -w, slab(q - vec2f(0., .56), vec2f(.25, .055), .01)); body += vec3f(.11, .10, .09) * plate; body += vec3f(.30, .003, .002) * brake * .05 * exp(-max(red, 0.) / .10);
            c = mix(c, body * fog + (1. - fog) * vec3f(.012, .009, .012), solid);
        }
        let small = min(1., .05 / w); c += vec3f(1., .018, .010) * brake * fog * (7.5 * smoothstep(w, -w, red) * small + 1.6 * smoothstep(w, -w, strip) * min(1., .02 / w));
        c += vec3f(1., .018, .010) * brake * fog * .017 / (.05 + dot(vec2f(abs(q.x) - .67, q.y - .8), vec2f(abs(q.x) - .67, q.y - .8)) * 2.2) * smoothstep(5., 0., length(q));
        // Spray thrown up behind it.
        let mist = exp(-max(q.y, 0.) * 2.6) * exp(-sq(q.x / 1.35)) * smoothstep(-.02, .1, q.y) * (.35 + .9 * noise(vec2f(q.x * 2.2 + m.h * 9., q.y * 2.6 - drive_read.travel * .16))); c += (vec3f(.30, .010, .008) * brake * .16 + over_ * .035 + vec3f(.004)) * mist * fog * drive_read.speed / 40.;
    }
    return c;
}

fn ray(at: vec2f) -> vec3f { let s = vec2f((at.x - .5) * 2. * frame.size.x / frame.size.y, (LEVEL - at.y) * 2.) / ZOOM; return normalize(vec3f(s, 1.)); }
fn eye() -> vec3f { return EYE + vec3f(.05 * sin(drive_read.clock * .7), .012 * sin(drive_read.travel * .9) * .5, 0.); }
/// The world upside down, as still water would show it.
@fragment fn reflect_(@builtin(position) at: vec4f) -> @location(0) vec4f {
    let uv = at.xy / (frame.size * .5); if (uv.y < LEVEL - .01) { return vec4f(0.); } let d = ray(uv); let e = eye(); let c = world(vec3f(e.x, -e.y, e.z), vec3f(d.x, max(-d.y, .0), d.z), 4. / (ZOOM * frame.size.y));
    // A very bright light keeps its color.
    return vec4f(c * min(1., 5. / max(max(c.r, c.g), max(c.b, .01))), 1.);
}
fn dashes(u: f32, on: f32, every: f32, blur: f32) -> f32 { let x = abs((fract(u / every + .5) - .5) * every); return smoothstep(on * .5 + blur, on * .5 - blur, x); }
fn road(o: vec3f, d: vec3f, uv: vec2f, px: f32) -> vec3f {
    let t = -o.y / d.y; let p = o + d * t; let z = p.z; let x = p.x - middle(z); let u = z + drive_read.travel; let foot = px * t; let long = foot / max(-d.y, .004); let far = exp(-z * .0085);
    // The asphalt runs by: its grain is drawn out along the way.
    let run = 1. + drive_read.speed * .045; let fine = smoothstep(26., 5., z); let g1 = noise(vec2f(x * 46., u * 9. / run)); let g2 = noise(vec2f(x * 9., u * 1.1 / run)); let pools = smoothstep(.40, .72, noise(vec2f(x * .55 + 3., u * .060)) * .65 + noise(vec2f(x * 1.7, u * .17)) * .35);
    let worn = exp(-sq((abs(fract((x + 1.875) / 3.75) - .5) - .24) / .09)); let grain = mix(.5, g1 * .6 + g2 * .4, fine);
    var lit = vec3f(.0025, .0026, .0034);
    for (var k = 0; k < 5; k++) { for (var j = 0; j < 2; j++) { let l = lamp(k, j == 0); let v = l.at - vec3f(p.x, 0., z); let r2 = dot(v, v); lit += l.ink * (1. + .55 * drive_read.flash) * 62. * 9. / (r2 * sqrt(r2)) * exp(-l.at.z * .006); } }
    // Its own headlights.
    lit += vec3f(.62, .72, .85) * .34 * exp(-sq((x + .9) / (1.2 + z * .13))) * smoothstep(3., 9., z) * exp(-z * .052);
    let ink = .008 + .017 * grain - .004 * worn;
    let blur = .05 + drive_read.speed * .012 + long * .5; let w = .075 + foot * .35; let soft_ = foot + .012;
    let lane = smoothstep(w + soft_, w - soft_, abs(abs(x) - 1.875)) * dashes(u, 3.6, 11., blur); let rim = smoothstep(w + soft_, w - soft_, abs(abs(x) - 5.75)); let paint = max(lane, rim) * (.62 + .38 * g2) * (1. - .55 * pools);
    var c = lit * mix(ink * (1. - .45 * pools), .34, paint);
    // The mirror, drawn out towards the eye and broken by the grain.
    let down = uv.y - LEVEL; let wet = mix(.42, 1., pools); let shake = (vec2f(noise(vec2f(x * 12., u * 2.1)), noise(vec2f(x * 5. + 40., u * .9))) - .5) * vec2f(.0065, .030) * mix(1., .35, pools) * smoothstep(0., .12, down) * mix(.25, 1., fine);
    var sum = vec3f(0.); var weight = 0.; let reach = mix(1.0, .62, pools) * down + .004; let start = fract(52.98 * fract(dot(uv * frame.size, vec2f(.06711, .00584)) + fract(drive_read.clock * 61.8)));
    for (var i = 0; i < 24; i++) { let f = (f32(i) + .5 + (start - .5) * .9) / 24.; let s = (f * f * 1.25 - .25 * (1. - f)) ; let y = uv.y + shake.y - s * reach; let k = exp(-f * 1.7); if (y < LEVEL + .001) { continue; } sum += textureSampleLevel(mirror, linear, vec2f(uv.x + shake.x * (1. + f) + (fract(f32(i) * .618 + start) - .5) * .010 * smoothstep(0., .25, down) * (.3 + f), y), 0.).rgb * k; weight += k; }
    sum /= max(weight, .3); let face = clamp(-d.y, 0., 1.); let fresnel = .10 + .90 * pow(1. - face, 3.4); 
    let streak = .55 + .9 * mix(.5, noise(vec2f(x * 21., u * .28 / run)), fine); c += sum * fresnel * wet * streak * mix(1.05, .62, paint) * 1.75;
    // Drops hit the water.
    if (z < 22.) { let cell = vec2f(x, u) * 5.2; let n = floor(cell); let when = drive_read.clock * 1.6 + chance(n.x, n.y) * 9.; let life = fract(when); let h = chance(n.x + floor(when) * 7., n.y + 5.); let q = (cell - n - .5 - (vec2f(h, chance(n.y, n.x)) - .5) * .5) / 5.2; let r = length(q); let ring = smoothstep(.010, .0, abs(r - life * .060)) * (1. - life) * step(.45, h); c += sum * ring * .30 * smoothstep(22., 8., z) + lit * ring * .03; }
    return mix(vec3f(.017, .012, .015) * (1. + drive_read.level), c, far);
}
@fragment fn draw(@builtin(position) at: vec4f) -> @location(0) vec4f {
    let uv = at.xy / frame.size; let d = ray(uv); let o = eye(); let px = 2. / (ZOOM * frame.size.y); if (d.y >= -.0015) { return vec4f(world(o, d, px), 1.); }
    // What stands on the road hides it: the road shows where the ray gets to the ground first.
    let t = -o.y / d.y; return vec4f(stands(o, d, t, uv, px), 1.);
}
/// A ray that goes down meets the road, or something before it.
fn stands(o: vec3f, d: vec3f, t: f32, uv: vec2f, px: f32) -> vec3f {
    let p = o + d * t; let x = p.x - middle(p.z); var cover = smoothstep(WALL - .01, WALL + .01, abs(x)); var light = vec3f(0.);
    for (var k = 0; k < CARS; k++) {
        let m = car(k); let a = (m.at.z - o.z) / d.z; let q = vec2f(o.x + d.x * a - m.at.x, o.y + d.y * a); let w = px * a;
        if (m.at.z < p.z) { let lower = slab(q - vec2f(0., .63), vec2f(.92, .37), .16); let u = clamp((q.y - .90) / .53, 0., 1.); let cabin = max(abs(q.x) - mix(.80, .60, u * u), abs(q.y - 1.12) - .31); let tyre = slab(vec2f(abs(q.x) - .70, q.y - .19), vec2f(.12, .20), .04); cover = max(cover, smoothstep(w, -w, min(min(lower, cabin), tyre))); }
        let side = m.at.x + select(.90, -.90, m.at.x > o.x); let ts = (side - o.x) / select(d.x, 1e-4, abs(d.x) < 1e-4); let ps = o + d * ts; let along = (ps.z - m.at.z) / 4.5; if (ts > 0. && ts < t && along > 0. && along < 1. && ps.y > .16 && ps.y < 1.4) { let roof = mix(.98, mix(1.43, .92, smoothstep(.52, .78, along)), smoothstep(-.02, .20, along)) - .18 * smoothstep(.86, 1., along); cover = max(cover, smoothstep(w, -w, ps.y - roof)); }
        // Under a car it is dark, and behind it the road is red.
        let below = p - m.at; let dark = smoothstep(1.25, .75, abs(below.x)) * smoothstep(-.35, .15, below.z) * smoothstep(5., 4.2, below.z); light -= vec3f(dark);
        let red = m.at.z - p.z; if (red > 0. && red < 9.) { light += vec3f(.0); let e = vec2f(below.x, red * .55); cover = cover; light += vec3f(1., .02, .01) * .03 * exp(-dot(e, e) * .8) * (1. + 2. * drive_read.kick); }
        // Its own glow and its spray lie over the road.
        if (m.at.z < p.z + 6. && q.y > -.3) { let e = vec2f(abs(q.x) - .67, q.y - .8); light += vec3f(1., .018, .010) * (.75 + 1.1 * drive_read.bass + 1.6 * drive_read.kick) * exp(-m.at.z * .0075) * .010 / (.05 + dot(e, e) * 2.2) * smoothstep(3., 0., length(q)); }
    }
    let shade = max(vec3f(1.) + min(light, vec3f(0.)), vec3f(.12)); 
    // Only what is seen is worked out.
    var c = vec3f(0.); if (cover < .999) { c = road(o, d, uv, px) * shade + max(light, vec3f(0.)); } if (cover > .001) { c = mix(c, world(o, d, px), cover); } return c;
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
