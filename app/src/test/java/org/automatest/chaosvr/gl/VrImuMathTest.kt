// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.gl

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

class VrImuMathTest {
    private val eps = 1e-3f

    private fun basisFromPortraitAxes(
        rightWorld: FloatArray,
        upWorld: FloatArray,
        backWorld: FloatArray,
    ): FloatArray = floatArrayOf(
        rightWorld[0], upWorld[0], backWorld[0], 0f,
        rightWorld[1], upWorld[1], backWorld[1], 0f,
        rightWorld[2], upWorld[2], backWorld[2], 0f,
        0f, 0f, 0f, 1f,
    )

    private fun rotateAroundWorldZ(v: FloatArray, rad: Float): FloatArray {
        val c = cos(rad); val s = sin(rad)
        return floatArrayOf(v[0] * c - v[1] * s, v[0] * s + v[1] * c, v[2])
    }

    private fun rotateAroundWorldX(v: FloatArray, rad: Float): FloatArray {
        val c = cos(rad); val s = sin(rad)
        return floatArrayOf(v[0], v[1] * c - v[2] * s, v[1] * s + v[2] * c)
    }

    private fun rotateAroundWorldY(v: FloatArray, rad: Float): FloatArray {
        val c = cos(rad); val s = sin(rad)
        return floatArrayOf(v[0] * c + v[2] * s, v[1], -v[0] * s + v[2] * c)
    }

    private fun assertOrthonormal(b: FloatArray) {
        for (c in 0..2) {
            val len = sqrt(b[c * 3] * b[c * 3] + b[c * 3 + 1] * b[c * 3 + 1] + b[c * 3 + 2] * b[c * 3 + 2])
            assertEquals("basis col $c unit len", 1f, len, eps)
        }
        val dotRU = b[0] * b[3] + b[1] * b[4] + b[2] * b[5]
        val dotRB = b[0] * b[6] + b[1] * b[7] + b[2] * b[8]
        val dotUB = b[3] * b[6] + b[4] * b[7] + b[5] * b[8]
        assertEquals(0f, dotRU, eps)
        assertEquals(0f, dotRB, eps)
        assertEquals(0f, dotUB, eps)
        // Right-handed determinant = +1
        val det = b[0] * (b[4] * b[8] - b[5] * b[7]) -
            b[3] * (b[1] * b[8] - b[2] * b[7]) +
            b[6] * (b[1] * b[5] - b[2] * b[4])
        assertEquals(1f, det, eps)
    }

