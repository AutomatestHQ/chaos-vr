#version 320 es
// SPDX-License-Identifier: MIT
// Kid-safe DIBR stereo synthesis shader (hard <= 1.5 deg parallax, background-biased disocclusion fill).
precision mediump float;

uniform sampler2D uColorTex;
uniform sampler2D uDepthTex;
uniform float uParallaxDeg;
uniform float uEyeSign;  // -1.0 = left eye, +1.0 = right eye

in vec2 vUv;
out vec4 outColor;

void main() {
    float safeDeg = clamp(uParallaxDeg, 0.0, 1.5);
    float maxShift = (safeDeg / 90.0) * 0.5;
    float depth = clamp(texture(uDepthTex, vUv).r, 0.0, 1.0);
    float shift = (depth - 0.5) * 2.0 * maxShift * uEyeSign;
    vec2 warpedUv = clamp(vec2(vUv.x + shift, vUv.y), 0.0, 1.0);

    // Background-biased disocclusion fill: pick further depth neighbor if foreground occludes.
    vec2 bgUv = clamp(vec2(vUv.x - shift * 0.5, vUv.y), 0.0, 1.0);
    float dWarped = texture(uDepthTex, warpedUv).r;
    float dBg = texture(uDepthTex, bgUv).r;
    vec2 finalUv = dBg < dWarped - 0.25 ? bgUv : warpedUv;
    outColor = texture(uColorTex, finalUv);
}
