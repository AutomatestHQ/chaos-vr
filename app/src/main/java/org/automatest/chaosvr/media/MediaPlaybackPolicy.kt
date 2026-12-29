// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.media

import java.net.URLDecoder
import java.util.Locale

enum class PlaybackStreamMode(val queryValue: String) {
    DIRECT("direct"),
    REMUX("remux"),
    TRANSCODE("transcode"),
    ;

    companion object {
        fun fromRaw(raw: String?): PlaybackStreamMode {
            val norm = raw?.trim()?.lowercase(Locale.ROOT).orEmpty()
            return entries.firstOrNull { it.queryValue == norm } ?: DIRECT
        }
    }
}

data class CompanionTrackInfo(
    val index: Int,
    val codec: String = "",
    val channels: Int = 2,
    val language: String = "",
    val title: String = "",
    val isDefault: Boolean = false,
) {
    fun displayLabel(): String {
        val base = title.trim().ifEmpty {
            language.trim().uppercase(Locale.ROOT).ifEmpty { "Track ${index + 1}" }
        }
        val ch = if (channels > 0) " ${channels}ch" else ""
        val c = codec.trim().uppercase(Locale.ROOT).let { if (it.isNotEmpty()) " $it" else "" }
        return "$base$c$ch".trim()
    }
}

data class CompanionSubtitleTrackInfo(
    val id: String,
    val index: Int? = null,
    val codec: String = "",
    val language: String = "",
    val title: String = "",
    val isSidecar: Boolean = false,
    val fetchPath: String = "",
) {
    fun displayLabel(): String {
        val base = title.trim().ifEmpty {
            language.trim().uppercase(Locale.ROOT).ifEmpty { "Sub" }
        }
        val src = if (isSidecar) " (file)" else ""
        return "$base$src".trim()
    }
}

data class CompanionChapterInfo(
    val id: String,
    val title: String,
    val startMs: Long,
    val endMs: Long,
)

data class HdrPlaybackPolicy(
    val isHdr: Boolean,
    val useDeviceToneMap: Boolean,
    val requireCompanionToneMap: Boolean,
    val targetColorTransfer: String,
)

data class ScreenAspectFit(
    val scaleX: Float,
    val scaleY: Float,
    val effectiveRotationDeg: Int,
    val effectiveWidth: Int,
    val effectiveHeight: Int,
)

/**
 * Pure-JVM policy engine for universal playback fallback, portrait/manual video rotation,
 * HDR->SDR tone-mapping selection, chapter stepping, and RTL-safe subtitle display.
 */
object MediaPlaybackPolicy {
    const val MIN_ASPECT = 0.35f
    const val MAX_ASPECT = 3.0f
    const val DEFAULT_SCREEN_ASPECT = 16f / 9f
    const val THEATER_SCREEN_ASPECT = 1.99f
    const val FULLSCREEN_SCREEN_ASPECT = 1.87f
    const val MAX_SUBTITLE_DISPLAY_CHARS = 220
    const val MAX_FALLBACK_ATTEMPTS = 3
    private const val MAX_START_SECONDS = 604800.0
    private const val CHAPTER_REWIND_THRESHOLD_MS = 3_000L
    private val ALLOWED_STREAM_QUERY_KEYS = setOf("mode", "audio", "start", "tonemap", "encoder")
    private val SIDECAR_REF_RE = Regex("^sidecar-[0-9]{1,6}$")
    private val SAFE_QUERY_VALUE_RE = Regex("^[A-Za-z0-9_.-]{1,24}$")

    fun fallbackModeAfterError(
        current: PlaybackStreamMode,
        attemptIndex: Int,
        maxAttempts: Int = MAX_FALLBACK_ATTEMPTS,
    ): PlaybackStreamMode? {
        if (attemptIndex + 1 >= maxAttempts.coerceIn(1, MAX_FALLBACK_ATTEMPTS)) return null
        return when (current) {
            PlaybackStreamMode.DIRECT -> PlaybackStreamMode.REMUX
            PlaybackStreamMode.REMUX -> PlaybackStreamMode.TRANSCODE
            PlaybackStreamMode.TRANSCODE -> null
        }
    }

