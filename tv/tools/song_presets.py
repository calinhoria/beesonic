#!/usr/bin/env python3
# Writes the lyric video pack: python3 tools/song_presets.py app/src/main/assets/milkdrop-song
# Then check the shaders with tools/presetlint.sh.
#
# What the presets get from the app (see viz/Song.kt): the images songcover, songblur, songpalette, songtitle,
# songlyric and songlyricold, and the values song1..song16. Per-frame code hands the values to the shaders
# in q variables.
#
# The preset: the cover, blurred and alive (a glow from below in its colours,
# a brief smear now and then, a moment in focus now and then), a wave in its colours along the bottom, the title when
# nothing is sung, and the line being sung, the one before fading out first. One preset: the song's own number
# (song10) picks what each song gets on top (light leaks, bokeh, lines that pop up) and the pace of its wave,
# colours, focus and smears, so songs differ and the same song always looks the same.
import os
import random
import sys

HEAD = """MILKDROP_PRESET_VERSION=201
PSVERSION=2
PSVERSION_WARP=2
PSVERSION_COMP=2
[preset00]
fRating=3.0
fGammaAdj=1.0
fDecay=1.0
fVideoEchoAlpha=0.0
nWaveMode=0
fWaveAlpha=0.0
fWaveScale=0.1
bTexWrap=0
zoom=1.0
rot=0.0
warp=0.0
ob_size=0.0
ib_size=0.0
mv_a=0.0
"""

# The song values the shaders read. gap rises slowly while no line shows and drops fast when one does: the title shows
# in the breaks.
FRAME = """q1 = song14;
q3 = song4; q4 = song5; q5 = song6;
q6 = song12;
q9 = song10;
q11 = song7; q12 = song8; q13 = song9;
q14 = song13;
q15 = song11;
q16 = song16;
tgt = below(song11 + song16, 0.05);
gap = gap + (tgt - gap)*if(tgt, 0.025, 0.25);
q17 = gap;
pick = song10*3.17; q18 = above(pick - int(pick), 0.5);
pick = song10*7.31; q19 = above(pick - int(pick), 0.55);
pick = song10*11.7; q20 = above(pick - int(pick), 0.5);
pick = song10*5.3; q21 = 0.7 + 0.6*(pick - int(pick));
pick = song10*13.1; q22 = 0.01 + 0.03*(pick - int(pick));
pick = song10*17.9; q23 = 0.8 + 0.5*(pick - int(pick));"""

LIB = """float inbox(float2 p) { return step(0,p.x)*step(p.x,1)*step(0,p.y)*step(p.y,1); }
float2 place(float2 p, float2 c, float w, float ratio) { float ar = texsize.x*texsize.w; return float2((p.x - c.x)/w + 0.5, (p.y - c.y)/(w*ar/ratio) + 0.5); }
float3 accent() { float3 a = float3(q3,q4,q5); return a/max(max(a.x,a.y),max(a.z,0.2))*0.9 + 0.1; }"""


def shader(prefix, samplers, helpers, body):
    lines = [f"sampler sampler_{s};" for s in samplers] + LIB.split("\n") + helpers.strip("\n").split("\n") \
        + ["shader_body", "{"] + body.strip("\n").split("\n") + ["}"]
    return "\n".join(f"{prefix}_{i}=`{line}" for i, line in enumerate(lines, 1))


def frame(code=""):
    lines = (FRAME + ("\n" + code.strip("\n") if code.strip() else "")).split("\n")
    return "\n".join(f"per_frame_{i}={line}" for i, line in enumerate(lines, 1))


# The background, kept from frame to frame. Most of the time it is pulled hard to the cover, so it stays clean; for a
# couple of seconds every quarter of a minute or so a slow flow smears it, and every half minute the cover comes into
# focus for a few seconds. Colours are pushed a little; a dark cover is lifted and a light one calmed (its lightness
# comes in the palette's alpha). What is not in use is not read.
WARP = shader("warp", ["fc_songcover", "fc_songblur", "fc_songsoft", "fc_songpalette", "noise_lq"], """
float3 backdrop(float2 p, float focus) {
  float ar = texsize.x*texsize.w;
  // A slow camera on the cover: in and out over about half a minute, drifting, turning a degree or so.
  float z = 0.78 + 0.05*sin(time*0.23*q23 + q9*6.28);
  float turn = 0.025*sin(time*0.17 + q9*3);
  float2 d = (p - 0.5)*float2(1, 1/ar)*z;
  d = float2(d.x*cos(turn) - d.y*sin(turn), d.x*sin(turn) + d.y*cos(turn));
  float2 c = 0.5 + d + 0.035*float2(sin(time*0.19 + q9*3), cos(time*0.15 + q9*5));
  float m = 0.5 + 0.5*sin(time*0.157 + q9*6.28);
  float3 b = lerp(tex2D(sampler_fc_songblur, c).xyz, tex2D(sampler_fc_songsoft, c).xyz, m*0.8);
  if (focus > 0.002) { b = lerp(b, tex2D(sampler_fc_songcover, c).xyz, focus); }
  float l = dot(b, float3(0.3, 0.59, 0.11));
  b = saturate(lerp(float3(l, l, l), b, 1.3));
  float light = tex2D(sampler_fc_songpalette, float2(0.5, 0.5)).w;
  b *= clamp(0.42/max(light, 0.05), 0.75, 2.4);
  return b/(1 + b*0.35);
}""", """
  float focus = pow(saturate(sin(time*0.2094*q23 + q9*4)), 8);
  float burst = pow(saturate(sin(time*0.37*q23 + q9*2.3)), 10);
  float3 bd = backdrop(uv, focus);
  if (burst > 0.002) {
    float2 n1 = tex2D(sampler_noise_lq, uv*0.05 + float2(time*0.0021, time*0.0013)).xy - 0.5;
    float2 n2 = tex2D(sampler_noise_lq, uv*0.11 - float2(time*0.0017, -time*0.0023)).xy - 0.5;
    float2 flow = (n1*0.012 + n2*0.005)*burst*(1 + 0.8*saturate(bass_att - 1));
    ret = lerp(tex2D(sampler_main, uv + flow).xyz, bd, lerp(0.3, 0.04, burst));
  } else {
    ret = bd;
  }""")

COMP_SAMPLERS = ["fw_songpalette", "fc_songlyric", "fc_songlyricold", "fc_songtitle"]

