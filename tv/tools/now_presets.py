#!/usr/bin/env python3
# Writes the "Now playing" pack: python3 tools/now_presets.py app/src/main/assets/milkdrop-now
# Then check the shaders with tools/presetlint.sh app/src/main/assets/milkdrop-now/*.milk.
#
# Each preset shows the song's cover and details with a visualization. They read songcover, songblur,
# songpalette, songinfo, songtimes and songsound (the spectrum, wave and needles: viz/NowSound.kt).
#
# Layouts are drawn for a 16:9 screen, in screen heights: X from 0 to 1.778, Y from 0 (top) to 1. A narrower view
# gets the same layout made smaller, in its middle.
import os
import sys

from song_presets import HEAD, shader

FRAME = """q1 = song1;
q3 = song4; q4 = song5; q5 = song6;
q9 = song10;
q15 = song15;
q17 = song17; q18 = song18; q19 = song19; q20 = song20;"""

# The design canvas and what every preset draws with.
LIB = """
float2 design(float2 p) { float ar = texsize.x*texsize.w; float s = min(1.0, ar/1.7778); return float2((p.x - 0.5)*ar, p.y - 0.5)/s + float2(0.8889, 0.5); }
float2 boxat(float2 p, float x, float y, float w, float h) { return (p - float2(x, y))/float2(w, h); }
float rbox(float2 p, float2 c, float2 h, float r) { float2 d = abs(p - c) - h + r; return length(max(d, float2(0, 0))) + min(max(d.x, d.y), 0.0) - r; }
float3 vivid(float3 c) { float top = max(max(c.x, c.y), max(c.z, 0.25)); return c/top; }
float3 tone(float x) { return vivid(tex2D(sampler_fw_songpalette, float2(x, 0.5)).xyz); }
float3 first() { float3 c = tone(0.0625); return lerp(c, float3(0.2, 0.9, 0.95), 0.25); }
float3 second() { float3 c = vivid(float3(q3, q4, q5)); return lerp(c, float3(1.0, 0.6, 0.2), 0.25); }
float band(float i) { return tex2D(sampler_fc_songsound, float2((i + 0.5)/256.0, 0.125)).x; }
float cap(float i) { return tex2D(sampler_fc_songsound, float2((i + 0.5)/256.0, 0.125)).y; }
float sig(float x) { return tex2D(sampler_fc_songsound, float2(x, 0.375)).x*2 - 1; }
float3 levels() { return tex2D(sampler_fc_songsound, float2(0.5/256.0, 0.625)).xyz; }"""

# The words and the progress bar, the same in all of them.
WORDS = """
float3 words(float3 under, float2 p, float x, float y, float w, float3 ink) {
  float2 t = boxat(p, x, y, w, w*0.375);
  if (inbox(t) <= 0) return under;
  // The title's row or the artist's; a long one goes round and round, fading at both ends.
  float upper = step(t.y, 0.6);
  float period = lerp(q20, q19, upper);
  float u = t.x*1024;
  float soft = 1;
  if (period > 0) {
    u = frac((u + lerp(q18, q17, upper))/period)*period;
    // Standing, its first letter is whole.
    float left = lerp(1.0, smoothstep(0.0, 0.045, t.x), step(0.5, lerp(q18, q17, upper)));
    soft = left*smoothstep(1.0, 0.93, t.x);
  }
  float3 s = tex2D(sampler_fc_songinfo, float2(u/4096.0, t.y)).xyz*soft;
  under *= 1 - 0.6*saturate(s.z + s.x);
  float fade = lerp(0.86, 1.0, upper);
  return lerp(under, ink*fade, s.x);
}
float3 playbar(float3 under, float2 p, float x0, float x1, float y, float3 ink, float3 lit) {
  float along = saturate((p.x - x0)/(x1 - x0));
  float d = length(float2(p.x - clamp(p.x, x0, x1), p.y - y));
  float3 col = (along <= q1) ? lit : ink*0.35;
  under = lerp(under, col, smoothstep(0.0055, 0.0035, d));
  float2 a = boxat(p, x0 - 0.022 - 0.176, y - 0.023, 0.176, 0.044);
  if (inbox(a) > 0) under = lerp(under, ink, tex2D(sampler_fc_songtimes, float2(a.x*0.5, a.y)).x);
  float2 b = boxat(p, x1 + 0.022, y - 0.023, 0.176, 0.044);
  if (inbox(b) > 0) under = lerp(under, ink, tex2D(sampler_fc_songtimes, float2(0.5 + b.x*0.5, b.y)).x);
  return under;
}"""

SAMPLERS = ["fc_songcover", "fc_songblur", "fw_songpalette", "fc_songinfo", "fc_songtimes", "fc_songsound", "noise_lq"]

PLAIN_WARP = """warp_1=`shader_body
warp_2=`{
warp_3=`  ret = float3(0, 0, 0);
warp_4=`}"""


def write(out, name, warp, helpers, body, more=(), per_frame=""):
    frame = "\n".join(f"per_frame_{i}={line}" for i, line in enumerate((FRAME + per_frame).split("\n"), 1))
    comp = shader("comp", SAMPLERS + list(more), LIB + WORDS + helpers, body)
    with open(os.path.join(out, name + ".milk"), "w") as f:
        f.write(HEAD + frame + "\n" + warp + "\n" + comp + "\n")


# ---- Neon Scope: a wave across the whole width over a grid, its echoes drifting upward. ----

SCOPE_WARP_BODY = """
  float2 p = design(uv);
  float2 n = tex2D(sampler_noise_lq, uv*0.035 + time*0.004).xy - 0.5;
  float2 from = uv + float2(n.x*0.006, 0.009 + n.y*0.003);
  ret = tex2D(sampler_main, from).xyz*0.84 - 0.01;
  float x = uv.x;
  float loud = 0.4 + 0.6*levels().z;
  float y1 = 0.62 + sig(x)*0.17*loud;
  float y2 = 0.62 + sig(frac(x + 0.37))*0.27*loud*(0.5 + band(floor(x*47)));
  float d1 = abs(p.y - y1);
  float d2 = abs(p.y - y2);
  ret = max(ret, first()*(smoothstep(0.006, 0.0015, d1) + 0.35*exp(-d1*55)));
  ret = max(ret, second()*(smoothstep(0.004, 0.001, d2)*0.85 + 0.22*exp(-d2*70)));"""

