#version 300 es
// A rectangle in design units: its middle, half its size, turned by (cos, sin). at: from the middle, in design units.
layout(location = 0) in vec2 corner;
uniform vec2 fit;
uniform vec2 centre;
uniform vec2 extent;
uniform vec2 turn;
// Its depth, for what the plants may hide (0: on top of everything drawn without depth).
uniform float deep;
out vec2 at;
out vec2 uv;
void main() {
  at = corner*extent;
  uv = corner*0.5 + 0.5;
  vec2 q = centre + vec2(at.x*turn.x - at.y*turn.y, at.x*turn.y + at.y*turn.x);
  gl_Position = vec4((q.x - 0.8889)*fit.x, (0.5 - q.y)*fit.y, deep, 1.0);
}
