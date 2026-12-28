// SPDX-License-Identifier: MIT
#pragma once

#include <array>
#include <cstddef>
#include <cstdint>
#include <functional>
#include <vector>
#include "chaosvr/quaternion.h"

namespace chaosvr {

enum class ChannelLayout : uint8_t {
    Mono,
    Stereo,
    Surround51,
    Surround71,
};

enum class RoomPreset : uint8_t {
    Dry,
    Warm,
    Hall,
};

struct StereoFrame {
    float left = 0.0f;
    float right = 0.0f;
};

// Mandatory single output sink: impossible to emit HRTF PCM without passing ADR-007 limiter.
using AcousticSinkFn = std::function<void(std::vector<StereoFrame>& pcm)>;

class ResonanceHrtfMixer {
public:
    static constexpr double kMaxBlockLatencyMs = 10.0;
    static constexpr size_t kEarlyReflectionDelaySamples = 64;

    explicit ResonanceHrtfMixer(AcousticSinkFn mandatory_sink);

    void setRoomPreset(RoomPreset preset);
    RoomPreset roomPreset() const { return preset_; }
    void reset();

    // Mixes discrete multi-channel PCM onto virtual cinema speaker coordinates + non-directional LFE.
    // Returns measured processing latency (ms) and forwards output exclusively through mandatory_sink.
    double mixBlock(ChannelLayout layout,
                    const std::vector<float>& interleaved_pcm,
                    int sample_rate_hz,
                    const Quat& head_pose,
                    std::vector<StereoFrame>& out_preview);

    uint64_t sinkDispatchCount() const { return sink_dispatches_; }
    bool hasMandatorySink() const { return static_cast<bool>(sink_); }

private:
    AcousticSinkFn sink_;
    RoomPreset preset_ = RoomPreset::Warm;
    uint64_t sink_dispatches_ = 0;

    // Persistent early-reflection delay line & gain-ramp state across consecutive audio blocks.
    std::array<float, kEarlyReflectionDelaySamples> delay_left_{};
    std::array<float, kEarlyReflectionDelaySamples> delay_right_{};
    size_t delay_idx_ = 0;
    ChannelLayout last_layout_ = ChannelLayout::Stereo;
    int last_sample_rate_hz_ = 0;
    bool has_prev_gains_ = false;
    std::vector<float> prev_gain_l_;
    std::vector<float> prev_gain_r_;
};

}  // namespace chaosvr
