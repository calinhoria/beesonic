#!/usr/bin/env python3
"""Bee Nation as an ordinary MilkDrop 2 preset: the same sea, emblem, rings and particles, drawn by the preset itself,
with no lyrics, no song cover, no texture file and nothing the BeeSonic app hands over: the emblem is drawn by the
shader from outlines traced out of its picture (nation_logo.py).

Usage: tools/nation_milk.py <folder>    writes the preset there; needs Pillow

The circle, rings, shake and particles follow js.nation (https://github.com/caseif/js.nation, LGPL-2.1) step by step,
as the app does (viz/Pulse.kt, viz/Specks.kt): 40 points of the spectrum, its smoothing, its 10 dB window, its 3-point
average, the pulse from their mean, then eight rings, each the points as they were 0 to 7 ticks ago, smoothed over 0 to 5
of them and raised to its own power, drawn as its curve. One thing cannot be the same: js.nation's 40 points are 2.7 Hz
apart, from a 16384-sample FFT, and a preset only sees MilkDrop's spectrum, 43 Hz apart. So the 40 points are spread
over its bins 1 to 16 (43 to 690 Hz), and the ring's lobes follow the bass and the low middle.

How the numbers get around: custom wave 0 (not drawn) leaves the spectrum in gmegabuf; the per-frame code does all of
js.nation's work with it in gmegabuf; waves 1 to 3 draw the eight rings' 40 heights as rows of grey on the canvas, just
under the picture; the comp shader reads them back from sampler_main and draws the rings.
"""
import os
import sys

import nation_logo
import song_presets as song

NAME = "BeeSonic - Bee Nation (MilkDrop)"

HEAD = """MILKDROP_PRESET_VERSION=201
PSVERSION=3
PSVERSION_WARP=2
PSVERSION_COMP=3
[preset00]
fRating=3.0
fGammaAdj=1.0
fDecay=1.0
fVideoEchoAlpha=0.0
nWaveMode=0
fWaveAlpha=0.0
fWaveScale=1.0
fWaveSmoothing=0.0
bTexWrap=0
bDarkenCenter=0
zoom=1.0
rot=0.0
warp=0.0
ob_size=0.0
ib_size=0.0
mv_a=0.0
"""

# Each spectrum bin's decibels where js.nation's byte is 0; its window is 10 dB wide (25.5 a decibel). Bins 0 to 17,
# measured in the preset itself with projectM 4.1.8 on three songs: a typical moment comes out near 30 and a loud one
# near 175, as the app's analysis gives on the same songs.
REFS = [-36.9, -36.9, -33.0, -29.4, -29.4, -29.2, -28.3, -27.4, -27.0, -26.6, -26.2, -25.8, -25.6, -25.3, -25.0, -24.6, -24.3, -24.3]
EXPONENTS = [1, 1.12, 1.14, 1.30, 1.33, 1.36, 1.50, 1.52]
MARGINS = [0, 2, 2, 3, 3, 3, 5, 5]
# Where the rings' rows are on the canvas (as a custom wave places them) and which wave draws which.
ROW_X, ROW_W = 0.3, 0.4
ROW_Y, ROW_DY = 0.5, 0.014
WAVE_RINGS = [(0, 5), (5, 4)]   # the ninth row (8) is all 1: lines are drawn dimmer than asked, so heights are read against it
PASS = 82

# js.nation's analysis looks at 0.37 s of sound at once, MilkDrop's at a hundredth of that: each point's power is first
# averaged over about 0.14 s (0.15 of the way each frame at 60 a second), which brings it closest to js.nation's.
# Memory: 1000 the spectrum, 1600 its points' averaged power, 1100 their smoothed magnitudes, 1200 REFS, 1400 this frame's bytes, 1500 MARGINS,
# 1510 EXPONENTS, 2000 the last 16 frames' averaged bytes, 3000 the rings' heights (0 to 1 of 0.35 screen heights).
def init_code():
    lines = [f"gmegabuf({1200 + i}) = {r};" for i, r in enumerate(REFS)]
    lines += [f"gmegabuf({1500 + i}) = {m}; gmegabuf({1510 + i}) = {e};" for i, (m, e) in enumerate(zip(MARGINS, EXPONENTS))]
    return "\n".join(f"per_frame_init_{i}={line}" for i, line in enumerate(lines, 1))


