// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.safety

import org.automatest.chaosvr.media.MandatoryAcousticSink
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sqrt

enum class ShieldState { SHIELDED, HOLDING, ABORT_FLASH, UNLOCKED }

class VisorTouchShield {
    companion object {
        const val HOLD_THRESHOLD_MS = 5_000L
        const val EDGE_DEADZONE_FRAC = 0.08f
        const val COLOR_TRACK = "#64748B"
        const val COLOR_HOLD_FILL = "#4ADE32"
        const val COLOR_ABORT_GARNET = "#C4162A"
        const val COLOR_DARK_BG = "#0F172A"
    }

    var state: ShieldState = ShieldState.SHIELDED
        private set
    private var holdStartMs: Long = 0L

    fun onPointerDown(normX: Float, normY: Float, pointerCount: Int, nowMs: Long) {
        if (pointerCount >= 3) {
            state = ShieldState.UNLOCKED
            return
        }
        val isEdge = normX < EDGE_DEADZONE_FRAC || normX > 1f - EDGE_DEADZONE_FRAC ||
            normY < EDGE_DEADZONE_FRAC || normY > 1f - EDGE_DEADZONE_FRAC
        if (isEdge) return
        state = ShieldState.HOLDING
        holdStartMs = nowMs
    }

    fun onPointerUp(nowMs: Long) {
        if (state != ShieldState.HOLDING) return
        state = if (nowMs - holdStartMs >= HOLD_THRESHOLD_MS) {
            ShieldState.UNLOCKED
        } else {
            ShieldState.ABORT_FLASH
        }
    }

    fun holdProgress(nowMs: Long): Float = when (state) {
        ShieldState.UNLOCKED -> 1.0f
        ShieldState.HOLDING -> ((nowMs - holdStartMs).coerceAtLeast(0L).toFloat() / HOLD_THRESHOLD_MS.toFloat()).coerceIn(0f, 1f)
        else -> 0.0f
    }

    fun remainingHoldSeconds(nowMs: Long): Int = when (state) {
        ShieldState.UNLOCKED -> 0
        ShieldState.HOLDING -> {
            val remMs = (HOLD_THRESHOLD_MS - (nowMs - holdStartMs)).coerceAtLeast(0L)
            ((remMs + 999L) / 1000L).toInt()
        }
        else -> (HOLD_THRESHOLD_MS / 1000L).toInt()
    }

    /**
     * Advances an active hold and auto-transitions HOLDING -> UNLOCKED at HOLD_THRESHOLD_MS
     * so users never have to guess when to release.
     */
    fun onHoldTick(nowMs: Long): Boolean {
        if (state == ShieldState.HOLDING && nowMs - holdStartMs >= HOLD_THRESHOLD_MS) {
            state = ShieldState.UNLOCKED
            return true
        }
        return false
    }

    fun remoteUnlock() {
        state = ShieldState.UNLOCKED
    }

    fun lock() {
        state = ShieldState.SHIELDED
    }
}

enum class RestMode { ACTIVE, REST_BREAK_20S, SESSION_CAP_REACHED }

/**
 * Non-skippable 20-20-20 Voxel Emerald rest timer & parent session cap (20/30/40 min).
 * Zero skip or bypass methods are exposed to the kid UI.
 */
