// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.worlds

import org.junit.Assert.assertEquals
import org.junit.Test

class CasWorldLoaderTest {
    @Test
    fun failsClosedToCinemaOnTamperedDigestOrTraversal() {
        val payload = """{"slug":"09-zen-lantern-courtyard"}""".toByteArray()
        val goodSha = CasWorldLoader.sha256Hex(payload)
        val loader = CasWorldLoader(
            mapOf(
                "09-zen-lantern-courtyard" to CasObjectEntry(
                    id = "09-zen-lantern-courtyard",
                    relativePath = "objects/09-zen-lantern-courtyard.json",
                    expectedSha256 = goodSha,
                    expectedBytes = payload.size.toLong(),
                    license = "CC0-1.0",
                ),
                "evil" to CasObjectEntry(
                    id = "evil",
                    relativePath = "../secret.json",
                    expectedSha256 = goodSha,
                    expectedBytes = payload.size.toLong(),
                    license = "CC0-1.0",
                ),
            ),
        )
        assertEquals(
            "09-zen-lantern-courtyard",
            loader.resolveVerifiedWorld("09-zen-lantern-courtyard") { payload },
        )
        assertEquals(
            CasWorldLoader.FALLBACK_WORLD,
            loader.resolveVerifiedWorld("09-zen-lantern-courtyard") { "tampered".toByteArray() },
        )
        assertEquals(
            CasWorldLoader.FALLBACK_WORLD,
            loader.resolveVerifiedWorld("evil") { payload },
        )
    }

    @Test
    fun verifiesOneButtonGrammar() {
        val g = VoxelBastionController()
        assertEquals("PLACE_WALL", g.handleTrigger(0f, 0.1f))
        assertEquals("CYCLE_HOTBAR:EMERALD_BEACON", g.handleTrigger(-65f, 0.1f))
        assertEquals("LIGHT_BEACON", g.handleTrigger(0f, 0.1f))
        assertEquals("WALK_FORWARD", g.handleTrigger(0f, 0.45f))
    }
}