    fun resolveHdrPolicy(
        apiLevel: Int,
        hdrFormat: String?,
        codec: String? = null,
    ): HdrPlaybackPolicy {
        val normHdr = hdrFormat?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val normCodec = codec?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val isDolbyVision = normHdr == "dolby_vision" ||
            normHdr == "dovi" ||
            normCodec.startsWith("dvhe") ||
            normCodec.startsWith("dvh1") ||
            normCodec.startsWith("dav1") ||
            normCodec.startsWith("dva1") ||
            normCodec.startsWith("dvav")
        val isHdr = isDolbyVision || UniversalMediaFormatRegistry.needsHdrToSdrToneMap(normHdr, normCodec)
        if (!isHdr) {
            return HdrPlaybackPolicy(
                isHdr = false,
                useDeviceToneMap = false,
                requireCompanionToneMap = false,
                targetColorTransfer = "sdr",
            )
        }
        return HdrPlaybackPolicy(
            isHdr = true,
            useDeviceToneMap = false,
            requireCompanionToneMap = true,
            targetColorTransfer = "sdr_companion",
        )
    }

    fun initialStreamMode(
        recommendedMode: String?,
        hdrPolicy: HdrPlaybackPolicy,
    ): PlaybackStreamMode {
        val rec = PlaybackStreamMode.fromRaw(recommendedMode)
        if (hdrPolicy.requireCompanionToneMap) return PlaybackStreamMode.TRANSCODE
        return rec
    }

    fun isValidRemoteStreamPath(path: String): Boolean {
        if (path.isEmpty() || path != path.trim()) return false
        if (path.contains('\\') || path.contains('#') || path.any { it.code < 32 || it.code in 0x7F..0x9F }) {
            return false
        }
        val pathOnly = path.substringBefore('?')
        val hasQuery = '?' in path
        val query = if (hasQuery) path.substringAfter('?') else ""
        if (pathOnly.startsWith("/api/v1/media/")) {
            if (hasQuery) return false
        } else if (pathOnly.startsWith("/api/v1/stream/")) {
            if (hasQuery && (query.isEmpty() || !isValidStreamQuery(query))) return false
        } else {
            return false
        }
        val decoded = try {
            URLDecoder.decode(pathOnly, "UTF-8")
        } catch (_: Throwable) {
            return false
        }
        if (decoded.contains("..") || decoded.contains('\\') || decoded.contains('%') ||
            decoded.any { it.code < 32 || it.code in 0x7F..0x9F }
        ) {
            return false
        }
        val rest = when {
            decoded.startsWith("/api/v1/stream/") -> decoded.removePrefix("/api/v1/stream/")
            decoded.startsWith("/api/v1/media/") -> decoded.removePrefix("/api/v1/media/")
            else -> return false
        }
        val parts = rest.split('/')
        return parts.size == 2 &&
            (parts[0] == "movies" || parts[0] == "experiences") &&
            parts[1].isNotBlank() &&
            !parts[1].startsWith('.')
    }

    private fun isValidStreamQuery(query: String): Boolean {
        for (pair in query.split('&')) {
            val eq = pair.indexOf('=')
            if (eq <= 0 || eq >= pair.length - 1) return false
            val key = pair.substring(0, eq)
            val value = pair.substring(eq + 1)
            if (key !in ALLOWED_STREAM_QUERY_KEYS) return false
            if (!SAFE_QUERY_VALUE_RE.matches(value) || value.contains("..")) return false
        }
        return true
    }

