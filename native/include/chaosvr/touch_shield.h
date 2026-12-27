// SPDX-License-Identifier: MIT
#pragma once

#include <cstdint>

namespace chaosvr {

enum class ShieldState : uint8_t {
    Shielded,
    Holding,
    AbortFlash,
    Unlocked,
};

// 5.0-second Visor Touch-Shield state machine with screen-edge capacitive deadzone.
class VisorTouchShield {
public:
    static constexpr double kHoldThresholdS = 5.0;
    static constexpr double kHoldToleranceS = 0.1;
    static constexpr float kEdgeDeadzoneFrac = 0.08f;

    bool isEdgeGhostTouch(float norm_x, float norm_y) const;

    void onPointerDown(float norm_x, float norm_y, int pointer_count, double now_s);
    void onPointerMove(double now_s);
    void onPointerUp(double now_s);
    void onRemoteCopilotUnlock();
    void lock();

    ShieldState state() const { return state_; }
    float progress01() const { return progress01_; }
    const char* activeRingColorHex() const;

private:
    ShieldState state_ = ShieldState::Shielded;
    double hold_start_s_ = 0.0;
    float progress01_ = 0.0f;
};

}  // namespace chaosvr
