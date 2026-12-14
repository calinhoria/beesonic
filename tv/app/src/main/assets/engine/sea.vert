#version 300 es
// The sea pass's grid (Aquarium.seaGrid): what changes slowly across the screen is worked out at its points and
// blended between, a few thousand times a frame instead of once a pixel. sea.frag does the rest.
layout(location = 0) in vec2 corner;
uniform vec2 fit;
uniform float time;
out vec2 p;               // the design's place: x 0..1.7778, y 0..1 from the top
out vec3 back;            // the water, lit by the lamp, with its slow clouds
out vec3 shaftLight;      // the light shafts' colour here, faded and wavering; their pattern is per pixel
out vec3 rayAt;           // where the three layers of the shafts' pattern are read (noise texture)
out vec2 sway;            // how far the plants here move, at full bend
out vec2 netAt;           // where the waves overhead are read (ripples texture)
out vec2 slope;           // the slope of the waves overhead
out float surfaceNear;    // how much of them is seen: 0 below them and far off
out float surfaceLamp;    // the lamp through them
const float EYE = 3.0;

vec3 water(float y) { return mix(vec3(0.075, 0.385, 0.330), vec3(0.008, 0.130, 0.125), smoothstep(0.0, 0.85, y)); }

void main() {
  p = vec2(corner.x/fit.x + 0.8889, 0.5 - corner.y/fit.y);
  gl_Position = vec4(corner, 0.0, 1.0);

  back = water(p.y);
  vec2 d = (p - vec2(0.99, -0.05))*vec2(0.9, 1.5);
  back += vec3(0.11, 0.15, 0.07)*exp(-dot(d, d)*2.2);
  back *= 1.0 + 0.07*sin(p.x*3.1 + time*0.07 + sin(p.y*4.0 - time*0.05))*sin(p.y*2.7 + time*0.04);

  // The waves overhead: where the line of sight meets the surface, 0.575 up. Past 2.55 deep they are lost.
  vec2 s = vec2(p.x - 0.8889, 0.5 - p.y);
  float t = 0.575/max(s.y, 0.30);
  vec2 at = vec2(s.x*t, EYE*t - EYE);
  slope = vec2( 0.80, 0.60)*cos(dot(at, vec2( 0.80, 0.60))*9.0  + time*1.3)*0.34
        + vec2(-0.55, 0.83)*cos(dot(at, vec2(-0.55, 0.83))*14.0 + time*1.7)*0.28
        + vec2( 0.20,-0.98)*cos(dot(at, vec2( 0.20,-0.98))*23.0 + time*2.3)*0.22
        + vec2(-0.96,-0.28)*cos(dot(at, vec2(-0.96,-0.28))*37.0 + time*3.1)*0.16;
  netAt = at*0.55 + slope*0.035 + vec2(fract(time*0.012), 0.0);
  surfaceNear = s.y > 0.30 ? 1.0 - smoothstep(1.3, 2.55, at.y) : 0.0;
  vec2 l = (at - vec2(0.1, 0.8))*vec2(0.75, 0.9);
  surfaceLamp = exp(-dot(l, l)*1.1);

  // The plants' sway (fish.frag and sprite.frag work it out the same, per pixel).
  sway = vec2(0.0050*sin(time*0.9 + p.x*13.0 + p.y*9.0) + 0.0016*sin(time*2.1 + p.x*37.0 + p.y*23.0),
              0.0022*sin(time*0.7 + p.x*19.0));

  // Shafts of light from a lamp above the screen, brightest under the surface, each wavering along its length.
  vec2 r = p - vec2(1.02, -0.70);
  float angle = atan(r.x, r.y);
  rayAt = (vec3(angle*11.0 + time*0.16 + 3.0, angle*31.0 - time*0.27, angle*67.0 + time*0.41 + 17.0) + 0.5)/64.0;
  float fall = pow(clamp(1.0 - p.y/1.05, 0.0, 1.0), 1.4);
  float waver = 0.85 + 0.15*sin(length(r)*19.0 - time*1.1 + angle*23.0);
  shaftLight = vec3(0.26, 0.31, 0.17)*fall*waver*(1.0 - 0.45*smoothstep(0.3, 1.0, abs(angle)));
}
