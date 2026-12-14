#version 300 es
// A premultiplied picture (HIDDEN: behind the tank's plants where they are nearer); wiggle bends its tail (right) end, mirror turns it to face the other way (and thins it).
precision highp float;
uniform sampler2D picture;
uniform float wiggle;
uniform float mirror;
in vec2 uv;
out vec4 colour;
#ifdef HIDDEN
uniform float time;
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
#endif
void main() {
  vec2 t = uv;
  t.x = (t.x - 0.5)/mirror + 0.5;
  t.y += sin(t.x*5.0 - wiggle)*0.09*clamp(t.x - 0.35, 0.0, 1.0)*step(0.001, abs(wiggle));
  if (t.x < 0.0 || t.x > 1.0 || t.y < 0.0 || t.y > 1.0) discard;
  colour = texture(picture, t);
#ifdef HIDDEN
  colour *= seen(time);
#endif
}