    fun isValidRemoteSubtitlePath(path: String): Boolean {
        if (path.isEmpty() || path != path.trim()) return false
        if (!path.startsWith("/api/v1/subtitle/")) return false
        if (path.contains('?') || path.contains('#') || path.contains('\\') ||
            path.contains("..") || path.any { it.code < 32 || it.code in 0x7F..0x9F }
        ) {
            return false
        }
        val decoded = try {
            URLDecoder.decode(path, "UTF-8")
        } catch (_: Throwable) {
            return false
        }
        if (!decoded.startsWith("/api/v1/subtitle/") || decoded.contains('%') ||
            decoded.contains('?') || decoded.contains('#') || decoded.contains('\\') ||
            decoded.contains("..") || decoded.any { it.code < 32 || it.code in 0x7F..0x9F }
        ) {
            return false
        }
        val parts = decoded.removePrefix("/api/v1/subtitle/").split('/')
        return parts.size == 3 &&
            (parts[0] == "movies" || parts[0] == "experiences") &&
            parts[1].isNotBlank() &&
            !parts[1].startsWith('.') &&
            parts[2].isNotBlank() &&
            (parts[2].length <= 6 && parts[2].all { it in '0'..'9' } || SIDECAR_REF_RE.matches(parts[2]))
    }

    fun buildStreamRequestPath(
        directPath: String,
        mode: PlaybackStreamMode,
        startPositionMs: Long = 0L,
        audioTrackIndex: Int = 0,
        remuxPath: String = "",
        transcodePath: String = "",
    ): String {
        val chosen = when (mode) {
            PlaybackStreamMode.DIRECT -> directPath
            PlaybackStreamMode.REMUX -> remuxPath.ifBlank { deriveStreamPath(directPath, PlaybackStreamMode.REMUX) }
            PlaybackStreamMode.TRANSCODE -> transcodePath.ifBlank { deriveStreamPath(directPath, PlaybackStreamMode.TRANSCODE) }
        }
        require(isValidRemoteStreamPath(chosen)) { "Invalid stream path" }
        if (mode == PlaybackStreamMode.DIRECT) return chosen

        val basePath = chosen.substringBefore('?')
        val startSec = (startPositionMs.coerceAtLeast(0L) / 1000.0).coerceIn(0.0, MAX_START_SECONDS)
        val safeAudio = audioTrackIndex.coerceIn(0, 63)
        val params = mutableListOf("mode=${mode.queryValue}")
        if (safeAudio > 0) params += "audio=$safeAudio"
        if (startSec >= 0.5) params += String.format(Locale.US, "start=%.2f", startSec)
        return "$basePath?${params.joinToString("&")}"
    }

    private fun deriveStreamPath(directPath: String, mode: PlaybackStreamMode): String {
        val pathOnly = directPath.substringBefore('?')
        val converted = if (pathOnly.startsWith("/api/v1/media/")) {
            "/api/v1/stream/" + pathOnly.removePrefix("/api/v1/media/")
        } else {
            pathOnly
        }
        return "$converted?mode=${mode.queryValue}"
    }

