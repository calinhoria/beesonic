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


# The tiled floor: seen from above, lit from the upper left. The floor, what lies on it and where the words go come from
# Tiles.kt as small pictures read by the cell; here they are glazed: grout, bevels, a window and a lamp mirrored in the
# tiles (each tilted its own way), drops of water, and the things with their shadows.
TILE_FRAME = """q1 = song17;
q2 = song18;
q3 = song19;
q4 = song20; q5 = song21; q6 = song22; q7 = song23;
q8 = song24; q9 = song25; q10 = song26; q11 = song27;
q12 = song28; q13 = song29; q14 = song30; q15 = song31;
q16 = song11;"""

TILE_LIB = """
float inbox(float2 p) { return step(0,p.x)*step(p.x,1)*step(0,p.y)*step(p.y,1); }
float4 thing(float2 cell, float2 part, out float shade) {
  float4 it = tex2D(sampler_pw_tileitems, (cell + 0.5)/128)*255;
  float4 col = float4(0, 0, 0, 0);
  shade = 0;
  if (it.x > 0.5) {
    float v = floor(it.x - 0.5);
    float pick = v - 16*floor(v/16);
    float size = floor(v/16) + 2;
    float2 off = float2(floor(it.y + 0.5) - 128, floor(it.z + 0.5) - 128) + part - 0.5;
    float turn = it.w*0.02464;
    float c = cos(turn);
    float s = sin(turn);
    float2 at = float2(pick - 4*floor(pick/4), floor(pick/4));
    float2 low = off - float2(0.14, 0.2);
    float2 su = float2(low.x*c + low.y*s, low.y*c - low.x*s)/size + 0.5;
    if (inbox(su) > 0) { shade = tex2D(sampler_fc_tileart, (at + su)*0.25).w; }
    float2 u = float2(off.x*c + off.y*s, off.y*c - off.x*s)/size + 0.5;
    if (inbox(u) > 0) { col = tex2D(sampler_fc_tileart, (at + u)*0.25); }
  }
  return col;
}
float3 written(float3 col, float4 slot, float2 rel, float3 t, float2 tu) {
  float3 ink = slot.z < 0 ? float3(0.11, 0.09, 0.10) : float3(0.99, 0.96, 0.89);
  float inside = inbox(tu);
  col *= 1 - 0.3*t.z*inside*step(0.0, slot.z);
  return lerp(col, ink, t.x*inside);
}
float2 wordsAt(float4 slot, float2 rel) {
  float w = max(abs(slot.z), 0.001);
  float h = max(slot.w, 0.001);
  float across = max(w, h*2.66667);
  return (rel - slot.xy)/float2(across, across/2.66667) + 0.5;
}"""

