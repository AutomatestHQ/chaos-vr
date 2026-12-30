// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.media

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Real-time float32 Cinema Surround DSP supporting:
 * 1) True Multichannel (5.1 / 7.1 -> head-tracked 7.1 virtual auditorium speaker array).
 * 2) Simulated Cinema Auditorium Upmixer (1.0 / 2.0 -> active center dialogue lock +
 *    90-deg quadrature 14ms/22ms Haas surround beds + 80Hz LFE shelf + C1-continuous -1.0 dBTP limiter).
 */
class CinemaSpatialSurroundProcessor(
    private val sampleRateHz: Int = 48_000,
) {
    init {
        require(sampleRateHz > 0) { "sampleRateHz must be > 0" }
    }

    private val sideDelaySamplesL = ((sampleRateHz * 14) / 1000).coerceAtLeast(1)
    private val sideDelaySamplesR = ((sampleRateHz * 17) / 1000).coerceAtLeast(1)
    private val rearDelaySamplesL = ((sampleRateHz * 22) / 1000).coerceAtLeast(1)
    private val rearDelaySamplesR = ((sampleRateHz * 26) / 1000).coerceAtLeast(1)
    private val sideRingL = FloatArray(sideDelaySamplesL)
    private val sideRingR = FloatArray(sideDelaySamplesR)
    private val rearRingL = FloatArray(rearDelaySamplesL)
    private val rearRingR = FloatArray(rearDelaySamplesR)
    private var sideIdxL = 0
    private var sideIdxR = 0
    private var rearIdxL = 0
    private var rearIdxR = 0
    private var lfeLowpassState = 0.0f
    private var rearWallLpL = 0.0f
    private var rearWallLpR = 0.0f
    private var allpassStateX = 0.0f
    private var allpassStateY = 0.0f

    // Sample-rate-derived 1-pole filter coefficients (80 Hz LFE shelf & 6.5 kHz theater wall absorption LPF)
    private val lfeAlpha = (2.0f * 3.1415927f * 80.0f) / (sampleRateHz.toFloat() + 2.0f * 3.1415927f * 80.0f)
    private val wallAlpha = (2.0f * 3.1415927f * 6_500.0f) / (sampleRateHz.toFloat() + 2.0f * 3.1415927f * 6_500.0f)

    // -1.0 dBTP ceiling in linear float amplitude (~0.89125) with C1-continuous soft knee starting at 0.80
    private val linearCeiling = 0.8912509f
    private val kneeThreshold = 0.80f

    data class BinauralStereoFrame(val left: Float, val right: Float, val trueSurround: Boolean)

    fun reset() {
        sideRingL.fill(0.0f)
        sideRingR.fill(0.0f)
        rearRingL.fill(0.0f)
        rearRingR.fill(0.0f)
        sideIdxL = 0
        sideIdxR = 0
        rearIdxL = 0
        rearIdxR = 0
        lfeLowpassState = 0.0f
        rearWallLpL = 0.0f
        rearWallLpR = 0.0f
        allpassStateX = 0.0f
        allpassStateY = 0.0f
    }

    fun processInterleavedFrame(
        channels: FloatArray,
        headYawRadians: Float = 0.0f,
    ): BinauralStereoFrame {
        require(channels.isNotEmpty()) { "channels cannot be empty" }
        val safeYaw = if (headYawRadians.isFinite()) headYawRadians else 0.0f
        return if (channels.size >= 6) {
            renderTrueMultichannelBed(channels, safeYaw, trueSurround = true)
        } else {
            val l = sanitizeSample(channels[0])
            val r = if (channels.size >= 2) sanitizeSample(channels[1]) else l
            val upmixed71 = upmixStereoToCinema71(l, r)
            renderTrueMultichannelBed(upmixed71, safeYaw, trueSurround = false)
        }
    }

    fun upmixStereoToCinema71(leftRaw: Float, rightRaw: Float): FloatArray {
        val left = sanitizeSample(leftRaw)
        val right = sanitizeSample(rightRaw)
        val mid = 0.5f * (left + right)
        val side = 0.5f * (left - right)
        val energyTotal = left * left + right * right + 1e-8f
        val corrRatio = ((2.0f * mid * mid) / energyTotal).coerceIn(0.0f, 1.0f)

        // Active Center Dialogue Lock: energy-normalized matrix keeps correlated mono <= 0.85 peak (unity headroom).
        val center = mid * (0.42f + 0.20f * corrRatio)
        val frontResidual = 0.68f - 0.34f * corrRatio
        val fl = left * frontResidual
        val fr = right * frontResidual

        // 1st-order all-pass quadrature phase shift prevents comb cancellation on mono collapse.
        val apCoeff = 0.618034f
        val quadSide = apCoeff * side + allpassStateX - apCoeff * allpassStateY
        allpassStateX = side
        allpassStateY = quadSide

        // Asymmetric Haas side (14ms/17ms) & rear (22ms/26ms) delays with opposite-side (-side) stereo decorrelation.
        val delayedSideL = sideRingL[sideIdxL]
        sideRingL[sideIdxL] = quadSide * (1.0f - 0.35f * corrRatio)
        sideIdxL = (sideIdxL + 1) % sideDelaySamplesL

        val delayedSideR = sideRingR[sideIdxR]
        sideRingR[sideIdxR] = -side * (1.0f - 0.35f * corrRatio)
        sideIdxR = (sideIdxR + 1) % sideDelaySamplesR

        val delayedRearL = rearRingL[rearIdxL]
        rearRingL[rearIdxL] = quadSide * (1.0f - 0.45f * corrRatio)
        rearIdxL = (rearIdxL + 1) % rearDelaySamplesL

        val delayedRearR = rearRingR[rearIdxR]
        rearRingR[rearIdxR] = -side * (1.0f - 0.45f * corrRatio)
        rearIdxR = (rearIdxR + 1) % rearDelaySamplesR

        rearWallLpL += wallAlpha * (delayedRearL - rearWallLpL)
        rearWallLpR += wallAlpha * (delayedRearR - rearWallLpR)

        // 80 Hz sub-bass LFE extraction (unity-safe shelf gain).
        lfeLowpassState += lfeAlpha * (mid - lfeLowpassState)
        val lfe = lfeLowpassState * 0.25f

        // Standard 7.1 order: FL, FR, FC, LFE, SL, SR, SBL, SBR
        return floatArrayOf(
            fl,
            fr,
            center,
            lfe,
            delayedSideL * 0.62f,
            delayedSideR * 0.58f,
            rearWallLpL * 0.48f,
            rearWallLpR * 0.48f,
        )
    }

    private fun renderTrueMultichannelBed(
        bed: FloatArray,
        headYawRadians: Float,
        trueSurround: Boolean,
    ): BinauralStereoFrame {
        // Virtual cinema speaker azimuths (radians): FL=-30d, FR=+30d, FC=0d, SL=-100d, SR=+100d, SBL=-140d, SBR=+140d
        val azimuths = floatArrayOf(-0.5236f, 0.5236f, 0.0f, 0.0f, -1.7453f, 1.7453f, -2.4435f, 2.4435f)
        var outL = 0.0f
        var outR = 0.0f
        val count = min(bed.size, 8)
        for (ch in 0 until count) {
            val sample = sanitizeSample(bed[ch])
            if (ch == 3) {
                // Omnidirectional LFE sub-bass shelf shared equally across ears
                outL += sample * 0.50f
                outR += sample * 0.50f
            } else {
                val relAz = azimuths[ch] - headYawRadians
                val pan = sin(relAz)
                val frontFocus = 0.85f + 0.15f * cos(relAz)
                val gainL = sqrt(max(0.0f, 0.5f * (1.0f - 0.72f * pan))) * frontFocus
                val gainR = sqrt(max(0.0f, 0.5f * (1.0f + 0.72f * pan))) * frontFocus
                outL += sample * gainL
                outR += sample * gainR
            }
        }
        return BinauralStereoFrame(
            left = softTruePeakLimit(outL),
            right = softTruePeakLimit(outR),
            trueSurround = trueSurround,
        )
    }

    /**
     * C1-continuous, strictly monotonic rational soft-knee peak limiter clamped to <= -1.0 dBTP.
     * Matches linear identity up to kneeThreshold and asymptotically approaches linearCeiling
     * without any step discontinuity.
     */
    internal fun softTruePeakLimit(x: Float): Float {
        if (!x.isFinite()) return 0.0f
        val ax = abs(x)
        if (ax <= kneeThreshold) return x
        val headroom = linearCeiling - kneeThreshold
        val excess = ax - kneeThreshold
        val shaped = kneeThreshold + (excess * headroom) / (excess + headroom)
        val clamped = min(linearCeiling, shaped)
        return if (x >= 0.0f) clamped else -clamped
    }

    private fun sanitizeSample(v: Float): Float = if (v.isFinite()) v else 0.0f
}
