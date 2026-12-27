// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.optics

import org.junit.Assert.assertEquals
import org.junit.Test

class OpticsModuleInfoTest {
    @Test
    fun moduleNameMatches() {
        assertEquals("core-optics", OpticsModuleInfo.MODULE_NAME)
    }
}