COMP_HELPERS = """
float wave(float x, float shift) {
  float amp = 0.016 + 0.03*saturate(bass_att*0.5);
  x *= q21;
  return amp*(0.6*sin(x*7 + time*1.3 + shift) + 0.3*saturate(mid_att*0.7)*sin(x*13 - time*0.9 + shift*2)
    + 0.15*saturate(treb_att*0.7)*sin(x*23 + time*2.1 - shift));
}
float3 palette(float x) { return tex2D(sampler_fw_songpalette, float2(x, 0.5)).xyz; }"""

BASE_START = """
  float ar = texsize.x*texsize.w;
  ret = tex2D(sampler_main, uv).xyz;
  ret *= 1 - 0.3*smoothstep(0.45, 1.2, length((uv - 0.5)*float2(ar, 1)));
  float3 col = palette(uv.x*0.35 + time*q22);
  if (uv.y > 0.45) { ret += col*(0.08 + 0.16*saturate(bass_att*0.6))*exp(-(1 - uv.y)*5); }"""

# The wave, and the words: the title in the breaks, the line before fading out as the line now fades in.
BASE_WAVE = """
  if (uv.y > 0.76) {
    float d1 = abs(uv.y - 0.86 - wave(uv.x, 0));
    float d2 = abs(uv.y - 0.875 - 0.7*wave(uv.x + 0.3, 1.7));
    ret += col*(smoothstep(0.0035, 0, d1)*0.9 + 0.22*exp(-d1*70));
    ret += col*(smoothstep(0.003, 0, d2)*0.35 + 0.08*exp(-d2*70));
  }"""

TITLE = """
  float2 tp = place(uv, float2(0.5, 0.46), 0.6, 4);
  if (q17 > 0.6 && inbox(tp) > 0) {
    float3 tt = tex2D(sampler_fc_songtitle, tp).xyz;
    float ti = smoothstep(0.6, 1, q17);
    ret *= 1 - 0.5*saturate(tt.z + tt.x)*ti*ti;
    ret = lerp(ret, float3(1, 1, 1), tt.x*ti);
  }"""

OLD_LINE = """
  float2 lo = place(uv, float2(0.5, 0.46), 0.64, 2.6667);
  if (q16 > 0.002 && inbox(lo) > 0) {
    float3 to = tex2D(sampler_fc_songlyricold, lo).xyz;
    ret *= 1 - 0.55*saturate(to.z + to.x)*q16*q16;
    ret = lerp(ret, float3(1, 1, 1), to.x*q16);
  }"""

NOW_LINE = """
  float2 lc = place(uv, float2(0.5, 0.46), 0.64, 2.6667);
  if (q15 > 0.002 && inbox(lc) > 0) {
    float3 tc = tex2D(sampler_fc_songlyric, lc).xyz;
    ret *= 1 - 0.55*saturate(tc.z + tc.x)*q15*q15;
    ret = lerp(ret, float3(1, 1, 1), tc.x*q15);
  }"""

# Line pop: the new line grows out of nothing from its middle, with a little overshoot, in the cover's colour, over the
# same quarter second the plain line takes to fade in. Lines are timed; words are not, so it is the line that pops.
NOW_LINE_POP = """
  float g = q15 - 1;
  float grow = 1 + 2.7*g*g*g + 1.7*g*g;
  float2 lc = 0.5 + (place(uv, float2(0.5, 0.46), 0.64, 2.6667) - 0.5)/max(grow, 0.05);
  if (q15 > 0.002 && inbox(lc) > 0) {
    float3 tc = tex2D(sampler_fc_songlyric, lc).xyz;
    float a = saturate(q15*2);
    ret *= 1 - 0.55*saturate(tc.z + tc.x)*a*a;
    ret = lerp(ret, saturate(accent()*1.25 + 0.1), tc.x*a);
  }"""

# Light leaks: two warm patches of light drifting slowly across, in the cover's colours.
LEAKS = """
  float2 a1 = float2(0.2 + 0.25*sin(time*0.05 + q9*5), 0.25 + 0.2*cos(time*0.043));
  float2 a2 = float2(0.82 + 0.15*cos(time*0.037 + q9*3), 0.65 + 0.2*sin(time*0.061));
  float3 warm = float3(1.0, 0.55, 0.25);
  float l1 = exp(-length((uv - a1)*float2(ar, 1))*2.4)*(0.55 + 0.45*sin(time*0.11 + 1));
  float l2 = exp(-length((uv - a2)*float2(ar, 1))*2.8)*(0.55 + 0.45*sin(time*0.07 + q9*6));
  ret += lerp(warm, palette(time*0.01), 0.4)*l1*0.5 + lerp(warm, palette(0.5 + time*0.01), 0.6)*l2*0.4;"""

def bokeh(count=6, seed=7):
    # Soft out-of-focus lights in the cover's colours, drifting up behind the words. Two colours read once for all of
    # them, and a pixel works only on the lights near it: this GPU is small.
    rnd = random.Random(seed)
    out = ["  float3 bka = palette(time*0.01);", "  float3 bkb = palette(0.5 + time*0.01);", "  float bkp = 0.6 + 0.4*saturate(bass_att*0.5);"]
    for i in range(count):
        x, y = rnd.random(), rnd.random()
        speed = rnd.uniform(0.006, 0.016)
        r = rnd.uniform(0.04, 0.09)
        sway, phase = rnd.uniform(0.1, 0.3), rnd.uniform(0, 6.28)
        alpha, hue = rnd.uniform(0.12, 0.28), rnd.random()
        colour = "bka" if hue < 0.5 else "bkb"
        out.append(f"""  float2 b{i} = float2(frac({x:.3f} + 0.02*sin(time*{sway:.3f} + {phase:.2f})), frac({y:.3f} - time*{speed:.4f}));
  float e{i} = length((uv - b{i})*float2(ar, 1));
  if (e{i} < {r * 1.6:.3f}) {{ ret += {colour}*(smoothstep({r:.3f}, {r - 0.012:.3f}, e{i})*0.7 + 0.3*saturate(1 - e{i}/{r * 1.6:.3f}))*{alpha:.3f}*bkp*smoothstep(0, 0.15, b{i}.y)*smoothstep(1, 0.8, b{i}.y); }}""")
    return "\n" + "\n".join(out)


def preset(out, name):
    def when(flag, code):
        return f"\n  if ({flag} > 0.5) {{" + code + "\n  }"
    line = f"\n  if (q20 > 0.5) {{" + NOW_LINE_POP + "\n  } else {" + NOW_LINE + "\n  }"
    comp = shader("comp", COMP_SAMPLERS, COMP_HELPERS,
                  BASE_START + when("q18", LEAKS) + when("q19", bokeh()) + BASE_WAVE + TITLE + OLD_LINE + line)
    with open(os.path.join(out, name + ".milk"), "w") as f:
        f.write(HEAD + frame() + "\n" + WARP + "\n" + comp + "\n")


