// SPDX-License-Identifier: MIT
#include "chaosvr/hrtf_mixer.h"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <stdexcept>
#include <utility>

namespace chaosvr {

namespace {

int channelCount(ChannelLayout layout) {
    switch (layout) {
        case ChannelLayout::Mono: return 1;
        case ChannelLayout::Stereo: return 2;
        case ChannelLayout::Surround51: return 6;
        case ChannelLayout::Surround71: return 8;
    }
    return 2;
}

float headYawRad(const Quat& q) {
    const float siny = 2.0f * (q.w * q.y - q.z * q.x);
    const float cosy = 1.0f - 2.0f * (q.y * q.y + q.x * q.x);
    return std::atan2(siny, cosy);
}

void speakerAnglesDeg(ChannelLayout layout, std::vector<float>& angles, int& lfe_idx) {
    lfe_idx = -1;
    switch (layout) {
        case ChannelLayout::Mono:
            angles = {0.0f};
            break;
        case ChannelLayout::Stereo:
            angles = {-30.0f, 30.0f};
            break;
        case ChannelLayout::Surround51:
            // L, R, C, LFE, Ls, Rs
            angles = {-30.0f, 30.0f, 0.0f, 0.0f, -110.0f, 110.0f};
            lfe_idx = 3;
            break;
        case ChannelLayout::Surround71:
            // L, R, C, LFE, Ls, Rs, Lrs, Rrs
            angles = {-30.0f, 30.0f, 0.0f, 0.0f, -95.0f, 95.0f, -140.0f, 140.0f};
            lfe_idx = 3;
            break;
    }
}

}  // namespace

ResonanceHrtfMixer::ResonanceHrtfMixer(AcousticSinkFn mandatory_sink)
    : sink_(std::move(mandatory_sink)) {
    if (!sink_) {
        throw std::invalid_argument("ResonanceHrtfMixer requires a non-null mandatory 82 dBA sink");
    }
}

double ResonanceHrtfMixer::mixBlock(ChannelLayout layout,
                                    const std::vector<float>& interleaved_pcm,
                                    int sample_rate_hz,
                                    const Quat& head_pose,
                                    std::vector<StereoFrame>& out_preview) {
    (void)sample_rate_hz;
    const auto t0 = std::chrono::steady_clock::now();

    const int ch = channelCount(layout);
    const size_t frames = interleaved_pcm.size() / static_cast<size_t>(ch);
    std::vector<float> angles_deg;
    int lfe_idx = -1;
    speakerAnglesDeg(layout, angles_deg, lfe_idx);

    const float yaw = headYawRad(head_pose.normalized());
    const float reflection_gain = (preset_ == RoomPreset::Dry) ? 0.02f
                                : (preset_ == RoomPreset::Warm) ? 0.08f
                                : 0.14f;

    out_preview.assign(frames, StereoFrame{});
    std::vector<float> gain_l(static_cast<size_t>(ch), 0.707f);
    std::vector<float> gain_r(static_cast<size_t>(ch), 0.707f);
    for (int c = 0; c < ch; ++c) {
        if (c == lfe_idx) {
            gain_l[static_cast<size_t>(c)] = 0.35f;
            gain_r[static_cast<size_t>(c)] = 0.35f;
            continue;
        }
        const float rel_az = angles_deg[static_cast<size_t>(c)] * 0.0174532925f - yaw;
        const float pan = std::sin(rel_az);  // -1 left .. +1 right
        const float norm = (pan + 1.0f) * 0.5f;
        gain_l[static_cast<size_t>(c)] = std::cos(norm * 1.5707963f);
        gain_r[static_cast<size_t>(c)] = std::sin(norm * 1.5707963f);
    }

    for (size_t i = 0; i < frames; ++i) {
        float l = 0.0f;
        float r = 0.0f;
        for (int c = 0; c < ch; ++c) {
            const float sample = interleaved_pcm[i * static_cast<size_t>(ch) + static_cast<size_t>(c)];
            l += sample * gain_l[static_cast<size_t>(c)];
            r += sample * gain_r[static_cast<size_t>(c)];
        }
        // Subtle cinema early-reflection cross-mix.
        out_preview[i].left = l + r * reflection_gain;
        out_preview[i].right = r + l * reflection_gain;
    }

    // Unconditional routing through the single mandatory ADR-007 82 dBA acoustic sink.
    sink_(out_preview);
    ++sink_dispatches_;

    const auto t1 = std::chrono::steady_clock::now();
    return std::chrono::duration<double, std::milli>(t1 - t0).count();
}

}  // namespace chaosvr
