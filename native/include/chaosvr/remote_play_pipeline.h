// SPDX-License-Identifier: MIT
#pragma once
#include <array>
#include <cstddef>
#include <cstdint>
#include <vector>
#include "chaosvr/hrtf_session.h"
#include "chaosvr/quaternion.h"
#include "chaosvr/thermal_governor.h"

namespace chaosvr {

enum class RemotePlayUpscalePreset : uint8_t { Balanced4kSgsr1 = 0, Ultra4kSgsrCas = 1, EcoQhdCatmullCas = 2 };
enum class RemotePlayViewMode : uint8_t {
  Cinema2dCurved = 0, Stereo3dRealtimeSynth = 1, Stereo3dNativeHalfSbs = 2, Stereo3dNativeFullSbs = 3,
  Stereo3dNativeTopBottom = 4, Vr180PaniniDome = 5, Vr360Equirectangular = 6, Vr360HorizonArena = 7,
};
enum class RemotePlayStage : uint8_t {
  OesStream1080p = 0, AsyncDepthDibr = 1, Upscale4kMipFbo = 2, ProjectionMesh = 3, AtwPreWarp = 4, Scanout = 5,
};

struct Upscale4kTargetPlan {
  int fbo_width = 3840, fbo_height = 2160;
  float sharpness = 0.78f, edge_threshold = 4.0f / 255.0f, max_anisotropy = 4.0f;
  bool generate_mipmaps = true, enable_cas_detail_pass = false, atw_lock_preserved = true;
};

struct PaniniSampleUv { float u = 0.5f, v = 0.5f; bool in_viewport = true; };

struct GamepadStateSnapshot {
  bool share_pressed = false, options_pressed = false, l3_pressed = false, l2_ads_held = false;
  float right_stick_x = 0.0f, right_stick_y = 0.0f;
};

struct GamepadFilterDecision {
  bool toggle_vr_hud = false, recenter_yaw = false, consume_for_vr_shell = false, synthesize_neutral_release = false;
  float forwarded_right_stick_x = 0.0f, forwarded_right_stick_y = 0.0f;
};

class RemotePlay4kPlanner {
public:
  static constexpr int kTarget4kWidth = 3840, kTarget4kHeight = 2160, kEcoQhdWidth = 2880, kEcoQhdHeight = 1620;
  static constexpr int kMinAvSyncMs = -100, kMaxAvSyncMs = 250;
  static Upscale4kTargetPlan planTarget(RemotePlayUpscalePreset preset, ThermalTier thermal_tier);
  static bool validateFrameGraph(const std::vector<RemotePlayStage>& stages);
  static int clampAvSyncOffsetMs(int requested_ms);
  static int computeVideoHoldFrames(int av_sync_offset_ms, int display_refresh_hz);
};

class RemotePlayProjectionMath {
public:
  static constexpr float kMaxSafeParallaxDeg = 1.5f;
  static void paniniForward(float azimuth_rad, float elevation_rad, float d_param, float& out_h, float& out_v);
  static PaniniSampleUv paniniInverseToUv(float plane_h, float plane_v, float d_param, float horizontal_fov_deg);
  static float hudSafeDisparityWeight(float u, float v);
  static float computeEyeUvShift(float depth01, float requested_parallax_deg, float u, float v, bool is_right_eye);
};

class SurroundMatrixUpmixer71 {
public:
  static constexpr size_t kSideHaasDelaySamples48k = 672, kRearHaasDelaySamples48k = 1056;
  static constexpr size_t kMaxRingSamples96k = 2112;
  void reset();
  std::vector<float> upmixStereoTo71(const std::vector<float>& stereo_interleaved, int sample_rate_hz);
  std::vector<float> processGameAudioToBinaural(int input_channels, const std::vector<float>& interleaved_pcm,
                                                int sample_rate_hz, const Quat& head_pose, int room_preset, HrtfAudioSession& hrtf);
private:
  std::array<float, kMaxRingSamples96k> side_ring_{};
  size_t ring_write_idx_ = 0;
  int last_sample_rate_hz_ = 0;
  float lfe_lp_state_ = 0.0f, surround_hp_state_ = 0.0f;
};

class RemotePlayControllerFilter {
public:
  static constexpr uint64_t kHudChordHoldMs = 650;
  static constexpr float kDefaultGimbalDeadzoneDeg = 1.5f, kAdsPrecisionScale = 0.45f;
  void setHeadAimGimbalEnabled(bool enabled) { gimbal_enabled_ = enabled; }
  bool isHeadAimGimbalEnabled() const { return gimbal_enabled_; }
  void reset();
  GamepadFilterDecision evaluate(const GamepadStateSnapshot& pad, uint64_t now_ms, float head_delta_yaw_deg, float head_delta_pitch_deg);
private:
  bool gimbal_enabled_ = false, chord_active_ = false, chord_fired_ = false, recenter_latched_ = false;
  uint64_t chord_start_ms_ = 0;
};
}  // namespace chaosvr