# The story preset: a journey through illustrated scenes (Story.kt directs it, tools/story_pack.py makes the scenes).
# Each scene is four silhouette layers (far, mid, near, front in R, G, B, A of storya or storyb), laid over a sky at their
# depths in flat tones of the cover's colours (song4..song9 carry them for this preset); the line being sung goes between the near and the front
# layer (in front of it when huge), its letters coming in one by one: where the camera scrolls, each line stays where it
# was written and the next is written after it. No feedback: every frame is drawn fresh.
STORY_FRAME = """q1 = song17; q2 = song18; q3 = song19;
q6 = song22; q7 = song23; q8 = song24; q9 = song25; q10 = song26; q11 = song27;
q15 = song28; q16 = song29;
q12 = song30; q13 = song31; q14 = song32; q18 = song33; q19 = song34; q22 = song35;
lk = song20;
skyn = lk - 4*int(lk/4); lk = int(lk/4);
moonn = lk - 2*int(lk/2); lk = int(lk/2);
rainn = lk - 2*int(lk/2); lk = int(lk/2);
tonen = lk - 2*int(lk/2); lk = int(lk/2);
glown = lk - 2*int(lk/2); lk = int(lk/2);
kn = lk - 2*int(lk/2); lk = int(lk/2);
fogn = (lk - 4*int(lk/4))/3; tilen = int(lk/4);
lk = song21;
skyo = lk - 4*int(lk/4); lk = int(lk/8);
lk = int(lk/2);
toneo = lk - 2*int(lk/2); lk = int(lk/2);
glowo = lk - 2*int(lk/2); lk = int(lk/2);
ko = lk - 2*int(lk/2); lk = int(lk/2); tileo = int(lk/4);
q4 = if(tonen, song7, song4); q5 = if(tonen, song8, song5); q21 = if(tonen, song9, song6);
q23 = if(toneo, song7, song4); q24 = if(toneo, song8, song5); q25 = if(toneo, song9, song6);
q17 = skyn; q26 = skyo; q27 = kn + 2*tilen; q28 = ko + 2*tileo; q29 = glown; q30 = glowo; q31 = moonn; q32 = fogn*0.99 + 2*rainn;
tgt = below(song13, 0.5)*below(song12, 30)*below(song16, 0.05);
gap = gap + (tgt - gap)*if(tgt, 0.03, 0.25);
q20 = gap;"""

DEPTHS = [0.15, 0.4, 0.8, 1.6]
CHANNELS = "xyzw"

STORY_LIB = """float inbox(float2 p) { return step(0,p.x)*step(p.x,1)*step(0,p.y)*step(p.y,1); }
float2 place(float2 p, float2 c, float w, float ratio) { float ar = texsize.x*texsize.w; return float2((p.x - c.x)/w + 0.5, (p.y - c.y)/(w*ar/ratio) + 0.5); }
float2 scenept(float2 at) { float ar = texsize.x*texsize.w; return float2(at.x, 0.5 + (at.y - 0.5)*1.5/ar); }
float2 wrap(float2 p, float tile) { return float2(1 - abs(2*frac(p.x*0.5) - 1), tile > 0.5 ? 1 - abs(2*frac(p.y*0.5) - 1) : saturate(p.y)); }
float2 fold(float2 at, float d) {
  float ar = texsize.x*texsize.w;
  float2 v = (at - 0.5)*float2(ar, 1);
  float r = length(v);
  float seg = 0.7854;
  float a = atan2(v.y, v.x) + time*(0.03 + 0.02*d);
  a = abs(a - seg*floor(a/seg) - seg*0.5);
  return float2(r*(0.5 + 0.22*d) + 0.02, 0.5 + a*(1.1 + 0.25*d));
}"""


def story_masks(slot):
    # The four layers of one scene at the camera: zoom (more for nearer layers), pan (more for nearer layers), and per
    # layer an extra zoom (zx, for flying through) and shift (sx, sy, for panning to the next scene). Through the
    # kaleidoscope, each layer folded round the middle.
    plain, folded = [], []
    for i, d in enumerate(DEPTHS):
        c = CHANNELS[i]
        plain.append(f"    m.{c} = tex2D(sampler_fw_story{slot}, wrap(0.5 + (sp - 0.5)/(1 + zoom*{d} + zx.{c}) + float2(px, py)*{d} + float2(sx.{c}, sy.{c}), tile)).{c};")
        folded.append(f"    m.{c} = tex2D(sampler_fw_story{slot}, fold(at, {d})).{c};")
    return (f"float4 masks{slot}(float2 at, float zoom, float px, float py, float4 zx, float4 sx, float4 sy, float kal) {{\n"
            "  float4 m;\n  if (kal > 0.5 && kal < 1.5) {\n" + "\n".join(folded) + "\n  } else {\n    float2 sp = scenept(at);\n    float tile = step(1.5, kal);\n"
            + "\n".join(plain) + "\n  }\n  return m;\n}")


STORY_HELPERS = STORY_LIB + "\n" + story_masks("a") + "\n" + story_masks("b") + """
float3 skyof(float sky, float3 base, float2 at) {
  float3 c = base*0.8;
  if (sky > 1.5) { c = lerp(base*0.22, base*0.62, saturate(at.y*1.3)); }
  else if (sky > 0.5) { c = lerp(base*0.55, base*1.4, saturate(at.y*1.25 - 0.05)); }
  return c;
}"""

