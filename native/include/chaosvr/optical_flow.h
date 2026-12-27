// SPDX-License-Identifier: MIT
#pragma once

#include <array>
#include <cstdint>
#include <vector>

namespace chaosvr {

struct FlowFrameResult {
    bool interpolated = false;
    bool scene_cut_detected = false;
    bool blocked_by_widevine = false;
    bool occluded_fallback = false;
    float luma_sad = 0.0f;
    std::vector<uint8_t> output_luma;
};

// Lightweight pyramidal block-match optical-flow frame fill with hard scene-cut guard.
class OpticalFlowFrameFill {
public:
    static constexpr float kSceneCutSadThreshold = 42.0f;
    static constexpr float kSceneCutHistThreshold = 0.45f;
    static constexpr float kOcclusionConsistencyThreshold = 18.0f;

    void setWidevineTierBKillSwitch(bool active) { widevine_kill_switch_ = active; }
    bool isWidevineKillSwitchActive() const { return widevine_kill_switch_; }

    FlowFrameResult generateIntermediate(const std::vector<uint8_t>& prev_luma,
                                         const std::vector<uint8_t>& curr_luma,
                                         int width,
                                         int height,
                                         float alpha = 0.5f) const;

    static float computeSad(const std::vector<uint8_t>& a, const std::vector<uint8_t>& b);
    static float computeHistogramDelta(const std::vector<uint8_t>& a, const std::vector<uint8_t>& b);

private:
    bool widevine_kill_switch_ = false;
};

}  // namespace chaosvr