SCOPE_BODY = """
  float2 p = design(uv);
  float3 a = first();
  float3 b = second();
  ret = float3(0.012, 0.028, 0.045) + a*0.035*(1 - uv.y);
  // The floor: a grid running to the horizon, rippled by the wave.
  float deep = p.y - 0.56;
  if (deep > 0.004) {
    float z = 0.22/deep;
    float gx = (p.x - 0.889)*z*3.2 + sin(z*2.0 + time*0.7)*0.12*(0.3 + levels().z);
    float gz = z*3.0 + time*0.35 + sin(gx*1.1 + time)*0.08*(1 + 2*levels().z);
    float lx = smoothstep(0.035, 0.0, abs(frac(gx) - 0.5)*deep*1.6);
    float lz = smoothstep(0.10, 0.0, abs(frac(gz) - 0.5));
    ret += a*(lx + lz)*0.22*saturate(deep*3);
  }
  ret += tex2D(sampler_main, uv).xyz;
  // The wave as it is now, sharp over its echoes.
  float y1 = 0.62 + sig(uv.x)*0.17*(0.4 + 0.6*levels().z);
  float d = abs(p.y - y1);
  ret += lerp(a, float3(1, 1, 1), 0.65)*smoothstep(0.0045, 0.001, d);
  // The cover, top left, with a thin frame.
  float2 c = boxat(p, 0.052, 0.055, 0.30, 0.30);
  float edge = rbox(p, float2(0.202, 0.205), float2(0.15, 0.15), 0.008);
  ret += a*0.5*exp(-max(edge, 0.0)*60)*step(0.0, edge);
  if (inbox(c) > 0) ret = tex2D(sampler_fc_songcover, c).xyz;
  ret = words(ret, p, 0.385, 0.052, 0.86, float3(1, 1, 1));
  ret *= 1 - 0.5*smoothstep(0.89, 0.95, p.y);
  ret = playbar(ret, p, 0.126, 1.652, 0.945, float3(1, 1, 1), a);"""


def neon_scope(out):
    warp = shader("warp", ["fc_songsound", "fw_songpalette", "noise_lq"], LIB, SCOPE_WARP_BODY)
    write(out, "BeeSonic - Neon Scope", warp, "", SCOPE_BODY)


# ---- Glass Bars: spectrum bars with falling peak caps on a glossy floor, the song on a frosted card. ----

BARS_HELPERS = """
float3 smoke(float2 p) {
  float2 w = p*2.4;
  w += 0.55*sin(w.yx*1.7 + float2(time*0.21, -time*0.17));
  w += 0.35*sin(w.yx*3.1 + float2(-time*0.13, time*0.19));
  float thin1 = pow(saturate(1 - abs(sin(w.x*1.3 + w.y*0.7))*1.7), 2);
  float thin2 = pow(saturate(1 - abs(sin(w.y*1.6 - w.x*0.5 + 1.3))*2.0), 2);
  float fill = 0.5 + 0.5*sin(w.x*0.8 - w.y*1.1);
  float3 base = lerp(float3(0.015, 0.04, 0.07), first()*0.2, fill*(1 - p.y*0.5));
  return base + first()*thin1*0.32 + second()*thin2*0.28;
}
// The bar at p, its colour and how much it covers.
float4 bars(float2 p) {
  float x = (p.x - 0.02)/0.03620;
  float i = floor(x);
  float inside = step(0.0, i)*step(i, 47.0)*step(0.11, x - i)*step(x - i, 0.89);
  float3 col = lerp(first(), second(), smoothstep(-0.4, 0.4, sin(i*0.37) + 0.5*sin(i*0.91)));
  float top = 0.90 - 0.008 - band(i)*0.40;
  float body = step(top, p.y)*step(p.y, 0.90);
  float glow = 0.55 + 0.45*saturate((0.90 - p.y)/max(0.90 - top, 0.01));
  float peak = 0.90 - 0.022 - cap(i)*0.40;
  float dash = step(abs(p.y - peak), 0.0042);
  return float4(lerp(col*glow, lerp(col, float3(1, 1, 1), 0.6), dash), inside*saturate(body*0.92 + dash));
}"""

BARS_BODY = """
  float2 p = design(uv);
  float3 bg = smoke(p);
  ret = bg;
  float4 b = bars(p);
  ret = lerp(ret, b.xyz, b.w);
  if (p.y > 0.903) {
    float deep = p.y - 0.903;
    float2 m = float2(p.x + sin(p.y*260 + time*2)*0.0025, 0.90 - deep*1.9);
    float4 r = bars(m);
    ret = lerp(bg*0.45, r.xyz*0.6, r.w*saturate(1 - deep*9));
  }
  // The card: the smoke behind it softened, lightened, with a bright rim.
  float d = rbox(p, float2(0.889, 0.258), float2(0.61, 0.195), 0.035);
  if (d < 0) {
    float3 soft = lerp(tex2D(sampler_fc_songblur, uv).xyz*0.45, first()*0.2, 0.45);
    ret = lerp(ret, soft, 0.72) + 0.055;
  }
  ret += float3(1, 1, 1)*smoothstep(0.0035, 0.0, abs(d + 0.002))*0.35;
  ret *= 1 - 0.35*exp(-max(d, 0.0)*40)*step(0.0, d);
  float2 c = boxat(p, 0.315, 0.098, 0.32, 0.32);
  if (rbox(p, float2(0.475, 0.258), float2(0.16, 0.16), 0.018) < 0) ret = tex2D(sampler_fc_songcover, c).xyz;
  ret = words(ret, p, 0.668, 0.078, 0.78, float3(1, 1, 1));
  ret = playbar(ret, p, 0.768, 1.372, 0.408, float3(1, 1, 1), first());"""


def glass_bars(out):
    write(out, "BeeSonic - Glass Bars", PLAIN_WARP, BARS_HELPERS, BARS_BODY)


# ---- Cover Tunnel: the cover floating in a tunnel of rings that carry the wave outward. ----

