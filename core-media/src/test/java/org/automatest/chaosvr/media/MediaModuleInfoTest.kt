// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.media

import org.junit.Assert.assertEquals
import org.junit.Test

class MediaModuleInfoTest {
    @Test
    fun moduleNameMatches() {
        assertEquals("core-media", MediaModuleInfo.MODULE_NAME)
    }
}
