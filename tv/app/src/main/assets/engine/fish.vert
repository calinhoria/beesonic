#version 300 es
// A fish: its model (1 long, head at +x) bent by its swimming, turned, and set at its place with perspective.
layout(location = 0) in vec3 position;
layout(location = 1) in vec3 normal;
layout(location = 2) in vec2 coord;
uniform vec2 fit;
// Its middle (x right, y up, z away from us), its length, and its heading: yaw about y, pitch nose up.
uniform vec3 place;
uniform float size;
uniform vec2 yaw;     // cos, sin
uniform vec2 pitch;   // cos, sin
// The swimming wave: how far the tail goes, how many waves along the body, where it is.
uniform vec3 wave;
out vec2 uv;
out vec3 n;
out vec3 at;
const float EYE = 3.0;
void main() {
  vec3 m = position;
  vec3 k = normal;
  float tail = clamp(0.30 - m.x, 0.0, 0.80);
  float angle = m.x*wave.y + wave.z;
  m.z += wave.x*tail*tail*sin(angle);
  float slope = wave.x*(tail*tail*wave.y*cos(angle) - 2.0*tail*sin(angle)*step(0.0, 0.30 - m.x));
  k.x -= slope*k.z;
  m.xy = vec2(m.x*pitch.x - m.y*pitch.y, m.x*pitch.y + m.y*pitch.x);
  k.xy = vec2(k.x*pitch.x - k.y*pitch.y, k.x*pitch.y + k.y*pitch.x);
  // Into (x, depth): the head points along the heading; the side that faced us still faces the same way round.
  vec3 world = vec3(m.x*yaw.x + m.z*yaw.y, m.y, m.x*yaw.y - m.z*yaw.x)*size + place;
  n = normalize(vec3(k.x*yaw.x + k.z*yaw.y, k.y, k.x*yaw.y - k.z*yaw.x));
  at = world;
  uv = coord;
  float w = EYE + world.z;
  gl_Position = vec4(world.x*fit.x*EYE, world.y*fit.y*EYE, 1.7619*w - 4.419, w);
}
