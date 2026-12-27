// SPDX-License-Identifier: MIT
#include "chaosvr/imu_tracker.h"

#include <algorithm>
#include <cmath>

namespace chaosvr {

uint64_t ImuTracker::negotiatePeriodUs(uint64_t min_sensor_delay_us) {
    return std::max(kTargetPeriodUs, min_sensor_delay_us);
}

void ImuTracker::pushSample(uint64_t timestamp_ns, const Quat& game_rotation,
                            const Vec3& gyro_rad_s) {
    // Flip 180 deg around Z if phone inserted with opposite USB-C tray side.
    Quat oriented = game_rotation.normalized();
    Vec3 gyro = gyro_rad_s;
    if (tray_side_ == TraySide::UsbRight) {
        const Quat flip_z = Quat::fromAxisAngle(Vec3{0.0f, 0.0f, 1.0f}, 3.14159265358979f);
        oriented = (flip_z * oriented).normalized();
        gyro = Vec3{-gyro.x, -gyro.y, gyro.z};
    }

    const float mag = std::sqrt(gyro.x * gyro.x + gyro.y * gyro.y + gyro.z * gyro.z);
    if (mag < 0.02f) {
        constexpr float kAlpha = 0.02f;
        gyro_bias_.x = (1.0f - kAlpha) * gyro_bias_.x + kAlpha * gyro.x;
        gyro_bias_.y = (1.0f - kAlpha) * gyro_bias_.y + kAlpha * gyro.y;
        gyro_bias_.z = (1.0f - kAlpha) * gyro_bias_.z + kAlpha * gyro.z;
    }

    const Vec3 debiased{
        gyro.x - gyro_bias_.x,
        gyro.y - gyro_bias_.y,
        gyro.z - gyro_bias_.z,
    };

    ring_[head_] = ImuSample{timestamp_ns, oriented, debiased};
    head_ = (head_ + 1) % kCapacity;
    if (count_ < kCapacity) {
        ++count_;
    }
}

void ImuTracker::recenterYaw() {
    if (count_ == 0) {
        yaw_offset_ = Quat{};
        return;
    }
    const ImuSample& latest = ring_[(head_ + kCapacity - 1) % kCapacity];
    // Extract yaw angle around Y axis only, keeping gravity pitch/roll intact.
    const Quat& q = latest.game_rotation;
    const float siny = 2.0f * (q.w * q.y - q.z * q.x);
    const float cosy = 1.0f - 2.0f * (q.y * q.y + q.x * q.x);
    const float yaw = std::atan2(siny, cosy);
    yaw_offset_ = Quat::fromAxisAngle(Vec3{0.0f, 1.0f, 0.0f}, -yaw);
}

Quat ImuTracker::currentPose() const {
    if (count_ == 0) {
        return Quat{};
    }
    const ImuSample& latest = ring_[(head_ + kCapacity - 1) % kCapacity];
    return (yaw_offset_ * latest.game_rotation).normalized();
}

Quat ImuTracker::predictAt(float lead_ms) const {
    if (count_ == 0) {
        return Quat{};
    }
    const float clamped_ms = std::clamp(lead_ms, kMinLeadMs, kMaxLeadMs);
    const ImuSample& latest = ring_[(head_ + kCapacity - 1) % kCapacity];
    const Quat predicted = Quat::predictPose(latest.game_rotation, latest.gyro_uncal_rad_s,
                                             clamped_ms * 0.001f);
    return (yaw_offset_ * predicted).normalized();
}

}  // namespace chaosvr
