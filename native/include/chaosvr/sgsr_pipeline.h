// SPDX-License-Identifier: MIT
#pragma once

#include <cstdint>
#include <vector>

namespace chaosvr {

enum class FrameStage : uint8_t {
    Source,
    DibrStereo,
    OpticalFlow,
    SgsrV1Spatial,
    SgsrV2Temporal,
    BilinearFast,
    AtwPreWarp,
    Scanout,
};

struct HaltonJitter {
    float x = 0.0f;
    float y = 0.0f;
};

struct SgsrConfig {
    int input_width = 1280;
    int input_height = 720;
    int target_eye_width = 1920;
    int target_eye_height = 1920;
    float sharpness = 0.85f;
    bool anti_ringing = true;
};

class SgsrPipeline {
public:
    static constexpr int kMin4kEqEyePx = 1920;

    // Enforces strict pre-warp ordering: Source -> [DIBR] -> [Flow] -> SGSR/Bilinear -> ATW -> Scanout.
    // Rejects ANY upscaling stage scheduled after AtwPreWarp.
    static bool validateFrameGraph(const std::vector<FrameStage>& stages);

    // Generates Halton(2, 3) sub-pixel jitter in [-0.5, +0.5] for SGSR v2 temporal accumulation.
    static HaltonJitter haltonJitter(uint32_t frame_index);

    static bool meets4kEquivalent(const SgsrConfig& cfg);
};

}  // namespace chaosvr
