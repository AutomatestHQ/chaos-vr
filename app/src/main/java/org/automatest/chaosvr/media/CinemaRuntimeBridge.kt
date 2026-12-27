// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.media

import org.automatest.chaosvr.safety.AcousticSafetyBus

/**
 * Pure runtime bridge uniting CinemaPlayerController, WidevineTierController,
 * ResonanceHrtfAudioProcessor, and AcousticSafetyBus (<= 82 dBA) for local offline playback
 * and future Media3 ExoPlayer surface binding. Zero network egress.
 */
data class CinemaPlaybackState(
    val activeSourceLabel: String?,
    val subtitleDistanceM: Float,
    val drmPolicy: WidevineSurfacePolicy,
    val audioBlocksRouted: Long,
    val lastSplDba: Double,
)

class CinemaRuntimeBridge(
    private val playerController: CinemaPlayerController,
    private val hrtfProcessor: ResonanceHrtfAudioProcessor,
    private val acousticBus: AcousticSafetyBus,
) {
    private var activeSource: String? = null
    private var lastPolicy: WidevineSurfacePolicy = WidevineTierController.evaluatePolicy(
        isDrmProtected = false,
        hasEglProtectedContentExt = false,
    )
    private var lastSplDba: Double = 0.0

    fun prepareLocalUri(uriLabel: String, isDrmProtected: Boolean, hasEglProtectedExt: Boolean): WidevineSurfacePolicy {
        require(uriLabel.isNotBlank()) { "media source label must not be blank" }
        activeSource = uriLabel.trim()
        lastPolicy = WidevineTierController.evaluatePolicy(isDrmProtected, hasEglProtectedExt)
        return lastPolicy
    }

    fun setSubtitleDistanceM(distanceM: Float) {
        playerController.setSubtitleDistanceM(distanceM)
    }

    fun processCinemaAudioFrame(interleavedStereo: FloatArray, sampleRateHz: Int): FloatArray {
        val safe = hrtfProcessor.processBlock(interleavedStereo, sampleRateHz)
        lastSplDba = acousticBus.estimateSplDba(safe)
        return safe
    }

    fun snapshot(): CinemaPlaybackState = CinemaPlaybackState(
        activeSourceLabel = activeSource,
        subtitleDistanceM = playerController.subtitleDistanceM,
        drmPolicy = lastPolicy,
        audioBlocksRouted = hrtfProcessor.sinkDispatches,
        lastSplDba = lastSplDba,
    )
}
