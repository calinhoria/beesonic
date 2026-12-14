#version 300 es
precision mediump float;
uniform sampler2D skin;
in vec2 uv;
void main() {
#ifdef CUT
  if (texture(skin, uv).a < 0.4) discard;
#endif
}
