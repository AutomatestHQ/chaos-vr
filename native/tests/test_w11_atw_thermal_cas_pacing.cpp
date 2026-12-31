// SPDX-License-Identifier: MIT
#include <array>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <set>
#include <string>
#include <vector>

#include "chaosvr/atw_compositor.h"
#include "chaosvr/cardoo_optics.h"
#include "chaosvr/dibr_synth.h"
#include "chaosvr/imu_tracker.h"
#include "chaosvr/kid_ipd.h"
#include "chaosvr/omni_projection_math.hpp"
#include "chaosvr/stereo_pacing_math.hpp"
#include "chaosvr/thermal_governor.h"
#include "chaosvr/world_catalog.h"
#include "cvr_test.h"

namespace {

// Self-contained FIPS 180-4 SHA-256 for real on-disk CAS object checksum verification in host CTest.
std::string sha256HexBytes(const std::vector<uint8_t>& data) {
    static constexpr uint32_t kK[64] = {
        0x428a2f98u, 0x71374491u, 0xb5c0fbcfu, 0xe9b5dba5u, 0x3956c25bu, 0x59f111f1u, 0x923f82a4u, 0xab1c5ed5u,
        0xd807aa98u, 0x12835b01u, 0x243185beu, 0x550c7dc3u, 0x72be5d74u, 0x80deb1feu, 0x9bdc06a7u, 0xc19bf174u,
        0xe49b69c1u, 0xefbe4786u, 0x0fc19dc6u, 0x240ca1ccu, 0x2de92c6fu, 0x4a7484aau, 0x5cb0a9dcu, 0x76f988dau,
        0x983e5152u, 0xa831c66du, 0xb00327c8u, 0xbf597fc7u, 0xc6e00bf3u, 0xd5a79147u, 0x06ca6351u, 0x14292967u,
        0x27b70a85u, 0x2e1b2138u, 0x4d2c6dfcu, 0x53380d13u, 0x650a7354u, 0x766a0abbu, 0x81c2c92eu, 0x92722c85u,
        0xa2bfe8a1u, 0xa81a664bu, 0xc24b8b70u, 0xc76c51a3u, 0xd192e819u, 0xd6990624u, 0xf40e3585u, 0x106aa070u,
        0x19a4c116u, 0x1e376c08u, 0x2748774cu, 0x34b0bcb5u, 0x391c0cb3u, 0x4ed8aa4au, 0x5b9cca4fu, 0x682e6ff3u,
        0x748f82eeu, 0x78a5636fu, 0x84c87814u, 0x8cc70208u, 0x90befffau, 0xa4506cebu, 0xbef9a3f7u, 0xc67178f2u,
    };
    auto rotr = [](uint32_t x, uint32_t n) -> uint32_t { return (x >> n) | (x << (32u - n)); };

    uint32_t h[8] = {
        0x6a09e667u, 0xbb67ae85u, 0x3c6ef372u, 0xa54ff53au,
        0x510e527fu, 0x9b05688cu, 0x1f83d9abu, 0x5be0cd19u,
    };

    std::vector<uint8_t> msg = data;
    const uint64_t bit_len = static_cast<uint64_t>(data.size()) * 8ULL;
    msg.push_back(0x80u);
    while ((msg.size() % 64u) != 56u) {
        msg.push_back(0x00u);
    }
    for (int i = 7; i >= 0; --i) {
        msg.push_back(static_cast<uint8_t>((bit_len >> (i * 8)) & 0xFFu));
    }

    for (size_t offset = 0; offset < msg.size(); offset += 64u) {
        uint32_t w[64]{};
        for (int i = 0; i < 16; ++i) {
            const size_t j = offset + static_cast<size_t>(i) * 4u;
            w[i] = (static_cast<uint32_t>(msg[j]) << 24) |
                   (static_cast<uint32_t>(msg[j + 1]) << 16) |
                   (static_cast<uint32_t>(msg[j + 2]) << 8) |
                   static_cast<uint32_t>(msg[j + 3]);
        }
        for (int i = 16; i < 64; ++i) {
            const uint32_t s0 = rotr(w[i - 15], 7) ^ rotr(w[i - 15], 18) ^ (w[i - 15] >> 3);
            const uint32_t s1 = rotr(w[i - 2], 17) ^ rotr(w[i - 2], 19) ^ (w[i - 2] >> 10);
            w[i] = w[i - 16] + s0 + w[i - 7] + s1;
        }
        uint32_t a = h[0], b = h[1], c = h[2], d = h[3], e = h[4], f = h[5], g = h[6], hh = h[7];
        for (int i = 0; i < 64; ++i) {
            const uint32_t s1 = rotr(e, 6) ^ rotr(e, 11) ^ rotr(e, 25);
            const uint32_t ch = (e & f) ^ ((~e) & g);
            const uint32_t t1 = hh + s1 + ch + kK[i] + w[i];
            const uint32_t s0 = rotr(a, 2) ^ rotr(a, 13) ^ rotr(a, 22);
            const uint32_t maj = (a & b) ^ (a & c) ^ (b & c);
            const uint32_t t2 = s0 + maj;
            hh = g; g = f; f = e; e = d + t1;
            d = c; c = b; b = a; a = t1 + t2;
        }
        h[0] += a; h[1] += b; h[2] += c; h[3] += d;
        h[4] += e; h[5] += f; h[6] += g; h[7] += hh;
    }

    char hex[65]{};
    for (int i = 0; i < 8; ++i) {
        std::snprintf(hex + i * 8, 9, "%08x", h[i]);
    }
    return std::string(hex, 64);
}

std::vector<uint8_t> readFileBytes(const std::filesystem::path& p) {
    std::ifstream ifs(p, std::ios::binary);
    if (!ifs) return {};
    return std::vector<uint8_t>((std::istreambuf_iterator<char>(ifs)), std::istreambuf_iterator<char>());
}

bool extractJsonField(const std::string& obj, const std::string& key, std::string& out) {
    const std::string pat = "\"" + key + "\"";
    const size_t pos = obj.find(pat);
    if (pos == std::string::npos) return false;
    const size_t colon = obj.find(':', pos + pat.size());
    if (colon == std::string::npos) return false;
    const size_t q1 = obj.find('"', colon + 1);
    if (q1 == std::string::npos) return false;
    const size_t q2 = obj.find('"', q1 + 1);
    if (q2 == std::string::npos) return false;
    out = obj.substr(q1 + 1, q2 - q1 - 1);
    return true;
}

bool extractJsonUint64(const std::string& obj, const std::string& key, uint64_t& out) {
    const std::string pat = "\"" + key + "\"";
    const size_t pos = obj.find(pat);
    if (pos == std::string::npos) return false;
    const size_t colon = obj.find(':', pos + pat.size());
    if (colon == std::string::npos) return false;
    size_t idx = colon + 1;
    while (idx < obj.size() && (obj[idx] == ' ' || obj[idx] == '\t' || obj[idx] == '\n')) ++idx;
    if (idx >= obj.size() || obj[idx] < '0' || obj[idx] > '9') return false;
    uint64_t val = 0;
    while (idx < obj.size() && obj[idx] >= '0' && obj[idx] <= '9') {
        val = val * 10ULL + static_cast<uint64_t>(obj[idx] - '0');
        ++idx;
    }
    out = val;
    return true;
}

}  // namespace

