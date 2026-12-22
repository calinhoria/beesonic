// The shout of the monster: four stripes of wet paint that run out of its mouth
// and draw the music on the wall.
fn band(at: f32) -> f32 {
    let x = clamp(at, 0., 1.) * 15.;
    let i = min(u32(x), 14u);
    return mix(state(3u + i), state(4u + i), smoothstep(0., 1., fract(x)));
}
const FROM = vec2f(478., 398.);
const TO = vec2f(1935., 372.);
// Middle of the paint at x, for one of its stripes.
fn middle(x: f32, lag: f32) -> f32 {
    let s = clamp((x - FROM.x) / (TO.x - FROM.x), 0., 1.);
    let t = fx.time;
    let grow = smoothstep(.02, .26, s);
    let loud = band(s * .95);
    let hump = pow(.5 + .5 * sin(x * .0262 - t * 4.2 - lag), 2.2);
    let calm = sin(x * .011 - t * 2.1 - lag * .6) * 12. + sin(x * .047 - t * 6. + lag) * (4. + 12. * loud);
    return mix(FROM.y, TO.y, s) + grow * (calm + 34. * loud - hump * (14. + 135. * loud));
}
fn effect(uv: vec2f) -> vec4f {
    let p = uv * vec2f(1920., 1080.);
    if (p.x < FROM.x - 4. || p.y < 190. || p.y > 640.) { return vec4f(0.); }
    let t = fx.time;
    let s = clamp((p.x - FROM.x) / (TO.x - FROM.x), 0., 1.);
    let open = state(25u);
    let grow = smoothstep(-.01, .22, s);
    let wide = (5. + 19. * grow * (.72 + .55 * band(s * .95) + .18 * state(0u))) * mix(smoothstep(.08, .16, s), 1., open);
    // Edges between the stripes, from the top down.
    let y0 = middle(p.x, 0.) - 2. * wide;
    let y1 = middle(p.x, .22) - .85 * wide;
    let y2 = middle(p.x, .44) + .15 * wide;
    let y3 = middle(p.x, .62) + 1.1 * wide;
    var y4 = middle(p.x, .80) + 2.2 * wide;
    // Drips hang from the lower edge, longer where the music is louder.
    let cell = 23.;
    let c = floor(p.x / cell);
    let r = hash1(vec2f(c, 5.));
    if (r < .42 && s > .12) {
        let cx = (c + .5) * cell;
        let sc = clamp((cx - FROM.x) / (TO.x - FROM.x), 0., 1.);
        let len = (18. + 120. * hash1(vec2f(c, 9.))) * (.25 + 1.1 * band(sc * .95));
        let end = middle(cx, .80) + 2.2 * wide + len;
        let half_w = 3.2 + 2.6 * hash1(vec2f(c, 2.));
        let dx = abs(p.x - cx);
        // Paint gathers at the top and in the drop at the end.
        let top = half_w + 7. * exp(-max(p.y - y4, 0.) * .11);
        let drop = length(vec2f(dx, max(p.y - end, 0.))) - half_w * (1. + .35 * smoothstep(26., 4., end - p.y));
        if (dx < top && p.y < end || drop < 0.) { y4 = max(y4, p.y + min(top - dx, 3.)); }
    }
    let body = min(p.y - y0, y4 - p.y);
    if (body < -9. || wide < .6) { return vec4f(0.); }
    var color = vec3f(.86, .012, .33);
    color = mix(color, vec3f(1., .70, .012), smoothstep(-1., 1., p.y - y1));
    color = mix(color, vec3f(.008, .62, .60), smoothstep(-1., 1., p.y - y2));
    color = mix(color, vec3f(.20, .018, .46), smoothstep(-1., 1., p.y - y3));
    // Halftone dots in the lower part of each stripe.
    let g = (p * mat2x2f(.707, .707, -.707, .707)) / 9.;
    let dot_r = length(fract(g) - .5);
    let deep = max(smoothstep(.45, 1., (p.y - y0) / max(y1 - y0, 1.)) * step(p.y, y1), smoothstep(.4, 1., (p.y - y2) / max(y3 - y2, 1.)) * step(y2, p.y) * step(p.y, y3));
    color *= 1. - .55 * smoothstep(.06, -.04, dot_r - .46 * deep) * step(.02, deep);
    // A wet highlight along the top edge, broken like a brush stroke.
    let shine = smoothstep(2.2, .8, abs(p.y - y0 - 8. - 3. * grow)) * smoothstep(.1, .25, noise(vec2f(p.x * .018 - t * 1.6, 3.))) * grow;
    color = mix(color, vec3f(1.), shine * .9);
    // The concrete shows through a little.
    color *= .88 + .16 * noise(p * .21) + .05 * noise(p * .06);
    let ink = smoothstep(-5.5, -4.2, body);
    let paint = smoothstep(-.8, .8, body);
    let a = ink * smoothstep(FROM.x - 4., FROM.x + 12., p.x);
    return vec4f(mix(vec3f(.010, .006, .018), color, paint) * a, a);
}