    fun computeScreenAspectFit(
        videoWidth: Int,
        videoHeight: Int,
        metadataRotationDeg: Int,
        manualRotationDeg: Int,
        screenAspect: Float = DEFAULT_SCREEN_ASPECT,
        stereoMode: CinemaStereoMode = CinemaStereoMode.FLAT_2D,
    ): ScreenAspectFit {
        val rot = UniversalMediaFormatRegistry.normalizeRotationDeg(metadataRotationDeg + manualRotationDeg)
        if (videoWidth <= 0 || videoHeight <= 0) {
            return ScreenAspectFit(1f, 1f, rot, 0, 0)
        }
        // Rotate to display orientation first, then halve packed Full-SBS / Full-OU dimensions
        // to match ChaosVrGlRenderer's display-space eye split before buffer UV rotation.
        val (rotW, rotH) = UniversalMediaFormatRegistry.effectiveDisplaySize(videoWidth, videoHeight, rot)
        val effW = when (stereoMode) {
            CinemaStereoMode.FULL_SBS, CinemaStereoMode.VR180_SBS, CinemaStereoMode.VR360_SBS ->
                (rotW / 2).coerceAtLeast(1)
            else -> rotW
        }
        val effH = when (stereoMode) {
            CinemaStereoMode.FULL_OU, CinemaStereoMode.VR360_OU ->
                (rotH / 2).coerceAtLeast(1)
            else -> rotH
        }
        val safeScreen = if (screenAspect.isFinite() && screenAspect > 0f) screenAspect else DEFAULT_SCREEN_ASPECT
        val videoAspect = (effW.toFloat() / effH.toFloat().coerceAtLeast(1f)).coerceIn(MIN_ASPECT, MAX_ASPECT)
        val scaleX: Float
        val scaleY: Float
        if (videoAspect < safeScreen) {
            scaleX = (videoAspect / safeScreen).coerceIn(0.20f, 1f)
            scaleY = 1f
        } else {
            scaleX = 1f
            scaleY = (safeScreen / videoAspect).coerceIn(0.25f, 1f)
        }
        return ScreenAspectFit(scaleX, scaleY, rot, effW, effH)
    }

    fun nextChapterStartMs(chapters: List<CompanionChapterInfo>, currentPositionMs: Long): Long? {
        if (chapters.isEmpty()) return null
        val sorted = chapters.distinctBy { it.startMs }.sortedBy { it.startMs }
        return sorted.firstOrNull { it.startMs > currentPositionMs + 500L }?.startMs
    }

    fun prevChapterStartMs(chapters: List<CompanionChapterInfo>, currentPositionMs: Long): Long? {
        if (chapters.isEmpty()) return null
        val sorted = chapters.distinctBy { it.startMs }.sortedBy { it.startMs }
        val activeIdx = sorted.indexOfLast { it.startMs <= currentPositionMs }
        if (activeIdx <= 0) return sorted.first().startMs.coerceAtLeast(0L)
        val active = sorted[activeIdx]
        return if (currentPositionMs - active.startMs > CHAPTER_REWIND_THRESHOLD_MS) {
            active.startMs.coerceAtLeast(0L)
        } else {
            sorted[activeIdx - 1].startMs.coerceAtLeast(0L)
        }
    }

    fun containsRtlArabic(text: String): Boolean = text.any { ch ->
        val code = ch.code
        code in 0x0590..0x08FF || code in 0xFB1D..0xFDFF || code in 0xFE70..0xFEFC
    }

    fun formatSubtitleDisplay(cue: SubtitleCue?): String {
        if (cue == null) return ""
        val sanitized = buildString(cue.text.length.coerceAtMost(MAX_SUBTITLE_DISPLAY_CHARS)) {
            for (ch in cue.text) {
                if (ch == '\n' || ch.code >= 32) {
                    if (ch.code !in 0x7F..0x9F && ch != '\u202A' && ch != '\u202B' &&
                        ch != '\u202C' && ch != '\u202D' && ch != '\u202E' &&
                        ch != '\u2066' && ch != '\u2067' && ch != '\u2068' && ch != '\u2069'
                    ) {
                        append(ch)
                    }
                }
                if (length >= MAX_SUBTITLE_DISPLAY_CHARS) break
            }
        }.trim()
        return sanitized
    }

    const val MAX_COMFORT_PARALLAX_NORM: Float = 0.018f

    /**
     * Pure-JVM mirror of ChaosVrGlRenderer's CINEMA_SCREEN_FRAG UV rotation and stereo
     * disparity pipeline. Guarantees that SBS/OU eye splits and 2D->3D DIBR shifts happen in
     * display space BEFORE buffer-space rotation, enforcing zero vertical retinal disparity
     * across 0/90/180/270 deg rotated videos and strict <= 1.5 deg comfort parallax bounds.
     */
    fun applyRotationDegUv(u: Float, v: Float, rotationDeg: Int): Pair<Float, Float> {
        val su = u.coerceIn(0f, 1f)
        val sv = v.coerceIn(0f, 1f)
        return when (UniversalMediaFormatRegistry.normalizeRotationDeg(rotationDeg)) {
            90 -> (1f - sv) to su
            180 -> (1f - su) to (1f - sv)
            270 -> sv to (1f - su)
            else -> su to sv
        }
    }

