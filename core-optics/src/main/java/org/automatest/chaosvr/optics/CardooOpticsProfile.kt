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

    fun computeViewportsForIpd(
        widthPx: Int,
        heightPx: Int,
        xdpi: Float,
        ipdMm: Float,
        septumGuardPx: Int = 6,
    ): Pair<EyeViewport, EyeViewport> {
        val snappedIpd = clampAndSnapMm(ipdMm)
        val safeDpi = if (xdpi.isFinite() && xdpi > 0f) xdpi else 400f
        val safeW = widthPx.coerceAtLeast(2)
        val safeH = heightPx.coerceAtLeast(1)
        val half = safeW / 2
        val guard = septumGuardPx.coerceIn(0, (half - 1).coerceAtLeast(0).coerceAtMost(half / 4))
        val availW = (half - guard).coerceAtLeast(1)
        val halfIpdPx = ((snappedIpd * 0.5f) / 25.4f * safeDpi).toInt().coerceAtLeast(1)
        val maxHalfSpan = (availW / 2).coerceAtLeast(1)
        val eyeHalfW = minOf(halfIpdPx, maxHalfSpan).coerceAtLeast(1)
        val maxCenter = (availW - eyeHalfW).coerceAtLeast(0)
        val minCenter = minOf(eyeHalfW, maxCenter)
        val leftCenter = (half - halfIpdPx).coerceIn(minCenter, maxCenter)
        val leftX = (leftCenter - eyeHalfW).coerceAtLeast(0)
        val leftW = (minOf(leftCenter + eyeHalfW, availW) - leftX).coerceAtLeast(1)
        val rightX = (half + guard).coerceAtLeast(safeW - leftX - leftW).coerceAtMost(safeW - 1)
        val rightW = minOf(leftW, safeW - rightX).coerceAtLeast(1)
        return EyeViewport(leftX, 0, leftW, safeH) to EyeViewport(rightX, 0, rightW, safeH)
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
