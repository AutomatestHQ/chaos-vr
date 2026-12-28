// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.gl

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure JVM-testable 3D head-tracking math converting Android's row-major Z-up
 * rotation matrix (from SensorManager.getRotationMatrixFromVector / remapCoordinateSystem)
 * directly into an orthonormal OpenGL ES Y-up basis (Right, Up, Back) and column-major view matrix.
 *
 * Zero Euler gimbal lock, zero roll clamp, yaw-only gravity-locked recenter by default,
 * plus optional clamped pitch recenter for reclined Cinema viewing.
 */
object VrImuMath {
    const val ROTATION_0 = 0
    const val ROTATION_90 = 1
    const val ROTATION_180 = 2
    const val ROTATION_270 = 3

    // Matches android.hardware.SensorManager.AXIS_* integer constants for pure JVM testing.
    const val AXIS_X = 1
    const val AXIS_Y = 2
    const val AXIS_Z = 3
    const val AXIS_MINUS_X = 129
    const val AXIS_MINUS_Y = 130
    const val AXIS_MINUS_Z = 131

    const val MAX_RECLINE_PITCH_RAD = (65.0 * PI / 180.0).toFloat()
    private const val HORIZONTAL_FALLBACK_EPS = 0.15f
    private const val ZERO_EPS = 1e-5f

    /**
     * Returns SensorManager remap axis constants (axisX, axisY) for the given display rotation.
     */
    fun remapAxesForDisplay(displayRotation: Int): Pair<Int, Int> = when (displayRotation) {
        ROTATION_90 -> AXIS_Y to AXIS_MINUS_X
        ROTATION_270 -> AXIS_MINUS_Y to AXIS_X
        ROTATION_180 -> AXIS_MINUS_X to AXIS_MINUS_Y
        else -> AXIS_X to AXIS_Y
    }

    /**
     * Pure JVM mirror of Android SensorManager.remapCoordinateSystem(inR, axisX, axisY, outR)
     * for 4x4 row-major matrices. Safe when inR === outR.
     */
    fun remapMatrix4x4(inR: FloatArray, displayRotation: Int, outR: FloatArray) {
        require(inR.size >= 16 && outR.size >= 16)
        val (axisX, axisY) = remapAxesForDisplay(displayRotation)
        val tmp = FloatArray(16)
        remapAxes4x4(inR, axisX, axisY, tmp)
        System.arraycopy(tmp, 0, outR, 0, 16)
    }

    private fun remapAxes4x4(inR: FloatArray, axisX: Int, axisY: Int, outR: FloatArray) {
        val xIdx = (axisX and 0x7F) - 1
        val yIdx = (axisY and 0x7F) - 1
        val xSign = if ((axisX and 0x80) != 0) -1f else 1f
        val ySign = if ((axisY and 0x80) != 0) -1f else 1f

        val v0 = FloatArray(3); v0[xIdx] = xSign
        val v1 = FloatArray(3); v1[yIdx] = ySign
        val v2 = floatArrayOf(
            v0[1] * v1[2] - v0[2] * v1[1],
            v0[2] * v1[0] - v0[0] * v1[2],
            v0[0] * v1[1] - v0[1] * v1[0],
        )
        // Columns (v0, v1, v2) form M mapping old device axes to new axes; R_new = R_old * M^T.
        for (row in 0..2) {
            val rOff = row * 4
            outR[rOff + 0] = inR[rOff + 0] * v0[0] + inR[rOff + 1] * v1[0] + inR[rOff + 2] * v2[0]
            outR[rOff + 1] = inR[rOff + 0] * v0[1] + inR[rOff + 1] * v1[1] + inR[rOff + 2] * v2[1]
            outR[rOff + 2] = inR[rOff + 0] * v0[2] + inR[rOff + 1] * v1[2] + inR[rOff + 2] * v2[2]
            outR[rOff + 3] = 0f
        }
        outR[12] = 0f; outR[13] = 0f; outR[14] = 0f; outR[15] = 1f
    }

