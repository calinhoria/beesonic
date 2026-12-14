#version 300 es
// The room's surfaces. KIND says what a surface is:
//   0 lit   1 leaf   2 bulb   3 glow   4 the night outside   5 the cover   6 fire   7 charcoal heap   8 firebox
//   9 halo  10 candle flame  11 shiny  12 wax  13 lump of charcoal  14 fir needles  15 lying snow
// The fire, the charcoal's glow, the firebox, the bulbs' patterns and the snow are the MilkDrop preset's own
// (tools/now_presets.py, XMAS_BODY), worked out at the places on the painting they have there.
// The app builds this once for each sort of surface (Room.kt), with KIND fixed so that a plain wall carries none of the
// fire's or the snow's code: that decides the frame rate. SOLID: its picture has no holes (no discard, so the GPU skips
// what is hidden). NOFLOOR: it does not mirror the room. LITE: half precision. With nothing defined (the web preview)
// it is one shader for everything.
#ifdef LITE
precision mediump float;
#else
precision highp float;
#endif
precision highp int;
uniform sampler2D picture;
uniform sampler2D noise;
uniform sampler2D lightmap;   // the flat surfaces' baked light (tools/room_bake.cpp)
uniform highp float time;
#ifdef KIND
const int kind = KIND;
#else
uniform int kind;
#endif
uniform highp vec3 eye;
uniform vec4 beat;       // the lights' clock: steps, pattern (0-5), a beat's flash, the sweep
in highp vec3 at;
in highp vec3 n;
in highp vec2 uv;
in highp vec4 lit;
out vec4 colour;

float hash(vec2 p) { return fract(sin(dot(p, vec2(12.9898, 78.233)))*43758.5453); }
float flick() { return 0.09*sin(time*5.1) + 0.06*sin(time*8.3 + 1.7) + 0.035*sin(time*13.7 + 0.6); }
// The place on the painting a point of the room has, in screen heights (the eye and lens of tools/room_pack.py).
vec2 painted(vec3 w) {
  float s = 1278.0/(4.0 - w.z);
  return vec2(768.0 + w.x*s, 480.0 - (w.y - 0.86)*s)/864.0;
}
float turb(vec2 c) { return texture(noise, c).r*0.66 + texture(noise, c*2.31 + 0.37).g*0.34; }

