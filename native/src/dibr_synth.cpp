// SPDX-License-Identifier: MIT
#include "chaosvr/dibr_synth.h"

#include <algorithm>
#include <cmath>

namespace chaosvr {

bool DibrSynthesizer::validateParallaxDeg(float requested_deg) {
    return std::isfinite(requested_deg) && requested_deg >= 0.0f && requested_deg <= kMaxParallaxDeg;
}

float DibrSynthesizer::clampParallaxDeg(float requested_deg) {
    if (!std::isfinite(requested_deg)) {
        return kDefaultParallaxDeg;
    }
    return std::clamp(requested_deg, 0.0f, kMaxParallaxDeg);
}

float DibrSynthesizer::computeDisparityNormalized(float depth01, const DibrParams& params) {
    const float safe_deg = clampParallaxDeg(params.parallax_deg);
    const float d = std::clamp(depth01, 0.0f, 1.0f);
    // Zero-parallax at convergence plane; strictly monotonic with depth (zero stereo inversion).
    const float max_shift = (safe_deg / 90.0f) * 0.5f;
    return (d - 0.5f) * 2.0f * max_shift;
}

bool DibrSynthesizer::isMonotonicDisparity(const std::vector<float>& increasing_depths,
                                           const DibrParams& params) {
    if (increasing_depths.size() < 2) return true;
    float prev = computeDisparityNormalized(increasing_depths.front(), params);
    for (size_t i = 1; i < increasing_depths.size(); ++i) {
        const float curr = computeDisparityNormalized(increasing_depths[i], params);
        if (curr < prev - 1e-7f) {
            return false;
        }
        prev = curr;
    }
    return true;
}

}  // namespace chaosvr
