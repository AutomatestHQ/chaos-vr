#version 320 es
// SPDX-License-Identifier: MIT
// Unified Remote Play 4K projection: 2D Curved Theater, HUD-safe 3D DIBR, 180 Panini Dome & 360 Horizon Arena.
precision highp float;

uniform sampler2D uUpscaled4kTex;
uniform sampler2D uDepthTex;
uniform int uEnableDepthWarp;
uniform int uViewMode;
uniform float uEyeSign;
uniform float uParallaxDeg;
uniform float uPaniniD;
uniform float uHorizontalFov;

in vec2 vUv;
out vec4 outColor;

float hudSafeMask(vec2 uv) {
  float bx = smoothstep(0.02, 0.11, min(uv.x, 1.0 - uv.x));
  float by = smoothstep(0.02, 0.11, min(uv.y, 1.0 - uv.y));
  float ret = 0.35 + 0.65 * smoothstep(0.018, 0.055, length(uv - vec2(0.5)));
  return clamp((0.25 + 0.75 * bx * by) * ret, 0.0, 1.0);
}

vec3 sampleHorizonGlow(vec2 uv) {
  vec2 cl = clamp(uv, vec2(0.015), vec2(0.985));
  vec3 edge = mix(textureLod(uUpscaled4kTex, mix(cl, vec2(0.5), 0.18), 5.0).rgb,
          textureLod(uUpscaled4kTex, cl, 4.0).rgb, 0.6);
  float falloff = exp(-length(max(abs(uv - vec2(0.5)) - vec2(0.5), vec2(0.0))) * 3.2);
  return mix(vec3(0.059, 0.090, 0.165), edge * 0.72, falloff);
}

vec2 inversePaniniUv(vec2 normPlane, out bool inside) {
  float d = clamp(uPaniniD, 0.0, 1.0);
  float halfFov = min(radians(clamp(uHorizontalFov, 90.0, 180.0)) * 0.5, 1.52);
  float maxH = max(((d + 1.0) / max(0.05, d + cos(halfFov))) * sin(halfFov), 0.1);
  float h = normPlane.x * maxH, v = normPlane.y * maxH * (9.0 / 16.0);
  float k = (h * h) / ((d + 1.0) * (d + 1.0));
  float disc = k * k * d * d - (k + 1.0) * (k * d * d - 1.0);
  if (disc < 0.0) { inside = false; return vec2(0.5); }
  float cosPhi = (-k * d + sqrt(disc)) / (k + 1.0);
  float s = (d + 1.0) / max(0.05, d + cosPhi);
  float vFovHalf = atan(tan(halfFov) * (9.0 / 16.0));
  vec2 m = vec2(0.5 + 0.5 * (atan(h, s * cosPhi) / halfFov), 0.5 + 0.5 * (atan(v, s) / max(vFovHalf, 0.05)));
  inside = (m.x >= 0.0 && m.x <= 1.0 && m.y >= 0.0 && m.y <= 1.0);
  return m;
}

void main() {
  vec2 uv = vUv;
  bool inFrame = (vUv.x >= 0.0 && vUv.x <= 1.0 && vUv.y >= 0.0 && vUv.y <= 1.0);
  if (uViewMode == 5 || uViewMode == 7) {
    uv = inversePaniniUv((vUv * 2.0 - 1.0) * (uViewMode == 7 ? 1.45 : 1.0), inFrame);
  } else if (uViewMode == 2 || uViewMode == 3) {
    uv = vec2(clamp(vUv.x, 0.0, 1.0) * 0.5 + (uEyeSign > 0.0 ? 0.5 : 0.0), clamp(vUv.y, 0.0, 1.0));
  } else if (uViewMode == 4) {
    uv = vec2(clamp(vUv.x, 0.0, 1.0), clamp(vUv.y, 0.0, 1.0) * 0.5 + (uEyeSign > 0.0 ? 0.5 : 0.0));
  }
  if (!inFrame) {
    outColor = vec4(uViewMode == 7 ? sampleHorizonGlow(uv) : vec3(0.059, 0.090, 0.165), 1.0);
    return;
  }
  if (uEnableDepthWarp != 0 && (uViewMode == 1 || uViewMode == 5 || uViewMode == 7)) {
    float shift = (clamp(texture(uDepthTex, uv).r, 0.0, 1.0) - 0.5) * (clamp(uParallaxDeg, 0.0, 1.5) / 90.0)
           * hudSafeMask(uv) * uEyeSign;
    vec2 wUv = clamp(vec2(uv.x + shift, uv.y), 0.0, 1.0);
    vec2 bUv = clamp(vec2(uv.x - shift * 0.5, uv.y), 0.0, 1.0);
    uv = texture(uDepthTex, bUv).r < texture(uDepthTex, wUv).r - 0.25 ? bUv : wUv;
  }
  outColor = texture(uUpscaled4kTex, uv);
}
