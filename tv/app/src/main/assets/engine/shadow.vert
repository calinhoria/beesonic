#version 300 es
// Where the lamp sees the still tank, for its shadows: the same light as scene.vert.
layout(location = 0) in vec3 position;
layout(location = 2) in vec2 coord;
out vec2 uv;
void main() {
  uv = coord;
  vec3 L = normalize(vec3(-0.30, 0.90, -0.35));
  vec3 across = normalize(vec3(L.y, -L.x, 0.0));
  vec3 up = cross(across, L);
  vec3 q = position - vec3(0.0, -0.1, 0.8);
  gl_Position = vec4(dot(q, across)/2.1, dot(q, up)/2.1, -dot(q, L)/2.5, 1.0);
}
