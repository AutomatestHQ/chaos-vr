// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.ui

import org.automatest.chaosvr.safety.AcousticSafetyBus
import org.automatest.chaosvr.safety.RestMode
import org.automatest.chaosvr.safety.RestTimerPolicy
import org.automatest.chaosvr.safety.ShieldState
import org.automatest.chaosvr.safety.VisorTouchShield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class KidUxPolicyTest {
    @Test
    fun touchShieldTracksProgressAndAutoUnlocksOnHoldTick() {
        val shield = VisorTouchShield()
        assertEquals(0f, shield.holdProgress(0L), 1e-4f)
        assertEquals(5, shield.remainingHoldSeconds(0L))

        shield.onPointerDown(0.5f, 0.5f, 1, 1000L)
        assertEquals(ShieldState.HOLDING, shield.state)
        assertFalse(shield.onHoldTick(3500L))
        assertEquals(0.5f, shield.holdProgress(3500L), 1e-3f)
        assertEquals(3, shield.remainingHoldSeconds(3500L))

        assertTrue(shield.onHoldTick(6000L))
        assertEquals(ShieldState.UNLOCKED, shield.state)
        assertEquals(1f, shield.holdProgress(6000L), 1e-4f)
        assertEquals(0, shield.remainingHoldSeconds(6000L))
    }

    @Test
    fun restTimerSupportsParentCapChangeAndCountdown() {
        val timer = RestTimerPolicy(20)
        timer.setSessionCapMinutes(30)
        assertEquals(30, timer.sessionCapMinutes)
        timer.parentTriggerRest()
        assertEquals(RestMode.REST_BREAK_20S, timer.mode)
        assertEquals(20L, timer.remainingRestSeconds())
        timer.tickRest(8L)
        assertEquals(12L, timer.remainingRestSeconds())
        timer.tickRest(12L)
        assertEquals(RestMode.ACTIVE, timer.mode)
    }

    @Test
    fun safeRetroAudioEngineCapsOutputAt82Dba() {
        val bus = AcousticSafetyBus()
        val pcm = SafeRetroAudioEngine.synthesizeSafeStereoPcm(
            bus = bus,
            freqsHz = floatArrayOf(440f, 660f),
            noteDurationMs = 40,
            sampleRateHz = 22_050,
        )
        assertTrue(pcm.isNotEmpty())
        assertTrue(bus.estimateSplDba(pcm) <= AcousticSafetyBus.MAX_SPL_DBA + 0.05)
        val pcm16 = SafeRetroAudioEngine.floatToPcm16(pcm)
        assertEquals(pcm.size, pcm16.size)

        // Verify Deck dismiss (440->330Hz) & dwell lock (587->880Hz) chimes stay <= 82 dBA.
        for (freqs in listOf(floatArrayOf(440f, 330f), floatArrayOf(587f, 880f))) {
            val chime = SafeRetroAudioEngine.synthesizeSafeStereoPcm(bus, freqs, 55, 22_050)
            assertTrue(chime.isNotEmpty())
            assertTrue(bus.estimateSplDba(chime) <= AcousticSafetyBus.MAX_SPL_DBA + 0.05)
        }
    }

    @Test
    fun deckCanvasRestraintTypographyStereoToastAndRestGuardsHold() {
        val renderer = File("src/main/java/org/automatest/chaosvr/gl/ChaosVrGlRenderer.kt").readText()
        val main = File("src/main/java/org/automatest/chaosvr/MainActivity.kt").readText()

        // Never place luminous #4ADE32 text on #3C8527 CTA fill; all deck/toast paints >= 34f (~24px cap height).
        assertTrue(renderer.contains("cta -> Color.parseColor(\"#FFFFFF\")"))
        assertTrue(renderer.contains("deckHeaderPaint") && renderer.contains("deckHintPaint"))
        val paintSizeMatches = Regex("""textSize\s*=\s*(\d+(?:\.\d+)?)f""").findAll(renderer).map { it.groupValues[1].toFloat() }.toList()
        assertTrue("expected >= 5 deck/toast textSize declarations", paintSizeMatches.size >= 5)
        assertTrue("all deck/toast text sizes must be >= 34f, got $paintSizeMatches", paintSizeMatches.all { it >= 34f })

        // Stereo convergence + Deck clearance + zero-alloc context recreation + gazeRecenter precedence.
        assertTrue(renderer.contains("Matrix.translateM(headViewTmp, 0, -eyeOffsetM, toastYShift, 0f)"))
        assertTrue(renderer.contains("releaseDeckResources(deleteGlHandles = false)"))
        assertTrue(renderer.contains("if (gazeRecenterEnabled) {\n                nadirDeckTracker.reset()"))
        assertTrue(renderer.contains("toastTextPaint.textScaleX = (maxW / measured)"))

        // RestSanctuaryOverlay non-skippable guards across all BT key paths + deck-open double-tap/walk suppression.
        val keyDown = main.substringAfter("override fun onKeyDown(").substringBefore("override fun onKeyLongPress(")
        val keyLong = main.substringAfter("override fun onKeyLongPress(").substringBefore("override fun onKeyUp(")
        val keyUp = main.substringAfter("override fun onKeyUp(").substringBefore("private fun dispatchCardooKeyCommand(")
        assertTrue(keyDown.contains("session.restTimer.mode != RestMode.ACTIVE"))
        assertTrue(keyLong.contains("session.restTimer.mode != RestMode.ACTIVE"))
        assertTrue(keyUp.contains("session.restTimer.mode != RestMode.ACTIVE"))
        val dbl = main.substringAfter("private fun dispatchCardooDoubleTap()").substringBefore("private fun cycleNextExperienceOrMovie()")
        assertTrue(dbl.contains("session.diegeticMenuOpen || session.restTimer.mode != RestMode.ACTIVE"))
        assertTrue(main.contains("session.isVrMode && !session.diegeticMenuOpen && session.restTimer.mode == RestMode.ACTIVE && heldMs >= 450L"))
        assertTrue(main.contains("session.enforceRestStateGuards()"))
        assertTrue(renderer.contains("imuDriver.advanceLocomotionFrame()"))
        val imu = File("src/main/java/org/automatest/chaosvr/gl/ImuSensorDriver.kt").readText()
        assertTrue(imu.contains("walkInputSuppressed"))
        assertFalse(imu.substringAfter("fun computeViewMatrix(").substringBefore("fun computeCoasterViewMatrix(").contains("advanceLocomotion()"))

        // C3 P3 follow-ups & C4 Page 2 Library Browser invariants (zero alloc, badge palette, tile dispatch).
        assertTrue(main.contains("imuDriver.setWalkInputSuppressed(deckOpen || session.parentDrawerOpen || session.restTimer.mode != RestMode.ACTIVE)"))
        assertTrue(renderer.contains("fallbackYawRad = deckCoasterCartYawRad"))
        assertTrue(main.contains("!session.isAutoWalkAllowed() && session.activePillar == ChaosPillar.LOOK && !session.cinemaPlaying -> \"AUTO-WALK: UNAVAILABLE\""))
        assertTrue(main.contains("CardooInputRouter.DECK_TILE_P2_TAB_WORLDS"))
        assertTrue(main.contains("CardooInputRouter.DECK_TILE_P2_TAB_RIDES"))
        assertTrue(main.contains("CardooInputRouter.DECK_TILE_P2_TAB_MOVIES"))
        assertTrue(main.contains("CardooInputRouter.DECK_TILE_P2_PREV"))
        assertTrue(main.contains("CardooInputRouter.DECK_TILE_P2_NEXT"))
        assertTrue(main.contains("CardooInputRouter.DECK_TILE_P2_ITEM_BASE"))
        assertTrue(renderer.contains("deckBadgePaint"))
        val drawDeckBody = renderer.substringAfter("private fun drawDeckBitmap(").substringBefore("private fun drawTile(")
        assertFalse(drawDeckBody.contains("Bitmap.createBitmap"))
        assertFalse(drawDeckBody.contains("Paint("))
        assertTrue(drawDeckBody.contains("#4ADE32") && drawDeckBody.contains("#CBD5E1") && drawDeckBody.contains("#64748B") && drawDeckBody.contains("#94A3B8"))
        val adr = File("../docs/adr/ADR-019-glasses-only-deck-vs-coppa-zero-mic.md").readText()
        assertTrue(adr.contains("RECORD_AUDIO") && adr.contains("Cycle 4") && adr.contains("check_coppa_zero_egress.py"))
        assertTrue(main.contains("private fun stopActiveMediaPlayback()") && main.contains("private fun playCustomLocalExperience("))
        val p1Look = main.substringAfter("CardooInputRouter.DECK_TILE_LOOK ->").substringBefore("CardooInputRouter.DECK_TILE_EXPERIENCE ->")
        val p1Exp = main.substringAfter("CardooInputRouter.DECK_TILE_EXPERIENCE ->").substringBefore("CardooInputRouter.DECK_TILE_CINEMA ->")
        val p1Cin = main.substringAfter("CardooInputRouter.DECK_TILE_CINEMA ->").substringBefore("CardooInputRouter.DECK_TILE_PAGE_LIBRARY ->")
        assertTrue(p1Look.contains("stopActiveMediaPlayback()"))
        assertTrue(p1Exp.contains("stopActiveMediaPlayback()"))
        assertTrue(p1Cin.contains("stopActiveMediaPlayback()"))
        assertTrue(renderer.contains("hitTestDeckState("))
        assertTrue(renderer.contains("trimEnd()"))
    }
}
