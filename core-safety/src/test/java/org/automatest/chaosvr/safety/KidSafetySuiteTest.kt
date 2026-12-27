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

        shield.onPointerDown(0.5f, 0.5f, 1, 100L)
        shield.onPointerUp(4_900L)
        assertEquals(ShieldState.ABORT_FLASH, shield.state)

        shield.onPointerDown(0.5f, 0.5f, 1, 5_000L)
        shield.onPointerUp(10_000L)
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
        timer.tickRest(19L)
        assertEquals(RestMode.REST_BREAK_20S, timer.mode)
        timer.tickRest(1L)
        assertEquals(RestMode.ACTIVE, timer.mode)

        val bus = AcousticSafetyBus()
        val fullScale = FloatArray(4800) { i -> sin(2.0 * PI * 1000.0 * (i / 2) / 48000.0).toFloat() }
        val limited = bus.submitStereoPcm(fullScale, 48_000)
        assertTrue(bus.estimateSplDba(limited) <= 82.001)
    }
}
