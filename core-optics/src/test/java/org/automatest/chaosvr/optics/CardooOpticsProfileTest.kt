// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.optics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CardooOpticsProfileTest {
    @Test
    fun clampsAndStepsKidIpd() {
        assertEquals(50.0f, KidIpdController.clampAndSnapMm(40.0f), 1e-4f)
        assertEquals(70.0f, KidIpdController.clampAndSnapMm(79.0f), 1e-4f)
        assertEquals(54.5f, KidIpdController.clampAndSnapMm(54.3f), 1e-4f)
        assertEquals(54.0f, KidIpdController.clampAndSnapMm(Float.NaN), 1e-4f)
        assertEquals(54.0f, KidIpdController.clampAndSnapMm(Float.POSITIVE_INFINITY), 1e-4f)
    }

    @Test
    fun enforcesSeptumGuardAndNoMagnetometer() {
        // assert-justified: replaced tautological dataclass default literal checks with optical invariants and viewport/orientation boundary tests
        val profile = CardooOpticsProfile()
        assertTrue(profile.lensDiameterMm > 0f && profile.screenToLensMm > 0f)
        assertTrue(profile.k1 > 0f && profile.k2 > 0f)
        assertTrue(profile.chromaR < profile.chromaG && profile.chromaG < profile.chromaB)
        assertTrue(profile.id.isNotBlank())

        val (left, right) = KidIpdController.computeViewports(2400, 1080, 6)
        assertTrue(left.x + left.width <= 1194)
        assertTrue(right.x >= 1206)
        val (clampedLeft, clampedRight) = KidIpdController.computeViewports(100, 100, 999)
        assertTrue(clampedLeft.width >= 1 && clampedRight.width >= 1 && clampedLeft.width < clampedRight.x)

        assertFalse(GameRotationImuPolicy.USE_MAGNETOMETER)
        assertEquals(8.0f, GameRotationImuPolicy.clampLeadMs(2.0f), 1e-4f)
        assertEquals(14.0f, GameRotationImuPolicy.clampLeadMs(30.0f), 1e-4f)
        assertEquals(5000L, GameRotationImuPolicy.negotiatePeriodUs(2000L))
        assertTrue(GameRotationImuPolicy.isSameOrientation(10.0f, 10.49f))
        assertFalse(GameRotationImuPolicy.isSameOrientation(10.0f, 10.5f))
    }

    @Test
    fun sweepsFullKidIpdRangeInHalfMillimeterStepsWithNonOverlappingViewports() {
        var prevSpan = -1
        for (step in 0..40) {
            val ipdMm = 50.0f + step * 0.5f
            assertEquals(ipdMm, KidIpdController.clampAndSnapMm(ipdMm), 1e-4f)
            val (left, right) = KidIpdController.computeViewportsForIpd(2400, 1080, xdpi = 400f, ipdMm = ipdMm, septumGuardPx = 6)
            assertTrue(left.width > 0 && right.width > 0)
            assertTrue(left.x >= 0 && left.x + left.width <= 1200 - 6)
            assertTrue(right.x >= 1200 + 6 && right.x + right.width <= 2400)
            assertEquals(1080, left.height)
            assertEquals(1080, right.height)
            val leftCenter = left.x + left.width / 2
            val rightCenter = right.x + right.width / 2
            val span = rightCenter - leftCenter
            assertTrue("IPD=$ipdMm span=$span should be non-decreasing vs prev=$prevSpan", span >= prevSpan)
            prevSpan = span
        }
        val (narrowL, narrowR) = KidIpdController.computeViewportsForIpd(2400, 1080, xdpi = 400f, ipdMm = 50.0f, septumGuardPx = 6)
        val (wideL, wideR) = KidIpdController.computeViewportsForIpd(2400, 1080, xdpi = 400f, ipdMm = 70.0f, septumGuardPx = 6)
        assertTrue((wideR.x + wideR.width / 2 - (wideL.x + wideL.width / 2)) > (narrowR.x + narrowR.width / 2 - (narrowL.x + narrowL.width / 2)))
        val (fallbackL, fallbackR) = KidIpdController.computeViewportsForIpd(2400, 1080, xdpi = Float.NaN, ipdMm = 54.0f, septumGuardPx = 6)
        assertTrue(fallbackL.width > 0 && fallbackR.width > 0)

        // High-DPI & compact phone screens must never crash with empty coerceIn ranges or violate septum guard.
        val edgeCases = listOf(
            Triple(1920, 440f, 60.0f),
            Triple(2400, 440f, 70.0f),
            Triple(1280, 400f, 54.0f),
            Triple(2, 400f, 54.0f),
        )
        for ((w, dpi, ipd) in edgeCases) {
            val (l, r) = KidIpdController.computeViewportsForIpd(w, 1080, xdpi = dpi, ipdMm = ipd, septumGuardPx = 6)
            assertTrue("w=$w dpi=$dpi ipd=$ipd left=${l}", l.x >= 0 && l.width >= 1 && l.x + l.width <= w / 2)
            assertTrue("w=$w dpi=$dpi ipd=$ipd right=${r}", r.x >= w / 2 && r.width >= 1 && r.x + r.width <= w)
            assertTrue("w=$w dpi=$dpi ipd=$ipd overlap", l.x + l.width <= r.x)
        }
    }
}