    fun invertRotationDegUv(bufU: Float, bufV: Float, rotationDeg: Int): Pair<Float, Float> {
        val rot = UniversalMediaFormatRegistry.normalizeRotationDeg(rotationDeg)
        return applyRotationDegUv(bufU, bufV, (360 - rot) % 360)
    }

    fun mapStereoEyeBufferUv(
        fitU: Float,
        fitV: Float,
        stereoMode: CinemaStereoMode,
        eyeSign: Float,
        rotationDeg: Int,
        parallaxNorm: Float = 0.012f,
        depthProxy: Float = 0.75f,
    ): Pair<Float, Float> {
        val u = fitU.coerceIn(0f, 1f)
        val v = fitV.coerceIn(0f, 1f)
        val clampedParallax = if (parallaxNorm.isFinite()) {
            parallaxNorm.coerceIn(0f, MAX_COMFORT_PARALLAX_NORM)
        } else {
            0f
        }
        val clampedDepth = if (depthProxy.isFinite()) depthProxy.coerceIn(0f, 1f) else 0.5f
        val eyeUv: Pair<Float, Float> = when (stereoMode) {
            CinemaStereoMode.FULL_SBS,
            CinemaStereoMode.HALF_SBS,
            CinemaStereoMode.VR180_SBS,
            CinemaStereoMode.VR360_SBS,
            -> if (eyeSign > 0.5f) (0.5f + u * 0.5f) to v else (u * 0.5f) to v
            CinemaStereoMode.FULL_OU,
            CinemaStereoMode.HALF_OU,
            CinemaStereoMode.VR360_OU,
            -> if (eyeSign > 0.5f) u to (v * 0.5f) else u to (0.5f + v * 0.5f)
            CinemaStereoMode.REALTIME_2D_TO_3D -> {
                if (kotlin.math.abs(eyeSign) > 0.5f) {
                    val shift = eyeSign * clampedParallax * (clampedDepth - 0.35f)
                    (u - shift).coerceIn(0f, 1f) to v
                } else {
                    u to v
                }
            }
            CinemaStereoMode.ANAGLYPH_RC,
            CinemaStereoMode.VR360_MONO,
            CinemaStereoMode.FLAT_2D,
            -> u to v
        }
        return applyRotationDegUv(eyeUv.first, eyeUv.second, rotationDeg)
    }

    /**
     * Computes left-minus-right display-space disparity after round-tripping through buffer-space
     * rotation for a rotated 2D->3D frame. Vertical disparity (second) must always be 0.0f.
     */
    fun computeRotatedDibrDisplayDisparity(
        fitU: Float,
        fitV: Float,
        rotationDeg: Int,
        parallaxNorm: Float = 0.012f,
        depthProxy: Float = 0.75f,
    ): Pair<Float, Float> {
        val leftBuf = mapStereoEyeBufferUv(
            fitU, fitV, CinemaStereoMode.REALTIME_2D_TO_3D, -1f, rotationDeg, parallaxNorm, depthProxy,
        )
        val rightBuf = mapStereoEyeBufferUv(
            fitU, fitV, CinemaStereoMode.REALTIME_2D_TO_3D, +1f, rotationDeg, parallaxNorm, depthProxy,
        )
        val leftDisp = invertRotationDegUv(leftBuf.first, leftBuf.second, rotationDeg)
        val rightDisp = invertRotationDegUv(rightBuf.first, rightBuf.second, rotationDeg)
        return (leftDisp.first - rightDisp.first) to (leftDisp.second - rightDisp.second)
    }
}
