// SPDX-License-Identifier: MIT
#pragma once

#include <cstdint>

namespace chaosvr {

enum class ThermalTier : uint8_t {
    Nominal = 0,   // < 39.0 C
    Light = 1,     // 39.0 - 41.0 C
    Moderate = 2,  // 41.0 - 43.0 C
    Severe = 3,    // >= 43.0 C
};

enum class UpscalerChoice : uint8_t {
    SgsrV2Temporal,
    SgsrV1Spatial,
    SgsrV1LowSharp,
    BilinearFast,
};

struct ThermalPolicy {
    ThermalTier tier = ThermalTier::Nominal;
    float render_scale = 1.0f;
    UpscalerChoice world_upscaler = UpscalerChoice::SgsrV2Temporal;
    UpscalerChoice cinema_upscaler = UpscalerChoice::SgsrV1Spatial;
    bool optical_flow_enabled = true;
    int depth_hz = 60;
    bool depth_paused_2d_safe = false;
    bool atw_lock_preserved = true;  // Non-negotiable invariant across ALL tiers.
    bool alert_dad_copilot = false;
};

class AdpfThermalGovernor {
public:
    static constexpr float kTier1EnterC = 39.0f;
    static constexpr float kTier2EnterC = 41.0f;
    static constexpr float kTier3EnterC = 43.0f;
    static constexpr float kHysteresisC = 0.8f;
    static constexpr double kMinDwellSeconds = 10.0;

    ThermalTier update(float skin_temp_c, double now_s);
    ThermalTier currentTier() const { return tier_; }
    ThermalPolicy currentPolicy() const { return policyForTier(tier_); }

    static ThermalPolicy policyForTier(ThermalTier tier);

private:
    ThermalTier tier_ = ThermalTier::Nominal;
    double last_transition_s_ = -1000.0;
    bool initialized_ = false;
};

}  // namespace chaosvr
