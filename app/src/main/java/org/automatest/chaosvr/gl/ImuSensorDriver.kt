// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.gl

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.opengl.Matrix
import android.view.Display
import android.view.Surface
import org.automatest.chaosvr.optics.GameRotationImuPolicy
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Magnetometer-free 200 Hz head tracker backed by TYPE_GAME_ROTATION_VECTOR,
 * plus Walk-in-Place locomotion via TYPE_STEP_DETECTOR & TYPE_LINEAR_ACCELERATION,
 * crouch/bob height modulation, coaster ride frame composition, and Magic Window touch orbit.
 *
 * Uses pure column-based Android Z-up to OpenGL Y-up basis math (VrImuMath):
 * zero Euler gimbal lock, zero roll clamp, yaw-only gravity-locked recenter by default,
 * and optional clamped Cinema recline mode.
 */
class ImuSensorDriver(context: Context) : SensorEventListener {
    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val gameRotationSensor: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
    private val stepSensor: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR)
    private val linearAccelSensor: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)

    private val lock = Any()
    private val rawMatrix = FloatArray(16).apply { Matrix.setIdentityM(this, 0) }
    private val remappedMatrix = FloatArray(16).apply { Matrix.setIdentityM(this, 0) }
    private val rawGlBasis = FloatArray(9).apply { VrImuMath.setIdentityBasis(this) }
    private val activeGlBasis = FloatArray(9).apply { VrImuMath.setIdentityBasis(this) }
    private val cartBasis = FloatArray(9).apply { VrImuMath.setIdentityBasis(this) }
    private val worldBasis = FloatArray(9).apply { VrImuMath.setIdentityBasis(this) }

    private var hasSensorSample = false
    private var needsRecenter = true
    private var needsYawOnlyRecenter = false
    private var recenterYawRad = 0f
    private var reclineMode = false
    private var reclinePitchOffsetRad = 0f
    private var displayRotation = Surface.ROTATION_90

    private var touchYawDeg = 0f
    private var touchPitchDeg = -4f
    private var useSensorInWindow = false
    private var coasterRideMode = false

    // Walk-in-Place (WIP), Auto-Walk & micro-crouch locomotion state
    private var playerOffsetX = 0f
    private var playerOffsetY = 0f
    private var playerOffsetZ = 0f
    private var walkVelocityMps = 0f
    private var autoWalkEnabled = false
    private var walkInputSuppressed = false
    private var lastLocomotionNs = System.nanoTime()
    private var lastStepPulseNs = 0L

    fun hasSensor(): Boolean = gameRotationSensor != null

    /**
     * Writes the active head orientation quaternion (qx, qy, qz, qw) for head-tracked 7.1 HRTF audio.
     */
    fun currentHeadQuaternion(out: FloatArray = FloatArray(4)): FloatArray = synchronized(lock) {
        if (hasSensorSample) {
            computeActiveSensorBasisLocked(activeGlBasis)
            val m00 = activeGlBasis[0]; val m10 = activeGlBasis[1]; val m20 = activeGlBasis[2]
            val m01 = activeGlBasis[3]; val m11 = activeGlBasis[4]; val m21 = activeGlBasis[5]
            val m02 = activeGlBasis[6]; val m12 = activeGlBasis[7]; val m22 = activeGlBasis[8]
            val trace = m00 + m11 + m22
            if (trace > 0f) {
                val s = sqrt(trace + 1f) * 2f
                out[3] = 0.25f * s
                out[0] = (m21 - m12) / s
                out[1] = (m02 - m20) / s
                out[2] = (m10 - m01) / s
            } else if (m00 > m11 && m00 > m22) {
                val s = sqrt(1f + m00 - m11 - m22) * 2f
                out[3] = (m21 - m12) / s
                out[0] = 0.25f * s
                out[1] = (m01 + m10) / s
                out[2] = (m02 + m20) / s
            } else if (m11 > m22) {
                val s = sqrt(1f + m11 - m00 - m22) * 2f
                out[3] = (m02 - m20) / s
                out[0] = (m01 + m10) / s
                out[1] = 0.25f * s
                out[2] = (m12 + m21) / s
            } else {
                val s = sqrt(1f + m22 - m00 - m11) * 2f
                out[3] = (m10 - m01) / s
                out[0] = (m02 + m20) / s
                out[1] = (m12 + m21) / s
                out[2] = 0.25f * s
            }
        } else {
            val halfYaw = (wrapDeg(touchYawDeg) * PI / 360.0).toFloat()
            out[0] = 0f
            out[1] = sin(halfYaw)
            out[2] = 0f
            out[3] = cos(halfYaw)
        }
        out
    }

    fun setReclineMode(enabled: Boolean) {
        synchronized(lock) {
            reclineMode = enabled
            if (!enabled) {
                reclinePitchOffsetRad = 0f
            } else if (hasSensorSample) {
                reclinePitchOffsetRad = VrImuMath.computePitchRadFromGlBasis(rawGlBasis)
                    .coerceIn(-VrImuMath.MAX_RECLINE_PITCH_RAD, VrImuMath.MAX_RECLINE_PITCH_RAD)
            }
        }
    }

    fun isReclineMode(): Boolean = synchronized(lock) { reclineMode }

    fun setCoasterRideMode(enabled: Boolean) {
        synchronized(lock) {
            coasterRideMode = enabled
            if (enabled) {
                walkVelocityMps = 0f
                autoWalkEnabled = false
            }
        }
    }

    fun setAutoWalkEnabled(enabled: Boolean) {
        synchronized(lock) {
            autoWalkEnabled = enabled && !coasterRideMode
            if (!autoWalkEnabled) {
                walkVelocityMps = 0f
            }
            lastLocomotionNs = System.nanoTime()
        }
    }

    fun isAutoWalkEnabled(): Boolean = synchronized(lock) { autoWalkEnabled }

    fun setWalkInputSuppressed(suppressed: Boolean) {
        synchronized(lock) {
            walkInputSuppressed = suppressed
            if (suppressed) {
                walkVelocityMps = 0f
            }
        }
    }

    fun getPlayerOffset(out: FloatArray) {
        synchronized(lock) {
            out[0] = playerOffsetX
            out[1] = playerOffsetY
            out[2] = playerOffsetZ
        }
    }

    fun resetLocomotion() {
        synchronized(lock) {
            playerOffsetX = 0f
            playerOffsetY = 0f
            playerOffsetZ = 0f
            walkVelocityMps = 0f
            lastLocomotionNs = System.nanoTime()
        }
    }

    private fun activeHorizontalForwardLocked(): Pair<Float, Float> {
        if (hasSensorSample && useSensorInWindow) {
            computeActiveSensorBasisLocked(activeGlBasis)
            val fx = -activeGlBasis[6]
            val fz = -activeGlBasis[8]
            val len = sqrt(fx * fx + fz * fz)
            if (len > 0.05f) return (fx / len) to (fz / len)
        }
        val rad = (wrapDeg(touchYawDeg) * PI / 180.0).toFloat()
        return sin(rad) to -cos(rad)
    }

    fun walkForwardPulse(meters: Float = 0.55f) {
        synchronized(lock) {
            if (coasterRideMode) return
            val (fx, fz) = activeHorizontalForwardLocked()
            playerOffsetX = (playerOffsetX + fx * meters).coerceIn(-6.8f, 6.8f)
            playerOffsetZ = (playerOffsetZ + fz * meters).coerceIn(-12.5f, 4.5f)
        }
    }

    /**
     * Advances Walk-in-Place / Auto-Walk locomotion exactly once per rendered frame so both
     * stereo eyes share identical camera translation with zero L/R shear.
     */
    fun advanceLocomotionFrame() {
        synchronized(lock) {
            val nowNs = System.nanoTime()
            val dt = ((nowNs - lastLocomotionNs) / 1_000_000_000f).coerceIn(0f, 0.08f)
            lastLocomotionNs = nowNs
            val speedMps = when {
                coasterRideMode -> {
                    walkVelocityMps = 0f
                    autoWalkEnabled = false
                    0f
                }
                walkInputSuppressed -> {
                    walkVelocityMps = 0f
                    0f
                }
                autoWalkEnabled -> AUTO_WALK_SPEED_MPS
                walkVelocityMps > 0.01f -> walkVelocityMps
                else -> {
                    walkVelocityMps = 0f
                    0f
                }
            }
            if (speedMps <= 0f) return
            val (fx, fz) = activeHorizontalForwardLocked()
            val step = speedMps * dt
            playerOffsetX = (playerOffsetX + fx * step).coerceIn(-6.8f, 6.8f)
            playerOffsetZ = (playerOffsetZ + fz * step).coerceIn(-12.5f, 4.5f)
            if (!autoWalkEnabled) {
                walkVelocityMps *= (1f - (dt * 3.8f)).coerceIn(0f, 1f)
            }
        }
    }

    fun setDisplayRotation(display: Display?) {
        setDisplayRotationValue(display?.rotation ?: Surface.ROTATION_90)
    }

    fun setDisplayRotationValue(rotation: Int) {
        synchronized(lock) {
            displayRotation = rotation
        }
    }

    fun setVrModeActive(active: Boolean) {
        synchronized(lock) {
            if (active && !useSensorInWindow) {
                captureRecenterOffsetsLocked()
            }
            useSensorInWindow = active
        }
    }

    fun start() {
        gameRotationSensor?.let { sensor ->
            val periodUs = GameRotationImuPolicy.negotiatePeriodUs(sensor.minDelay.toLong()).toInt()
            sensorManager?.registerListener(this, sensor, periodUs)
        }
        stepSensor?.let { sensor ->
            sensorManager?.registerListener(this, sensor, SensorManager.SENSOR_DELAY_GAME)
        }
        linearAccelSensor?.let { sensor ->
            sensorManager?.registerListener(this, sensor, SensorManager.SENSOR_DELAY_GAME)
        }
    }

    fun stop() {
        sensorManager?.unregisterListener(this)
    }

    private fun captureRecenterOffsetsLocked() {
        if (hasSensorSample) {
            recenterYawRad = VrImuMath.computeYawRadFromGlBasis(rawGlBasis)
            reclinePitchOffsetRad = if (reclineMode) {
                VrImuMath.computePitchRadFromGlBasis(rawGlBasis)
                    .coerceIn(-VrImuMath.MAX_RECLINE_PITCH_RAD, VrImuMath.MAX_RECLINE_PITCH_RAD)
            } else {
                0f
            }
            needsRecenter = false
        } else {
            needsRecenter = true
        }
    }

    fun recenter() {
        synchronized(lock) {
            touchYawDeg = 0f
            touchPitchDeg = -4f
            playerOffsetX = 0f
            playerOffsetY = 0f
            playerOffsetZ = 0f
            walkVelocityMps = 0f
            captureRecenterOffsetsLocked()
        }
    }

    /**
     * Yaw-only gravity-locked recenter (used by look-straight-down gaze recenter).
     * Never overwrites Cinema recline pitch offset while looking toward nadir.
     */
    fun recenterYawOnly() {
        synchronized(lock) {
            touchYawDeg = 0f
            if (hasSensorSample) {
                recenterYawRad = VrImuMath.computeYawRadFromGlBasis(rawGlBasis)
                needsRecenter = false
                needsYawOnlyRecenter = false
            } else {
                needsYawOnlyRecenter = true
            }
        }
    }

    fun applyTouchOrbit(deltaXNorm: Float, deltaYNorm: Float) {
        synchronized(lock) {
            touchYawDeg = wrapDeg(touchYawDeg + deltaXNorm * 95f)
            touchPitchDeg = (touchPitchDeg + deltaYNorm * 65f).coerceIn(-68f, 62f)
        }
    }

    private fun computeActiveSensorBasisLocked(outBasis9: FloatArray) {
        VrImuMath.applyRecenterAndRecline(
            rawGlBasis9 = rawGlBasis,
            recenterYawRad = recenterYawRad,
            touchYawRad = (touchYawDeg * PI / 180.0).toFloat(),
            reclineMode = reclineMode,
            reclinePitchOffsetRad = reclinePitchOffsetRad,
            outBasis9 = outBasis9,
        )
    }

    private fun computeActiveBasisLocked(outBasis9: FloatArray, swayYawRad: Float = 0f, swayPitchRad: Float = 0f) {
        if (hasSensorSample && useSensorInWindow) {
            computeActiveSensorBasisLocked(outBasis9)
        } else {
            val yawRad = (wrapDeg(touchYawDeg) * PI / 180.0).toFloat() + swayYawRad
            val pitchRad = (touchPitchDeg * PI / 180.0).toFloat().coerceIn(
                (-68.0 * PI / 180.0).toFloat(),
                (62.0 * PI / 180.0).toFloat(),
            ) + swayPitchRad
            VrImuMath.basisFromYawPitch(yawRad, pitchRad, outBasis9)
        }
    }

    fun currentPitchDeg(): Float = synchronized(lock) {
        computeActiveBasisLocked(activeGlBasis)
        (VrImuMath.computePitchRadFromGlBasis(activeGlBasis) * 180.0 / PI).toFloat()
    }

    fun currentYawDeg(): Float = synchronized(lock) {
        computeActiveBasisLocked(activeGlBasis)
        (VrImuMath.computeYawRadFromGlBasis(activeGlBasis) * 180.0 / PI).toFloat()
    }

    /**
     * Writes the current head orientation quaternion [x, y, z, w] for real-time HRTF surround mixing.
     * Derived directly from the corrected 3D basis (zero gimbal lock, zero roll clamp).
     */
    fun getHeadQuaternion(out: FloatArray) {
        synchronized(lock) {
            computeActiveBasisLocked(activeGlBasis)
            VrImuMath.basisToQuaternion(activeGlBasis, out)
        }
    }

    /**
     * Writes camera-forward unit vector and populates [outView] with a column-major view matrix
     * V = R^T * T(-eyePos) for an eye shifted horizontally along head-right by [eyeOffsetMeters].
     */
    fun computeViewMatrix(
        outView: FloatArray,
        outCamPos: FloatArray,
        outForward: FloatArray,
        baseX: Float,
        baseY: Float,
        baseZ: Float,
        eyeOffsetMeters: Float,
        idleTimeS: Float,
    ) {
        val ox: Float
        val oy: Float
        val oz: Float
        val rx: Float; val ry: Float; val rz: Float
        synchronized(lock) {
            ox = playerOffsetX
            oy = playerOffsetY
            oz = playerOffsetZ
            val swayYaw = if (hasSensorSample && useSensorInWindow) 0f else (sin(idleTimeS * 0.28f) * 5.2f * PI / 180.0).toFloat()
            val swayPitch = if (hasSensorSample && useSensorInWindow) 0f else (sin(idleTimeS * 0.19f) * 1.4f * PI / 180.0).toFloat()
            computeActiveBasisLocked(activeGlBasis, swayYaw, swayPitch)

            rx = activeGlBasis[0]; ry = activeGlBasis[1]; rz = activeGlBasis[2]
            outForward[0] = -activeGlBasis[6]
            outForward[1] = -activeGlBasis[7]
            outForward[2] = -activeGlBasis[8]

            val cx = baseX + ox + rx * eyeOffsetMeters
            val cyPos = baseY + oy + ry * eyeOffsetMeters
            val cz = baseZ + oz + rz * eyeOffsetMeters
            outCamPos[0] = cx
            outCamPos[1] = cyPos
            outCamPos[2] = cz

            VrImuMath.buildViewMatrix(activeGlBasis, cx, cyPos, cz, outView)
        }
    }

    /**
     * Composes the viewer's full 3D head orientation basis onto the moving rollercoaster cart frame.
     */
    fun computeCoasterViewMatrix(
        outView: FloatArray,
        outCamPos: FloatArray,
        outForward: FloatArray,
        pose: CoasterPose,
        eyeOffsetMeters: Float,
    ) {
        synchronized(lock) {
            computeActiveBasisLocked(activeGlBasis)
            cartBasis[0] = pose.rx; cartBasis[1] = pose.ry; cartBasis[2] = pose.rz
            cartBasis[3] = pose.ux; cartBasis[4] = pose.uy; cartBasis[5] = pose.uz
            cartBasis[6] = -pose.fx; cartBasis[7] = -pose.fy; cartBasis[8] = -pose.fz
            VrImuMath.composeCoasterBasis(cartBasis, activeGlBasis, worldBasis)

            outForward[0] = -worldBasis[6]
            outForward[1] = -worldBasis[7]
            outForward[2] = -worldBasis[8]

            val cx = pose.px + pose.ux * 1.15f + worldBasis[0] * eyeOffsetMeters
            val cyPos = pose.py + pose.uy * 1.15f + worldBasis[1] * eyeOffsetMeters
            val cz = pose.pz + pose.uz * 1.15f + worldBasis[2] * eyeOffsetMeters
            outCamPos[0] = cx
            outCamPos[1] = cyPos
            outCamPos[2] = cz

            VrImuMath.buildViewMatrix(worldBasis, cx, cyPos, cz, outView)
        }
    }

    override fun onSensorChanged(event: SensorEvent?) {
        if (event == null) return
        when (event.sensor.type) {
            Sensor.TYPE_STEP_DETECTOR -> {
                synchronized(lock) {
                    if (!coasterRideMode && !walkInputSuppressed) {
                        walkVelocityMps = (walkVelocityMps + 1.9f).coerceAtMost(3.4f)
                    }
                }
                return
            }
            Sensor.TYPE_LINEAR_ACCELERATION -> {
                val ay = event.values.getOrNull(1) ?: 0f
                val nowNs = System.nanoTime()
                synchronized(lock) {
                    if (!coasterRideMode && !walkInputSuppressed && abs(ay) > 2.2f && nowNs - lastStepPulseNs > 280_000_000L) {
                        lastStepPulseNs = nowNs
                        walkVelocityMps = (walkVelocityMps + 1.35f).coerceAtMost(2.8f)
                    }
                    // Gentle crouch / bob vertical micro-6DoF response
                    val bob = (ay * 0.045f).coerceIn(-0.35f, 0.20f)
                    playerOffsetY = playerOffsetY * 0.86f + bob * 0.14f
                }
                return
            }
            Sensor.TYPE_GAME_ROTATION_VECTOR -> Unit
            else -> return
        }
        SensorManager.getRotationMatrixFromVector(rawMatrix, event.values)
        val rot = synchronized(lock) { displayRotation }
        val (axisX, axisY) = VrImuMath.remapAxesForDisplay(rot)
        SensorManager.remapCoordinateSystem(rawMatrix, axisX, axisY, remappedMatrix)

        synchronized(lock) {
            VrImuMath.extractGlBasisFromRemapped(remappedMatrix, rawGlBasis)
            hasSensorSample = true
            if (needsRecenter) {
                captureRecenterOffsetsLocked()
                needsYawOnlyRecenter = false
            } else if (needsYawOnlyRecenter) {
                recenterYawRad = VrImuMath.computeYawRadFromGlBasis(rawGlBasis)
                needsYawOnlyRecenter = false
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    companion object {
        const val AUTO_WALK_SPEED_MPS = 1.1f

        fun wrapDeg(deg: Float): Float {
            var v = deg
            while (v > 180f) v -= 360f
            while (v < -180f) v += 360f
            return v
        }
    }
}
