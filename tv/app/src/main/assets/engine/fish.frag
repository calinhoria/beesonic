#version 300 es
// Colours at half precision, which the TV's chip does twice as fast; places at full.
precision mediump float;
uniform sampler2D skin;
uniform sampler2D ripples;
uniform highp float time;
in highp vec2 uv;
in vec3 n;
in highp vec3 at;
out vec4 colour;
// The still tank hides what is behind it: its depth, at the place the sea pass (sea.frag) shows it, plants swaying.
uniform highp sampler2D depths;
uniform sampler2D bends;
uniform highp vec2 screen;
uniform highp vec2 fit;
float seen(highp float time) {
  highp vec2 ndc = gl_FragCoord.xy/screen*2.0 - 1.0;
  highp vec2 q = vec2(ndc.x/fit.x + 0.8889, 0.5 - ndc.y/fit.y);
  highp vec2 uv = vec2(q.x/1.7778, 1.0 - q.y);
  float bend = texture(bends, uv).r;
  uv += bend*vec2(0.0050*sin(time*0.9 + q.x*13.0 + q.y*9.0) + 0.0016*sin(time*2.1 + q.x*37.0 + q.y*23.0),
                  0.0022*sin(time*0.7 + q.x*19.0));
  // Once a pixel: four reads cost the chip too much, and the screen's own samples smooth the fish's outline.
  return texture(depths, uv).r > gl_FragCoord.z ? 1.0 : 0.0;
}
// The same as sea.vert's.
vec3 water(float y) { return mix(vec3(0.075, 0.385, 0.330), vec3(0.008, 0.130, 0.125), smoothstep(0.0, 0.85, y)); }
void main() {
  float shown = seen(time);
  // Not thrown away when hidden, only made clear: a shader that may throw pixels away stops the chip from skipping
  // those hidden behind a nearer fish.
  vec3 albedo = texture(skin, uv).rgb;
  // Towards us. Fins are thin: whichever side we see is lit as the front.
  vec3 eye = normalize(vec3(-at.x, -at.y, -3.0 - at.z));
  vec3 k = normalize(n);
  if (dot(k, eye) < 0.0) k = -k;
  // Light from the lamp above and to the left, the water's green from all round.
  vec3 sun = normalize(vec3(-0.30, 0.85, -0.45));
  float up = k.y*0.5 + 0.5;
  vec3 light = mix(vec3(0.34, 0.50, 0.40), vec3(0.95, 0.93, 0.78), up) + vec3(0.42, 0.38, 0.24)*max(dot(k, sun), 0.0);
  vec3 c = albedo*light*0.88;
  highp vec2 q = at.xz*1.25 + vec2(at.y*0.55, at.y*0.3);
  float a = texture(ripples, q + fract(vec2(time*0.031, time*0.022))).r;
  float b = texture(ripples, q*0.81 + fract(vec2(0.37 - time*0.024, 0.11 + time*0.018))).r;
  c += albedo*vec3(1.0, 0.90, 0.55)*(min(a, b) + a*b*0.6)*max(k.y*0.8 + 0.2, 0.0)*1.1;
  float rim = 1.0 - max(dot(k, eye), 0.0);
  c += vec3(0.45, 0.65, 0.40)*rim*rim*rim*0.30;
  c += vec3(1.0, 0.95, 0.80)*pow(max(dot(reflect(-sun, k), eye), 0.0), 24.0)*0.22;
  // Farther off, more water between.
  c = mix(c, water(0.5 - at.y*3.0/(3.0 + at.z)), clamp(0.10 + at.z*0.45, 0.0, 0.50));
  colour = vec4(c*shown, shown);
}
