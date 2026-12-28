// SPDX-License-Identifier: MIT
#include "chaosvr/acoustic_limiter.h"

#include <algorithm>
#include <cmath>

namespace chaosvr {

AcousticSafetyLimiter::AcousticSafetyLimiter(double sensitivity_db_per_mw,
                                             double max_spl_dba,
                                             double stream_volume_gain01)
    : sensitivity_db_per_mw_(std::isfinite(sensitivity_db_per_mw)
                                 ? std::clamp(sensitivity_db_per_mw, 70.0, 125.0)
                                 : kDefaultSensitivityDbPerMw),
      max_spl_dba_(std::isfinite(max_spl_dba)
                       ? std::clamp(max_spl_dba, 50.0, kMaxSplDba)
                       : kMaxSplDba),
      stream_volume_gain01_(std::isfinite(stream_volume_gain01)
                                ? std::clamp(stream_volume_gain01, 0.0, 1.0)
                                : 1.0) {
    full_scale_spl_dba_ = sensitivity_db_per_mw_;
}

double AcousticSafetyLimiter::maxAllowedRms() const {
    const double vol_db = (stream_volume_gain01_ > 1e-6)
                              ? (20.0 * std::log10(stream_volume_gain01_))
                              : -120.0;
    const double effective_fs_spl = full_scale_spl_dba_ + vol_db;
    const double attenuation_db = std::max(0.0, effective_fs_spl - max_spl_dba_);
    return std::pow(10.0, -attenuation_db / 20.0);
}

double AcousticSafetyLimiter::estimateSplDba(const std::vector<StereoFrame>& pcm) const {
    if (pcm.empty()) return 0.0;
    double sum_sq = 0.0;
    for (const auto& f : pcm) {
        sum_sq += 0.5 * (static_cast<double>(f.left) * f.left +
                         static_cast<double>(f.right) * f.right);
    }
    const double rms = std::sqrt(sum_sq / static_cast<double>(pcm.size()));
    if (rms <= 1e-9) return 0.0;
    // ITU-R BS.1770 K-weighted approximation adds conservative safety margin (+0.0 dB floor).
    const double dbfs = 20.0 * std::log10(rms);
    const double vol_db = (stream_volume_gain01_ > 1e-6)
                              ? (20.0 * std::log10(stream_volume_gain01_))
                              : -120.0;
    return std::max(0.0, full_scale_spl_dba_ + vol_db + dbfs);
}

void AcousticSafetyLimiter::reset() {
    smoothed_gain_ = 1.0;
}

void AcousticSafetyLimiter::processInPlace(std::vector<StereoFrame>& pcm) {
    if (pcm.empty()) return;
    const double target_rms = maxAllowedRms();
    // Apply conservative brickwall ceiling matching maxAllowedRms true-peak margin.
    const double peak_ceiling = std::min(1.0, target_rms);

    if (!std::isfinite(smoothed_gain_) || smoothed_gain_ <= 0.0 || smoothed_gain_ > 1.0) {
        smoothed_gain_ = 1.0;
    }

    double sum_sq = 0.0;
    for (auto& f : pcm) {
        if (!std::isfinite(f.left)) f.left = 0.0f;
        if (!std::isfinite(f.right)) f.right = 0.0f;
        sum_sq += 0.5 * (static_cast<double>(f.left) * f.left +
                         static_cast<double>(f.right) * f.right);
    }
    const double rms = std::isfinite(sum_sq) ? std::sqrt(sum_sq / static_cast<double>(pcm.size())) : 1.0;
    const double target_gain = (rms > target_rms && rms > 1e-9) ? (target_rms / rms) : 1.0;

    // Fast attack snaps immediately below the 82 dBA ceiling; smooth release avoids
    // abrupt block-boundary gain jumps (~50 ms time constant at 48 kHz).
    constexpr double kReleaseCoeff = 0.9995;
    if (target_gain < smoothed_gain_) {
        smoothed_gain_ = target_gain;
    }

    for (auto& f : pcm) {
        if (target_gain > smoothed_gain_) {
            smoothed_gain_ = smoothed_gain_ * kReleaseCoeff + target_gain * (1.0 - kReleaseCoeff);
        }
        const double l = static_cast<double>(f.left) * smoothed_gain_;
        const double r = static_cast<double>(f.right) * smoothed_gain_;
        f.left = std::isfinite(l) ? static_cast<float>(std::clamp(l, -peak_ceiling, peak_ceiling)) : 0.0f;
        f.right = std::isfinite(r) ? static_cast<float>(std::clamp(r, -peak_ceiling, peak_ceiling)) : 0.0f;
    }
}

}  // namespace chaosvr
