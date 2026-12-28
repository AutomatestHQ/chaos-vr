// SPDX-License-Identifier: MIT
#include "chaosvr/omni_projection_math.hpp"
#include "cvr_test.h"

#include <cmath>
#include <iostream>

using namespace chaosvr::omni;

int main() {
    // 1. EAC center of Front (-Z) & internal seam continuity (L<->F, F<->R, D<->B, B<->U).
    const Vec2f front = sampleEac3x2Mono({0.0f, 0.0f, -1.0f}, 1024);
    CVR_CHECK(std::fabs(front.u - 0.5f) < 1e-4f && std::fabs(front.v - 0.25f) < 1e-4f);
    const Vec2f lf_l = sampleEac3x2Mono({-1.0f, 0.0f, -0.999f}, 1024);
    const Vec2f lf_f = sampleEac3x2Mono({-0.999f, 0.0f, -1.0f}, 1024);
    const Vec2f fr_f = sampleEac3x2Mono({0.999f, 0.0f, -1.0f}, 1024);
    const Vec2f fr_r = sampleEac3x2Mono({1.0f, 0.0f, -0.999f}, 1024);
    const Vec2f db_d = sampleEac3x2Mono({0.0f, -1.0f, 0.999f}, 1024);
    const Vec2f db_b = sampleEac3x2Mono({0.0f, -0.999f, 1.0f}, 1024);
    const Vec2f bu_b = sampleEac3x2Mono({0.0f, 0.999f, 1.0f}, 1024);
    const Vec2f bu_u = sampleEac3x2Mono({0.0f, 1.0f, 0.999f}, 1024);
    CVR_CHECK(std::fabs(lf_l.u - lf_f.u) < 2e-3f && std::fabs(lf_l.v - lf_f.v) < 2e-3f);
    CVR_CHECK(std::fabs(fr_f.u - fr_r.u) < 2e-3f && std::fabs(fr_f.v - fr_r.v) < 2e-3f);
    CVR_CHECK(std::fabs(db_d.u - db_b.u) < 2e-3f && std::fabs(db_d.v - db_b.v) < 2e-3f);
    CVR_CHECK(std::fabs(bu_b.u - bu_u.u) < 2e-3f && std::fabs(bu_b.v - bu_u.v) < 2e-3f);

    // 2. EAC half-texel seam guard keeps face edges strictly inside tile bounds.
    const float edge_lo = eacAxisFromLinear(-1.0f, 512);
    const float edge_hi = eacAxisFromLinear(1.0f, 512);
    CVR_CHECK(edge_lo >= (0.5f / 512.0f) - 1e-6f);
    CVR_CHECK(edge_hi <= 1.0f - (0.5f / 512.0f) + 1e-6f);

    // 3. VR180 equidistant fisheye splits L/R halves cleanly & masks rear hemisphere.
    const Vec2f fish_l = sampleVr180EquidistantFisheye({0.0f, 0.0f, -1.0f}, false);
    const Vec2f fish_r = sampleVr180EquidistantFisheye({0.0f, 0.0f, -1.0f}, true);
    const Vec2f fish_back = sampleVr180EquidistantFisheye({0.0f, 0.0f, 1.0f}, false);
    CVR_CHECK(std::fabs(fish_l.u - 0.25f) < 1e-4f && std::fabs(fish_l.v - 0.5f) < 1e-4f);
    CVR_CHECK(std::fabs(fish_r.u - 0.75f) < 1e-4f && std::fabs(fish_r.v - 0.5f) < 1e-4f);
    CVR_CHECK(fish_back.u < 0.0f && fish_back.v < 0.0f);

    // 4. CardoO 40mm lateral chromatic aberration scales R < G < B monotonically.
    const RgbUvSample ca = prewarpCardooChromatic({0.4f, 0.3f});
    CVR_CHECK(ca.r.u < ca.g.u && ca.g.u < ca.b.u);
    CVR_CHECK(std::fabs(CardooLensCaConfig{}.k1 - 0.22f) < 1e-6f);

    // 5. RGB-D 6DoF micro-parallax strictly respects <= 1.5 deg total disparity & attenuates edges.
    const float shift_flat = computeRgbdSafeUvShift(1.0f, 0.01f, 1.0f, 4.0f, 96.0f);
    const float shift_cap = computeRgbdSafeUvShift(1.0f, 0.01f, 1.0f, 1.5f, 96.0f);
    const float shift_edge = computeRgbdSafeUvShift(1.0f, 0.40f, 1.0f, 1.5f, 96.0f);
    CVR_CHECK(std::fabs(shift_flat - shift_cap) < 1e-6f);
    CVR_CHECK(std::fabs(shift_edge) < 1e-6f);
    CVR_CHECK(std::isfinite(computeRgbdSafeUvShift(std::nanf(""), 0.0f, 1.0f, 1.5f, 0.0f)));

    // 6. Comfort vignette narrows smoothly from 100 deg to 55 deg under fast yaw.
    CVR_CHECK(std::fabs(computeComfortVignetteFovDeg(10.0f) - 100.0f) < 1e-4f);
    CVR_CHECK(std::fabs(computeComfortVignetteFovDeg(150.0f) - 55.0f) < 1e-4f);
    const float mid_fov = computeComfortVignetteFovDeg(77.5f);
    CVR_CHECK(mid_fov > 60.0f && mid_fov < 95.0f);

    // 7. FOA ACN-SN3D rotation maps AmbiX front (+X) to right (-Y) under 90 deg left head yaw.
    const auto out_dir = rotateFoaAcnSn3dByInverseHead({1.0f, 0.0f, 0.0f, 1.0f}, 0.0f, 0.70710678f, 0.0f, 0.70710678f);
    CVR_CHECK(std::fabs(out_dir[0] - 1.0f) < 1e-5f);
    CVR_CHECK(std::fabs(out_dir[1] + 1.0f) < 1e-4f);
    CVR_CHECK(std::fabs(out_dir[2]) < 1e-4f && std::fabs(out_dir[3]) < 1e-4f);

    // 8. WCAG 2.3.1 flash limiter suppresses 10 Hz strobe, 120 Hz ramp bypass, and NaN poison.
    WcagFlashLimiter limiter;
    int large_jumps = 0;
    float prev = 0.0f;
    for (int i = 0; i < 20; ++i) {
        const float safe = limiter.filterLuma(i * 0.05, (i % 2 == 0) ? 0.05f : 0.95f);
        if (i > 0 && std::fabs(safe - prev) >= 0.10f) ++large_jumps;
        prev = safe;
    }
    CVR_CHECK(large_jumps <= 5);
    const float clamped_ramp = limiter.filterLuma(1.00, 0.05f);
    CVR_CHECK(clamped_ramp >= 0.85f);
    CVR_CHECK(std::isfinite(limiter.filterLuma(1.01, std::nanf(""))));
    CVR_CHECK(limiter.filterLuma(0.0, 0.2f) == 0.2f && limiter.activeTransitionsInWindow() == 0);

    // Real 120 Hz 6 Hz triangle ramp (0.090/frame) must NOT bypass last_dir_ == 0.
    WcagFlashLimiter ramp_limiter;
    for (int f = 0; f < 120; ++f) {
        const int phase = f % 20;
        const float tri = (phase < 10) ? (0.05f + 0.09f * phase) : (0.95f - 0.09f * (phase - 10));
        ramp_limiter.filterLuma(f / 120.0, tri);
    }
    CVR_CHECK(ramp_limiter.activeTransitionsInWindow() <= 4);

    return cvr_test::summary("w8_omni_projections");
}
