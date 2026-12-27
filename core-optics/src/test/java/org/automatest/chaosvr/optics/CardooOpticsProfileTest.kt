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
        val (left, right) = KidIpdController.computeViewports(2400, 1080, 6)
        assertTrue(left.x + left.width <= 1194)
        assertTrue(right.x >= 1206)
        assertFalse(GameRotationImuPolicy.USE_MAGNETOMETER)
        assertEquals(8.0f, GameRotationImuPolicy.clampLeadMs(2.0f), 1e-4f)
        assertEquals(14.0f, GameRotationImuPolicy.clampLeadMs(30.0f), 1e-4f)
        assertEquals(5000L, GameRotationImuPolicy.negotiatePeriodUs(2000L))
    }
}