    @Test
    fun rotation90AndRotation270AlignUprightLandscapeToOpenGlForward() {
        // ROTATION_90: portrait top edge points West (-X), right edge points Up (+Z), screen normal South (-Y)
        val raw90 = basisFromPortraitAxes(
            rightWorld = floatArrayOf(0f, 0f, 1f),
            upWorld = floatArrayOf(-1f, 0f, 0f),
            backWorld = floatArrayOf(0f, -1f, 0f),
        )
        val remapped90 = FloatArray(16)
        VrImuMath.remapMatrix4x4(raw90, VrImuMath.ROTATION_90, remapped90)
        val basis90 = FloatArray(9)
        VrImuMath.extractGlBasisFromRemapped(remapped90, basis90)
        assertOrthonormal(basis90)
        // Right = +X, Up = +Y, Back = +Z (Forward = -Z)
        assertEquals(1f, basis90[0], eps); assertEquals(0f, basis90[1], eps); assertEquals(0f, basis90[2], eps)
        assertEquals(0f, basis90[3], eps); assertEquals(1f, basis90[4], eps); assertEquals(0f, basis90[5], eps)
        assertEquals(0f, basis90[6], eps); assertEquals(0f, basis90[7], eps); assertEquals(1f, basis90[8], eps)

        // ROTATION_0 & ROTATION_180 upright mappings
        val raw0 = basisFromPortraitAxes(
            rightWorld = floatArrayOf(1f, 0f, 0f),
            upWorld = floatArrayOf(0f, 0f, 1f),
            backWorld = floatArrayOf(0f, -1f, 0f),
        )
        val remapped0 = FloatArray(16)
        VrImuMath.remapMatrix4x4(raw0, VrImuMath.ROTATION_0, remapped0)
        val basis0 = FloatArray(9)
        VrImuMath.extractGlBasisFromRemapped(remapped0, basis0)
        assertOrthonormal(basis0)
        assertEquals(1f, basis0[0], eps); assertEquals(1f, basis0[4], eps); assertEquals(1f, basis0[8], eps)

        val raw180 = basisFromPortraitAxes(
            rightWorld = floatArrayOf(-1f, 0f, 0f),
            upWorld = floatArrayOf(0f, 0f, -1f),
            backWorld = floatArrayOf(0f, -1f, 0f),
        )
        val remapped180 = FloatArray(16)
        VrImuMath.remapMatrix4x4(raw180, VrImuMath.ROTATION_180, remapped180)
        val basis180 = FloatArray(9)
        VrImuMath.extractGlBasisFromRemapped(remapped180, basis180)
        assertOrthonormal(basis180)
        assertEquals(1f, basis180[0], eps); assertEquals(1f, basis180[4], eps); assertEquals(1f, basis180[8], eps)

        // ROTATION_270: portrait top edge points East (+X), right edge points Down (-Z), screen normal South (-Y)
        val raw270 = basisFromPortraitAxes(
            rightWorld = floatArrayOf(0f, 0f, -1f),
            upWorld = floatArrayOf(1f, 0f, 0f),
            backWorld = floatArrayOf(0f, -1f, 0f),
        )
        val remapped270 = FloatArray(16)
        VrImuMath.remapMatrix4x4(raw270, VrImuMath.ROTATION_270, remapped270)
        val basis270 = FloatArray(9)
        VrImuMath.extractGlBasisFromRemapped(remapped270, basis270)
        assertOrthonormal(basis270)
        assertEquals(1f, basis270[0], eps); assertEquals(0f, basis270[1], eps); assertEquals(0f, basis270[2], eps)
        assertEquals(0f, basis270[3], eps); assertEquals(1f, basis270[4], eps); assertEquals(0f, basis270[5], eps)
        assertEquals(0f, basis270[6], eps); assertEquals(0f, basis270[7], eps); assertEquals(1f, basis270[8], eps)
    }

