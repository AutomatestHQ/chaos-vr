// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CardooInputRouterTest {
    @Test
    fun routesKeysPerPillarForHandsFreeCardooControl() {
        assertEquals(
            CardooInputRouter.CardooCommand.ToggleDiegeticMenu,
            CardooInputRouter.routeKeyDown(ChaosPillar.CINEMA, CardooInputRouter.KEY_MEDIA_PLAY_PAUSE),
        )
        assertEquals(
            CardooInputRouter.CardooCommand.ToggleDiegeticMenu,
            CardooInputRouter.routeKeyDown(ChaosPillar.LOOK, CardooInputRouter.KEY_HEADSETHOOK),
        )
        assertEquals(
            CardooInputRouter.CardooCommand.CycleStereoMode,
            CardooInputRouter.routeKeyDown(ChaosPillar.CINEMA, CardooInputRouter.KEY_VOLUME_DOWN),
        )
        assertEquals(
            CardooInputRouter.CardooCommand.NextItem,
            CardooInputRouter.routeKeyDown(ChaosPillar.CINEMA, CardooInputRouter.KEY_VOLUME_UP),
        )
        assertEquals(
            CardooInputRouter.CardooCommand.PrevItemOrSurround,
            CardooInputRouter.routeKeyDown(ChaosPillar.EXPERIENCE, CardooInputRouter.KEY_MEDIA_PREVIOUS),
        )
        assertEquals(
            CardooInputRouter.CardooCommand.CycleHotbar,
            CardooInputRouter.routeKeyDown(ChaosPillar.LOOK, CardooInputRouter.KEY_VOLUME_UP),
        )
        assertEquals(
            CardooInputRouter.CardooCommand.BuildOrWalkPulse,
            CardooInputRouter.routeKeyDown(ChaosPillar.LOOK, CardooInputRouter.KEY_VOLUME_DOWN),
        )
        assertEquals(
            CardooInputRouter.CardooCommand.None,
            CardooInputRouter.routeKeyDown(ChaosPillar.CINEMA, 999),
        )
    }

    @Test
    fun detectsMediumHoldAndLabelsAllFiveDiegeticSlots() {
        assertFalse(CardooInputRouter.isMediumHoldDiegeticToggle(300L))
        assertTrue(CardooInputRouter.isMediumHoldDiegeticToggle(900L))
        assertFalse(CardooInputRouter.isMediumHoldDiegeticToggle(2500L))
        assertEquals("LOOK", CardooInputRouter.diegeticSlotLabel(0, false))
        assertEquals("EXPERIENCE", CardooInputRouter.diegeticSlotLabel(1, false))
        assertEquals("CINEMA", CardooInputRouter.diegeticSlotLabel(2, false))
        assertEquals("FULL 3D", CardooInputRouter.diegeticSlotLabel(3, false))
        assertEquals("HALL VIEW", CardooInputRouter.diegeticSlotLabel(3, true))
        assertEquals("EXIT VR", CardooInputRouter.diegeticSlotLabel(4, false))
    }
}
