#version 320 es
// SPDX-License-Identifier: BSD-3-Clause
// Copyright (c) Qualcomm Innovation Center, Inc.
// Pre-warp single-pass edge-directed spatial upscaler (SGSR v1 profile) with anti-ringing clamp.
precision mediump float;

uniform sampler2D uInputTex;
uniform vec2 uInvInputSize;
uniform float uSharpness;

in vec2 vUv;
out vec4 outColor;

void main() {
    vec2 dx = vec2(uInvInputSize.x, 0.0);
    vec2 dy = vec2(0.0, uInvInputSize.y);
    vec3 c = texture(uInputTex, vUv).rgb;
    vec3 n = texture(uInputTex, vUv - dy).rgb;
    vec3 s = texture(uInputTex, vUv + dy).rgb;
    vec3 w = texture(uInputTex, vUv - dx).rgb;
    vec3 e = texture(uInputTex, vUv + dx).rgb;

    vec3 minN = min(c, min(min(n, s), min(w, e)));
    vec3 maxN = max(c, max(max(n, s), max(w, e)));
    vec3 edge = (n + s + w + e) * 0.25 - c;
    vec3 sharpened = c - edge * clamp(uSharpness, 0.0, 1.0);
    // Anti-ringing neighborhood clamp.
    outColor = vec4(clamp(sharpened, minN, maxN), 1.0);
}
