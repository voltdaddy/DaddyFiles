// Files on their way over Wi-Fi: a wave of plasma from two hands to the other device, and a ball of it between the palms while they rest.
// The same text runs on the phone (Wave.kt, as AGSL) and on the PC (wave.ts, as GLSL). Each adds its own beginning and end.
// All lengths in dp. `at` is the middle of the ball, `tip` the point of the wave, `tail` where it ends when it has been cut off,
// `T` the time, `F` how far the current has run: that depends on how fast the files go.
uniform vec2 size;
uniform vec2 at;
uniform float flip;
uniform float T;
uniform float F;
uniform float tip;
uniform float tail;
uniform float half_;
uniform float ball;
uniform float fired;
uniform float life;
uniform float arcs;
uniform float pull;
uniform float flash;
uniform float night;
float hash(vec2 p) { p = fract(p * vec2(123.34, 456.21)); p += dot(p, p + 45.32); return fract(p.x * p.y); }
// Only whole numbers below 289 go into this, so every graphics chip gets exactly the same, and no edges show between the cells.
vec4 mixed(vec4 x) { x = (x * 34. + 1.) * x; return x - floor(x * (1. / 289.)) * 289.; }
float noise(vec2 p) {
  vec2 i = floor(p), f = p - i; f = f * f * f * (f * (f * 6. - 15.) + 10.);
  vec4 c = vec4(i, i + 1.); c = c - floor(c * (1. / 289.)) * 289.;
  vec4 h = mixed(mixed(vec4(c.x, c.z, c.x, c.z)) + vec4(c.y, c.y, c.w, c.w)) * (1. / 288.);
  return mix(mix(h.x, h.y, f.x), mix(h.z, h.w, f.x), f.y);
}
float fbm(vec2 p) { float s = 0., a = .5; for (int i = 0; i < 4; i++) { s += a * noise(p); p = mat2(1.6, 1.2, -1.2, 1.6) * p + 3.1; a *= .5; } return s / .9375; }
// The strands of a current: thin and bright where the noise crosses its middle.
float strands(vec2 p, float thin) { return pow(1. - abs(2. * fbm(p) - 1.), thin); }
vec4 plasma(vec2 p) {
  if (flip > .5) p.x = size.x - p.x;
  vec2 d = p - at; float r = length(d); vec2 way = d / max(r, .001);
  // Nothing ever comes this far.
  if (abs(d.y) > half_ * 3.4 + 12. && r > ball * 3.6 + 60. && flash < .01) return vec4(0.);
  float heat = 0., cover = 0., shine = 0.;

  if (fired > .5) {
    float back = tip - p.x, nose = half_ * 1.95;
    // Calm in the middle and slower at the sides, as everything that flows.
    vec2 warp = vec2(fbm(vec2(p.x * .030 - F * 6.6, d.y * .060)), fbm(vec2(p.x * .034 - F * 7.5 + 9., d.y * .070 + 4.)));
    float rough = fbm(vec2(p.x * .050 - F * 12.5, d.y * .085) + warp * 1.7);
    // The head is a parabola: its height grows with the root of the way back from its tip.
    float wide = half_ * 1.62, shaft = half_ * (.98 + .18 * (noise(vec2(p.x * .022 - F * 5.2, 2.)) - .5));
    float h = back < nose ? wide * pow(max(back, 0.) / nose, .44) : mix(wide, shaft, smoothstep(nose, nose * 3., back));
    h *= smoothstep(-half_ * .25, half_ * .55, d.x) * smoothstep(0., half_ * 2.6, p.x - tail);
    h *= life;
    float calm = smoothstep(0., nose * 1.3, back);
    float edge = h * (1.04 + (.08 + .26 * calm) * (rough - .5)) + .001;
    float y = d.y + (warp.x - .5) * half_ * .32 * calm, q = abs(y) / edge;
    float body = 1. - smoothstep(mix(.70, .50, calm), 1.04, q);
    float inner = exp(-q * q * 7.5);
    float flow = strands(vec2(p.x * .020 - F * 5.6, d.y * .105) + warp * 1.1, 5.);
    float fine = strands(vec2(p.x * .045 - F * 12.5, d.y * .21) + warp.yx * 1.6, 7.);
    heat = body * (.16 + .30 * (1. - q) + .46 * flow + .30 * fine) + inner * (.30 + .42 * rough) * smoothstep(0., 2., h);
    // In front it is pressed together, and brighter for it.
    heat += body * (.10 + .34 * smoothstep(.95, .35, q)) * smoothstep(nose * 1.2, 0., back);
    cover = smoothstep(1.06, .60, q) * smoothstep(0., 1.5, h);
    float out_ = length(vec2(max(p.x - tip, 0.), max(abs(y) - edge, 0.)));
    float along = smoothstep(-half_ * 1.5, half_, d.x) * smoothstep(-6., half_ * 2.6, p.x - tail);
    // Wisps that are torn off its sides.
    float torn = smoothstep(.50, .80, rough) * exp(-out_ / (half_ * .34));
    shine = along * life * (exp(-out_ / (half_ * .50)) * .62 + torn * .30) * step(.5, half_);
  }

  if (ball > .6) {
    float a = T * 1.5 + 2.4 * exp(-r / ball), s = sin(a), c = cos(a); vec2 turn = mat2(c, -s, s, c) * d / ball;
    float rim = ball * (1. + .20 * (fbm(way * 1.7 + vec2(T * 1.7, -T * 1.2)) - .5)), q = r / rim;
    vec2 warp = vec2(fbm(turn * 1.5 + T * .8), fbm(turn * 1.5 - T * .9 + 5.));
    float boil = strands(turn * 1.35 + warp * 1.9 + vec2(-T * .6, T * .4), 4.);
    float body = 1. - smoothstep(.66, 1.03, q), inner = exp(-q * q * 3.4);
    float hot = body * (.26 + .56 * boil + .20 * smoothstep(.95, .3, q)) + inner * (.62 + .10 * sin(T * 33.));
    float mine = smoothstep(1.05, .72, q);
    heat = mix(max(heat, hot), heat + hot * .35, .35); cover = max(cover, mine);
    shine = max(shine, exp(-max(r - rim, 0.) / (ball * .52)) * (.60 + .22 * arcs));
  }

  // Lightning. Each one lives for a tenth of a second, and is a line that the noise has shaken.
  float bolt = 0.;
  if (arcs > .02 && ball > 3.) {
    for (int i = 0; i < 7; i++) {
      float k = float(i), when = T * 9. + k * .39, seed = floor(when) + k * 17.3, age = fract(when);
      if (hash(vec2(seed, 4.)) > .35 + .65 * arcs) continue;
      float a = hash(vec2(seed, 1.)) * 6.2832, reach = ball * (1.45 + (.7 + 1.1 * arcs) * hash(vec2(seed, 2.)));
      vec2 dir = vec2(cos(a), sin(a)); float u = dot(d, dir), v = dot(d, vec2(-dir.y, dir.x));
      float far = smoothstep(ball * .6, ball * 1.7, u);
      float bend = (noise(vec2(u * .075 + seed * 3.1, T * 5.)) - .5) * 26. * far + (noise(vec2(u * .30 + seed, T * 17.)) - .5) * 9. * far + (noise(vec2(u * .9 + seed, T * 23.)) - .5) * 2.6;
      float on = smoothstep(ball * .55, ball * .9, u) * (1. - smoothstep(reach * .55, reach, u)) * (1. - age * age);
      bolt += on * (1. / (abs(v - bend) * 1.5 + .55)) * .85;
    }
    // And some that crawl round the ball.
    for (int j = 0; j < 3; j++) {
      float k = float(j), run = ball * (.98 + .13 * k) + (fbm(way * 2.6 + vec2(T * (2.1 + k), -T * 1.7 + k * 7.)) - .5) * ball * .75;
      float on = smoothstep(.52, .72, noise(way * 1.9 + vec2(-T * 2.6, T * 1.9 + k * 11.)));
      bolt += on * arcs * (1. / (abs(r - run) * 1.6 + .6)) * .8;
    }
  }
  // While it gathers, light is drawn in from everywhere.
  if (pull > .02) {
    float ray = smoothstep(.60, .92, noise(way * 9. + vec2(r * .012, floor(T * .8)))), beat = pow(.5 + .5 * sin(r * .16 + T * 13. + 30. * noise(way * 4.)), 3.);
    shine += pull * ray * beat * .9 * smoothstep(ball * .9, ball + 10., r) * exp(-max(r - ball, 0.) / 26.);
  }

  vec3 deep = vec3(.03, .20, .88), azure = vec3(.08, .47, 1.), cyan = vec3(.44, .85, 1.);
  vec3 col = mix(deep, azure, smoothstep(.10, .42, heat)); col = mix(col, cyan, smoothstep(.40, .78, heat)); col = mix(col, vec3(1.), smoothstep(.74, 1.12, heat));
  shine = clamp(shine, 0., 1.) * mix(.80, 1., night);
  vec4 o = vec4(col * cover, cover);
  o += (1. - o.a) * vec4(mix(vec3(.16, .52, 1.), vec3(.30, .68, 1.), night), 1.) * shine * shine * (1.6 - .6 * shine);
  float b = clamp(bolt, 0., 1.4), ba = smoothstep(.06, .75, b);
  o = mix(o, vec4(mix(vec3(.18, .55, 1.), vec3(.95, .99, 1.), smoothstep(.45, 1.05, b)), 1.), ba);
  // The moment of the shot.
  float blast = flash * exp(-r / (24. + 70. * (1. - flash)));
  o = mix(o, vec4(.93, .98, 1., 1.), clamp(blast * 1.25, 0., 1.));
  o.rgb += (hash(p + T) - .5) / 200. * o.a;
  return clamp(o, 0., 1.);
}