    @Test
    fun yawLeftRightPitchUpDownAndRollThirtyDegreesHaveNoGimbalLockOrClamp() {
        val remapped = FloatArray(16)
        val basis = FloatArray(9)

        // Turn head 90 deg LEFT (CCW around Android world +Z)
        val l90 = (PI / 2.0).toFloat()
        val rawLeft = basisFromPortraitAxes(
            rightWorld = rotateAroundWorldZ(floatArrayOf(0f, 0f, 1f), l90),
            upWorld = rotateAroundWorldZ(floatArrayOf(-1f, 0f, 0f), l90),
            backWorld = rotateAroundWorldZ(floatArrayOf(0f, -1f, 0f), l90),
        )
        VrImuMath.remapMatrix4x4(rawLeft, VrImuMath.ROTATION_90, remapped)
        VrImuMath.extractGlBasisFromRemapped(remapped, basis)
        assertOrthonormal(basis)
        // Forward = -Back should be (-1, 0, 0) (GL Left)
        assertEquals(-1f, -basis[6], eps)
        assertEquals(0f, -basis[7], eps)
        assertEquals(0f, -basis[8], eps)

        // Turn head 90 deg RIGHT (CW around Android world +Z)
        val r90 = (-PI / 2.0).toFloat()
        val rawRight = basisFromPortraitAxes(
            rightWorld = rotateAroundWorldZ(floatArrayOf(0f, 0f, 1f), r90),
            upWorld = rotateAroundWorldZ(floatArrayOf(-1f, 0f, 0f), r90),
            backWorld = rotateAroundWorldZ(floatArrayOf(0f, -1f, 0f), r90),
        )
        VrImuMath.remapMatrix4x4(rawRight, VrImuMath.ROTATION_90, remapped)
        VrImuMath.extractGlBasisFromRemapped(remapped, basis)
        assertOrthonormal(basis)
        assertEquals(1f, -basis[6], eps)
        assertEquals(0f, -basis[7], eps)
        assertEquals(0f, -basis[8], eps)

        // Pitch 45 deg UP (+X rotation in Android world lifts North forward toward +Z up)
        val p45 = (PI / 4.0).toFloat()
        val rawUp = basisFromPortraitAxes(
            rightWorld = rotateAroundWorldX(floatArrayOf(0f, 0f, 1f), p45),
            upWorld = rotateAroundWorldX(floatArrayOf(-1f, 0f, 0f), p45),
            backWorld = rotateAroundWorldX(floatArrayOf(0f, -1f, 0f), p45),
        )
        VrImuMath.remapMatrix4x4(rawUp, VrImuMath.ROTATION_90, remapped)
        VrImuMath.extractGlBasisFromRemapped(remapped, basis)
        assertOrthonormal(basis)
        assertEquals(sin(p45), -basis[7], eps)
        assertEquals(-cos(p45), -basis[8], eps)
        assertEquals(45f, (VrImuMath.computePitchRadFromGlBasis(basis) * 180.0 / PI).toFloat(), 0.2f)

        // Pitch 45 deg DOWN
        val rawDown = basisFromPortraitAxes(
            rightWorld = rotateAroundWorldX(floatArrayOf(0f, 0f, 1f), -p45),
            upWorld = rotateAroundWorldX(floatArrayOf(-1f, 0f, 0f), -p45),
            backWorld = rotateAroundWorldX(floatArrayOf(0f, -1f, 0f), -p45),
        )
        VrImuMath.remapMatrix4x4(rawDown, VrImuMath.ROTATION_90, remapped)
        VrImuMath.extractGlBasisFromRemapped(remapped, basis)
        assertOrthonormal(basis)
        assertEquals(-45f, (VrImuMath.computePitchRadFromGlBasis(basis) * 180.0 / PI).toFloat(), 0.2f)

        // Head roll +/-30 deg (and even 60 deg — zero roll clamp!)
        for (deg in listOf(-60.0, -30.0, 30.0, 60.0)) {
            val rollRad = (deg * PI / 180.0).toFloat()
            val rawRoll = basisFromPortraitAxes(
                rightWorld = rotateAroundWorldY(floatArrayOf(0f, 0f, 1f), rollRad),
                upWorld = rotateAroundWorldY(floatArrayOf(-1f, 0f, 0f), rollRad),
                backWorld = rotateAroundWorldY(floatArrayOf(0f, -1f, 0f), rollRad),
            )
            VrImuMath.remapMatrix4x4(rawRoll, VrImuMath.ROTATION_90, remapped)
            VrImuMath.extractGlBasisFromRemapped(remapped, basis)
            assertOrthonormal(basis)
            // Right-hand rule around Android +Y (North/Forward): rolling RIGHT (+rollRad) tilts Right vector DOWN (-sin)
            assertEquals(-sin(rollRad), basis[1], eps)
            assertEquals(cos(rollRad), basis[4], eps)
            assertEquals(-1f, -basis[8], eps)
        }
    }

    @Test
    fun zenithAndNadirFallbackProduceFiniteYawAndViewMatrix() {
        val remapped = FloatArray(16)
        val basis = FloatArray(9)
        val view = FloatArray(16)
        val zenithRad = (PI / 2.0).toFloat()

        // Zenith (+90 deg up, turned 90 deg left first)
        val rawZenith = basisFromPortraitAxes(
            rightWorld = rotateAroundWorldZ(rotateAroundWorldX(floatArrayOf(0f, 0f, 1f), zenithRad), (PI / 2.0).toFloat()),
            upWorld = rotateAroundWorldZ(rotateAroundWorldX(floatArrayOf(-1f, 0f, 0f), zenithRad), (PI / 2.0).toFloat()),
            backWorld = rotateAroundWorldZ(rotateAroundWorldX(floatArrayOf(0f, -1f, 0f), zenithRad), (PI / 2.0).toFloat()),
        )
        VrImuMath.remapMatrix4x4(rawZenith, VrImuMath.ROTATION_90, remapped)
        VrImuMath.extractGlBasisFromRemapped(remapped, basis)
        val zYaw = VrImuMath.computeYawRadFromGlBasis(basis)
        assertTrue(zYaw.isFinite())
        assertEquals((PI / 2.0).toFloat(), zYaw, 1e-2f)
        VrImuMath.buildViewMatrix(basis, 1f, 2f, 3f, view)
        assertTrue(view.all { it.isFinite() })

        // Nadir (-90 deg down)
        val rawNadir = basisFromPortraitAxes(
            rightWorld = rotateAroundWorldX(floatArrayOf(0f, 0f, 1f), -zenithRad),
            upWorld = rotateAroundWorldX(floatArrayOf(-1f, 0f, 0f), -zenithRad),
            backWorld = rotateAroundWorldX(floatArrayOf(0f, -1f, 0f), -zenithRad),
        )
        VrImuMath.remapMatrix4x4(rawNadir, VrImuMath.ROTATION_90, remapped)
        VrImuMath.extractGlBasisFromRemapped(remapped, basis)
        val nYaw = VrImuMath.computeYawRadFromGlBasis(basis)
        assertTrue(nYaw.isFinite())
        assertEquals(0f, nYaw, 1e-2f)
        VrImuMath.buildViewMatrix(basis, 0f, 0f, 0f, view)
        assertTrue(view.all { it.isFinite() })

        // Degenerate NaN basis safely resets to identity
        val bad = FloatArray(9) { Float.NaN }
        VrImuMath.orthonormalizeBasis(bad)
        assertOrthonormal(bad)
    }

