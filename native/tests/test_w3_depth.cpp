// SPDX-License-Identifier: MIT
#include <cmath>
#include <string>
#include <vector>
#include "chaosvr/depth_pipeline.h"
#include "chaosvr/dibr_synth.h"
#include "cvr_test.h"

static double variance(const std::vector<float>& values) {
    double mean = 0.0;
    for (float v : values) mean += v;
    mean /= static_cast<double>(values.size());
    double acc = 0.0;
    for (float v : values) {
        const double d = v - mean;
        acc += d * d;
    }
    return acc / static_cast<double>(values.size());
}

int main() {
    using namespace chaosvr;

    // 1. Hard parallax clamp <= 1.5 deg (rejects 1.51 deg) & monotonic disparity.
    CVR_CHECK(DibrSynthesizer::validateParallaxDeg(0.0f));
    CVR_CHECK(DibrSynthesizer::validateParallaxDeg(1.0f));
    CVR_CHECK(DibrSynthesizer::validateParallaxDeg(1.5f));
    CVR_CHECK(!DibrSynthesizer::validateParallaxDeg(1.51f));
    CVR_CHECK(!DibrSynthesizer::validateParallaxDeg(-0.1f));
    CVR_NEAR(DibrSynthesizer::clampParallaxDeg(2.5f), 1.5, 1e-4);
    CVR_CHECK(DibrSynthesizer::isMonotonicDisparity({0.0f, 0.25f, 0.5f, 0.75f, 1.0f}, DibrParams{}));

    // 2. Widevine Tier B mock test: 0 frames ingested (fail-closed).
    const std::string good_sha(64, 'a');
    DepthModelSpec spec;
    spec.expected_sha256 = good_sha;
    spec.observed_sha256 = good_sha;
    DepthCapabilities caps{true, true, true};
    DepthPipeline pipe;
    std::vector<float> depth(16, 0.5f);
    std::vector<float> luma(16, 0.5f);
    const auto tier_b = pipe.processFrame(caps, spec, true, ThermalTier::Nominal, false, false, depth, luma);
    CVR_CHECK(!tier_b.ingested);
    CVR_CHECK(tier_b.backend == DepthBackend::Disabled2dSafe);
    CVR_CHECK(pipe.ingestedFrameCount() == 0);

    // 3. Corrupt/missing model SHA-256 falls back cleanly to 2D playback.
    DepthModelSpec bad_spec = spec;
    bad_spec.observed_sha256 = std::string(64, 'b');
    const auto corrupt = pipe.processFrame(caps, bad_spec, false, ThermalTier::Nominal, false, false, depth, luma);
    CVR_CHECK(!corrupt.ingested);
    CVR_CHECK(corrupt.backend == DepthBackend::Disabled2dSafe);

    // 4. Verified .cvr3d sidecar bypasses live NPU inference.
    CVR_CHECK(DepthPipeline::selectBackend(caps, bad_spec, false, ThermalTier::Nominal, true) ==
              DepthBackend::Cvr3dSidecarBypass);

    // 5. Thermal Tier 3 pauses live depth cleanly.
    CVR_CHECK(DepthPipeline::selectBackend(caps, spec, false, ThermalTier::Severe, false) ==
              DepthBackend::Disabled2dSafe);

    // 6. Bilateral temporal EMA reduces static-shot flicker vs raw noisy sequence & resets on cut.
    std::vector<float> raw_series;
    std::vector<float> ema_series;
    for (int i = 0; i < 20; ++i) {
        const float val = (i % 2 == 0) ? 0.40f : 0.60f;
        raw_series.push_back(val);
        const auto res = pipe.processFrame(caps, spec, false, ThermalTier::Nominal, false, false,
                                           {val}, {0.5f}, 0.25f);
        CVR_CHECK(res.ingested);
        ema_series.push_back(res.stabilized_depth[0]);
    }
    CVR_CHECK(variance(ema_series) < variance(raw_series) * 0.5);

    const auto cut_res = pipe.processFrame(caps, spec, false, ThermalTier::Nominal, false, true,
                                           {0.9f}, {0.9f}, 0.25f);
    CVR_CHECK(cut_res.temporal_reset_on_cut);
    CVR_NEAR(cut_res.stabilized_depth[0], 0.9, 1e-4);

    return cvr_test::summary("w3_depth");
}
