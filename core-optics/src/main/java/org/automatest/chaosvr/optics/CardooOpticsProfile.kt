// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.optics

import kotlin.math.abs
import kotlin.math.round

data class CardooOpticsProfile(
    val id: String = "cardoo-vr-max-40mm",
    val lensDiameterMm: Float = 40.0f,
    val screenToLensMm: Float = 42.0f,
    val k1: Float = 0.22f,
    val k2: Float = 0.10f,
    val chromaR: Float = 0.992f,
    val chromaG: Float = 1.000f,
    val chromaB: Float = 1.011f,
)

data class EyeViewport(val x: Int, val y: Int, val width: Int, val height: Int)

object KidIpdController {
    const val MIN_IPD_MM = 50.0f
    const val MAX_IPD_MM = 70.0f
    const val DEFAULT_KID_IPD_MM = 54.0f
    const val STEP_MM = 0.5f

    fun clampAndSnapMm(requestedMm: Float): Float {
        if (!requestedMm.isFinite()) return DEFAULT_KID_IPD_MM
        val clamped = requestedMm.coerceIn(MIN_IPD_MM, MAX_IPD_MM)
        val snapped = round(clamped / STEP_MM) * STEP_MM
        return snapped.coerceIn(MIN_IPD_MM, MAX_IPD_MM)
    }

    fun computeViewports(
        widthPx: Int,
        heightPx: Int,
        septumGuardPx: Int = 4,
    ): Pair<EyeViewport, EyeViewport> {
        val half = (widthPx / 2).coerceAtLeast(1)
        val guard = septumGuardPx.coerceIn(0, half / 4)
        val leftW = (half - guard).coerceAtLeast(1)
        val rightX = (half + guard).coerceAtMost(widthPx - 1)
        val rightW = (widthPx - rightX).coerceAtLeast(1)
        return EyeViewport(0, 0, leftW, heightPx) to EyeViewport(rightX, 0, rightW, heightPx)
    }
}

object GameRotationImuPolicy {
    const val TARGET_PERIOD_US = 5_000L
    const val MIN_LEAD_MS = 8.0f
    const val MAX_LEAD_MS = 14.0f
    const val USE_MAGNETOMETER = false

    fun clampLeadMs(leadMs: Float): Float = leadMs.coerceIn(MIN_LEAD_MS, MAX_LEAD_MS)

    fun negotiatePeriodUs(sensorMinDelayUs: Long): Long = maxOf(TARGET_PERIOD_US, sensorMinDelayUs)

    fun isSameOrientation(aDeg: Float, bDeg: Float, tolDeg: Float = 0.5f): Boolean =
        abs(aDeg - bDeg) < tolDeg
}
