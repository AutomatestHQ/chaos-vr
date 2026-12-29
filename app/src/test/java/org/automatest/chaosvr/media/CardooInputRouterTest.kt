// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI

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
    fun debouncesKeysSuppressesRepeatsAndRoutesHeadsetHookWithoutDeadDoubleClick() {
        val d = CardooInputRouter.CardooKeyDebouncer(minKeyIntervalMs = 180L)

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

        // HEADSETHOOK opens Deck when closed, debounces contact bounce (<180ms), and selects gazed tile when open.
        d.reset()
        assertEquals(
            CardooInputRouter.CardooCommand.ToggleDiegeticMenu,
            d.routeKeyDown(ChaosPillar.CINEMA, CardooInputRouter.KEY_HEADSETHOOK, repeatCount = 0, nowMs = 2000L, deckOpen = false),
        )
        assertEquals(
            CardooInputRouter.CardooCommand.None,
            d.routeKeyDown(ChaosPillar.CINEMA, CardooInputRouter.KEY_HEADSETHOOK, repeatCount = 0, nowMs = 2020L, deckOpen = false),
        )
        assertEquals(
            CardooInputRouter.CardooCommand.None,
            d.routeKeyDown(ChaosPillar.CINEMA, CardooInputRouter.KEY_HEADSETHOOK, repeatCount = 0, nowMs = 2160L, deckOpen = true),
        )
        assertEquals(
            CardooInputRouter.CardooCommand.DeckSelectGazed,
            d.routeKeyDown(ChaosPillar.CINEMA, CardooInputRouter.KEY_HEADSETHOOK, repeatCount = 0, nowMs = 2190L, deckOpen = true),
        )

        // Second tap after deck closes always routes to ToggleDiegeticMenu (never unreachable ToggleCinemaViewMode).
        d.reset()
        assertEquals(
            CardooInputRouter.CardooCommand.ToggleDiegeticMenu,
            d.routeKeyDown(ChaosPillar.CINEMA, CardooInputRouter.KEY_HEADSETHOOK, repeatCount = 0, nowMs = 3000L, deckOpen = false),
        )
        assertEquals(
            CardooInputRouter.CardooCommand.ToggleDiegeticMenu,
            d.routeKeyDown(ChaosPillar.CINEMA, CardooInputRouter.KEY_HEADSETHOOK, repeatCount = 0, nowMs = 3250L, deckOpen = false),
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

    @Test
    fun nadirDeckOpenDwellUsesMinus62AndMinus55HysteresisAt1200ms() {
        val tracker = CardooInputRouter.GazeRecenterDwellTracker(
            enterPitchDeg = CardooInputRouter.DECK_NADIR_PITCH_DEG,
            exitPitchDeg = CardooInputRouter.DECK_NADIR_EXIT_PITCH_DEG,
            dwellMs = CardooInputRouter.DECK_NADIR_DWELL_MS,
        )
        assertEquals(-62f, CardooInputRouter.DECK_NADIR_PITCH_DEG, 1e-4f)
        assertEquals(-55f, CardooInputRouter.DECK_NADIR_EXIT_PITCH_DEG, 1e-4f)
        assertEquals(1_200L, CardooInputRouter.DECK_NADIR_DWELL_MS)

        // Above -62 does not start.
        assertFalse(tracker.update(true, -61.5f, 1000L).active)
        // Entering -62 starts dwell.
        val s0 = tracker.update(true, -62f, 1000L)
        assertTrue(s0.active)
        assertEquals(0f, s0.progress, 1e-4f)
        // Staying in hysteresis band (-56 > -62, <= -55) keeps dwell alive.
        val s1 = tracker.update(true, -56f, 1600L)
        assertTrue(s1.active)
        assertEquals(0.5f, s1.progress, 1e-3f)
        // Exiting above -55 cancels cleanly.
        assertFalse(tracker.update(true, -54.5f, 1800L).active)
        // Complete dive triggers once at 1200ms.
        tracker.update(true, -68f, 2000L)
        val fire = tracker.update(true, -68f, 3200L)
        assertTrue(fire.triggered)
        assertFalse(tracker.update(true, -70f, 5000L).triggered)
        // Backwards clock while dwelling resets dwellStart safely.
        tracker.update(true, -10f, 5100L)
        tracker.update(true, -70f, 6000L)
        val back = tracker.update(true, -70f, 5900L)
        assertTrue(back.active)
        assertEquals(0f, back.progress, 1e-4f)
    }

    @Test
    fun headShakeDismissDetectorTriggersOnlyOnFastWideReversalsWithinWindowAndRespectsCooldown() {
        val det = CardooInputRouter.HeadShakeDismissDetector()
        // Inactive while Deck is closed never fires even with wild shakes.
        assertFalse(det.update(false, 0f, 0L))
        assertFalse(det.update(false, 35f, 120L))
        assertFalse(det.update(false, -35f, 260L))
        assertFalse(det.update(false, 35f, 400L))
        assertFalse(det.update(false, -35f, 540L))

        // Valid 3-reversal rapid shake (>=18 deg, >=110 deg/s, <=900ms).
        assertFalse(det.update(true, 0f, 1000L))
        assertFalse(det.update(true, 25f, 1140L)) // 25 deg in 140ms (~178 dps)
        assertFalse(det.update(true, -25f, 1320L)) // reversal #1
        assertFalse(det.update(true, 25f, 1500L)) // reversal #2
        assertTrue(det.update(true, -25f, 1680L)) // reversal #3 -> DISMISS

        // Cooldown (800ms) blocks immediate re-trigger.
        assertFalse(det.update(true, 0f, 1750L))
        assertFalse(det.update(true, 25f, 1890L))
        assertFalse(det.update(true, -25f, 2030L))
        assertFalse(det.update(true, 25f, 2170L))
        assertFalse(det.update(true, -25f, 2310L))

        // Slow shake (< 110 deg/s) must NOT dismiss.
        det.reset()
        assertFalse(det.update(true, 0f, 5000L))
        assertFalse(det.update(true, 25f, 5350L)) // ~71 dps
        assertFalse(det.update(true, -25f, 5950L)) // ~83 dps
        assertFalse(det.update(true, 25f, 6550L))
        assertFalse(det.update(true, -25f, 7150L))

        // Small jitter shake (< 18 deg) must NOT dismiss.
        det.reset()
        assertFalse(det.update(true, 0f, 8000L))
        assertFalse(det.update(true, 10f, 8060L))
        assertFalse(det.update(true, -6f, 8130L))
        assertFalse(det.update(true, 8f, 8200L))
        assertFalse(det.update(true, -8f, 8270L))

        // Wrap-around across +/-180 deg works cleanly.
        det.reset()
        assertFalse(det.update(true, 175f, 9000L))
        assertFalse(det.update(true, -160f, 9140L)) // +25 deg wrapped
        assertFalse(det.update(true, 150f, 9320L)) // -50 deg wrapped -> rev 1
        assertFalse(det.update(true, -160f, 9500L)) // +50 deg wrapped -> rev 2
        assertTrue(det.update(true, 150f, 9680L)) // -50 deg wrapped -> rev 3

        // Duplicate timestamps, backwards clock, idle gap, and NaN do not trigger or crash.
        det.reset()
        assertFalse(det.update(true, 0f, 10000L))
        assertFalse(det.update(true, 30f, 10000L))
        assertFalse(det.update(true, 30f, 9999L))
        assertFalse(det.update(true, Float.NaN, 10100L))
        assertFalse(det.update(true, 0f, 12000L))
        assertFalse(det.update(true, 0.2f, 12050L))
        assertFalse(det.update(true, 22f, 12180L))
        assertFalse(det.update(true, 20f, 12220L)) // inside rebound deadband
        assertFalse(det.update(true, 26f, 12280L)) // continues sweep
    }

    @Test
    fun page1HitTestingCoversAll14TilesAndRaycastsCurvedDeckAtMultipleYaws() {
        assertEquals(CardooInputRouter.DECK_PAGE1_TILE_COUNT, CardooInputRouter.PAGE1_TILES.size)
        val seenIds = mutableSetOf<Int>()
        for (tile in CardooInputRouter.PAGE1_TILES) {
            seenIds += tile.id
            val cx = (tile.leftPx + tile.rightPx) * 0.5f / CardooInputRouter.DECK_TEX_WIDTH
            val cy = 1f - ((tile.topPx + tile.bottomPx) * 0.5f / CardooInputRouter.DECK_TEX_HEIGHT)
            assertEquals("tile ${tile.id} center hit failed", tile.id, CardooInputRouter.hitTestDeckUv(cx, cy, CardooInputRouter.DECK_PAGE_CONTROL))
            val uvRect = tile.toGlUvRect()
            assertTrue(uvRect[0] < uvRect[2] && uvRect[1] < uvRect[3])
            assertNotNull(CardooInputRouter.tileBoundsById(tile.id, CardooInputRouter.DECK_PAGE_CONTROL))
        }
        assertEquals(14, seenIds.size)

        // Header / outer bounds / gaps return -1.
        assertEquals(-1, CardooInputRouter.hitTestDeckUv(0.5f, 0.96f, CardooInputRouter.DECK_PAGE_CONTROL))
        assertEquals(-1, CardooInputRouter.hitTestDeckUv(-0.1f, 0.5f, CardooInputRouter.DECK_PAGE_CONTROL))
        assertEquals(-1, CardooInputRouter.hitTestDeckUv(Float.NaN, 0.5f, CardooInputRouter.DECK_PAGE_CONTROL))

        // Page 2 Library Browser exposes 4 sub-tabs + 8 item slots + 3 bottom nav = 15 tiles.
        assertEquals(CardooInputRouter.DECK_PAGE2_TILE_COUNT, CardooInputRouter.PAGE2_TILES.size)
        for (tile in CardooInputRouter.PAGE2_TILES) {
            val cx = (tile.leftPx + tile.rightPx) * 0.5f / CardooInputRouter.DECK_TEX_WIDTH
            val cy = 1f - ((tile.topPx + tile.bottomPx) * 0.5f / CardooInputRouter.DECK_TEX_HEIGHT)
            assertEquals(tile.id, CardooInputRouter.hitTestDeckUv(cx, cy, CardooInputRouter.DECK_PAGE_LIBRARY))
            assertNotNull(CardooInputRouter.tileBoundsById(tile.id, CardooInputRouter.DECK_PAGE_LIBRARY))
        }
        assertEquals(CardooInputRouter.PAGE2_TILES, CardooInputRouter.tilesForPage(CardooInputRouter.DECK_PAGE_LIBRARY))
        assertNull(CardooInputRouter.tileBoundsById(999, CardooInputRouter.DECK_PAGE_CONTROL))

        // Straight-ahead ray at yaw 0 hits (0.5, 0.5).
        val center = CardooInputRouter.raycastCurvedDeckUv(0f, 0f, 0f, 0f, 0f, -1f, 0f, 0f, 0f, 0f)
        assertNotNull(center)
        assertEquals(0.5f, center!!.first, 1e-3f)
        assertEquals(0.5f, center.second, 1e-3f)

        // Anchored at yaw +PI/2 (facing +X): ray toward +X hits center (0.5, 0.5).
        val east = CardooInputRouter.raycastCurvedDeckUv(1f, 2f, 3f, 1f, 0f, 0f, 1f, 2f, 3f, (PI * 0.5).toFloat())
        assertNotNull(east)
        assertEquals(0.5f, east!!.first, 1e-3f)
        assertEquals(0.5f, east.second, 1e-3f)

        // Off-center yaw parity: facing +X (yaw +PI/2), looking +17 deg to the right (+Z side) hits u=0.75.
        val rightAng = (17.0 * PI / 180.0).toFloat()
        val offUv = FloatArray(2)
        assertTrue(
            CardooInputRouter.raycastCurvedDeckUv(
                1f, 2f, 3f,
                kotlin.math.cos(rightAng), 0f, kotlin.math.sin(rightAng),
                1f, 2f, 3f, (PI * 0.5).toFloat(),
                outUv = offUv,
            ),
        )
        assertEquals(0.75f, offUv[0], 1e-2f)
        assertEquals(0.5f, offUv[1], 1e-3f)

        // Back-face rejection: camera standing outside behind the curved deck looking toward it hits back face -> rejected.
        assertFalse(
            CardooInputRouter.raycastCurvedDeckUv(
                0f, 0f, -4.0f,
                0f, 0f, 1f,
                0f, 0f, 0f, 0f,
                outUv = offUv,
            ),
        )

        // Stepping > radiusM behind center (oz = +3.0m) looking forward (-Z): t0 hits outer rear half (rejected),
        // t1 hits the visible concave front face at center (0.5, 0.5).
        assertTrue(
            CardooInputRouter.raycastCurvedDeckUv(
                0f, 0f, 3.0f,
                0f, 0f, -1f,
                0f, 0f, 0f, 0f,
                outUv = offUv,
            ),
        )
        assertEquals(0.5f, offUv[0], 1e-3f)
        assertEquals(0.5f, offUv[1], 1e-3f)

        // computeDeckAnchorYawRad spawns Deck dead-center in front of viewer at 0, +90, -90, and 180 deg track headings.
        val headings = listOf(
            0f to -1f,   // 0 deg (-Z)
            1f to 0f,    // +90 deg (+X)
            -1f to 0f,   // -90 deg (-X)
            0f to 1f,    // 180 deg (+Z)
        )
        for ((fx, fz) in headings) {
            val anchorYaw = CardooInputRouter.computeDeckAnchorYawRad(fx, fz)
            // Under GL Matrix.rotateM(..., -anchorYawDeg, 0, 1, 0), local center (0, 0, -R) maps to (sin(yaw), 0, -cos(yaw)).
            val deckDirX = kotlin.math.sin(anchorYaw)
            val deckDirZ = -kotlin.math.cos(anchorYaw)
            val dot = deckDirX * fx + deckDirZ * fz
            assertEquals("heading ($fx, $fz) dot product", 1f, dot, 1e-4f)
            assertTrue(
                CardooInputRouter.raycastCurvedDeckUv(0f, 0f, 0f, fx, 0f, fz, 0f, 0f, 0f, anchorYaw, outUv = offUv),
            )
            assertEquals(0.5f, offUv[0], 1e-3f)
            assertEquals(0.5f, offUv[1], 1e-3f)
        }
        // Coaster cart heading (+X, +90 deg) + rider turned +20 deg right matches world forward.
        val cartYaw = CardooInputRouter.computeDeckAnchorYawRad(1f, 0f)
        val relYaw = (20.0 * PI / 180.0).toFloat()
        val combinedYaw = cartYaw + relYaw
        val riderFx = kotlin.math.sin(combinedYaw)
        val riderFz = -kotlin.math.cos(combinedYaw)
        assertTrue(
            CardooInputRouter.raycastCurvedDeckUv(0f, 0f, 0f, riderFx, 0f, riderFz, 0f, 0f, 0f, combinedYaw, outUv = offUv),
        )
        assertEquals(0.5f, offUv[0], 1e-3f)
        // Near-vertical coaster crest falls back cleanly to prior cart yaw.
        assertEquals(1.23f, CardooInputRouter.computeDeckAnchorYawRad(0.01f, -0.02f, fallbackYawRad = 1.23f), 1e-4f)

        // Ray behind deck or above deck misses cleanly.
        assertNull(CardooInputRouter.raycastCurvedDeckUv(0f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f))
        assertNull(CardooInputRouter.raycastCurvedDeckUv(0f, 0f, 0f, 0f, 1f, -0.5f, 0f, 0f, 0f, 0f))
        assertNull(CardooInputRouter.raycastCurvedDeckUv(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f))
    }

    @Test
    fun deckTileBoundsAreStrictlyInBoundsAndPairwiseNonOverlapping() {
        for (tiles in listOf(CardooInputRouter.PAGE1_TILES, CardooInputRouter.PAGE2_TILES)) {
            for (i in tiles.indices) {
                val a = tiles[i]
                assertTrue("left out of bounds: $a", a.leftPx >= 0f && a.leftPx < a.rightPx)
                assertTrue("right out of bounds: $a", a.rightPx <= CardooInputRouter.DECK_TEX_WIDTH.toFloat())
                assertTrue("top out of bounds: $a", a.topPx >= 84f && a.topPx < a.bottomPx)
                assertTrue("bottom out of bounds: $a", a.bottomPx <= CardooInputRouter.DECK_TEX_HEIGHT.toFloat())
                for (j in i + 1 until tiles.size) {
                    val b = tiles[j]
                    val overlapX = a.leftPx < b.rightPx && a.rightPx > b.leftPx
                    val overlapY = a.topPx < b.bottomPx && a.bottomPx > b.topPx
                    assertFalse("tiles overlap: $a vs $b", overlapX && overlapY)
                }
            }
        }
    }

    @Test
    fun headShakeDetectorHandlesNoisy60HzStreamAndSingleJitterSampleDuringReversal() {
        val det = CardooInputRouter.HeadShakeDismissDetector()
        // Feed 16ms (60Hz) oscillating stream: 0 -> +26 -> -26 -> +26 -> -26 with occasional 0.2 deg reversal jitter.
        var t = 1000L
        var triggered = false
        val targets = floatArrayOf(26f, -26f, 26f, -26f)
        var yaw = 0f
        for (tgt in targets) {
            val steps = 10
            val start = yaw
            for (s in 1..steps) {
                val next = start + (tgt - start) * (s.toFloat() / steps.toFloat())
                val jitter = if (s == 1) (if (tgt > start) -0.2f else 0.2f) else 0f
                yaw = next + jitter
                t += 16L
                if (det.update(true, yaw, t)) triggered = true
            }
        }
        assertTrue("expected noisy 60Hz shake to trigger dismiss", triggered)
    }

    @Test
    fun deckDwellTrackerAndBtDeckKeyRoutingWorkDeterministically() {
        val dwell = CardooInputRouter.DeckDwellTracker()
        assertEquals(-1, dwell.update(false, 2, 0L).tileId)
        assertEquals(-1, dwell.update(true, -1, 0L).tileId)
        assertEquals(0f, dwell.update(true, 2, 1000L).progress, 1e-4f)
        assertEquals(0.5f, dwell.update(true, 2, 1600L).progress, 1e-3f)
        // Switching tile resets dwell.
        assertEquals(0f, dwell.update(true, 3, 1800L).progress, 1e-4f)
        // Completing 1200ms fires once and enters 350ms cooldown.
        val fire = dwell.update(true, 3, 3000L)
        assertEquals(3, fire.firedTileId)
        assertEquals(-1, dwell.update(true, 3, 3100L).firedTileId)
        assertEquals(-1, dwell.update(true, 3, 3500L).firedTileId)
        // Re-entering after leaving fires again after fresh 1200ms dwell.
        dwell.update(true, -1, 3600L)
        dwell.update(true, 3, 3700L)
        assertEquals(3, dwell.update(true, 3, 4900L).firedTileId)
        dwell.reset()

        // BT media keys navigate pages & select gazed tile while Deck is open.
        val deb = CardooInputRouter.CardooKeyDebouncer()
        assertEquals(
            CardooInputRouter.CardooCommand.DeckNextPage,
            deb.routeKeyDown(ChaosPillar.LOOK, CardooInputRouter.KEY_VOLUME_UP, 0, 1000L, deckOpen = true),
        )
        assertEquals(
            CardooInputRouter.CardooCommand.DeckPrevPage,
            deb.routeKeyDown(ChaosPillar.CINEMA, CardooInputRouter.KEY_VOLUME_DOWN, 0, 1250L, deckOpen = true),
        )
        assertEquals(
            CardooInputRouter.CardooCommand.DeckSelectGazed,
            deb.routeKeyDown(ChaosPillar.CINEMA, CardooInputRouter.KEY_HEADSETHOOK, 0, 1500L, deckOpen = true),
        )
        assertEquals(
            CardooInputRouter.CardooCommand.DeckSelectGazed,
            CardooInputRouter.routeKeyDown(ChaosPillar.LOOK, CardooInputRouter.KEY_MEDIA_PLAY, deckOpen = true),
        )
        assertEquals(
            CardooInputRouter.CardooCommand.None,
            CardooInputRouter.routeKeyDown(ChaosPillar.LOOK, 999, deckOpen = true),
        )
        // HEADSETHOOK open -> close -> reopen within 450ms stays ToggleDiegeticMenu (no dead double-click state).
        deb.reset()
        assertEquals(
            CardooInputRouter.CardooCommand.ToggleDiegeticMenu,
            deb.routeKeyDown(ChaosPillar.CINEMA, CardooInputRouter.KEY_HEADSETHOOK, 0, 2000L, deckOpen = false),
        )
        assertEquals(
            CardooInputRouter.CardooCommand.ToggleDiegeticMenu,
            deb.routeKeyDown(ChaosPillar.CINEMA, CardooInputRouter.KEY_HEADSETHOOK, 0, 2250L, deckOpen = false),
        )

        // Deck open -> navigate -> deck close -> HEADSETHOOK also cleanly routes to ToggleDiegeticMenu.
        deb.reset()
        assertEquals(
            CardooInputRouter.CardooCommand.ToggleDiegeticMenu,
            deb.routeKeyDown(ChaosPillar.CINEMA, CardooInputRouter.KEY_HEADSETHOOK, 0, 3000L, deckOpen = false),
        )
        assertEquals(
            CardooInputRouter.CardooCommand.DeckNextPage,
            deb.routeKeyDown(ChaosPillar.CINEMA, CardooInputRouter.KEY_VOLUME_UP, 0, 3200L, deckOpen = true),
        )
        assertEquals(
            CardooInputRouter.CardooCommand.ToggleDiegeticMenu,
            deb.routeKeyDown(ChaosPillar.CINEMA, CardooInputRouter.KEY_HEADSETHOOK, 0, 3400L, deckOpen = false),
        )

        // Toast duration constant matches 1.4s fade curve.
        assertEquals(1_400L, CardooInputRouter.DECK_TOAST_DURATION_MS)
        assertEquals(0f, CardooInputRouter.computeFeedbackCueAlpha(CardooInputRouter.DECK_TOAST_DURATION_MS, CardooInputRouter.DECK_TOAST_DURATION_MS), 1e-4f)
    }

    @Test
    fun page2LibraryBrowserCoversAll10Worlds10PlusRidesAndLocalFirstMoviesUnion() {
        fun remote(id: String, fn: String, title: String, kind: String, size: Long, mode: CinemaStereoMode = CinemaStereoMode.REALTIME_2D_TO_3D) =
            CompanionMediaItem(id, fn, title, kind, "mp4", size, mode, false, 2, "/s/$fn", "/d/$fn", "abc", "")
        fun local(title: String, fn: String, size: Long, mode: CinemaStereoMode = CinemaStereoMode.REALTIME_2D_TO_3D) =
            LocalMovieItem(title, java.io.File("/tmp/$fn"), null, mode, size)

        val worlds = (1..10).map { CardooInputRouter.DeckWorldSummary("world-$it", "World $it") }
        val worldEntries = CardooInputRouter.buildLibraryEntries(
            tab = CardooInputRouter.DeckLibraryTab.WORLDS,
            worlds = worlds,
            activeWorldSlug = "world-9",
            activePillar = ChaosPillar.LOOK,
            activeExperienceId = ExperienceCatalog.PROCEDURAL_COASTER_ID,
            activeCinemaMediaKey = null,
            localExperiences = emptyList(),
            remoteExperiences = emptyList(),
            localMovies = emptyList(),
            remoteMovies = emptyList(),
        )
        assertEquals(10, worldEntries.size)
        assertTrue(worldEntries.all { it.status == CardooInputRouter.DeckLibraryStatus.BUILT_IN && it.kind == CardooInputRouter.DeckLibraryItemKind.WORLD })
        assertTrue(worldEntries[8].isActive)
        assertEquals(2, CardooInputRouter.libraryPageCount(worldEntries.size))
        assertEquals(8, CardooInputRouter.sliceLibraryPage(worldEntries, 0).size)
        assertEquals(2, CardooInputRouter.sliceLibraryPage(worldEntries, 1).size)
        assertEquals(2, CardooInputRouter.sliceLibraryPage(worldEntries, 9).size)
        assertEquals(8, CardooInputRouter.sliceLibraryPage(worldEntries, -2).size)

        // Rides: 10 curated (#1 OFFLINE local preferred, #2 truncated local -> STREAM, #3 STREAM, #4-#9 SYNC_PC, #10 BUILT_IN)
        // + 4 extras (remote-only STREAM, local+remote matched OFFLINE, truncated extra -> STREAM, local-only OFFLINE) = 14 total.
        val localExps = listOf(
            local("Hyper Coaster", "01-hyper-rollercoaster.360-sbs.mp4", 1000L, CinemaStereoMode.VR360_SBS),
            local("Waterslide Truncated", "02-tropical-jungle-waterslide.mp4", 10L, CinemaStereoMode.VR360_MONO),
            local("Lava Coaster", "12-lava-coaster.mp4", 400L, CinemaStereoMode.VR360_MONO),
            local("Sky Dive Offline", "13-sky-dive.360.mp4", 300L, CinemaStereoMode.VR360_MONO),
            local("Extra Truncated", "15-partial-extra.mp4", 5L, CinemaStereoMode.VR360_MONO),
            local("Zero Byte Skip", "14-empty.mp4", 0L, CinemaStereoMode.FLAT_2D),
        )
        val remoteExps = listOf(
            remote("01-hyper-rollercoaster", "01-hyper-rollercoaster.360-sbs.mp4", "Hyper Coaster", "experiences", 1000L, CinemaStereoMode.VR360_SBS),
            remote("02-tropical-jungle-waterslide", "02-tropical-jungle-waterslide.mp4", "Waterslide", "experiences", 500L, CinemaStereoMode.VR360_MONO),
            remote("03-superhero-city-rescue", "03-superhero-city-rescue.mp4", "City Rescue", "experiences", 800L, CinemaStereoMode.VR360_MONO),
            remote("extra-11", "11-galaxy-surf.360.mp4", "Galaxy Surf", "experiences", 700L, CinemaStereoMode.VR360_MONO),
            remote("extra-12", "12-lava-coaster.mp4", "Lava Coaster", "experiences", 400L, CinemaStereoMode.VR360_MONO),
            remote("extra-15", "15-partial-extra.mp4", "Partial Extra", "experiences", 500L, CinemaStereoMode.VR360_MONO),
        )
        val rideEntries = CardooInputRouter.buildLibraryEntries(
            tab = CardooInputRouter.DeckLibraryTab.RIDES,
            worlds = worlds,
            activeWorldSlug = "world-1",
            activePillar = ChaosPillar.EXPERIENCE,
            activeExperienceId = "01-hyper-rollercoaster",
            activeCinemaMediaKey = null,
            localExperiences = localExps,
            remoteExperiences = remoteExps,
            localMovies = emptyList(),
            remoteMovies = emptyList(),
        )
        assertEquals(14, rideEntries.size)
        assertEquals(CardooInputRouter.DeckLibraryStatus.OFFLINE, rideEntries[0].status)
        assertTrue(rideEntries[0].isActive)
        assertEquals(CardooInputRouter.DeckLibraryStatus.STREAM, rideEntries[1].status)
        assertEquals(CardooInputRouter.DeckLibraryStatus.STREAM, rideEntries[2].status)
        assertEquals(CardooInputRouter.DeckLibraryStatus.SYNC_PC, rideEntries[3].status)
        assertEquals(CardooInputRouter.DeckLibraryStatus.BUILT_IN, rideEntries[9].status)
        assertEquals(CardooInputRouter.DeckLibraryStatus.STREAM, rideEntries[10].status)
        assertEquals(CardooInputRouter.DeckLibraryStatus.OFFLINE, rideEntries[11].status)
        assertEquals(CardooInputRouter.DeckLibraryStatus.STREAM, rideEntries[12].status)
        assertEquals(CardooInputRouter.DeckLibraryStatus.OFFLINE, rideEntries[13].status)
        assertEquals(2, CardooInputRouter.libraryPageCount(rideEntries.size))
        assertEquals(6, CardooInputRouter.sliceLibraryPage(rideEntries, 1).size)

        // Active highlighting works on remote-matched EXPERIENCE_EXTRA, local-only EXPERIENCE_EXTRA, and MOVIE_REMOTE.
        val activeExtra = CardooInputRouter.buildLibraryEntries(
            tab = CardooInputRouter.DeckLibraryTab.RIDES,
            worlds = worlds,
            activeWorldSlug = "world-1",
            activePillar = ChaosPillar.EXPERIENCE,
            activeExperienceId = "local:13-sky-dive.360.mp4",
            activeCinemaMediaKey = null,
            localExperiences = localExps,
            remoteExperiences = remoteExps,
            localMovies = emptyList(),
            remoteMovies = emptyList(),
        )
        assertTrue(activeExtra[13].isActive)
        val activeRemoteExtra = CardooInputRouter.buildLibraryEntries(
            tab = CardooInputRouter.DeckLibraryTab.RIDES,
            worlds = worlds,
            activeWorldSlug = "world-1",
            activePillar = ChaosPillar.EXPERIENCE,
            activeExperienceId = "extra-12",
            activeCinemaMediaKey = null,
            localExperiences = localExps,
            remoteExperiences = remoteExps,
            localMovies = emptyList(),
            remoteMovies = emptyList(),
        )
        assertTrue(activeRemoteExtra[11].isActive)

        // Empty Page 2 slots reject gaze/hit-testing via hitTestDeckState.
        val partialState = CardooInputRouter.DeckRenderState(
            page = CardooInputRouter.DECK_PAGE_LIBRARY,
            libraryTab = CardooInputRouter.DeckLibraryTab.WORLDS,
            libraryPage = 1,
            libraryPageCount = 2,
            libraryPageItems = CardooInputRouter.sliceLibraryPage(worldEntries, 1),
        )
        val slot0 = CardooInputRouter.tileBoundsById(CardooInputRouter.DECK_TILE_P2_ITEM_BASE, CardooInputRouter.DECK_PAGE_LIBRARY)!!
        val slot2 = CardooInputRouter.tileBoundsById(CardooInputRouter.DECK_TILE_P2_ITEM_BASE + 2, CardooInputRouter.DECK_PAGE_LIBRARY)!!
        val s0u = (slot0.leftPx + slot0.rightPx) * 0.5f / CardooInputRouter.DECK_TEX_WIDTH
        val s0v = 1f - ((slot0.topPx + slot0.bottomPx) * 0.5f / CardooInputRouter.DECK_TEX_HEIGHT)
        val s2u = (slot2.leftPx + slot2.rightPx) * 0.5f / CardooInputRouter.DECK_TEX_WIDTH
        val s2v = 1f - ((slot2.topPx + slot2.bottomPx) * 0.5f / CardooInputRouter.DECK_TEX_HEIGHT)
        assertEquals(CardooInputRouter.DECK_TILE_P2_ITEM_BASE, CardooInputRouter.hitTestDeckState(s0u, s0v, partialState))
        assertEquals(-1, CardooInputRouter.hitTestDeckState(s2u, s2v, partialState))

        // Movies: local-first case-insensitive union (truncated local falls back to STREAM).
        assertEquals(1, CardooInputRouter.libraryPageCount(0))
        assertTrue(CardooInputRouter.sliceLibraryPage(emptyList(), 0).isEmpty())
        val localMovs = listOf(
            local("Alpha", "alpha.mp4", 100L),
            local("Beta Partial", "beta.mp4", 10L),
            local("Gamma", "gamma.360.mp4", 250L, CinemaStereoMode.VR360_MONO),
        )
        val remoteMovs = listOf(
            remote("m-alpha", "ALPHA.mp4", "Alpha Remote", "movies", 100L),
            remote("m-beta", "beta.mp4", "Beta Full", "movies", 200L),
        ) + (1..7).map { remote("m-extra-$it", "movie-$it.mp4", "Movie $it", "movies", 300L) }
        val movieEntries = CardooInputRouter.buildLibraryEntries(
            tab = CardooInputRouter.DeckLibraryTab.MOVIES,
            worlds = worlds,
            activeWorldSlug = "world-1",
            activePillar = ChaosPillar.CINEMA,
            activeExperienceId = ExperienceCatalog.PROCEDURAL_COASTER_ID,
            activeCinemaMediaKey = "movie-2.mp4",
            localExperiences = emptyList(),
            remoteExperiences = emptyList(),
            localMovies = localMovs,
            remoteMovies = remoteMovs,
        )
        assertEquals(10, movieEntries.size)
        assertEquals("alpha.mp4", movieEntries[0].mediaFilename)
        assertEquals(CardooInputRouter.DeckLibraryStatus.OFFLINE, movieEntries[0].status)
        assertEquals("gamma.360.mp4", movieEntries[1].mediaFilename)
        assertEquals(CardooInputRouter.DeckLibraryStatus.OFFLINE, movieEntries[1].status)
        assertEquals("beta.mp4", movieEntries[2].mediaFilename)
        assertEquals(CardooInputRouter.DeckLibraryStatus.STREAM, movieEntries[2].status)
        assertTrue(movieEntries[4].isActive)
        assertEquals(2, CardooInputRouter.libraryPageCount(movieEntries.size))
        assertEquals(2, CardooInputRouter.sliceLibraryPage(movieEntries, 1).size)
    }
}
