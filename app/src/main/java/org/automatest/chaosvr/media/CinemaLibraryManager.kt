// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.media

import java.io.File

enum class CinemaStereoMode(
    val label: String,
    val isSpherical: Boolean = false,
    val isHemisphere180: Boolean = false,
) {
    REALTIME_2D_TO_3D("2D->3D"),
    FULL_SBS("FULL-SBS"),
    HALF_SBS("HALF-SBS"),
    FULL_OU("FULL-OU"),
    HALF_OU("HALF-OU"),
    ANAGLYPH_RC("ANAGLYPH"),
    VR180_SBS("VR180-3D", isSpherical = true, isHemisphere180 = true),
    VR360_MONO("360°", isSpherical = true, isHemisphere180 = false),
    VR360_OU("360° 3D-OU", isSpherical = true, isHemisphere180 = false),
    VR360_SBS("360° 3D-SBS", isSpherical = true, isHemisphere180 = false),
    FLAT_2D("2D"),
}

data class LocalMovieItem(
    val title: String,
    val videoFile: File,
    val sidecarFile: File?,
    val detectedStereoMode: CinemaStereoMode,
    val sizeBytes: Long,
    val subtitleSidecars: List<File> = emptyList(),
)

/**
 * Pure JVM-testable offline movie and VR experience scanner targeting app-external storage
 * (zero READ_EXTERNAL_STORAGE / MANAGE_EXTERNAL_STORAGE permissions, 100% COPPA safe).
 */
object CinemaLibraryManager {
    val SUPPORTED_EXTENSIONS: Set<String> = UniversalMediaFormatRegistry.VIDEO_EXTENSIONS
    private val TEXT_SUBTITLE_EXTS: Set<String> = setOf("srt", "ass", "ssa", "vtt")

    fun detectStereoMode(fileName: String): CinemaStereoMode {
        val lower = fileName.lowercase()
        val has360 = lower.contains("360") || lower.contains("vr360")
        val has180 = lower.contains("vr180") || lower.contains("180x180") ||
            lower.contains(".180.") || lower.contains("_180_") || lower.contains("-180-")
        val hasHsbs = lower.contains("hsbs") || lower.contains("half-sbs") ||
            lower.contains("half_sbs") || lower.contains("h-sbs")
        val hasSbs = lower.contains("sbs") || lower.contains("3d-sbs")
        val hasHou = lower.contains("hou") || lower.contains("htb") ||
            lower.contains("half-ou") || lower.contains("half_ou") ||
            lower.contains("half-tb") || lower.contains("half_tb")
        val hasOu = lower.contains("over-under") || lower.contains("over_under") ||
            lower.contains("top-bottom") || lower.contains("top_bottom") ||
            lower.contains(".ou.") || lower.contains("_ou.") || lower.contains("-ou.") ||
            lower.contains(".tb.") || lower.contains("_tb.") || lower.contains("-tb.") ||
            lower.contains("3d-ou") || lower.contains("3d-tb")
        val hasAnaglyph = lower.contains("anaglyph") || lower.contains("red-cyan") || lower.contains("red_cyan")
        val hasFlat = lower.contains("flat2d") || lower.contains("flat-2d") ||
            lower.contains("2d-flat") || lower.contains("2d_flat")

        return when {
            has360 && hasSbs -> CinemaStereoMode.VR360_SBS
            has360 && (hasOu || hasHou) -> CinemaStereoMode.VR360_OU
            has360 -> CinemaStereoMode.VR360_MONO
            has180 -> CinemaStereoMode.VR180_SBS
            hasHsbs -> CinemaStereoMode.HALF_SBS
            hasSbs -> CinemaStereoMode.FULL_SBS
            hasHou -> CinemaStereoMode.HALF_OU
            hasOu -> CinemaStereoMode.FULL_OU
            hasAnaglyph -> CinemaStereoMode.ANAGLYPH_RC
            hasFlat -> CinemaStereoMode.FLAT_2D
            else -> CinemaStereoMode.REALTIME_2D_TO_3D
        }
    }

    fun scanMoviesDir(moviesDir: File?): List<LocalMovieItem> = scanVideoDir(moviesDir)

