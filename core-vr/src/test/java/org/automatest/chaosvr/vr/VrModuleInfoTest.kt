// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.vr

import org.junit.Assert.assertEquals
import org.junit.Test

class VrModuleInfoTest {
    @Test
    fun moduleNameMatches() {
        assertEquals("core-vr", VrModuleInfo.MODULE_NAME)
    }
}