TUNNEL_BODY = """
  float2 p = design(uv);
  float2 v = p - float2(0.889, 0.385);
  float r = max(length(v*float2(0.82, 1.0)), 0.02);
  // Mirrored left and right, so the turn has no seam.
  float turn = abs(atan2(v.x, v.y))/3.14159;
  float thump = levels().z;
  float z = log(r)*5.5 - time*0.75;
  float2 echo = float2(turn*1.3 + 0.1*sin(time*0.11), z*0.11);
  float3 stretched = tex2D(sampler_fc_songblur, abs(frac(echo*0.5)*2 - 1)).xyz;
  float3 a = first();
  float3 b = second();
  ret = stretched*0.45*smoothstep(0.1, 0.75, r);
  float loud = band(floor(turn*40));
  float wob = sig(abs(frac((turn*0.9 + z*0.05)*0.5)*2 - 1))*(0.55 + 0.75*loud);
  float k = z + wob;
  float ring = abs(frac(k) - 0.5);
  float which = step(0.25, frac(floor(k)*0.5));
  float3 col = lerp(a, b, which);
  float near = smoothstep(0.12, 0.55, r);
  float thick = smoothstep(0.10, 0.015, ring);
  ret += col*(thick*(0.55 + 0.8*loud) + exp(-ring*7)*0.18)*near;
  float fine = abs(frac(k*3 + wob) - 0.5);
  ret += lerp(col, float3(1, 1, 1), 0.3)*smoothstep(0.09, 0.0, fine)*0.12*near;
  ret += col*thump*0.12*near;
  // Dark behind the words.
  float2 under = (p - float2(0.889, 0.80))*float2(1.0, 2.3);
  ret *= 1 - 0.85*smoothstep(0.75, 0.25, length(under));
  float side = 0.232*(1 + 0.025*thump);
  float edge = rbox(p, float2(0.889, 0.36), float2(side, side), 0.006);
  ret *= 1 - 0.6*exp(-max(edge, 0.0)*28)*step(0.0, edge);
  ret += a*exp(-max(edge, 0.0)*120)*step(0.0, edge)*(0.25 + 0.6*thump);
  if (edge < 0) ret = tex2D(sampler_fc_songcover, boxat(p, 0.889 - side, 0.36 - side, side*2, side*2)).xyz;
  ret = words(ret, p, 0.459, 0.625, 0.86, float3(1, 1, 1));
  ret = playbar(ret, p, 0.50, 1.278, 0.955, float3(1, 1, 1), a);"""


def cover_tunnel(out):
    write(out, "BeeSonic - Cover Tunnel", PLAIN_WARP, "", TUNNEL_BODY)


# ---- Night Deck: a hi-fi of the eighties: a phosphor scope, two needle meters, an LED spectrum, a dot display. ----

DECK_WARP_BODY = """
  float ar = texsize.x*texsize.w;
  float2 v = (uv - 0.5)*float2(ar, 1);
  float thump = levels().z;
  float turn = 0.035 + 0.03*sin(time*0.11);
  float2 w = float2(v.x*cos(turn) - v.y*sin(turn), v.x*sin(turn) + v.y*cos(turn))*(0.955 - 0.02*thump);
  ret = tex2D(sampler_main, w/float2(ar, 1) + 0.5).xyz*0.83 - 0.012;
  float3 green = float3(0.25, 1.0, 0.45);
  float3 warm = lerp(second(), float3(1.0, 0.7, 0.2), 0.6);
  float d1 = abs(uv.y - 0.5 - sig(uv.x)*0.30);
  float d2 = abs(uv.y - 0.5 + sig(frac(uv.x + 0.5))*0.18 - 0.22*sin(uv.x*6.2832 + time*0.4));
  ret = max(ret, green*(smoothstep(0.008, 0.002, d1) + 0.25*exp(-d1*50)));
  ret = max(ret, warm*(smoothstep(0.006, 0.002, d2)*0.8 + 0.15*exp(-d2*60)));"""

DECK_HELPERS = """
float seg(float2 p, float2 a, float2 b) { float2 ab = b - a; float t = saturate(dot(p - a, ab)/dot(ab, ab)); return length(p - a - ab*t); }
// A well sunk in the metal: dark, with a shadow above and a light lip below.
float3 well(float3 under, float2 p, float2 c, float2 h, float3 face) {
  float d = rbox(p, c, h, 0.012);
  under *= 1 - 0.6*exp(-max(d, 0.0)*90)*step(0.0, d);
  under += float3(0.5, 0.36, 0.2)*smoothstep(0.004, 0.0, abs(d - 0.004))*step(c.y, p.y)*0.6;
  return (d < 0) ? face : under;
}
float3 meter(float3 under, float2 p, float2 c, float level) {
  float d = rbox(p, c, float2(0.148, 0.093), 0.012);
  if (d > 0.012) return under;
  float2 v = p - (c + float2(0, 0.135));
  float lamp = exp(-length((p - c - float2(0, 0.06))*float2(1.0, 1.4))*7);
  float3 face = lerp(float3(0.62, 0.34, 0.06), float3(1.0, 0.86, 0.45), lamp);
  float ang_ = atan2(v.x, -v.y);
  float rr = length(v);
  float arc = smoothstep(0.0028, 0.0008, abs(rr - 0.165))*step(abs(ang_), 0.72);
  float ticks = step(0.165, rr)*step(rr, 0.182)*step(abs(ang_), 0.72)*step(abs(frac(ang_*7.6) - 0.5), 0.08);
  float3 ink = (ang_ > 0.36) ? float3(0.75, 0.08, 0.02) : float3(0.14, 0.08, 0.02);
  face = lerp(face, ink, saturate(arc + ticks));
  float at = -0.72 + 1.44*level;
  float2 tip = float2(sin(at), -cos(at))*0.178;
  face = lerp(face, float3(0.08, 0.05, 0.03), smoothstep(0.0042, 0.0018, seg(v, float2(0, 0), tip)));
  face = lerp(face, float3(0.06, 0.04, 0.02), smoothstep(0.036, 0.032, rr));
  return well(under, p, c, float2(0.148, 0.093), face);
}"""