    fun scanExperiencesDir(experiencesDir: File?): List<LocalMovieItem> = scanVideoDir(experiencesDir)

    /**
     * Deletes abandoned `*.part` partial download files left behind by interrupted transfers.
     * Returns the number of `.part` files removed.
     */
    fun cleanupStalePartFiles(dir: File?): Int {
        if (dir == null || !dir.isDirectory) return 0
        val files = dir.listFiles() ?: return 0
        var removed = 0
        for (file in files) {
            if (file.isFile && file.name.endsWith(".part", ignoreCase = true) && file.delete()) {
                removed++
            }
        }
        return removed
    }

    private fun scanVideoDir(dir: File?): List<LocalMovieItem> {
        if (dir == null || !dir.isDirectory) return emptyList()
        val files = dir.listFiles() ?: return emptyList()
        val sidecarsByBase = files
            .filter { it.isFile && it.extension.equals("cvr3d", ignoreCase = true) }
            .associateBy { normalizeStem(it.nameWithoutExtension) }
        val subtitleFiles = files
            .filter { it.isFile && it.extension.lowercase() in TEXT_SUBTITLE_EXTS }
            .sortedBy { it.name.lowercase() }

        val videoFiles = files
            .filter { it.isFile && it.extension.lowercase() in SUPPORTED_EXTENSIONS }
            .sortedBy { it.name.lowercase() }
        val otherVideoStems = videoFiles
            .flatMap { listOf(it.nameWithoutExtension.lowercase(), normalizeStem(it.nameWithoutExtension).lowercase()) }
            .toSet()

        return videoFiles
            .map { video ->
                val baseKey = normalizeStem(video.nameWithoutExtension)
                val sidecar = sidecarsByBase[baseKey] ?: sidecarsByBase[video.nameWithoutExtension]
                val matchingSubs = findSubtitleSidecars(video, subtitleFiles, otherVideoStems)
                val cleanTitle = baseKey.replace('_', ' ').replace('-', ' ').replace('.', ' ')
                    .replace(Regex("\\s+"), " ").trim().ifEmpty { video.name }
                LocalMovieItem(
                    title = cleanTitle,
                    videoFile = video,
                    sidecarFile = sidecar,
                    detectedStereoMode = detectStereoMode(video.name),
                    sizeBytes = video.length(),
                    subtitleSidecars = matchingSubs,
                )
            }
    }

    fun findSubtitleSidecars(
        videoFile: File,
        candidateSubtitles: List<File>? = null,
        siblingVideoStems: Set<String>? = null,
    ): List<File> {
        val siblings = candidateSubtitles ?: (videoFile.parentFile?.listFiles()?.toList().orEmpty())
            .filter { it.isFile && it.extension.lowercase() in TEXT_SUBTITLE_EXTS }
            .sortedBy { it.name.lowercase() }
        val exactStem = videoFile.nameWithoutExtension.lowercase()
        val normStem = normalizeStem(videoFile.nameWithoutExtension).lowercase()
        val allVideoStems = siblingVideoStems ?: (videoFile.parentFile?.listFiles()?.toList().orEmpty())
            .filter { it.isFile && it.extension.lowercase() in SUPPORTED_EXTENSIONS }
            .flatMap { listOf(it.nameWithoutExtension.lowercase(), normalizeStem(it.nameWithoutExtension).lowercase()) }
            .toSet()
        val otherStems = allVideoStems.filter { it != exactStem && it != normStem && it.length > normStem.length }
        return siblings.filter { sub ->
            val subStem = sub.nameWithoutExtension.lowercase()
            val matchesThis = subStem == exactStem ||
                subStem == normStem ||
                subStem.startsWith("$exactStem.") ||
                subStem.startsWith("$normStem.")
            if (!matchesThis) return@filter false
            otherStems.none { other -> subStem == other || subStem.startsWith("$other.") }
        }
    }

    private fun normalizeStem(stem: String): String {
        var s = stem
        for (suffix in listOf(".360-sbs", ".360-ou", ".vr180-sbs", ".360", ".hsbs", ".sbs", "_sbs", "-sbs", ".hou", ".ou")) {
            if (s.endsWith(suffix, ignoreCase = true)) {
                s = s.dropLast(suffix.length)
                break
            }
        }
        return s
    }
}