TILE_BODY = """
  float ar = texsize.x*texsize.w;
  float2 rel = (uv - 0.5)*float2(q3, q3/ar);
  float2 world = float2(q1, q2) + rel;
  float2 cell = floor(world);
  float2 part = world - cell;
  float2 at = cell - 128*floor(cell/128);
  float4 m = tex2D(sampler_pw_tilemap, (at + 0.5)/128);
  float3 col = m.xyz;
  float sides = floor(m.w*255/16);
  float eL = step(0.25, frac(sides*0.5));
  float eR = step(0.25, frac(floor(sides*0.5)*0.5));
  float eT = step(0.25, frac(floor(sides*0.25)*0.5));
  float eB = step(0.25, frac(floor(sides*0.125)*0.5));
  // How far into the tile from its edges, in cells: from the lit ones and from those in shadow.
  float lit = min(lerp(9, part.x, eL), lerp(9, part.y, eT));
  float dim = min(lerp(9, 1 - part.x, eR), lerp(9, 1 - part.y, eB));
  float edge = min(lit, dim);
  // Every tile lies a little its own way, so each mirrors the room differently.
  float tilt = frac(dot(col, float3(17.3, 41.7, 29.1)));
  float2 ripple = tex2D(sampler_noise_lq, world*0.021).xy - 0.5;
  // Glaze: faint clouds in the colour and fine speckle.
  float speck = tex2D(sampler_noise_lq, world*0.23).x - 0.5;
  col *= 1 + 0.05*speck + 0.09*ripple.x;
  // The bevel round each tile.
  col += 0.20*saturate(1 - (lit - 0.05)*9);
  col *= 1 - 0.30*saturate(1 - (dim - 0.05)*9);
  // The words are on the glaze, under the shine.
  float4 s0 = float4(q4, q5, q6, q7);
  float4 s1 = float4(q8, q9, q10, q11);
  float4 s2 = float4(q12, q13, q14, q15);
  if (abs(s0.z) > 0.5) { float2 tu = wordsAt(s0, rel); col = written(col, s0, rel, tex2D(sampler_fc_tileline0, tu).xyz, tu); }
  if (abs(s1.z) > 0.5) { float2 tu = wordsAt(s1, rel); col = written(col, s1, rel, tex2D(sampler_fc_tileline1, tu).xyz, tu); }
  if (abs(s2.z) > 0.5) { float2 tu = wordsAt(s2, rel); col = written(col, s2, rel, tex2D(sampler_fc_tileline2, tu).xyz, tu); }
  // Grout between the tiles.
  float grout = 1 - smoothstep(0.045, 0.065, edge);
  col = lerp(col, float3(0.13, 0.115, 0.11)*(1 + 0.5*speck), grout);
  // The room mirrored in the glaze: a window's panes and the glare of a lamp, moving as the camera does.
  float2 room = (uv - 0.5)*float2(ar, 1) + float2(q1, q2)*0.045 + (tilt - 0.5)*0.12 + ripple*0.035;
  float2 pane = abs(frac(room*float2(0.55, 0.75) + float2(0.31, 0.22)) - 0.5);
  float window = smoothstep(0.17, 0.13, pane.x)*smoothstep(0.27, 0.22, pane.y)*smoothstep(0.008, 0.018, pane.x)*smoothstep(0.012, 0.028, pane.y);
  float2 lamp = (uv - float2(0.27, 0.22))*float2(ar, 1) + ripple*0.12 + (tilt - 0.5)*0.2;
  float glare = saturate(1 - length(lamp)*1.25);
  col += (window*0.085 + glare*glare*0.17 + 0.012*bass_att)*(1 - grout*0.85);
  // Drops of water, here and there: darker toward the light, bright where it gathers beyond, a point of shine.
  float4 rnd = tex2D(sampler_pw_noise_lq, (at + 0.5)/256);
  if (rnd.x > 0.9) {
    float size = 0.09 + 0.12*rnd.w;
    float2 d = (part - 0.25 - 0.5*rnd.yz)/size;
    d += ripple*0.5;
    float far = length(d);
    float fall = length(d - float2(0.3, 0.38));
    col *= 1 - 0.28*smoothstep(1.35, 0.8, fall)*step(1.0, far);
    if (far < 1) {
      float through = dot(d, float2(0.55, 0.65));
      col = col*(0.93 + 0.34*through) + 0.04;
      col *= 1 - 0.35*smoothstep(0.7, 1.0, far)*saturate(0.6 - through);
      col += saturate(1 - length(d - float2(-0.34, -0.4))*3.4)*0.95;
    }
  }
  // What lies on the floor, and its shadow.
  float shade;
  float4 it = thing(at, part, shade);
  col *= 1 - 0.42*shade*(1 - it.w);
  col = lerp(col, it.xyz*(1 + 0.12*saturate(0.5 - length(lamp))), it.w);
  // Softer toward the corners.
  col *= 1 - 0.28*smoothstep(0.55, 1.15, length((uv - 0.5)*float2(ar, 1)));
  ret = col;"""

TILE_SAMPLERS = ["pw_tilemap", "pw_tileitems", "fc_tileart", "fc_tileline0", "fc_tileline1", "fc_tileline2", "noise_lq", "pw_noise_lq"]


def tiles(out, name):
    frame_code = "\n".join(f"per_frame_{i}={line}" for i, line in enumerate(TILE_FRAME.split("\n"), 1))
    comp = shader_with(TILE_LIB, "comp", TILE_SAMPLERS, TILE_BODY)
    with open(os.path.join(out, name + ".milk"), "w") as f:
        f.write(HEAD + frame_code + "\n" + STORY_WARP + "\n" + comp + "\n")


# Black tiles: a copy of martin's "reflections on black tiles" (in the full pack), its picture kept as it is. The cover
# and the words go into its feedback, so its tiles mirror them; for each line the view moves one of four ways and zooms
# in, and the line comes with it.
BLACK_SOURCE = "martin - reflections on black tiles.milk"

BLACK_FRAME = """now3 = song3;
fresh = max(above(was - now3, 0.2), equal(was, 0)*above(now3, 0));
was = now3;
pick = rand(4);
pick = if(equal(pick, (way + 2) % 4), (pick + 1) % 4, pick);
way = if(fresh, pick, way);
fromx = if(fresh, camx, fromx);
fromy = if(fresh, camy, fromy);
tox = tox + fresh*(equal(way, 0) - equal(way, 2))*0.37;
toy = toy + fresh*(equal(way, 1) - equal(way, 3))*0.37;
whole = if(fresh, int(tox), 0); tox = tox - whole; fromx = fromx - whole;
whole = if(fresh, int(toy), 0); toy = toy - whole; fromy = fromy - whole;
since = if(fresh, time, since);
part = min(1, (time - since)/0.8);
ease = part*part*(3 - 2*part);
camx = fromx + (tox - fromx)*ease;
camy = fromy + (toy - fromy)*ease;
tgt = below(song11 + song16, 0.05);
gap = gap + (tgt - gap)*if(tgt, 0.025, 0.25);
kick = max(min(1, max(0, bass - bass_att)), kick*0.9);
q5 = camx; q6 = camy;
q7 = 1.6 - 0.5*sin(3.14159*part) + 0.08*min(1, (time - since)/6);
q10 = ease;
q11 = song11;
q13 = gap;
q15 = (tox - fromx)/0.37;
q16 = (toy - fromy)/0.37;
q25 = kick;
q28 = song4; q29 = song5; q30 = song6;"""