# Layer tones, far to front, as shares of the scene's colour (night: darker still).
STORY_BODY = """
  float ar = texsize.x*texsize.w;
  float3 cream = float3(0.94, 0.91, 0.82);
  float3 bn = float3(q4, q5, q21);
  float3 bo = float3(q23, q24, q25);
  float kind = floor(q2);
  float t = saturate((q2 - kind)/0.999);
  // Where the camera has scrolled: down in a scene that repeats up and down, else to the right.
  float2 scr = q27 > 1.5 ? float2(0, q3) : float2(q3, 0);
  float e = t*t*(3 - 2*t);
  float moving = step(0.5, kind);
  float dn = q17 > 1.5 ? 0.6 : 1.0;
  float dk = q26 > 1.5 ? 0.6 : 1.0;
  float4 zero = 0;
  float4 an = 1;
  float4 ao = 0;
  float4 zxo = 0;
  float4 sxo = 0; float4 syo = 0; float4 sxn = 0; float4 syn = 0;
  float zn = 0;
  float wsky = 1;
  float4 mn; float4 mo = 0;
  if (moving > 0.5) {
    if (kind < 1.5) {
      // Dolly: the scene before flies past, its front first, and the new one is behind it.
      zxo = e*e*float4(0.6, 1.5, 3.5, 7.0);
      ao = 1 - float4(smoothstep(0.1, 0.55, t), smoothstep(0.2, 0.65, t), smoothstep(0.35, 0.8, t), smoothstep(0.5, 0.95, t));
      zn = -0.1*(1 - e);
      wsky = smoothstep(0.1, 0.55, t);
    } else if (kind < 4.5) {
      // Pan: one world, the new scene below (or to the right of) the old; far layers come a little later than near ones.
      float4 b = 1 - pow(float4(e, e, e, e), float4(1.35, 1.2, 1.05, 0.9));
      float pos = kind < 2.5 ? uv.y : (kind < 3.5 ? 1 - uv.y : uv.x);
      ao = step(pos, b);
      an = 1 - ao;
      float wsk = 1 - pow(e, 1.5);
      wsky = smoothstep(wsk - 0.15, wsk + 0.15, pos);
      if (kind < 2.5) { syo = 0.844*(1 - b); syn = -0.844*b; }
      else if (kind < 3.5) { syo = -0.844*(1 - b); syn = 0.844*b; }
      else { sxo = 1 - b; sxn = -b; }
    } else if (kind < 5.5) {
      // Kaleidoscope: it opens from the middle.
      float r = length((uv - 0.5)*float2(ar, 1));
      float k = smoothstep(e*1.25, e*1.25 - 0.1, r);
      an = k; ao = 1 - k; wsky = k;
    } else {
      // Cut, through the darkest tone.
      an = step(0.5, t); ao = 1 - an; wsky = an.x;
    }
    if (q1 < 0.5) { mn = masksa(uv, q6 + zn, q7, q8, zero, sxn, syn, q27); mo = masksb(uv, q9, q10, q11, zxo, sxo, syo, q28); }
    else { mn = masksb(uv, q6 + zn, q7, q8, zero, sxn, syn, q27); mo = masksa(uv, q9, q10, q11, zxo, sxo, syo, q28); }
    mn *= an; mo *= ao;
  } else {
    if (q1 < 0.5) { mn = masksa(uv, q6, q7, q8, zero, zero, zero, q27); }
    else { mn = masksb(uv, q6, q7, q8, zero, zero, zero, q27); }
  }
  // Sky and moon (the new scene's), far and middle layers, haze.
  float3 col = skyof(q17, bn, uv);
  if (moving > 0.5) { col = lerp(skyof(q26, bo, uv), col, wsky); }
  if (q31 > 0.5) {
    float2 v = (uv - float2(0.72 - q7*0.1, 0.3 - q8*0.1))*float2(ar, 1);
    float d = length(v);
    float mw = moving > 0.5 ? wsky : 1.0;
    col += cream*0.35*mw*saturate(1 - (d - 0.12)*4)*saturate(1 - (d - 0.12)*4);
    col = lerp(col, cream, smoothstep(0.124, 0.118, d)*mw);
  }
  col = lerp(col, bn*0.92*dn, mn.x);
  col = lerp(col, bn*0.66*dn, mn.y);
  if (moving > 0.5) { col = lerp(col, bo*0.92*dk, mo.x); col = lerp(col, bo*0.66*dk, mo.y); }
  float fog = frac(q32*0.5)*2;
  if (fog > 0.01) { float f = saturate(1 - abs(uv.y - 0.7)*6); col = lerp(col, bn*1.3, fog*0.5*f*f*(3 - 2*f)); }
  // Near layer, or lit windows: dimmed behind the lines on the screen, so cream letters do not sit on cream lights.
  float3 litn = cream*0.95;
  float3 lito = cream*0.95;
  if (q29 + q30 > 0.5) {
    float behind = 0;
    {
      float bx = floor(q12/4096);
      float bw = floor(q13/4096);
      if (q13 - bw*4096 > 99.5) {
        float2 bp = place(uv, float2(bx/400 - 2, (q12 - bx*4096)/400 - 2) - scr, bw/1000, 2.6667);
        float2 edge = min(bp, 1 - bp)*float2(1, 0.375);
        behind = max(behind, smoothstep(-0.06, 0.04, min(edge.x, edge.y)));
      }
    }
    {
      float bx = floor(q14/4096);
      float bw = floor(q18/4096);
      if (q18 - bw*4096 > 99.5) {
        float2 bp = place(uv, float2(bx/400 - 2, (q14 - bx*4096)/400 - 2) - scr, bw/1000, 2.6667);
        float2 edge = min(bp, 1 - bp)*float2(1, 0.375);
        behind = max(behind, smoothstep(-0.06, 0.04, min(edge.x, edge.y)));
      }
    }
    {
      float bx = floor(q19/4096);
      float bw = floor(q22/4096);
      if (q22 - bw*4096 > 99.5) {
        float2 bp = place(uv, float2(bx/400 - 2, (q19 - bx*4096)/400 - 2) - scr, bw/1000, 2.6667);
        float2 edge = min(bp, 1 - bp)*float2(1, 0.375);
        behind = max(behind, smoothstep(-0.06, 0.04, min(edge.x, edge.y)));
      }
    }
    litn = lerp(litn, bn*0.55*dn, behind*0.8);
    lito = lerp(lito, bo*0.55*dk, behind*0.8);
  }
  col = lerp(col, q29 > 0.5 ? litn : bn*0.42*dn, mn.z);
  if (moving > 0.5) { col = lerp(col, q30 > 0.5 ? lito : bo*0.42*dk, mo.z); }
  // An actor crossing: a wolf running along the ground, birds across the sky.
  if (q16 >= 0) {
    float two = step(640, q15);
    float code = q15 - 640*two;
    float fly = step(16, code - 32*floor(code/32));
    float cell = code - 16*floor(code/16) + two*step(0.5, frac(time*3.5));
    float h = max(floor(code/32), 1)/20;
    float w = h/ar;
    float x = lerp(-0.3, 1.3, q16);
    float y = fly > 0.5 ? 0.18 + 0.06*sin(q16*7) : 0.9;
    float2 ap = float2((uv.x - x)/w + 0.5, (uv.y - y)/h + 0.83);
    if (inbox(ap) > 0) {
      float c4 = cell - 4*floor(cell/4);
      float2 at = float2(c4 - 2*floor(c4/2), floor(c4/2))*0.5 + ap*0.5;
      float4 am = tex2D(sampler_fc_storyactors, at);
      float ch = floor(cell/4);
      float a = ch < 0.5 ? am.x : (ch < 1.5 ? am.y : (ch < 2.5 ? am.z : am.w));
      col = lerp(col, bn*(fly > 0.5 ? 0.42 : 0.13)*dn, a);
    }
  }
  // Huge words (one line alone, across the screen) go behind the front layer, the rest in front of it.
  float huge = step(3686000, max(q13, max(q18, q22)));
  if (huge < 0.5) {
    col = lerp(col, bn*0.13*dn, mn.w);
    if (moving > 0.5) { col = lerp(col, bo*0.13*dk, mo.w); }
  }
  // The title before the first words.
  if (q20 > 0.02) {
    float2 tp = place(uv, float2(0.5, 0.47), 0.72, 4);
    if (inbox(tp) > 0) { col = lerp(col, cream, tex2D(sampler_fc_songtitle, tp).x*smoothstep(0.02, 0.6, q20)); }
  }
  // The lines on the screen, each where the director put it, its letters coming in one by one.
  {
    float wx = floor(q12/4096);
    float ww = floor(q13/4096);
    float aa = q13 - ww*4096;
    float age = aa/100 - 1;
    float left = aa > 4000.5 ? 1 - (aa - 4001)/94 : 1.0;
    if (age >= 0) {
      float2 lp = place(uv, float2(wx/400 - 2, (q12 - wx*4096)/400 - 2) - scr, ww/1000, 2.6667);
      if (inbox(lp) > 0) {
        float3 tx = tex2D(sampler_fc_storyline0, lp).xyz;
        float r = saturate(age/0.6)*1.12;
        col *= 1 - 0.3*tx.z*saturate(r*3)*left;
        col = lerp(col, cream, saturate((r - tx.y/max(tx.x, 0.02))*20)*tx.x*left);
      }
    }
  }
  {
    float wx = floor(q14/4096);
    float ww = floor(q18/4096);
    float aa = q18 - ww*4096;
    float age = aa/100 - 1;
    float left = aa > 4000.5 ? 1 - (aa - 4001)/94 : 1.0;
    if (age >= 0) {
      float2 lp = place(uv, float2(wx/400 - 2, (q14 - wx*4096)/400 - 2) - scr, ww/1000, 2.6667);
      if (inbox(lp) > 0) {
        float3 tx = tex2D(sampler_fc_storyline1, lp).xyz;
        float r = saturate(age/0.6)*1.12;
        col *= 1 - 0.3*tx.z*saturate(r*3)*left;
        col = lerp(col, cream, saturate((r - tx.y/max(tx.x, 0.02))*20)*tx.x*left);
      }
    }
  }
  {
    float wx = floor(q19/4096);
    float ww = floor(q22/4096);
    float aa = q22 - ww*4096;
    float age = aa/100 - 1;
    float left = aa > 4000.5 ? 1 - (aa - 4001)/94 : 1.0;
    if (age >= 0) {
      float2 lp = place(uv, float2(wx/400 - 2, (q19 - wx*4096)/400 - 2) - scr, ww/1000, 2.6667);
      if (inbox(lp) > 0) {
        float3 tx = tex2D(sampler_fc_storyline2, lp).xyz;
        float r = saturate(age/0.6)*1.12;
        col *= 1 - 0.3*tx.z*saturate(r*3)*left;
        col = lerp(col, cream, saturate((r - tx.y/max(tx.x, 0.02))*20)*tx.x*left);
      }
    }
  }
  if (huge > 0.5) {
    col = lerp(col, bn*0.13*dn, mn.w);
    if (moving > 0.5) { col = lerp(col, bo*0.13*dk, mo.w); }
  }
  // Rain.
  if (q32 > 1.5) {
    float2 rp = float2((uv.x + uv.y*0.2)*110, uv.y*0.9 - time*1.6);
    float lane = floor(rp.x);
    float rnd = frac(lane*0.6180339 + floor(lane/7)*0.31);
    float fx = frac(rp.x);
    float drop = step(0.55, rnd)*step(abs(fx - 0.5), 0.07)*step(frac(rp.y + rnd*9), 0.14);
    col = lerp(col, cream*0.8, drop*0.2);
  }
  if (kind > 5.5) { float dip = 1 - abs(t*2 - 1); col *= 1 - 0.9*dip*dip; }
  ret = col;"""

