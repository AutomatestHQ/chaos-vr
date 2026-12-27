// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.worlds

import java.security.MessageDigest

data class CasObjectEntry(
    val id: String,
    val relativePath: String,
    val expectedSha256: String,
    val expectedBytes: Long,
    val license: String,
)

class CasWorldLoader(
    private val entries: Map<String, CasObjectEntry>,
) {
    companion object {
        const val FALLBACK_WORLD = "01-caliber-obsidian-cinema"
        const val REST_SANCTUARY = "09-zen-lantern-courtyard"
        const val MAX_OFFLINE_BYTES = 150L * 1024L * 1024L

        fun sha256Hex(bytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            return digest.joinToString("") { "%02x".format(it) }
        }
    }

    fun isSafeRelativePath(path: String): Boolean =
        path.isNotBlank() &&
            !path.startsWith("/") &&
            !path.contains("\\") &&
            path.split("/").none { it == ".." || it.isEmpty() }

    /**
     * Verifies object integrity by SHA-256 and fails closed to FALLBACK_WORLD on any mismatch.
     */
    fun resolveVerifiedWorld(requestedId: String, blobProvider: (String) -> ByteArray?): String {
        val entry = entries[requestedId] ?: return FALLBACK_WORLD
        if (entry.license != "CC0-1.0" && entry.license != "MIT") return FALLBACK_WORLD
        if (!isSafeRelativePath(entry.relativePath)) return FALLBACK_WORLD
        val raw = blobProvider(entry.relativePath) ?: return FALLBACK_WORLD
        if (raw.size.toLong() != entry.expectedBytes) return FALLBACK_WORLD
        return if (sha256Hex(raw) == entry.expectedSha256) entry.id else FALLBACK_WORLD
    }
}

enum class BastionSlot { WALL, EMERALD_BEACON, PICK }

class VoxelBastionController {
    var slot: BastionSlot = BastionSlot.WALL
        private set

    fun handleTrigger(pitchDeg: Float, holdSeconds: Float): String = when {
        holdSeconds >= 0.4f -> "WALK_FORWARD"
        pitchDeg <= -60.0f -> {
            val all = BastionSlot.values()
            slot = all[(slot.ordinal + 1) % all.size]
            "CYCLE_HOTBAR:${slot.name}"
        }
        else -> when (slot) {
            BastionSlot.WALL -> "PLACE_WALL"
            BastionSlot.EMERALD_BEACON -> "LIGHT_BEACON"
            BastionSlot.PICK -> "HARVEST_CRYSTAL"
        }
    }
}
