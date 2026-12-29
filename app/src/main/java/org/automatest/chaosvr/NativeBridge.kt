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

    val SUPPORTED_HRTF_CHANNELS: Set<Int> = setOf(1, 2, 6, 8)
    const val MAX_SAFE_PEAK_82DBA: Double = 0.12589254

    /**
     * Head-tracked HRTF surround downmix routed unconditionally through the <= 82.0 dBA
     * AcousticSafetyLimiter sink. Fails closed on unsupported channel layouts and falls back
     * cleanly on host JVM unit tests.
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
        if (channelCount !in SUPPORTED_HRTF_CHANNELS || interleavedPcm.size < channelCount) {
            return FloatArray(0)
        }
        if (loaded) {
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
        if (channelCount !in SUPPORTED_HRTF_CHANNELS || interleavedPcm.size < channelCount) return FloatArray(0)
        val frames = interleavedPcm.size / channelCount
        val anglesDeg = when (channelCount) {
            1 -> floatArrayOf(0f)
            2 -> floatArrayOf(-30f, 30f)
            6 -> floatArrayOf(-30f, 30f, 0f, 0f, -110f, 110f)
            else -> floatArrayOf(-30f, 30f, 0f, 0f, -95f, 95f, -140f, 140f)
        }
        val lfeIdx = if (channelCount == 6 || channelCount == 8) 3 else -1
        val quatOk = qx.isFinite() && qy.isFinite() && qz.isFinite() && qw.isFinite()
        val sqx = if (quatOk) qx else 0f
        val sqy = if (quatOk) qy else 0f
        val sqz = if (quatOk) qz else 0f
        val sqw = if (quatOk) qw else 1f
        val siny = 2.0f * (sqw * sqy - sqz * sqx)
        val cosy = 1.0f - 2.0f * (sqy * sqy + sqx * sqx)
        val rawYaw = kotlin.math.atan2(siny.toDouble(), cosy.toDouble()).toFloat()
        val yaw = if (rawYaw.isFinite()) rawYaw else 0f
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
                val raw = interleavedPcm[base + c]
                val s = if (raw.isFinite()) raw else 0f
                l += s * gainL[c]
                r += s * gainR[c]
            }
            val ml = (l + r * refl).let { if (it.isFinite()) it else 0f }
            val mr = (r + l * refl).let { if (it.isFinite()) it else 0f }
            out[i * 2] = ml
            out[i * 2 + 1] = mr
            sumSq += (ml.toDouble() * ml.toDouble() + mr.toDouble() * mr.toDouble())
        }
        // Hard <= 82.0 dBA cap assuming 100 dB/mW sensitivity (-18 dB max RMS).
        val maxAllowed = MAX_SAFE_PEAK_82DBA
        val rms = if (sumSq.isFinite()) kotlin.math.sqrt(sumSq / out.size.coerceAtLeast(1)) else 1.0
        val scale = if (rms > maxAllowed && rms > 1e-9) (maxAllowed / rms).toFloat() else 1f
        for (i in out.indices) {
            val scaled = (out[i] * scale).toDouble()
            out[i] = if (scaled.isFinite()) scaled.coerceIn(-maxAllowed, maxAllowed).toFloat() else 0f
        }
        return out
    }

    fun resetHrtfSession() {
        if (loaded) {
            nativeResetHrtfSession()
        }
    }

    fun resetRemotePlayHrtfSession() {
        if (loaded) {
            nativeResetRemotePlayHrtfSession()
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

    fun mixRemotePlaySurround71(
        inputChannels: Int, interleavedPcm: FloatArray, sampleRateHz: Int,
        qx: Float, qy: Float, qz: Float, qw: Float, roomPreset: Int,
    ): FloatArray {
        if (inputChannels !in SUPPORTED_HRTF_CHANNELS || interleavedPcm.size < inputChannels) {
            return FloatArray(0)
        }
        if (loaded) {
            return nativeMixRemotePlaySurround71(inputChannels, interleavedPcm, sampleRateHz, qx, qy, qz, qw, roomPreset)
        }
        if (inputChannels == 2) {
            val frames = interleavedPcm.size / 2
            val up = FloatArray(frames * 8)
            for (i in 0 until frames) {
                val l = interleavedPcm[i * 2].let { if (it.isFinite()) it else 0f }
                val r = interleavedPcm[i * 2 + 1].let { if (it.isFinite()) it else 0f }
                val m = (l + r) * 0.70710677f; val s = (l - r) * 0.70710677f; val b = i * 8
                up[b] = (0.76f * l - 0.18f * m).coerceIn(-1f, 1f)
                up[b + 1] = (0.76f * r - 0.18f * m).coerceIn(-1f, 1f)
                up[b + 2] = (0.68f * m).coerceIn(-1f, 1f); up[b + 3] = (0.45f * m).coerceIn(-1f, 1f)
                up[b + 4] = (0.55f * s).coerceIn(-1f, 1f); up[b + 5] = (-0.55f * s).coerceIn(-1f, 1f)
                up[b + 6] = (0.38f * s).coerceIn(-1f, 1f); up[b + 7] = (-0.38f * s).coerceIn(-1f, 1f)
            }
            return mixHrtfFallback(8, up, qx, qy, qz, qw, roomPreset)
        }
        return mixHrtfFallback(inputChannels, interleavedPcm, qx, qy, qz, qw, roomPreset)
    }

    @JvmStatic
    private external fun nativeMixRemotePlaySurround71(
        inputChannels: Int, interleavedPcm: FloatArray, sampleRateHz: Int,
        qx: Float, qy: Float, qz: Float, qw: Float, roomPreset: Int,
    ): FloatArray

    @JvmStatic
    private external fun nativeResetHrtfSession()

    @JvmStatic
    private external fun nativeResetRemotePlayHrtfSession()
}
