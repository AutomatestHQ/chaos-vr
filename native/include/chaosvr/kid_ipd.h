// SPDX-License-Identifier: MIT
#pragma once

namespace chaosvr {

struct ScissorRect {
    int x = 0;
    int y = 0;
    int width = 0;
    int height = 0;
};

struct StereoViewports {
    ScissorRect left{};
    ScissorRect right{};
    float ipd_mm = 54.0f;
    float ipd_px = 0.0f;
    int septum_x_px = 0;
};

class KidIpdEngine {
public:
    static constexpr float kMinIpdMm = 50.0f;
    static constexpr float kMaxIpdMm = 70.0f;
    static constexpr float kDefaultKidIpdMm = 54.0f;
    static constexpr float kStepMm = 0.5f;
    static constexpr float kComfortPlaneMinM = 2.0f;

    static float clampAndSnapMm(float requested_mm);

    static StereoViewports computeEyeViewports(int display_width_px,
                                               int display_height_px,
                                               float xdpi,
                                               float calibrated_dpi_scale,
                                               float requested_ipd_mm,
                                               int septum_guard_px = 4);
};

}  // namespace chaosvr
