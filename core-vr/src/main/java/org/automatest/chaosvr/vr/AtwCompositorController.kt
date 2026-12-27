// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.vr

object DisplayCadenceNegotiator {
    private val preferredHz = intArrayOf(120, 90, 60)

    fun negotiateRefreshRateHz(supportedHz: IntArray): Int {
        for (target in preferredHz) {
            if (supportedHz.any { it == target }) return target
        }
        return 60
    }
}

class AtwCompositorController(
    private val hasContextPriorityExt: Boolean,
    private val hasMutableRenderBuffer: Boolean,
    private val deviceFrontBufferAllowlisted: Boolean,
) {
    val activeBufferMode: String
        get() = if (hasMutableRenderBuffer && deviceFrontBufferAllowlisted && !widevineTierBActive) {
            "FRONT_BUFFER_MUTABLE"
        } else {
            "TRIPLE_BUFFERED"
        }

    val priorityMode: String
        get() = if (hasContextPriorityExt) "HIGH_MEDIUM_SPLIT" else "DEFAULT_FALLBACK"

    var widevineTierBActive: Boolean = false
        private set

    fun setWidevineTierB(active: Boolean) {
        widevineTierBActive = active
    }
}
