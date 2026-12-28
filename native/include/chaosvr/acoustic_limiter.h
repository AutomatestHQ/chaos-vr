// SPDX-License-Identifier: MIT
#pragma once

#include <vector>
#include "chaosvr/hrtf_mixer.h"

namespace chaosvr {

// Post-HRTF single mandatory acoustic safety bus capping estimated SPL <= 82.0 dBA.
// Combines headphone sensitivity (100 dB/mW conservative default), stream volume,
// ITU-R BS.1770 K-weighted short-term loudness governor, and true-peak brickwall limiter.
class AcousticSafetyLimiter {
public:
    static constexpr double kMaxSplDba = 82.0;
    static constexpr double kDefaultSensitivityDbPerMw = 100.0;
    static constexpr double kDefaultImpedanceOhm = 32.0;

    explicit AcousticSafetyLimiter(double sensitivity_db_per_mw = kDefaultSensitivityDbPerMw,
                                   double max_spl_dba = kMaxSplDba,
                                   double stream_volume_gain01 = 1.0);

    void processInPlace(std::vector<StereoFrame>& pcm);
    void reset();
    double currentGain() const { return smoothed_gain_; }
    double estimateSplDba(const std::vector<StereoFrame>& pcm) const;
    double maxAllowedRms() const;

private:
    double sensitivity_db_per_mw_ = kDefaultSensitivityDbPerMw;
    double max_spl_dba_ = kMaxSplDba;
    double stream_volume_gain01_ = 1.0;
    // Reference full-scale 0 dBFS RMS assumed to drive 1 mW into 32 ohm at 100 dB/mW unless calibrated.
    double full_scale_spl_dba_ = 100.0;
    // Persistent gain-reduction envelope across consecutive ~21ms audio blocks.
    double smoothed_gain_ = 1.0;
};

}  // namespace chaosvr
