// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.worlds

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MinecraftSurvivalVrSpecTest {
    @Test
    fun tierSelectionPrefersRogVivecraftThenPs5ThenPortableByoa() {
        assertEquals(
            MinecraftVrExecutionTier.TIER1_ROG_VIVECRAFT_PCVR_STREAM,
            MinecraftSurvivalVrCoordinator.selectRecommendedTier(true, true),
        )
        assertEquals(
            MinecraftVrExecutionTier.TIER1B_PS5_BEDROCK_REMOTE_COOP,
            MinecraftSurvivalVrCoordinator.selectRecommendedTier(false, true),
        )
        assertEquals(
            MinecraftVrExecutionTier.TIER2_ON_DEVICE_BYOA_SURVIVAL,
            MinecraftSurvivalVrCoordinator.selectRecommendedTier(false, false),
        )
    }

    @Test
    fun cardooSingleButtonAndDisclaimerMatchSafetyRules() {
        assertEquals(
            SurvivalControlAction.RECENTER_YAW,
            MinecraftSurvivalVrCoordinator.mapCardooSingleButtonPulse(1000L, false, false),
        )
        assertEquals(
            SurvivalControlAction.RECENTER_YAW,
            MinecraftSurvivalVrCoordinator.mapCardooSingleButtonPulse(1800L, true, true),
        )
        assertEquals(
            SurvivalControlAction.PAUSE_AND_AUTOSAVE,
            MinecraftSurvivalVrCoordinator.mapCardooSingleButtonPulse(1801L, true, true),
        )
        assertEquals(
            SurvivalControlAction.CYCLE_HOTBAR_NEXT,
            MinecraftSurvivalVrCoordinator.mapCardooSingleButtonPulse(100L, true, true),
        )
        assertEquals(
            SurvivalControlAction.OPEN_CRAFTING_RADIAL,
            MinecraftSurvivalVrCoordinator.mapCardooSingleButtonPulse(999L, false, true),
        )
        assertEquals(
            SurvivalControlAction.ATTACK_OR_MINE,
            MinecraftSurvivalVrCoordinator.mapCardooSingleButtonPulse(320L, false, false),
        )
        assertEquals(
            SurvivalControlAction.USE_OR_PLACE,
            MinecraftSurvivalVrCoordinator.mapCardooSingleButtonPulse(319L, false, false),
        )
        val st = MinecraftByoaStatus(true, "cvrmc-byoa/v1", MinecraftByoaStatus.REQUIRED_CANONICAL_MOBS, false)
        assertTrue(st.packLoaded)
        assertEquals("cvrmc-byoa/v1", st.schemaVersion)
        assertEquals(16, st.verifiedMobCount)
        assertFalse(st.fallbackCc0Active)
        assertEquals(MinecraftByoaStatus.MOJANG_DISCLAIMER, st.disclaimer)
    }

    @Test
    fun invalidInputsAndStatusInvariantsFailClosed() {
        val negHold = org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            MinecraftSurvivalVrCoordinator.mapCardooSingleButtonPulse(-1L, false, false)
        }
        assertTrue(negHold.message!!.contains("non-negative"))

        val badCount = org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            MinecraftByoaStatus(true, "cvrmc-byoa/v1", 15, false)
        }
        assertTrue(badCount.message!!.contains("16"))

        val badDisclaimer = org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            MinecraftByoaStatus(false, "cvrmc-byoa/v1", 0, true, disclaimer = "wrong")
        }
        assertTrue(badDisclaimer.message!!.contains("MOJANG_DISCLAIMER"))

        val badFallback = org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            MinecraftByoaStatus(true, "cvrmc-byoa/v1", 16, true)
        }
        assertTrue(badFallback.message!!.contains("fallbackCc0Active"))

        val negMob = org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            MinecraftByoaStatus(false, "cvrmc-byoa/v1", -1, true)
        }
        assertTrue(negMob.message!!.contains("0..16"))

        val overMob = org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            MinecraftByoaStatus(false, "cvrmc-byoa/v1", 17, true)
        }
        assertTrue(overMob.message!!.contains("0..16"))

        val partialUnloaded = MinecraftByoaStatus(false, "cvrmc-byoa/v1", 16, true)
        assertEquals(16, partialUnloaded.verifiedMobCount)
    }
}
