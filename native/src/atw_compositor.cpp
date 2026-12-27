// SPDX-License-Identifier: MIT
#include "chaosvr/atw_compositor.h"

namespace chaosvr {

AtwCompositor::AtwCompositor(const AtwCapabilities& caps) : caps_(caps) {
    if (caps_.has_context_priority_ext) {
        compositor_priority_ = ContextPriority::High;
        producer_priority_ = ContextPriority::Medium;
    } else {
        compositor_priority_ = ContextPriority::DefaultFallback;
        producer_priority_ = ContextPriority::DefaultFallback;
    }
}

int AtwCompositor::negotiateRefreshRateHz(const std::vector<int>& supported_hz) {
    constexpr int kPreferred[] = {120, 90, 60};
    for (int target : kPreferred) {
        for (int hz : supported_hz) {
            if (hz == target) {
                return target;
            }
        }
    }
    return 60;
}

BufferMode AtwCompositor::bufferMode(bool widevine_tier_b) const {
    if (!widevine_tier_b &&
        caps_.has_mutable_render_buffer &&
        caps_.device_front_buffer_allowlisted) {
        return BufferMode::FrontBufferMutable;
    }
    return BufferMode::TripleBuffered;
}

AtwScanoutCommand AtwCompositor::prepareScanout(uint64_t scanout_top_ns,
                                                uint64_t scanout_bottom_ns,
                                                const Quat& predicted_top,
                                                const Quat& predicted_bottom) {
    (void)scanout_bottom_ns;
    AtwScanoutCommand cmd{};
    cmd.scanout_timestamp_ns = scanout_top_ns;

    const EyeRingSlot* slot = ring_.acquireLatestReadyForCompositor();
    if (slot == nullptr) {
        ++dropped_frames_;
        return cmd;
    }

    const Quat inv_render = slot->render_pose.inverse();
    cmd.rendered = true;
    cmd.reused_previous_frame = (slot->frame_id == last_presented_frame_id_ && presented_frames_ > 0);
    cmd.source_frame_id = slot->frame_id;
    cmd.delta_top = (predicted_top.normalized() * inv_render).normalized();
    cmd.delta_bottom = (predicted_bottom.normalized() * inv_render).normalized();

    last_presented_frame_id_ = slot->frame_id;
    ++presented_frames_;
    ring_.releaseCompositorSlot(slot->slot_index);
    return cmd;
}

}  // namespace chaosvr
