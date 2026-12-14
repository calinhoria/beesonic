#version 300 es
// The painting over the whole screen. uv runs over the design's 16:9 (x 0..1.7778, y 0..1 from the top).
layout(location = 0) in vec2 corner;
uniform vec2 fit;
out vec2 p;
void main() {
  p = vec2(corner.x/fit.x + 0.8889, 0.5 - corner.y/fit.y);
  gl_Position = vec4(corner, 0.0, 1.0);
}