BLACK_LIB = """
float inbox(float2 p) { return step(0,p.x)*step(p.x,1)*step(0,p.y)*step(p.y,1); }
float2 place(float2 p, float2 c, float w, float ratio) { float ar = texsize.x*texsize.w; return float2((p.x - c.x)/w + 0.5, (p.y - c.y)/(w*ar/ratio) + 0.5); }
float3 tinted() {
  float3 t = float3(q28, q29, q30);
  return lerp(float3(1, 1, 1), t/max(max(t.x, t.y), max(t.z, 0.2)), 0.75);
}"""

# Added to martin's warp pass: what it feeds back is what its tiles mirror. Faint: its comp pass multiplies what is
# there several times over, and anything more turns the black tiles white.
BLACK_LIGHT = """
float2 pc = float2(uv1.x*texsize.x*texsize.w, uv1.y)/0.62 + 0.5;
if (inbox(pc) > 0) { float3 cv = tex2D(sampler_fc_songcover, pc).xyz; ret = max(ret, cv*cv*(0.11 + 0.06*q25)); }
float2 pl = place(uv1 + 0.5, float2(0.5, 0.5), 0.8, 2.6667);
if (inbox(pl) > 0) { ret = max(ret, tinted()*tex2D(sampler_fc_songlyric, pl).x*q11*0.14); }"""

BLACK_WORDS = """
  float3 tint = tinted();
  // Darker behind the line, so it reads whatever the tiles mirror.
  ret = saturate(ret)*(1 - 0.5*q11*saturate(1.3 - length((uv - 0.5)*float2(2.2, 3.2))));
  // The line that was goes off one way as the new one comes in from the other, each with its image under it.
  float2 wob = float2((ret.x - 0.3)*0.012, 0);
  float2 inAt = float2(0.5, 0.5) + float2(q15, q16)*(1 - q10);
  float2 lp = place(uv, inAt, 0.8, 2.6667);
  float2 op = place(uv, inAt - float2(q15, q16), 0.8, 2.6667);
  float2 deep = float2(0, 0.14);
  if (q10 < 0.99 && inbox(op) > 0) {
    float3 t = tex2D(sampler_fc_songlyricold, op).xyz;
    float fade = 1 - q10;
    ret *= 1 - 0.6*t.z*fade;
    ret = lerp(ret, float3(0.98, 0.96, 0.92), t.x*fade);
  }
  if (inbox(lp) > 0) {
    float3 t = tex2D(sampler_fc_songlyric, lp).xyz;
    ret += tint*tex2D(sampler_fc_songlyric, lp - deep + wob).x*0.2*q11;
    ret *= 1 - 0.65*t.z*q11;
    ret = lerp(ret, float3(0.99, 0.97, 0.93), t.x*q11);
  }
  // In the breaks, the cover and the title.
  if (q13 > 0.6) {
    float show = smoothstep(0.6, 1, q13);
    float2 cp = place(uv, float2(0.5, 0.38), 0.27, 1);
    if (inbox(cp) > 0) { ret = lerp(ret, tex2D(sampler_fc_songcover, cp).xyz, show); }
    float2 tp = place(uv, float2(0.5, 0.75), 0.6, 4);
    if (inbox(tp) > 0) {
      float3 t = tex2D(sampler_fc_songtitle, tp).xyz;
      ret *= 1 - 0.7*t.z*show;
      ret = lerp(ret, float3(0.99, 0.97, 0.93), t.x*show);
    }
  }"""


