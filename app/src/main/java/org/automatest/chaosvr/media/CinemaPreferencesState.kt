// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.media

import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Pure-Kotlin serializable Cinema preferences & per-file local "3D+ READY" markers.
 * Stored under SharedPreferences("chaos_vr_prefs") on Android and round-tripped directly in JVM tests.
 */
data class CinemaPreferencesState(
    val immersiveFullscreen: Boolean = false,
    val sgsrEnabled: Boolean = true,
    val interpEnabled: Boolean = true,
    val surroundPreset: Int = 1,
    val preparedLocalFiles: Set<String> = emptySet(),
) {
    fun normalized(): CinemaPreferencesState = copy(
        surroundPreset = surroundPreset.coerceIn(0, 2),
        preparedLocalFiles = preparedLocalFiles.mapNotNull { normalizeKey(it) }.toSortedSet(),
    )

    fun serialize(): String {
        val norm = normalized()
        val encodedFiles = norm.preparedLocalFiles.joinToString(",") {
            URLEncoder.encode(it, "UTF-8")
        }
        return listOf(
            "immersiveFullscreen=${norm.immersiveFullscreen}",
            "sgsrEnabled=${norm.sgsrEnabled}",
            "interpEnabled=${norm.interpEnabled}",
            "surroundPreset=${norm.surroundPreset}",
            "preparedLocalFiles=$encodedFiles",
        ).joinToString("\n")
    }

    companion object {
        const val PREFS_NAME = "chaos_vr_prefs"
        const val PREF_KEY_CINEMA_STATE = "cinema_prefs_v1"

        fun normalizeKey(raw: String?): String? {
            val cleaned = raw?.trim()?.substringAfterLast('/')?.substringAfterLast('\\')
            return cleaned?.takeIf { it.isNotEmpty() }
        }

        fun deserialize(raw: String?): CinemaPreferencesState {
            if (raw.isNullOrBlank()) return CinemaPreferencesState()
            val kv = mutableMapOf<String, String>()
            for (line in raw.lineSequence()) {
                val eq = line.indexOf('=')
                if (eq <= 0) continue
                kv[line.substring(0, eq).trim()] = line.substring(eq + 1).trim()
            }
            val prepared = kv["preparedLocalFiles"].orEmpty()
                .split(',')
                .mapNotNull { tok ->
                    val t = tok.trim()
                    if (t.isEmpty()) null else try {
                        normalizeKey(URLDecoder.decode(t, "UTF-8"))
                    } catch (_: Throwable) {
                        null
                    }
                }
                .toSortedSet()
            return CinemaPreferencesState(
                immersiveFullscreen = kv["immersiveFullscreen"]?.toBooleanStrictOrNull() ?: false,
                sgsrEnabled = kv["sgsrEnabled"]?.toBooleanStrictOrNull() ?: true,
                interpEnabled = kv["interpEnabled"]?.toBooleanStrictOrNull() ?: true,
                surroundPreset = (kv["surroundPreset"]?.toIntOrNull() ?: 1).coerceIn(0, 2),
                preparedLocalFiles = prepared,
            )
        }
    }
}
