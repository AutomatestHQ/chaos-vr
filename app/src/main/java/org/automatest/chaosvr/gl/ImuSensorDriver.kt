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
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * Magnetometer-free 200 Hz head tracker backed by TYPE_GAME_ROTATION_VECTOR,
 * plus Walk-in-Place locomotion via TYPE_STEP_DETECTOR & TYPE_LINEAR_ACCELERATION,
 * crouch/bob height modulation, coaster ride frame composition, and Magic Window touch orbit.
 */
class ImuSensorDriver(context: Context) : SensorEventListener {
    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val gameRotationSensor: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
    private val stepSensor: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR)
    private val linearAccelSensor: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)

    private val lock = Any()
    private val rawMatrix = FloatArray(16).apply { Matrix.setIdentityM(this, 0) }
    private val remappedMatrix = FloatArray(16).apply { Matrix.setIdentityM(this, 0) }
    private var hasSensorSample = false
    private var needsRecenter = true
    private var sensorYawOffsetDeg = 0f
    private var sensorPitchOffsetDeg = 0f
    private var currentSensorYawDeg = 0f
    private var currentSensorPitchDeg = 0f
    private var currentSensorRollDeg = 0f
    private var displayRotation = Surface.ROTATION_90

    private var touchYawDeg = 0f
    private var touchPitchDeg = -4f
    private var useSensorInWindow = false
    private var coasterRideMode = false

    // Walk-in-Place (WIP) & micro-crouch locomotion state
    private var playerOffsetX = 0f
    private var playerOffsetY = 0f
    private var playerOffsetZ = 0f
    private var walkVelocityMps = 0f
    private var lastLocomotionNs = System.nanoTime()
    private var lastStepPulseNs = 0L

    fun hasSensor(): Boolean = gameRotationSensor != null

    fun setCoasterRideMode(enabled: Boolean) {
        synchronized(lock) {
            coasterRideMode = enabled
            if (enabled) {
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

    fun walkForwardPulse(meters: Float = 0.55f) {
        synchronized(lock) {
            if (coasterRideMode) return
            val yawDeg = if (hasSensorSample && useSensorInWindow) {
                wrapDeg(currentSensorYawDeg - sensorYawOffsetDeg + touchYawDeg)
            } else {
                wrapDeg(touchYawDeg)
            }
            val rad = (yawDeg * PI / 180.0).toFloat()
            playerOffsetX = (playerOffsetX + sin(rad) * meters).coerceIn(-6.8f, 6.8f)
            playerOffsetZ = (playerOffsetZ - cos(rad) * meters).coerceIn(-12.5f, 4.5f)
        }
    }

    private fun advanceLocomotion() {
        val nowNs = System.nanoTime()
        val dt = ((nowNs - lastLocomotionNs) / 1_000_000_000f).coerceIn(0f, 0.08f)
        lastLocomotionNs = nowNs
        if (coasterRideMode || walkVelocityMps <= 0.01f) {
            walkVelocityMps = 0f
            return
        }
        val yawDeg = if (hasSensorSample && useSensorInWindow) {
            wrapDeg(currentSensorYawDeg - sensorYawOffsetDeg + touchYawDeg)
        } else {
            wrapDeg(touchYawDeg)
        }
        val rad = (yawDeg * PI / 180.0).toFloat()
        val step = walkVelocityMps * dt
        playerOffsetX = (playerOffsetX + sin(rad) * step).coerceIn(-6.8f, 6.8f)
        playerOffsetZ = (playerOffsetZ - cos(rad) * step).coerceIn(-12.5f, 4.5f)
        walkVelocityMps *= (1f - (dt * 3.8f)).coerceIn(0f, 1f)
    }

    fun setDisplayRotation(display: Display?) {
        displayRotation = display?.rotation ?: Surface.ROTATION_90
    }

    fun setVrModeActive(active: Boolean) {
        synchronized(lock) {
            if (active && !useSensorInWindow) {
                needsRecenter = true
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

    fun recenter() {
        synchronized(lock) {
            needsRecenter = true
            touchYawDeg = 0f
            touchPitchDeg = -4f
            playerOffsetX = 0f
            playerOffsetY = 0f
            playerOffsetZ = 0f
            walkVelocityMps = 0f
        }
    }

    fun applyTouchOrbit(deltaXNorm: Float, deltaYNorm: Float) {
        synchronized(lock) {
            touchYawDeg = wrapDeg(touchYawDeg + deltaXNorm * 95f)
            touchPitchDeg = (touchPitchDeg + deltaYNorm * 65f).coerceIn(-68f, 62f)
        }
    }

    fun currentPitchDeg(): Float = synchronized(lock) {
        if (hasSensorSample && useSensorInWindow) {
            (currentSensorPitchDeg - sensorPitchOffsetDeg + touchPitchDeg).coerceIn(-82f, 82f)
        } else {
            touchPitchDeg
        }
    }

    /**
     * Writes the current head orientation quaternion [x, y, z, w] for real-time HRTF surround mixing.
     */
    fun getHeadQuaternion(out: FloatArray) {
        val yawDeg: Float
        val pitchDeg: Float
        val rollDeg: Float
        synchronized(lock) {
            if (hasSensorSample && useSensorInWindow) {
                yawDeg = wrapDeg(currentSensorYawDeg - sensorYawOffsetDeg + touchYawDeg)
                pitchDeg = (currentSensorPitchDeg - sensorPitchOffsetDeg + touchPitchDeg).coerceIn(-80f, 80f)
                rollDeg = currentSensorRollDeg.coerceIn(-35f, 35f)
            } else {
                yawDeg = wrapDeg(touchYawDeg)
                pitchDeg = touchPitchDeg.coerceIn(-68f, 62f)
                rollDeg = 0f
            }
        }
        val hy = (yawDeg * PI / 360.0)
        val hp = (pitchDeg * PI / 360.0)
        val hr = (rollDeg * PI / 360.0)
        val cy = cos(hy); val sy = sin(hy)
        val cp = cos(hp); val sp = sin(hp)
        val cr = cos(hr); val sr = sin(hr)
        out[0] = (sr * cp * cy - cr * sp * sy).toFloat()
        out[1] = (cr * sp * cy + sr * cp * sy).toFloat()
        out[2] = (cr * cp * sy - sr * sp * cy).toFloat()
        out[3] = (cr * cp * cy + sr * sp * sy).toFloat()
    }

    /**
     * Writes camera-forward unit vector and populates [outView] with a column-major look matrix
     * for an eye shifted horizontally by [eyeOffsetMeters] relative to the head origin.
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
        val yawDeg: Float
        val pitchDeg: Float
        val rollDeg: Float
        val ox: Float
        val oy: Float
        val oz: Float
        synchronized(lock) {
            advanceLocomotion()
            ox = playerOffsetX
            oy = playerOffsetY
            oz = playerOffsetZ
            if (hasSensorSample && useSensorInWindow) {
                yawDeg = wrapDeg(currentSensorYawDeg - sensorYawOffsetDeg + touchYawDeg)
                pitchDeg = (currentSensorPitchDeg - sensorPitchOffsetDeg + touchPitchDeg).coerceIn(-80f, 80f)
                rollDeg = currentSensorRollDeg.coerceIn(-35f, 35f)
            } else {
                val swayYaw = sin(idleTimeS * 0.28f) * 5.2f
                val swayPitch = sin(idleTimeS * 0.19f) * 1.4f
                yawDeg = wrapDeg(touchYawDeg + swayYaw)
                pitchDeg = (touchPitchDeg + swayPitch).coerceIn(-68f, 62f)
                rollDeg = 0f
            }
        }

        val yawRad = (yawDeg * PI / 180.0).toFloat()
        val pitchRad = (pitchDeg * PI / 180.0).toFloat()
        val cp = cos(pitchRad)
        val sp = sin(pitchRad)
        val sy = sin(yawRad)
        val cy = cos(yawRad)

        val fx = sy * cp
        val fy = sp
        val fz = -cy * cp
        outForward[0] = fx
        outForward[1] = fy
        outForward[2] = fz

        // Right vector orthogonal to forward and world up
        val rx = cy
        val rz = sy

        val cx = baseX + ox + rx * eyeOffsetMeters
        val cyPos = baseY + oy
        val cz = baseZ + oz + rz * eyeOffsetMeters
        outCamPos[0] = cx
        outCamPos[1] = cyPos
        outCamPos[2] = cz

        val rollRad = (rollDeg * PI / 180.0).toFloat()
        val upX = -sin(rollRad) * rx
        val upY = cos(rollRad)
        val upZ = -sin(rollRad) * rz

        Matrix.setLookAtM(
            outView,
            0,
            cx, cyPos, cz,
            cx + fx * 10f, cyPos + fy * 10f, cz + fz * 10f,
            upX, upY, upZ,
        )
    }

    /**
     * Composes the viewer's head orientation onto the moving rollercoaster cart coordinate frame.
     */
    fun computeCoasterViewMatrix(
        outView: FloatArray,
        outCamPos: FloatArray,
        outForward: FloatArray,
        pose: CoasterPose,
        eyeOffsetMeters: Float,
    ) {
        val yawRad: Float
        val pitchRad: Float
        synchronized(lock) {
            val yDeg = if (hasSensorSample && useSensorInWindow) {
                wrapDeg(currentSensorYawDeg - sensorYawOffsetDeg + touchYawDeg)
            } else {
                wrapDeg(touchYawDeg)
            }
            val pDeg = if (hasSensorSample && useSensorInWindow) {
                (currentSensorPitchDeg - sensorPitchOffsetDeg + touchPitchDeg).coerceIn(-75f, 75f)
            } else {
                touchPitchDeg.coerceIn(-68f, 62f)
            }
            yawRad = (yDeg * PI / 180.0).toFloat()
            pitchRad = (pDeg * PI / 180.0).toFloat()
        }
        val sy = sin(yawRad); val cy = cos(yawRad)
        val sp = sin(pitchRad); val cp = cos(pitchRad)
        // Local forward in cart frame (z-forward = pose.f, x-right = pose.r, y-up = pose.u)
        val fx = pose.fx * (cy * cp) + pose.rx * (sy * cp) + pose.ux * sp
        val fy = pose.fy * (cy * cp) + pose.ry * (sy * cp) + pose.uy * sp
        val fz = pose.fz * (cy * cp) + pose.rz * (sy * cp) + pose.uz * sp
        outForward[0] = fx
        outForward[1] = fy
        outForward[2] = fz

        val cx = pose.px + pose.ux * 1.15f + pose.rx * eyeOffsetMeters
        val cyPos = pose.py + pose.uy * 1.15f + pose.ry * eyeOffsetMeters
        val cz = pose.pz + pose.uz * 1.15f + pose.rz * eyeOffsetMeters
        outCamPos[0] = cx
        outCamPos[1] = cyPos
        outCamPos[2] = cz

        Matrix.setLookAtM(
            outView,
            0,
            cx, cyPos, cz,
            cx + fx * 12f, cyPos + fy * 12f, cz + fz * 12f,
            pose.ux, pose.uy, pose.uz,
        )
    }

    override fun onSensorChanged(event: SensorEvent?) {
        if (event == null) return
        when (event.sensor.type) {
            Sensor.TYPE_STEP_DETECTOR -> {
                synchronized(lock) {
                    if (!coasterRideMode) {
                        walkVelocityMps = (walkVelocityMps + 1.9f).coerceAtMost(3.4f)
                    }
                }
                return
            }
            Sensor.TYPE_LINEAR_ACCELERATION -> {
                val ay = event.values.getOrNull(1) ?: 0f
                val nowNs = System.nanoTime()
                synchronized(lock) {
                    if (!coasterRideMode && abs(ay) > 2.2f && nowNs - lastStepPulseNs > 280_000_000L) {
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
        val (axisX, axisY) = when (displayRotation) {
            Surface.ROTATION_90 -> SensorManager.AXIS_Y to SensorManager.AXIS_MINUS_X
            Surface.ROTATION_270 -> SensorManager.AXIS_MINUS_Y to SensorManager.AXIS_X
            Surface.ROTATION_180 -> SensorManager.AXIS_MINUS_X to SensorManager.AXIS_MINUS_Y
            else -> SensorManager.AXIS_X to SensorManager.AXIS_Y
        }
        SensorManager.remapCoordinateSystem(rawMatrix, axisX, axisY, remappedMatrix)

        // Extract forward direction (-Z in camera space) from remapped matrix
        val fx = -remappedMatrix[8]
        val fy = -remappedMatrix[9]
        val fz = -remappedMatrix[10]
        val yaw = (atan2(fx.toDouble(), (-fz).toDouble()) * 180.0 / PI).toFloat()
        val pitch = (asin(fy.coerceIn(-1f, 1f).toDouble()) * 180.0 / PI).toFloat()
        val roll = (atan2(remappedMatrix[4].toDouble(), remappedMatrix[5].toDouble()) * 180.0 / PI).toFloat()

        synchronized(lock) {
            currentSensorYawDeg = yaw
            currentSensorPitchDeg = pitch
            currentSensorRollDeg = roll
            hasSensorSample = true
            if (needsRecenter) {
                sensorYawOffsetDeg = yaw
                sensorPitchOffsetDeg = pitch
                needsRecenter = false
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    companion object {
        fun wrapDeg(deg: Float): Float {
            var v = deg
            while (v > 180f) v -= 360f
            while (v < -180f) v += 360f
            return v
        }
    }
}
