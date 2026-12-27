// SPDX-License-Identifier: MIT
#pragma once

#include <cstdint>
#include <string>
#include <vector>
#include "chaosvr/thermal_governor.h"

namespace chaosvr {

enum class DepthBackend : uint8_t {
    Disabled2dSafe,
    Cvr3dSidecarBypass,
    QnnHtpW8A16,
    LiteRtGpuFp16,
};

struct DepthModelSpec {
    std::string model_id = "depth-anything-v2-small-w8a16";
    std::string expected_sha256;
    std::string observed_sha256;
    int input_width = 392;
    int input_height = 224;
    bool quantized_w8a16 = true;
};

struct DepthCapabilities {
    bool has_libqnn_htp = false;
    bool has_litert_gpu_fp16 = false;
    bool zero_copy_ahb_supported = true;
};

struct DepthFrameStatus {
    bool ingested = false;
    DepthBackend backend = DepthBackend::Disabled2dSafe;
    bool temporal_reset_on_cut = false;
    std::vector<float> stabilized_depth;
};

class DepthPipeline {
public:
    static constexpr int kStdWidth = 392;
    static constexpr int kStdHeight = 224;
    static constexpr int kFlagshipWidth = 518;
    static constexpr int kFlagshipHeight = 294;

    static DepthBackend selectBackend(const DepthCapabilities& caps,
                                      const DepthModelSpec& spec,
                                      bool widevine_tier_b,
                                      ThermalTier thermal_tier,
                                      bool verified_cvr3d_sidecar);

    static bool isValidSha256Hex(const std::string& s);

    // Edge-aware bilateral temporal EMA stabilizer with immediate reset on ADR-003 scene cuts.
    DepthFrameStatus processFrame(const DepthCapabilities& caps,
                                  const DepthModelSpec& spec,
                                  bool widevine_tier_b,
                                  ThermalTier thermal_tier,
                                  bool verified_cvr3d_sidecar,
                                  bool scene_cut,
                                  const std::vector<float>& raw_depth,
                                  const std::vector<float>& luma,
                                  float ema_alpha = 0.25f);

    uint64_t ingestedFrameCount() const { return ingested_frames_; }
    void resetTemporalHistory() { history_.clear(); }

private:
    std::vector<float> history_;
    uint64_t ingested_frames_ = 0;
};

}  // namespace chaosvr
