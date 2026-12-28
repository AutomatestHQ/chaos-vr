// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.ui

/**
 * Pure policy deciding when the screen should remain awake inside VR glasses or during active work.
 * Caller must always clear FLAG_KEEP_SCREEN_ON / keepScreenOn in onPause().
 */
object KeepScreenOnPolicy {
    private const val MAX_NEAR_DISTANCE_CM = 5.0f

    fun shouldKeepScreenOn(
        isResumed: Boolean,
        isVrMode: Boolean,
        isPlayingVideo: Boolean,
        activeDownloadCount: Int,
        headsetProximityNear: Boolean,
    ): Boolean = isResumed && (
        isVrMode ||
            isPlayingVideo ||
            activeDownloadCount > 0 ||
            headsetProximityNear
        )

    fun isProximityNear(distanceCm: Float, maxRangeCm: Float): Boolean {
        if (distanceCm.isNaN() || maxRangeCm.isNaN() || maxRangeCm <= 0f) return false
        val threshold = minOf(maxRangeCm, MAX_NEAR_DISTANCE_CM)
        return distanceCm >= 0f && distanceCm < threshold
    }
}
