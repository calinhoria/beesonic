#version 300 es
precision highp float;
uniform sampler2D skin;
uniform highp sampler2DShadow shadows;
// 1 for leaves, which let light through.
uniform float leaf;
in vec2 uv;
in vec3 n;
in vec3 at;
in vec3 lamp;
in float bend;
out vec4 colour;
// The same as sea.vert's.
vec3 water(float y) { return mix(vec3(0.075, 0.385, 0.330), vec3(0.008, 0.130, 0.125), smoothstep(0.0, 0.85, y)); }
void main() {
  vec4 picture = texture(skin, uv);
#ifdef CUT
  // A scanned leaf: its shape is in the picture's mask, the colours already weighed by it.
  if (picture.a < 0.50) discard;
  picture.rgb /= picture.a;
#endif
  vec3 albedo = picture.rgb;
  vec3 eye = normalize(vec3(-at.x, -at.y, -3.0 - at.z));
  vec3 k = normalize(n);
  if (leaf > 0.5 && dot(k, eye) < 0.0) k = -k;
  vec3 L = normalize(vec3(-0.30, 0.90, -0.35));
  // Soft edged: it is worked out once.
  float seen = 0.0;
  for (int x = -1; x <= 1; x++)
    for (int y = -1; y <= 1; y++)
      seen += texture(shadows, vec3(lamp.xy + vec2(float(x), float(y))*0.0011, lamp.z - 0.004));
  float lit = 0.25 + 0.75*seen/9.0;
  float sun = max(dot(k, L), 0.0);
  sun = mix(sun, max(sun, abs(dot(k, L))*0.75 + 0.12), leaf);
  float above = k.y*0.5 + 0.5;
  vec3 light = mix(vec3(0.20, 0.36, 0.32), vec3(0.62, 0.74, 0.52), above) + vec3(1.05, 0.92, 0.58)*sun*lit;
  vec3 c = albedo*light;
  float rim = 1.0 - abs(dot(k, eye));
  c += vec3(0.20, 0.42, 0.26)*rim*rim*rim*0.22;
  // Farther off, more water between.
  float haze = clamp((at.z - 0.15)*0.40, 0.0, 0.78);
  c = mix(c, water(0.5 - at.y*3.0/(3.0 + at.z)), haze);
  colour = vec4(c, bend);
}
