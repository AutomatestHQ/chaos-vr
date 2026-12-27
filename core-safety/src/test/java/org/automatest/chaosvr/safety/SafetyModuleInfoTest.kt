// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.safety

import org.junit.Assert.assertEquals
import org.junit.Test

class SafetyModuleInfoTest {
    @Test
    fun moduleNameMatches() {
        assertEquals("core-safety", SafetyModuleInfo.MODULE_NAME)
    }
}
