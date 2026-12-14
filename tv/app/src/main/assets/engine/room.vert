#version 300 es
// The Christmas room (tools/room_pack.py), seen from wherever the camera is. A light's halo and a candle's flame are
// four corners in one place, opened out here to face the eye; for those [normal] holds (number, colour, size).
layout(location = 0) in vec3 position;
layout(location = 1) in vec3 normal;
layout(location = 2) in vec2 uvIn;
layout(location = 3) in vec4 litIn;   // baked light, or (place in the light map, -1)
uniform mat4 view;
uniform vec2 spread;     // how much of the screen a metre takes, across and up, one metre off
uniform int kind;
out vec3 at;
out vec3 n;
out vec2 uv;
out vec4 lit;
void main() {
  at = position;
  n = normal;
  uv = uvIn;
  lit = litIn;
  gl_Position = view*vec4(position, 1.0);
  if (kind == 9) gl_Position.xy += uvIn*normal.z*spread;                              // a halo
  if (kind == 10) gl_Position.xy += uvIn*vec2(normal.z*0.30, normal.z)*spread;        // a candle's flame
}
