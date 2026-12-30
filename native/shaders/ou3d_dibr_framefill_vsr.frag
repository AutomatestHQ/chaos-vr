#version 320 es
// SPDX-License-Identifier: MIT
// Chaos VR Wave CMC: Real-Time 2D->Over-Under 3D DIBR + Push-Pull Disocclusion Fill + Seam-Safe VSR
precision mediump float;

in highp vec2 vUv; // [0..1]x[0..0.5) = Left Eye (Top), [0..1]x[0.5..1.0] = Right Eye (Bottom)
out vec4 fragColor;

uniform sampler2D uVideoRgbTex;
uniform sampler2D uAsyncDepthTex;      // Depth-Anything-V2-Small (Apache-2.0) / MiDaS-v21-Small (MIT)
uniform highp vec2 uSourceTexelSize;   // (1.0 / width, 1.0 / height)
uniform highp vec2 uActiveCropV;       // (cropTopNorm, cropBottomNorm) from hysteresis letterbox detector
uniform float uStereoDisparityMaxUv;   // Clamped <= 1.5 deg angular disparity (W8)
uniform float uHfovDeg;                // Active cinema horizontal FoV in degrees (default 96.0)
uniform float uConvergenceZ0;          // Zero-parallax screen plane (default 0.50)
uniform int uFrameFillMode;            // 0 = Anamorphic Native, 1 = Smart Saliency Fill, 2 = Ambient Canvas
uniform highp float uSaliencyPanX;     // Saliency-safe horizontal center offset clamped to zoom slack
uniform float uRcasSharpness;          // Contrast-adaptive VSR sharpening [0.25..0.60]

const float W8_MAX_DISPARITY_DEG = 1.5;
const float W8_MAX_DISPARITY_UV_96FOV = 0.015625; // 1.5 / 96.0

float luma(vec3 c) {
    return dot(c, vec3(0.2126, 0.7152, 0.0722));
}

// Fast 5-tap cross Joint Bilateral Luma-Guided Depth Upsampler (10 fetches):
// snaps low-res NPU depth to crisp 1080p/4K RGB silhouettes while clamping inside active crop bounds.
float sampleGuidedDepth(highp vec2 uv, highp float vMin, highp float vMax) {
    highp vec2 cUv = vec2(clamp(uv.x, 0.001, 0.999), clamp(uv.y, vMin, vMax));
    float centerY = luma(texture(uVideoRgbTex, cUv).rgb);
    float centerD = texture(uAsyncDepthTex, cUv).r;
    highp float sumD = centerD;
    highp float sumW = 1.0;

    highp vec2 stepXY = uSourceTexelSize * 2.0;
    highp vec2 offsets[4] = vec2[4](
        vec2(-stepXY.x, 0.0),
        vec2(stepXY.x, 0.0),
        vec2(0.0, -stepXY.y),
        vec2(0.0, stepXY.y)
    );
    for (int i = 0; i < 4; ++i) {
        highp vec2 suv = vec2(clamp(cUv.x + offsets[i].x, 0.001, 0.999), clamp(cUv.y + offsets[i].y, vMin, vMax));
        float d = texture(uAsyncDepthTex, suv).r;
        float y = luma(texture(uVideoRgbTex, suv).rgb);
        highp float w = exp(-abs(y - centerY) * 18.0) * 0.65;
        sumD += d * w;
        sumW += w;
    }
    return float(sumD / max(sumW, 1e-4));
}

// Seam-safe edge-adaptive Super-Resolution + RCAS contrast-adaptive sharpening (5 fetches).
vec3 sampleSuperResRgb(highp vec2 uv, highp float vMin, highp float vMax) {
    highp vec2 clampedUv = vec2(clamp(uv.x, 0.001, 0.999), clamp(uv.y, vMin, vMax));
    vec3 c = texture(uVideoRgbTex, clampedUv).rgb;
    vec3 n = texture(uVideoRgbTex, vec2(clampedUv.x, clamp(clampedUv.y - uSourceTexelSize.y, vMin, vMax))).rgb;
    vec3 s = texture(uVideoRgbTex, vec2(clampedUv.x, clamp(clampedUv.y + uSourceTexelSize.y, vMin, vMax))).rgb;
    vec3 w = texture(uVideoRgbTex, vec2(clamp(clampedUv.x - uSourceTexelSize.x, 0.001, 0.999), clampedUv.y)).rgb;
    vec3 e = texture(uVideoRgbTex, vec2(clamp(clampedUv.x + uSourceTexelSize.x, 0.001, 0.999), clampedUv.y)).rgb;

    vec3 min4 = min(min(n, s), min(w, e));
    vec3 max4 = max(max(n, s), max(w, e));
    vec3 lap = (n + s + w + e) * 0.25;
    float edgeContrast = 1.0 - clamp(length(max4 - min4), 0.0, 1.0);
    vec3 sharpened = c + (c - lap) * (uRcasSharpness * edgeContrast);
    return clamp(sharpened, min(min4, c), max(max4, c));
}

