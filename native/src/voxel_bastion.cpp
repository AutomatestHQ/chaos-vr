// SPDX-License-Identifier: MIT
#include "chaosvr/voxel_bastion.h"

#include <algorithm>

namespace chaosvr {

BastionAction VoxelBastionStateMachine::onButtonPress(float pitch_deg, float hold_duration_s) {
    if (hold_duration_s >= kHoldThresholdS) {
        // Comfort-vignetted smooth gaze walk.
        comfort_vignette_ = 0.65f;
        return BastionAction::WalkForward;
    }

    comfort_vignette_ = 0.0f;
    if (pitch_deg <= kHotbarPitchDeg) {
        const uint8_t next = static_cast<uint8_t>((static_cast<int>(active_slot_) + 1) % 3);
        active_slot_ = static_cast<HotbarSlot>(next);
        return BastionAction::CycleHotbar;
    }

    switch (active_slot_) {
        case HotbarSlot::Wall:
            ++walls_placed_;
            return BastionAction::PlaceWall;
        case HotbarSlot::EmeraldBeacon:
            ++beacons_lit_;
            return BastionAction::LightEmeraldBeacon;
        case HotbarSlot::Pick:
            ++emerald_shards_;
            return BastionAction::HarvestCrystal;
    }
    return BastionAction::None;
}

void VoxelBastionStateMachine::advanceTime(float dt_s) {
    if (dt_s <= 0.0f) return;
    elapsed_s_ = std::min(kNightDurationS, elapsed_s_ + dt_s);
    comfort_vignette_ = std::max(0.0f, comfort_vignette_ - dt_s * 2.0f);
}

void VoxelBastionStateMachine::illuminateShadowSprite() {
    // Non-violent: goofy Shadow Sprites dissolve into #4ADE32 Voxel Emerald sparkles.
    if (beacons_lit_ > 0) {
        ++sprites_dissolved_;
        ++emerald_shards_;
    }
}

}  // namespace chaosvr