DECK_BODY = """
  float2 p = design(uv);
  float grain = tex2D(sampler_noise_lq, float2(uv.x*0.02, uv.y*3.1)).x;
  ret = float3(0.085, 0.072, 0.062)*(0.75 + 0.5*grain)*(1.15 - 0.4*uv.y);
  float3 green = float3(0.35, 1.0, 0.55);
  float3 amber = float3(1.0, 0.66, 0.12);
  // The cover in its slot.
  ret = well(ret, p, float2(0.285, 0.335), float2(0.228, 0.228), float3(0, 0, 0));
  float2 c = boxat(p, 0.065, 0.115, 0.44, 0.44);
  if (inbox(c) > 0) ret = tex2D(sampler_fc_songcover, c).xyz;
  // The scope window, on the screen's whole feedback picture.
  float2 s = boxat(p, 0.555, 0.115, 1.17, 0.44);
  float3 glass = float3(0.0, 0.035, 0.015);
  if (inbox(s) > 0) {
    glass += tex2D(sampler_main, s).xyz;
    float gridx = smoothstep(0.03, 0.0, abs(frac(s.x*12) - 0.5) - 0.47);
    float gridy = smoothstep(0.06, 0.0, abs(frac(s.y*5) - 0.5) - 0.44);
    glass += green*0.05*((abs(frac(s.x*12) - 0.5) > 0.485) + (abs(frac(s.y*5) - 0.5) > 0.47));
  }
  ret = well(ret, p, float2(1.14, 0.335), float2(0.592, 0.228), glass);
  // The dot display.
  float3 display = float3(0.012, 0.05, 0.028);
  float2 dot_ = frac(p*180) - 0.5;
  display += green*0.035*step(length(dot_), 0.3);
  ret = well(ret, p, float2(0.545, 0.772), float2(0.488, 0.183), display);
  ret = words(ret, p, 0.075, 0.605, 0.72, green);
  ret = playbar(ret, p, 0.192, 0.900, 0.918, green, amber);
  // Two needles.
  float3 lv = levels();
  ret = meter(ret, p, float2(1.229, 0.682), lv.x);
  ret = meter(ret, p, float2(1.585, 0.682), lv.y);
  // The LED spectrum: 32 columns of 12.
  ret = well(ret, p, float2(1.407, 0.875), float2(0.326, 0.08), float3(0.015, 0.02, 0.012));
  float2 g = boxat(p, 1.095, 0.807, 0.624, 0.136);
  if (inbox(g) > 0) {
    float col = floor(g.x*32);
    float row = floor((1 - g.y)*12);
    float on = step(row + 0.5, band(floor(col*1.5))*12);
    float shape = step(0.12, frac(g.x*32))*step(frac(g.x*32), 0.88)*step(0.18, frac((1 - g.y)*12));
    float3 lamp = (row < 7) ? float3(0.2, 0.95, 0.25) : ((row < 10) ? amber : float3(1.0, 0.25, 0.1));
    ret = lerp(ret, lamp*(0.12 + 0.88*on), shape);
  }"""


def night_deck(out):
    warp = shader("warp", ["fc_songsound", "fw_songpalette"], LIB, DECK_WARP_BODY)
    write(out, "BeeSonic - Night Deck", warp, DECK_HELPERS, DECK_BODY)


# ---- Christmas Room: a painted living room (tv/xmas). The shader brings it to life: the tree's own bulbs shine in
# five colours, in patterns that step with the music, a fire burns over the charcoal with sparks and embers and lights the room, the candles flicker, snow
# falls at the window. The cover hangs in the frame and the song is engraved on a plaque on the mantel (viz/NowCard.kt).
# The places below are measured on the painting. ----

# The lights' clock: a step on every beat (or each second without one), a new pattern every sixteen steps.
# q21 steps, q22 the pattern, q23 the flash of a beat, q24 a sweep that runs faster the louder the music is.
XMAS_FRAME = """
vol = (bass_att + mid_att + treb_att)/3;
beat = above(bass, max(1.08, bass_att*1.12))*above(time - lastbeat, 0.28);
tick = max(beat, above(time - lastbeat, 1.1));
power = if(tick, beat, power);
lastbeat = if(tick, time, lastbeat);
steps = steps + tick;
sweep = sweep + (0.20 + 0.45*min(vol, 1.8))/max(fps, 10);
q21 = steps;
q22 = int(steps/16) % 6;
q23 = power*max(0, 1 - (time - lastbeat)*2.8);
q24 = sweep;"""

# Where each tongue of the back of the fire stands: x, its root, half width, height, strength.
BACK_TONGUES = [
    (0.838, 0.838, 0.026, 0.058, 1.05),
    (0.903, 0.806, 0.033, 0.082, 1.15),
    (0.968, 0.836, 0.024, 0.062, 1.00),
]
# Where each tongue of the front of the fire stands: x, its root, half width, height, strength.
FRONT_TONGUES = [
    (0.866, 0.872, 0.020, 0.040, 0.85),
    (0.942, 0.874, 0.017, 0.032, 0.75),
]


def fire_layer(name, tongues, first, floor, bite):
    calls = "".join(
        f"  heat += tongue(q, {x}, {base}, {w}, {h}, {power}, {3.3 + 0.58 * (i % 5):.2f}, {5.8 + 0.83 * (i % 3):.2f}, {i * 2.3:.1f}, {i * 5.1:.1f});\n"
        for i, (x, base, w, h, power) in enumerate(tongues, first))
    return f"""
// Heat of the {name} tongues at p, bent by slow eddies and torn by quicker ones, both rising.
float {name}fire(float2 p, float2 eddy) {{
  float lift = clamp(({floor} - p.y)/0.14, 0.0, 1.3);
  float2 q = p + eddy*float2(0.085*(0.20 + lift), 0.055*(0.2 + lift));
  float heat = 0;
{calls}  float n = turb(q*float2(1.15, 0.36) + float2(0, time*0.230)) - 0.5;
  float m = turb(q*float2(2.30, 0.76) + float2(0.23, time*0.540)) - 0.5;
  return clamp(heat*clamp(1 + (n*2.6 + m*1.8)*({bite} + lift), 0.0, 2.3), 0.0, 1.6);
}}"""