// A tongue of flame: a soft teardrop that grows, shrinks and sways at its own pace.
float tongue(vec2 p, float x, float base, float w, float h, float power, float fa, float fb, float pa, float pb) {
  float a = sin(time*fa + pa);
  float b = sin(time*fb + pb);
  float up = (base - p.y)/(h*1.55*(1.0 + 0.22*a + 0.14*b));
  float wide = w*1.18*clamp(1.0 - 0.80*clamp(up, 0.0, 1.0), 0.08, 1.0);
  float d = (p.x - x - 0.010*a*clamp(up, 0.0, 1.0))/wide;
  return power*(1.0 + 0.10*b)*exp(-d*d*1.7)*smoothstep(1.15, 0.15, up)*smoothstep(-0.22, 0.06, up);
}
// Heat of the tongues at p, bent by slow eddies and torn by quicker ones, both rising.
float fire(vec2 p, vec2 eddy, bool front) {
  float lift = clamp(((front ? 0.908 : 0.875) - p.y)/0.14, 0.0, 1.3);
  vec2 q = p + eddy*vec2(0.085*(0.20 + lift), 0.055*(0.2 + lift));
  float heat = 0.0;
  if (front) {
    heat += tongue(q, 0.866, 0.872, 0.020, 0.040, 0.85, 5.04, 5.80, 6.9, 15.3);
    heat += tongue(q, 0.942, 0.874, 0.017, 0.032, 0.75, 5.62, 6.63, 9.2, 20.4);
  } else {
    heat += tongue(q, 0.838, 0.838, 0.026, 0.058, 1.05, 3.30, 5.80, 0.0, 0.0);
    heat += tongue(q, 0.903, 0.806, 0.033, 0.082, 1.15, 3.88, 6.63, 2.3, 5.1);
    heat += tongue(q, 0.968, 0.836, 0.024, 0.062, 1.00, 4.46, 7.46, 4.6, 10.2);
    heat += tongue(q, 0.870, 0.850, 0.018, 0.070, 0.80, 4.90, 6.30, 1.4, 3.3);
    heat += tongue(q, 0.936, 0.846, 0.018, 0.064, 0.80, 3.60, 7.10, 3.9, 8.8);
  }
  float big = turb(q*vec2(1.15, 0.36) + vec2(0.0, time*0.230)) - 0.5;
  float small = turb(q*vec2(2.30, 0.76) + vec2(0.23, time*0.540)) - 0.5;
  return clamp(heat*1.45*clamp(1.0 + (big*2.6 + small*1.8)*((front ? 0.75 : 0.35) + lift), 0.0, 2.3), 0.0, 1.6);
}
// Fire's colour by how much heat there is: dark red at the thin edges, pale only where tongues pile up.
vec3 blaze(float h) {
  vec3 c = mix(vec3(0.0), vec3(0.30, 0.02, 0.0), clamp(h/0.10, 0.0, 1.0));
  c = mix(c, vec3(0.80, 0.14, 0.0), clamp((h - 0.10)/0.16, 0.0, 1.0));
  c = mix(c, vec3(1.0, 0.38, 0.01), clamp((h - 0.26)/0.20, 0.0, 1.0));
  c = mix(c, vec3(1.0, 0.62, 0.07), clamp((h - 0.46)/0.24, 0.0, 1.0));
  c = mix(c, vec3(1.0, 0.82, 0.26), clamp((h - 0.70)/0.28, 0.0, 1.0));
  return mix(c, vec3(1.0, 0.95, 0.66), clamp((h - 0.98)/0.47, 0.0, 1.0));
}
// Sparks leaving the fire, swaying as they climb.
float sparks(vec2 p) {
  vec2 q = p;
  q.x += 0.012*sin(p.y*31.0 + time*1.9) + 0.006*sin(p.y*73.0 - time*2.7);
  float column = floor(q.x/0.026);
  vec2 h = vec2(hash(vec2(column, 7.0)), hash(vec2(7.0, column)));
  q.y += time*(0.055 + 0.105*h.x) + h.y*5.0;
  vec2 cell = vec2(0.026, 0.085);
  vec2 id = floor(q/cell);
  vec2 r = vec2(hash(id + 31.0), hash(id.yx + 113.0));
  vec2 d = q - (id + 0.25 + 0.5*r)*cell;
  return smoothstep(0.0036, 0.0006, length(d*vec2(1.0, 0.55)))*step(0.55, r.y)*(0.55 + 0.45*sin(time*9.0 + r.x*40.0));
}
// One depth of snow. Each column falls at its own speed, the wind sways them all, and each flake wanders in its cell.
float snow(vec2 p, float cell, float fall, float size, float seed) {
  vec2 q = p;
  q.x += 0.022*sin(time*0.17 + seed) + 0.009*sin(time*0.43 + p.y*11.0 + seed*2.0) + time*fall*0.12*sin(seed*2.3);
  float column = floor(q.x/cell);
  vec2 h = vec2(hash(vec2(column, seed*17.0)), hash(vec2(seed*17.0, column)));
  q.y -= time*fall*(0.65 + 0.7*h.x) + h.y*3.0;
  vec2 id = floor(q/cell);
  vec2 r = vec2(hash(id + seed*53.0), hash(id.yx + seed*91.0));
  vec2 spot = 0.30 + 0.40*r + 0.14*vec2(sin(time*(0.7 + r.x) + r.y*40.0), cos(time*(0.5 + r.y) + r.x*40.0));
  float wide = size*(0.6 + 0.8*r.x);
  return smoothstep(wide, wide*0.25, length(q - (id + spot)*cell))*step(0.25, r.y);
}
vec3 bulbcolour(float k) {
  if (k < 0.5) return vec3(1.0, 0.13, 0.08);
  if (k < 1.5) return vec3(0.10, 1.0, 0.22);
  if (k < 2.5) return vec3(0.16, 0.42, 1.0);
  if (k < 3.5) return vec3(1.0, 0.64, 0.06);
  return vec3(1.0, 0.20, 0.72);
}
// How lit a bulb is: its number along the strings, its colour, and where it hangs.
float bulblight(float number, float k, vec2 p) {
  float own = fract(sin(number*12.9898)*437.585), on = 0.10, pattern = beat.y;
  if (pattern < 0.5) on += step(fract((number + beat.x)/3.0), 0.2);
  else if (pattern < 1.5) on += exp(-pow(((0.80 - p.y)/0.72 - fract(beat.w*0.9)*1.3 + 0.15)*4.5, 2.0));
  else if (pattern < 2.5) on += step(abs(k - floor(fract(beat.x/5.0)*5.0 + 0.5)), 0.4) + 0.6*step(abs(k - floor(fract((beat.x + 2.0)/5.0)*5.0 + 0.5)), 0.4);
  else if (pattern < 3.5) on += smoothstep(0.1, 1.0, sin(beat.w*(9.0 + 11.0*own) + own*40.0));
  else if (pattern < 4.5) on += smoothstep(0.1, 0.9, sin((p.x*1.2 + p.y*1.7)*11.0 - beat.w*11.0));
  else on += step(fract((number + beat.x)/2.0), 0.25);
  return clamp(on + 0.30*beat.z, 0.0, 1.0);
}

