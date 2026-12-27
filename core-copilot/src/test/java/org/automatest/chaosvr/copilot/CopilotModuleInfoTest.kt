// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.copilot

import org.junit.Assert.assertEquals
import org.junit.Test

class CopilotModuleInfoTest {
    @Test
    fun moduleNameMatches() {
        assertEquals("core-copilot", CopilotModuleInfo.MODULE_NAME)
    }
}
