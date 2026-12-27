// SPDX-License-Identifier: MIT
#include <cmath>
#include <cstdint>
#include <cstring>
#include <vector>
#include "chaosvr/acoustic_limiter.h"
#include "chaosvr/touch_shield.h"
#include "cvr_test.h"

int main() {
    using namespace chaosvr;

    // 1. 5.0 s +/- 100 ms Visor Touch-Shield + early-release abort flash + edge deadzone + 3-finger chord.
    VisorTouchShield shield;
    CVR_CHECK(shield.state() == ShieldState::Shielded);
    // Ghost touch on screen edge is ignored.
    shield.onPointerDown(0.02f, 0.5f, 1, 0.0);
    CVR_CHECK(shield.state() == ShieldState::Shielded);

    // Early release at 4.8 s flashes Cyber Garnet #C4162A abort.
    shield.onPointerDown(0.5f, 0.5f, 1, 1.0);
    CVR_CHECK(shield.state() == ShieldState::Holding);
    CVR_CHECK(std::strcmp(shield.activeRingColorHex(), "#4ADE32") == 0);
    shield.onPointerMove(5.8);
    shield.onPointerUp(5.8);
    CVR_CHECK(shield.state() == ShieldState::AbortFlash);
    CVR_CHECK(std::strcmp(shield.activeRingColorHex(), "#C4162A") == 0);

    // Exact 5.0 s hold unlocks.
    shield.onPointerDown(0.5f, 0.5f, 1, 10.0);
    shield.onPointerMove(15.0);
    CVR_CHECK(shield.state() == ShieldState::Unlocked);

    // Lock and test 3-finger parent chord.
    shield.lock();
    shield.onPointerDown(0.5f, 0.5f, 3, 20.0);
    CVR_CHECK(shield.state() == ShieldState::Unlocked);

    // 2. Full-scale 0 dBFS sine wave DSP test -> estimated SPL <= 82.0 dBA at 100 dB/mW default.
    AcousticSafetyLimiter limiter(100.0, 82.0, 1.0);
    constexpr int kN = 4800;
    std::vector<StereoFrame> sine(kN);
    for (int i = 0; i < kN; ++i) {
        const float s = std::sin(2.0f * 3.14159265f * 1000.0f * static_cast<float>(i) / 48000.0f);
        sine[i] = StereoFrame{s, s};
    }
    limiter.processInPlace(sine);
    CVR_CHECK(limiter.estimateSplDba(sine) <= 82.001);

    // 3. Full-scale deterministic pink-like noise DSP test -> estimated SPL <= 82.0 dBA.
    std::vector<StereoFrame> pink(kN);
    uint32_t rng = 0x12345678U;
    double b0 = 0.0;
    for (int i = 0; i < kN; ++i) {
        rng = rng * 1664525U + 1013904223U;
        const double white = (static_cast<double>(rng) / 2147483648.0) - 1.0;
        b0 = 0.90 * b0 + 0.10 * white;
        const float val = static_cast<float>(std::max(-1.0, std::min(1.0, b0 * 3.5)));
        pink[i] = StereoFrame{val, val};
    }
    limiter.processInPlace(pink);
    CVR_CHECK(limiter.estimateSplDba(pink) <= 82.001);

    return cvr_test::summary("w6_safety");
}