XMAS_HELPERS = """
float3 bulbcolour(float k) {
  if (k < 0.5) return float3(1.0, 0.13, 0.08);
  if (k < 1.5) return float3(0.10, 1.0, 0.22);
  if (k < 2.5) return float3(0.16, 0.42, 1.0);
  if (k < 3.5) return float3(1.0, 0.64, 0.06);
  return float3(1.0, 0.20, 0.72);
}
// How lit a bulb is: its number along the strings, its colour, a number of its own, and where it hangs.
float bulblight(float n, float k, float own, float2 p) {
  float on = 0.10;
  if (q22 < 0.5) on += step(frac((n + q21)/3.0), 0.2);                                          // chasing, every third
  else if (q22 < 1.5) on += exp(-pow(((0.80 - p.y)/0.72 - frac(q24*0.9)*1.3 + 0.15)*4.5, 2));   // a wave climbing
  else if (q22 < 2.5) on += step(abs(k - floor(frac(q21/5.0)*5 + 0.5)), 0.4) + 0.6*step(abs(k - floor(frac((q21 + 2)/5.0)*5 + 0.5)), 0.4);   // colour by colour
  else if (q22 < 3.5) on += smoothstep(0.1, 1.0, sin(q24*(9 + 11*own) + own*40));                // twinkling
  else if (q22 < 4.5) on += smoothstep(0.1, 0.9, sin((p.x*1.2 + p.y*1.7)*11 - q24*11));          // sweeping across
  else on += step(frac((n + q21)/2.0), 0.25);                                                   // every other one
  return saturate(on);
}
float3 room(float2 p) { return tex2D(sampler_fc_songroom, float2(p.x/1.7778, p.y)).xyz; }
float turb(float2 c) { return tex2D(sampler_noise_mq, c).x*0.66 + tex2D(sampler_noise_mq, c*2.31 + 0.37).y*0.34; }
// One depth of snow. Each column falls at its own speed, the wind sways them all, and each flake wanders in its cell.
float snow(float2 p, float cell, float fall, float size, float seed) {
  float2 q = p;
  q.x += 0.022*sin(time*0.17 + seed) + 0.009*sin(time*0.43 + p.y*11 + seed*2) + time*fall*0.12*sin(seed*2.3);
  float column = floor(q.x/cell);
  float2 h = tex2D(sampler_noise_lq, (float2(column, seed*17) + 0.5)/256.0).xy;
  q.y -= time*fall*(0.65 + 0.7*h.x) + h.y*3;
  float2 id = floor(q/cell);
  float2 n = tex2D(sampler_noise_lq, (id + float2(seed*53, seed*91) + 0.5)/256.0).xy;
  float2 at = 0.30 + 0.40*n + 0.14*float2(sin(time*(0.7 + n.x) + n.y*40), cos(time*(0.5 + n.y) + n.x*40));
  float2 d = q - (id + at)*cell;
  float r = size*(0.6 + 0.8*n.x);
  return smoothstep(r, r*0.25, length(d))*step(0.25, n.y);
}
// A tongue of flame: a soft teardrop that grows, shrinks and sways at its own pace.
float tongue(float2 p, float x, float base, float w, float h, float power, float fa, float fb, float pa, float pb) {
  float a = sin(time*fa + pa);
  float b = sin(time*fb + pb);
  float up = (base - p.y)/(h*(1 + 0.22*a + 0.14*b));
  float wide = w*clamp(1 - 0.80*saturate(up), 0.08, 1.0);
  float d = (p.x - x - 0.010*a*saturate(up))/wide;
  return power*(1 + 0.10*b)*exp(-d*d*1.7)*smoothstep(1.15, 0.15, up)*smoothstep(-0.22, 0.06, up);
}
// Fire's colour by how much heat there is: dark red at the thin edges, pale only where tongues pile up.
float3 blaze(float h) {
  float3 c = lerp(float3(0, 0, 0), float3(0.30, 0.02, 0.0), saturate(h/0.10));
  c = lerp(c, float3(0.80, 0.14, 0.0), saturate((h - 0.10)/0.16));
  c = lerp(c, float3(1.0, 0.38, 0.01), saturate((h - 0.26)/0.20));
  c = lerp(c, float3(1.0, 0.62, 0.07), saturate((h - 0.46)/0.24));
  c = lerp(c, float3(1.0, 0.82, 0.26), saturate((h - 0.70)/0.28));
  return lerp(c, float3(1.0, 0.95, 0.66), saturate((h - 0.98)/0.47));
}
"""+fire_layer("back", BACK_TONGUES, 0, 0.875, 0.35)+fire_layer("front", FRONT_TONGUES, 3, 0.908, 0.75)+r"""
// Sparks leaving the fire, swaying as they climb.
float sparks(float2 p) {
  float2 q = p;
  q.x += 0.012*sin(p.y*31 + time*1.9) + 0.006*sin(p.y*73 - time*2.7);
  float column = floor(q.x/0.026);
  float2 h = tex2D(sampler_noise_lq, (float2(column, 7) + 0.5)/256.0).xy;
  q.y += time*(0.055 + 0.105*h.x) + h.y*5;
  float2 cell = float2(0.026, 0.085);
  float2 id = floor(q/cell);
  float2 n = tex2D(sampler_noise_lq, (id + float2(31, 113) + 0.5)/256.0).xy;
  float2 d = q - (id + 0.25 + 0.5*n)*cell;
  float spark = smoothstep(0.0036, 0.0006, length(d*float2(1.0, 0.55)));
  return spark*step(0.55, n.y)*(0.55 + 0.45*sin(time*9 + n.x*40));
}
float3 candle(float2 p, float2 at, float flame, float seed) {
  float2 d = p - at;
  if (dot(d, d) > 0.012) return float3(0, 0, 0);
  float waver = 0.16*sin(time*8.3 + seed*20) + 0.11*sin(time*14.7 + seed*47);
  d.x += (waver*0.010 + 0.0012*sin(time*6 + seed))*saturate(-d.y*50);
  float tongue = smoothstep(1.0, 0.3, length(d*float2(200.0, 85.0 - waver*40)))*flame;
  float halo = exp(-length(d)*34)*(0.75 + waver*1.1);
  return float3(1.0, 0.84, 0.45)*tongue + float3(0.9, 0.48, 0.12)*halo*0.30;
}"""

