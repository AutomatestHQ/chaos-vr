// SPDX-License-Identifier: MIT
#pragma once

#include <vector>

namespace chaosvr {

struct DibrParams {
    float parallax_deg = 1.0f;       // Hard clamped <= 1.5 deg (kid default 1.0 deg)
    float convergence_dist_m = 2.5f; // >= 2.5 m comfort plane
};

class DibrSynthesizer {
public:
    static constexpr float kMaxParallaxDeg = 1.5f;
    static constexpr float kDefaultParallaxDeg = 1.0f;
    static constexpr float kMinConvergenceDistM = 2.5f;

    // Strictly rejects out-of-range parallax values (> 1.5 deg or < 0.0 deg) in host API.
    static bool validateParallaxDeg(float requested_deg);
    static float clampParallaxDeg(float requested_deg);

    // Computes signed horizontal disparity (monotonic in depth [0=far, 1=near]).
    static float computeDisparityNormalized(float depth01, const DibrParams& params);

    // Background-biased disocclusion validation & monotonic disparity check.
    static bool isMonotonicDisparity(const std::vector<float>& increasing_depths,
                                     const DibrParams& params);
};

}  // namespace chaosvr
