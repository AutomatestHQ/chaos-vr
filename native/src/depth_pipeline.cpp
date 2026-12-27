// SPDX-License-Identifier: MIT
#include "chaosvr/depth_pipeline.h"

#include <algorithm>
#include <cmath>

namespace chaosvr {

bool DepthPipeline::isValidSha256Hex(const std::string& s) {
    if (s.size() != 64) return false;
    for (char c : s) {
        const bool ok = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f');
        if (!ok) return false;
    }
    return true;
}

DepthBackend DepthPipeline::selectBackend(const DepthCapabilities& caps,
                                          const DepthModelSpec& spec,
                                          bool widevine_tier_b,
                                          ThermalTier thermal_tier,
                                          bool verified_cvr3d_sidecar) {
    // Hard fail-closed: Widevine Tier B protected media never feeds neural depth ingest.
    if (widevine_tier_b) {
        return DepthBackend::Disabled2dSafe;
    }
    if (verified_cvr3d_sidecar) {
        return DepthBackend::Cvr3dSidecarBypass;
    }
    if (thermal_tier == ThermalTier::Severe || !caps.zero_copy_ahb_supported) {
        return DepthBackend::Disabled2dSafe;
    }
    if (!spec.quantized_w8a16 ||
        !isValidSha256Hex(spec.expected_sha256) ||
        spec.expected_sha256 != spec.observed_sha256) {
        return DepthBackend::Disabled2dSafe;
    }
    if (caps.has_libqnn_htp) {
        return DepthBackend::QnnHtpW8A16;
    }
    if (caps.has_litert_gpu_fp16) {
        return DepthBackend::LiteRtGpuFp16;
    }
    return DepthBackend::Disabled2dSafe;
}

DepthFrameStatus DepthPipeline::processFrame(const DepthCapabilities& caps,
                                             const DepthModelSpec& spec,
                                             bool widevine_tier_b,
                                             ThermalTier thermal_tier,
                                             bool verified_cvr3d_sidecar,
                                             bool scene_cut,
                                             const std::vector<float>& raw_depth,
                                             const std::vector<float>& luma,
                                             float ema_alpha) {
    DepthFrameStatus out;
    out.backend = selectBackend(caps, spec, widevine_tier_b, thermal_tier, verified_cvr3d_sidecar);
    if (out.backend == DepthBackend::Disabled2dSafe ||
        out.backend == DepthBackend::Cvr3dSidecarBypass ||
        raw_depth.empty() ||
        raw_depth.size() != luma.size()) {
        out.ingested = false;
        return out;
    }

    out.ingested = true;
    ++ingested_frames_;

    if (scene_cut || history_.size() != raw_depth.size()) {
        history_ = raw_depth;
        out.temporal_reset_on_cut = scene_cut;
        out.stabilized_depth = history_;
        return out;
    }

    const float base_a = std::clamp(ema_alpha, 0.05f, 1.0f);
    out.stabilized_depth.resize(raw_depth.size());
    for (size_t i = 0; i < raw_depth.size(); ++i) {
        // Edge-aware bilateral weighting: preserve crisp depth boundaries while smoothing flat shots.
        const float depth_diff = std::fabs(raw_depth[i] - history_[i]);
        const float edge_weight = std::exp(-depth_diff * 4.0f);
        const float a = std::clamp(base_a * (2.0f - edge_weight), base_a, 1.0f);
        history_[i] = (1.0f - a) * history_[i] + a * raw_depth[i];
        out.stabilized_depth[i] = history_[i];
    }
    return out;
}

}  // namespace chaosvr
