// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.ui

import kotlin.math.min

/**
 * Pure JVM-testable layout & dismiss policy for KidHubOverlay (zero Android framework deps).
 * Enforces the 3-band landscape invariant: bottom overlay panels never overlap topChrome.
 */
object OverlayLayoutPolicy {
    const val CINEMA_SCROLL_MAX_VIEWPORT_FRACTION = 0.28f
    const val MIN_DISMISS_TOUCH_DP = 40
    const val PARENT_CLOSE_TOUCH_DP = 48

    fun computeCinemaScrollMaxHeightPx(
        viewportHeightPx: Int,
        topChromeHeightPx: Int,
        bottomFixedChromePx: Int,
        capFraction: Float = CINEMA_SCROLL_MAX_VIEWPORT_FRACTION,
    ): Int {
        if (viewportHeightPx <= 0 || !capFraction.isFinite() || capFraction <= 0f) return 0
        val fractionCap = (viewportHeightPx * capFraction).toInt().coerceAtLeast(0)
        val remaining = (viewportHeightPx - topChromeHeightPx.coerceAtLeast(0) - bottomFixedChromePx.coerceAtLeast(0))
            .coerceAtLeast(0)
        return min(fractionCap, remaining)
    }

    fun computePanelScrollMaxHeightPx(
        viewportHeightPx: Int,
        topChromeHeightPx: Int,
        bottomFixedChromePx: Int,
    ): Int {
        if (viewportHeightPx <= 0) return 0
        return (viewportHeightPx - topChromeHeightPx.coerceAtLeast(0) - bottomFixedChromePx.coerceAtLeast(0))
            .coerceAtLeast(0)
    }

    fun pruneDismissedKeys(dismissedKeys: Set<String>, activeKeys: Set<String>): Set<String> =
        if (activeKeys.isEmpty() || dismissedKeys.isEmpty()) emptySet() else dismissedKeys.intersect(activeKeys)

    fun isBannerDismissed(dismissedKeys: Set<String>, activeKeys: Set<String>): Boolean =
        activeKeys.isNotEmpty() && activeKeys.all { it in dismissedKeys }
}
