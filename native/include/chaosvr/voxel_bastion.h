// SPDX-License-Identifier: MIT
#pragma once

#include <cstdint>

namespace chaosvr {

enum class HotbarSlot : uint8_t {
    Wall = 0,
    EmeraldBeacon = 1,
    Pick = 2,
};

enum class BastionAction : uint8_t {
    None,
    PlaceWall,
    LightEmeraldBeacon,
    HarvestCrystal,
    CycleHotbar,
    WalkForward,
    DawnCelebration,
};

// Pure 1-button + gaze grammar for Voxel Bastion (cozy 4-minute dusk-to-dawn loop).
class VoxelBastionStateMachine {
public:
    static constexpr float kHoldThresholdS = 0.4f;
    static constexpr float kHotbarPitchDeg = -60.0f;
    static constexpr float kNightDurationS = 240.0f;  // 4 minutes

    BastionAction onButtonPress(float pitch_deg, float hold_duration_s);
    void advanceTime(float dt_s);

    HotbarSlot activeSlot() const { return active_slot_; }
    float elapsedNightS() const { return elapsed_s_; }
    bool isDawnReached() const { return elapsed_s_ >= kNightDurationS; }
    float comfortVignette() const { return comfort_vignette_; }
    int beaconsLit() const { return beacons_lit_; }
    int wallsPlaced() const { return walls_placed_; }
    int emeraldShards() const { return emerald_shards_; }
    int shadowSpritesDissolved() const { return sprites_dissolved_; }

    void illuminateShadowSprite();

private:
    HotbarSlot active_slot_ = HotbarSlot::Wall;
    float elapsed_s_ = 0.0f;
    float comfort_vignette_ = 0.0f;
    int beacons_lit_ = 0;
    int walls_placed_ = 0;
    int emerald_shards_ = 0;
    int sprites_dissolved_ = 0;
};

}  // namespace chaosvr
