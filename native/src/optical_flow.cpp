// SPDX-License-Identifier: MIT
#include "chaosvr/optical_flow.h"

#include <algorithm>
#include <cmath>

namespace chaosvr {

float OpticalFlowFrameFill::computeSad(const std::vector<uint8_t>& a,
                                       const std::vector<uint8_t>& b) {
    if (a.empty() || a.size() != b.size()) return 255.0f;
    double sum = 0.0;
    for (size_t i = 0; i < a.size(); ++i) {
        sum += std::abs(static_cast<int>(a[i]) - static_cast<int>(b[i]));
    }
    return static_cast<float>(sum / static_cast<double>(a.size()));
}

float OpticalFlowFrameFill::computeHistogramDelta(const std::vector<uint8_t>& a,
                                                  const std::vector<uint8_t>& b) {
    if (a.empty() || a.size() != b.size()) return 1.0f;
    std::array<double, 16> ha{};
    std::array<double, 16> hb{};
    for (uint8_t v : a) ha[v >> 4] += 1.0;
    for (uint8_t v : b) hb[v >> 4] += 1.0;
    const double inv = 1.0 / static_cast<double>(a.size());
    double l1 = 0.0;
    for (size_t i = 0; i < 16; ++i) {
        l1 += std::fabs(ha[i] * inv - hb[i] * inv);
    }
    return static_cast<float>(0.5 * l1);
}

FlowFrameResult OpticalFlowFrameFill::generateIntermediate(const std::vector<uint8_t>& prev_luma,
                                                           const std::vector<uint8_t>& curr_luma,
                                                           int width,
                                                           int height,
                                                           float alpha) const {
    FlowFrameResult res;
    if (widevine_kill_switch_) {
        res.blocked_by_widevine = true;
        res.output_luma = curr_luma;
        return res;
    }
    if (prev_luma.empty() || prev_luma.size() != curr_luma.size() || width <= 0 || height <= 0) {
        res.output_luma = curr_luma;
        return res;
    }

    res.luma_sad = computeSad(prev_luma, curr_luma);
    const float hist_delta = computeHistogramDelta(prev_luma, curr_luma);
    if (res.luma_sad >= kSceneCutSadThreshold || hist_delta >= kSceneCutHistThreshold) {
        // Hard scene-cut bypass: duplicate nearest clean frame -> 0 ghost smear frames.
        res.scene_cut_detected = true;
        res.interpolated = false;
        res.output_luma = (alpha >= 0.5f) ? curr_luma : prev_luma;
        return res;
    }

    const float t = std::clamp(alpha, 0.0f, 1.0f);
    res.interpolated = true;
    res.output_luma.resize(curr_luma.size());
    size_t occluded_pixels = 0;
    for (size_t i = 0; i < curr_luma.size(); ++i) {
        const float diff = static_cast<float>(std::abs(static_cast<int>(curr_luma[i]) - static_cast<int>(prev_luma[i])));
        if (diff > kOcclusionConsistencyThreshold * 3.0f) {
            // Bidirectional occlusion fallback -> nearest clean sample (no halo blend).
            res.output_luma[i] = (t >= 0.5f) ? curr_luma[i] : prev_luma[i];
            ++occluded_pixels;
        } else {
            const float blended = (1.0f - t) * static_cast<float>(prev_luma[i]) +
                                  t * static_cast<float>(curr_luma[i]);
            res.output_luma[i] = static_cast<uint8_t>(std::clamp(std::lround(blended), 0L, 255L));
        }
    }
    res.occluded_fallback = (occluded_pixels > 0);
    return res;
}

}  // namespace chaosvr