    /**
     * Converts Android row-major Z-up matrix (columns: Right, Up, Back)
     * into OpenGL Y-up basis packed in [outBasis9] as [rx, ry, rz, ux, uy, uz, bx, by, bz].
     *
     * Android world (East=+Xw, North=+Yw, Up=+Zw) -> OpenGL world (Right=+X, Up=+Y, Back=+Z):
     *   (xw, yw, zw) -> (xw, zw, -yw)
     */
    fun extractGlBasisFromRemapped(remapped4x4: FloatArray, outBasis9: FloatArray) {
        // Column 0 = Right in Android world = (r[0], r[4], r[8]) -> GL (r[0], r[8], -r[4])
        val rx = remapped4x4[0]
        val ry = remapped4x4[8]
        val rz = -remapped4x4[4]
        // Column 1 = Up in Android world = (r[1], r[5], r[9]) -> GL (r[1], r[9], -r[5])
        val ux = remapped4x4[1]
        val uy = remapped4x4[9]
        val uz = -remapped4x4[5]
        // Column 2 = Back (+Z out of screen) = (r[2], r[6], r[10]) -> GL (r[2], r[10], -r[6])
        val bx = remapped4x4[2]
        val by = remapped4x4[10]
        val bz = -remapped4x4[6]

        outBasis9[0] = rx; outBasis9[1] = ry; outBasis9[2] = rz
        outBasis9[3] = ux; outBasis9[4] = uy; outBasis9[5] = uz
        outBasis9[6] = bx; outBasis9[7] = by; outBasis9[8] = bz
        orthonormalizeBasis(outBasis9)
    }

    /**
     * Writes the identity OpenGL basis [Right=(1,0,0), Up=(0,1,0), Back=(0,0,1)].
     */
    fun setIdentityBasis(outBasis9: FloatArray) {
        outBasis9[0] = 1f; outBasis9[1] = 0f; outBasis9[2] = 0f
        outBasis9[3] = 0f; outBasis9[4] = 1f; outBasis9[5] = 0f
        outBasis9[6] = 0f; outBasis9[7] = 0f; outBasis9[8] = 1f
    }

    /**
     * Gently enforces unit orthonormal right-handed basis [R | U | B], guarding zero/NaN inputs.
     */
    fun orthonormalizeBasis(b: FloatArray) {
        if (!b.all { it.isFinite() }) {
            setIdentityBasis(b)
            return
        }
        val bLen = sqrt(b[6] * b[6] + b[7] * b[7] + b[8] * b[8])
        if (bLen < ZERO_EPS) {
            setIdentityBasis(b)
            return
        }
        val bx = b[6] / bLen; val by = b[7] / bLen; val bz = b[8] / bLen

        // Right = normalize(Up x Back)
        var rx = b[4] * bz - b[5] * by
        var ry = b[5] * bx - b[3] * bz
        var rz = b[3] * by - b[4] * bx
        val rLen = sqrt(rx * rx + ry * ry + rz * rz)
        if (rLen < ZERO_EPS) {
            setIdentityBasis(b)
            return
        }
        rx /= rLen; ry /= rLen; rz /= rLen

        // Up = Back x Right
        val ux = by * rz - bz * ry
        val uy = bz * rx - bx * rz
        val uz = bx * ry - by * rx

        b[0] = rx; b[1] = ry; b[2] = rz
        b[3] = ux; b[4] = uy; b[5] = uz
        b[6] = bx; b[7] = by; b[8] = bz
    }

    /**
     * Computes horizontal yaw around GL +Y so rotating the basis by -yaw aligns Forward onto -Z.
     * Falls back cleanly to +/-Up horizontal projection near vertical zenith/nadir (zero NaN).
     */
    fun computeYawRadFromGlBasis(basis9: FloatArray): Float {
        // Forward = -Back
        val fx = -basis9[6]
        val fy = -basis9[7]
        val fz = -basis9[8]
        val fhLen = sqrt(fx * fx + fz * fz)
        if (fhLen.isFinite() && fhLen > HORIZONTAL_FALLBACK_EPS) {
            return atan2(-fx, -fz)
        }
        // Zenith (fy >= 0): -Up points horizontally toward forward; Nadir (fy < 0): +Up points forward.
        val sign = if (fy >= 0f) -1f else 1f
        val ux = basis9[3] * sign
        val uz = basis9[5] * sign
        val uhLen = sqrt(ux * ux + uz * uz)
        if (uhLen.isFinite() && uhLen > ZERO_EPS) {
            return atan2(-ux, -uz)
        }
        return 0f
    }

    /**
     * Computes pitch elevation angle in radians (-PI/2..+PI/2) from Forward = -Back.
     */
    fun computePitchRadFromGlBasis(basis9: FloatArray): Float {
        val fx = -basis9[6]
        val fy = -basis9[7]
        val fz = -basis9[8]
        val hLen = sqrt(fx * fx + fz * fz)
        return atan2(fy, hLen)
    }

