// SPDX-License-Identifier: MIT
#pragma once

#include <array>
#include <cstdint>
#include "chaosvr/quaternion.h"

namespace chaosvr {

enum class TraySide {
    UsbLeft,
    UsbRight,
};

struct ImuSample {
    uint64_t timestamp_ns = 0;
    Quat game_rotation{};       // Magnetometer-free TYPE_GAME_ROTATION_VECTOR
    Vec3 gyro_uncal_rad_s{};    // Online bias-compensated angular velocity
};

// 200 Hz (5000 us) magnetometer-free IMU ring buffer + 8-14 ms gyro lead prediction.
class ImuTracker {
public:
    static constexpr uint64_t kTargetPeriodUs = 5000;  // 200 Hz
    static constexpr float kMinLeadMs = 8.0f;
    static constexpr float kMaxLeadMs = 14.0f;
    static constexpr size_t kCapacity = 256;

    void setTraySide(TraySide side) { tray_side_ = side; }
    TraySide traySide() const { return tray_side_; }

    // Rejects any raw magnetometer channel: only game rotation + gyro are accepted.
    void pushSample(uint64_t timestamp_ns, const Quat& game_rotation, const Vec3& gyro_rad_s);

    // Online bias estimator when device is near-stationary (< 0.02 rad/s).
    Vec3 estimatedGyroBias() const { return gyro_bias_; }

    void recenterYaw();
    Quat predictAt(float lead_ms) const;
    Quat currentPose() const;

    size_t sampleCount() const { return count_; }
    static uint64_t negotiatePeriodUs(uint64_t min_sensor_delay_us);

private:
    std::array<ImuSample, kCapacity> ring_{};
    size_t head_ = 0;
    size_t count_ = 0;
    Vec3 gyro_bias_{};
    Quat yaw_offset_{};
    TraySide tray_side_ = TraySide::UsbLeft;
};

}  // namespace chaosvr