# q1 the size pulse, q2 q3 the shake (screen heights), q6 the sea's clock, q7 how far the particles have flown.
FRAME = """ms = 1000/max(fps, 10);
ticks = ms/23.22;
keep = pow(0.1, ticks);
slow = 1 - pow(0.85, 60/max(fps, 10));
n = n + 1;
slot = n%16;
k = 0;
loop(40,
f = 1 + k*15/39; i = int(f); w = f - i;
v = gmegabuf(1000 + i)*(1 - w) + gmegabuf(1001 + i)*w;
gmegabuf(1600 + k) = gmegabuf(1600 + k) + (v*v - gmegabuf(1600 + k))*slow;
v = sqrt(gmegabuf(1600 + k));
sm = keep*gmegabuf(1100 + k) + (1 - keep)*v;
gmegabuf(1100 + k) = sm;
ref = gmegabuf(1200 + i)*(1 - w) + gmegabuf(1201 + i)*w;
gmegabuf(1400 + k) = min(max(int((20*log10(max(sm, 0.0000001)) - ref)*25.5), 0), 255);
k = k + 1;
);
k = 0; total = 0;
loop(40,
c = gmegabuf(1400 + k);
c = if(k*(39 - k), (gmegabuf(1399 + k) + c + gmegabuf(1401 + k))/3, c);
gmegabuf(2000 + slot*40 + k) = c;
total = total + c;
k = k + 1;
);
x = total/40/256;
pulse = pow(max(5*(1.2*x - pow(x, 1.2)), 0), 0.8);
s = 0;
loop(8,
base = 2000 + ((n - min(15, int(s/ticks + 0.5)) + 16)%16)*40;
m = gmegabuf(1500 + s); e = gmegabuf(1510 + s);
k = 0;
loop(40,
sum = 0; den = 0; j = 0; go = 1;
loop(m + 1,
go = go*above(k - j, -1)*below(k + j, 40);
sum = sum + go*(gmegabuf(base + k - j) + gmegabuf(base + k + j));
den = den + go*(m - j + 1)*2;
j = j + 1;
);
gmegabuf(3000 + s*40 + k) = min(pow(sum/max(den, 1)*0.4, e)/1080, 0.35)/0.35;
k = k + 1;
);
s = s + 1;
);
fx = fx + 1.0472*pulse*ticks*if(vx, vx, 1);
newx = above(abs(fx), 0.3927);
fx = if(newx, 0, fx);
ax = if(newx, 0.9 + rand(700)*0.001, if(ax, ax, 1));
vx = if(newx, (0.9 + rand(700)*0.001)*if(rand(2), -1, 1), if(vx, vx, 1));
cx = if(newx, rand(2), cx);
fy = fy + 1.0472*pulse*ticks*if(vy, vy, 1);
newy = above(abs(fy), 0.3927);
fy = if(newy, 0, fy);
ay = if(newy, 0.9 + rand(700)*0.001, if(ay, ay, 1));
vy = if(newy, (0.9 + rand(700)*0.001)*if(rand(2), -1, 1), if(vy, vy, 1));
cy = if(newy, rand(2), cy);
q1 = pulse;
q2 = if(cx, sin(fx), cos(fx))*8*ax*pulse/1080;
q3 = if(cy, sin(fy), cos(fy))*8*ay*pulse/1080;
drift = drift + 0.18/max(fps, 10);
q6 = drift;
flown = flown + max(pulse, 0.12)*ticks;
q7 = flown;"""


def frame_code():
    return init_code() + "\n" + "\n".join(f"per_frame_{i}={line}" for i, line in enumerate(FRAME.split("\n"), 1))


def wavecode(n, samples, spectrum, point, thick=True):
    out = [f"wavecode_{n}_enabled=1", f"wavecode_{n}_samples={samples}", f"wavecode_{n}_sep=0",
           f"wavecode_{n}_bSpectrum={int(spectrum)}", f"wavecode_{n}_bUseDots=0", f"wavecode_{n}_bDrawThick={int(thick)}",
           f"wavecode_{n}_bAdditive=0", f"wavecode_{n}_scaling=1.0", f"wavecode_{n}_smoothing=0.0",
           f"wavecode_{n}_r=1.0", f"wavecode_{n}_g=1.0", f"wavecode_{n}_b=1.0", f"wavecode_{n}_a=1.0"]
    out += [f"wave_{n}_per_point{i}={line}" for i, line in enumerate(point.split("\n"), 1)]
    return "\n".join(out)