def black(out, name):
    pack = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "app", "src", "main", "assets", "milkdrop-full")
    with open(os.path.join(pack, BLACK_SOURCE), encoding="latin-1") as f:
        lines = f.read().splitlines()
    keep = [line for line in lines if not line.startswith(("comp_", "warp_"))]
    theirs = {p: [line.split("=`", 1)[1] for line in lines if line.startswith(p + "_")] for p in ("warp", "comp")}
    n = sum(line.startswith("per_frame_") and not line.startswith("per_frame_init") for line in keep)
    frame_code = "\n".join(f"per_frame_{n + i}={line}" for i, line in enumerate(BLACK_FRAME.split("\n"), 1))

    def rebuilt(prefix, samplers, body):
        # Their pass, from "shader_body" to its closing brace, with ours before that brace.
        end = max(i for i, line in enumerate(body) if "}" in line)
        last = body[end][:body[end].rindex("}")]
        start = next(i for i, line in enumerate(body) if "shader_body" in line)
        all_lines = [f"sampler sampler_{s};" for s in samplers] + body[:start] + BLACK_LIB.strip("\n").split("\n") + body[start:end] + [last]
        all_lines += (BLACK_LIGHT if prefix == "warp" else BLACK_WORDS).strip("\n").split("\n") + ["}"]
        return "\n".join(f"{prefix}_{i}=`{line}" for i, line in enumerate(all_lines, 1))

    warp = rebuilt("warp", ["fc_songcover", "fc_songlyric"], theirs["warp"])
    # The view: moved and zoomed for their two reads of the picture.
    comp_body = [line.replace("tex2D(sampler_main,uv)", "tex2D(sampler_main,at)").replace("GetBlur1(uv - 0.01*crisp)", "GetBlur1(at - 0.01*crisp)")
                 for line in theirs["comp"]]
    open_at = next(i for i, line in enumerate(comp_body) if "{" in line)
    comp_body.insert(open_at + 1, "float2 at = frac(0.5 + (uv - 0.5)/q7 + float2(q5, q6));")
    comp = rebuilt("comp", ["fc_songcover", "fc_songlyric", "fc_songlyricold", "fc_songtitle"], comp_body)
    with open(os.path.join(out, name + ".milk"), "w") as f:
        f.write("\n".join(keep) + "\n" + frame_code + "\n" + warp + "\n" + comp + "\n")


# Water: a sunny pool from above. All of it is the comp pass: the floor's small tiles and the cover laid in them as a
# mosaic, seen through moving water (caustic light, rings from drops on the bass and where each line lands), floats
# drifting, the words floating, a stone edge and the song's garden (Pool.kt) swaying round it.
def pool_frame():
    lines = ["now3 = song3;",
             "fresh = max(above(was - now3, 0.2), equal(was, 0)*above(now3, 0));",
             "was = now3;",
             "hit = above(bass, bass_att*1.25)*above(bass, 1.0)*above(time, last + 0.45)*song15;",
             "emit = max(fresh, hit);",
             "last = if(emit, time, last);",
             "slot = (slot + emit) % 4;",
             "nx = if(fresh, 0.5, rand(1000)*0.0008 + 0.1);",
             "ny = if(fresh, 0.72, rand(1000)*0.0006 + 0.2);"]
    for k in range(4):
        on = f"emit*equal(slot, {k})"
        lines += [f"ax{k} = if({on}, nx, ax{k}); ay{k} = if({on}, ny, ay{k}); at{k} = if({on}, time, at{k});",
                  f"q{3 * k + 1} = ax{k}; q{3 * k + 2} = ay{k}; q{3 * k + 3} = if(above(at{k}, 0), time - at{k}, 99);"]
    lines += ["tgt = below(song11 + song16, 0.05);", "gap = gap + (tgt - gap)*if(tgt, 0.025, 0.25);",
              "kick = max(min(1, max(0, bass - bass_att)), kick*0.9);",
              "q19 = song3;", "q20 = song11;", "q21 = song16;", "q22 = gap;", "q23 = kick;", "q24 = song10;"]
    return "\n".join(f"per_frame_{i}={line}" for i, line in enumerate(lines, 1))


POOL_LIB = """
float inbox(float2 p) { return step(0,p.x)*step(p.x,1)*step(0,p.y)*step(p.y,1); }
float2 place(float2 p, float2 c, float w, float ratio) { float ar = texsize.x*texsize.w; return float2((p.x - c.x)/w + 0.5, (p.y - c.y)/(w*ar/ratio) + 0.5); }
// The ring a drop sends out: which way it pushes the light, and how high it stands.
float3 ring(float2 p, float2 at, float age) {
  float ar = texsize.x*texsize.w;
  float3 out3 = float3(0, 0, 0);
  if (age < 2.2) {
    float2 d = p - (at - 0.5)*float2(ar, 1);
    float far = length(d) + 0.0001;
    float front = far - age*0.3;
    float w = sin(front*75)*saturate(1 - abs(front)*9)*saturate(1 - age*0.45);
    out3 = float3(d/far*w, w);
  }
  return out3;
}
// A float drifting about its home, with its shadow on the floor below.
float3 floater(float3 col, float2 p, float2 home, float size, float k) {
  if (abs(p.x - home.x) < size + 0.05 && abs(p.y - home.y) < size + 0.05) {
    float turnBy = k*2.4 + q24*6.28;
    float2 d = p - home - 0.024*float2(sin(time*0.37 + turnBy), cos(time*0.29 + turnBy*1.7));
    float pick = floor(q24*16) + k*5;
    pick = pick - 16*floor(pick/16);
    float2 cell = float2(pick - 4*floor(pick/4), floor(pick/4));
    float a = turnBy + 0.3*sin(time*0.21 + turnBy);
    float c = cos(a);
    float s = sin(a);
    float big = size*(1 + 0.025*q23);
    float2 low = d - float2(0.022, 0.05);
    float2 su = float2(low.x*c + low.y*s, low.y*c - low.x*s)/big + 0.5;
    if (inbox(su) > 0) { col *= 1 - 0.34*tex2D(sampler_fc_poolitems, (cell + su)*0.25).w; }
    float2 u = float2(d.x*c + d.y*s, d.y*c - d.x*s)/big + 0.5;
    if (inbox(u) > 0) {
      float4 t = tex2D(sampler_fc_poolitems, (cell + u)*0.25);
      col = col*(1 - t.w) + t.xyz;
    }
  }
  return col;
}"""