    @Test
    fun yawOnlyRecenterPreservesGravityHorizonAndReclineModeOffsetsClampedPitch() {
        // User facing 60 deg right and pitched 30 deg UP
        val yaw60 = (-60.0 * PI / 180.0).toFloat()
        val pitch30 = (30.0 * PI / 180.0).toFloat()
        val raw = basisFromPortraitAxes(
            rightWorld = rotateAroundWorldZ(rotateAroundWorldX(floatArrayOf(0f, 0f, 1f), pitch30), yaw60),
            upWorld = rotateAroundWorldZ(rotateAroundWorldX(floatArrayOf(-1f, 0f, 0f), pitch30), yaw60),
            backWorld = rotateAroundWorldZ(rotateAroundWorldX(floatArrayOf(0f, -1f, 0f), pitch30), yaw60),
        )
        val remapped = FloatArray(16)
        VrImuMath.remapMatrix4x4(raw, VrImuMath.ROTATION_90, remapped)
        val rawGl = FloatArray(9)
        VrImuMath.extractGlBasisFromRemapped(remapped, rawGl)
        val recenterYaw = VrImuMath.computeYawRadFromGlBasis(rawGl)
        val recenterPitch = VrImuMath.computePitchRadFromGlBasis(rawGl)

        // Yaw-only recenter (reclineMode = false): yaw becomes 0 (fx=0), pitch STAYS +30 deg!
        val gravityLocked = FloatArray(9)
        VrImuMath.applyRecenterAndRecline(rawGl, recenterYaw, 0f, reclineMode = false, reclinePitchOffsetRad = recenterPitch, gravityLocked)
        assertOrthonormal(gravityLocked)
        assertEquals(0f, -gravityLocked[6], eps)
        assertEquals(30f, (VrImuMath.computePitchRadFromGlBasis(gravityLocked) * 180.0 / PI).toFloat(), 0.25f)

        // Recline mode ON: pitch offset levels forward onto horizon (0 deg)!
        val reclined = FloatArray(9)
        VrImuMath.applyRecenterAndRecline(rawGl, recenterYaw, 0f, reclineMode = true, reclinePitchOffsetRad = recenterPitch, reclined)
        assertOrthonormal(reclined)
        assertEquals(0f, -reclined[6], eps)
        assertEquals(0f, -reclined[7], eps)
        assertEquals(-1f, -reclined[8], eps)

        // Toggling recline OFF immediately restores gravity-locked +30 deg pitch
        val restored = FloatArray(9)
        VrImuMath.applyRecenterAndRecline(rawGl, recenterYaw, 0f, reclineMode = false, reclinePitchOffsetRad = recenterPitch, restored)
        assertEquals(30f, (VrImuMath.computePitchRadFromGlBasis(restored) * 180.0 / PI).toFloat(), 0.25f)

        // Extreme recline offset is clamped to +/-65 deg
        val clamped = FloatArray(9)
        VrImuMath.applyRecenterAndRecline(rawGl, recenterYaw, 0f, reclineMode = true, reclinePitchOffsetRad = (85.0 * PI / 180.0).toFloat(), clamped)
        assertEquals(-35f, (VrImuMath.computePitchRadFromGlBasis(clamped) * 180.0 / PI).toFloat(), 0.5f)

        // Non-zero touchYawRad with reclineMode = true remains orthonormal and levels pitch cleanly
        val touched = FloatArray(9)
        VrImuMath.applyRecenterAndRecline(rawGl, recenterYaw, (PI / 2.0).toFloat(), reclineMode = true, reclinePitchOffsetRad = recenterPitch, touched)
        assertOrthonormal(touched)
        assertTrue(touched.all { it.isFinite() })
        assertEquals(1f, -touched[6], eps) // turned right toward +X
    }

