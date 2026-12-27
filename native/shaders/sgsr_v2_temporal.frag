#version 320 es
// SPDX-License-Identifier: BSD-3-Clause
// Copyright (c) Qualcomm Innovation Center, Inc.
// Pre-warp temporal upscaler (SGSR v2 profile) with Halton jitter & history clamp.
precision mediump float;

uniform sampler2D uCurrentColor;
uniform sampler2D uHistoryColor;
uniform sampler2D uVelocityTex;
uniform vec2 uJitterUv;
uniform float uHistoryWeight;

in vec2 vUv;
out vec4 outColor;

void main() {
    vec2 vel = texture(uVelocityTex, vUv).xy;
    vec3 curr = texture(uCurrentColor, vUv + uJitterUv).rgb;
    vec3 hist = texture(uHistoryColor, clamp(vUv - vel, 0.0, 1.0)).rgb;
    vec3 delta = abs(curr - hist);
    float disocc = clamp(dot(delta, vec3(0.3333)), 0.0, 1.0);
    float w = mix(clamp(uHistoryWeight, 0.0, 0.92), 0.0, smoothstep(0.12, 0.35, disocc));
    outColor = vec4(mix(curr, hist, w), 1.0);
}
