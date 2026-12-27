// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.media

/**
 * Single mandatory audio output sink implemented by ADR-007's 82 dBA acoustic safety bus.
 * Neither Resonance HRTF nor world SFX may bypass this interface.
 */
interface MandatoryAcousticSink {
    fun submitStereoPcm(interleavedStereo: FloatArray, sampleRateHz: Int): FloatArray
}

enum class CinemaDrmTier { TIER_A_UNPROTECTED, TIER_B_WIDEVINE_PROTECTED }

data class WidevineSurfacePolicy(
    val tier: CinemaDrmTier,
    val useProtectedEglContext: Boolean,
    val useProtectedAhbUsage: Boolean,
    val setSurfaceSecure: Boolean,
    val setFlagSecure: Boolean,
    val allowLiveDepthIngest: Boolean,
    val allowOpticalFlow: Boolean,
    val allowCpuGpuReadback: Boolean,
    val showHonestFallbackCard: Boolean,
    val fallbackMessage: String?,
)

object WidevineTierController {
    /**
     * Strictly compliant fail-closed Widevine policy: zero L1-to-L3 downgrades, zero bypasses.
     */
    fun evaluatePolicy(
        isDrmProtected: Boolean,
        hasEglProtectedContentExt: Boolean,
    ): WidevineSurfacePolicy {
        if (!isDrmProtected) {
            return WidevineSurfacePolicy(
                tier = CinemaDrmTier.TIER_A_UNPROTECTED,
                useProtectedEglContext = false,
                useProtectedAhbUsage = false,
                setSurfaceSecure = false,
                setFlagSecure = false,
                allowLiveDepthIngest = true,
                allowOpticalFlow = true,
                allowCpuGpuReadback = false,
                showHonestFallbackCard = false,
                fallbackMessage = null,
            )
        }
        if (!hasEglProtectedContentExt) {
            return WidevineSurfacePolicy(
                tier = CinemaDrmTier.TIER_B_WIDEVINE_PROTECTED,
                useProtectedEglContext = false,
                useProtectedAhbUsage = false,
                setSurfaceSecure = true,
                setFlagSecure = true,
                allowLiveDepthIngest = false,
                allowOpticalFlow = false,
                allowCpuGpuReadback = false,
                showHonestFallbackCard = true,
                fallbackMessage = "Protected playback requires EGL_EXT_protected_content on this GPU. Standard flat protected mode is offered instead.",
            )
        }
        return WidevineSurfacePolicy(
            tier = CinemaDrmTier.TIER_B_WIDEVINE_PROTECTED,
            useProtectedEglContext = true,
            useProtectedAhbUsage = true,
            setSurfaceSecure = true,
            setFlagSecure = true,
            allowLiveDepthIngest = false,
            allowOpticalFlow = false,
            allowCpuGpuReadback = false,
            showHonestFallbackCard = false,
            fallbackMessage = null,
        )
    }
}

class ResonanceHrtfAudioProcessor(
    private val mandatorySink: MandatoryAcousticSink,
) {
    var roomPreset: String = "warm"
    var sinkDispatches: Long = 0L
        private set

    fun processBlock(interleavedStereo: FloatArray, sampleRateHz: Int): FloatArray {
        sinkDispatches += 1L
        return mandatorySink.submitStereoPcm(interleavedStereo, sampleRateHz)
    }
}

class CinemaPlayerController {
    companion object {
        const val MIN_SUBTITLE_DISTANCE_M = 2.5f
    }

    var subtitleDistanceM: Float = 3.0f
        private set

    fun setSubtitleDistanceM(distanceM: Float) {
        subtitleDistanceM = maxOf(MIN_SUBTITLE_DISTANCE_M, distanceM)
    }
}
