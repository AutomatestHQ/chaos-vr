// SPDX-License-Identifier: MIT
#include <cmath>
#include <vector>
#include "chaosvr/hrtf_session.h"
#include "chaosvr/remote_play_pipeline.h"
#include "cvr_test.h"

int main() {
  using namespace chaosvr;
  const auto u = RemotePlay4kPlanner::planTarget(RemotePlayUpscalePreset::Ultra4kSgsrCas, ThermalTier::Nominal);
  CVR_CHECK(u.fbo_width == 3840 && u.fbo_height == 2160 && u.generate_mipmaps && u.enable_cas_detail_pass && u.atw_lock_preserved);
  const auto m = RemotePlay4kPlanner::planTarget(RemotePlayUpscalePreset::Ultra4kSgsrCas, ThermalTier::Moderate);
  CVR_CHECK(m.fbo_width == 2880 && m.fbo_height == 1620 && !m.enable_cas_detail_pass && m.atw_lock_preserved);
  const auto s = RemotePlay4kPlanner::planTarget(RemotePlayUpscalePreset::Balanced4kSgsr1, ThermalTier::Severe);
  CVR_CHECK(s.fbo_width == 1920 && s.fbo_height == 1080 && s.atw_lock_preserved);

  CVR_CHECK(RemotePlay4kPlanner::validateFrameGraph({RemotePlayStage::OesStream1080p, RemotePlayStage::AsyncDepthDibr,
    RemotePlayStage::Upscale4kMipFbo, RemotePlayStage::ProjectionMesh, RemotePlayStage::AtwPreWarp, RemotePlayStage::Scanout}));
  CVR_CHECK(!RemotePlay4kPlanner::validateFrameGraph({RemotePlayStage::OesStream1080p, RemotePlayStage::ProjectionMesh,
    RemotePlayStage::AtwPreWarp, RemotePlayStage::Upscale4kMipFbo, RemotePlayStage::Scanout}));
  CVR_CHECK(!RemotePlay4kPlanner::validateFrameGraph({RemotePlayStage::OesStream1080p, RemotePlayStage::Upscale4kMipFbo,
    RemotePlayStage::Upscale4kMipFbo, RemotePlayStage::ProjectionMesh, RemotePlayStage::AtwPreWarp, RemotePlayStage::Scanout}));
  CVR_CHECK(!RemotePlay4kPlanner::validateFrameGraph({RemotePlayStage::OesStream1080p, RemotePlayStage::OesStream1080p,
    RemotePlayStage::Upscale4kMipFbo, RemotePlayStage::ProjectionMesh, RemotePlayStage::AtwPreWarp, RemotePlayStage::Scanout}));
  CVR_CHECK(RemotePlay4kPlanner::clampAvSyncOffsetMs(163) == 165 && RemotePlay4kPlanner::computeVideoHoldFrames(150, 60) == 9);

  const auto c = RemotePlayProjectionMath::paniniInverseToUv(0.0f, 0.0f, 0.85f, 150.0f);
  const auto le = RemotePlayProjectionMath::paniniInverseToUv(-0.95f, 0.0f, 0.85f, 150.0f);
  const auto re = RemotePlayProjectionMath::paniniInverseToUv(0.95f, 0.0f, 0.85f, 150.0f);
  CVR_CHECK(c.in_viewport && std::fabs(c.u - 0.5f) < 1e-4f && le.u < 0.15f && re.u > 0.85f);
  CVR_CHECK(RemotePlayProjectionMath::hudSafeDisparityWeight(0.5f, 0.5f) < 0.40f);
  CVR_CHECK(RemotePlayProjectionMath::hudSafeDisparityWeight(0.01f, 0.01f) < 0.30f);
  CVR_CHECK(RemotePlayProjectionMath::hudSafeDisparityWeight(0.32f, 0.45f) > 0.90f);
  const float sr = RemotePlayProjectionMath::computeEyeUvShift(1.0f, 9.0f, 0.32f, 0.45f, true);
  CVR_CHECK(std::fabs(sr) <= (1.5f / 90.0f) * 0.5f + 1e-6f);

  SurroundMatrixUpmixer71 up; HrtfAudioSession hrtf;
  std::vector<float> dlg(2400, 0.0f);
  for (size_t i = 0; i < 1200; ++i) dlg[i * 2] = dlg[i * 2 + 1] = 0.6f * std::sin(static_cast<float>(i) * 0.08f);
  const auto up71 = up.upmixStereoTo71(dlg, 48000);
  const auto up96 = up.upmixStereoTo71(dlg, 96000);
  CVR_CHECK(up96.size() == up71.size());
  float ce = 0.0f, se = 0.0f;
  for (size_t i = 0; i < 1200; ++i) { ce += std::fabs(up71[i * 8 + 2]); se += std::fabs(up71[i * 8 + 4]) + std::fabs(up71[i * 8 + 6]); }
  CVR_CHECK(ce > 200.0f && se < 1e-4f);
  const auto bin = up.processGameAudioToBinaural(2, dlg, 48000, Quat::fromAxisAngle(Vec3{0.0f, 1.0f, 0.0f}, -0.60f), 1, hrtf);
  float l_e = 0.0f, r_e = 0.0f;
  for (size_t i = 0; i < 1200; ++i) {
    CVR_CHECK(std::isfinite(bin[i * 2]) && std::fabs(bin[i * 2]) <= 0.126f && std::fabs(bin[i * 2 + 1]) <= 0.126f);
    l_e += std::fabs(bin[i * 2]); r_e += std::fabs(bin[i * 2 + 1]);
  }
  CVR_CHECK(r_e > l_e);

  RemotePlayControllerFilter cf;
  GamepadStateSnapshot pad{true, true, false, false, 0.8f, 0.0f};
  CVR_CHECK(!cf.evaluate(pad, 1000, 0.0f, 0.0f).toggle_vr_hud && cf.evaluate(pad, 1660, 0.0f, 0.0f).toggle_vr_hud);
  CVR_CHECK(cf.evaluate(GamepadStateSnapshot{true, false, true, false, 0.0f, 0.0f}, 2000, 0.0f, 0.0f).recenter_yaw);
  CVR_CHECK(!cf.evaluate(GamepadStateSnapshot{true, true, true, false, 0.0f, 0.0f}, 2100, 0.0f, 0.0f).recenter_yaw);
  CVR_CHECK(!cf.evaluate(GamepadStateSnapshot{true, false, true, false, 0.0f, 0.0f}, 2150, 0.0f, 0.0f).recenter_yaw);
  cf.reset(); cf.setHeadAimGimbalEnabled(true);
  const auto nan_pad = cf.evaluate(GamepadStateSnapshot{false, false, false, false, std::nanf(""), std::nanf("")}, 3000, 0.0f, 0.0f);
  CVR_CHECK(std::isfinite(nan_pad.forwarded_right_stick_x) && nan_pad.forwarded_right_stick_x == 0.0f);
  CVR_CHECK(cf.evaluate(GamepadStateSnapshot{}, 3016, 9.0f, 0.0f).forwarded_right_stick_x >
            cf.evaluate(GamepadStateSnapshot{false, false, false, true, 0.0f, 0.0f}, 3032, 9.0f, 0.0f).forwarded_right_stick_x);
  return cvr_test::summary("w7_remote_play");
}
