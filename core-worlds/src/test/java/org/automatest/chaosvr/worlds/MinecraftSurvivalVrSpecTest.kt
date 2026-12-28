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
            MinecraftSurvivalVrCoordinator.mapCardooSingleButtonPulse(1400L, false, false),
        )
        assertEquals(
            SurvivalControlAction.PAUSE_AND_AUTOSAVE,
            MinecraftSurvivalVrCoordinator.mapCardooSingleButtonPulse(2000L, false, false),
        )
        assertEquals(
            SurvivalControlAction.CYCLE_HOTBAR_NEXT,
            MinecraftSurvivalVrCoordinator.mapCardooSingleButtonPulse(100L, true, false),
        )
        assertEquals(
            SurvivalControlAction.OPEN_CRAFTING_RADIAL,
            MinecraftSurvivalVrCoordinator.mapCardooSingleButtonPulse(120L, false, true),
        )
        assertEquals(
            SurvivalControlAction.ATTACK_OR_MINE,
            MinecraftSurvivalVrCoordinator.mapCardooSingleButtonPulse(320L, false, false),
        )
        assertEquals(
            SurvivalControlAction.USE_OR_PLACE,
            MinecraftSurvivalVrCoordinator.mapCardooSingleButtonPulse(120L, false, false),
        )
        val st = MinecraftByoaStatus(true, "cvrmc-byoa/v1", MinecraftByoaStatus.REQUIRED_CANONICAL_MOBS, false)
        assertTrue(st.packLoaded)
        assertEquals("cvrmc-byoa/v1", st.schemaVersion)
        assertEquals(16, st.verifiedMobCount)
        assertFalse(st.fallbackCc0Active)
        assertTrue(st.disclaimer.contains("NOT AN OFFICIAL MINECRAFT PRODUCT"))
        assertTrue(st.disclaimer.contains("MOJANG OR MICROSOFT"))
    }
}
