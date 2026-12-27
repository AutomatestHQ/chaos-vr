// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.worlds

import org.junit.Assert.assertEquals
import org.junit.Test

class WorldsModuleInfoTest {
    @Test
    fun moduleNameMatches() {
        assertEquals("core-worlds", WorldsModuleInfo.MODULE_NAME)
    }
}
