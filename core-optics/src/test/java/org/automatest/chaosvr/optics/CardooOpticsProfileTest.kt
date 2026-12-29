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
    }

    @Test
    fun enforcesSeptumGuardAndNoMagnetometer() {
        val profile = CardooOpticsProfile()
        assertEquals("cardoo-vr-max-40mm", profile.id)
        assertEquals(40.0f, profile.lensDiameterMm, 1e-4f)
        assertEquals(42.0f, profile.screenToLensMm, 1e-4f)
        assertEquals(0.22f, profile.k1, 1e-4f)
        assertEquals(0.10f, profile.k2, 1e-4f)
        assertEquals(0.992f, profile.chromaR, 1e-4f)
        assertEquals(1.000f, profile.chromaG, 1e-4f)
        assertEquals(1.011f, profile.chromaB, 1e-4f)

        val (left, right) = KidIpdController.computeViewports(2400, 1080, 6)
        assertTrue(left.x + left.width <= 1194)
        assertTrue(right.x >= 1206)
        assertFalse(GameRotationImuPolicy.USE_MAGNETOMETER)
        assertEquals(8.0f, GameRotationImuPolicy.clampLeadMs(2.0f), 1e-4f)
        assertEquals(14.0f, GameRotationImuPolicy.clampLeadMs(30.0f), 1e-4f)
        assertEquals(5000L, GameRotationImuPolicy.negotiatePeriodUs(2000L))
        assertTrue(GameRotationImuPolicy.isSameOrientation(10.0f, 10.3f))
        assertFalse(GameRotationImuPolicy.isSameOrientation(10.0f, 12.0f))
    }
}
