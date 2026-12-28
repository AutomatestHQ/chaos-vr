// SPDX-License-Identifier: MIT
#pragma once

#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>
#include <deque>

namespace chaosvr::omni {

constexpr double kPi = 3.14159265358979323846;
constexpr float kMaxKidParallaxDeg = 1.5f;

inline float safeFinite(float v, float fallback = 0.0f) {
    return std::isfinite(v) ? v : fallback;
}

struct Vec2f {
    float u;
    float v;
};

struct Vec3f {
    float x;
    float y;
    float z;
};

struct RgbUvSample {
    Vec2f r;
    Vec2f g;
    Vec2f b;
};

// Defaults match authoritative native/include/chaosvr/cardoo_optics.h.
struct CardooLensCaConfig {
    float k1 = 0.22f;
    float k2 = 0.10f;
    float scale_r = 0.992f;
    float scale_g = 1.000f;
    float scale_b = 1.011f;
};

// Maps linear cubemap face coordinate [-1, 1] to YouTube Equi-Angular Cubemap [0, 1]
// with half-texel seam clamping so adjacent 3x2 faces never bleed.
inline float eacAxisFromLinear(float lin_coord, int face_px = 1024) {
    const float clamped = std::clamp(safeFinite(lin_coord), -1.0f, 1.0f);
    const float raw = static_cast<float>((2.0 / kPi) * std::atan(static_cast<double>(clamped)) + 0.5);
    const float half_texel = 0.5f / static_cast<float>(std::max(16, face_px));
    return std::clamp(raw, half_texel, 1.0f - half_texel);
}

// Projects a unit 3D view ray (OpenGL Y-up, -Z forward) into a 3x2 YouTube EAC atlas UV.
// Standard YouTube EAC 3x2 layout (continuous top Left-Front-Right & 90-deg rotated Bottom-Back-Top):
// Top row (v in [0, 0.5]):    Left (-X), Front (-Z), Right (+X)
// Bottom row (v in [0.5, 1]): Bottom (-Y), Back (+Z), Top (+Y) rotated by (u, v) -> (v, -u).
inline Vec2f sampleEac3x2Mono(Vec3f ray, int face_px = 1024) {
    const float rx = safeFinite(ray.x);
    const float ry = safeFinite(ray.y);
    const float rz = safeFinite(ray.z, -1.0f);
    const float ax = std::fabs(rx);
    const float ay = std::fabs(ry);
    const float az = std::fabs(rz);
    int col = 1;
    int row = 0;
    float lx = 0.0f;
    float ly = 0.0f;

    if (az >= ax && az >= ay) {
        const float d = std::max(1e-6f, az);
        if (rz <= 0.0f) {
            // Front (-Z): row 0, col 1
            row = 0; col = 1;
            lx = rx / d;
            ly = -ry / d;
        } else {
            // Back (+Z): row 1, col 1 (rotated 90 deg: unfolded (u=+x, v=+y) -> (lx=+y, ly=-x))
            row = 1; col = 1;
            lx = ry / d;
            ly = -rx / d;
        }
    } else if (ax >= ay) {
        const float d = std::max(1e-6f, ax);
        if (rx < 0.0f) {
            // Left (-X): row 0, col 0 (right edge touches Front -Z)
            row = 0; col = 0;
            lx = -rz / d;
            ly = -ry / d;
        } else {
            // Right (+X): row 0, col 2 (left edge touches Front -Z)
            row = 0; col = 2;
            lx = rz / d;
            ly = -ry / d;
        }
    } else {
        const float d = std::max(1e-6f, ay);
        if (ry < 0.0f) {
            // Bottom (-Y): row 1, col 0 (rotated 90 deg: (u=+x, v=+z) -> (lx=+z, ly=-x))
            row = 1; col = 0;
            lx = rz / d;
            ly = -rx / d;
        } else {
            // Top (+Y): row 1, col 2 (rotated 90 deg: (u=+x, v=-z) -> (lx=-z, ly=-x))
            row = 1; col = 2;
            lx = -rz / d;
            ly = -rx / d;
        }
    }

    const float fu = eacAxisFromLinear(lx, face_px);
    const float fv = eacAxisFromLinear(ly, face_px);
    return Vec2f{
        (static_cast<float>(col) + fu) / 3.0f,
        (static_cast<float>(row) + fv) * 0.5f,
    };
}

// Projects a forward hemisphere ray (-Z forward) into SBS Dual-Fisheye VR180 UV.
// Returns {-1, -1} for rear-hemisphere (z > 0) or non-finite rays so callers mask cleanly.
// right_eye=false -> u in [0.0, 0.5], right_eye=true -> u in [0.5, 1.0].
inline Vec2f sampleVr180EquidistantFisheye(Vec3f ray, bool right_eye, float radius_scale = 0.98f) {
    if (!std::isfinite(ray.x) || !std::isfinite(ray.y) || !std::isfinite(ray.z)) {
        return Vec2f{-1.0f, -1.0f};
    }
    const double rx = static_cast<double>(ray.x);
    const double ry = static_cast<double>(ray.y);
    const double rz = static_cast<double>(ray.z);
    const double len = std::sqrt(std::max(1e-18, rx * rx + ry * ry + rz * rz));
    const double nx = rx / len;
    const double ny = ry / len;
    const double nz = -rz / len;  // +1 directly forward
    if (nz < 0.0) {
        return Vec2f{-1.0f, -1.0f};
    }
    const double scale = std::clamp(static_cast<double>(safeFinite(radius_scale, 0.98f)), 0.1, 1.0);
    const double theta = std::acos(std::clamp(nz, -1.0, 1.0));
    const double r_norm = std::clamp(theta / (0.5 * kPi), 0.0, 1.0) * scale;
    const double planar = std::sqrt(nx * nx + ny * ny);
    const double dx = (planar > 1e-6) ? (nx / planar) * r_norm : 0.0;
    const double dy = (planar > 1e-6) ? (-ny / planar) * r_norm : 0.0;
    const float eye_u = static_cast<float>(0.5 + 0.5 * dx);
    const float eye_v = static_cast<float>(0.5 + 0.5 * dy);
    return Vec2f{
        (right_eye ? 0.5f : 0.0f) + 0.5f * std::clamp(eye_u, 0.001f, 0.999f),
        std::clamp(eye_v, 0.001f, 0.999f),
    };
}

// Per-channel Brown-Conrady pre-warp with lateral chromatic aberration compensation
// for CardoO VR Max 40mm aspherical resin lenses.
inline RgbUvSample prewarpCardooChromatic(Vec2f tan_angle, const CardooLensCaConfig& cfg = {}) {
    const float u = std::clamp(safeFinite(tan_angle.u), -4.0f, 4.0f);
    const float v = std::clamp(safeFinite(tan_angle.v), -4.0f, 4.0f);
    const float r2 = u * u + v * v;
    const float poly = 1.0f + cfg.k1 * r2 + cfg.k2 * r2 * r2;
    auto warp_chan = [&](float s) {
        return Vec2f{u * poly * s, v * poly * s};
    };
    return RgbUvSample{warp_chan(cfg.scale_r), warp_chan(cfg.scale_g), warp_chan(cfg.scale_b)};
}

// Clamps seated RGB-D 6DoF depth-mesh UV shift so total peak-to-peak disparity (d=0..1)
// stays <= 1.5 deg and fades disocclusion rubber-sheeting across steep silhouettes (|grad_d| > 0.14).
inline float computeRgbdSafeUvShift(
    float normalized_depth,
    float depth_gradient_abs,
    float head_lateral_offset_norm,
    float parallax_deg = 1.0f,
    float hfov_deg = 96.0f
) {
    const float safe_deg = std::clamp(safeFinite(parallax_deg, 1.0f), 0.0f, kMaxKidParallaxDeg);
    const float safe_hfov = std::clamp(safeFinite(hfov_deg, 96.0f), 30.0f, 150.0f);
    const float d = std::clamp(safeFinite(normalized_depth, 0.5f), 0.0f, 1.0f);
    const float grad = std::max(0.0f, safeFinite(depth_gradient_abs, 1.0f));
    const float lateral = std::clamp(safeFinite(head_lateral_offset_norm, 0.0f), -1.0f, 1.0f);
    const float max_frac = std::tan(safe_deg * static_cast<float>(kPi / 180.0)) /
                           (2.0f * std::tan(0.5f * safe_hfov * static_cast<float>(kPi / 180.0)));
    const float edge_atten = 1.0f - std::clamp((grad - 0.14f) / 0.20f, 0.0f, 1.0f);
    return (d - 0.5f) * max_frac * lateral * edge_atten;
}

// Dynamic peripheral comfort vignette: returns effective visible FOV [55.0, 100.0] deg.
inline float computeComfortVignetteFovDeg(float angular_vel_deg_s, float linear_accel_m_s2 = 0.0f) {
    const float w_factor = std::clamp((std::fabs(safeFinite(angular_vel_deg_s)) - 45.0f) / 65.0f, 0.0f, 1.0f);
    const float a_factor = std::clamp((std::fabs(safeFinite(linear_accel_m_s2)) - 2.5f) / 6.0f, 0.0f, 1.0f);
    const float t = std::max(w_factor, a_factor);
    const float smooth = t * t * (3.0f - 2.0f * t);
    return 100.0f - smooth * (100.0f - 55.0f);
}

// Rotates First-Order Ambisonics (AmbiX ACN-SN3D: W, Y, Z, X with X=front, Y=left, Z=up)
// into head-local space via OpenGL Y-up/-Z-forward inverse head quaternion q_head^-1.
inline std::array<float, 4> rotateFoaAcnSn3dByInverseHead(
    const std::array<float, 4>& wyzx,
    float qx, float qy, float qz, float qw
) {
    const double dqx = static_cast<double>(safeFinite(qx));
    const double dqy = static_cast<double>(safeFinite(qy));
    const double dqz = static_cast<double>(safeFinite(qz));
    const double dqw = static_cast<double>(safeFinite(qw, 1.0f));
    const double norm = std::sqrt(std::max(1e-18, dqx * dqx + dqy * dqy + dqz * dqz + dqw * dqw));
    const float ix = static_cast<float>(-dqx / norm);
    const float iy = static_cast<float>(-dqy / norm);
    const float iz = static_cast<float>(-dqz / norm);
    const float iw = static_cast<float>(dqw / norm);

    // AmbiX (X=front, Y=left, Z=up) -> OpenGL (gx=-Y, gy=+Z, gz=-X).
    const float vx = -safeFinite(wyzx[1]);
    const float vy = safeFinite(wyzx[2]);
    const float vz = -safeFinite(wyzx[3]);

    const float tx = 2.0f * (iy * vz - iz * vy);
    const float ty = 2.0f * (iz * vx - ix * vz);
    const float tz = 2.0f * (ix * vy - iy * vx);

    const float rx = vx + iw * tx + (iy * tz - iz * ty);
    const float ry = vy + iw * ty + (iz * tx - ix * tz);
    const float rz = vz + iw * tz + (ix * ty - iy * tx);

    // OpenGL (rx, ry, rz) -> AmbiX (X=-rz, Y=-rx, Z=+ry).
    return {safeFinite(wyzx[0]), -rx, ry, -rz};
}

// WCAG 2.3.1 general-flash rolling 1.0-second clamp (< 3 flashes/s = <= 4 opposing reversals).
// Tracks extrema anchors rather than frame-to-frame deltas so 120 Hz / slow ramps cannot bypass.
class WcagFlashLimiter {
public:
    static constexpr float kFlashDeltaThreshold = 0.10f;
    static constexpr float kFlashDarkBaselineMax = 0.80f;
    static constexpr float kSafeExcursionCap = 0.085f;

