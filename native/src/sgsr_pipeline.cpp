// SPDX-License-Identifier: MIT
#include "chaosvr/sgsr_pipeline.h"

namespace chaosvr {

namespace {

float radicalInverse(uint32_t index, uint32_t base) {
    float result = 0.0f;
    float inv_base = 1.0f / static_cast<float>(base);
    float f = inv_base;
    while (index > 0) {
        result += f * static_cast<float>(index % base);
        index /= base;
        f *= inv_base;
    }
    return result;
}

bool isUpscaleStage(FrameStage s) {
    return s == FrameStage::SgsrV1Spatial ||
           s == FrameStage::SgsrV2Temporal ||
           s == FrameStage::BilinearFast;
}

}  // namespace

bool SgsrPipeline::validateFrameGraph(const std::vector<FrameStage>& stages) {
    if (stages.empty() || stages.front() != FrameStage::Source) {
        return false;
    }
    bool saw_upscale = false;
    bool saw_atw = false;
    bool saw_scanout = false;
    for (FrameStage s : stages) {
        if (saw_scanout) {
            return false;
        }
        if (isUpscaleStage(s)) {
            if (saw_atw) {
                return false;  // Zero post-warp upscaling allowed.
            }
            saw_upscale = true;
        } else if (s == FrameStage::DibrStereo || s == FrameStage::OpticalFlow) {
            if (saw_upscale || saw_atw) {
                return false;
            }
        } else if (s == FrameStage::AtwPreWarp) {
            if (saw_atw) {
                return false;
            }
            saw_atw = true;
        } else if (s == FrameStage::Scanout) {
            if (!saw_atw) {
                return false;
            }
            saw_scanout = true;
        }
    }
    return saw_upscale && saw_atw && saw_scanout;
}

HaltonJitter SgsrPipeline::haltonJitter(uint32_t frame_index) {
    const uint32_t idx = (frame_index % 16U) + 1U;
    return HaltonJitter{
        radicalInverse(idx, 2U) - 0.5f,
        radicalInverse(idx, 3U) - 0.5f,
    };
}

bool SgsrPipeline::meets4kEquivalent(const SgsrConfig& cfg) {
    return cfg.target_eye_width >= kMin4kEqEyePx && cfg.target_eye_height >= kMin4kEqEyePx;
}

}  // namespace chaosvr