STORY_WARP = """warp_1=`shader_body
warp_2=`{
warp_3=`ret = 0;
warp_4=`}"""


def story(out, name):
    lines = STORY_FRAME.split("\n")
    frame_code = "\n".join(f"per_frame_{i}={line}" for i, line in enumerate(lines, 1))
    comp = shader_with(STORY_HELPERS, "comp", ["fw_storya", "fw_storyb", "fc_storyactors", "fc_storyline0",
                                               "fc_storyline1", "fc_storyline2", "fc_songtitle"], STORY_BODY)
    with open(os.path.join(out, name + ".milk"), "w") as f:
        f.write(HEAD + frame_code + "\n" + STORY_WARP + "\n" + comp + "\n")


# The painted preset (Painted.kt directs it, PaintedCards.kt draws its cards, tools/paint_pack.py makes its pictures):
# paint on paper in the cover's two colours (song4..9), dark ink and white. Each line of the song is a card of
# brush strokes with a picture that may move; a new one is wiped on over the one before. No feedback.
PAINT_FRAME = """q1 = song17; q2 = song18; q3 = song19;
q4 = song20; q5 = song21; q6 = song22; q7 = song23; q8 = song24;
q9 = song25; q10 = song26; q11 = song27; q12 = song28; q13 = song29;
q14 = song4; q15 = song5; q16 = song6;
q17 = song7; q18 = song8; q19 = song9;"""


def paint_layers(slot, mover, age):
    # One card: the picture that moves (behind the card or in front), the strokes painting on, then the letters.
    x, y, w, turn, behind = mover
    return f"""    float2 md = (uv - float2({x}, {y}))*float2(1, texsize.y*texsize.z);
    float2 mp = float2(md.x*cos({turn}) + md.y*sin({turn}), md.y*cos({turn}) - md.x*sin({turn}))/max({w}, 0.001) + 0.5;
    float2 mm = 0;
    if ({w} > 0.001 && inbox(mp) > 0) {{ mm = tex2D(sampler_fc_paintmove{slot}, mp).xy; }}
    if ({behind} > 0.5) {{ col = lerp(col, ink, mm.x); col = lerp(col, white, mm.y); }}
    float3 card = tex2D(sampler_fc_paintcard{slot}, uv).xyz;
    float on = saturate(({age}*1.6 - card.z)*14 + 0.5);
    col = lerp(col, ink, card.x*on); col = lerp(col, white, card.y*on);
    if ({behind} < 0.5) {{ col = lerp(col, ink, mm.x); col = lerp(col, white, mm.y); }}
    float3 tx = tex2D(sampler_fc_paintline{slot}, uv).xyz;
    float r = saturate(({age} - 0.2)/0.6)*1.12;
    col = lerp(col, white, saturate((r - tx.y/max(tx.x, 0.02))*20)*tx.x);"""