    @Test
    fun viewMatrixQuaternionAndCoasterCompositionAreConsistent() {
        val basis = FloatArray(9)
        VrImuMath.basisFromYawPitch(0f, 0f, basis)
        val view = FloatArray(16)
        VrImuMath.buildViewMatrix(basis, 2f, 3f, 5f, view)
        // Transforming world eye point (2,3,5) through V must yield (0,0,0)
        assertEquals(0f, view[0] * 2f + view[4] * 3f + view[8] * 5f + view[12], eps)
        assertEquals(0f, view[1] * 2f + view[5] * 3f + view[9] * 5f + view[13], eps)
        assertEquals(0f, view[2] * 2f + view[6] * 3f + view[10] * 5f + view[14], eps)

        // Quaternion covers trace > 0 and branch rotations with unit norm
        val quat = FloatArray(4)
        for (yawDeg in listOf(0.0, 90.0, 180.0, -90.0)) {
            VrImuMath.basisFromYawPitch((yawDeg * PI / 180.0).toFloat(), 0f, basis)
            VrImuMath.basisToQuaternion(basis, quat)
            val norm = sqrt(quat[0] * quat[0] + quat[1] * quat[1] + quat[2] * quat[2] + quat[3] * quat[3])
            assertEquals(1f, norm, eps)
            val backMat = FloatArray(16)
            VrImuMath.quaternionToMatrix4x4(quat[0], quat[1], quat[2], quat[3], backMat)
            assertEquals(basis[0], backMat[0], 1e-2f)
            assertEquals(basis[4], backMat[5], 1e-2f)
            assertEquals(basis[8], backMat[10], 1e-2f)
        }

        // Coaster composition: identity head on banked pose equals cart pose; 90-deg left turn looks along -cart.right
        val cart = floatArrayOf(
            0f, 0f, -1f, // cart right = -Z
            0f, 1f, 0f,  // cart up = +Y
            -1f, 0f, 0f, // cart back = -X (cart forward = +X)
        )
        val headLeft = FloatArray(9)
        VrImuMath.basisFromYawPitch((-PI / 2.0).toFloat(), 0f, headLeft)
        val world = FloatArray(9)
        VrImuMath.composeCoasterBasis(cart, headLeft, world)
        assertOrthonormal(world)
        // World forward = -world.back should point along -cart.right = (0, 0, +1)
        assertEquals(0f, -world[6], eps)
        assertEquals(0f, -world[7], eps)
        assertEquals(1f, -world[8], eps)
    }

    @Test
    fun coasterDeckHeadingsZeroPlusMinusNinetyAndOneEightyRemainOrthonormalWithZeroRollDrift() {
        val identityHead = FloatArray(9)
        VrImuMath.setIdentityBasis(identityHead)
        val cart = FloatArray(9)
        val world = FloatArray(9)
        val cases = listOf(
            0.0 to floatArrayOf(0f, 0f, -1f),
            90.0 to floatArrayOf(1f, 0f, 0f),
            -90.0 to floatArrayOf(-1f, 0f, 0f),
            180.0 to floatArrayOf(0f, 0f, 1f),
        )
        for ((headingDeg, expectedFwd) in cases) {
            VrImuMath.basisFromYawPitch((headingDeg * PI / 180.0).toFloat(), 0f, cart)
            VrImuMath.composeCoasterBasis(cart, identityHead, world)
            assertOrthonormal(world)
            assertEquals("heading=$headingDeg fwd.x", expectedFwd[0], -world[6], eps)
            assertEquals("heading=$headingDeg fwd.y", expectedFwd[1], -world[7], eps)
            assertEquals("heading=$headingDeg fwd.z", expectedFwd[2], -world[8], eps)
            assertEquals("heading=$headingDeg zero roll drift", 1f, world[4], eps)
        }
    }
}
