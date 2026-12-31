// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.worlds

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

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
    fun loadsAllNineOfflineCasWorldsAndVoxelBastionWithin150MbBudget() {
        val candidates = listOf(
            File("../app/src/main/assets/cas"),
            File("app/src/main/assets/cas"),
        )
        val casDir = candidates.firstOrNull { File(it, "cas_manifest.json").isFile }
            ?: error("Unable to locate app/src/main/assets/cas/cas_manifest.json from ${File(".").absolutePath}")
        val manifestText = File(casDir, "cas_manifest.json").readText(Charsets.UTF_8)

        val objectsIdx = manifestText.indexOf("\"objects\"")
        assertTrue("Manifest missing objects array", objectsIdx >= 0)
        val arrayStart = manifestText.indexOf('[', objectsIdx)
        val arrayEnd = manifestText.lastIndexOf(']')
        assertTrue("Manifest objects array malformed", arrayStart in 0 until arrayEnd)
        val arrayBody = manifestText.substring(arrayStart + 1, arrayEnd)
        val blockRegex = Regex("""\{[^{}]*\}""")
        fun extractStr(block: String, key: String): String =
            Regex(""""$key"\s*:\s*"([^"]+)"""").find(block)?.groupValues?.get(1)
                ?: error("Missing string field '$key' in block: $block")
        fun extractLong(block: String, key: String): Long =
            Regex(""""$key"\s*:\s*(\d+)""").find(block)?.groupValues?.get(1)?.toLong()
                ?: error("Missing integer field '$key' in block: $block")

        val entries = mutableMapOf<String, CasObjectEntry>()
        var totalBytes = 0L
        for (match in blockRegex.findAll(arrayBody)) {
            val block = match.value
            val id = extractStr(block, "id")
            val relPath = extractStr(block, "path")
            val sha = extractStr(block, "sha256")
            val bytes = extractLong(block, "bytes")
            val license = extractStr(block, "license")
            entries[id] = CasObjectEntry(id, relPath, sha, bytes, license)
            totalBytes += bytes
        }

        val expectedIds = setOf(
            "01-caliber-obsidian-cinema",
            "02-starlight-observatory",
            "03-coral-reef-sanctuary",
            "04-emerald-treehouse-canopy",
            "05-alpine-aurora-cabin",
            "06-dino-valley-overlook",
            "07-orbital-station-cupola",
            "08-clockwork-toy-workshop",
            "09-zen-lantern-courtyard",
            "voxel-bastion",
        )
        assertEquals(expectedIds, entries.keys)
        assertTrue("CAS total bytes=$totalBytes exceeds 150 MiB ceiling", totalBytes in 1L..CasWorldLoader.MAX_OFFLINE_BYTES)

        val loader = CasWorldLoader(entries)
        for (worldId in expectedIds) {
            val resolved = loader.resolveVerifiedWorld(worldId) { rel ->
                val f = File(casDir, rel)
                if (f.isFile) f.readBytes() else null
            }
            assertEquals("CAS world $worldId must verify cleanly without fallback", worldId, resolved)
        }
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