XMAS_BODY = """
  float2 p = design(uv);
  float flick = 0.09*sin(time*5.1) + 0.06*sin(time*8.3 + 1.7) + 0.035*sin(time*13.7 + 0.6);
  float firebox = rbox(p, float2(0.902, 0.752), float2(0.224, 0.138), 0.075);
  float3 art = room(p);
  // The room lit by the fire.
  float glow = exp(-length((p - float2(0.902, 0.78))*float2(1.0, 1.25))*2.3);
  ret = art*(0.90 + glow*(0.02 + 0.16*flick));
  ret += float3(0.04, 0.014, 0.0)*glow*saturate(0.35 + flick);
  // Falling snow, three depths, only where the painting shows the night.
  if (p.x > 1.40 && p.y < 0.55) {
    float night = tex2D(sampler_pc_songbulbs, float2(p.x/1.7778, p.y)).x;
    if (night > 0) {
      float far_ = snow(p, 0.019, 0.016, 0.0017, 1.0)*0.55 + snow(p + 0.31, 0.027, 0.024, 0.0024, 2.0)*0.7;
      float near_ = snow(p + 0.13, 0.043, 0.040, 0.0040, 3.0)*0.85 + snow(p + 0.71, 0.071, 0.062, 0.0068, 4.0)*0.75;
      ret = lerp(ret, float3(0.88, 0.93, 1.0), saturate(far_ + near_)*night);
    }
  }
  // The fire: a dark firebox lit from below, tongues behind the charcoal, the heap, smaller ones licking up out of it.
  float hollow = smoothstep(0.012, -0.012, firebox);
  float lamp = exp(-length((p - float2(0.902, 0.845))*float2(5.0, 6.5)));
  ret *= lerp(float3(1, 1, 1), float3(0.36, 0.20, 0.16) + float3(0.55, 0.30, 0.14)*lamp*(1 + 0.3*flick), hollow);
  if (p.x > 0.65 && p.x < 1.16 && p.y > 0.60 && p.y < 0.90) {
    float inside = smoothstep(0.012, -0.006, firebox);
    // Slow eddies that bend both layers of tongues.
    float2 eddy = float2(turb(p*float2(0.16, 0.10) + float2(0, time*0.052)), turb(p*float2(0.19, 0.12) + float2(0.41, time*0.061))) - 0.5;
    float heat = backfire(p, eddy)*inside;
    // A soft body of light behind the tongues.
    float2 middle = (p - float2(0.902, 0.800))*float2(11.0, 13.0);
    ret += float3(0.34, 0.10, 0.008)*exp(-dot(middle, middle))*inside*(0.45 + 0.6*turb(p*float2(0.3, 0.2) + float2(0, time*0.06)));
    ret = ret*(1 - smoothstep(0.05, 0.75, heat)*0.75) + blaze(heat);
    float4 coal = tex2D(sampler_fc_songcoals, boxat(p, 0.732, 0.786, 0.340, 0.100))*step(0.732, p.x)*step(p.x, 1.072)*step(0.786, p.y)*step(p.y, 0.886);
    // The glowing cracks breathe, each patch at its own pace.
    float ember = saturate((coal.x - coal.z - 0.35)*2.0);
    float pulse = turb(p*float2(0.55, 0.60) + float2(time*0.010, time*0.022));
    ret = ret*(1 - coal.w) + coal.xyz*(0.66 + 0.12*flick + ember*(1.9*pulse - 0.50));
    // Heat standing over the glowing middle.
    float2 hot = (p - float2(0.902, 0.842))*float2(9.0, 24.0);
    ret += float3(0.45, 0.13, 0.01)*exp(-dot(hot, hot))*(0.30 + 0.9*pulse);
    float near_ = frontfire(p, eddy)*smoothstep(0.894, 0.874, p.y);                 // nothing below the heap
    ret = ret*(1 - smoothstep(0.10, 0.90, near_)*0.55) + blaze(near_*0.92)*0.92;
    ret += float3(1.0, 0.66, 0.22)*sparks(p)*inside*smoothstep(0.68, 0.78, p.y)*smoothstep(0.87, 0.82, p.y)*smoothstep(0.11, 0.04, abs(p.x - 0.902));
  }
  // The fire seen faintly in the polished floor: a soft, broken streak that wavers with it, weaker on the rug.
  if (p.y > 0.885 && abs(p.x - 0.902) < 0.34) {
    float across = exp(-pow((p.x - 0.902)*8.5, 2));
    float down = smoothstep(0.885, 0.915, p.y)*smoothstep(1.0, 0.925, p.y)*(1 - 0.45*smoothstep(0.945, 0.958, p.y));
    float broken = tex2D(sampler_noise_mq, float2(p.x*0.33 + 0.003*sin(p.y*330 + time*6), p.y*0.03 - time*0.012)).x;
    ret += float3(1.0, 0.47, 0.09)*across*down*(0.35 + 1.1*broken*broken)*(0.16 + 0.22*flick);
  }
  // The lights on the tree and in the garland: each a pinpoint with a white-hot middle and a small halo of its colour.
  if (p.x < 1.38) {
    float3 m = tex2D(sampler_pc_songbulbs, float2(p.x/1.7778, p.y)).xyz;
    if (m.z > 0.004) {
      float n = floor(m.y*255 + 0.5);
      float k = floor(m.x*255/50);
      float near_ = saturate(frac(m.x*255/50)*1.25);                 // 1 at the front, 0.5 deeper in
      float d = (1 - m.z)*20/(0.62 + 0.38*near_);                    // pixels of the painting from the light
      float on = saturate(bulblight(n, k, frac(sin(n*12.9898)*437.585), p) + 0.30*q23);
      float3 c = bulbcolour(k);
      float core = smoothstep(4.2, 1.8, d);
      ret = lerp(ret, c*0.28, core*(1 - on)*0.65);
      ret += c*exp(-d*d/52)*on*on*0.80*near_;
      ret = lerp(ret, lerp(c, float3(1, 1, 1), 0.70*smoothstep(2.8, 0.6, d))*(0.55 + 0.55*near_), core*on);
    }
  }
  // Candles and lanterns.
  ret += candle(p, float2(0.596, 0.313), 1.0, 0.1) + candle(p, float2(1.211, 0.309), 1.0, 0.45);
  ret += candle(p, float2(0.545, 0.326), 0.0, 0.7) + candle(p, float2(1.258, 0.326), 0.0, 0.9) + candle(p, float2(1.648, 0.855), 0.0, 0.3);
  // The cover in its frame.
  if (p.x > 0.7292 && p.x < 1.0822 && p.y > 0.0231 && p.y < 0.3449) {
    float shade = smoothstep(0.0, 0.016, min(min(p.x - 0.7292, 1.0822 - p.x), min(p.y - 0.0231, 0.3449 - p.y)));
    float2 c = boxat(p, 0.7448, 0.0231, 0.3218, 0.3218);
    float3 picture = (c.x < 0 || c.x > 1) ? tex2D(sampler_fc_songblur, c).xyz*0.55 : tex2D(sampler_fc_songcover, c).xyz;
    ret = picture*(0.90 + glow*0.20 + flick*0.05)*(0.6 + 0.4*shade);
  }
  // The plaque on the mantel, in the fire's light.
  float under = rbox(p, float2(0.906, 0.516), float2(0.322, 0.064), 0.014);
  ret *= 1 - 0.45*exp(-max(under, 0.0)*70);
  float2 at = boxat(p, 0.582, 0.442, 0.648, 0.135);
  if (inbox(at) > 0) {
    float4 brass = tex2D(sampler_fc_songplaque, at);
    float sheen = exp(-pow((at.x + at.y*0.12 - frac(time*0.045)*3 + 0.6)*9, 2));
    float lit = 0.62 + 0.20*at.y + 0.22*flick;
    ret = ret*(1 - brass.w) + brass.xyz*lit + float3(0.30, 0.20, 0.07)*sheen*brass.xyz*brass.w;
  }"""


