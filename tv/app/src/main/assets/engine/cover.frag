#version 300 es
// The cover in a thin cream frame, with its shadow round it. half_: half the frame's side.
precision highp float;
uniform sampler2D picture;
uniform float half_;
in vec2 at;
out vec4 colour;
void main() {
  vec2 d = abs(at) - half_ + 0.007;
  float edge = length(max(d, 0.0)) + min(max(d.x, d.y), 0.0) - 0.007;
  vec4 shadow = vec4(0.0, 0.0, 0.0, 0.45*exp(-max(edge, 0.0)*45.0));
  float inner = half_ - 0.007;
  vec2 c = at/(inner*2.0) + 0.5;
  vec3 card = vec3(0.86, 0.80, 0.62);
  if (c.x >= 0.0 && c.x <= 1.0 && c.y >= 0.0 && c.y <= 1.0) card = texture(picture, c).rgb;
  colour = mix(shadow, vec4(card, 1.0), smoothstep(0.002, -0.001, edge));
}