POOL_BODY = """
  float ar = texsize.x*texsize.w;
  float2 p = (uv - 0.5)*float2(ar, 1);
  float3 r = ring(p, float2(q1, q2), q3) + ring(p, float2(q4, q5), q6) + ring(p, float2(q7, q8), q9)
    + ring(p, float2(q10, q11), q12);
  float2 wave = tex2D(sampler_noise_lq, p*0.028 + float2(time*0.0042, time*0.0027)).xy
    + tex2D(sampler_noise_lq, p*0.061 - float2(time*0.0051, -time*0.0038)).xy - 1;
  float2 bend = r.xy*0.02 + wave*0.011;
  float2 q = p + bend;
  // The floor: small glazed squares, deeper blue toward the sides.
  float2 sq = q*17;
  float shade = frac(dot(floor(sq), float2(0.3713, 0.6181)));
  float deep = saturate(length(q*float2(0.65, 1.1))*0.95);
  float3 col = lerp(float3(0.36, 0.86, 0.88), float3(0.03, 0.52, 0.80), deep);
  col *= 0.95 + 0.1*shade;
  float2 f = frac(sq);
  col = lerp(col, float3(0.80, 0.96, 0.95), 0.55*step(0.91, max(f.x, f.y)));
  // The cover, laid in the floor as a mosaic with a border of its own.
  float2 cv = (q - float2(0, -0.15))/0.41 + 0.5;
  float2 fromMid = abs(cv - 0.5);
  float outer = max(fromMid.x, fromMid.y);
  if (outer < 0.56) {
    float2 mc = cv*32;
    float2 mf = frac(mc);
    float bit = frac(dot(floor(mc), float2(0.7548, 0.5698)));
    float3 piece;
    if (outer < 0.5) {
      piece = tex2D(sampler_fc_songsoft, (floor(mc) + 0.5)/32).xyz;
      float luma = dot(piece, float3(0.3, 0.59, 0.11));
      piece = saturate(lerp(float3(luma, luma, luma), piece, 1.45)*1.15 + 0.07);
      piece = lerp(piece, float3(0.2, 0.75, 0.82), 0.14);
    } else {
      float check = frac((floor(mc.x) + floor(mc.y))*0.5);
      piece = check > 0.25 ? float3(0.04, 0.30, 0.62) : float3(0.97, 0.93, 0.80);
    }
    piece *= 0.93 + 0.14*bit;
    float mortar = step(0.86, max(mf.x, mf.y));
    col = lerp(piece, float3(0.74, 0.90, 0.90), mortar*0.45);
  }
  // Light through the moving surface.
  float2 ca = tex2D(sampler_noise_lq, q*0.052 + float2(time*0.0061, -time*0.0043)).xy;
  float net = saturate(1 - abs(ca.x - ca.y + wave.x*0.3)*4.5);
  net *= net*net;
  col += float3(0.6, 0.95, 0.9)*net*(0.3 + 0.18*q23);
  col += saturate(r.z)*0.3 + saturate(wave.x + wave.y - 0.45)*0.5;
  col *= 1 - 0.12*saturate(-r.z);
  // The floats.
  col = floater(col, p, float2(-0.60, -0.22), 0.25, 0);
  col = floater(col, p, float2(0.60, -0.23), 0.23, 1);
  col = floater(col, p, float2(-0.69, 0.11), 0.21, 2);
  col = floater(col, p, float2(0.69, 0.10), 0.26, 3);
  col = floater(col, p, float2(-0.43, -0.03), 0.16, 4);
  col = floater(col, p, float2(0.43, -0.02), 0.16, 5);
  // The pool's stone edge, rounded at the corners, shading the water below it.
  float2 rimSize = float2(ar*0.5 - 0.055, 0.445);
  float2 corner = abs(p) - (rimSize - 0.09);
  float inside = length(max(corner, 0)) + min(max(corner.x, corner.y), 0) - 0.09;
  float2 cs = abs(p - float2(0.018, 0.034)) - (rimSize - 0.09);
  float shaded = length(max(cs, 0)) + min(max(cs.x, cs.y), 0) - 0.09;
  col *= 1 - 0.3*smoothstep(-0.012, 0.004, shaded)*step(inside, 0);
  if (inside > 0) {
    float2 slab = p*float2(7.5, 9);
    slab.x += 0.5*floor(slab.y);
    float4 tone = tex2D(sampler_pw_noise_lq, (floor(slab) + 0.5)/256 + 0.11);
    float2 sf = frac(slab);
    float3 stone = float3(0.93, 0.83, 0.66)*(0.9 + 0.13*tone.x);
    stone += (tone.y - 0.5)*0.06;
    stone *= 1 - 0.22*step(0.93, max(sf.x, sf.y));
    stone += 0.16*saturate(1 - inside*55);
    stone *= 1 - 0.3*saturate(1 - abs(inside - 0.022)*220);
    col = stone;
  }
  // The garden, stirring in the breeze, and its shade.
  if (abs(uv.x - 0.5) > 0.31 || abs(uv.y - 0.5) > 0.3) {
    float2 sway = float2(sin(time*1.1 + uv.y*11), cos(time*0.9 + uv.x*13))*0.0028;
    float leaf = tex2D(sampler_fc_poolgarden, uv + sway - float2(0.011, 0.028)).w;
    col *= 1 - 0.3*leaf;
    float4 g = tex2D(sampler_fc_poolgarden, uv + sway);
    col = col*(1 - g.w) + g.xyz;
  }
  // The words float; each new line lands with a wobble that settles, the one before sinks away.
  float2 ride = bend*float2(1/ar, 1)*0.45;
  if (q21 > 0.01) {
    float2 op = place(uv + ride*3, float2(0.5, 0.76), 0.45, 2.6667);
    if (inbox(op) > 0) {
      float3 t = tex2D(sampler_fc_songlyricold, op).xyz;
      col = lerp(col, float3(0.02, 0.25, 0.48), saturate(t.z*1.5)*q21*0.7);
      col = lerp(col, float3(0.85, 0.97, 1), t.x*q21*0.8);
    }
  }
  float loose = 1 - saturate(q19/0.9);
  float2 shake = float2(sin(p.y*46 + time*11), cos(p.x*38 - time*9))*0.009*loose*loose;
  float2 lp = place(uv + ride + shake, float2(0.5, 0.76), 0.45*(1 + 0.1*loose*loose), 2.6667);
  if (q20 > 0.01) {
    float2 sp = lp - float2(0.008, 0.045);
    if (inbox(sp) > 0) { col *= 1 - 0.3*tex2D(sampler_fc_songlyric, sp).x*q20; }
    if (inbox(lp) > 0) {
      float3 t = tex2D(sampler_fc_songlyric, lp).xyz;
      col = lerp(col, float3(0.02, 0.2, 0.44), saturate(t.z*1.8)*q20);
      col = lerp(col, lerp(float3(1, 1, 1), float3(1, 0.93, 0.55), saturate(lp.y*1.6 - 0.45)), t.x*q20);
    }
  }
  if (q22 > 0.6) {
    float2 tp = place(uv + ride, float2(0.5, 0.77), 0.55, 4);
    if (inbox(tp) > 0) {
      float3 t = tex2D(sampler_fc_songtitle, tp).xyz;
      float show = smoothstep(0.6, 1, q22);
      col = lerp(col, float3(0.02, 0.2, 0.44), saturate(t.z*1.8)*show);
      col = lerp(col, float3(1, 1, 1), t.x*show);
    }
  }
  ret = saturate(col);"""