def waves():
    # Wave 0: the spectrum's first bins, both sides, for the per-frame code of the next frame; not drawn.
    out = [wavecode(0, 512, True, """i = int(sample*511 + 0.5);
gmegabuf(1000 + min(i, 40)) = (abs(value1) + abs(value2))*0.5;
a = 0;""")]
    # Waves 1 and 2: each ring's 40 heights in a row of grey; nothing between rows.
    for w, (first, count) in enumerate(WAVE_RINGS, 1):
        samples = count*PASS
        out.append(wavecode(w, samples, False, f"""j = int(sample*{samples - 1} + 0.5);
pass = int(j/{PASS}); c = j - pass*{PASS};
ring = {first} + pass;
q = max(min(c - 1, 79), 0); k = int(q/2);
x = {ROW_X} + (k + 0.15 + 0.7*(q%2))/40*{ROW_W};
y = {ROW_Y} + (ring - 3.5)*{ROW_DY};
v = if(equal(ring, 8), 1, gmegabuf(3000 + ring*40 + k));
r = v; g = v; b = v;
a = below(0, c)*below(c, {PASS - 1});""", thick=False))
    return "\n".join(out)


LIB = """
// One ring laid under what is already there: its colour, glowing a little past its edge.
float4 ring(float4 under, float3 tint, float edge, float far) {
  float blur = 0.0115;
  float glow = 1 - smoothstep(-2*blur, 2*blur, far - edge);
  float a = 1 - (1 - glow)*(1 - saturate((edge - far)*texsize.y + 0.5));
  return float4(tint, 1)*a + under*(1 - a);
}
// What row s holds at point k, as waves 1 and 2 drew it: a custom wave's y counts from the bottom, its points are
// stretched with the screen, and a line may land on the pixel row next to the one asked for.
float row(float s, float k) {
  float2 stretch = float2(max(1, texsize.y*texsize.z), max(1, texsize.x*texsize.w));
  float x = 0.5 + (0.3 + (k + 0.5)/40*0.4 - 0.5)*stretch.x;
  float y = (floor((0.5 - (s - 3.5)*0.014*stretch.y)*texsize.y) + 0.5)*texsize.w;
  float v = tex2D(sampler_fc_main, float2(x, y)).x;
  v = max(v, tex2D(sampler_fc_main, float2(x, y - texsize.w)).x);
  return max(v, tex2D(sampler_fc_main, float2(x, y + texsize.w)).x);
}
float point(float s, float k) { return row(s, k)/max(row(8, 20), 0.01); }
// How far ring s reaches at t (0 at the top of the circle, 1 at its foot): js.nation's curve, quadratic pieces through
// the middles between its points.
float reach(float s, float t) {
  float u = t*39;
  float i = clamp(floor(u + 0.5), 1, 38);
  float f = saturate(u - i + 0.5);
  float h = 0.5*(1 - f)*(1 - f)*point(s, i - 1) + (0.5 + f - f*f)*point(s, i) + 0.5*f*f*point(s, i + 1);
  return h*0.35*1.15;
}
// js.nation's particle picture: a solid dot with a soft halo; d is the distance in tenths of its size.
float sprite(float d) {
  if (d < 3) return 1;
  if (d < 4) return 1 - 0.25*(d - 3);
  return 0.75*exp(-(d - 4)*0.72)*saturate(10 - d);
}
"""

