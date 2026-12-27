// SPDX-License-Identifier: MIT
#include "chaosvr/eye_ring.h"

namespace chaosvr {

int EyeTextureRing::acquireWriteSlot() {
    // Prefer an idle unready slot first; otherwise overwrite oldest non-compositor slot.
    int oldest_idx = -1;
    uint64_t oldest_frame = UINT64_MAX;
    for (int i = 0; i < kSlotCount; ++i) {
        if (slots_[i].in_use_by_compositor || slots_[i].in_use_by_producer) {
            continue;
        }
        if (!slots_[i].ready) {
            slots_[i].slot_index = i;
            slots_[i].in_use_by_producer = true;
            return i;
        }
        if (slots_[i].frame_id < oldest_frame) {
            oldest_frame = slots_[i].frame_id;
            oldest_idx = i;
        }
    }
    if (oldest_idx >= 0) {
        // Retire overwritten slot's prior fence cleanly.
        if (slots_[oldest_idx].fence_handle != 0) {
            slots_[oldest_idx].fence_handle = 0;
            --active_fences_;
            ++fences_destroyed_;
        }
        slots_[oldest_idx].in_use_by_producer = true;
        slots_[oldest_idx].ready = false;
    }
    return oldest_idx;
}

void EyeTextureRing::commitWriteSlot(int slot_index, uint64_t frame_id, uint64_t timestamp_ns,
                                     const Quat& render_pose, float eye_fov_deg,
                                     uint64_t fence_handle) {
    if (slot_index < 0 || slot_index >= kSlotCount) {
        return;
    }
    EyeRingSlot& slot = slots_[slot_index];
    if (slot.fence_handle != 0) {
        --active_fences_;
        ++fences_destroyed_;
    }
    slot.slot_index = slot_index;
    slot.frame_id = frame_id;
    slot.render_timestamp_ns = timestamp_ns;
    slot.render_pose = render_pose.normalized();
    slot.eye_fov_deg = eye_fov_deg;
    slot.fence_handle = fence_handle;
    if (fence_handle != 0) {
        ++active_fences_;
        ++fences_created_;
    }
    slot.in_use_by_producer = false;
    slot.ready = true;
}

const EyeRingSlot* EyeTextureRing::acquireLatestReadyForCompositor() {
    int best_idx = -1;
    uint64_t best_frame = 0;
    for (int i = 0; i < kSlotCount; ++i) {
        if (!slots_[i].ready || slots_[i].in_use_by_producer) {
            continue;
        }
        if (slots_[i].frame_id >= best_frame) {
            best_frame = slots_[i].frame_id;
            best_idx = i;
        }
    }
    if (best_idx < 0) {
        if (last_compositor_slot_ >= 0 && slots_[last_compositor_slot_].ready) {
            slots_[last_compositor_slot_].in_use_by_compositor = true;
            return &slots_[last_compositor_slot_];
        }
        return nullptr;
    }
    if (last_compositor_slot_ >= 0 && last_compositor_slot_ != best_idx) {
        slots_[last_compositor_slot_].in_use_by_compositor = false;
    }
    slots_[best_idx].in_use_by_compositor = true;
    last_compositor_slot_ = best_idx;
    return &slots_[best_idx];
}

void EyeTextureRing::releaseCompositorSlot(int slot_index) {
    if (slot_index < 0 || slot_index >= kSlotCount) {
        return;
    }
    slots_[slot_index].in_use_by_compositor = false;
}

void EyeTextureRing::destroyAllFences() {
    for (auto& slot : slots_) {
        if (slot.fence_handle != 0) {
            slot.fence_handle = 0;
            --active_fences_;
            ++fences_destroyed_;
        }
        slot.in_use_by_compositor = false;
        slot.in_use_by_producer = false;
        slot.ready = false;
    }
    last_compositor_slot_ = -1;
}

}  // namespace chaosvr
