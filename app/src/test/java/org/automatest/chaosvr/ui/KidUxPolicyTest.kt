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
}
