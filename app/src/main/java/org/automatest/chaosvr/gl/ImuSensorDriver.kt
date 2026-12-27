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
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * Magnetometer-free 200 Hz head tracker backed exclusively by TYPE_GAME_ROTATION_VECTOR,
 * paired with Magic Window touch-drag orbit and seated yaw recentering.
 */
class ImuSensorDriver(context: Context) : SensorEventListener {
    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val gameRotationSensor: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)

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

    fun hasSensor(): Boolean = gameRotationSensor != null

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
        val sensor = gameRotationSensor ?: return
        val periodUs = GameRotationImuPolicy.negotiatePeriodUs(sensor.minDelay.toLong()).toInt()
        sensorManager?.registerListener(this, sensor, periodUs)
    }

    fun stop() {
        sensorManager?.unregisterListener(this)
    }

    fun recenter() {
        synchronized(lock) {
            needsRecenter = true
            touchYawDeg = 0f
            touchPitchDeg = -4f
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
        synchronized(lock) {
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

        val cx = baseX + rx * eyeOffsetMeters
        val cyPos = baseY
        val cz = baseZ + rz * eyeOffsetMeters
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

    override fun onSensorChanged(event: SensorEvent?) {
        if (event?.sensor?.type != Sensor.TYPE_GAME_ROTATION_VECTOR) return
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
