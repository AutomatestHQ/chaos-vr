#version 320 es
// SPDX-License-Identifier: MIT
// Single-pass RGB chromatic aberration correction + comfort vignette fragment shader.
precision mediump float;

uniform sampler2D uEyeTexture;
uniform float uVignetteStrength;

in vec2 vUvR;
in vec2 vUvG;
in vec2 vUvB;

out vec4 outColor;

bool inBounds(vec2 uv) {
    return uv.x >= 0.0 && uv.x <= 1.0 && uv.y >= 0.0 && uv.y <= 1.0;
}

void main() {
    if (!inBounds(vUvG)) {
        outColor = vec4(0.059, 0.090, 0.165, 1.0); // #0F172A Stealth Obsidian border
        return;
    }
    float r = inBounds(vUvR) ? texture(uEyeTexture, vUvR).r : 0.0;
    float g = texture(uEyeTexture, vUvG).g;
    float b = inBounds(vUvB) ? texture(uEyeTexture, vUvB).b : 0.0;
    vec2 centered = vUvG * 2.0 - 1.0;
    float vig = 1.0 - uVignetteStrength * smoothstep(0.65, 1.15, dot(centered, centered));
    outColor = vec4(vec3(r, g, b) * vig, 1.0);
}