// Film's curve: deep shadows stay, bright things roll off softly.
vec3 film(vec3 c) { return clamp((c*(2.51*c + 0.03))/(c*(2.43*c + 0.59) + 0.14), 0.0, 1.0); }
vec3 shine(vec3 k, vec3 v, vec3 where, vec3 light, float sharp) {
  return light*pow(max(dot(reflect(-normalize(where - at), k), v), 0.0), sharp);
}

// The polished boards mirror the room's bright things: the fire's mouth, the cream front round it, the windows and the
// lit tree, found along the mirrored ray. Where they are comes from tools/room_pack.py.
float within2(vec2 p, vec2 low, vec2 high, float soft) {
  vec2 d = smoothstep(low - soft, low + soft, p)*(1.0 - smoothstep(high - soft, high + soft, p));
  return d.x*d.y;
}
vec3 floorshine(vec3 v, float burn) {
  vec3 r = reflect(-v, vec3(0.0, 1.0, 0.0));
  vec2 board = vec2(turb(vec2(at.x*1.9, at.z*0.11)), turb(vec2(at.x*0.23 + 0.4, at.z*0.61))) - 0.5;
  r = normalize(r + vec3(board.x*0.05, 0.0, board.y*0.08));
  float grazing = 0.22 + 0.9*pow(1.0 - clamp(r.y, 0.0, 1.0), 3.0);
  vec3 seen = vec3(0.012, 0.005, 0.003);
  if (r.z < -0.01) {
    vec3 hit = at + r*((0.42 - at.z)/r.z);
    float soft = 0.04 + 0.05*max(at.z - 0.6, 0.0);
    seen += vec3(0.20, 0.10, 0.035)*within2(hit.xy, vec2(-1.02, -0.1), vec2(1.08, 1.45), soft)*(0.6 + 0.4*burn);
    seen += vec3(1.5, 0.52, 0.07)*within2(hit.xy, vec2(-0.48, -0.1), vec2(0.54, 0.62), soft*1.6)*burn;
    vec3 wall = at + r*(-at.z/r.z);
    seen += vec3(0.07, 0.17, 0.50)*within2(wall.xy, vec2(1.40, 0.72), vec2(2.29, 2.35), soft*2.0);
  }
  if (r.x > 0.01) {
    vec3 wall = at + r*((2.6 - at.x)/r.x);
    seen += vec3(0.07, 0.17, 0.50)*within2(wall.zy, vec2(3.4, 0.75), vec2(4.6, 2.2), 0.08);
  }
  vec2 to = vec2(-1.39, 0.6) - at.xz;
  float t = dot(to, r.xz)/max(dot(r.xz, r.xz), 0.001);
  if (t > 0.0) {
    float miss = length(to - r.xz*t), h = at.y + r.y*t;
    float tree = smoothstep(0.62, 0.15, miss)*smoothstep(0.10, 0.40, h)*smoothstep(2.1, 1.0, h);
    vec2 cell = floor(vec2(miss*sign(to.x*r.z - to.y*r.x), h)*13.0);
    float lamp = step(0.82, hash(cell));
    seen = mix(seen, vec3(0.010, 0.030, 0.012) + bulbcolour(floor(hash(cell + 3.0)*5.0))*lamp*0.55, tree*0.9);
  }
  return seen*grazing;
}

