// SPDX-License-Identifier: MIT
#pragma once

#include <cmath>

namespace chaosvr {

struct Vec3 {
    float x = 0.0f;
    float y = 0.0f;
    float z = 0.0f;
};

struct Quat {
    float w = 1.0f;
    float x = 0.0f;
    float y = 0.0f;
    float z = 0.0f;

    float norm() const { return std::sqrt(w * w + x * x + y * y + z * z); }

    Quat normalized() const {
        const float n = norm();
        if (n < 1e-8f) {
            return Quat{};
        }
        return Quat{w / n, x / n, y / n, z / n};
    }

    Quat conjugate() const { return Quat{w, -x, -y, -z}; }

    Quat inverse() const {
        const float n2 = w * w + x * x + y * y + z * z;
        if (n2 < 1e-8f) {
            return Quat{};
        }
        return Quat{w / n2, -x / n2, -y / n2, -z / n2};
    }

    Quat operator*(const Quat& r) const {
        return Quat{
            w * r.w - x * r.x - y * r.y - z * r.z,
            w * r.x + x * r.w + y * r.z - z * r.y,
            w * r.y - x * r.z + y * r.w + z * r.x,
            w * r.z + x * r.y - y * r.x + z * r.w,
        };
    }

    static Quat fromAxisAngle(const Vec3& axis, float radians) {
        const float len = std::sqrt(axis.x * axis.x + axis.y * axis.y + axis.z * axis.z);
        if (len < 1e-8f) {
            return Quat{};
        }
        const float half = 0.5f * radians;
        const float s = std::sin(half) / len;
        return Quat{std::cos(half), axis.x * s, axis.y * s, axis.z * s}.normalized();
    }

    static Quat slerp(const Quat& a_in, const Quat& b_in, float t) {
        const Quat a = a_in.normalized();
        Quat b = b_in.normalized();
        float dot = a.w * b.w + a.x * b.x + a.y * b.y + a.z * b.z;
        if (dot < 0.0f) {
            dot = -dot;
            b = Quat{-b.w, -b.x, -b.y, -b.z};
        }
        if (dot > 0.9995f) {
            return Quat{
                a.w + t * (b.w - a.w),
                a.x + t * (b.x - a.x),
                a.y + t * (b.y - a.y),
                a.z + t * (b.z - a.z),
            }.normalized();
        }
        const float theta_0 = std::acos(dot);
        const float theta = theta_0 * t;
        const float sin_theta = std::sin(theta);
        const float sin_theta_0 = std::sin(theta_0);
        const float s0 = std::cos(theta) - dot * sin_theta / sin_theta_0;
        const float s1 = sin_theta / sin_theta_0;
        return Quat{
            s0 * a.w + s1 * b.w,
            s0 * a.x + s1 * b.x,
            s0 * a.y + s1 * b.y,
            s0 * a.z + s1 * b.z,
        }.normalized();
    }

    static float angularDistanceDeg(const Quat& a, const Quat& b) {
        const Quat na = a.normalized();
        const Quat nb = b.normalized();
        float dot = std::fabs(na.w * nb.w + na.x * nb.x + na.y * nb.y + na.z * nb.z);
        if (dot > 1.0f) {
            dot = 1.0f;
        }
        const float rad = 2.0f * std::acos(dot);
        return rad * 57.29577951308232f;
    }

    static Quat predictPose(const Quat& q, const Vec3& gyro_rad_s, float dt_s) {
        const float omega = std::sqrt(
            gyro_rad_s.x * gyro_rad_s.x +
            gyro_rad_s.y * gyro_rad_s.y +
            gyro_rad_s.z * gyro_rad_s.z);
        if (omega < 1e-7f || std::fabs(dt_s) < 1e-9f) {
            return q.normalized();
        }
        const Quat delta = fromAxisAngle(gyro_rad_s, omega * dt_s);
        return (delta * q).normalized();
    }
};

}  // namespace chaosvr
