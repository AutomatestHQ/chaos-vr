// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.vr

import org.junit.Assert.assertEquals
import org.junit.Test

class AtwCompositorControllerTest {
    @Test
    fun negotiatesPreferredRefreshRate() {
        assertEquals(120, DisplayCadenceNegotiator.negotiateRefreshRateHz(intArrayOf(60, 90, 120)))
        assertEquals(90, DisplayCadenceNegotiator.negotiateRefreshRateHz(intArrayOf(60, 90)))
        assertEquals(60, DisplayCadenceNegotiator.negotiateRefreshRateHz(intArrayOf(48)))
    }

    @Test
    fun forcesTripleBufferUnderWidevineTierB() {
        val c = AtwCompositorController(
            hasContextPriorityExt = true,
            hasMutableRenderBuffer = true,
            deviceFrontBufferAllowlisted = true,
        )
        assertEquals("HIGH_MEDIUM_SPLIT", c.priorityMode)
        assertEquals("FRONT_BUFFER_MUTABLE", c.activeBufferMode)
        c.setWidevineTierB(true)
        assertEquals("TRIPLE_BUFFERED", c.activeBufferMode)
    }
}
