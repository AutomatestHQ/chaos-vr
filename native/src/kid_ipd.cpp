// SPDX-License-Identifier: MIT
#include "chaosvr/kid_ipd.h"

#include <algorithm>
#include <cmath>

namespace chaosvr {

float KidIpdEngine::clampAndSnapMm(float requested_mm) {
    if (!std::isfinite(requested_mm)) {
        return kDefaultKidIpdMm;
    }
    const float clamped = std::clamp(requested_mm, kMinIpdMm, kMaxIpdMm);
    const float snapped = std::round(clamped / kStepMm) * kStepMm;
    return std::clamp(snapped, kMinIpdMm, kMaxIpdMm);
}

StereoViewports KidIpdEngine::computeEyeViewports(int display_width_px,
                                                  int display_height_px,
                                                  float xdpi,
                                                  float calibrated_dpi_scale,
                                                  float requested_ipd_mm,
                                                  int septum_guard_px) {
    StereoViewports vp;
    vp.ipd_mm = clampAndSnapMm(requested_ipd_mm);
    const float eff_dpi = std::max(80.0f, xdpi * std::clamp(calibrated_dpi_scale, 0.5f, 2.0f));
    vp.ipd_px = (vp.ipd_mm / 25.4f) * eff_dpi;

    const int half_w = std::max(1, display_width_px / 2);
    vp.septum_x_px = half_w;
    const int guard = std::clamp(septum_guard_px, 0, half_w / 4);
    const int max_eye_w = std::max(1, half_w - guard);

    // Inner eye edges strictly stop at septum +/- guard (zero bleed across nasal divider).
    const int left_center = std::clamp(static_cast<int>(std::lround(half_w - vp.ipd_px * 0.5f)),
                                       1, max_eye_w - 1);
    const int left_x0 = 0;
    const int left_w = std::min(max_eye_w, left_center * 2 + (half_w - left_center));
    vp.left = ScissorRect{left_x0, 0, std::clamp(left_w, 1, max_eye_w), display_height_px};

    const int right_x0 = std::min(display_width_px - 1, half_w + guard);
    const int right_w = std::max(1, display_width_px - right_x0);
    vp.right = ScissorRect{right_x0, 0, right_w, display_height_px};
    return vp;
}

}  // namespace chaosvr
