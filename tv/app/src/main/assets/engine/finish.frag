#version 300 es
// Once, after the still tank is drawn (scene.frag): what lies far off is blurred like a lens would, every edge is
// smoothed by how much of the pixel it covers, and how much each pixel sways is kept apart.
precision highp float;
uniform sampler2D raw;            // colour, and how much it sways
uniform highp sampler2D rawDepth;
uniform vec2 texel;
in vec2 p;
layout(location = 0) out vec4 picture;
layout(location = 1) out vec4 bend;
float deepOf(float d) { return d < 0.99999 ? 4.419/(1.7619 - (d*2.0 - 1.0)) - 3.0 : 9.0; }
void main() {
  vec2 uv = vec2(p.x/1.7778, 1.0 - p.y);
  float z = deepOf(texture(rawDepth, uv).r);
  // In pixels of this picture (twice the TV's): nothing near, up to 7 far back and round what is far.
  float radius = max(7.0*smoothstep(0.9, 2.3, min(z, 2.4)), 0.75);
  vec3 sum = vec3(0.0);
  float covered = 0.0, sway = 0.0, n = 0.0;
  for (int i = 0; i < 16; i++) {
    float f = (float(i) + 0.5)/16.0;
    float a = float(i)*2.39996;
    vec2 at = uv + vec2(cos(a), sin(a))*radius*sqrt(f)*texel;
    float zt = deepOf(texture(rawDepth, at).r);
    // Something near stays sharp: it does not spread over what is behind it.
    if (zt < 1.0 && zt < z - 0.35) continue;
    vec4 s = texture(raw, at);
    float in_ = zt < 9.0 ? 1.0 : 0.0;
    sum += s.rgb*in_;
    sway += s.a*in_;
    covered += in_;
    n += 1.0;
  }
  picture = vec4(covered > 0.0 ? sum/covered : vec3(0.0), covered/max(n, 1.0));
  bend = vec4(covered > 0.0 ? sway/covered : 0.0);
}