    /**
     * Applies yaw-only gravity-locked recenter (+ touch yaw offset) around GL +Y, and
     * optionally applies clamped recline pitch offset around the world X axis when [reclineMode] is true.
     * Never subtracts pitch or roll when [reclineMode] is false.
     */
    fun applyRecenterAndRecline(
        rawGlBasis9: FloatArray,
        recenterYawRad: Float,
        touchYawRad: Float,
        reclineMode: Boolean,
        reclinePitchOffsetRad: Float,
        outBasis9: FloatArray,
    ) {
        val cy = cos(-recenterYawRad)
        val sy = sin(-recenterYawRad)

        val pitchAngle = if (reclineMode) {
            -reclinePitchOffsetRad.coerceIn(-MAX_RECLINE_PITCH_RAD, MAX_RECLINE_PITCH_RAD)
        } else {
            0f
        }
        val cp = cos(pitchAngle)
        val sp = sin(pitchAngle)

        val cty = cos(-touchYawRad)
        val sty = sin(-touchYawRad)

        for (c in 0..2) {
            val idx = c * 3
            val vx = rawGlBasis9[idx]
            val vy = rawGlBasis9[idx + 1]
            val vz = rawGlBasis9[idx + 2]

            // 1. Yaw-only recenter around GL +Y.
            val yx = vx * cy + vz * sy
            val yy = vy
            val yz = -vx * sy + vz * cy

            // 2. Optional clamped recline pitch around world +X (only when reclineMode == true).
            val px = yx
            val py = yy * cp - yz * sp
            val pz = yy * sp + yz * cp

            // 3. Apply touch yaw orbit around the leveled Y axis so horizon stays level.
            outBasis9[idx] = px * cty + pz * sty
            outBasis9[idx + 1] = py
            outBasis9[idx + 2] = -px * sty + pz * cty
        }
        orthonormalizeBasis(outBasis9)
    }

    /**
     * Builds an OpenGL Y-up basis from Magic Window touch yaw & pitch (roll = 0).
     * Positive yaw looks right (+X), positive pitch looks up (+Y).
     */
    fun basisFromYawPitch(yawRad: Float, pitchRad: Float, outBasis9: FloatArray) {
        val cy = cos(yawRad); val sy = sin(yawRad)
        val cp = cos(pitchRad); val sp = sin(pitchRad)
        outBasis9[0] = cy; outBasis9[1] = 0f; outBasis9[2] = sy
        outBasis9[3] = -sy * sp; outBasis9[4] = cp; outBasis9[5] = cy * sp
        outBasis9[6] = -sy * cp; outBasis9[7] = -sp; outBasis9[8] = cy * cp
        orthonormalizeBasis(outBasis9)
    }

    /**
     * Composes viewer head orientation [headGlBasis9] onto a moving coaster cart basis [cartPoseBasis9]
     * (columns: cart Right, cart Up, -cart Forward) via M_world = M_cart * M_head.
     */
    fun composeCoasterBasis(cartPoseBasis9: FloatArray, headGlBasis9: FloatArray, outWorldBasis9: FloatArray) {
        for (col in 0..2) {
            val hOff = col * 3
            val hx = headGlBasis9[hOff]
            val hy = headGlBasis9[hOff + 1]
            val hz = headGlBasis9[hOff + 2]
            outWorldBasis9[hOff] = cartPoseBasis9[0] * hx + cartPoseBasis9[3] * hy + cartPoseBasis9[6] * hz
            outWorldBasis9[hOff + 1] = cartPoseBasis9[1] * hx + cartPoseBasis9[4] * hy + cartPoseBasis9[7] * hz
            outWorldBasis9[hOff + 2] = cartPoseBasis9[2] * hx + cartPoseBasis9[5] * hy + cartPoseBasis9[8] * hz
        }
        orthonormalizeBasis(outWorldBasis9)
    }

