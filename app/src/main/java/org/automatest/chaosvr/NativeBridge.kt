// SPDX-License-Identifier: MIT
package org.automatest.chaosvr

import org.automatest.chaosvr.optics.KidIpdController
import org.automatest.chaosvr.vr.DisplayCadenceNegotiator

object NativeBridge {
    private val fallbackBudgets = mapOf(
        "voxel-bastion" to 400_000,
        "01-caliber-obsidian-cinema" to 120_000,
        "02-starlight-observatory" to 180_000,
        "03-coral-reef-sanctuary" to 250_000,
        "04-emerald-treehouse-canopy" to 260_000,
        "05-alpine-aurora-cabin" to 200_000,
        "06-dino-valley-overlook" to 300_000,
        "07-orbital-station-cupola" to 220_000,
        "08-clockwork-toy-workshop" to 280_000,
        "09-zen-lantern-courtyard" to 160_000,
    )

    private val loaded: Boolean = try {
        System.loadLibrary("chaosvr")
        true
    } catch (_: UnsatisfiedLinkError) {
        false
    }

    fun isLoaded(): Boolean = loaded

    fun engineVersion(): String = if (loaded) nativeGetVersion() else "host-unloaded"

    fun clampKidIpdMm(requestedMm: Float): Float =
        if (loaded) nativeClampKidIpdMm(requestedMm) else KidIpdController.clampAndSnapMm(requestedMm)

    fun negotiateRefreshHz(rates: IntArray): Int =
        if (loaded) nativeNegotiateRefreshHz(rates) else DisplayCadenceNegotiator.negotiateRefreshRateHz(rates)

    fun worldTriangleBudget(slug: String): Int =
        if (loaded) nativeWorldTriangleBudget(slug) else (fallbackBudgets[slug] ?: 120_000)

    /**
     * Head-tracked HRTF surround downmix routed unconditionally through the <= 82.0 dBA
     * AcousticSafetyLimiter sink. Falls back cleanly on host JVM unit tests.
     */
    fun mixHrtfSurround(
        channelCount: Int,
        interleavedPcm: FloatArray,
        sampleRateHz: Int,
        qx: Float,
        qy: Float,
        qz: Float,
        qw: Float,
        roomPreset: Int,
    ): FloatArray {
        if (loaded && channelCount in setOf(1, 2, 6, 8) && interleavedPcm.size >= channelCount) {
            return nativeMixHrtfSurround(channelCount, interleavedPcm, sampleRateHz, qx, qy, qz, qw, roomPreset)
        }
        return mixHrtfFallback(channelCount, interleavedPcm, qx, qy, qz, qw, roomPreset)
    }

    internal fun mixHrtfFallback(
        channelCount: Int,
        interleavedPcm: FloatArray,
        qx: Float,
        qy: Float,
        qz: Float,
        qw: Float,
        roomPreset: Int,
    ): FloatArray {
        if (channelCount <= 0 || interleavedPcm.size < channelCount) return FloatArray(0)
        val frames = interleavedPcm.size / channelCount
        val anglesDeg = when (channelCount) {
            1 -> floatArrayOf(0f)
            2 -> floatArrayOf(-30f, 30f)
            6 -> floatArrayOf(-30f, 30f, 0f, 0f, -110f, 110f)
            8 -> floatArrayOf(-30f, 30f, 0f, 0f, -95f, 95f, -140f, 140f)
            else -> FloatArray(channelCount) { if (it % 2 == 0) -30f else 30f }
        }
        val lfeIdx = if (channelCount == 6 || channelCount == 8) 3 else -1
        val siny = 2.0f * (qw * qy - qz * qx)
        val cosy = 1.0f - 2.0f * (qy * qy + qx * qx)
        val yaw = kotlin.math.atan2(siny.toDouble(), cosy.toDouble()).toFloat()
        val refl = when (roomPreset) {
            0 -> 0.02f
            2 -> 0.14f
            else -> 0.08f
        }
        val gainL = FloatArray(channelCount)
        val gainR = FloatArray(channelCount)
        for (c in 0 until channelCount) {
            if (c == lfeIdx) {
                gainL[c] = 0.35f
                gainR[c] = 0.35f
            } else {
                val az = (anglesDeg[c] * 0.0174532925f) - yaw
                val norm = (kotlin.math.sin(az.toDouble()).toFloat() + 1f) * 0.5f
                gainL[c] = kotlin.math.cos(norm * 1.5707963).toFloat()
                gainR[c] = kotlin.math.sin(norm * 1.5707963).toFloat()
            }
        }
        val out = FloatArray(frames * 2)
        var sumSq = 0.0
        for (i in 0 until frames) {
            var l = 0f
            var r = 0f
            val base = i * channelCount
            for (c in 0 until channelCount) {
                val s = interleavedPcm[base + c]
                l += s * gainL[c]
                r += s * gainR[c]
            }
            val ml = l + r * refl
            val mr = r + l * refl
            out[i * 2] = ml
            out[i * 2 + 1] = mr
            sumSq += (ml * ml + mr * mr).toDouble()
        }
        // Hard <= 82.0 dBA cap assuming 100 dB/mW sensitivity (-18 dB max RMS).
        val maxAllowed = 0.12589254
        val rms = kotlin.math.sqrt(sumSq / out.size.coerceAtLeast(1))
        val scale = if (rms > maxAllowed && rms > 1e-9) (maxAllowed / rms).toFloat() else 1f
        for (i in out.indices) {
            out[i] = (out[i] * scale).toDouble().coerceIn(-maxAllowed, maxAllowed).toFloat()
        }
        return out
    }

    fun resetHrtfSession() {
        if (loaded) {
            nativeResetHrtfSession()
        }
    }

    @JvmStatic
    private external fun nativeGetVersion(): String

    @JvmStatic
    private external fun nativeClampKidIpdMm(requestedMm: Float): Float

    @JvmStatic
    private external fun nativeNegotiateRefreshHz(rates: IntArray): Int

    @JvmStatic
    private external fun nativeWorldTriangleBudget(slug: String): Int

    @JvmStatic
    private external fun nativeMixHrtfSurround(
        channelCount: Int,
        interleavedPcm: FloatArray,
        sampleRateHz: Int,
        qx: Float,
        qy: Float,
        qz: Float,
        qw: Float,
        roomPreset: Int,
    ): FloatArray

    @JvmStatic
    private external fun nativeResetHrtfSession()
}