POOL_SAMPLERS = ["fc_songsoft", "fc_songlyric", "fc_songlyricold", "fc_songtitle", "fc_poolitems", "fc_poolgarden", "noise_lq", "pw_noise_lq"]


def water(out, name):
    comp = shader_with(POOL_LIB, "comp", POOL_SAMPLERS, POOL_BODY)
    with open(os.path.join(out, name + ".milk"), "w") as f:
        f.write(HEAD + pool_frame() + "\n" + STORY_WARP + "\n" + comp + "\n")


# Bee Nation: a sea at dusk with clouds that come slowly off the horizon and change shape, surf rolling in, and the
# cover, black and white, in a circle that moves with the low end. The app measures that (Pulse.kt) and hands it over as
# song17 (the size pulse); the circle, its shake and the particles are drawn by the app (viz/Emblem.kt). The ring, the pulse and
# the shake are js.nation's (https://github.com/caseif/js.nation, LGPL-2.1).
def sunset_frame():
    lines = ["drift = drift + 0.18/max(fps, 10)*song15;",
             "tgt = below(song11 + song16, 0.05);", "gap = gap + (tgt - gap)*if(tgt, 0.025, 0.25);",
             "q1 = song3;", "q2 = song11;", "q3 = song16;", "q4 = gap;", "q5 = song17;", "q6 = drift;",
             "grow = min(1, song12/1.4);",
             "q8 = grow*grow*(3 - 2*grow);"]
    return "\n".join(f"per_frame_{i}={line}" for i, line in enumerate(lines, 1))


