#version 320 es
// SPDX-License-Identifier: BSD-3-Clause
// Copyright (c) Qualcomm Innovation Center, Inc.
// Pre-warp GL_TEXTURE_EXTERNAL_OES -> 3840x2160 GL_TEXTURE_2D edge-directed 4K upscaler.
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;

uniform samplerExternalOES uOesInputTex;
uniform vec2 uInvInputSize;
uniform float uSharpness;
uniform float uEdgeThreshold;
uniform int uEnableCasDetail;

in vec2 vUv;
out vec4 outColor;

float luma(vec3 c) { return dot(c, vec3(0.299, 0.587, 0.114)); }

void main() {
  vec2 dx = vec2(uInvInputSize.x, 0.0), dy = vec2(0.0, uInvInputSize.y);
  vec3 c = texture(uOesInputTex, vUv).rgb;
  vec3 n = texture(uOesInputTex, vUv - dy).rgb, s = texture(uOesInputTex, vUv + dy).rgb;
  vec3 w = texture(uOesInputTex, vUv - dx).rgb, e = texture(uOesInputTex, vUv + dx).rgb;
  vec3 diag = (texture(uOesInputTex, vUv - dx - dy).rgb + texture(uOesInputTex, vUv + dx - dy).rgb +
        texture(uOesInputTex, vUv - dx + dy).rgb + texture(uOesInputTex, vUv + dx + dy).rgb) * 0.25;
  float gradH = abs(luma(w) - luma(e)), gradV = abs(luma(n) - luma(s));
  vec3 dirAvg = gradH > gradV ? (n + s) * 0.5 : (w + e) * 0.5;
  vec3 base = max(gradH, gradV) > max(uEdgeThreshold, 0.004) ? mix(c, dirAvg, 0.35) : c;
  vec3 minN = min(c, min(min(n, s), min(w, e))), maxN = max(c, max(max(n, s), max(w, e)));
  vec3 detail = base - mix((n + s + w + e) * 0.25, diag, 0.25);
  float gain = clamp(uSharpness, 0.0, 1.0) * (uEnableCasDetail != 0 ? 1.25 : 1.0);
  outColor = vec4(clamp(base + detail * gain, minN, maxN), 1.0);
}
