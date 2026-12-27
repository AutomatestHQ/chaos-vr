// SPDX-License-Identifier: MIT
#include "chaosvr/thermal_governor.h"

namespace chaosvr {

ThermalPolicy AdpfThermalGovernor::policyForTier(ThermalTier tier) {
    ThermalPolicy p;
    p.tier = tier;
    p.atw_lock_preserved = true;
    switch (tier) {
        case ThermalTier::Nominal:
            p.render_scale = 1.00f;
            p.world_upscaler = UpscalerChoice::SgsrV2Temporal;
            p.cinema_upscaler = UpscalerChoice::SgsrV1Spatial;
            p.optical_flow_enabled = true;
            p.depth_hz = 60;
            p.depth_paused_2d_safe = false;
            p.alert_dad_copilot = false;
            break;
        case ThermalTier::Light:
            p.render_scale = 0.85f;
            p.world_upscaler = UpscalerChoice::SgsrV1Spatial;
            p.cinema_upscaler = UpscalerChoice::SgsrV1Spatial;
            p.optical_flow_enabled = true;
            p.depth_hz = 30;
            p.depth_paused_2d_safe = false;
            p.alert_dad_copilot = false;
            break;
        case ThermalTier::Moderate:
            p.render_scale = 0.72f;
            p.world_upscaler = UpscalerChoice::SgsrV1LowSharp;
            p.cinema_upscaler = UpscalerChoice::SgsrV1LowSharp;
            p.optical_flow_enabled = false;
            p.depth_hz = 24;
            p.depth_paused_2d_safe = false;
            p.alert_dad_copilot = false;
            break;
        case ThermalTier::Severe:
            p.render_scale = 0.60f;
            p.world_upscaler = UpscalerChoice::BilinearFast;
            p.cinema_upscaler = UpscalerChoice::BilinearFast;
            p.optical_flow_enabled = false;
            p.depth_hz = 0;
            p.depth_paused_2d_safe = true;
            p.alert_dad_copilot = true;
            break;
    }
    return p;
}

ThermalTier AdpfThermalGovernor::update(float skin_temp_c, double now_s) {
    if (!initialized_) {
        initialized_ = true;
        last_transition_s_ = now_s;
        if (skin_temp_c >= kTier3EnterC) tier_ = ThermalTier::Severe;
        else if (skin_temp_c >= kTier2EnterC) tier_ = ThermalTier::Moderate;
        else if (skin_temp_c >= kTier1EnterC) tier_ = ThermalTier::Light;
        else tier_ = ThermalTier::Nominal;
        return tier_;
    }

    if (now_s - last_transition_s_ < kMinDwellSeconds) {
        return tier_;
    }

    ThermalTier next = tier_;
    switch (tier_) {
        case ThermalTier::Nominal:
            if (skin_temp_c >= kTier3EnterC) next = ThermalTier::Severe;
            else if (skin_temp_c >= kTier2EnterC) next = ThermalTier::Moderate;
            else if (skin_temp_c >= kTier1EnterC) next = ThermalTier::Light;
            break;
        case ThermalTier::Light:
            if (skin_temp_c >= kTier3EnterC) next = ThermalTier::Severe;
            else if (skin_temp_c >= kTier2EnterC) next = ThermalTier::Moderate;
            else if (skin_temp_c < (kTier1EnterC - kHysteresisC)) next = ThermalTier::Nominal;
            break;
        case ThermalTier::Moderate:
            if (skin_temp_c >= kTier3EnterC) next = ThermalTier::Severe;
            else if (skin_temp_c < (kTier2EnterC - kHysteresisC)) next = ThermalTier::Light;
            break;
        case ThermalTier::Severe:
            if (skin_temp_c < (kTier3EnterC - kHysteresisC)) next = ThermalTier::Moderate;
            break;
    }

    if (next != tier_) {
        tier_ = next;
        last_transition_s_ = now_s;
    }
    return tier_;
}

}  // namespace chaosvr
