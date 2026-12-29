// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.media

enum class SubtitleFormat {
    SRT,
    VTT,
    ASS,
    UNKNOWN,
}

data class SubtitleCue(
    val startMs: Long,
    val endMs: Long,
    val text: String,
)

class SubtitleTrack(
    cues: List<SubtitleCue>,
    val format: SubtitleFormat,
    requestedDistanceM: Float = 3.0f,
) {
    val cues: List<SubtitleCue> = cues.sortedWith(compareBy<SubtitleCue>({ it.startMs }, { it.endMs }))
    private val maxEndPrefix: LongArray = LongArray(this.cues.size).also { prefix ->
        var runningMax = Long.MIN_VALUE
        for (i in this.cues.indices) {
            runningMax = maxOf(runningMax, this.cues[i].endMs)
            prefix[i] = runningMax
        }
    }

    var distanceM: Float = clampDistanceM(requestedDistanceM)
        private set

    fun setDistanceM(requestedDistanceM: Float) {
        distanceM = clampDistanceM(requestedDistanceM)
    }

    fun activeCueAt(positionMs: Long): SubtitleCue? {
        if (positionMs < 0L || cues.isEmpty()) return null
        var lo = 0
        var hi = cues.size - 1
        var idx = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (cues[mid].startMs <= positionMs) {
                idx = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        while (idx >= 0 && maxEndPrefix[idx] > positionMs) {
            val cue = cues[idx]
            if (positionMs in cue.startMs until cue.endMs) {
                return cue
            }
            idx -= 1
        }
        return null
    }

    companion object {
        fun clampDistanceM(requestedDistanceM: Float): Float {
            val finite = if (requestedDistanceM.isFinite()) requestedDistanceM else 0f
            return maxOf(CinemaPlayerController.MIN_SUBTITLE_DISTANCE_M, finite)
        }
    }
}

object SubtitleTrackEngine {
    const val MAX_RAW_SUBTITLE_CHARS = 8 * 1024 * 1024
    const val MAX_SUBTITLE_CUES = 50_000
    private const val MAX_HOURS = (Long.MAX_VALUE / 3_600_000L) - 1L

    private val ASS_OVERRIDE_RE = Regex("""\{[^{}]*\}""")
    private val HTML_TAG_RE = Regex("""</?[A-Za-z][A-Za-z0-9._-]*(?:\s[^<>]*)?>""")
    private val MULTI_BLANK_RE = Regex("""\n{2,}""")
    private val SRT_TIMING_RE = Regex(
        """^\s*(\d+):(\d{2}):(\d{2})[,.](\d{3})\s*-->\s*(\d+):(\d{2}):(\d{2})[,.](\d{3})(?:\s.*)?$""",
    )
    private val VTT_TIMING_RE = Regex(
        """^\s*(?:(\d+):)?(\d{2}):(\d{2})\.(\d{3})\s*-->\s*(?:(\d+):)?(\d{2}):(\d{2})\.(\d{3})(?:\s.*)?$""",
    )
    private val ASS_TIMING_RE = Regex(
        """^\s*(\d+):(\d{2}):(\d{2})[.](\d{1,3})\s*$""",
    )
    private val DEFAULT_ASS_COLUMNS = listOf(
        "Layer", "Start", "End", "Style", "Name", "MarginL", "MarginR", "MarginV", "Effect", "Text",
    )

    fun parse(
        raw: String,
        formatHint: SubtitleFormat = SubtitleFormat.UNKNOWN,
        distanceM: Float = 3.0f,
    ): SubtitleTrack {
        if (raw.isEmpty() || raw.length > MAX_RAW_SUBTITLE_CHARS) {
            return SubtitleTrack(emptyList(), formatHint, distanceM)
        }
        val normalized = raw
            .removePrefix("\uFEFF")
            .replace("\r\n", "\n")
            .replace('\r', '\n')
        val detected = if (formatHint != SubtitleFormat.UNKNOWN) formatHint else detectFormat(normalized)
        val cues = when (detected) {
            SubtitleFormat.SRT -> parseSrt(normalized)
            SubtitleFormat.VTT -> parseVtt(normalized)
            SubtitleFormat.ASS -> parseAss(normalized)
            SubtitleFormat.UNKNOWN -> emptyList()
        }
        return SubtitleTrack(cues, detected, distanceM)
    }

    private fun detectFormat(text: String): SubtitleFormat {
        val trimmed = text.trimStart()
        return when {
            trimmed.startsWith("WEBVTT") -> SubtitleFormat.VTT
            trimmed.contains("[Script Info]", ignoreCase = true) ||
                trimmed.contains("[Events]", ignoreCase = true) ||
                trimmed.contains("\nDialogue:") ||
                trimmed.startsWith("Dialogue:") -> SubtitleFormat.ASS
            trimmed.contains("-->") -> SubtitleFormat.SRT
            else -> SubtitleFormat.UNKNOWN
        }
    }

    private fun parseSrt(text: String): List<SubtitleCue> {
        val cues = mutableListOf<SubtitleCue>()
        for (block in MULTI_BLANK_RE.split(text.trim())) {
            if (cues.size >= MAX_SUBTITLE_CUES) break
            val lines = block.split('\n')
            if (lines.isEmpty()) continue
            var timingIdx = 0
            if (lines[0].trim().all { it in '0'..'9' } && lines.size > 1) {
                timingIdx = 1
            }
            val match = SRT_TIMING_RE.matchEntire(lines[timingIdx]) ?: continue
            val startMs = toMillis(match.groupValues[1], match.groupValues[2], match.groupValues[3], match.groupValues[4])
                ?: continue
            val endMs = toMillis(match.groupValues[5], match.groupValues[6], match.groupValues[7], match.groupValues[8])
                ?: continue
            if (startMs < 0L || endMs <= startMs) continue
            val cleaned = cleanCueText(lines.subList(timingIdx + 1, lines.size).joinToString("\n"))
            if (cleaned.isNotEmpty()) {
                cues.add(SubtitleCue(startMs, endMs, cleaned))
            }
        }
        return cues
    }

    private fun parseVtt(text: String): List<SubtitleCue> {
        val cues = mutableListOf<SubtitleCue>()
        val blocks = MULTI_BLANK_RE.split(text.trim())
        for ((index, block) in blocks.withIndex()) {
            if (cues.size >= MAX_SUBTITLE_CUES) break
            val lines = block.split('\n')
            if (lines.isEmpty()) continue
            val firstTrim = lines[0].trim()
            if (index == 0 && firstTrim.startsWith("WEBVTT")) continue
            if (
                firstTrim == "NOTE" || firstTrim.startsWith("NOTE ") || firstTrim.startsWith("NOTE\t") ||
                firstTrim == "STYLE" || firstTrim.startsWith("STYLE ") || firstTrim.startsWith("STYLE\t") ||
                firstTrim == "REGION" || firstTrim.startsWith("REGION ") || firstTrim.startsWith("REGION\t")
            ) continue

            val timingIdx = if (lines[0].contains("-->")) 0 else if (lines.size > 1 && lines[1].contains("-->")) 1 else continue
            val match = VTT_TIMING_RE.matchEntire(lines[timingIdx]) ?: continue
            val startMs = toMillis(
                match.groupValues[1].ifEmpty { "0" },
                match.groupValues[2],
                match.groupValues[3],
                match.groupValues[4],
            ) ?: continue
            val endMs = toMillis(
                match.groupValues[5].ifEmpty { "0" },
                match.groupValues[6],
                match.groupValues[7],
                match.groupValues[8],
            ) ?: continue
            if (startMs < 0L || endMs <= startMs) continue
            val cleaned = cleanCueText(lines.subList(timingIdx + 1, lines.size).joinToString("\n"))
            if (cleaned.isNotEmpty()) {
                cues.add(SubtitleCue(startMs, endMs, cleaned))
            }
        }
        return cues
    }

    private fun parseAss(text: String): List<SubtitleCue> {
        val cues = mutableListOf<SubtitleCue>()
        var inEvents = false
        var columns = DEFAULT_ASS_COLUMNS
        var sawSectionHeader = false
        for (rawLine in text.split('\n')) {
            if (cues.size >= MAX_SUBTITLE_CUES) break
            val line = rawLine.trim()
            if (line.startsWith("[") && line.endsWith("]")) {
                sawSectionHeader = true
                inEvents = line.equals("[Events]", ignoreCase = true)
                continue
            }
            if (sawSectionHeader && !inEvents) continue
            if (line.startsWith("Format:", ignoreCase = true)) {
                val parsed = line.substringAfter(':').split(',').map { it.trim() }.filter { it.isNotEmpty() }
                if (parsed.isNotEmpty()) columns = parsed
                continue
            }
            if (!line.startsWith("Dialogue:", ignoreCase = true)) continue
            val startIdx = columns.indexOfFirst { it.equals("Start", ignoreCase = true) }
            val endIdx = columns.indexOfFirst { it.equals("End", ignoreCase = true) }
            val textIdx = columns.indexOfFirst { it.equals("Text", ignoreCase = true) }
            if (startIdx < 0 || endIdx < 0 || textIdx < 0) continue
            val payload = line.substringAfter(':').trimStart()
            val fields = payload.split(',', limit = columns.size)
            if (fields.size <= maxOf(startIdx, endIdx, textIdx)) continue
            val startMs = parseAssTimestamp(fields[startIdx]) ?: continue
            val endMs = parseAssTimestamp(fields[endIdx]) ?: continue
            if (startMs < 0L || endMs <= startMs) continue
            val rawCue = fields[textIdx]
                .replace("\\N", "\n")
                .replace("\\n", "\n")
                .replace("\\h", " ")
            val cleaned = cleanCueText(rawCue)
            if (cleaned.isNotEmpty()) {
                cues.add(SubtitleCue(startMs, endMs, cleaned))
            }
        }
        return cues
    }

    private fun parseAssTimestamp(value: String): Long? {
        val m = ASS_TIMING_RE.matchEntire(value.trim()) ?: return null
        val fracRaw = m.groupValues[4]
        val millis = when (fracRaw.length) {
            1 -> fracRaw.padEnd(3, '0')
            2 -> "${fracRaw}0"
            else -> fracRaw.take(3)
        }
        return toMillis(m.groupValues[1], m.groupValues[2], m.groupValues[3], millis)
    }

    private fun toMillis(hStr: String, mStr: String, sStr: String, msStr: String): Long? {
        val h = hStr.toLongOrNull() ?: return null
        val m = mStr.toLongOrNull() ?: return null
        val s = sStr.toLongOrNull() ?: return null
        val ms = msStr.toLongOrNull() ?: return null
        if (h !in 0L..MAX_HOURS || m !in 0L..59L || s !in 0L..59L || ms !in 0L..999L) return null
        val total = ((h * 3600L) + (m * 60L) + s) * 1000L + ms
        return if (total >= 0L) total else null
    }

    private fun cleanCueText(raw: String): String {
        val stripped = raw
            .let { ASS_OVERRIDE_RE.replace(it, "") }
            .let { HTML_TAG_RE.replace(it, "") }
        return stripped
            .split('\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n")
    }
}