class RestTimerPolicy(
    sessionCapMinutes: Int = 20,
) {
    companion object {
        const val WORK_INTERVAL_S = 20L * 60L
        const val REST_DURATION_S = 20L
        const val REST_SANCTUARY_WORLD = "09-zen-lantern-courtyard"
        val ALLOWED_CAPS = setOf(20, 30, 40)
    }

    var sessionCapMinutes: Int = sessionCapMinutes
        private set

    init {
        require(sessionCapMinutes in ALLOWED_CAPS) { "session cap must be 20, 30, or 40 min" }
    }

    fun setSessionCapMinutes(minutes: Int) {
        require(minutes in ALLOWED_CAPS) { "session cap must be 20, 30, or 40 min" }
        sessionCapMinutes = minutes
    }

    var activeSeconds: Long = 0L
        private set
    var restElapsedSeconds: Long = 0L
        private set
    var mode: RestMode = RestMode.ACTIVE
        private set

    fun tickActive(dtSeconds: Long) {
        if (dtSeconds <= 0L || mode != RestMode.ACTIVE) return
        activeSeconds += dtSeconds
        if (activeSeconds >= sessionCapMinutes * 60L) {
            mode = RestMode.SESSION_CAP_REACHED
        } else if (activeSeconds > 0L && activeSeconds % WORK_INTERVAL_S == 0L) {
            mode = RestMode.REST_BREAK_20S
            restElapsedSeconds = 0L
        }
    }

    fun tickRest(dtSeconds: Long) {
        if (dtSeconds <= 0L || mode != RestMode.REST_BREAK_20S) return
        restElapsedSeconds += dtSeconds
        if (restElapsedSeconds >= REST_DURATION_S) {
            mode = RestMode.ACTIVE
            restElapsedSeconds = 0L
        }
    }

    fun remainingRestSeconds(): Long =
        (REST_DURATION_S - restElapsedSeconds).coerceAtLeast(0L)

    fun parentTriggerRest() {
        if (mode == RestMode.ACTIVE) {
            mode = RestMode.REST_BREAK_20S
            restElapsedSeconds = 0L
        }
    }

    fun parentEndSession() {
        mode = RestMode.SESSION_CAP_REACHED
    }
}

class AcousticSafetyBus(
    sensitivityDbPerMw: Double = DEFAULT_SENSITIVITY_DB_PER_MW,
    maxSplDba: Double = MAX_SPL_DBA,
) : MandatoryAcousticSink {
    companion object {
        const val MAX_SPL_DBA = 82.0
        const val DEFAULT_SENSITIVITY_DB_PER_MW = 100.0
    }

    private val safeSensitivity = if (sensitivityDbPerMw.isFinite()) {
        sensitivityDbPerMw.coerceIn(70.0, 125.0)
    } else {
        DEFAULT_SENSITIVITY_DB_PER_MW
    }
    private val clampedCap = if (maxSplDba.isFinite()) {
        maxSplDba.coerceIn(50.0, MAX_SPL_DBA)
    } else {
        MAX_SPL_DBA
    }

    override fun submitStereoPcm(interleavedStereo: FloatArray, sampleRateHz: Int): FloatArray {
        if (interleavedStereo.isEmpty()) return interleavedStereo
        val attenuationDb = (safeSensitivity - clampedCap).coerceAtLeast(0.0)
        val maxAllowed = 10.0.pow(-attenuationDb / 20.0)
        var sumSq = 0.0
        for (s in interleavedStereo) {
            val finite = if (s.isFinite()) s.toDouble() else 0.0
            sumSq += finite * finite
        }
        val rms = if (sumSq.isFinite()) sqrt(sumSq / interleavedStereo.size) else 1.0
        val gain = if (rms > maxAllowed && rms > 1e-9) maxAllowed / rms else 1.0
        return FloatArray(interleavedStereo.size) { i ->
            val raw = interleavedStereo[i]
            val scaled = if (raw.isFinite()) raw.toDouble() * gain else 0.0
            if (scaled.isFinite()) scaled.coerceIn(-maxAllowed, maxAllowed).toFloat() else 0f
        }
    }

    fun estimateSplDba(interleavedStereo: FloatArray): Double {
        if (interleavedStereo.isEmpty()) return 0.0
        var sumSq = 0.0
        for (s in interleavedStereo) {
            val finite = if (s.isFinite()) s.toDouble() else 0.0
            sumSq += finite * finite
        }
        val rms = if (sumSq.isFinite()) sqrt(sumSq / interleavedStereo.size) else 0.0
        return if (rms <= 1e-9) 0.0 else (safeSensitivity + 20.0 * log10(rms)).coerceAtLeast(0.0)
    }
}