CUR = ("q4", "q5", "q6", "q7", "q8")
PREV = ("q9", "q10", "q11", "q12", "q13")


def paint_body():
    def slots(mover, age, first, second):
        return f"""    if (q1 < 0.5) {{
{paint_layers(first, mover, age)}
    }} else {{
{paint_layers(second, mover, age)}
    }}"""
    return f"""  float2 paper = tex2D(sampler_fc_paintpaper, uv).xy;
  float3 primary = float3(q14, q15, q16);
  float3 secondary = float3(q17, q18, q19);
  float blend = smoothstep(0.18, 0.82, uv.x*0.65 + uv.y*0.35 + (paper.x - 0.5)*0.45);
  float3 base = lerp(primary, secondary, blend);
  float3 col = base*(0.55 + 0.9*paper.x);
  float3 ink = (0.015 + base*0.09)*(0.5 + paper.x);
  float3 white = float3(0.96, 0.95, 0.91)*(0.86 + 0.28*paper.x);
  // The wipe: a brush going across, ragged with the paper's streaks; the new card behind it, the old one ahead.
  float edge = q3*1.3 - 0.15 + (paper.y - 0.5)*0.22;
  if (uv.x < edge || q3 >= 1) {{
    if (q2 >= 0) {{
{slots(CUR, "q2", 0, 1)}
    }}
  }} else {{
    // The card before, whole, in the other slot.
{slots(PREV, "9", 1, 0)}
  }}
  if (q3 > 0.001 && q3 < 0.999) {{ col = lerp(col, ink, saturate((0.06 - abs(uv.x - edge))*60)); }}
  ret = col;"""


PAINT_SAMPLERS = ["fc_paintpaper", "fc_paintcard0", "fc_paintcard1", "fc_paintline0", "fc_paintline1",
                  "fc_paintmove0", "fc_paintmove1"]


def painted(out, name):
    frame_code = "\n".join(f"per_frame_{i}={line}" for i, line in enumerate(PAINT_FRAME.split("\n"), 1))
    lib = "float inbox(float2 p) { return step(0,p.x)*step(p.x,1)*step(0,p.y)*step(p.y,1); }"
    comp = shader_with(lib, "comp", PAINT_SAMPLERS, paint_body())
    with open(os.path.join(out, name + ".milk"), "w") as f:
        f.write(HEAD + frame_code + "\n" + STORY_WARP + "\n" + comp + "\n")


def shader_with(lib, prefix, samplers, body):
    lines = [f"sampler sampler_{s};" for s in samplers] + lib.split("\n") + ["shader_body", "{"] + body.strip("\n").split("\n") + ["}"]
    return "\n".join(f"{prefix}_{i}=`{line}" for i, line in enumerate(lines, 1))


# Liquid canvas: the cover as wet paint, dragged through its own last frame (the warp pass), so it smears and melts; a
# chorus (Liquid.kt: song17, song18; else a sustained rise in the music) brings it back toward focus, never quite clear. The words rise out of it, raised and
# see-through, with no shadow, smeared like the paint around them.
LIQUID_FRAME = """power = 0.6*bass_att + 0.4*mid_att;
avgpower = avgpower + (power - avgpower)*0.012;
hit = above(power, avgpower + 0.24)*above(time, lastlift + 12);
lastlift = if(hit, time, lastlift);
since = max(0, 1 - (time - lastlift)*0.22);
own = above(lastlift, 0)*max(0, min(1, (since - 0.06)/0.49))*max(0, min(1, (1 - since)/0.18));
q24 = if(song18, song17, own);
kick = max(min(1, max(0, bass - bass_att)), kick*0.94);
q25 = kick;
q8 = kick;
q10 = song3;"""

LIQUID_WARP = shader("warp", ["fc_songcover", "fc_songsoft", "fc_songlyric", "fc_songtitle", "fw_songpalette", "noise_lq"], """
float3 coverInk(float x) {
  float3 c = tex2D(sampler_fw_songpalette, float2(x, 0.5)).xyz;
  return lerp(float3(1, 1, 1), c/max(max(c.x, c.y), max(c.z, 0.2)), 0.8);
}
float2 currentAt(float2 p, float t) {
  float2 a = tex2D(sampler_noise_lq, p*0.049 + float2(t*0.019, -t*0.013)).xy - 0.5;
  float2 b = tex2D(sampler_noise_lq, p*0.116 + a*0.048 + float2(-t*0.024, t*0.016)).xy - 0.5;
  return a + b*0.48;
}""", """
  float ar = texsize.x*texsize.w;
  float2 p = (uv - 0.5)*float2(ar, 1);
  float t = time*0.09*q23 + q9*5;
  float2 d = p - 0.24*float2(sin(t), cos(t*1.3));
  float r = length(d);
  float2 flow = currentAt(p, t);
  float wavefront = sin(32*r - time*3.4)*q25;
  float2 swirl = float2(-d.y, d.x)/(0.18 + r*r);
  float2 bend = flow + swirl*0.32 + d*(wavefront*0.28/(0.12 + r));
  // How far the picture comes back: never all the way.
  float clearArt = 0.55*q24;
  float melt = 1 - clearArt;
  float2 source = 0.5 + p/ar;
  float2 paintUV = source + bend*melt*(0.14 + 0.055*saturate(mid_att*0.7));
  float3 pigment = tex2D(sampler_fc_songsoft, paintUV).xyz;
  float3 detail = tex2D(sampler_fc_songcover, paintUV).xyz;
  float2 drift = bend*float2(1/ar, 1)*(0.0045 + 0.005*q25);
  float3 trail = tex2D(sampler_main, saturate(uv - drift)).xyz;
  float3 fresh = lerp(pigment, detail, 0.32 + 0.68*clearArt);
  ret = lerp(fresh, trail, melt*0.895);
  // The words are paint too, not a layer over it: a little more of them is laid into the picture each frame, so they
  // come up out of it, are dragged and smeared with everything else, and melt away when their line is over. The comp
  // pass lights their edges as it lights every ridge of paint.
  float2 bent = uv + bend*float2(0.004, 0.007)*melt;
  float2 lp = place(bent, float2(0.5, 0.5), 0.84, 2.6667);
  if (q15 > 0.001 && inbox(lp) > 0) {
    float3 tx = tex2D(sampler_fc_songlyric, lp).xyz;
    float show = q15*smoothstep(0, 0.9, q10);
    // A black border round the letters, heavier below where their shadow falls, then the letters in the cover's colours.
    float2 o = float2(0.0034, 0.009);
    float rim = max(max(tex2D(sampler_fc_songlyric, lp + float2(o.x, 0)).x, tex2D(sampler_fc_songlyric, lp - float2(o.x, 0)).x),
                    max(tex2D(sampler_fc_songlyric, lp + float2(0, o.y)).x, tex2D(sampler_fc_songlyric, lp - float2(0, o.y)).x));
    float border = saturate(max(rim, tx.z*1.3) - tx.x);
    ret = lerp(ret, float3(0.02, 0.01, 0.03), border*show*0.5);
    float3 ink = coverInk(lp.x*0.6 + lp.y*0.25 + time*0.025);
    ret = lerp(ret, ink, tx.x*show*0.36);
    // Raised: light on the upper edges, dragged along with the rest.
    ret += saturate(tx.x - tex2D(sampler_fc_songlyric, lp - float2(0.0022, 0.0058)).x)*show*0.05;
  }
  float2 tp = place(bent, float2(0.5, 0.5), 0.72, 4);
  if (q17 > 0.6 && inbox(tp) > 0) {
    float3 tt = tex2D(sampler_fc_songtitle, tp).xyz;
    float ti = smoothstep(0.6, 1, q17);
    ret = lerp(ret, float3(0.02, 0.01, 0.03), saturate(tt.z*1.6 - tt.x)*ti*0.4);
    ret = lerp(ret, coverInk(tp.x*0.6 + time*0.025), tt.x*ti*0.34);
  }""")

