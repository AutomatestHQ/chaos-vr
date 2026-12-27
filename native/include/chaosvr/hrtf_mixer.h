// SPDX-License-Identifier: MIT
#pragma once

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

    explicit ResonanceHrtfMixer(AcousticSinkFn mandatory_sink);

    void setRoomPreset(RoomPreset preset) { preset_ = preset; }
    RoomPreset roomPreset() const { return preset_; }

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
};

}  // namespace chaosvr
