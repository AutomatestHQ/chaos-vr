// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.vr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdpfThermalGovernorTest {
    @Test
    fun enforcesDwellHysteresisAndAtwLock() {
        val gov = AdpfThermalGovernor()
        assertEquals(ThermalTierLevel.NOMINAL, gov.update(35.0f, 0L).tier)
        assertEquals(ThermalTierLevel.NOMINAL, gov.update(40.0f, 4_000L).tier)
        assertEquals(ThermalTierLevel.LIGHT, gov.update(40.0f, 11_000L).tier)
        assertEquals(ThermalTierLevel.LIGHT, gov.update(38.5f, 25_000L).tier)
        assertEquals(ThermalTierLevel.NOMINAL, gov.update(38.0f, 26_000L).tier)

        val severe = gov.update(43.5f, 40_000L)
        assertEquals(ThermalTierLevel.SEVERE, severe.tier)
        assertTrue(severe.atwLockPreserved)
        assertTrue(severe.depthPaused2dSafe)
        assertFalse(severe.opticalFlowEnabled)
        assertTrue(severe.alertDadCopilot)
    }
}