LIQUID_COMP = """
  float ar = texsize.x*texsize.w;
  float2 p = (uv - 0.5)*float2(ar, 1);
  float2 delta = float2(0.002, 0.0035)*(0.55 + q25);
  float3 c = tex2D(sampler_main, uv).xyz;
  float3 a = tex2D(sampler_main, uv + delta).xyz;
  float3 b = tex2D(sampler_main, uv - delta).xyz;
  float ridge = dot(a - b, float3(0.3, 0.59, 0.11));
  float3 tint = palette(0.5 + 0.24*sin(p.x*3 + p.y*2 + time*0.12 + q9*6 + ridge));
  float intensity = dot(c, float3(0.3, 0.59, 0.11));
  float3 oil = saturate(c*1.24 - intensity*0.24 + tint*(0.08 + 0.22*intensity));
  oil += (0.55 + tint*0.45)*saturate(ridge*3)*(0.35 + 0.3*saturate(treb_att));
  oil += float3(a.x - c.x, 0, b.z - c.z)*0.45;
  float back = 0.55*q24;
  ret = lerp(oil, c, back);
  ret *= 1 - 0.35*smoothstep(0.45, 1.05, length(p));
  // A gilded picture frame round the canvas: a carved moulding, mitred at the corners, lit from the top left.
  float2 from = float2(min(uv.x, 1 - uv.x)*ar, min(uv.y, 1 - uv.y));
  float edge = min(from.x, from.y);
  float wide = 0.066;
  if (edge < wide) {
    float k = edge/wide;
    // Which side of the frame this is, as the way it faces.
    float2 side = lerp(float2(0, sign(uv.y - 0.5)), float2(sign(uv.x - 0.5), 0), step(from.x, from.y));
    float slope = cos(k*3.14159) + 0.6*cos(k*19);
    float light = dot(side, float2(-0.5, -0.82))*slope;
    float grain = tex2D(sampler_noise_lq, p*1.7).x - 0.5;
    float3 gold = lerp(float3(0.30, 0.18, 0.05), float3(0.86, 0.66, 0.30), saturate(0.52 + 0.55*light + grain*0.35));
    float shine = saturate(light);
    shine *= shine;
    gold += float3(0.45, 0.38, 0.22)*shine*shine*0.6;
    // A dark line at the outer edge, in the carved groove and where the canvas meets the frame.
    gold *= 1 - 0.55*(1 - smoothstep(0.02, 0.07, k));
    gold *= 1 - 0.35*(1 - smoothstep(0.02, 0.07, abs(k - 0.68)));
    gold *= 1 - 0.7*smoothstep(0.9, 0.97, k);
    ret = gold;
  }"""


def liquid(out):
    comp = shader("comp", COMP_SAMPLERS + ["noise_lq"], COMP_HELPERS, LIQUID_COMP)
    with open(os.path.join(out, "BeeSonic - Liquid Canvas.milk"), "w") as f:
        f.write(HEAD + frame(LIQUID_FRAME) + "\n" + LIQUID_WARP + "\n" + comp + "\n")


# Kinetic typography (Kinetic.kt draws the words and moves them): every piece of a line has its own place, size and turn
# (song17..37), the cover moves inside the letters, and the feedback keeps only the words, fading and drifting: the
# trails of the line before. Breaks between lines turn the cover into a kaleidoscope.
def kinetic_frame():
    lines = ["q%d = song%d;" % (i + 1, i + 17) for i in range(6)]
    lines += ["kick = max(min(1, max(0, bass - bass_att)), kick*0.82);", "beat = 1 - 0.09*kick;"]
    lines += ["q%d = song%d*beat;" % (i + 7, i + 23) for i in range(12)]
    lines += ["q%d = song%d;" % (i + 19, i + 35) for i in range(3)]
    lines += ["q%d = song%d;" % (i + 22, i + 4) for i in range(6)]
    lines += ["q28 = song38; q29 = song39; q30 = song40; q31 = song41; q32 = kick;"]
    return "\n".join(f"per_frame_{i}={line}" for i, line in enumerate(lines, 1))


