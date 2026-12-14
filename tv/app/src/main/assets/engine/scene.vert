#version 300 es
// The still things of the tank and its plants, already in their places (tools/tank_pack.py).
layout(location = 0) in vec3 position;
layout(location = 1) in vec3 normal;
layout(location = 2) in vec2 coord;
uniform vec2 fit;
// 1 for plants, which sway the more the higher they stand over the bed; 0 for what stays put.
uniform float sway;
out vec2 uv;
out vec3 n;
out vec3 at;
out vec3 lamp;
out float bend;
const float EYE = 3.0;
void main() {
  vec3 p = position;
  float side = smoothstep(0.0, 1.0, (abs(p.x) - 0.35)/0.65);
  float bed = -0.455 + 0.075*clamp((p.z + 0.2)/2.0, 0.0, 1.0) + 0.085*side;
  float h = max(p.y - bed - 0.02, 0.0);
  bend = sway*clamp(h*(0.5 + h)*3.0, 0.0, 1.0);
  // The shadow map's place for it: see shadow.vert.
  vec3 L = normalize(vec3(-0.30, 0.90, -0.35));
  vec3 across = normalize(vec3(L.y, -L.x, 0.0));
  vec3 up = cross(across, L);
  vec3 q = position + normal*0.012 - vec3(0.0, -0.1, 0.8);
  lamp = vec3(dot(q, across)/2.1, dot(q, up)/2.1, -dot(q, L)/2.5)*0.5 + 0.5;
  n = normal;
  at = p;
  uv = coord;
  float w = EYE + p.z;
  gl_Position = vec4(p.x*fit.x*EYE, p.y*fit.y*EYE, 1.7619*w - 4.419, w);
}
