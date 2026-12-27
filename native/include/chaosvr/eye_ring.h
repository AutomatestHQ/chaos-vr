// SPDX-License-Identifier: MIT
#pragma once

#include <array>
#include <cstdint>
#include "chaosvr/quaternion.h"

namespace chaosvr {

// 3-slot stereo eye texture ring with GPU-side fence ref-counting (zero glFinish).
struct EyeRingSlot {
    int slot_index = -1;
    uint64_t frame_id = 0;
    uint64_t render_timestamp_ns = 0;
    Quat render_pose{};
    float eye_fov_deg = 96.0f;
    uint64_t fence_handle = 0;
    bool in_use_by_producer = false;
    bool in_use_by_compositor = false;
    bool ready = false;
};

class EyeTextureRing {
public:
    static constexpr int kSlotCount = 3;

    int acquireWriteSlot();
    void commitWriteSlot(int slot_index, uint64_t frame_id, uint64_t timestamp_ns,
                         const Quat& render_pose, float eye_fov_deg, uint64_t fence_handle);

    // Non-blocking acquisition of the latest committed slot for ATW compositor.
    const EyeRingSlot* acquireLatestReadyForCompositor();
    void releaseCompositorSlot(int slot_index);

    int activeFenceCount() const { return active_fences_; }
    uint64_t totalFencesCreated() const { return fences_created_; }
    uint64_t totalFencesDestroyed() const { return fences_destroyed_; }
    void destroyAllFences();

private:
    std::array<EyeRingSlot, kSlotCount> slots_{};
    int last_compositor_slot_ = -1;
    int active_fences_ = 0;
    uint64_t fences_created_ = 0;
    uint64_t fences_destroyed_ = 0;
};

}  // namespace chaosvr