def christmas_room(out):
    write(out, "BeeSonic - Christmas Room", PLAIN_WARP, XMAS_HELPERS, XMAS_BODY,
          ["fc_songroom", "pc_songbulbs", "fc_songcoals", "fc_songplaque", "noise_mq"], XMAS_FRAME)


# ---- Moon Jellyfish: a painted tank (tv/aqua) brought to life. No progress bar: the song is part of the water. The
# places below are measured on the paintings. ----

# What both tanks have: bubbles rising in a thin stream.
AQUA = """
float bubbles(float2 p, float x, float seed) {
  if (abs(p.x - x) > 0.035) return 0;
  float2 q = p;
  q.x += 0.006*sin(p.y*23 - time*2.1 + seed) - x;
  q.y += time*0.095;
  float id = floor(q.y/0.047);
  float2 n = tex2D(sampler_noise_lq, (float2(id, seed*29) + 0.5)/256.0).xy;
  float2 d = float2(q.x - (n.x - 0.5)*0.018, q.y - (id + 0.5)*0.047);
  float r = 0.0035 + 0.0065*n.y*n.y;
  float l = length(d);
  float rim = smoothstep(r, r*0.75, l)*(0.25 + 0.75*smoothstep(r*0.35, r*0.9, l));
  float glint = smoothstep(r*0.35, 0.0, length(d + float2(r, r)*0.35));
  return saturate(rim + glint)*step(0.25, n.x + n.y*0.5);
}"""

# Moon Jellyfish: jellyfish that pulse with the beat, the cover afloat, and the song written in the light of plankton.
JELLY_FRAME = """
vol = (bass_att + mid_att + treb_att)/3;
beat = above(bass, max(1.08, bass_att*1.12))*above(time - lastbeat, 0.28);
lastbeat = if(beat, time, lastbeat);
phase = phase + (0.55 + 0.45*min(vol, 1.8))/max(fps, 10);
q22 = phase;
q23 = max(0, 1 - (time - lastbeat)*2.5);
glow = glow + (min(vol, 1.8) - glow)*0.1;
q24 = glow;"""

JELLY_HELPERS = AQUA + """
// One jellyfish swimming gently up the screen and coming round again from below. Above all its bell pulses: opening
// flat and wide, then drawing in to a tall dome; the arms trail after it in waves.
float3 jelly(float3 under, float2 p, float x, float y, float w, float speed, float ph, float tint, float dim) {
  float h = w*JELLY_RATIO;
  float dx = p.x - x - 0.035*sin(time*0.31 + ph*3);
  if (abs(dx) > w*0.68) return under;
  float beat_ = q22*6.0 + ph;
  float draw_ = 0.5 + 0.5*sin(beat_);
  draw_ *= draw_;
  float top = h*0.85;
  float cy = frac((y + top - q22*speed)/(1.0 + h*1.05))*(1.0 + h*1.05) - top*0.15 - 0.014*draw_*w/0.3;
  float2 t = float2(dx/w, (p.y - cy)/h);
  if (t.y < -0.25 || t.y > 0.85) return under;
  float bell = smoothstep(0.20, 0.06, t.y);
  float tail = saturate(t.y - 0.14);
  // Open, it is a quarter wider and a third flatter than painted; drawn in, narrower and taller.
  t.x /= 1 + bell*(lerp(1.28, 0.80, draw_) - 1);
  t.x *= 1 + tail*0.08*sin(beat_ - 1.5);
  t.y /= 1 + bell*(lerp(0.66, 1.18, draw_) - 1);
  t.x += sin(t.y*11 - q22*5 + ph)*0.065*tail;
  float2 at = t + float2(0.5, JELLY_BELL);
  if (inbox(at) <= 0) return under;
  float3 s = max(tex2D(sampler_fc_songjelly, at).xyz - 0.025, 0);
  s *= smoothstep(0.0, 0.06, at.x)*smoothstep(1.0, 0.94, at.x)*smoothstep(1.0, 0.90, at.y);
  float lum = dot(s, float3(0.35, 0.5, 0.15));
  s = lerp(s, tone(tint)*lum*1.35, 0.40);
  s *= dim*(0.88 + 0.16*draw_ + 0.30*q23);
  return under + s*(1 - under*0.75);
}
// The plankton's specks: each in a cell, rising slowly and twinkling.
float plankton(float2 p, float cell, float rise, float size, float seed) {
  float2 q = p + float2(0.012*sin(time*0.13 + p.y*7 + seed), time*rise);
  float2 id = floor(q/cell);
  float2 n = tex2D(sampler_noise_lq, (id + float2(seed*53, seed*91) + 0.5)/256.0).xy;
  float2 d = q - (id + 0.25 + 0.5*n)*cell;
  return smoothstep(size, size*0.2, length(d))*step(0.45, n.y)*(0.55 + 0.45*sin(time*(0.8 + 2*n.x) + n.x*40));
}
// The words: x the letters, y the light around them. A long row goes round and round.
float2 glyphs(float2 p, float x, float y, float w) {
  float2 t = boxat(p, x, y, w, w*0.375);
  if (inbox(t) <= 0) return float2(0, 0);
  float upper = step(t.y, 0.6);
  float period = lerp(q20, q19, upper);
  float u = t.x*1024;
  float soft = 1;
  if (period > 0) {
    u = frac((u + lerp(q18, q17, upper))/period)*period;
    float left = lerp(1.0, smoothstep(0.0, 0.045, t.x), step(0.5, lerp(q18, q17, upper)));
    soft = left*smoothstep(1.0, 0.93, t.x);
  }
  float2 d = float2(7.0/4096.0, 0.018);
  float2 at = float2(u/4096.0, t.y);
  float3 s = tex2D(sampler_fc_songinfo, at).xyz;
  float wide = tex2D(sampler_fc_songinfo, at + d).z + tex2D(sampler_fc_songinfo, at - d).z
    + tex2D(sampler_fc_songinfo, at + float2(d.x, -d.y)).z + tex2D(sampler_fc_songinfo, at - float2(d.x, -d.y)).z;
  return float2(s.x, saturate(s.z*0.7 + wide*0.3))*soft;
}"""

