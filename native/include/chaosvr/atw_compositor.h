// SPDX-License-Identifier: MIT
#pragma once

#include <cstdint>
#include <vector>
#include "chaosvr/eye_ring.h"
#include "chaosvr/quaternion.h"

namespace chaosvr {

enum class ContextPriority {
    High,
    Medium,
    DefaultFallback,
};

enum class BufferMode {
    TripleBuffered,
    FrontBufferMutable,
};

struct AtwCapabilities {
    bool has_context_priority_ext = false;
    bool has_mutable_render_buffer = false;
    bool device_front_buffer_allowlisted = false;
    bool has_protected_content_ext = false;
};

struct AtwScanoutCommand {
    bool rendered = false;
    bool reused_previous_frame = false;
    uint64_t source_frame_id = 0;
    uint64_t scanout_timestamp_ns = 0;
    Quat delta_top{};
    Quat delta_bottom{};
};

class AtwCompositor {
public:
    explicit AtwCompositor(const AtwCapabilities& caps);

    static int negotiateRefreshRateHz(const std::vector<int>& supported_hz);

    ContextPriority compositorPriority() const { return compositor_priority_; }
    ContextPriority producerPriority() const { return producer_priority_; }
    BufferMode bufferMode(bool widevine_tier_b) const;
    bool supportsProtectedParallelContext() const { return caps_.has_protected_content_ext; }

    EyeTextureRing& eyeRing() { return ring_; }

    // Computes rolling-shutter scanline-aware 3DoF ATW delta quaternions (top/bottom).
    AtwScanoutCommand prepareScanout(uint64_t scanout_top_ns,
                                     uint64_t scanout_bottom_ns,
                                     const Quat& predicted_top,
                                     const Quat& predicted_bottom);

    uint64_t droppedFrames() const { return dropped_frames_; }
    uint64_t presentedFrames() const { return presented_frames_; }

private:
    AtwCapabilities caps_{};
    ContextPriority compositor_priority_ = ContextPriority::DefaultFallback;
    ContextPriority producer_priority_ = ContextPriority::DefaultFallback;
    EyeTextureRing ring_{};
    uint64_t last_presented_frame_id_ = 0;
    uint64_t presented_frames_ = 0;
    uint64_t dropped_frames_ = 0;
};

}  // namespace chaosvr
