// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeepScreenOnPolicyTest {
    @Test
    fun staysOffWhenPausedRegardlessOfActiveStates() {
        assertFalse(KeepScreenOnPolicy.shouldKeepScreenOn(false, false, false, 0, false))
        assertFalse(KeepScreenOnPolicy.shouldKeepScreenOn(false, true, false, 0, false))
        assertFalse(KeepScreenOnPolicy.shouldKeepScreenOn(false, false, true, 0, false))
        assertFalse(KeepScreenOnPolicy.shouldKeepScreenOn(false, false, false, 2, false))
        assertFalse(KeepScreenOnPolicy.shouldKeepScreenOn(false, false, false, 0, true))
        assertFalse(KeepScreenOnPolicy.shouldKeepScreenOn(false, true, true, 3, true))
    }

    @Test
    fun staysOnWhileResumedIfAnyReasonIsActive() {
        assertFalse(KeepScreenOnPolicy.shouldKeepScreenOn(true, false, false, 0, false))
        assertFalse(KeepScreenOnPolicy.shouldKeepScreenOn(true, false, false, -1, false))
        assertTrue(KeepScreenOnPolicy.shouldKeepScreenOn(true, true, false, 0, false))
        assertTrue(KeepScreenOnPolicy.shouldKeepScreenOn(true, false, true, 0, false))
        assertTrue(KeepScreenOnPolicy.shouldKeepScreenOn(true, false, false, 1, false))
        assertTrue(KeepScreenOnPolicy.shouldKeepScreenOn(true, false, false, 0, true))
    }

    @Test
    fun evaluatesProximitySensorRangesSafely() {
        assertTrue(KeepScreenOnPolicy.isProximityNear(0f, 5f))
        assertTrue(KeepScreenOnPolicy.isProximityNear(2.5f, 8f))
        assertFalse(KeepScreenOnPolicy.isProximityNear(5f, 5f))
        assertFalse(KeepScreenOnPolicy.isProximityNear(5.0f, 8f))
        assertFalse(KeepScreenOnPolicy.isProximityNear(1f, 1f))
        assertTrue(KeepScreenOnPolicy.isProximityNear(0f, 1f))
        assertFalse(KeepScreenOnPolicy.isProximityNear(-0.1f, 5f))
        assertFalse(KeepScreenOnPolicy.isProximityNear(0f, 0f))
        assertFalse(KeepScreenOnPolicy.isProximityNear(Float.NaN, 5f))
        assertFalse(KeepScreenOnPolicy.isProximityNear(0f, Float.NaN))
    }
}
