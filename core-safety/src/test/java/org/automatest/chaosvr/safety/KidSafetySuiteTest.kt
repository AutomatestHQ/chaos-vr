// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.safety

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class KidSafetySuiteTest {
    @Test
    fun verifiesFiveSecondShieldAndAbortFlash() {
        val shield = VisorTouchShield()
        shield.onPointerDown(0.01f, 0.5f, 1, 0L)
        assertEquals(ShieldState.SHIELDED, shield.state)
        assertEquals(0f, shield.holdProgress(0L), 1e-4f)
        assertEquals(5, shield.remainingHoldSeconds(0L))

        shield.onPointerDown(0.5f, 0.5f, 1, 100L)
        assertEquals(0.5f, shield.holdProgress(2_600L), 1e-3f)
        assertEquals(3, shield.remainingHoldSeconds(2_600L))
        assertEquals(false, shield.onHoldTick(4_900L))
        shield.onPointerUp(4_900L)
        assertEquals(ShieldState.ABORT_FLASH, shield.state)
        // Releasing outside HOLDING is a no-op.
        shield.onPointerUp(5_000L)
        assertEquals(ShieldState.ABORT_FLASH, shield.state)

        shield.onPointerDown(0.5f, 0.5f, 1, 5_000L)
        assertTrue(shield.onHoldTick(10_000L))
        assertEquals(ShieldState.UNLOCKED, shield.state)
        assertEquals(1f, shield.holdProgress(10_000L), 1e-4f)
        assertEquals(0, shield.remainingHoldSeconds(10_000L))

        shield.lock()
        assertEquals(ShieldState.SHIELDED, shield.state)
        shield.onPointerDown(0.5f, 0.5f, 3, 10_500L)
        assertEquals(ShieldState.UNLOCKED, shield.state)
        shield.lock()
        shield.remoteUnlock()
        assertEquals(ShieldState.UNLOCKED, shield.state)
    }

    @Test
    fun enforcesNonSkippableRestTimerAndAcousticCap() {
        val timer = RestTimerPolicy(sessionCapMinutes = 40)
        val kidSkipMethods = timer.javaClass.methods.map { it.name.lowercase() }
            .filter { it.contains("skip") || it.contains("bypass") || it.contains("disable") }
        assertTrue(kidSkipMethods.isEmpty())

        timer.tickActive(1_200L)
        assertEquals(RestMode.REST_BREAK_20S, timer.mode)
        assertEquals(20L, timer.remainingRestSeconds())
        timer.tickRest(19L)
        assertEquals(RestMode.REST_BREAK_20S, timer.mode)
        assertEquals(1L, timer.remainingRestSeconds())
        timer.tickRest(1L)
        assertEquals(RestMode.ACTIVE, timer.mode)

        timer.parentTriggerRest()
        assertEquals(RestMode.REST_BREAK_20S, timer.mode)
        timer.tickRest(20L)
        assertEquals(RestMode.ACTIVE, timer.mode)
        assertEquals(20L, timer.remainingRestSeconds())
        timer.setSessionCapMinutes(20)
        assertEquals(20, timer.sessionCapMinutes)
        var rejectedCap = false
        try {
            timer.setSessionCapMinutes(15)
        } catch (_: IllegalArgumentException) {
            rejectedCap = true
        }
        assertTrue(rejectedCap)
        timer.parentEndSession()
        assertEquals(RestMode.SESSION_CAP_REACHED, timer.mode)

        val bus = AcousticSafetyBus()
        assertEquals(0, bus.submitStereoPcm(FloatArray(0), 48_000).size)
        assertEquals(0.0, bus.estimateSplDba(FloatArray(0)), 1e-9)
        val quiet = FloatArray(480) { 0.01f }
        assertEquals(0.01f, bus.submitStereoPcm(quiet, 48_000)[0], 1e-6f)
        val fullScale = FloatArray(4800) { i -> sin(2.0 * PI * 1000.0 * (i / 2) / 48000.0).toFloat() }
        val limited = bus.submitStereoPcm(fullScale, 48_000)
        assertTrue(bus.estimateSplDba(limited) <= 82.001)

        // Non-finite samples and constructor inputs must NEVER bypass the <= 82.0 dBA ceiling.
        val nanBus = AcousticSafetyBus(sensitivityDbPerMw = Double.NaN, maxSplDba = Double.POSITIVE_INFINITY)
        val poisoned = FloatArray(480) { 1.0f }
        poisoned[0] = Float.NaN
        poisoned[1] = Float.POSITIVE_INFINITY
        poisoned[2] = Float.NEGATIVE_INFINITY
        val safePoisoned = nanBus.submitStereoPcm(poisoned, 48_000)
        assertEquals(poisoned.size, safePoisoned.size)
        for (s in safePoisoned) {
            assertTrue("Non-finite output sample leaked: $s", s.isFinite())
            assertTrue("Sample exceeded 82 dBA brickwall: $s", kotlin.math.abs(s) <= 0.1259f)
        }
        assertTrue(nanBus.estimateSplDba(safePoisoned) <= 82.001)
        assertEquals(0.0, nanBus.estimateSplDba(floatArrayOf(Float.NaN, Float.POSITIVE_INFINITY)), 1e-9)
    }
}
