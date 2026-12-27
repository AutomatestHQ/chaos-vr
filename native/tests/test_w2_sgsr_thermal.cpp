// SPDX-License-Identifier: MIT
#include <vector>
#include "chaosvr/optical_flow.h"
#include "chaosvr/sgsr_pipeline.h"
#include "chaosvr/thermal_governor.h"
#include "cvr_test.h"

int main() {
    using namespace chaosvr;

    // 1. Strict pre-warp topology: SGSR must always precede ATW_PreWarp.
    CVR_CHECK(SgsrPipeline::validateFrameGraph({
        FrameStage::Source,
        FrameStage::DibrStereo,
        FrameStage::OpticalFlow,
        FrameStage::SgsrV1Spatial,
        FrameStage::AtwPreWarp,
        FrameStage::Scanout,
    }));
    CVR_CHECK(SgsrPipeline::validateFrameGraph({
        FrameStage::Source,
        FrameStage::SgsrV2Temporal,
        FrameStage::AtwPreWarp,
        FrameStage::Scanout,
    }));
    // Reject post-warp upscale.
    CVR_CHECK(!SgsrPipeline::validateFrameGraph({
        FrameStage::Source,
        FrameStage::AtwPreWarp,
        FrameStage::SgsrV1Spatial,
        FrameStage::Scanout,
    }));
    const HaltonJitter j = SgsrPipeline::haltonJitter(1);
    CVR_CHECK(j.x >= -0.5f && j.x <= 0.5f && j.y >= -0.5f && j.y <= 0.5f);
    CVR_CHECK(SgsrPipeline::meets4kEquivalent(SgsrConfig{}));

    // 2. Optical flow hard scene-cut detector (0 ghost frames) + Widevine Tier B kill-switch.
    OpticalFlowFrameFill flow;
    std::vector<uint8_t> dark(64 * 64, 15);
    std::vector<uint8_t> bright(64 * 64, 240);
    const FlowFrameResult cut = flow.generateIntermediate(dark, bright, 64, 64, 0.5f);
    CVR_CHECK(cut.scene_cut_detected);
    CVR_CHECK(!cut.interpolated);
    CVR_CHECK(cut.output_luma == bright);  // Zero smeared intermediate pixels.

    std::vector<uint8_t> f1(64 * 64, 100);
    std::vector<uint8_t> f2(64 * 64, 110);
    const FlowFrameResult mid = flow.generateIntermediate(f1, f2, 64, 64, 0.5f);
    CVR_CHECK(mid.interpolated);
    CVR_CHECK(!mid.scene_cut_detected);
    CVR_CHECK(mid.output_luma[0] == 105);

    flow.setWidevineTierBKillSwitch(true);
    const FlowFrameResult blocked = flow.generateIntermediate(f1, f2, 64, 64, 0.5f);
    CVR_CHECK(blocked.blocked_by_widevine);
    CVR_CHECK(!blocked.interpolated);

    // 3. ADPF 4-tier thermal governor: hysteresis (+/-0.8 C), >= 10 s dwell, 100% ATW lock.
    AdpfThermalGovernor gov;
    CVR_CHECK(gov.update(36.0f, 0.0) == ThermalTier::Nominal);
    CVR_CHECK(gov.update(40.0f, 5.0) == ThermalTier::Nominal);  // Blocked by 10 s dwell.
    CVR_CHECK(gov.update(40.0f, 10.5) == ThermalTier::Light);
    // Hysteresis prevents immediate bounce back at 38.6 C (>= 39.0 - 0.8 = 38.2 C).
    CVR_CHECK(gov.update(38.6f, 25.0) == ThermalTier::Light);
    CVR_CHECK(gov.update(38.0f, 30.0) == ThermalTier::Nominal);

    // Severe thermal stress >= 43.5 C preserves 100% ATW lock and alerts Dad Co-Pilot.
    CVR_CHECK(gov.update(43.5f, 45.0) == ThermalTier::Severe);
    const ThermalPolicy p3 = gov.currentPolicy();
    CVR_CHECK(p3.atw_lock_preserved);
    CVR_CHECK(p3.depth_paused_2d_safe);
    CVR_CHECK(!p3.optical_flow_enabled);
    CVR_CHECK(p3.alert_dad_copilot);
    CVR_NEAR(p3.render_scale, 0.60, 1e-4);

    return cvr_test::summary("w2_sgsr_thermal");
}