SUNSET_LIB = """
float inbox(float2 p) { return step(0,p.x)*step(p.x,1)*step(0,p.y)*step(p.y,1); }
float2 place(float2 p, float2 c, float w, float ratio) { float ar = texsize.x*texsize.w; return float2((p.x - c.x)/w + 0.5, (p.y - c.y)/(w*ar/ratio) + 0.5); }
// The dusk sky without its clouds (colours sampled from the video): e is the height above the horizon, m the
// distance from the middle.
float3 dusk(float m, float e) {
  float3 col = lerp(float3(0.82, 0.52, 0.46), float3(0.86, 0.63, 0.55), smoothstep(0.03, 0.14, e));
  col = lerp(col, float3(0.69, 0.59, 0.59), smoothstep(0.14, 0.24, e));
  col = lerp(col, float3(0.45, 0.45, 0.56), smoothstep(0.23, 0.38, e));
  col = lerp(col, float3(0.24, 0.33, 0.51), smoothstep(0.36, 0.50, e));
  col = lerp(col, float3(0.16, 0.29, 0.48), smoothstep(0.49, 0.62, e));
  float sun = saturate(1 - length(float2(m*0.75, e*2.3))*1.5);
  return col + float3(1.0, 0.70, 0.42)*sun*sun*(0.85 + 0.2*q5);
}
// Noise with soft corners: plain stretched noise shows its grid as diamonds.
float4 puff(float2 at) {
  float2 g = at*256 + 0.5;
  float2 f = frac(g);
  f = f*f*(3 - 2*f);
  return tex2D(sampler_noise_lq, (floor(g) + f - 0.5)/256);
}"""

