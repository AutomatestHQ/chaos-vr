// SPDX-License-Identifier: MIT
#include "chaosvr/touch_shield.h"

#include <algorithm>

namespace chaosvr {

bool VisorTouchShield::isEdgeGhostTouch(float norm_x, float norm_y) const {
    return norm_x < kEdgeDeadzoneFrac ||
           norm_x > (1.0f - kEdgeDeadzoneFrac) ||
           norm_y < kEdgeDeadzoneFrac ||
           norm_y > (1.0f - kEdgeDeadzoneFrac);
}

void VisorTouchShield::onPointerDown(float norm_x, float norm_y, int pointer_count, double now_s) {
    if (pointer_count >= 3) {
        // 3-finger parent chord unlocks immediately (always reversible).
        state_ = ShieldState::Unlocked;
        progress01_ = 1.0f;
        return;
    }
    if (isEdgeGhostTouch(norm_x, norm_y)) {
        return;  // Ignore visor-clip ghost touches along capacitive screen edges.
    }
    state_ = ShieldState::Holding;
    hold_start_s_ = now_s;
    progress01_ = 0.0f;
}

void VisorTouchShield::onPointerMove(double now_s) {
    if (state_ != ShieldState::Holding) return;
    const double held = now_s - hold_start_s_;
    progress01_ = static_cast<float>(std::clamp(held / kHoldThresholdS, 0.0, 1.0));
    if (held >= kHoldThresholdS - 1e-6) {
        state_ = ShieldState::Unlocked;
        progress01_ = 1.0f;
    }
}

void VisorTouchShield::onPointerUp(double now_s) {
    if (state_ != ShieldState::Holding) return;
    const double held = now_s - hold_start_s_;
    if (held >= kHoldThresholdS - 1e-6) {
        state_ = ShieldState::Unlocked;
        progress01_ = 1.0f;
    } else {
        // Early release flashes Cyber Garnet #C4162A abort ring and stays shielded.
        state_ = ShieldState::AbortFlash;
        progress01_ = 0.0f;
    }
}

void VisorTouchShield::onRemoteCopilotUnlock() {
    state_ = ShieldState::Unlocked;
    progress01_ = 1.0f;
}

void VisorTouchShield::lock() {
    state_ = ShieldState::Shielded;
    progress01_ = 0.0f;
}

const char* VisorTouchShield::activeRingColorHex() const {
    switch (state_) {
        case ShieldState::Shielded: return "#64748B";
        case ShieldState::Holding: return "#4ADE32";
        case ShieldState::AbortFlash: return "#C4162A";
        case ShieldState::Unlocked: return "#4ADE32";
    }
    return "#64748B";
}

}  // namespace chaosvr
