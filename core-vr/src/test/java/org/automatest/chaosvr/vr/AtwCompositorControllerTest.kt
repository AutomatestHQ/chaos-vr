// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.vr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AtwCompositorControllerTest {
    @Test
    fun negotiatesPreferredRefreshRate() {
        assertEquals(120, DisplayCadenceNegotiator.negotiateRefreshRateHz(intArrayOf(60, 90, 120)))
        assertEquals(90, DisplayCadenceNegotiator.negotiateRefreshRateHz(intArrayOf(60, 90)))
        assertEquals(60, DisplayCadenceNegotiator.negotiateRefreshRateHz(intArrayOf(48)))
    }

    @Test
    fun forcesTripleBufferUnderWidevineTierB() {
        val c = AtwCompositorController(
            hasContextPriorityExt = true,
            hasMutableRenderBuffer = true,
            deviceFrontBufferAllowlisted = true,
        )
        assertEquals("HIGH_MEDIUM_SPLIT", c.priorityMode)
        assertEquals("FRONT_BUFFER_MUTABLE", c.activeBufferMode)
        c.setWidevineTierB(true)
        assertTrue(c.widevineTierBActive)
        assertEquals("TRIPLE_BUFFERED", c.activeBufferMode)

        val fallback = AtwCompositorController(
            hasContextPriorityExt = false,
            hasMutableRenderBuffer = false,
            deviceFrontBufferAllowlisted = false,
        )
        assertEquals("DEFAULT_FALLBACK", fallback.priorityMode)
        assertEquals("TRIPLE_BUFFERED", fallback.activeBufferMode)
    }

    @Test
    fun adpfThermalStepDownStaysWithin120HzAtwBudget() {
        val gov = AdpfThermalGovernor()
        val steps = listOf(
            Triple(36.0f, 0L, 6.10),
            Triple(39.5f, 10_000L, 7.40),
            Triple(41.5f, 20_000L, 8.90),
            Triple(44.0f, 30_000L, 10.80),
        )
        var prevScale = 2.0f
        for ((tempC, tsMs, baselineGpuMs) in steps) {
            val decision = gov.update(tempC, tsMs)
            val snap = AtwFramePacingBudget.evaluate(decision, baselineGpuMs, atwWarpMs = 1.45)
            assertEquals(decision.tier, snap.tier)
            assertTrue(snap.atwLockPreserved)
            assertTrue("tier=${snap.tier} total=${snap.totalFrameMs}ms exceeded 120 Hz budget", snap.within120HzBudget)
            assertEquals(AtwFramePacingBudget.ATW_120HZ_BUDGET_MS, snap.budgetMs, 1e-6)
            assertTrue(snap.scaledSceneGpuMs > 0.0 && snap.atwWarpMs == 1.45)
            assertTrue(snap.renderScale < prevScale)
            prevScale = snap.renderScale
        }

        val nominal = AdpfThermalGovernor().update(35.0f, 0L)
        val overBudget = AtwFramePacingBudget.evaluate(nominal, baselineSceneGpuMs = 9.0, atwWarpMs = 1.5)
        assertFalse(overBudget.within120HzBudget)
        val invalidNan = AtwFramePacingBudget.evaluate(nominal, baselineSceneGpuMs = Double.NaN, atwWarpMs = 1.0)
        assertFalse(invalidNan.within120HzBudget)
        assertTrue(invalidNan.totalFrameMs.isNaN())
        val invalidNeg = AtwFramePacingBudget.evaluate(nominal, baselineSceneGpuMs = 4.0, atwWarpMs = -0.5)
        assertFalse(invalidNeg.within120HzBudget)
    }
}
