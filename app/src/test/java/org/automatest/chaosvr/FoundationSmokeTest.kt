// SPDX-License-Identifier: MIT
package org.automatest.chaosvr

import org.junit.Assert.assertEquals
import org.junit.Test

class FoundationSmokeTest {
    @Test
    fun unloadedHostReturnsMarker() {
        assertEquals("host-unloaded", NativeBridge.engineVersion())
    }
}
