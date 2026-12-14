#version 300 es
// Everything behind the fish in one pass, as the TV's chip can afford only one over the whole screen: the water, the
// waves overhead, the still tank drawn once (finish.frag) with its plants swaying, the waves' light moving over it, the
// fish's shadows on it, and the shafts of light. What changes slowly comes from the grid (sea.vert). Colours are worked
// out at half precision, which the chip does twice as fast; places at full.
precision mediump float;
uniform sampler2D picture;        // the still tank: its colour, and how much of the pixel it covers
uniform sampler2D bends;          // how much each of its pixels sways
uniform highp sampler2D depths;   // its depth
uniform sampler2D ripples;
uniform sampler2D noise;          // 64 smooth random values in a row, repeating
uniform highp float time;
// Each fish: its middle (x, y, z) and length; its heading across the floor (cos, sin); and the part of the screen its
// shadow can fall on (left, top, right, bottom), outside which it is not worked out.
uniform highp vec4 swimmers[5];
uniform highp vec4 reaches[5];
uniform vec2 headings[5];
in highp vec2 p;
in vec3 back;
in vec3 shaftLight;
in highp vec3 rayAt;
in vec2 sway;
in highp vec2 netAt;
in vec2 slope;
in float surfaceNear;
in float surfaceLamp;
out vec4 colour;
const vec3 L = vec3(-0.2967, 0.8900, -0.3461);   // towards the lamp, as in scene.vert

void main() {
  vec3 c = back;

  if (surfaceNear > 0.0) {
    float tilt = slope.x*0.45 + slope.y*0.9;
    float net = texture(ripples, netAt).r;
    vec3 wave = mix(vec3(0.015, 0.16, 0.14), vec3(0.11, 0.42, 0.33), smoothstep(-0.45, 0.35, tilt));
    wave = mix(wave, vec3(0.52, 0.78, 0.58), smoothstep(0.20, 0.62, tilt));
    wave += vec3(1.0, 0.82, 0.38)*surfaceLamp*(0.25 + 1.3*smoothstep(0.15, 0.75, tilt + net*0.5));
    wave += vec3(0.55, 0.75, 0.55)*net*net*0.28;
    c = mix(c, wave, surfaceNear);
  }

  // The still tank over it.
  highp vec2 uv = vec2(p.x/1.7778, 1.0 - p.y);
  uv += texture(bends, uv).r*sway;
  vec4 tank = texture(picture, uv);
  if (tank.a > 0.0) {
    highp float w = 4.419/(1.7619 - (texture(depths, uv).r*2.0 - 1.0));
    highp vec3 at = vec3((p.x - 0.8889)*w/3.0, (0.5 - p.y)*w/3.0, w - 3.0);
    float shade = 0.0;
    // The fish's shadows, on what lies low: each falls away from the lamp, softer the higher the fish.
    if (at.y < -0.12) {
      for (int i = 0; i < 5; i++) {
        highp vec4 r = reaches[i];
        if (p.x < r.x || p.y < r.y || p.x > r.z || p.y > r.w) continue;
        highp vec4 f = swimmers[i];
        float h = f.y - at.y;
        if (h <= 0.0) continue;
        vec2 e = at.xz - (f.xz - L.xz*h/L.y);
        vec2 way = headings[i];
        float along = dot(e, way)/(f.w*0.42 + h*0.10);
        float across = dot(e, vec2(-way.y, way.x))/(f.w*0.15 + h*0.10);
        shade += exp(-(along*along + across*across)*1.6)*0.55/(1.0 + h*1.8);
      }
      shade = min(shade, 0.6);
    }
    vec3 t = tank.rgb*(1.0 - shade);
    // The waves' bright net, drifting.
    highp vec2 q = at.xz*1.25 + vec2(at.y*0.55, at.y*0.3);
    float a = texture(ripples, q + fract(vec2(time*0.031, time*0.022))).r;
    float b = texture(ripples, q*0.81 + fract(vec2(0.37 - time*0.024, 0.11 + time*0.018))).r;
    float clear = 1.0 - clamp((at.z - 0.15)*0.40, 0.0, 0.78);
    t += (tank.rgb*1.3 + 0.02)*vec3(1.0, 0.90, 0.52)*(min(a, b) + a*b*0.6)*clear*(1.0 - shade*1.5);
    c = mix(c, t, tank.a);
  }

  float shaft = smoothstep(0.42, 0.92, texture(noise, vec2(rayAt.x, 0.5)).r*0.60 + texture(noise, vec2(rayAt.y, 0.5)).r*0.30
                                     + texture(noise, vec2(rayAt.z, 0.5)).r*0.18);
  c += shaftLight*shaft;
  colour = vec4(c, 1.0);
}
