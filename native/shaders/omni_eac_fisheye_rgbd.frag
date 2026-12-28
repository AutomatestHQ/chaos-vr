#version 320 es
// SPDX-License-Identifier: MIT
precision highp float;

in vec2 vUv;
in vec3 vViewRay;
out vec4 fragColor;

uniform sampler2D uColorTex;
uniform sampler2D uDepthTex;
uniform int uMode;          // 0=EAC_360, 1=EAC_360_OU, 2=VR180_FISHEYE_SBS, 3=MV_HEVC_WINDOW, 4=RGBD_6DOF
uniform int uRightEye;      // 0=Left, 1=Right
uniform float uHeadLateral; // [-1, 1] seated micro-parallax input
uniform float uParallaxDeg; // clamped <= 1.5 deg total disparity
uniform float uVignetteFov; // [55, 100] deg comfort vignette
uniform float uLumaScale;   // WCAG 2.3.1 limiter factor [0, 1]

const float PI = 3.14159265358979323846;

float eacWarp(float c, float faceDim) {
    float raw = (2.0 / PI) * atan(clamp(c, -1.0, 1.0)) + 0.5;
    float halfTexel = 0.5 / max(16.0, faceDim);
    return clamp(raw, halfTexel, 1.0 - halfTexel);
}

vec2 projectEac3x2(vec3 ray, vec2 faceSize) {
    vec3 a = abs(ray);
    float col = 1.0;
    float row = 0.0;
    vec2 lin = vec2(0.0);
    if (a.z >= a.x && a.z >= a.y) {
        if (ray.z <= 0.0) { row = 0.0; col = 1.0; lin = vec2(ray.x, -ray.y) / max(1e-5, a.z); }
        else              { row = 1.0; col = 1.0; lin = vec2(ray.y, -ray.x) / max(1e-5, a.z); }
    } else if (a.x >= a.y) {
        if (ray.x < 0.0)  { row = 0.0; col = 0.0; lin = vec2(-ray.z, -ray.y) / max(1e-5, a.x); }
        else              { row = 0.0; col = 2.0; lin = vec2(ray.z, -ray.y) / max(1e-5, a.x); }
    } else {
        if (ray.y < 0.0)  { row = 1.0; col = 0.0; lin = vec2(ray.z, -ray.x) / max(1e-5, a.y); }
        else              { row = 1.0; col = 2.0; lin = vec2(-ray.z, -ray.x) / max(1e-5, a.y); }
    }
    return vec2((col + eacWarp(lin.x, faceSize.x)) / 3.0, (row + eacWarp(lin.y, faceSize.y)) * 0.5);
}

void main() {
    vec2 sampleUv = clamp(vUv, vec2(0.001), vec2(0.999));
    float feather = 1.0;
    float rayLen = length(vViewRay);
    vec3 n = (rayLen > 1e-5) ? (vViewRay / rayLen) : vec3(0.0, 0.0, -1.0);

    if (uMode == 0 || uMode == 1) {
        vec2 faceSize = vec2(textureSize(uColorTex, 0)) / vec2(3.0, uMode == 1 ? 4.0 : 2.0);
        sampleUv = projectEac3x2(n, faceSize);
        if (uMode == 1) {
            sampleUv.y = sampleUv.y * 0.5 + (uRightEye == 1 ? 0.5 : 0.0);
        }
    } else if (uMode == 2) {
        if (n.z > 0.0) {
            fragColor = vec4(0.0, 0.0, 0.0, 1.0);
            return;
        }
        float theta = acos(clamp(-n.z, -1.0, 1.0));
        float rNorm = clamp(theta / (0.5 * PI), 0.0, 1.0) * 0.98;
        float pl = length(n.xy);
        vec2 d = (pl > 1e-5) ? (vec2(n.x, -n.y) / pl) * rNorm : vec2(0.0);
        vec2 eyeUv = clamp(vec2(0.5) + 0.5 * d, vec2(0.001), vec2(0.999));
        sampleUv = vec2((uRightEye == 1 ? 0.5 : 0.0) + 0.5 * eyeUv.x, eyeUv.y);
    } else if (uMode == 3) {
        vec2 safeUv = clamp(vUv, vec2(0.002), vec2(0.998));
        sampleUv = vec2((uRightEye == 1 ? 0.5 : 0.0) + 0.5 * safeUv.x, safeUv.y);
        vec2 edge = smoothstep(vec2(0.0), vec2(0.06), vUv) * (1.0 - smoothstep(vec2(0.94), vec2(1.0), vUv));
        feather = edge.x * edge.y;
    } else if (uMode == 4) {
        vec2 texel = 1.0 / max(vec2(16.0), vec2(textureSize(uDepthTex, 0)));
        float d = texture(uDepthTex, sampleUv).r;
        float dL = texture(uDepthTex, clamp(sampleUv - vec2(texel.x, 0.0), vec2(0.001), vec2(0.999))).r;
        float dR = texture(uDepthTex, clamp(sampleUv + vec2(texel.x, 0.0), vec2(0.001), vec2(0.999))).r;
        float dU = texture(uDepthTex, clamp(sampleUv - vec2(0.0, texel.y), vec2(0.001), vec2(0.999))).r;
        float dD = texture(uDepthTex, clamp(sampleUv + vec2(0.0, texel.y), vec2(0.001), vec2(0.999))).r;
        float grad = length(vec2(dR - dL, dD - dU)) * 0.5;
        float safeDeg = clamp(uParallaxDeg, 0.0, 1.5);
        float maxFrac = tan(radians(safeDeg)) / (2.0 * tan(radians(48.0)));
        float atten = 1.0 - clamp((grad - 0.14) / 0.20, 0.0, 1.0);
        float shift = (d - 0.5) * maxFrac * clamp(uHeadLateral, -1.0, 1.0) * atten;
        vec2 wUv = vec2(clamp(sampleUv.x + shift, 0.001, 0.999), sampleUv.y);
        vec2 bUv = vec2(clamp(sampleUv.x - shift * 0.5, 0.001, 0.999), sampleUv.y);
        sampleUv = texture(uDepthTex, bUv).r < texture(uDepthTex, wUv).r - 0.25 ? bUv : wUv;
    }

    vec3 rgb = texture(uColorTex, sampleUv).rgb * clamp(uLumaScale, 0.0, 1.0) * feather;
    float radial = length(vUv - vec2(0.5)) * 2.0;
    float vigLimit = clamp(uVignetteFov / 100.0, 0.55, 1.0);
    float rawVig = 1.0 - smoothstep(vigLimit - 0.08, vigLimit + 0.04, radial);
    float vig = mix(1.0, rawVig, smoothstep(100.0, 96.0, uVignetteFov));
    fragColor = vec4(rgb * vig, 1.0);
}
