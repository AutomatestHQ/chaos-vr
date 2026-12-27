// SPDX-License-Identifier: MIT
package org.automatest.chaosvr

import org.automatest.chaosvr.copilot.CommandReceipt
import org.automatest.chaosvr.safety.RestMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FoundationSmokeTest {
    @Test
    fun unloadedHostReturnsMarker() {
        assertEquals("host-unloaded", NativeBridge.engineVersion())
    }

    @Test
    fun integratesAllSevenCoreModulesEndToEnd() {
        val session = ChaosVrSessionController()
        assertEquals(120, session.refreshHz)
        assertTrue(session.handleParentCommand("comfort.set_ipd", "56.0") is CommandReceipt.Accepted)
        assertEquals(56.0f, session.kidIpdMm, 1e-4f)
        assertTrue(session.handleParentCommand("comfort.set_ipd", "75.0") is CommandReceipt.Rejected)
        assertTrue(session.handleParentCommand("safety.trigger_rest", "") is CommandReceipt.Accepted)
        assertEquals(RestMode.REST_BREAK_20S, session.restTimer.mode)
        assertEquals("09-zen-lantern-courtyard", session.activeWorld)
    }
}
