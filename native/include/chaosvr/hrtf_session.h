// SPDX-License-Identifier: MIT
#pragma once

#include <cstdint>
#include <mutex>
#include <vector>
#include "chaosvr/acoustic_limiter.h"
#include "chaosvr/hrtf_mixer.h"

namespace chaosvr {

// Mutex-guarded session-owned HRTF + 82 dBA acoustic limiter state persisting across
// consecutive ~21 ms audio blocks, with explicit reset on stream start/seek/preset change.
class HrtfAudioSession {
public:
    HrtfAudioSession();

    std::vector<float> mixBlock(int channel_count,
                                const std::vector<float>& interleaved_pcm,
                                int sample_rate_hz,
                                const Quat& head_pose,
                                int room_preset);

    void reset();

    uint64_t blocksProcessed() const;
    double currentLimiterGain() const;

private:
    static ChannelLayout layoutFromChannels(int channel_count);
    static RoomPreset presetFromIndex(int room_preset);

    mutable std::mutex mutex_;
    AcousticSafetyLimiter limiter_;
    ResonanceHrtfMixer mixer_;
    ChannelLayout active_layout_ = ChannelLayout::Stereo;
    RoomPreset active_preset_ = RoomPreset::Warm;
    int active_sample_rate_hz_ = 0;
    uint64_t blocks_processed_ = 0;
};

}  // namespace chaosvr
