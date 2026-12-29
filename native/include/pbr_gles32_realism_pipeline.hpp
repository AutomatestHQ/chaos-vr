/* SPDX-License-Identifier: MIT */
#ifndef CHAOS_VR_PBR_GLES32_REALISM_PIPELINE_HPP
#define CHAOS_VR_PBR_GLES32_REALISM_PIPELINE_HPP

#include <algorithm>
#include <cmath>

namespace chaos_vr::pbr {

inline constexpr float kMediumpFltMax = 65504.0f;
inline constexpr float kMinPerceptualRoughness = 0.045f;
inline constexpr float kSmithGuard = 0.0000077f;
inline constexpr float kMaxWcagBloomHz = 3.0f;
inline constexpr float kAgxMinEv = -12.47393f;
inline constexpr float kAgxMaxEv = 4.026069f;
inline constexpr float kPi = 3.14159265358979323846f;

struct Vec3 {
    float x;
    float y;
    float z;
};

[[nodiscard]] inline float finite_or(float v, float fallback) noexcept {
    return std::isfinite(v) ? v : fallback;
}

[[nodiscard]] inline float clamp01(float v) noexcept {
    if (std::isnan(v)) {
        return 0.0f;
    }
    return std::clamp(v, 0.0f, 1.0f);
}

[[nodiscard]] inline float safe_alpha(float perceptual_roughness) noexcept {
    const float r = std::isnan(perceptual_roughness)
        ? kMinPerceptualRoughness
        : std::clamp(perceptual_roughness, kMinPerceptualRoughness, 1.0f);
    return r * r;
}

[[nodiscard]] inline float d_ggx_lagrange_fp16(
    float n_dot_h,
    float cross_n_h_sq,
    float roughness
) noexcept {
    if (!std::isfinite(n_dot_h) || !std::isfinite(cross_n_h_sq) || !std::isfinite(roughness)) {
        return 0.0f;
    }
    const float a = safe_alpha(roughness);
    const float nh = clamp01(n_dot_h);
    const float cross_sq = std::max(cross_n_h_sq, 0.0f);
    const float nh_a = nh * a;
    const float b = cross_sq + nh_a * nh_a;
    if (!std::isfinite(b)) {
        return 0.0f;
    }
    const float denom = std::max(b, 1e-6f);
    const float c = a / denom;
    const float d = (c * c) * (1.0f / kPi);
    if (std::isnan(d) || d <= 0.0f) {
        return 0.0f;
    }
    return std::min(d, kMediumpFltMax);
}

[[nodiscard]] inline float v_smith_ggx_correlated_fp16(
    float n_dot_v,
    float n_dot_l,
    float roughness
) noexcept {
    if (!std::isfinite(n_dot_v) || !std::isfinite(n_dot_l) || !std::isfinite(roughness)) {
        return 0.0f;
    }
    const float a = safe_alpha(roughness);
    const float a2 = a * a;
    const float nv = clamp01(n_dot_v);
    const float nl = clamp01(n_dot_l);
    const float ggx_v = nl * std::sqrt(nv * nv * (1.0f - a2) + a2);
    const float ggx_l = nv * std::sqrt(nl * nl * (1.0f - a2) + a2);
    const float v = 0.5f / std::max(ggx_v + ggx_l, kSmithGuard);
    if (std::isnan(v) || v <= 0.0f) {
        return 0.0f;
    }
    return std::min(v, kMediumpFltMax);
}

[[nodiscard]] inline Vec3 schlick_fresnel(float v_dot_h, Vec3 f0) noexcept {
    const float t = 1.0f - clamp01(v_dot_h);
    const float f = t * t * t * t * t;
    const float fx = clamp01(f0.x);
    const float fy = clamp01(f0.y);
    const float fz = clamp01(f0.z);
    return {
        clamp01(fx + (1.0f - fx) * f),
        clamp01(fy + (1.0f - fy) * f),
        clamp01(fz + (1.0f - fz) * f),
    };
}

[[nodiscard]] inline float voxel_ao_4corner(float s1, float s2, float c) noexcept {
    const float cs1 = clamp01(s1);
    const float cs2 = clamp01(s2);
    const float cc = clamp01(c);
    if (cs1 > 0.5f && cs2 > 0.5f) {
        return 0.25f;
    }
    return clamp01(1.0f - 0.25f * (cs1 + cs2 + cc));
}

[[nodiscard]] inline Vec3 multibounce_ao(float ao, Vec3 albedo) noexcept {
    const float a = clamp01(ao);
    const float ax = clamp01(albedo.x);
    const float ay = clamp01(albedo.y);
    const float az = clamp01(albedo.z);
    return {
        clamp01(a / std::max(1.0f - ax * (1.0f - a), 1e-4f)),
        clamp01(a / std::max(1.0f - ay * (1.0f - a), 1e-4f)),
        clamp01(a / std::max(1.0f - az * (1.0f - a), 1e-4f)),
    };
}

[[nodiscard]] inline float wrap_subsurface_scattering(
    float n_dot_l,
    float wrap,
    float thickness
) noexcept {
    const float nl = std::isnan(n_dot_l) ? 0.0f : std::clamp(n_dot_l, -1.0f, 1.0f);
    const float w = clamp01(wrap);
    const float diffuse = clamp01((nl + w) / (1.0f + w));
    const float thick = std::isnan(thickness) ? 0.0f : std::max(thickness, 0.0f);
    return clamp01(diffuse * std::exp(-thick));
}

[[nodiscard]] inline float water_caustics_dual_wave(
    float x,
    float z,
    float t,
    float sun_elev,
    float depth
) noexcept {
    const float sx = finite_or(x, 0.0f);
    const float sz = finite_or(z, 0.0f);
    const float st = finite_or(t, 0.0f);
    const float se = finite_or(sun_elev, 0.0f);
    const float d = std::isnan(depth) ? 0.0f : std::max(depth, 0.0f);
    const float w1 = std::sin(sx * 1.7f + st * 1.3f) * std::cos(sz * 1.5f - st * 1.1f);
    const float w2 = std::sin((sx - sz) * 2.3f - st * 1.9f);
    const float raw = clamp01(0.5f + 0.25f * (w1 + w2));
    const float sun = clamp01(std::sin(se));
    const float d_atten = std::exp(-d * 0.15f);
    return clamp01(raw * raw * sun * d_atten);
}

[[nodiscard]] inline float analytical_height_fog(
    float distance_m,
    float height_m,
    float density,
    float falloff
) noexcept {
    if (!std::isfinite(distance_m) || !std::isfinite(height_m) ||
        !std::isfinite(density) || !std::isfinite(falloff)) {
        return 0.0f;
    }
    const float d = std::max(distance_m, 0.0f);
    const float h = std::max(height_m, 0.0f);
    const float ext = std::max(density, 0.0f) * std::exp(-std::max(falloff, 0.0f) * h) * d;
    if (std::isnan(ext) || ext <= 0.0f) {
        return 0.0f;
    }
    return clamp01(1.0f - std::exp(-ext));
}

[[nodiscard]] inline float clamp_bloom_pulse_hz(float pulse_hz) noexcept {
    if (!std::isfinite(pulse_hz)) {
        return 0.0f;
    }
    return std::clamp(pulse_hz, 0.0f, kMaxWcagBloomHz);
}

// Scalar RRT+ODT fit (Stephen Hill) without 3x3 AP1 gamut matrices; linear RGB in/out.
[[nodiscard]] inline float aces_hill_channel(float x) noexcept {
    if (std::isnan(x) || x <= 0.0f) {
        return 0.0f;
    }
    if (!std::isfinite(x) || x >= 1e6f) {
        return 1.0f;
    }
    const float a = x * (x + 0.0245786f) - 0.000090537f;
    const float b = x * (0.983729f * x + 0.4329510f) + 0.238081f;
    return clamp01(a / std::max(b, 1e-6f));
}

[[nodiscard]] inline Vec3 tone_map_aces_hill(Vec3 linear_rgb) noexcept {
    return {
        aces_hill_channel(linear_rgb.x),
        aces_hill_channel(linear_rgb.y),
        aces_hill_channel(linear_rgb.z),
    };
}

[[nodiscard]] inline float agx_sigmoid(float x) noexcept {
    const float s = clamp01(x);
    const float x2 = s * s;
    const float x4 = x2 * x2;
    return clamp01(
        +15.5f * x4 * x2
        - 40.14f * x4 * s
        + 31.96f * x4
        - 6.868f * x2 * s
        + 0.4298f * x2
        + 0.1191f * s
        - 0.00232f
    );
}

// Scalar AgX log2+6th-order sigmoid approximation without 3x3 inset/outset matrices.
[[nodiscard]] inline Vec3 tone_map_agx(Vec3 linear_rgb) noexcept {
    auto encode = [](float c) noexcept -> float {
        if (std::isnan(c) || c <= 0.0f) {
            return agx_sigmoid(0.0f);
        }
        if (std::isinf(c)) {
            return agx_sigmoid(1.0f);
        }
        const float v = std::max(c, 1e-6f);
        const float ev = std::clamp(std::log2(v), kAgxMinEv, kAgxMaxEv);
        const float t = (ev - kAgxMinEv) / (kAgxMaxEv - kAgxMinEv);
        return agx_sigmoid(t);
    };
    return {encode(linear_rgb.x), encode(linear_rgb.y), encode(linear_rgb.z)};
}

}  // namespace chaos_vr::pbr

#endif  // CHAOS_VR_PBR_GLES32_REALISM_PIPELINE_HPP