void main() {
  if (kind == 6 || kind == 7) {
    // In the fire, uv is the place on the painting (the flames) or across the charcoal's picture.
    bool front = n.x > 0.5;
    vec2 p = kind == 7 ? vec2(0.732, 0.786) + uv*vec2(0.340, 0.100) : uv;
    float pulse = turb(p*vec2(0.55, 0.60) + vec2(time*0.010, time*0.022));
    if (kind == 7) {
      // The glowing cracks breathe, each patch at its own pace.
      vec4 coal = texture(picture, uv);
      float ember = clamp((coal.r - coal.b - 0.35)*2.0, 0.0, 1.0);
      colour = vec4(coal.rgb*(0.66 + 0.12*flick() + ember*(1.9*pulse - 0.50))*coal.a, coal.a);
      return;
    }
    vec2 box = abs(p - vec2(0.902, 0.752)) - vec2(0.224, 0.138) + 0.075;
    float inside = smoothstep(0.012, -0.006, length(max(box, 0.0)) + min(max(box.x, box.y), 0.0) - 0.075);
    vec2 eddy = vec2(turb(p*vec2(0.16, 0.10) + vec2(0.0, time*0.052)), turb(p*vec2(0.19, 0.12) + vec2(0.41, time*0.061))) - 0.5;
    if (!front) {
      float heat = fire(p, eddy, false)*inside;
      vec2 middle = (p - vec2(0.902, 0.800))*vec2(11.0, 13.0);
      vec3 body = vec3(0.34, 0.10, 0.008)*exp(-dot(middle, middle))*inside*(0.45 + 0.6*turb(p*vec2(0.3, 0.2) + vec2(0.0, time*0.06)));
      colour = vec4(body*0.8 + blaze(heat)*0.92, smoothstep(0.05, 0.75, heat)*0.75);
    } else {
      float heat = fire(p, eddy, true)*smoothstep(0.894, 0.874, p.y)*inside;      // nothing below the heap
      vec2 hot = (p - vec2(0.902, 0.842))*vec2(9.0, 24.0);
      vec3 c = blaze(heat*0.92)*0.92 + vec3(0.45, 0.13, 0.01)*exp(-dot(hot, hot))*(0.30 + 0.9*pulse);
      c += vec3(1.0, 0.66, 0.22)*sparks(p)*inside*smoothstep(0.68, 0.78, p.y)*smoothstep(0.87, 0.82, p.y)*smoothstep(0.11, 0.04, abs(p.x - 0.902));
      colour = vec4(c, smoothstep(0.10, 0.90, heat)*0.55);
    }
    return;
  }
  if (kind == 9) {
    // A light's halo: it only adds.
    float far = dot(uv, uv);
    float strength = n.y > 4.5 ? 0.34 + 0.6*flick() : 0.80*pow(bulblight(n.x, n.y, painted(at)), 2.0);
    vec3 c = n.y > 4.5 ? vec3(1.0, 0.56, 0.18) : bulbcolour(n.y);
    colour = vec4(c*strength*max(exp(-far*4.5) - 0.012, 0.0), 0.0);
    return;
  }
  if (kind == 10) {
    // A candle's flame, wavering.
    float waver = 0.16*sin(time*8.3 + n.x*20.0) + 0.11*sin(time*14.7 + n.x*47.0);
    vec2 d = vec2(uv.x - waver*uv.y*0.9, uv.y - 0.45);
    float shape = smoothstep(1.0, 0.45, length(d*vec2(1.0 + max(d.y, 0.0)*2.6, 1.9 - waver*0.5)));
    colour = vec4(mix(vec3(1.0, 0.55, 0.12), vec3(1.0, 0.94, 0.70), shape)*shape, shape*0.6);
    return;
  }
  vec4 albedo = texture(picture, uv);
#ifndef SOLID
  if (albedo.a < 0.5) discard;
#endif
  if (kind == 2) {
    float on = bulblight(n.x, n.y, painted(at));
    vec3 c = bulbcolour(n.y);
    colour = vec4(mix(c*0.28, mix(c, vec3(1.0), 0.50), on), 1.0);
    return;
  }
  if (kind == 15) {
    // Lying snow: blue in its shade, bright where the moon and the sky catch it, a glint here and there.
    vec3 k = normalize(n);
    float sky = k.y*0.5 + 0.5;
    vec3 c = mix(vec3(0.30, 0.42, 0.66), vec3(0.88, 0.93, 1.0), sky*sky);
    c += vec3(0.16, 0.09, 0.02)*max(dot(k, normalize(vec3(0.0, 0.6, 1.4) - at)), 0.0);
    c += vec3(0.6)*step(0.985, hash(floor(at.xy*260.0 + at.z*97.0)));
    colour = vec4(c, 1.0);
    return;
  }
  if (kind == 3) { colour = vec4(albedo.rgb*(0.94 + 0.5*flick()), 1.0); return; }
  if (kind == 4) {
    // Outside: the night, with snow falling at three depths.
    vec2 q = vec2(at.x + at.z, -at.y)*0.37;
    float far = snow(q, 0.019, 0.016, 0.0017, 1.0)*0.55 + snow(q + 0.31, 0.027, 0.024, 0.0024, 2.0)*0.7;
    float near = snow(q + 0.13, 0.043, 0.040, 0.0040, 3.0)*0.85 + snow(q + 0.71, 0.071, 0.062, 0.0068, 4.0)*0.75;
    // Frost creeping in from the lower corners and edges of each pane (three across, four up).
    vec2 pane = fract(uv*vec2(3.0, 4.0));
    float side = min(pane.x, 1.0 - pane.x), foot = 1.0 - pane.y;
    float grain = turb(uv*vec2(1.3, 2.3))*0.65 + turb(uv*vec2(5.1, 8.9) + 0.3)*0.35;
    float frost = smoothstep(0.30, 0.0, length(vec2(side*1.1, foot*0.85)) - (grain - 0.5)*0.55)
                + 0.5*smoothstep(0.09, 0.0, min(side, foot) - (grain - 0.5)*0.22);
    vec3 c = mix(albedo.rgb, vec3(0.62, 0.74, 0.96), clamp(frost*(0.45 + 0.75*grain), 0.0, 0.88));
    c += vec3(0.5)*frost*step(0.86, hash(floor(uv*vec2(384.0, 672.0))))*(0.6 + 0.4*sin(time*2.0 + uv.x*90.0));
    colour = vec4(mix(c, vec3(0.90, 0.94, 1.0), clamp(far + near, 0.0, 1.0)), 1.0);
    return;
  }
  if (kind == 8) {
    // The firebox: dark, lit from below.
    float low = exp(-length((painted(at) - vec2(0.902, 0.845))*vec2(2.2, 2.8)));
    colour = vec4(albedo.rgb*(vec3(0.40, 0.26, 0.21) + vec3(0.80, 0.42, 0.14)*low*(1.0 + 0.3*flick())), 1.0);
    return;
  }
  if (kind == 13) {
    float crack = smoothstep(0.62, 0.80, turb(at.xy*1.7 + at.z*0.9))*turb(at.xz*0.8 + vec2(time*0.01, time*0.022));
    colour = vec4(albedo.rgb + vec3(1.0, 0.36, 0.04)*crack*1.5, 1.0);
    return;
  }
  vec3 k = normalize(n);
  vec3 v = normalize(eye - at);
  if (dot(k, v) < 0.0) k = -k;
  if (kind == 5) { colour = vec4(albedo.rgb*(0.92 + 0.3*flick()), 1.0); return; }
  // The baked light: steady, and the fire's, which flickers. Colours are mixed as light (squared), shown rooted.
  vec4 baked = lit;
  if (lit.z < -0.5) { vec4 m = texture(lightmap, lit.xy); baked = m*m*4.0; }
  float burn = max(1.0 + flick()*1.3, 0.0);
  vec3 light = baked.rgb + vec3(1.0, 0.44, 0.13)*baked.a*burn*1.6;
  vec3 base = albedo.rgb*albedo.rgb;
  vec3 c = base*light*1.40;
  if (kind == 14) c = base*light*2.1 + base*vec3(0.01, 0.02, 0.012);
  if (kind == 12) c += vec3(0.55, 0.30, 0.10)*smoothstep(0.0, 0.12, fract(at.y*7.0))*0.55;   // wax glows from its own flame
  if (kind == 11) {
    float near = clamp(dot(light, vec3(0.6)), 0.0, 1.0);
    c += shine(k, v, vec3(0.0, 0.45, 0.75), vec3(1.0, 0.50, 0.16)*burn, 18.0)*near;
    c += shine(k, v, vec3(-0.6, 2.4, 2.6), vec3(1.0, 0.85, 0.62), 48.0)*0.9;
    c += shine(k, v, vec3(2.35, 1.8, 0.8), vec3(0.25, 0.45, 1.0), 24.0)*0.3;
    c += base*light*pow(1.0 - max(dot(k, v), 0.0), 3.0)*1.5;
  }
#ifndef NOFLOOR
  if (at.y < 0.002) c += floorshine(v, burn);
#endif
  // A little colour taken out of the brightest things, or the reds burn flat.
  float grey = dot(c, vec3(0.30, 0.55, 0.15));
  c = mix(c, vec3(grey), 0.14*clamp(grey*3.0, 0.0, 1.0));
  // The painting's evening: everything indoors leans to amber.
  c *= vec3(1.07, 0.93, 0.76);
  colour = vec4(sqrt(film(c)), 1.0);
}
