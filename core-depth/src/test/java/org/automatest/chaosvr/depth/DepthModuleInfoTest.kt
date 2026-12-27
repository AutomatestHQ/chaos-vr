// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.depth

import org.junit.Assert.assertEquals
import org.junit.Test

class DepthModuleInfoTest {
    @Test
    fun moduleNameMatches() {
        assertEquals("core-depth", DepthModuleInfo.MODULE_NAME)
    }
}