    float filterLuma(double timestamp_s, float target_luma) {
        if (!std::isfinite(timestamp_s) || !std::isfinite(target_luma)) {
            return last_luma_;
        }
        const float clamped = std::clamp(target_luma, 0.0f, 1.0f);
        if (!initialized_ || timestamp_s < last_timestamp_s_) {
            initialized_ = true;
            transition_times_.clear();
            last_timestamp_s_ = timestamp_s;
            last_luma_ = clamped;
            anchor_luma_ = clamped;
            last_dir_ = 0;
            return clamped;
        }
        last_timestamp_s_ = timestamp_s;
        while (!transition_times_.empty() && (timestamp_s - transition_times_.front()) > 1.0) {
            transition_times_.pop_front();
        }
        const float delta = clamped - anchor_luma_;
        const int dir = (delta > 0.0f) ? 1 : (delta < 0.0f ? -1 : 0);
        if (last_dir_ == 0) {
            if (std::fabs(delta) >= kFlashDeltaThreshold) {
                if (std::min(clamped, anchor_luma_) < kFlashDarkBaselineMax) {
                    last_dir_ = dir;
                }
                anchor_luma_ = clamped;
            } else if (std::min(clamped, anchor_luma_) >= kFlashDarkBaselineMax) {
                anchor_luma_ = clamped;
            }
            last_luma_ = clamped;
            return clamped;
        }
        if (dir == last_dir_) {
            if (transition_times_.size() >= 4) {
                // While rate-limited, freeze anchor so alternating drops/clamps cannot creep.
                last_luma_ = std::clamp(clamped, std::max(0.0f, anchor_luma_ - kSafeExcursionCap),
                                        std::min(1.0f, anchor_luma_ + kSafeExcursionCap));
                return last_luma_;
            }
            anchor_luma_ = (dir > 0) ? std::max(anchor_luma_, clamped) : std::min(anchor_luma_, clamped);
            last_luma_ = clamped;
            return clamped;
        }
        if (std::fabs(delta) >= kFlashDeltaThreshold && std::min(clamped, anchor_luma_) < kFlashDarkBaselineMax) {
            if (transition_times_.size() >= 4) {
                last_luma_ = std::clamp(anchor_luma_ + (dir > 0 ? kSafeExcursionCap : -kSafeExcursionCap), 0.0f, 1.0f);
                return last_luma_;
            }
            transition_times_.push_back(timestamp_s);
            last_dir_ = dir;
            anchor_luma_ = clamped;
            last_luma_ = clamped;
            return clamped;
        }
        last_luma_ = clamped;
        return clamped;
    }

    std::size_t activeTransitionsInWindow() const { return transition_times_.size(); }

private:
    bool initialized_ = false;
    double last_timestamp_s_ = 0.0;
    float last_luma_ = 0.0f;
    float anchor_luma_ = 0.0f;
    int last_dir_ = 0;
    std::deque<double> transition_times_{};
};

}  // namespace chaosvr::omni
