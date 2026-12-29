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
}
