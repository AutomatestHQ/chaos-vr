// SPDX-License-Identifier: MIT
#pragma once

#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>
#include <limits>
#include "chaosvr/dibr_synth.h"
#include "chaosvr/thermal_governor.h"

namespace chaosvr {

constexpr double kAtw120HzBudgetMs = 1000.0 / 120.0;  // 8.333333 ms per 120 Hz scanout frame
constexpr float kStereoPi = 3.14159265358979323846f;

enum class StereoUvLayout : uint8_t {
    Flat2D = 0,
    FullSbs = 1,
    HalfSbs = 2,
    FullOu = 3,
    HalfOu = 4,
    Vr180Sbs = 6,
    Vr360Ou = 8,
    Vr360Sbs = 9,
};

struct UvCoord {
    float u = 0.5f;
    float v = 0.5f;
};

// Orthonormal 3x3 OpenGL Y-up basis packed as 3 columns: Right (0..2), Up (3..5), Back (6..8).
struct Mat3Basis {
    std::array<float, 9> m = {
        1.0f, 0.0f, 0.0f,
        0.0f, 1.0f, 0.0f,
        0.0f, 0.0f, 1.0f,
    };

    static Mat3Basis identity() { return Mat3Basis{}; }
};

inline bool isFiniteBasis(const Mat3Basis& b) {
    for (float v : b.m) {
        if (!std::isfinite(v)) return false;
    }
    return true;
}

inline Mat3Basis orthonormalizeBasis(Mat3Basis b) {
    constexpr float kEps = 1e-5f;
    if (!isFiniteBasis(b)) return Mat3Basis::identity();

    const float b_len = std::sqrt(b.m[6] * b.m[6] + b.m[7] * b.m[7] + b.m[8] * b.m[8]);
    if (b_len < kEps) return Mat3Basis::identity();
    const float bx = b.m[6] / b_len;
    const float by = b.m[7] / b_len;
    const float bz = b.m[8] / b_len;

    // Right = normalize(Up x Back)
    float rx = b.m[4] * bz - b.m[5] * by;
    float ry = b.m[5] * bx - b.m[3] * bz;
    float rz = b.m[3] * by - b.m[4] * bx;
    const float r_len = std::sqrt(rx * rx + ry * ry + rz * rz);
    if (r_len < kEps) return Mat3Basis::identity();
    rx /= r_len;
    ry /= r_len;
    rz /= r_len;

    // Up = Back x Right
    const float ux = by * rz - bz * ry;
    const float uy = bz * rx - bx * rz;
    const float uz = bx * ry - by * rx;

    b.m = {rx, ry, rz, ux, uy, uz, bx, by, bz};
    return b;
}

inline bool isOrthonormalRightHanded(const Mat3Basis& b, float eps = 1e-3f) {
    if (!isFiniteBasis(b)) return false;
    for (int c = 0; c < 3; ++c) {
        const float x = b.m[static_cast<size_t>(c * 3)];
        const float y = b.m[static_cast<size_t>(c * 3 + 1)];
        const float z = b.m[static_cast<size_t>(c * 3 + 2)];
        const float len = std::sqrt(x * x + y * y + z * z);
        if (std::fabs(len - 1.0f) > eps) return false;
    }
    const float dot_ru = b.m[0] * b.m[3] + b.m[1] * b.m[4] + b.m[2] * b.m[5];
    const float dot_rb = b.m[0] * b.m[6] + b.m[1] * b.m[7] + b.m[2] * b.m[8];
    const float dot_ub = b.m[3] * b.m[6] + b.m[4] * b.m[7] + b.m[5] * b.m[8];
    if (std::fabs(dot_ru) > eps || std::fabs(dot_rb) > eps || std::fabs(dot_ub) > eps) return false;

    const float det =
        b.m[0] * (b.m[4] * b.m[8] - b.m[5] * b.m[7]) -
        b.m[3] * (b.m[1] * b.m[8] - b.m[2] * b.m[7]) +
        b.m[6] * (b.m[1] * b.m[5] - b.m[2] * b.m[4]);
    return std::fabs(det - 1.0f) <= eps;
}

// Mirrors VrImuMath.basisFromYawPitch: positive yaw looks right (+X), positive pitch looks up (+Y), zero roll.
inline Mat3Basis basisFromYawPitchRad(float yaw_rad, float pitch_rad) {
    const float cy = std::cos(yaw_rad);
    const float sy = std::sin(yaw_rad);
    const float cp = std::cos(pitch_rad);
    const float sp = std::sin(pitch_rad);
    Mat3Basis b;
    b.m = {
        cy, 0.0f, sy,
        -sy * sp, cp, cy * sp,
        -sy * cp, -sp, cy * cp,
    };
    return orthonormalizeBasis(b);
}

inline float computeYawRadFromBasis(const Mat3Basis& b) {
    const float fx = -b.m[6];
    const float fy = -b.m[7];
    const float fz = -b.m[8];
    const float fh_len = std::sqrt(fx * fx + fz * fz);
    if (std::isfinite(fh_len) && fh_len > 0.15f) {
        return std::atan2(-fx, -fz);
    }
    const float sign = (fy >= 0.0f) ? -1.0f : 1.0f;
    const float ux = b.m[3] * sign;
    const float uz = b.m[5] * sign;
    const float uh_len = std::sqrt(ux * ux + uz * uz);
    if (std::isfinite(uh_len) && uh_len > 1e-5f) {
        return std::atan2(-ux, -uz);
    }
    return 0.0f;
}

inline float computePitchRadFromBasis(const Mat3Basis& b) {
    const float fx = -b.m[6];
    const float fy = -b.m[7];
    const float fz = -b.m[8];
    const float h_len = std::sqrt(fx * fx + fz * fz);
    return std::atan2(fy, h_len);
}

// Yaw-only gravity-locked recenter around GL +Y: aligns horizontal Forward onto -Z while keeping pitch & roll intact.
inline Mat3Basis recenterYawOnlyBasis(const Mat3Basis& raw_basis, float recenter_yaw_rad) {
    const float cy = std::cos(-recenter_yaw_rad);
    const float sy = std::sin(-recenter_yaw_rad);
    Mat3Basis out;
    for (int c = 0; c < 3; ++c) {
        const size_t idx = static_cast<size_t>(c * 3);
        const float vx = raw_basis.m[idx];
        const float vy = raw_basis.m[idx + 1];
        const float vz = raw_basis.m[idx + 2];
        out.m[idx] = vx * cy + vz * sy;
        out.m[idx + 1] = vy;
        out.m[idx + 2] = -vx * sy + vz * cy;
    }
    return orthonormalizeBasis(out);
}

// Composes head basis onto a coaster deck heading rotated by heading_deg around GL +Y (0, +90, -90, 180 deg).
inline Mat3Basis composeCoasterHeading(float heading_deg, const Mat3Basis& head_basis) {
    const float rad = heading_deg * (kStereoPi / 180.0f);
    const Mat3Basis cart = basisFromYawPitchRad(rad, 0.0f);
    Mat3Basis out;
    for (int c = 0; c < 3; ++c) {
        const size_t h_off = static_cast<size_t>(c * 3);
        const float hx = head_basis.m[h_off];
        const float hy = head_basis.m[h_off + 1];
        const float hz = head_basis.m[h_off + 2];
        out.m[h_off] = cart.m[0] * hx + cart.m[3] * hy + cart.m[6] * hz;
        out.m[h_off + 1] = cart.m[1] * hx + cart.m[4] * hy + cart.m[7] * hz;
        out.m[h_off + 2] = cart.m[2] * hx + cart.m[5] * hy + cart.m[8] * hz;
    }
    return orthonormalizeBasis(out);
}

inline int normalizeRotationDeg(int deg) {
    int r = deg % 360;
    if (r < 0) r += 360;
    if (r >= 45 && r < 135) return 90;
    if (r >= 135 && r < 225) return 180;
    if (r >= 225 && r < 315) return 270;
    return 0;
}

// Exact C++20 mirror of ChaosVrGlRenderer.kt applyRotationDeg for 0/90/180/270 deg buffer UV transforms.
inline UvCoord applyDisplayRotationUv(UvCoord uv, int rotation_deg) {
    const float u = std::clamp(std::isfinite(uv.u) ? uv.u : 0.5f, 0.0f, 1.0f);
    const float v = std::clamp(std::isfinite(uv.v) ? uv.v : 0.5f, 0.0f, 1.0f);
    switch (normalizeRotationDeg(rotation_deg)) {
        case 90:
            return UvCoord{1.0f - v, u};
        case 180:
            return UvCoord{1.0f - u, 1.0f - v};
        case 270:
            return UvCoord{v, 1.0f - u};
        default:
            return UvCoord{u, v};
    }
}

// Splits stereo eyes in display space BEFORE rotating buffer UVs (matching ChaosVrGlRenderer.kt).
inline UvCoord computeDisplaySpaceStereoUv(UvCoord fit_uv,
                                           StereoUvLayout layout,
                                           bool right_eye,
                                           int rotation_deg) {
    const float u = std::clamp(std::isfinite(fit_uv.u) ? fit_uv.u : 0.5f, 0.0f, 1.0f);
    const float v = std::clamp(std::isfinite(fit_uv.v) ? fit_uv.v : 0.5f, 0.0f, 1.0f);
    UvCoord eye_uv{u, v};
    switch (layout) {
        case StereoUvLayout::FullSbs:
        case StereoUvLayout::HalfSbs:
        case StereoUvLayout::Vr180Sbs:
        case StereoUvLayout::Vr360Sbs:
            eye_uv = right_eye ? UvCoord{0.5f + u * 0.5f, v} : UvCoord{u * 0.5f, v};
            break;
        case StereoUvLayout::FullOu:
        case StereoUvLayout::HalfOu:
        case StereoUvLayout::Vr360Ou:
            // Top half L (v in [0.5, 1.0] in GL bottom-left UV), bottom half R (v in [0.0, 0.5]).
            eye_uv = right_eye ? UvCoord{u, v * 0.5f} : UvCoord{u, 0.5f + v * 0.5f};
            break;
        case StereoUvLayout::Flat2D:
        default:
            break;
    }
    return applyDisplayRotationUv(eye_uv, rotation_deg);
}

// Display-space horizontal DIBR stereo warp (strictly <= 1.5 deg comfort cap, convergence d=0.50)
// applied before buffer UV rotation. Pull-warp samples u + shift (near=1.0, right eye=+1 -> crossed pop-out)
// with optional two-tap disocclusion dampening matching ChaosVrGlRenderer.kt (d1 < d0 - 0.15 -> shift * 0.35).
inline UvCoord computeDibrDisplaySpaceUvWithDisocclusion(UvCoord fit_uv,
                                                         float depth01,
                                                         float warped_depth01,
                                                         float requested_parallax_deg,
                                                         float eye_sign,
                                                         int rotation_deg) {
    const float u = std::clamp(std::isfinite(fit_uv.u) ? fit_uv.u : 0.5f, 0.0f, 1.0f);
    const float v = std::clamp(std::isfinite(fit_uv.v) ? fit_uv.v : 0.5f, 0.0f, 1.0f);
    const float d0 = std::clamp(std::isfinite(depth01) ? depth01 : 0.5f, 0.0f, 1.0f);
    const float d1 = std::clamp(std::isfinite(warped_depth01) ? warped_depth01 : d0, 0.0f, 1.0f);
    const float safe_sign = (eye_sign >= 0.0f) ? 1.0f : -1.0f;
    DibrParams params{};
    params.parallax_deg = DibrSynthesizer::clampParallaxDeg(requested_parallax_deg);
    const float shift = DibrSynthesizer::computeDisparityNormalized(d0, params) * safe_sign;
    const float eff_shift = (d1 < d0 - 0.15f) ? (shift * 0.35f) : shift;
    const UvCoord shifted{std::clamp(u + eff_shift, 0.0f, 1.0f), v};
    return applyDisplayRotationUv(shifted, rotation_deg);
}

inline UvCoord computeDibrDisplaySpaceUv(UvCoord fit_uv,
                                         float depth01,
                                         float requested_parallax_deg,
                                         float eye_sign,
                                         int rotation_deg) {
    return computeDibrDisplaySpaceUvWithDisocclusion(
        fit_uv, depth01, depth01, requested_parallax_deg, eye_sign, rotation_deg);
}

struct AtwFramePacingTelemetry {
    ThermalTier tier = ThermalTier::Nominal;
    float sgsr_render_scale = 1.0f;
    double scaled_scene_gpu_ms = 0.0;
    double atw_warp_ms = 0.0;
    double total_frame_ms = 0.0;
    double budget_ms = kAtw120HzBudgetMs;
    bool within_120hz_budget = true;
    bool atw_lock_preserved = true;
};

// Models quadratic pixel-fill savings from SGSR resolution scaling plus dedicated ATW pre-warp pass.
// Fails closed (within_120hz_budget = false) on non-finite or negative telemetry inputs.
inline AtwFramePacingTelemetry evaluateThermalAtwFrameBudget(ThermalTier tier,
                                                             double baseline_scene_gpu_ms,
                                                             double atw_warp_ms) {
    const ThermalPolicy policy = AdpfThermalGovernor::policyForTier(tier);
    const bool valid_inputs = std::isfinite(baseline_scene_gpu_ms) && baseline_scene_gpu_ms >= 0.0 &&
                              std::isfinite(atw_warp_ms) && atw_warp_ms >= 0.0;
    AtwFramePacingTelemetry t{};
    t.tier = tier;
    t.sgsr_render_scale = policy.render_scale;
    t.budget_ms = kAtw120HzBudgetMs;
    t.atw_lock_preserved = policy.atw_lock_preserved;
    if (!valid_inputs) {
        t.scaled_scene_gpu_ms = std::numeric_limits<double>::quiet_NaN();
        t.atw_warp_ms = std::numeric_limits<double>::quiet_NaN();
        t.total_frame_ms = std::numeric_limits<double>::quiet_NaN();
        t.within_120hz_budget = false;
        return t;
    }
    const double pixel_area_scale = static_cast<double>(policy.render_scale) * static_cast<double>(policy.render_scale);
    // 70% fragment-bound (scales with render_scale^2), 30% fixed vertex/submit overhead.
    const double scaled_scene = baseline_scene_gpu_ms * (0.30 + 0.70 * pixel_area_scale);
    const double total_ms = scaled_scene + atw_warp_ms;

    t.scaled_scene_gpu_ms = scaled_scene;
    t.atw_warp_ms = atw_warp_ms;
    t.total_frame_ms = total_ms;
    t.within_120hz_budget = (atw_warp_ms <= kAtw120HzBudgetMs) && (total_ms <= kAtw120HzBudgetMs);
    return t;
}

inline double srgbChannelToLinear(uint8_t c) {
    const double s = static_cast<double>(c) / 255.0;
    return (s <= 0.03928) ? (s / 12.92) : std::pow((s + 0.055) / 1.055, 2.4);
}

inline double computeWcagContrastRatio(uint8_t r1, uint8_t g1, uint8_t b1,
                                       uint8_t r2, uint8_t g2, uint8_t b2) {
    const double l1 = 0.2126 * srgbChannelToLinear(r1) +
                      0.7152 * srgbChannelToLinear(g1) +
                      0.0722 * srgbChannelToLinear(b1);
    const double l2 = 0.2126 * srgbChannelToLinear(r2) +
                      0.7152 * srgbChannelToLinear(g2) +
                      0.0722 * srgbChannelToLinear(b2);
    const double hi = std::max(l1, l2);
    const double lo = std::min(l1, l2);
    return (hi + 0.05) / (lo + 0.05);
}

}  // namespace chaosvr
