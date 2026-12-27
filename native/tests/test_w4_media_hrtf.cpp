// SPDX-License-Identifier: MIT
#include <cmath>
#include <stdexcept>
#include <vector>
#include "chaosvr/hrtf_mixer.h"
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

    return cvr_test::summary("w4_media_hrtf");
}
