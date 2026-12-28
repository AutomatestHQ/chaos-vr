// SPDX-License-Identifier: MIT
#include "chaosvr/remote_play_pipeline.h"
#include <algorithm>
#include <cmath>
#include <cstdlib>

namespace chaosvr {
namespace {
constexpr float kPi = 3.14159265358979323846f, kDegToRad = kPi / 180.0f, kInvSqrt2 = 0.70710678f;
float cleanS(float v) { return std::isfinite(v) ? std::clamp(v, -1.0f, 1.0f) : 0.0f; }
float sstep(float e0, float e1, float x) {
  if (e1 <= e0) return x >= e1 ? 1.0f : 0.0f;
  const float t = std::clamp((x - e0) / (e1 - e0), 0.0f, 1.0f);
  return t * t * (3.0f - 2.0f * t);
}
}  // namespace

Upscale4kTargetPlan RemotePlay4kPlanner::planTarget(RemotePlayUpscalePreset preset, ThermalTier tier) {
  Upscale4kTargetPlan p{};
  if (tier == ThermalTier::Severe) { p.fbo_width = 1920; p.fbo_height = 1080; p.sharpness = 0.45f; p.max_anisotropy = 2.0f; return p; }
  if (tier == ThermalTier::Moderate || preset == RemotePlayUpscalePreset::EcoQhdCatmullCas) {
    p.fbo_width = kEcoQhdWidth; p.fbo_height = kEcoQhdHeight; p.sharpness = 0.65f; return p;
  }
  if (preset == RemotePlayUpscalePreset::Ultra4kSgsrCas && tier == ThermalTier::Nominal) {
    p.sharpness = 0.88f; p.enable_cas_detail_pass = true;
  }
  return p;
}

bool RemotePlay4kPlanner::validateFrameGraph(const std::vector<RemotePlayStage>& stages) {
  if (stages.size() < 5 || stages.front() != RemotePlayStage::OesStream1080p) return false;
  bool oes = false, up = false, pr = false, atw = false, sc = false, depth = false;
  for (RemotePlayStage s : stages) {
    if (sc) return false;
    switch (s) {
      case RemotePlayStage::OesStream1080p:
        if (oes || depth || up || pr || atw) return false;
        oes = true;
        break;
      case RemotePlayStage::AsyncDepthDibr:
        if (depth || pr || atw) return false;
        depth = true;
        break;
      case RemotePlayStage::Upscale4kMipFbo:
        if (up || pr || atw) return false;
        up = true;
        break;
      case RemotePlayStage::ProjectionMesh:
        if (!up || pr || atw) return false;
        pr = true;
        break;
      case RemotePlayStage::AtwPreWarp:
        if (!pr || atw) return false;
        atw = true;
        break;
      case RemotePlayStage::Scanout:
        if (!atw) return false;
        sc = true;
        break;
      default:
        return false;
    }
  }
  return up && pr && atw && sc;
}

int RemotePlay4kPlanner::clampAvSyncOffsetMs(int ms) {
  const int c = std::clamp(ms, kMinAvSyncMs, kMaxAvSyncMs);
  return std::clamp((c < 0 ? -1 : 1) * (((std::abs(c) + 2) / 5) * 5), kMinAvSyncMs, kMaxAvSyncMs);
}

int RemotePlay4kPlanner::computeVideoHoldFrames(int ms, int hz) {
  const int c = clampAvSyncOffsetMs(ms);
  if (c <= 0) return 0;
  return std::clamp(static_cast<int>(std::lround((static_cast<double>(c) * std::clamp(hz, 60, 120)) / 1000.0)), 0, 30);
}

void RemotePlayProjectionMath::paniniForward(float az, float el, float d_in, float& oh, float& ov) {
  const float d = std::clamp(d_in, 0.0f, 1.0f), s = (d + 1.0f) / std::max(0.05f, d + std::cos(az));
  oh = s * std::sin(az); ov = s * std::tan(std::clamp(el, -1.35f, 1.35f));
}

PaniniSampleUv RemotePlayProjectionMath::paniniInverseToUv(float ph, float pv, float d_in, float hfov_deg) {
  const float d = std::clamp(d_in, 0.0f, 1.0f);
  const float hf = std::min(0.5f * std::clamp(hfov_deg, 90.0f, 180.0f) * kDegToRad, 1.52f);
  float max_h = 1.0f, dv = 0.0f;
  paniniForward(hf, 0.0f, d, max_h, dv);
  max_h = std::max(max_h, 0.1f);
  const float h = ph * max_h, v = pv * max_h * (9.0f / 16.0f);
  const float k = (h * h) / ((d + 1.0f) * (d + 1.0f));
  const float disc = k * k * d * d - (k + 1.0f) * (k * d * d - 1.0f);
  if (disc < 0.0f) return PaniniSampleUv{0.5f, 0.5f, false};
  const float cp = (-k * d + std::sqrt(disc)) / (k + 1.0f), s = (d + 1.0f) / std::max(0.05f, d + cp);
  const float vf = std::atan(std::tan(hf) * (9.0f / 16.0f));
  const float u = 0.5f + 0.5f * (std::atan2(h, s * cp) / std::max(hf, 0.05f));
  const float uv = 0.5f + 0.5f * (std::atan2(v, s) / std::max(vf, 0.05f));
  return PaniniSampleUv{std::clamp(u, 0.0f, 1.0f), std::clamp(uv, 0.0f, 1.0f), u >= 0.0f && u <= 1.0f && uv >= 0.0f && uv <= 1.0f};
}

float RemotePlayProjectionMath::hudSafeDisparityWeight(float u, float v) {
  const float cu = std::clamp(u, 0.0f, 1.0f), cv = std::clamp(v, 0.0f, 1.0f);
  const float b = 0.25f + 0.75f * sstep(0.02f, 0.11f, std::min(cu, 1.0f - cu)) * sstep(0.02f, 0.11f, std::min(cv, 1.0f - cv));
  return std::clamp(b * (0.35f + 0.65f * sstep(0.018f, 0.055f, std::hypot(cu - 0.5f, cv - 0.5f))), 0.0f, 1.0f);
}

float RemotePlayProjectionMath::computeEyeUvShift(float d01, float deg_in, float u, float v, bool right_eye) {
  const float deg = std::clamp(std::isfinite(deg_in) ? deg_in : 1.0f, 0.0f, kMaxSafeParallaxDeg);
  const float d = std::clamp(std::isfinite(d01) ? d01 : 0.5f, 0.0f, 1.0f);
  return (d - 0.5f) * (deg / 90.0f) * hudSafeDisparityWeight(u, v) * (right_eye ? 1.0f : -1.0f);
}

void SurroundMatrixUpmixer71::reset() {
  side_ring_.fill(0.0f); ring_write_idx_ = 0; last_sample_rate_hz_ = 0; lfe_lp_state_ = surround_hp_state_ = 0.0f;
}

std::vector<float> SurroundMatrixUpmixer71::upmixStereoTo71(const std::vector<float>& st, int sr_in) {
  if (st.size() < 2) return {};
  const size_t n = st.size() / 2;
  const int sr_i = std::clamp(sr_in, 16000, 96000);
  if (last_sample_rate_hz_ != 0 && last_sample_rate_hz_ != sr_i) reset();
  last_sample_rate_hz_ = sr_i;
  const float sr = static_cast<float>(sr_i);
  const float scale = sr / 48000.0f;
  const size_t sd = std::clamp<size_t>(static_cast<size_t>(std::lround(672.0f * scale)), 64U, kMaxRingSamples96k - 2U);
  const size_t rd = std::clamp<size_t>(static_cast<size_t>(std::lround(1056.0f * scale)), sd + 1U, kMaxRingSamples96k - 1U);
  const float la = std::clamp((2.0f * kPi * 115.0f) / (sr + 2.0f * kPi * 115.0f), 0.005f, 0.25f);
  const float ha = std::clamp((2.0f * kPi * 150.0f) / (sr + 2.0f * kPi * 150.0f), 0.005f, 0.25f);
  std::vector<float> out(n * 8, 0.0f);
  for (size_t i = 0; i < n; ++i) {
    const float l = cleanS(st[i * 2]), r = cleanS(st[i * 2 + 1]);
    const float m = (l + r) * kInvSqrt2, s = (l - r) * kInvSqrt2;
    surround_hp_state_ += ha * (s - surround_hp_state_);
    side_ring_[ring_write_idx_] = s - surround_hp_state_;
    const float hs = side_ring_[(ring_write_idx_ + kMaxRingSamples96k - sd) % kMaxRingSamples96k];
    const float hr = side_ring_[(ring_write_idx_ + kMaxRingSamples96k - rd) % kMaxRingSamples96k];
    ring_write_idx_ = (ring_write_idx_ + 1U) % kMaxRingSamples96k;
    lfe_lp_state_ += la * (m - lfe_lp_state_);
    const float lfe = std::tanh(lfe_lp_state_ * 1.15f + 0.12f * lfe_lp_state_ * std::fabs(lfe_lp_state_));
    const size_t b = i * 8;
    out[b] = std::clamp(0.76f * l - 0.18f * m, -1.0f, 1.0f); out[b + 1] = std::clamp(0.76f * r - 0.18f * m, -1.0f, 1.0f);
    out[b + 2] = std::clamp(0.68f * m, -1.0f, 1.0f); out[b + 3] = std::clamp(0.55f * lfe, -1.0f, 1.0f);
    out[b + 4] = std::clamp(0.58f * hs, -1.0f, 1.0f); out[b + 5] = std::clamp(-0.58f * hs, -1.0f, 1.0f);
    out[b + 6] = std::clamp(0.42f * hr, -1.0f, 1.0f); out[b + 7] = std::clamp(-0.42f * hr, -1.0f, 1.0f);
  }
  return out;
}

std::vector<float> SurroundMatrixUpmixer71::processGameAudioToBinaural(
    int ch, const std::vector<float>& pcm, int sr, const Quat& pose, int preset, HrtfAudioSession& hrtf) {
  if (ch == 2) return hrtf.mixBlock(8, upmixStereoTo71(pcm, sr), sr, pose, preset);
  if (ch == 1 || ch == 6 || ch == 8) return hrtf.mixBlock(ch, pcm, sr, pose, preset);
  return {};
}

void RemotePlayControllerFilter::reset() { chord_active_ = chord_fired_ = recenter_latched_ = false; chord_start_ms_ = 0; }

GamepadFilterDecision RemotePlayControllerFilter::evaluate(const GamepadStateSnapshot& p, uint64_t now_ms, float dy, float dp) {
  GamepadFilterDecision o{};
  o.forwarded_right_stick_x = cleanS(p.right_stick_x);
  o.forwarded_right_stick_y = cleanS(p.right_stick_y);
  if (p.share_pressed && p.l3_pressed) {
    o.consume_for_vr_shell = true; o.forwarded_right_stick_x = o.forwarded_right_stick_y = 0.0f;
    if (!p.options_pressed && !recenter_latched_) o.recenter_yaw = o.synthesize_neutral_release = true;
    recenter_latched_ = true;
    return o;
  }
  recenter_latched_ = false;
  if (p.share_pressed && p.options_pressed) {
    o.consume_for_vr_shell = true; o.forwarded_right_stick_x = o.forwarded_right_stick_y = 0.0f;
    if (!chord_active_) { chord_active_ = true; chord_fired_ = false; chord_start_ms_ = now_ms; o.synthesize_neutral_release = true; }
    else if (!chord_fired_ && now_ms >= chord_start_ms_ && (now_ms - chord_start_ms_) >= kHudChordHoldMs) {
      chord_fired_ = o.toggle_vr_hud = o.synthesize_neutral_release = true;
    }
    return o;
  }
  chord_active_ = chord_fired_ = false;
  if (gimbal_enabled_) {
    auto mapA = [&](float d) -> float {
      if (!std::isfinite(d) || std::fabs(d) <= kDefaultGimbalDeadzoneDeg) return 0.0f;
      const float n = std::clamp((std::fabs(d) - kDefaultGimbalDeadzoneDeg) / 18.0f, 0.0f, 1.0f);
      return std::copysign((0.35f * n + 0.65f * n * n * n) * (p.l2_ads_held ? kAdsPrecisionScale : 1.0f), d);
    };
    o.forwarded_right_stick_x = std::clamp(o.forwarded_right_stick_x + mapA(dy), -1.0f, 1.0f);
    o.forwarded_right_stick_y = std::clamp(o.forwarded_right_stick_y + mapA(-dp), -1.0f, 1.0f);
  }
  return o;
}
}  // namespace chaosvr
