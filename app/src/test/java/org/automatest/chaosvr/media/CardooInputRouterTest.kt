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
    fun detectsMediumHoldAndDisjointRecenterHoldAndLabelsFiveSlots() {
        assertFalse(CardooInputRouter.isMediumHoldDiegeticToggle(300L))
        assertTrue(CardooInputRouter.isMediumHoldDiegeticToggle(900L))
        assertFalse(CardooInputRouter.isMediumHoldDiegeticToggle(1000L))
        assertFalse(CardooInputRouter.isMediumHoldDiegeticToggle(2500L))
        // Recenter window (1.0s-1.8s) is strictly disjoint from both menu toggle and 5s Parent-Lock
        assertFalse(CardooInputRouter.isHoldRecenter(999L))
        assertTrue(CardooInputRouter.isHoldRecenter(1000L))
        assertTrue(CardooInputRouter.isHoldRecenter(1400L))
        assertTrue(CardooInputRouter.isHoldRecenter(1800L))
        assertFalse(CardooInputRouter.isHoldRecenter(1801L))
        assertFalse(CardooInputRouter.isHoldRecenter(5000L))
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

    @Test
    fun routesHandsFreeSeekAndPlayPauseCommandsAndPeripheralCueShapes() {
        assertEquals(15_000L, CardooInputRouter.SEEK_STEP_MS)

        // CINEMA & EXPERIENCE seek/play-pause keys
        assertEquals(
            CardooInputRouter.CardooCommand.SeekForward,
            CardooInputRouter.routeKeyDown(ChaosPillar.CINEMA, CardooInputRouter.KEY_MEDIA_FAST_FORWARD),
        )
        assertEquals(
            CardooInputRouter.CardooCommand.SeekForward,
            CardooInputRouter.routeKeyDown(ChaosPillar.EXPERIENCE, CardooInputRouter.KEY_DPAD_RIGHT),
        )
        assertEquals(
            CardooInputRouter.CardooCommand.SeekBackward,
            CardooInputRouter.routeKeyDown(ChaosPillar.CINEMA, CardooInputRouter.KEY_MEDIA_REWIND),
        )
        assertEquals(
            CardooInputRouter.CardooCommand.SeekBackward,
            CardooInputRouter.routeKeyDown(ChaosPillar.EXPERIENCE, CardooInputRouter.KEY_DPAD_LEFT),
        )
        assertEquals(
            CardooInputRouter.CardooCommand.TogglePlayPause,
            CardooInputRouter.routeKeyDown(ChaosPillar.CINEMA, CardooInputRouter.KEY_MEDIA_PLAY),
        )
        assertEquals(
            CardooInputRouter.CardooCommand.TogglePlayPause,
            CardooInputRouter.routeKeyDown(ChaosPillar.CINEMA, CardooInputRouter.KEY_MEDIA_PAUSE),
        )
        assertEquals(
            CardooInputRouter.CardooCommand.TogglePlayPause,
            CardooInputRouter.routeKeyDown(ChaosPillar.EXPERIENCE, CardooInputRouter.KEY_SPACE),
        )
        // LOOK pillar ignores cinema seek/play keys
        assertEquals(
            CardooInputRouter.CardooCommand.None,
            CardooInputRouter.routeKeyDown(ChaosPillar.LOOK, CardooInputRouter.KEY_MEDIA_FAST_FORWARD),
        )
        assertEquals(
            CardooInputRouter.CardooCommand.None,
            CardooInputRouter.routeKeyDown(ChaosPillar.LOOK, CardooInputRouter.KEY_MEDIA_REWIND),
        )
        assertEquals(
            CardooInputRouter.CardooCommand.None,
            CardooInputRouter.routeKeyDown(ChaosPillar.LOOK, CardooInputRouter.KEY_MEDIA_PLAY),
        )

        // Long-press hands-free seek & play/pause fallback for 3-button headsets
        assertEquals(
            CardooInputRouter.CardooCommand.SeekForward,
            CardooInputRouter.routeKeyLongPress(ChaosPillar.CINEMA, CardooInputRouter.KEY_VOLUME_UP),
        )
        assertEquals(
            CardooInputRouter.CardooCommand.SeekBackward,
            CardooInputRouter.routeKeyLongPress(ChaosPillar.CINEMA, CardooInputRouter.KEY_VOLUME_DOWN),
        )
        assertEquals(
            CardooInputRouter.CardooCommand.TogglePlayPause,
            CardooInputRouter.routeKeyLongPress(ChaosPillar.EXPERIENCE, CardooInputRouter.KEY_MEDIA_PLAY_PAUSE),
        )
        assertEquals(
            CardooInputRouter.CardooCommand.None,
            CardooInputRouter.routeKeyLongPress(ChaosPillar.LOOK, CardooInputRouter.KEY_VOLUME_UP),
        )
        assertEquals(
            CardooInputRouter.CardooCommand.None,
            CardooInputRouter.routeKeyLongPress(ChaosPillar.CINEMA, 999),
        )

        // Peripheral cue shapes & labels cover all kinds
        assertEquals(CardooInputRouter.CUE_SHAPE_RIGHT_ARC, CardooInputRouter.feedbackCueShape(CardooInputRouter.FeedbackCueKind.SEEK_FORWARD))
        assertEquals(CardooInputRouter.CUE_SHAPE_LEFT_ARC, CardooInputRouter.feedbackCueShape(CardooInputRouter.FeedbackCueKind.SEEK_BACKWARD))
        assertEquals(CardooInputRouter.CUE_SHAPE_DUAL_BARS, CardooInputRouter.feedbackCueShape(CardooInputRouter.FeedbackCueKind.PLAY_PAUSE))
        assertEquals(CardooInputRouter.CUE_SHAPE_RING, CardooInputRouter.feedbackCueShape(CardooInputRouter.FeedbackCueKind.RESUME))
        assertEquals("+15s", CardooInputRouter.feedbackCueLabel(CardooInputRouter.FeedbackCueKind.SEEK_FORWARD))
        assertEquals("-15s", CardooInputRouter.feedbackCueLabel(CardooInputRouter.FeedbackCueKind.SEEK_BACKWARD))
        assertEquals("PLAY / PAUSE", CardooInputRouter.feedbackCueLabel(CardooInputRouter.FeedbackCueKind.PLAY_PAUSE))
        assertEquals("RESUMED", CardooInputRouter.feedbackCueLabel(CardooInputRouter.FeedbackCueKind.RESUME))
        for (kind in CardooInputRouter.FeedbackCueKind.values()) {
            assertTrue(CardooInputRouter.feedbackCueLabel(kind).isNotBlank())
        }
    }

    @Test
    fun gazeRecenterDwellTrackerTriggersOncePerDiveAndCancelsCleanlyOnExit() {
        val tracker = CardooInputRouter.GazeRecenterDwellTracker()

        // Opt-in OFF never activates.
        val off = tracker.update(enabled = false, pitchDeg = -80f, nowMs = 1000L)
        assertFalse(off.active)
        assertFalse(off.triggered)
        assertEquals(0f, off.progress, 1e-4f)

        // Start nadir dwell at -70 deg.
        val start = tracker.update(enabled = true, pitchDeg = -70f, nowMs = 1000L)
        assertTrue(start.active)
        assertFalse(start.triggered)
        assertEquals(0f, start.progress, 1e-4f)

        // Mid-dwell inside hysteresis band (-62 deg) keeps progressing.
        val mid = tracker.update(enabled = true, pitchDeg = -62f, nowMs = 2000L)
        assertTrue(mid.active)
        assertFalse(mid.triggered)
        assertEquals(0.5f, mid.progress, 1e-3f)

        // Exiting nadir above -58 deg cancels cleanly.
        val cancelled = tracker.update(enabled = true, pitchDeg = -50f, nowMs = 2500L)
        assertFalse(cancelled.active)
        assertFalse(cancelled.triggered)
        assertEquals(0f, cancelled.progress, 1e-4f)

        // Fresh dive completes at 2000ms and fires exactly once.
        tracker.update(enabled = true, pitchDeg = -75f, nowMs = 3000L)
        val backJump = tracker.update(enabled = true, pitchDeg = -75f, nowMs = 2900L)
        assertTrue(backJump.active)
        assertEquals(0f, backJump.progress, 1e-4f)

        val fire = tracker.update(enabled = true, pitchDeg = -75f, nowMs = 5000L)
        assertFalse(fire.active)
        assertTrue(fire.triggered)
        assertEquals(1f, fire.progress, 1e-4f)

        // Staying straight down does NOT re-trigger.
        val held = tracker.update(enabled = true, pitchDeg = -80f, nowMs = 8000L)
        assertFalse(held.active)
        assertFalse(held.triggered)

        // Looking up resets so a subsequent dive triggers again.
        tracker.update(enabled = true, pitchDeg = -10f, nowMs = 8500L)
        tracker.update(enabled = true, pitchDeg = -72f, nowMs = 9000L)
        val second = tracker.update(enabled = true, pitchDeg = -72f, nowMs = 11000L)
        assertTrue(second.triggered)

        // Non-finite pitch resets safely.
        val nan = tracker.update(enabled = true, pitchDeg = Float.NaN, nowMs = 12000L)
        assertFalse(nan.active)
        assertFalse(nan.triggered)
    }
}
