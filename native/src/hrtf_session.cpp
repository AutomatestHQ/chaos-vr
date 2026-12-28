// SPDX-License-Identifier: MIT
#include "chaosvr/hrtf_session.h"

namespace chaosvr {

HrtfAudioSession::HrtfAudioSession()
    : limiter_(),
      mixer_([this](std::vector<StereoFrame>& pcm) {
          limiter_.processInPlace(pcm);
      }) {}

ChannelLayout HrtfAudioSession::layoutFromChannels(int channel_count) {
    if (channel_count == 1) return ChannelLayout::Mono;
    if (channel_count == 6) return ChannelLayout::Surround51;
    if (channel_count == 8) return ChannelLayout::Surround71;
    return ChannelLayout::Stereo;
}

RoomPreset HrtfAudioSession::presetFromIndex(int room_preset) {
    if (room_preset == 0) return RoomPreset::Dry;
    if (room_preset == 2) return RoomPreset::Hall;
    return RoomPreset::Warm;
}

std::vector<float> HrtfAudioSession::mixBlock(int channel_count,
                                              const std::vector<float>& interleaved_pcm,
                                              int sample_rate_hz,
                                              const Quat& head_pose,
                                              int room_preset) {
    const bool supported_channels =
        (channel_count == 1 || channel_count == 2 || channel_count == 6 || channel_count == 8);
    if (!supported_channels || interleaved_pcm.size() < static_cast<size_t>(channel_count)) {
        return {};
    }
    const ChannelLayout layout = layoutFromChannels(channel_count);
    const RoomPreset preset = presetFromIndex(room_preset);

    std::lock_guard<std::mutex> lock(mutex_);
    const bool config_changed =
        blocks_processed_ > 0 &&
        (layout != active_layout_ || preset != active_preset_ || sample_rate_hz != active_sample_rate_hz_);
    if (config_changed) {
        mixer_.reset();
        limiter_.reset();
    }
    mixer_.setRoomPreset(preset);
    active_layout_ = layout;
    active_preset_ = preset;
    active_sample_rate_hz_ = sample_rate_hz;

    std::vector<StereoFrame> mixed;
    mixer_.mixBlock(layout, interleaved_pcm, sample_rate_hz, head_pose, mixed);
    ++blocks_processed_;

    std::vector<float> out(mixed.size() * 2);
    for (size_t i = 0; i < mixed.size(); ++i) {
        out[i * 2] = mixed[i].left;
        out[i * 2 + 1] = mixed[i].right;
    }
    return out;
}

void HrtfAudioSession::reset() {
    std::lock_guard<std::mutex> lock(mutex_);
    mixer_.reset();
    limiter_.reset();
    blocks_processed_ = 0;
    active_sample_rate_hz_ = 0;
}

uint64_t HrtfAudioSession::blocksProcessed() const {
    std::lock_guard<std::mutex> lock(mutex_);
    return blocks_processed_;
}

double HrtfAudioSession::currentLimiterGain() const {
    std::lock_guard<std::mutex> lock(mutex_);
    return limiter_.currentGain();
}

}  // namespace chaosvr