def kinetic_helpers():
    # Every piece of the line at this pixel: red its letters, green with their outline, blue their shadow.
    lines = ["float3 wordsAt(float2 at) {",
             "  float ar = texsize.x*texsize.w;",
             "  float3 acc = 0;",
             "  float2 c; float2 d; float2 l; float hw; float two;"]
    for i in range(6):
        hw = "two - 1024*floor(two/1024)" if i % 2 == 0 else "floor(two/1024)"
        lines += [f"  two = q{19 + i // 2};",
                  f"  hw = {hw};",
                  "  if (hw > 0.5) {",
                  f"    c = float2(floor(q{i + 1}/4096), q{i + 1} - 4096*floor(q{i + 1}/4096))/1000 - 1.5;",
                  "    d = (at - c)*float2(ar, 1);",
                  f"    l = float2(q{i + 7}*d.x + q{i + 13}*d.y, q{i + 7}*d.y - q{i + 13}*d.x);",
                  f"    if (abs(l.x) < hw && abs(l.y) < 99) {{ acc = max(acc, tex2D(sampler_fc_songwords, float2(0.5 + l.x/1024, ({i} + 0.5 + l.y/200)/6)).xyz); }}",
                  "  }"]
    lines += ["  return acc;", "}",
              "float2 turn(float2 p, float angle) {",
              "  float c = cos(angle);",
              "  float s = sin(angle);",
              "  return float2(c*p.x - s*p.y, s*p.x + c*p.y);",
              "}",
              "float3 coverAt(float2 at, float zoom) {",
              "  float2 pan = 0.14*float2(sin(time*0.23 + q28*6), cos(time*0.19 + q28*4));",
              "  return tex2D(sampler_fc_songcover, saturate(0.5 + (at - 0.5)*float2(0.9, 0.55)*zoom + pan)).xyz;",
              "}"]
    return "\n".join(lines)


# The warp pass places the words, once a frame, and keeps them for the comp pass: red = the trail (the letters of
# the frames before, fading and drifting), green = the letters now, blue = the letters with their outline.
KINETIC_WARP_BODY = """
  float trail = tex2D(sampler_main, 0.5 + (uv - 0.5)*0.988 + float2(0.0008, -0.0011)).x;
  float3 w = wordsAt(uv);
  ret = float3(max(trail*0.89 - 0.012, w.x), w.x, w.y);"""

KINETIC_COMP_BODY = """
  float ar = texsize.x*texsize.w;
  float2 p = (uv - 0.5)*float2(ar, 1);
  float3 inkA = float3(q22, q23, q24);
  float3 inkB = float3(q25, q26, q27);
  float3 bg = lerp(inkA, inkB, q31);
  float3 other = lerp(inkB, inkA, q31);
  float3 col = bg;
  // A large shape in the other colour, a different one from line to line.
  float shape = floor(q28*4);
  float mask = 0;
  if (shape < 0.5) { mask = smoothstep(-0.004, 0.004, p.y + p.x*(0.38 - 0.76*step(0.5, frac(q28*7)))); }
  else if (shape < 1.5) { mask = 1 - smoothstep(0.50, 0.508, length(p - float2(0.55 - 1.1*step(0.5, frac(q28*7)), 0.12)) - 0.04*q32); }
  else if (shape < 2.5) { mask = step(0.5, frac((p.x*0.8 + p.y)*3.2 - time*0.12))*smoothstep(0.1, 0.62, abs(p.y)); }
  else { mask = 1 - smoothstep(0.215, 0.222, abs(p.y + p.x*0.09) - 0.04*q32); }
  col = lerp(col, other, mask*(shape > 1.5 && shape < 2.5 ? 0.55 : 1.0));
  // Between lines: the cover folded into a kaleidoscope of facets.
  if (q29 > 0.002) {
    float angle = atan2(p.y, p.x) + time*0.17;
    float seg = 0.5236;
    float folded = abs(angle - seg*floor(angle/seg) - seg*0.5);
    float radius = length(p);
    float ring = floor(radius*5 - time*0.35);
    float2 tile = float2(cos(folded), sin(folded))*radius;
    float2 cuv = turn(tile, time*0.11 + ring*0.7)*(1.25 + 0.2*q32) + float2(0.2, 0.1);
    float3 glass = tex2D(sampler_fc_songcover, abs(frac(cuv*0.5)*2 - 1)).xyz;
    glass = glass*1.1 + lerp(bg, other, frac(ring*0.5)*2)*0.25 - 0.08;
    float facet = abs(frac(radius*5 - time*0.35) - 0.5);
    float lead = max(smoothstep(0.47, 0.495, facet), 1 - smoothstep(0.004, 0.009, folded*radius));
    glass = lerp(glass, float3(0.99, 0.96, 0.88), lead*0.55);
    col = lerp(col, glass, q29);
  }
  col *= 1 - 0.3*smoothstep(0.45, 1.05, length(p));
  float3 kept = tex2D(sampler_main, uv).xyz;
  // The cover inside the letters; the trails are the same picture, paler.
  float3 art = coverAt(uv, 0.85);
  float lum = dot(art, float3(0.3, 0.59, 0.11));
  float3 ivory = float3(1.0, 0.97, 0.9);
  col = lerp(col, lerp(art, ivory, 0.45), saturate(kept.x - kept.y)*0.55);
  // The words: shadow, ivory rim, and the cover moving inside the letters.
  col *= 1 - 0.55*tex2D(sampler_main, uv - float2(0.006, 0.011)).z;
  col = lerp(col, ivory, kept.z);
  // Inside the letters the cover is made strong and kept darker than the rim, so the shapes read.
  float3 fill = saturate((art - lum)*1.5 + lum*0.82 + bg*0.3);
  col = lerp(col, fill, saturate(kept.y*2 - 1));
"""


def kinetic(out):
    helpers = kinetic_helpers()
    warp = shader("warp", ["fc_songcover", "fc_songwords"], helpers, KINETIC_WARP_BODY)
    body = KINETIC_COMP_BODY + """  // The title in the breaks.
  float2 tp = place(uv, float2(0.5, 0.5), 0.74, 4);
  if (q29 > 0.02 && inbox(tp) > 0) {
    float3 tt = tex2D(sampler_fc_songtitle, tp).xyz;
    col *= 1 - 0.75*saturate(tt.z*2.2)*q29;
    col = lerp(col, ivory, tt.x*smoothstep(0.3, 0.9, q29));
  }
  ret = col;"""
    # The comp pass has no use for the words' strips.
    comp = shader("comp", ["fc_songcover", "fc_songtitle"], helpers[helpers.index("float2 turn("):], body)
    with open(os.path.join(out, "BeeSonic - Kinetic Typography.milk"), "w") as f:
        f.write(HEAD + kinetic_frame() + "\n" + warp + "\n" + comp + "\n")


if __name__ == "__main__":
    out = sys.argv[1]
    os.makedirs(out, exist_ok=True)
    preset(out, "BeeSonic - Lyric video")
    story(out, "BeeSonic - Parallax Story Lyrics")
    painted(out, "BeeSonic - Painted Lyrics")
    liquid(out)
    kinetic(out)
