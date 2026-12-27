#version 320 es
// SPDX-License-Identifier: MIT
// Single-pass rolling-shutter scanline-aware 3DoF ATW + CardoO 40mm pre-warp vertex shader.
layout(location = 0) in vec2 aPos;
layout(location = 1) in vec2 aUvR;
layout(location = 2) in vec2 aUvG;
layout(location = 3) in vec2 aUvB;
layout(location = 4) in float aScanlineT;

uniform mat3 uDeltaTop;
uniform mat3 uDeltaBottom;

out vec2 vUvR;
out vec2 vUvG;
out vec2 vUvB;

vec2 reprojectUv(vec2 uv, mat3 deltaRot) {
    vec3 ray = vec3(uv * 2.0 - 1.0, 1.0);
    vec3 warped = deltaRot * ray;
    float z = max(warped.z, 0.05);
    return (warped.xy / z) * 0.5 + 0.5;
}

void main() {
    mat3 interpRot = mix(uDeltaTop, uDeltaBottom, aScanlineT);
    vUvR = reprojectUv(aUvR, interpRot);
    vUvG = reprojectUv(aUvG, interpRot);
    vUvB = reprojectUv(aUvB, interpRot);
    gl_Position = vec4(aPos, 0.0, 1.0);
}