# Particles flying from the circle toward the eye, the left half mirroring the right (as viz/Specks.kt: they leave
# the middle, each on its own line, and grow as they come close); the rings; the emblem, worked out once.
FRONT = """
  if (far > disc) {
    float2 p = float2(abs(x0), uv.y - SPECKS_Y);
    float turn0 = atan2(-p.y, p.x)/3.14159*64 + 32;
    for (int side = -1; side < 2; side++) {
      float sector = floor(turn0) + float(side);
      for (int k = 0; k < 6; k++) {
        float id = sector*6.0 + float(k);
        float h1 = frac(sin(id*12.9898 + 1.3)*43758.5453);
        float speed = 1.1 + 0.35*frac(sin(id*78.233 + 4.1)*24634.6345);
        float life = q7*speed/200 + frac(sin(id*39.425 + 2.7)*14375.8547);
        float n = floor(life);
        float z = frac(life)*200;
        float h2 = frac(sin((id + n*101)*91.7 + 7.3)*31718.927);
        float h3 = frac(sin((id + n*57)*17.31 + 1.9)*21876.233);
        float theta = ((sector + h2)/64 - 0.5)*3.14159;
        float r = 10 + 110*h3;
        float away = 200 - z;
        float2 spot = r*z/(200*away*0.8284)*float2(cos(theta), -sin(theta));
        float size = clamp(100*(8 + 5*h1)/away/2160, 0.0030, 0.0926);
        float strength = frac(h1*7.31)*step(1, away)*step(0.02, frac(h1*7.31));
        float a = strength*sprite(length(p - spot)/size*10);
        col = col*(1 - a) + a;
      }
    }
    float t = abs(atan2(at.x, -at.y))*0.318310;
    float4 rings = float4(0, 0, 0, 0);
    rings = ring(rings, float3(0, 1, 0), R + reach(7, t), far);
    rings = ring(rings, float3(0.2, 0.8, 1), R + reach(6, t), far);
    rings = ring(rings, float3(0, 0, 1), R + reach(5, t), far);
    rings = ring(rings, float3(0.2, 0.2, 0.6), R + reach(4, t), far);
    rings = ring(rings, float3(1, 0.4, 1), R + reach(3, t), far);
    rings = ring(rings, float3(1, 0, 0), R + reach(2, t), far);
    rings = ring(rings, float3(1, 1, 0), R + reach(1, t), far);
    rings = ring(rings, float3(1, 1, 1), R + reach(0, t), far);
    col = col*(1 - rings.w) + rings.xyz;
  }
  // The emblem, its disc leaving a white rim.
  if (far < disc + 0.003) {
    float face = logo((at/(2*disc) + 0.5)*1024.0, disc*texsize.y/512.0);
    col = lerp(col, face, saturate((disc - far)*texsize.y + 0.5));
  }
  ret = saturate(col);"""

SPECKS_Y = 0.365


def body():
    text = song.SUNSET_BODY.replace("q5", "q1")
    # Behind the disc nothing is seen: no sky to work out there. x0 is across before the waves bend it.
    start = text.index("  // Behind the app's disc")
    after = text.index("  float e = hor - uv.y;")
    text = (text[:start] + f"""  float x0 = x;
  float2 at = float2(x0 - q2, uv.y - {SPECKS_Y} - q3);
  float far = length(at);
  float R = (0.2222 + 0.0556*q1)*1.15;
  float disc = R*0.94;
  col = float3(0, 0, 0);
  if (far > disc - 0.003) {{
""" + text[after:])
    # No words: what goes over the sea is the preset's own.
    words = text.index("  // The circle and the particles are the app's")
    text = text[:words] + "  }\n" + FRONT.replace("SPECKS_Y", str(SPECKS_Y)).strip("\n")
    # "lit" is a function's name in HLSL.
    for old, new in (("float3 lit =", "float3 sunlit ="), ("float3 dim =", "float3 shade ="),
                     ("lerp(dim, lit, rim)", "lerp(shade, sunlit, rim)")):
        assert text.count(old) == 1, old
        text = text.replace(old, new)
    for left in ("q2*", "q4", "q5", "song"):
        assert left not in text.split("float x0")[1].split("  }\n  if (far > disc)")[0], left
    return text


def main(out):
    os.makedirs(out, exist_ok=True)
    here = os.path.dirname(os.path.abspath(__file__))
    logo, edges = nation_logo.hlsl(os.path.join(here, "../app/src/main/assets/emblem/beenation.png"))
    frame = frame_code()
    lib = song.SUNSET_LIB.replace("q5", "q1")
    comp = song.shader_with(lib + LIB + logo, "comp", ["noise_lq"], body())
    with open(os.path.join(out, NAME + ".milk"), "w") as f:
        f.write(HEAD + frame + "\n" + waves() + "\n" + song.STORY_WARP + "\n" + comp + "\n")
    size = sum(len(line) + 1 for line in comp.split("\n"))
    print(f"{edges} edges, comp shader {size} characters")


if __name__ == "__main__":
    main(sys.argv[1])
