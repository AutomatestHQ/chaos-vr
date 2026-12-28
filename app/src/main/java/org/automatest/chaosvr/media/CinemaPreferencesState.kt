// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.media

import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Pure-Kotlin serializable Cinema preferences, per-file local "3D+ READY" markers,
 * and bounded LRU resume timestamps (max 24 titles).
 * Stored under SharedPreferences("chaos_vr_prefs") on Android and round-tripped directly in JVM tests.
 */
data class CinemaPreferencesState(
    val immersiveFullscreen: Boolean = false,
    val sgsrEnabled: Boolean = true,
    val interpEnabled: Boolean = true,
    val surroundPreset: Int = 1,
    val reclineMode: Boolean = false,
    val gazeRecenterEnabled: Boolean = false,
    val preparedLocalFiles: Set<String> = emptySet(),
    val resumePositionsMs: Map<String, Long> = emptyMap(),
) {
    fun normalized(): CinemaPreferencesState = copy(
        surroundPreset = surroundPreset.coerceIn(0, 2),
        preparedLocalFiles = preparedLocalFiles.mapNotNull { normalizeKey(it) }.toSortedSet(),
        resumePositionsMs = normalizeResumeMap(resumePositionsMs),
    )

    fun withResumePosition(
        rawKey: String?,
        positionMs: Long,
        durationMs: Long = 0L,
    ): CinemaPreferencesState {
        val key = normalizeKey(rawKey) ?: return this
        val completed = durationMs > 0L && (durationMs - positionMs) <= RESUME_COMPLETION_THRESHOLD_MS
        if (positionMs <= 0L || completed) {
            return withoutResumePosition(key)
        }
        val clampedPos = if (durationMs > 0L) positionMs.coerceAtMost(durationMs) else positionMs
        val updated = LinkedHashMap<String, Long>(normalizeResumeMap(resumePositionsMs))
        updated.remove(key)
        updated[key] = clampedPos
        trimLru(updated)
        return copy(resumePositionsMs = updated)
    }

    fun withoutResumePosition(rawKey: String?): CinemaPreferencesState {
        val key = normalizeKey(rawKey) ?: return this
        val current = normalizeResumeMap(resumePositionsMs)
        if (!current.containsKey(key)) return this
        val updated = LinkedHashMap<String, Long>(current)
        updated.remove(key)
        return copy(resumePositionsMs = updated)
    }

    fun resumePositionFor(rawKey: String?): Long {
        val key = normalizeKey(rawKey) ?: return 0L
        return resumePositionsMs[key]?.takeIf { it > 0L } ?: 0L
    }

    fun serialize(): String {
        val norm = normalized()
        val encodedFiles = norm.preparedLocalFiles.joinToString(",") {
            URLEncoder.encode(it, "UTF-8")
        }
        val encodedResume = norm.resumePositionsMs.entries.joinToString(",") { (k, pos) ->
            "${URLEncoder.encode(k, "UTF-8")}:$pos"
        }
        return listOf(
            "immersiveFullscreen=${norm.immersiveFullscreen}",
            "sgsrEnabled=${norm.sgsrEnabled}",
            "interpEnabled=${norm.interpEnabled}",
            "surroundPreset=${norm.surroundPreset}",
            "reclineMode=${norm.reclineMode}",
            "gazeRecenterEnabled=${norm.gazeRecenterEnabled}",
            "preparedLocalFiles=$encodedFiles",
            "resumePositionsMs=$encodedResume",
        ).joinToString("\n")
    }

    companion object {
        const val PREFS_NAME = "chaos_vr_prefs"
        const val PREF_KEY_CINEMA_STATE = "cinema_prefs_v1"
        const val MAX_RESUME_ENTRIES = 24
        const val RESUME_COMPLETION_THRESHOLD_MS = 5_000L
        const val SCRUBBER_MAX = 1000

        fun formatTimelineLabel(positionMs: Long, durationMs: Long): String {
            if (durationMs <= 0L) return "${formatTimeMs(positionMs)} / --:--"
            val clamped = positionMs.coerceIn(0L, durationMs)
            return "${formatTimeMs(clamped)} / ${formatTimeMs(durationMs)}"
        }

        fun positionToProgress(positionMs: Long, durationMs: Long, maxProgress: Int = SCRUBBER_MAX): Int {
            if (durationMs <= 0L || maxProgress <= 0) return 0
            val clamped = positionMs.coerceIn(0L, durationMs)
            return ((clamped.toDouble() / durationMs.toDouble()) * maxProgress.toDouble())
                .toInt()
                .coerceIn(0, maxProgress)
        }

        fun progressToSeekMs(progress: Int, durationMs: Long, maxProgress: Int = SCRUBBER_MAX): Long {
            if (durationMs <= 0L || maxProgress <= 0) return 0L
            val clamped = progress.coerceIn(0, maxProgress)
            return ((clamped.toDouble() / maxProgress.toDouble()) * durationMs.toDouble())
                .toLong()
                .coerceIn(0L, durationMs)
        }

        fun normalizeKey(raw: String?): String? {
            val cleaned = raw?.trim()?.substringAfterLast('/')?.substringAfterLast('\\')
            return cleaned?.takeIf { it.isNotEmpty() }
        }

        fun formatTimeMs(ms: Long): String {
            val totalSec = (ms.coerceAtLeast(0L) / 1000L)
            val h = totalSec / 3600L
            val m = (totalSec % 3600L) / 60L
            val s = totalSec % 60L
            return if (h > 0L) {
                String.format("%d:%02d:%02d", h, m, s)
            } else {
                String.format("%d:%02d", m, s)
            }
        }

        private fun trimLru(map: LinkedHashMap<String, Long>) {
            val it = map.entries.iterator()
            while (map.size > MAX_RESUME_ENTRIES && it.hasNext()) {
                it.next()
                it.remove()
            }
        }

        private fun normalizeResumeMap(raw: Map<String, Long>): LinkedHashMap<String, Long> {
            val out = LinkedHashMap<String, Long>()
            for ((k, v) in raw) {
                val normKey = normalizeKey(k) ?: continue
                if (v <= 0L) continue
                out.remove(normKey)
                out[normKey] = v
            }
            trimLru(out)
            return out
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
            val resumes = LinkedHashMap<String, Long>()
            for (tok in kv["resumePositionsMs"].orEmpty().split(',')) {
                val t = tok.trim()
                if (t.isEmpty()) continue
                val sep = t.lastIndexOf(':')
                if (sep <= 0 || sep >= t.lastIndex) continue
                val rawKey = t.substring(0, sep)
                val rawVal = t.substring(sep + 1).trim()
                val parsedPos = rawVal.toLongOrNull() ?: continue
                if (parsedPos <= 0L) continue
                val decodedKey = try {
                    normalizeKey(URLDecoder.decode(rawKey, "UTF-8"))
                } catch (_: Throwable) {
                    null
                } ?: continue
                resumes.remove(decodedKey)
                resumes[decodedKey] = parsedPos
            }
            trimLru(resumes)
            return CinemaPreferencesState(
                immersiveFullscreen = kv["immersiveFullscreen"]?.toBooleanStrictOrNull() ?: false,
                sgsrEnabled = kv["sgsrEnabled"]?.toBooleanStrictOrNull() ?: true,
                interpEnabled = kv["interpEnabled"]?.toBooleanStrictOrNull() ?: true,
                surroundPreset = (kv["surroundPreset"]?.toIntOrNull() ?: 1).coerceIn(0, 2),
                reclineMode = kv["reclineMode"]?.toBooleanStrictOrNull() ?: false,
                gazeRecenterEnabled = kv["gazeRecenterEnabled"]?.toBooleanStrictOrNull() ?: false,
                preparedLocalFiles = prepared,
                resumePositionsMs = resumes,
            )
        }
    }
}