JELLY_BODY = """
  float2 p = design(uv);
  ret = tex2D(sampler_fc_songdeep, float2(p.x/1.7778, p.y)).xyz;
  // Light wavering down from the surface.
  if (p.y < 0.62) {
    float shaft = tex2D(sampler_noise_mq, float2((p.x - p.y*0.25)*0.6 + time*0.007, time*0.010)).x;
    ret += float3(0.05, 0.14, 0.22)*saturate(shaft - 0.42)*(1 - p.y*1.6);
  }
  ret += float3(0.45, 0.75, 1.0)*plankton(p, 0.085, 0.018, 0.0030, 1.0)*0.45;
  ret = jelly(ret, p, 0.30, 0.09, 0.15, 0.040, 1.7, 0.45, 0.50);
  ret = jelly(ret, p, 1.36, 0.80, 0.14, 0.050, 4.4, 0.80, 0.45);
  ret = jelly(ret, p, 1.71, 0.55, 0.11, 0.035, 2.9, 0.20, 0.55);
  ret = jelly(ret, p, 1.57, 0.20, 0.32, 0.072, 0.0, 0.10, 1.0);
  ret = jelly(ret, p, 0.73, 0.78, 0.26, 0.090, 3.1, 0.30, 1.0);
  // The cover, afloat, with a soft light round it.
  float2 centre = float2(0.375 + 0.004*sin(time*0.23), 0.47 + 0.010*sin(time*0.41));
  float edge = rbox(p, centre, float2(0.262, 0.262), 0.012);
  float3 warm = lerp(second(), float3(1.0, 0.82, 0.55), 0.5);
  ret += warm*exp(-max(edge, 0.0)*38)*step(0.0, edge)*(0.28 + 0.12*q23);
  if (edge < 0.002) ret = lerp(ret, tex2D(sampler_fc_songcover, boxat(p, centre.x - 0.262, centre.y - 0.262, 0.524, 0.524)).xyz, smoothstep(0.002, -0.001, edge));
  ret = lerp(ret, warm, smoothstep(0.0022, 0.0006, abs(edge))*0.6);
  // The song: letters of living light that sway with the water.
  float2 sway_ = float2(0.0017*sin(p.y*43 + time*1.5), 0.0030*sin(p.x*19 - time*1.2));
  float2 g = glyphs(p + sway_, 0.70, 0.27, 1.03);
  float3 sea = lerp(first(), float3(0.45, 0.80, 1.0), 0.45);
  ret *= 1 - 0.30*g.y;
  ret += sea*g.y*g.y*(0.55 + 0.25*q24 + 0.35*q23);
  // Specks of light gathered round the letters.
  if (g.y > 0.03) ret += lerp(sea, float3(1, 1, 1), 0.6)*plankton(p, 0.014, 0.005, 0.0030, 5.0)*g.y*1.4;
  float drift = tex2D(sampler_noise_mq, p*float2(0.9, 1.4) + float2(time*0.03, -time*0.02)).x;
  float3 ink = lerp(float3(0.86, 0.95, 1.0), float3(1.0, 0.92, 0.76), saturate(drift*2 - 0.5));
  ret = lerp(ret, ink, g.x);
  float air = bubbles(p, 0.052, 1.0) + bubbles(p, 1.14, 2.0)*step(0.70, p.y);
  ret = lerp(ret, float3(0.65, 0.85, 1.0), saturate(air)*0.45);"""


def sized(text, sizes):
    for name, value in sizes.items():
        text = text.replace(name, f"{value:.4f}")
    return text


def jellyfish(out):
    # The sprites' height over their width (tv/aqua), and where the bell's middle is in the jellyfish's.
    sizes = {name: value for name, value in AQUA_SIZES.items()}
    write(out, "BeeSonic - Moon Jellyfish", PLAIN_WARP, sized(JELLY_HELPERS, sizes), sized(JELLY_BODY, sizes),
          ["fc_songdeep", "fc_songjelly", "noise_mq"], JELLY_FRAME)


AQUA_SIZES = {
    "JELLY_RATIO": 1.74, "JELLY_BELL": 0.18,
}


if __name__ == "__main__":
    out = sys.argv[1]
    os.makedirs(out, exist_ok=True)
    neon_scope(out)
    glass_bars(out)
    cover_tunnel(out)
    night_deck(out)
    christmas_room(out)
    jellyfish(out)