    /**
     * Builds a column-major OpenGL view matrix V = R^T * T(-eyePos) directly from orthonormal [basis9]
     * with zero Matrix.setLookAtM zenith/nadir singularities.
     */
    fun buildViewMatrix(
        basis9: FloatArray,
        eyeX: Float,
        eyeY: Float,
        eyeZ: Float,
        outView16: FloatArray,
    ) {
        val rx = basis9[0]; val ry = basis9[1]; val rz = basis9[2]
        val ux = basis9[3]; val uy = basis9[4]; val uz = basis9[5]
        val bx = basis9[6]; val by = basis9[7]; val bz = basis9[8]

        outView16[0] = rx; outView16[1] = ux; outView16[2] = bx; outView16[3] = 0f
        outView16[4] = ry; outView16[5] = uy; outView16[6] = by; outView16[7] = 0f
        outView16[8] = rz; outView16[9] = uz; outView16[10] = bz; outView16[11] = 0f
        outView16[12] = -(rx * eyeX + ry * eyeY + rz * eyeZ)
        outView16[13] = -(ux * eyeX + uy * eyeY + uz * eyeZ)
        outView16[14] = -(bx * eyeX + by * eyeY + bz * eyeZ)
        outView16[15] = 1f
    }

    /**
     * Converts orthonormal basis [basis9] (columns R, U, B) to unit quaternion [x, y, z, w]
     * using numerically stable Shepperd's method (zero gimbal lock).
     */
    fun basisToQuaternion(basis9: FloatArray, outQuat4: FloatArray) {
        val m00 = basis9[0]; val m01 = basis9[3]; val m02 = basis9[6]
        val m10 = basis9[1]; val m11 = basis9[4]; val m12 = basis9[7]
        val m20 = basis9[2]; val m21 = basis9[5]; val m22 = basis9[8]

        val trace = m00 + m11 + m22
        val qx: Float
        val qy: Float
        val qz: Float
        val qw: Float
        if (trace > 0f) {
            val s = sqrt((trace + 1f).coerceAtLeast(ZERO_EPS)) * 2f
            qw = 0.25f * s
            qx = (m21 - m12) / s
            qy = (m02 - m20) / s
            qz = (m10 - m01) / s
        } else if (m00 > m11 && m00 > m22) {
            val s = sqrt((1f + m00 - m11 - m22).coerceAtLeast(ZERO_EPS)) * 2f
            qw = (m21 - m12) / s
            qx = 0.25f * s
            qy = (m01 + m10) / s
            qz = (m02 + m20) / s
        } else if (m11 > m22) {
            val s = sqrt((1f + m11 - m00 - m22).coerceAtLeast(ZERO_EPS)) * 2f
            qw = (m02 - m20) / s
            qx = (m01 + m10) / s
            qy = 0.25f * s
            qz = (m12 + m21) / s
        } else {
            val s = sqrt((1f + m22 - m00 - m11).coerceAtLeast(ZERO_EPS)) * 2f
            qw = (m10 - m01) / s
            qx = (m02 + m20) / s
            qy = (m12 + m21) / s
            qz = 0.25f * s
        }
        val len = sqrt(qx * qx + qy * qy + qz * qz + qw * qw).coerceAtLeast(ZERO_EPS)
        outQuat4[0] = qx / len
        outQuat4[1] = qy / len
        outQuat4[2] = qz / len
        outQuat4[3] = qw / len
    }

    /**
     * Converts a row-major 3D rotation vector quaternion into a 4x4 row-major rotation matrix
     * (pure JVM test helper mirroring SensorManager.getRotationMatrixFromVector).
     */
    fun quaternionToMatrix4x4(qx: Float, qy: Float, qz: Float, qw: Float, out4x4: FloatArray) {
        val len = sqrt(qx * qx + qy * qy + qz * qz + qw * qw).coerceAtLeast(ZERO_EPS)
        val x = qx / len; val y = qy / len; val z = qz / len; val w = qw / len
        val xx = x * x; val yy = y * y; val zz = z * z
        val xy = x * y; val xz = x * z; val yz = y * z
        val wx = w * x; val wy = w * y; val wz = w * z

        out4x4[0] = 1f - 2f * (yy + zz); out4x4[1] = 2f * (xy - wz);      out4x4[2] = 2f * (xz + wy);      out4x4[3] = 0f
        out4x4[4] = 2f * (xy + wz);      out4x4[5] = 1f - 2f * (xx + zz); out4x4[6] = 2f * (yz - wx);      out4x4[7] = 0f
        out4x4[8] = 2f * (xz - wy);      out4x4[9] = 2f * (yz + wx);      out4x4[10] = 1f - 2f * (xx + yy); out4x4[11] = 0f
        out4x4[12] = 0f;                 out4x4[13] = 0f;                 out4x4[14] = 0f;                 out4x4[15] = 1f
    }
}