SUNSET_BODY = """
  float ar = texsize.x*texsize.w;
  float hor = 0.62;
  float x = (uv.x - 0.5)*ar;
  float3 col;
  // Behind the app's disc nothing is seen: no sky to work out there.
  if (length(float2(x, uv.y - 0.365)) < (0.2222 + 0.0556*q5)*q8) ret = 0;
  else {
  float e = hor - uv.y;
  float2 ripple = float2(0, 0);
  float shine = 0;
  if (e < 0) {
    // The water: two sets of waves coming in, seen in perspective; it mirrors the sky above, broken by their slopes.
    float d = -e;
    float2 wp = float2(x*0.5, 0.35)/(d + 0.045);
    float2 w1 = tex2D(sampler_noise_lq, wp*float2(0.022, 0.055) + float2(q6*0.006, q6*0.021)).xy;
    float2 w2 = tex2D(sampler_noise_lq, wp*float2(0.055, 0.14) + float2(-q6*0.011, q6*0.047)).xy;
    ripple = w1 + w2 - 1;
    shine = saturate(w2.x*1.4 - w1.y*0.4);
    e = d*0.85 + ripple.y*(0.012 + d*0.28);
    e = abs(e);
    x += ripple.x*(0.008 + d*0.07);
  }
  // Clouds, on a ceiling in perspective, so they come slowly out from the horizon; layers of noise at their own
  // speeds, so their shapes change as they go. The sun is low: where a cloud thins out towards it, that underside
  // is lit; the rest of it is in shade.
  float m = abs(x);
  col = dusk(m, e);
  float low = e - 0.028 - 0.05*e;
  float2 cp = float2(x, 1)/(e + 0.17);
  float4 big = puff(cp*float2(0.010, 0.014) + float2(q6*0.0012, q6*0.0035));
  float4 fine = puff(cp*float2(0.027, 0.038) + float2(0.37 - q6*0.002, 0.11 + q6*0.007));
  float4 tiny = float4(0.5, 0.5, 0.75, 0.5);
  float under = big.x;
  if (uv.y < hor) {
    tiny = tex2D(sampler_noise_lq, cp*float2(0.075, 0.10) + float2(0.71 + q6*0.004, 0.53 + q6*0.014));
    under = puff(float2(x, 1)/(low + 0.17)*float2(0.010, 0.014) + float2(q6*0.0012, q6*0.0035)).x;
  }
  float cloud = big.x*0.55 + fine.y*0.30 + abs(tiny.z*2 - 1)*0.11 + tiny.w*0.08 - 0.02;
  float thick = smoothstep(0.43, 0.61, cloud)*smoothstep(0.01, 0.08, e);
  float rim = saturate((big.x - under)*2.8 + 0.45 + (fine.z - 0.5)*0.9);
  float high = smoothstep(0.08, 0.40, e);
  float3 lit = lerp(float3(1.00, 0.72, 0.50), float3(0.97, 0.76, 0.72), high);
  float3 dim = lerp(float3(0.56, 0.34, 0.45), float3(0.42, 0.43, 0.60), high);
  float3 body = lerp(dim, lit, rim);
  body = lerp(body, lerp(float3(0.86, 0.55, 0.55), float3(0.66, 0.63, 0.76), high), 0.25*smoothstep(0.54, 0.72, cloud));
  col = lerp(col, body, thick*0.93);
  if (uv.y > hor) {
    float d = uv.y - hor;
    col = col*float3(0.56, 0.65, 0.79) + float3(0.0, 0.02, 0.05);
    col *= 1 + ripple.y*saturate(d*9)*0.55;
    // The sun's path on the water.
    col += float3(1.0, 0.72, 0.45)*shine*saturate(1 - m*(5 - d*7))*saturate(d*40)*(0.5 + 0.35*q5);
    // Surf: two breakers, each rolling in from far off and spreading as it nears.
    for (int k = 0; k < 2; k++) {
      float fk = float(k);
      float run = frac(q6*0.45 + fk*0.5);
      float front = 0.05 + run*run*0.34;
      float wide = 0.004 + run*0.03;
      float off = d - front + ripple.x*0.03 + sin(x*9 + fk*3.1)*0.008;
      float foam = saturate(1 - abs(off)/wide)*saturate(run*4)*saturate((1 - run)*3);
      foam *= saturate(0.5 + ripple.y*2.2);
      col = lerp(col, float3(0.90, 0.84, 0.86), foam*0.8);
      col *= 1 - 0.25*saturate(1 - abs(off - wide*1.8)/wide)*saturate(run*3);
    }
  }
  // Islands along the horizon, the middle one with the sun behind it.
  float isle = 0.03*saturate(1 - m*m*90) + 0.008*saturate(1 - abs(m - 0.36)*9) + 0.006*saturate(1 - abs(m - 0.66)*7);
  if (isle > 0.001 && uv.y < hor + 0.003 && uv.y > hor - isle) col = float3(0.09, 0.07, 0.12);
  // Rocks along the near edge, with water washing over their feet.
  if (uv.y > 0.86) {
    float n = tex2D(sampler_noise_lq, float2(x*0.047, 0.31)).x*0.65 + tex2D(sampler_noise_lq, float2(x*0.19, 0.77)).x*0.35;
    float top = 1.035 - n*n*0.22 - smoothstep(0.3, 0.85, m)*0.045;
    if (uv.y > top) {
      float grain = tex2D(sampler_noise_lq, float2(x, uv.y)*0.21).y;
      col = float3(0.045, 0.045, 0.085) + grain*0.05 + float3(0.45, 0.25, 0.22)*saturate(1 - (uv.y - top)*55)*grain;
    } else {
      col = lerp(col, float3(0.85, 0.80, 0.85), saturate(1 - (top - uv.y)*45)*saturate(0.4 + 0.5*sin(q6*6 + x*14)));
    }
  }
  // The circle and the particles are the app's, drawn over this picture (Emblem.kt).
  // The words, under the circle: each new line settles down onto its place.
  if (q3 > 0.01) {
    float2 op = place(uv, float2(0.5, 0.80), 0.37, 2.6667);
    if (inbox(op) > 0) {
      float3 t = tex2D(sampler_fc_songlyricold, op).xyz;
      col = lerp(col, float3(0.04, 0.05, 0.14), saturate(t.z*1.7)*q3);
      col = lerp(col, float3(1, 1, 1), t.x*q3);
    }
  }
  if (q2 > 0.01) {
    float land = saturate(1 - q1*3.5);
    float2 lp = place(uv, float2(0.5, 0.80), 0.37*(1 + 0.08*land*land + 0.015*q5), 2.6667);
    if (inbox(lp) > 0) {
      float3 t = tex2D(sampler_fc_songlyric, lp).xyz;
      col = lerp(col, float3(0.04, 0.05, 0.14), saturate(t.z*1.7)*q2);
      col = lerp(col, float3(1, 1, 1), t.x*q2);
    }
  }
  if (q4 > 0.6) {
    float2 tp = place(uv, float2(0.5, 0.78), 0.44, 4);
    if (inbox(tp) > 0) {
      float3 t = tex2D(sampler_fc_songtitle, tp).xyz;
      float show = smoothstep(0.6, 1, q4);
      col = lerp(col, float3(0.04, 0.05, 0.14), saturate(t.z*1.7)*show);
      col = lerp(col, float3(1, 1, 1), t.x*show);
    }
  }
  ret = saturate(col);
  }"""

SUNSET_SAMPLERS = ["fc_songlyric", "fc_songlyricold", "fc_songtitle", "noise_lq"]


def sunset(out, name):
    comp = shader_with(SUNSET_LIB, "comp", SUNSET_SAMPLERS, SUNSET_BODY)
    with open(os.path.join(out, name + ".milk"), "w") as f:
        f.write(HEAD + sunset_frame() + "\n" + STORY_WARP + "\n" + comp + "\n")

if __name__ == "__main__":
    out = sys.argv[1]
    os.makedirs(out, exist_ok=True)
    preset(out, "BeeSonic - Lyric video")
    story(out, "BeeSonic - Parallax Story Lyrics")
    painted(out, "BeeSonic - Painted Lyrics")
    liquid(out)
    kinetic(out)
    tiles(out, "BeeSonic - Tiled Floor")
    black(out, "BeeSonic - Black Tiles")
    water(out, "BeeSonic - Water")
    sunset(out, "BeeSonic - Bee Nation")
