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

    @Test
    fun enforcesExactDwellBoundaryAndMultiTierStepUp() {
        val gov = AdpfThermalGovernor()
        val initial = gov.update(35.0f, 1_000L)
        assertEquals(ThermalTierLevel.NOMINAL, initial.tier)
        assertEquals(1.00f, initial.renderScale, 1e-4f)
        assertTrue(initial.opticalFlowEnabled)
        assertFalse(initial.depthPaused2dSafe)
        assertTrue(initial.atwLockPreserved)
        assertFalse(initial.alertDadCopilot)

        // 1 ms before MIN_DWELL_MS (10_000L): must remain NOMINAL even at SEVERE temp.
        assertEquals(ThermalTierLevel.NOMINAL, gov.update(44.0f, 10_999L).tier)

        // Exactly at MIN_DWELL_MS: escalates directly to MODERATE at exact TIER2_ENTER_C.
        val moderate = gov.update(AdpfThermalGovernor.TIER2_ENTER_C, 11_000L)
        assertEquals(ThermalTierLevel.MODERATE, moderate.tier)
        assertEquals(0.72f, moderate.renderScale, 1e-4f)
        assertFalse(moderate.opticalFlowEnabled)
        assertFalse(moderate.depthPaused2dSafe)
        assertTrue(moderate.atwLockPreserved)
        assertFalse(moderate.alertDadCopilot)

        // Exact dwell boundary from MODERATE -> SEVERE at TIER3_ENTER_C.
        assertEquals(ThermalTierLevel.MODERATE, gov.update(AdpfThermalGovernor.TIER3_ENTER_C, 20_999L).tier)
        val severe = gov.update(AdpfThermalGovernor.TIER3_ENTER_C, 21_000L)
        assertEquals(ThermalTierLevel.SEVERE, severe.tier)
        assertEquals(0.60f, severe.renderScale, 1e-4f)
    }

    @Test
    fun coolsDownOneTierPerDwellWindowAcrossFullStepDownChain() {
        val gov = AdpfThermalGovernor()
        // Initialize directly into SEVERE.
        assertEquals(ThermalTierLevel.SEVERE, gov.update(45.0f, 0L).tier)

        // Immediate drop to 20 C still respects dwell and steps down strictly one tier at a time.
        assertEquals(ThermalTierLevel.SEVERE, gov.update(20.0f, 9_999L).tier)

        val mod = gov.update(20.0f, 10_000L)
        assertEquals(ThermalTierLevel.MODERATE, mod.tier)
        assertEquals(0.72f, mod.renderScale, 1e-4f)
        assertFalse(mod.opticalFlowEnabled)
        assertFalse(mod.depthPaused2dSafe)
        assertTrue(mod.atwLockPreserved)
        assertFalse(mod.alertDadCopilot)

        // Dwell enforced again before MODERATE -> LIGHT.
        assertEquals(ThermalTierLevel.MODERATE, gov.update(20.0f, 19_999L).tier)
        val light = gov.update(20.0f, 20_000L)
        assertEquals(ThermalTierLevel.LIGHT, light.tier)
        assertEquals(0.85f, light.renderScale, 1e-4f)
        assertTrue(light.opticalFlowEnabled)
        assertFalse(light.depthPaused2dSafe)
        assertTrue(light.atwLockPreserved)
        assertFalse(light.alertDadCopilot)

        // Dwell enforced again before LIGHT -> NOMINAL.
        assertEquals(ThermalTierLevel.LIGHT, gov.update(20.0f, 29_999L).tier)
        val nominal = gov.update(20.0f, 30_000L)
        assertEquals(ThermalTierLevel.NOMINAL, nominal.tier)
        assertEquals(1.00f, nominal.renderScale, 1e-4f)
        assertTrue(nominal.opticalFlowEnabled)
        assertFalse(nominal.depthPaused2dSafe)
        assertTrue(nominal.atwLockPreserved)
        assertFalse(nominal.alertDadCopilot)

        // NaN sensor reading must stay safely in current tier without crashing or oscillating.
        assertEquals(ThermalTierLevel.NOMINAL, gov.update(Float.NaN, 50_000L).tier)
    }

    @Test
    fun enforcesExactHysteresisThresholdsAtEveryTierBoundary() {
        val gov = AdpfThermalGovernor()
        assertEquals(ThermalTierLevel.SEVERE, gov.update(43.0f, 0L).tier)

        // Exact SEVERE exit threshold (43.0 - 0.8 = 42.2) holds SEVERE; strictly below exits to MODERATE.
        val severeExit = AdpfThermalGovernor.TIER3_ENTER_C - AdpfThermalGovernor.HYSTERESIS_C
        assertEquals(ThermalTierLevel.SEVERE, gov.update(severeExit, 15_000L).tier)
        assertEquals(ThermalTierLevel.MODERATE, gov.update(severeExit - 0.01f, 15_000L).tier)

        // Exact MODERATE exit threshold (41.0 - 0.8 = 40.2) holds MODERATE; strictly below exits to LIGHT.
        val moderateExit = AdpfThermalGovernor.TIER2_ENTER_C - AdpfThermalGovernor.HYSTERESIS_C
        assertEquals(ThermalTierLevel.MODERATE, gov.update(moderateExit, 30_000L).tier)
        assertEquals(ThermalTierLevel.LIGHT, gov.update(moderateExit - 0.01f, 30_000L).tier)

        // Exact LIGHT exit threshold (39.0 - 0.8 = 38.2) holds LIGHT; strictly below exits to NOMINAL.
        val lightExit = AdpfThermalGovernor.TIER1_ENTER_C - AdpfThermalGovernor.HYSTERESIS_C
        assertEquals(ThermalTierLevel.LIGHT, gov.update(lightExit, 45_000L).tier)
        assertEquals(ThermalTierLevel.NOMINAL, gov.update(lightExit - 0.01f, 45_000L).tier)

        // Verify direct initializations at LIGHT and MODERATE plus LIGHT -> MODERATE -> SEVERE escalations.
        val lightGov = AdpfThermalGovernor()
        assertEquals(ThermalTierLevel.LIGHT, lightGov.update(AdpfThermalGovernor.TIER1_ENTER_C, 0L).tier)
        assertEquals(ThermalTierLevel.MODERATE, lightGov.update(AdpfThermalGovernor.TIER2_ENTER_C, 10_000L).tier)
        assertEquals(ThermalTierLevel.SEVERE, lightGov.update(AdpfThermalGovernor.TIER3_ENTER_C, 20_000L).tier)

        val modGov = AdpfThermalGovernor()
        assertEquals(ThermalTierLevel.MODERATE, modGov.update(AdpfThermalGovernor.TIER2_ENTER_C, 0L).tier)
    }

    @Test
    fun handlesNegativeAndBackwardTimestampsSafelyWithoutThrashing() {
        val gov = AdpfThermalGovernor()
        // Starting at a negative timestamp establishes lastTransitionMs = -50_000L.
        assertEquals(ThermalTierLevel.NOMINAL, gov.update(34.0f, -50_000L).tier)
        assertEquals(ThermalTierLevel.NOMINAL, gov.update(40.0f, -40_001L).tier)
        assertEquals(ThermalTierLevel.LIGHT, gov.update(40.0f, -40_000L).tier)

        // Crossing zero from -40_000L to -30_000L allows escalation to MODERATE.
        assertEquals(ThermalTierLevel.MODERATE, gov.update(41.5f, -5_000L).tier)
        assertEquals(ThermalTierLevel.MODERATE, gov.update(44.0f, 4_999L).tier)
        assertEquals(ThermalTierLevel.SEVERE, gov.update(44.0f, 5_000L).tier)

        // Backward/negative timestamp jump after transition must hold current tier safely.
        assertEquals(ThermalTierLevel.SEVERE, gov.update(20.0f, -10_000L).tier)
        assertEquals(ThermalTierLevel.SEVERE, gov.update(20.0f, 0L).tier)
        assertEquals(ThermalTierLevel.MODERATE, gov.update(20.0f, 15_000L).tier)
    }
}
