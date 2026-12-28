// SPDX-License-Identifier: MIT
#include <cmath>
#include <stdexcept>
#include <vector>
#include "chaosvr/hrtf_mixer.h"
#include "chaosvr/hrtf_session.h"
#include "cvr_test.h"

int main() {
    using namespace chaosvr;

    // 1. Cannot construct HRTF mixer without mandatory 82 dBA sink (no bypass path).
    bool threw = false;
    try {
        ResonanceHrtfMixer bad(nullptr);
        (void)bad;
    } catch (const std::invalid_argument&) {
        threw = true;
    }
    CVR_CHECK(threw);

    // 2. 5.1 HRTF head-tracked block latency < 10 ms and always invokes mandatory sink.
    bool sink_invoked = false;
    ResonanceHrtfMixer mixer([&](std::vector<StereoFrame>& pcm) {
        sink_invoked = true;
        for (auto& f : pcm) {
            f.left = std::max(-0.5f, std::min(0.5f, f.left));
            f.right = std::max(-0.5f, std::min(0.5f, f.right));
        }
    });
    mixer.setRoomPreset(RoomPreset::Warm);

    constexpr int kFrames = 256;
    std::vector<float> pcm51(kFrames * 6, 0.0f);
    for (int i = 0; i < kFrames; ++i) {
        pcm51[i * 6 + 0] = 0.8f;  // Left speaker
    }
    std::vector<StereoFrame> out;
    const double latency_ms = mixer.mixBlock(ChannelLayout::Surround51, pcm51, 48000, Quat{}, out);
    CVR_CHECK(sink_invoked);
    CVR_CHECK(mixer.sinkDispatchCount() == 1);
    CVR_CHECK(latency_ms < ResonanceHrtfMixer::kMaxBlockLatencyMs);
    CVR_CHECK(out.size() == kFrames);
    CVR_CHECK(std::fabs(out[0].left) <= 0.5001f);

    // Rotating head toward left shifts energy relative to straight-ahead.
    const Quat yaw_left = Quat::fromAxisAngle(Vec3{0.0f, 1.0f, 0.0f}, -0.52f);
    std::vector<StereoFrame> out_rot;
    mixer.mixBlock(ChannelLayout::Surround51, pcm51, 48000, yaw_left, out_rot);
    CVR_CHECK(mixer.sinkDispatchCount() == 2);
    CVR_CHECK(out_rot[0].right > out[0].right);

    // 3. N4 DSP continuity: HrtfAudioSession persists limiter envelope & early-reflection delay
    //    across consecutive ~21 ms blocks instead of resetting per block.
    HrtfAudioSession session;
    constexpr int kBlockFrames = 1024;  // ~21.3 ms at 48 kHz
    std::vector<float> hot_block(kBlockFrames * 6, 0.0f);
    for (int i = 0; i < kBlockFrames; ++i) {
        hot_block[i * 6 + 0] = 0.95f;
        hot_block[i * 6 + 1] = 0.95f;
    }
    const std::vector<float> mixed_hot = session.mixBlock(6, hot_block, 48000, Quat{}, 2);
    CVR_CHECK(session.blocksProcessed() == 1);
    CVR_CHECK(mixed_hot.size() == kBlockFrames * 2);
    const double gain_after_hot = session.currentLimiterGain();
    CVR_CHECK(gain_after_hot < 0.25);

    // Immediately follow with a quiet block (64 frames): limiter gain must carry over smoothly
    // (no abrupt jump to 1.0) and early-reflection delay tail must persist across block boundary.
    std::vector<float> silent_block(64 * 6, 0.0f);
    const std::vector<float> mixed_tail = session.mixBlock(6, silent_block, 48000, Quat{}, 2);
    CVR_CHECK(session.blocksProcessed() == 2);
    CVR_CHECK(session.currentLimiterGain() < 0.50);
    float tail_energy = 0.0f;
    for (float s : mixed_tail) {
        tail_energy += std::fabs(s);
    }
    CVR_CHECK(tail_energy > 1e-4f);

    // 4. Explicit reset (stream start / seek) clears limiter envelope and delay line cleanly.
    session.reset();
    CVR_CHECK(session.blocksProcessed() == 0);
    CVR_CHECK(std::fabs(session.currentLimiterGain() - 1.0) < 1e-6);
    const std::vector<float> post_reset = session.mixBlock(6, silent_block, 48000, Quat{}, 2);
    float post_reset_energy = 0.0f;
    for (float s : post_reset) {
        post_reset_energy += std::fabs(s);
    }
    CVR_CHECK(post_reset_energy < 1e-6f);

    // 5. Preset change resets delay line & envelope cleanly without carrying stale hall tail into dry mode.
    (void)session.mixBlock(6, hot_block, 48000, Quat{}, 2);
    const std::vector<float> after_preset_switch = session.mixBlock(6, silent_block, 48000, Quat{}, 0);
    float switched_energy = 0.0f;
    for (float s : after_preset_switch) {
        switched_energy += std::fabs(s);
    }
    CVR_CHECK(switched_energy < 1e-6f);
    CVR_CHECK(std::fabs(session.currentLimiterGain() - 1.0) < 1e-6);

    return cvr_test::summary("w4_media_hrtf");
}