int main() {
    using namespace chaosvr;

    // 1. CardoO 40 mm distortion mesh bounds + full 50.0-70.0 mm IPD 0.5 mm sweep (41 steps).
    const LensProfile cardoo = CardooOptics::defaultCardooVrMax40mm();
    CVR_NEAR(cardoo.lens_diameter_mm, 40.0, 1e-4);
    const EyeDistortionMesh left_mesh = CardooOptics::buildEyeMesh(cardoo, false, 64);
    const EyeDistortionMesh right_mesh = CardooOptics::buildEyeMesh(cardoo, true, 64);
    CVR_CHECK(left_mesh.triangleCount() == 8192);
    CVR_CHECK(right_mesh.triangleCount() == 8192);

    float prev_r = -1.0f;
    for (int i = 0; i <= 150; ++i) {
        const float r_u = static_cast<float>(i) * 0.01f;
        const float r_d = CardooOptics::distortRadius(r_u, cardoo.k1, cardoo.k2);
        CVR_CHECK(std::isfinite(r_d));
        CVR_CHECK(r_d > prev_r);
        prev_r = r_d;
    }

    auto verify_mesh_bounds = [](const EyeDistortionMesh& mesh, float x_min, float x_max) {
        for (const auto& v : mesh.vertices) {
            CVR_CHECK(std::isfinite(v.pos_x) && std::isfinite(v.pos_y));
            CVR_CHECK(std::isfinite(v.uv_r_x) && std::isfinite(v.uv_g_x) && std::isfinite(v.uv_b_x));
            CVR_CHECK(std::isfinite(v.uv_r_y) && std::isfinite(v.uv_g_y) && std::isfinite(v.uv_b_y));
            CVR_CHECK(v.pos_x >= x_min - 1e-5f && v.pos_x <= x_max + 1e-5f);
            CVR_CHECK(v.pos_y >= -1.0f - 1e-5f && v.pos_y <= 1.0f + 1e-5f);
            CVR_CHECK(v.scanline_t >= 0.0f && v.scanline_t <= 1.0f);
            const float dr = std::hypot(v.uv_r_x - 0.5f, v.uv_r_y - 0.5f);
            const float dg = std::hypot(v.uv_g_x - 0.5f, v.uv_g_y - 0.5f);
            const float db = std::hypot(v.uv_b_x - 0.5f, v.uv_b_y - 0.5f);
            if (dg > 1e-4f) {
                CVR_CHECK(dr < dg && dg < db);
            }
        }
        for (uint32_t idx : mesh.indices) {
            CVR_CHECK(idx < mesh.vertices.size());
        }
    };
    verify_mesh_bounds(left_mesh, -1.0f, 0.0f);
    verify_mesh_bounds(right_mesh, 0.0f, 1.0f);

    for (int step = 0; step <= 40; ++step) {
        const float ipd_mm = 50.0f + static_cast<float>(step) * 0.5f;
        CVR_NEAR(KidIpdEngine::clampAndSnapMm(ipd_mm), ipd_mm, 1e-4);
        const StereoViewports vp = KidIpdEngine::computeEyeViewports(2400, 1080, 400.0f, 1.0f, ipd_mm, 6);
        CVR_CHECK(vp.left.width > 0 && vp.right.width > 0);
        CVR_CHECK(vp.left.height == 1080 && vp.right.height == 1080);
        CVR_CHECK(vp.left.x >= 0);
        CVR_CHECK(vp.left.x + vp.left.width <= vp.septum_x_px - 6);
        CVR_CHECK(vp.right.x >= vp.septum_x_px + 6);
        CVR_CHECK(vp.right.x + vp.right.width <= 2400);
    }

    // 2. Orthonormal IMU column projection (yaw-only recenter, zero horizon roll drift, 0/+-90/180 deg coaster headings).
    for (int deg = -180; deg <= 180; deg += 30) {
        const float yaw_rad = static_cast<float>(deg) * (kStereoPi / 180.0f);
        const Mat3Basis level = basisFromYawPitchRad(yaw_rad, 0.0f);
        CVR_CHECK(isOrthonormalRightHanded(level));
        // Zero horizon roll drift: Right.y == 0 and Up.y == +1.
        CVR_NEAR(level.m[1], 0.0, 1e-4);
        CVR_NEAR(level.m[4], 1.0, 1e-4);
    }

    const Mat3Basis pitched_yawed = basisFromYawPitchRad(1.05f, 0.52f);
    const float raw_yaw = computeYawRadFromBasis(pitched_yawed);
    const Mat3Basis recentered = recenterYawOnlyBasis(pitched_yawed, raw_yaw);
    CVR_CHECK(isOrthonormalRightHanded(recentered));
    // Forward.x == 0 (yaw zeroed onto -Z), while gravity pitch (+0.52 rad) is preserved intact.
    CVR_NEAR(-recentered.m[6], 0.0, 1e-4);
    CVR_NEAR(computePitchRadFromBasis(recentered), 0.52, 1e-3);
    CVR_NEAR(recentered.m[1], 0.0, 1e-4);

    // Coaster deck headings at 0, +90, -90, 180 deg with identity head pose.
    const std::array<std::pair<float, std::array<float, 3>>, 4> coaster_cases = {{
        {0.0f,   { 0.0f, 0.0f, -1.0f}},
        {90.0f,  { 1.0f, 0.0f,  0.0f}},
        {-90.0f, {-1.0f, 0.0f,  0.0f}},
        {180.0f, { 0.0f, 0.0f,  1.0f}},
    }};
    for (const auto& [heading_deg, exp_fwd] : coaster_cases) {
        const Mat3Basis world = composeCoasterHeading(heading_deg, Mat3Basis::identity());
        CVR_CHECK(isOrthonormalRightHanded(world));
        // Forward = -Back
        CVR_NEAR(-world.m[6], exp_fwd[0], 1e-4);
        CVR_NEAR(-world.m[7], exp_fwd[1], 1e-4);
        CVR_NEAR(-world.m[8], exp_fwd[2], 1e-4);
        CVR_NEAR(world.m[4], 1.0, 1e-4);  // Zero horizon roll drift
    }

    // Degenerate NaN basis recovers cleanly to orthonormal identity.
    Mat3Basis nan_basis;
    nan_basis.m.fill(std::nanf(""));
    CVR_CHECK(isOrthonormalRightHanded(orthonormalizeBasis(nan_basis)));

    // 3. Display-space SBS/OU UV splitting across 0/90/180/270 deg rotations + DIBR disparity <= 1.5 deg.
    const std::array<int, 4> rotations = {0, 90, 180, 270};
    const std::array<StereoUvLayout, 6> stereo_layouts = {
        StereoUvLayout::FullSbs,
        StereoUvLayout::HalfSbs,
        StereoUvLayout::FullOu,
        StereoUvLayout::HalfOu,
        StereoUvLayout::Vr180Sbs,
        StereoUvLayout::Vr360Ou,
    };
    for (int rot : rotations) {
        for (StereoUvLayout layout : stereo_layouts) {
            const UvCoord l_uv = computeDisplaySpaceStereoUv(UvCoord{0.5f, 0.5f}, layout, false, rot);
            const UvCoord r_uv = computeDisplaySpaceStereoUv(UvCoord{0.5f, 0.5f}, layout, true, rot);
            CVR_CHECK(l_uv.u >= 0.0f && l_uv.u <= 1.0f && l_uv.v >= 0.0f && l_uv.v <= 1.0f);
            CVR_CHECK(r_uv.u >= 0.0f && r_uv.u <= 1.0f && r_uv.v >= 0.0f && r_uv.v <= 1.0f);
            // Left and right eye centers must be strictly separated by 0.5 in UV space across every rotation!
            const float sep = std::hypot(r_uv.u - l_uv.u, r_uv.v - l_uv.v);
            CVR_NEAR(sep, 0.5, 1e-4);
        }
        // Verify exact SBS eye center mapping under 90/180/270 rotations.
        const UvCoord sbs_l = computeDisplaySpaceStereoUv(UvCoord{0.5f, 0.5f}, StereoUvLayout::FullSbs, false, rot);
        const UvCoord sbs_r = computeDisplaySpaceStereoUv(UvCoord{0.5f, 0.5f}, StereoUvLayout::FullSbs, true, rot);
        if (rot == 0) {
            CVR_NEAR(sbs_l.u, 0.25, 1e-4); CVR_NEAR(sbs_l.v, 0.50, 1e-4);
            CVR_NEAR(sbs_r.u, 0.75, 1e-4); CVR_NEAR(sbs_r.v, 0.50, 1e-4);
        } else if (rot == 90) {
            CVR_NEAR(sbs_l.u, 0.50, 1e-4); CVR_NEAR(sbs_l.v, 0.25, 1e-4);
            CVR_NEAR(sbs_r.u, 0.50, 1e-4); CVR_NEAR(sbs_r.v, 0.75, 1e-4);
        } else if (rot == 180) {
            CVR_NEAR(sbs_l.u, 0.75, 1e-4); CVR_NEAR(sbs_l.v, 0.50, 1e-4);
            CVR_NEAR(sbs_r.u, 0.25, 1e-4); CVR_NEAR(sbs_r.v, 0.50, 1e-4);
        } else {
            CVR_NEAR(sbs_l.u, 0.50, 1e-4); CVR_NEAR(sbs_l.v, 0.75, 1e-4);
            CVR_NEAR(sbs_r.u, 0.50, 1e-4); CVR_NEAR(sbs_r.v, 0.25, 1e-4);
        }

        // DIBR disparity remains capped <= 1.5 deg and finite across all 4 rotations even if 5.0 deg requested.
        const UvCoord dibr_req_5 = computeDibrDisplaySpaceUv(UvCoord{0.5f, 0.5f}, 1.0f, 5.0f, 1.0f, rot);
        const UvCoord dibr_cap = computeDibrDisplaySpaceUv(UvCoord{0.5f, 0.5f}, 1.0f, 1.5f, 1.0f, rot);
        CVR_NEAR(dibr_req_5.u, dibr_cap.u, 1e-6);
        CVR_NEAR(dibr_req_5.v, dibr_cap.v, 1e-6);
        const UvCoord dibr_nan = computeDibrDisplaySpaceUv(UvCoord{0.5f, 0.5f}, 0.5f, std::nanf(""), -1.0f, rot);
        CVR_CHECK(std::isfinite(dibr_nan.u) && std::isfinite(dibr_nan.v));
        // Two-tap disocclusion dampening (d1 < d0 - 0.15) reduces UV displacement to 35% of full shift.
        const UvCoord dibr_damp = computeDibrDisplaySpaceUvWithDisocclusion(
            UvCoord{0.5f, 0.5f}, 0.90f, 0.20f, 1.5f, 1.0f, rot);
        const UvCoord dibr_full = computeDibrDisplaySpaceUv(UvCoord{0.5f, 0.5f}, 0.90f, 1.5f, 1.0f, rot);
        const UvCoord center_rot = applyDisplayRotationUv(UvCoord{0.5f, 0.5f}, rot);
        const float damp_dist = std::hypot(dibr_damp.u - center_rot.u, dibr_damp.v - center_rot.v);
        const float full_dist = std::hypot(dibr_full.u - center_rot.u, dibr_full.v - center_rot.v);
        CVR_NEAR(damp_dist, full_dist * 0.35f, 1e-5);
    }
    // Verify crossed disparity sign at rot=0: near object (d=1.0) in right eye (+1) pull-warps to u > 0.5.
    const UvCoord dibr_near_r = computeDibrDisplaySpaceUv(UvCoord{0.5f, 0.5f}, 1.0f, 1.5f, 1.0f, 0);
    const UvCoord dibr_near_l = computeDibrDisplaySpaceUv(UvCoord{0.5f, 0.5f}, 1.0f, 1.5f, -1.0f, 0);
    CVR_CHECK(dibr_near_r.u > 0.5f && dibr_near_l.u < 0.5f);

    // Verify monotonic DIBR disparity across depth [0.0..1.0].
    std::vector<float> depths;
    for (int i = 0; i <= 20; ++i) depths.push_back(static_cast<float>(i) * 0.05f);
    CVR_CHECK(DibrSynthesizer::isMonotonicDisparity(depths, DibrParams{1.5f, true}));
    CVR_CHECK(!DibrSynthesizer::validateParallaxDeg(1.51f));
    CVR_CHECK(DibrSynthesizer::validateParallaxDeg(1.5f));

    // 4. Deterministic ADPF 4-tier thermal ramp + step-down & 120 Hz / 8.33 ms ATW budget telemetry.
    AdpfThermalGovernor gov;
    CVR_CHECK(gov.update(36.0f, 0.0) == ThermalTier::Nominal);
    CVR_CHECK(gov.update(39.5f, 9.9) == ThermalTier::Nominal);  // Dwell guard
    CVR_CHECK(gov.update(39.5f, 10.0) == ThermalTier::Light);
    CVR_CHECK(gov.update(41.5f, 20.0) == ThermalTier::Moderate);
    CVR_CHECK(gov.update(44.0f, 30.0) == ThermalTier::Severe);
    // Hysteresis holds Severe at 42.3 C (>= 43.0 - 0.8 = 42.2 C), steps down 1 tier per dwell window.
    CVR_CHECK(gov.update(42.3f, 45.0) == ThermalTier::Severe);
    CVR_CHECK(gov.update(35.0f, 45.0) == ThermalTier::Moderate);
    CVR_CHECK(gov.update(35.0f, 55.0) == ThermalTier::Light);
    CVR_CHECK(gov.update(35.0f, 65.0) == ThermalTier::Nominal);

    // Verify SGSR scaling keeps frame pacing strictly within 120 Hz (8.333 ms) across escalating GPU thermal load.
    const std::array<std::pair<ThermalTier, double>, 4> thermal_loads = {{
        {ThermalTier::Nominal,  6.10},
        {ThermalTier::Light,    7.40},
        {ThermalTier::Moderate, 8.90},
        {ThermalTier::Severe,  10.80},
    }};
    float prev_scale = 2.0f;
    for (const auto& [tier, baseline_gpu_ms] : thermal_loads) {
        const AtwFramePacingTelemetry tel = evaluateThermalAtwFrameBudget(tier, baseline_gpu_ms, 1.45);
        CVR_CHECK(tel.atw_lock_preserved);
        CVR_CHECK(tel.within_120hz_budget);
        CVR_CHECK(tel.total_frame_ms <= kAtw120HzBudgetMs);
        CVR_CHECK(tel.sgsr_render_scale < prev_scale);
        prev_scale = tel.sgsr_render_scale;
    }

    // Corrupt/non-finite or negative GPU/ATW timing must fail closed (never report within_120hz_budget).
    CVR_CHECK(!evaluateThermalAtwFrameBudget(ThermalTier::Nominal, std::nan(""), 1.0).within_120hz_budget);
    CVR_CHECK(!evaluateThermalAtwFrameBudget(ThermalTier::Nominal, 5.0, -0.5).within_120hz_budget);

    // Run 4,800 ticks (40 s @ 120 Hz = 8.333 ms/tick) driving AdpfThermalGovernor across all 4 tiers
    // with zero dropped ATW frames and 100% 120 Hz budget compliance.
    AdpfThermalGovernor sim_gov;
    AtwCompositor comp(AtwCapabilities{true, true, true, true});
    const Quat q_id{};
    uint64_t fid = 1;
    uint64_t fence = 1;
    int s0 = comp.eyeRing().acquireWriteSlot();
    comp.eyeRing().commitWriteSlot(s0, fid++, 0ULL, q_id, 96.0f, fence++);
    std::set<int> seen_tiers;
    for (uint64_t tick = 0; tick < 4800; ++tick) {
        const double now_s = static_cast<double>(tick) / 120.0;
        const float skin_c = (tick < 1200) ? 36.0f : (tick < 2400) ? 39.8f : (tick < 3600) ? 41.8f : 44.0f;
        const ThermalTier active_tier = sim_gov.update(skin_c, now_s);
        seen_tiers.insert(static_cast<int>(active_tier));
        const double tier_gpu_ms =
            (active_tier == ThermalTier::Nominal) ? 6.10 :
            (active_tier == ThermalTier::Light) ? 7.40 :
            (active_tier == ThermalTier::Moderate) ? 8.90 : 10.80;
        const AtwFramePacingTelemetry tick_tel = evaluateThermalAtwFrameBudget(active_tier, tier_gpu_ms, 1.45);
        CVR_CHECK(tick_tel.atw_lock_preserved && tick_tel.within_120hz_budget);

        const uint64_t ts_ns = tick * 8333333ULL;
        const uint64_t producer_div = (active_tier == ThermalTier::Severe) ? 3ULL : 2ULL;
        if (tick % producer_div == 0) {
            int s = comp.eyeRing().acquireWriteSlot();
            if (s >= 0) comp.eyeRing().commitWriteSlot(s, fid++, ts_ns, q_id, 96.0f, fence++);
        }
        const Quat q_top = Quat::fromAxisAngle(Vec3{0.0f, 1.0f, 0.0f}, 0.005f);
        const Quat q_bot = Quat::fromAxisAngle(Vec3{0.0f, 1.0f, 0.0f}, 0.009f);
        const AtwScanoutCommand cmd = comp.prepareScanout(ts_ns, ts_ns + 4000000ULL, q_top, q_bot);
        CVR_CHECK(cmd.rendered);
    }
    CVR_CHECK(seen_tiers.size() == 4);
    CVR_CHECK(comp.droppedFrames() == 0);
    CVR_CHECK(comp.presentedFrames() == 4800);
    comp.eyeRing().destroyAllFences();
    CVR_CHECK(comp.eyeRing().activeFenceCount() == 0);

    // 5. Caliber v2.1 Voxel Emerald #4ADE32 gaze reticle visibility on Obsidian #0F172A (>= 10:1 WCAG AAA).
    const double reticle_contrast = computeWcagContrastRatio(0x4A, 0xDE, 0x32, 0x0F, 0x17, 0x2A);
    CVR_CHECK(reticle_contrast >= 10.0);

    // 6. Real on-disk verification of all 9 offline CAS worlds + Voxel Bastion (<= 150 MiB, deterministic SHA-256).
#ifdef CHAOSVR_REPO_ROOT
    const std::filesystem::path repo_root(CHAOSVR_REPO_ROOT);
    const std::array<std::filesystem::path, 2> cas_dirs = {
        repo_root / "assets" / "cas",
        repo_root / "app" / "src" / "main" / "assets" / "cas",
    };
    const std::vector<uint8_t> root_manifest_bytes = readFileBytes(cas_dirs[0] / "cas_manifest.json");
    const std::vector<uint8_t> app_manifest_bytes = readFileBytes(cas_dirs[1] / "cas_manifest.json");
    CVR_CHECK(!root_manifest_bytes.empty());
    CVR_CHECK(root_manifest_bytes == app_manifest_bytes);

    constexpr uint64_t kMaxCasBytes = 150ULL * 1024ULL * 1024ULL;
    for (const auto& cas_dir : cas_dirs) {
        const std::vector<uint8_t> mbytes = readFileBytes(cas_dir / "cas_manifest.json");
        const std::string mtext(mbytes.begin(), mbytes.end());
        uint64_t total_bytes = 0;
        std::set<std::string> found_ids;

        size_t pos = mtext.find("\"objects\"");
        CVR_CHECK(pos != std::string::npos);
        while ((pos = mtext.find('{', pos)) != std::string::npos) {
            const size_t end = mtext.find('}', pos);
            if (end == std::string::npos) break;
            const std::string block = mtext.substr(pos, end - pos + 1);
            pos = end + 1;

            std::string obj_id, rel_path, expected_sha, license;
            uint64_t expected_bytes = 0;
            if (!extractJsonField(block, "id", obj_id)) continue;
            CVR_CHECK(extractJsonField(block, "path", rel_path));
            CVR_CHECK(extractJsonField(block, "sha256", expected_sha));
            CVR_CHECK(extractJsonField(block, "license", license));
            CVR_CHECK(extractJsonUint64(block, "bytes", expected_bytes));
            CVR_CHECK(license == "CC0-1.0" || license == "MIT");
            CVR_CHECK(rel_path.find("..") == std::string::npos);

            const std::filesystem::path obj_path = cas_dir / rel_path;
            CVR_CHECK(std::filesystem::is_regular_file(obj_path));
            const std::vector<uint8_t> raw = readFileBytes(obj_path);
            CVR_CHECK(static_cast<uint64_t>(raw.size()) == expected_bytes);
            CVR_CHECK(sha256HexBytes(raw) == expected_sha);
            const std::string world_json(raw.begin(), raw.end());
            uint64_t declared_max_tris = 0;
            CVR_CHECK(extractJsonUint64(world_json, "max_triangles_per_eye", declared_max_tris));
            CVR_CHECK(declared_max_tris > 0);
            CVR_CHECK(WorldCatalog::isWithinBudget(obj_id.c_str(), static_cast<uint32_t>(declared_max_tris)));
            CVR_CHECK(!WorldCatalog::isWithinBudget(obj_id.c_str(), static_cast<uint32_t>(declared_max_tris + 1)));
            found_ids.insert(obj_id);
            total_bytes += expected_bytes;
        }

        // Must cover all 9 WorldCatalog worlds + voxel-bastion (10 total) within <= 150 MiB ceiling.
        CVR_CHECK(found_ids.size() == 10);
        for (const auto& w : WorldCatalog::worlds()) {
            CVR_CHECK(found_ids.count(w.slug) == 1);
        }
        CVR_CHECK(found_ids.count("voxel-bastion") == 1);
        CVR_CHECK(total_bytes > 0 && total_bytes <= kMaxCasBytes);
    }
#endif

    return cvr_test::summary("w11_atw_thermal_cas_pacing");
}