void main() {
    // 1. Over-Under Eye Partition & v=0.5 Seam Guard (highp prevents 1080p/4K texel quantization)
    bool isLeftEye = (vUv.y < 0.5);
    float eyeSign = isLeftEye ? -1.0 : 1.0;
    highp float eyeLocalV = isLeftEye ? (vUv.y * 2.0) : ((vUv.y - 0.5) * 2.0);
    highp float epsV = max(uSourceTexelSize.y * 1.5, 0.001);
    eyeLocalV = clamp(eyeLocalV, epsV, 1.0 - epsV);

    // 2. Active Letterbox Crop & Cinema Frame-Fill Mapping
    highp float cropMinV = uActiveCropV.x + epsV;
    highp float cropMaxV = max(cropMinV, uActiveCropV.y - epsV);
    highp float cropSpan = max(uActiveCropV.y - uActiveCropV.x, 0.1);
    highp vec2 baseUv = vec2(vUv.x, mix(uActiveCropV.x, uActiveCropV.y, eyeLocalV));
    if (uFrameFillMode == 1) {
        // Smart Saliency-Safe Zoom/Fill: clamp saliency pan strictly to zoom slack so edges never smear
        highp float zoom = clamp(1.0 / max(cropSpan * 1.18, 0.78), 1.0, 1.24);
        highp float maxPan = max(0.0, 0.5 - (0.5 / zoom));
        highp float safePan = clamp(uSaliencyPanX, -maxPan, maxPan);
        baseUv.x = clamp((vUv.x - 0.5) / zoom + 0.5 + safePan, 0.002, 0.998);
    } else if (uFrameFillMode == 2 && (eyeLocalV < 0.06 || eyeLocalV > 0.94)) {
        // Symmetrical per-eye Ambient Bleeding Canvas border glow (zero binocular rivalry)
        highp vec2 glowUv = vec2(vUv.x, clamp(baseUv.y, cropMinV, cropMaxV));
        vec3 glow = texture(uVideoRgbTex, glowUv).rgb;
        fragColor = vec4(glow * 0.28, 1.0);
        return;
    }

    // 3. Guided Depth + 2-Layer Foreground/Background Peel + Disocclusion Background Extrapolation
    // Defensive W8 angular disparity clamp: <= 1.5 deg for active HFoV (default 96 deg -> 0.015625 UV)
    float activeHfov = (uHfovDeg > 1.0) ? uHfovDeg : 96.0;
    float maxUvForFov = min(W8_MAX_DISPARITY_UV_96FOV, W8_MAX_DISPARITY_DEG / activeHfov);
    float safeDisparityUv = clamp(uStereoDisparityMaxUv, 0.0, maxUvForFov);

    // Total bounded texture fetches: 10 (bilateral) + 1..2 (disocclusion probe) + 5 (RCAS) = 16..17/px
    float depthCenter = sampleGuidedDepth(baseUv, cropMinV, cropMaxV);
    highp float shift = eyeSign * 0.5 * safeDisparityUv * (depthCenter - uConvergenceZ0);
    highp vec2 warpedUv = vec2(clamp(baseUv.x + shift, 0.001, 0.999), baseUv.y);

    float depthWarped = texture(uAsyncDepthTex, warpedUv).r;
    float depthGrad = abs(depthWarped - depthCenter);
    if (depthGrad > 0.14 && depthWarped > depthCenter) {
        highp vec2 bgProbeUv = vec2(clamp(baseUv.x - shift * 1.65, 0.001, 0.999), baseUv.y);
        float bgDepth = texture(uAsyncDepthTex, bgProbeUv).r;
        if (bgDepth <= depthCenter + 0.05) {
            warpedUv = bgProbeUv;
        }
    }

    // 4. Floating Stereo Window (FSW) border mask anchored to active baseUv.x
    float fswMargin = max(0.0, (depthCenter - uConvergenceZ0) * safeDisparityUv * 1.25);
    float fswMask = smoothstep(0.0, fswMargin + 0.004, baseUv.x) * smoothstep(0.0, fswMargin + 0.004, 1.0 - baseUv.x);

    // 5. Seam-Clamped Super-Resolution Output
    vec3 srRgb = sampleSuperResRgb(warpedUv, cropMinV, cropMaxV);
    fragColor = vec4(srRgb * fswMask, 1.0);
}
