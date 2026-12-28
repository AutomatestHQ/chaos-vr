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

void ResonanceHrtfMixer::setRoomPreset(RoomPreset preset) {
    if (preset != preset_) {
        preset_ = preset;
        delay_left_.fill(0.0f);
        delay_right_.fill(0.0f);
        delay_idx_ = 0;
    }
}

void ResonanceHrtfMixer::reset() {
    delay_left_.fill(0.0f);
    delay_right_.fill(0.0f);
    delay_idx_ = 0;
    has_prev_gains_ = false;
    prev_gain_l_.clear();
    prev_gain_r_.clear();
    last_sample_rate_hz_ = 0;
}

double ResonanceHrtfMixer::mixBlock(ChannelLayout layout,
                                    const std::vector<float>& interleaved_pcm,
                                    int sample_rate_hz,
                                    const Quat& head_pose,
                                    std::vector<StereoFrame>& out_preview) {
    const auto t0 = std::chrono::steady_clock::now();

    const int ch = channelCount(layout);
    const size_t frames = interleaved_pcm.size() / static_cast<size_t>(ch);
    std::vector<float> angles_deg;
    int lfe_idx = -1;
    speakerAnglesDeg(layout, angles_deg, lfe_idx);

    if (has_prev_gains_ && (layout != last_layout_ || sample_rate_hz != last_sample_rate_hz_)) {
        reset();
    }

    const bool pose_finite = std::isfinite(head_pose.w) && std::isfinite(head_pose.x) &&
                             std::isfinite(head_pose.y) && std::isfinite(head_pose.z);
    const Quat safe_pose = pose_finite ? head_pose.normalized() : Quat{};
    const float raw_yaw = headYawRad(safe_pose);
    const float yaw = std::isfinite(raw_yaw) ? raw_yaw : 0.0f;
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

    const bool do_ramp = has_prev_gains_ && prev_gain_l_.size() == static_cast<size_t>(ch);
    const size_t ramp_frames = std::min<size_t>(frames, 32);

    for (size_t i = 0; i < frames; ++i) {
        float l = 0.0f;
        float r = 0.0f;
        const float ramp_t = (do_ramp && i < ramp_frames)
            ? static_cast<float>(i + 1) / static_cast<float>(ramp_frames)
            : 1.0f;
        for (int c = 0; c < ch; ++c) {
            const size_t cu = static_cast<size_t>(c);
            const float gl = do_ramp
                ? (prev_gain_l_[cu] + (gain_l[cu] - prev_gain_l_[cu]) * ramp_t)
                : gain_l[cu];
            const float gr = do_ramp
                ? (prev_gain_r_[cu] + (gain_r[cu] - prev_gain_r_[cu]) * ramp_t)
                : gain_r[cu];
            const float raw_sample = interleaved_pcm[i * static_cast<size_t>(ch) + cu];
            const float sample = std::isfinite(raw_sample) ? raw_sample : 0.0f;
            l += sample * gl;
            r += sample * gr;
        }
        if (!std::isfinite(l)) l = 0.0f;
        if (!std::isfinite(r)) r = 0.0f;
        // Persistent cinema early-reflection delay line + gentle cross-feed.
        const float delayed_l = std::isfinite(delay_left_[delay_idx_]) ? delay_left_[delay_idx_] : 0.0f;
        const float delayed_r = std::isfinite(delay_right_[delay_idx_]) ? delay_right_[delay_idx_] : 0.0f;
        const float next_l = l + delayed_l * (reflection_gain * 0.5f);
        const float next_r = r + delayed_r * (reflection_gain * 0.5f);
        delay_left_[delay_idx_] = std::isfinite(next_l) ? next_l : 0.0f;
        delay_right_[delay_idx_] = std::isfinite(next_r) ? next_r : 0.0f;
        delay_idx_ = (delay_idx_ + 1) % kEarlyReflectionDelaySamples;

        const float out_l = l + delayed_r * reflection_gain + r * (reflection_gain * 0.5f);
        const float out_r = r + delayed_l * reflection_gain + l * (reflection_gain * 0.5f);
        out_preview[i].left = std::isfinite(out_l) ? out_l : 0.0f;
        out_preview[i].right = std::isfinite(out_r) ? out_r : 0.0f;
    }

    prev_gain_l_ = gain_l;
    prev_gain_r_ = gain_r;
    last_layout_ = layout;
    last_sample_rate_hz_ = sample_rate_hz;
    has_prev_gains_ = true;

    // Unconditional routing through the single mandatory ADR-007 82 dBA acoustic sink.
    sink_(out_preview);
    ++sink_dispatches_;

    const auto t1 = std::chrono::steady_clock::now();
    return std::chrono::duration<double, std::milli>(t1 - t0).count();
}

}  // namespace chaosvr
