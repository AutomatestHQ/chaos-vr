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

    @Test
    fun debouncesKeysSuppressesRepeatsAndDetectsHeadsetHookDoubleClick() {
        val d = CardooInputRouter.CardooKeyDebouncer(minKeyIntervalMs = 180L, doubleClickWindowMs = 450L)

        // Repeat events always suppressed.
        assertEquals(
            CardooInputRouter.CardooCommand.None,
            d.routeKeyDown(ChaosPillar.CINEMA, CardooInputRouter.KEY_VOLUME_UP, repeatCount = 1, nowMs = 1000L),
        )

        // Standard debounce interval (180ms).
        assertEquals(
            CardooInputRouter.CardooCommand.NextItem,
            d.routeKeyDown(ChaosPillar.CINEMA, CardooInputRouter.KEY_VOLUME_UP, repeatCount = 0, nowMs = 1000L),
        )
        assertEquals(
            CardooInputRouter.CardooCommand.None,
            d.routeKeyDown(ChaosPillar.CINEMA, CardooInputRouter.KEY_VOLUME_UP, repeatCount = 0, nowMs = 1120L),
        )
        assertEquals(
            CardooInputRouter.CardooCommand.CycleStereoMode,
            d.routeKeyDown(ChaosPillar.CINEMA, CardooInputRouter.KEY_VOLUME_DOWN, repeatCount = 0, nowMs = 1200L),
        )

        // HEADSETHOOK single click opens menu; contact bounce (<35ms) ignored; rapid 2nd click toggles FULL 3D/HALL.
        d.reset()
        assertEquals(
            CardooInputRouter.CardooCommand.ToggleDiegeticMenu,
            d.routeKeyDown(ChaosPillar.CINEMA, CardooInputRouter.KEY_HEADSETHOOK, repeatCount = 0, nowMs = 2000L),
        )
        assertEquals(
            CardooInputRouter.CardooCommand.None,
            d.routeKeyDown(ChaosPillar.CINEMA, CardooInputRouter.KEY_HEADSETHOOK, repeatCount = 0, nowMs = 2020L),
        )
        assertEquals(
            CardooInputRouter.CardooCommand.ToggleCinemaViewMode,
            d.routeKeyDown(ChaosPillar.CINEMA, CardooInputRouter.KEY_HEADSETHOOK, repeatCount = 0, nowMs = 2160L),
        )

        // Expired double-click window starts fresh as ToggleDiegeticMenu.
        d.reset()
        assertEquals(
            CardooInputRouter.CardooCommand.ToggleDiegeticMenu,
            d.routeKeyDown(ChaosPillar.CINEMA, CardooInputRouter.KEY_HEADSETHOOK, repeatCount = 0, nowMs = 3000L),
        )
        assertEquals(
            CardooInputRouter.CardooCommand.ToggleDiegeticMenu,
            d.routeKeyDown(ChaosPillar.CINEMA, CardooInputRouter.KEY_HEADSETHOOK, repeatCount = 0, nowMs = 3600L),
        )
    }

    @Test
    fun feedbackCueAlphaFadesSmoothlyToZeroAt1400ms() {
        assertEquals(0f, CardooInputRouter.computeFeedbackCueAlpha(-10L), 1e-4f)
        assertEquals(0f, CardooInputRouter.computeFeedbackCueAlpha(0L), 1e-4f)
        assertTrue(CardooInputRouter.computeFeedbackCueAlpha(200L) > 0.8f)
        val mid = CardooInputRouter.computeFeedbackCueAlpha(700L)
        assertTrue("mid alpha=$mid should decay below peak", mid in 0.1f..0.6f)
        assertEquals(0f, CardooInputRouter.computeFeedbackCueAlpha(1400L), 1e-4f)
        assertEquals(0f, CardooInputRouter.computeFeedbackCueAlpha(2000L), 1e-4f)
    }
}
