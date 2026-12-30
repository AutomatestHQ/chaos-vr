// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.media

import java.util.Locale

/**
 * Clean-room <50ms 3-tier video container/stereo classifier & Direct-to-Cinema launch planner.
 * Normalizes Matroska EBML StereoMode (0x53B8) and MP4 Spatial Media v2 (st3d/sv3d) into a single contract.
 */
object CinemaMediaIntentAndFormatDetector {

    enum class StereoLayout {
        MONO_2D,
        OVER_UNDER_LR,
        OVER_UNDER_RL,
        SIDE_BY_SIDE_LR,
        SIDE_BY_SIDE_RL,
        VR180_SBS,
        VR360_MONO,
        VR360_OU,
    }

    enum class FrameFillMode {
        ANAMORPHIC_NATIVE_CURVE,
        SMART_SALIENCY_SAFE_FULL_FILL,
        AMBIENT_BLEEDING_CANVAS,
    }

    enum class UpscalerProfile {
        SGSR_V1_MOBILE_EDGE,
        FSR1_EASU_RCAS_CINEMA,
        ANIME4K_V4_CNN_S,
    }

    data class ActiveCropRect(
        val topPx: Int,
        val bottomPx: Int,
        val widthPx: Int,
        val sourceHeightPx: Int,
    ) {
        val activeHeightPx: Int get() = (bottomPx - topPx).coerceAtLeast(2)
        val activeAspectRatio: Float get() = widthPx.toFloat() / activeHeightPx.toFloat()
    }

    data class CinemaLaunchPlan(
        val detectedLayout: StereoLayout,
        val enableRealtime2dToOu3d: Boolean,
        val outputStereoFormat: String,
        val frameFillMode: FrameFillMode,
        val upscalerProfile: UpscalerProfile,
        val cropRect: ActiveCropRect,
        val skipLobbyDirectToCinema: Boolean,
        val yawOnlyHorizonLockedRecenter: Boolean,
        val curvedScreenRadiusMeters: Float,
        val trueSurroundActive: Boolean,
        val virtualSpeakerChannels: Int,
    )

    private val SUPPORTED_EXTENSIONS = setOf(".mkv", ".mp4", ".webm", ".avi", ".mov", ".m4v", ".ts")
    private val OU_TOKEN_RE = Regex("""(^|[._\-\s])(hou|htab|half-ou|full-ou|top-bottom|over-under|3d[-_.]?ou|3d[-_.]?tab)([._\-\s]|$)""")
    private val SBS_TOKEN_RE = Regex("""(^|[._\-\s])(hsbs|sbs|half-sbs|full-sbs|3d[-_.]?sbs)([._\-\s]|$)""")
    private val VR360_TOKEN_RE = Regex("""(^|[._\-\s])(vr360|360vr|360deg|360)([._\-\s]|$)""")
    private val VR180_TOKEN_RE = Regex("""(^|[._\-\s])(vr180|180vr|180_3d)([._\-\s]|$)""")

    fun isSupportedOpenWithCandidate(uriPath: String, mimeType: String?): Boolean {
        val normMime = (mimeType ?: "").trim().lowercase(Locale.ROOT)
        // Strip query/fragment before checking file extension so URLs like https://evil/x?q=.mkv fail closed.
        val pathOnly = uriPath.trim().substringBefore('?').substringBefore('#').lowercase(Locale.ROOT)
        if (normMime.startsWith("video/") || normMime == "application/x-matroska") {
            return true
        }
        return (normMime.isEmpty() || normMime == "application/octet-stream") &&
            SUPPORTED_EXTENSIONS.any { pathOnly.endsWith(it) }
    }

    fun classifyLayout(
        displayName: String,
        width: Int,
        height: Int,
        matroskaStereoMode: Int = -1,
        matroskaProjectionType: Int = 0,
        mp4St3d: Int = -1,
        mp4Sv3dEquirect: Boolean = false,
        topBottomCorrelation: Float = 0.0f,
        leftRightCorrelation: Float = 0.0f,
    ): StereoLayout {
        val lower = displayName.lowercase(Locale.ROOT)
        val isSpherical = matroskaProjectionType == 1 || mp4Sv3dEquirect || VR360_TOKEN_RE.containsMatchIn(lower)

        // Tier 1: Container EBML 0x53B8 & MP4 Spatial Media v2 st3d (0..3) take highest precedence
        when (matroskaStereoMode) {
            0 -> return if (isSpherical) StereoLayout.VR360_MONO else StereoLayout.MONO_2D
            1 -> return if (isSpherical) StereoLayout.VR180_SBS else StereoLayout.SIDE_BY_SIDE_LR
            2 -> return if (isSpherical) StereoLayout.VR360_OU else StereoLayout.OVER_UNDER_RL
            3 -> return if (isSpherical) StereoLayout.VR360_OU else StereoLayout.OVER_UNDER_LR
            11 -> return StereoLayout.SIDE_BY_SIDE_RL
        }
        when (mp4St3d) {
            0 -> return if (isSpherical) StereoLayout.VR360_MONO else StereoLayout.MONO_2D
            1 -> return if (isSpherical) StereoLayout.VR360_OU else StereoLayout.OVER_UNDER_LR
            2 -> return if (isSpherical) StereoLayout.VR180_SBS else StereoLayout.SIDE_BY_SIDE_LR
            3 -> return if (isSpherical) StereoLayout.VR180_SBS else StereoLayout.SIDE_BY_SIDE_LR
        }

        // Tier 2: Explicit VR180 / VR360 / stereo filename tokens & full-stacked stereo aspect heuristics
        if (VR180_TOKEN_RE.containsMatchIn(lower)) return StereoLayout.VR180_SBS
        if (isSpherical) return StereoLayout.VR360_MONO

        // Avoid misclassifying portrait 9:16 phone videos (e.g. 1080x1920, aspect 0.5625) as Full-OU:
        // Full-OU 16:9 stacked frames are ~1920x2160 (aspect ~0.889) or 3840x4320 (width >= 1280, ratio in 0.80..1.05).
        val ratio = if (height > 0 && width > 0) width.toFloat() / height.toFloat() else 0.0f
        val isFullOuStackedGeometry = width >= 1280 && height >= 1440 && ratio in 0.80f..1.05f
        if (OU_TOKEN_RE.containsMatchIn(lower) || isFullOuStackedGeometry) {
            return StereoLayout.OVER_UNDER_LR
        }
        if (SBS_TOKEN_RE.containsMatchIn(lower) || (height > 0 && ratio >= 3.1f)) {
            return StereoLayout.SIDE_BY_SIDE_LR
        }

        // Tier 3: First-frame structural half-correlation fallback for stripped-metadata 3D rips
        if (topBottomCorrelation.isFinite() && leftRightCorrelation.isFinite()) {
            if (topBottomCorrelation >= 0.86f && topBottomCorrelation > leftRightCorrelation + 0.12f) {
                return StereoLayout.OVER_UNDER_LR
            }
            if (leftRightCorrelation >= 0.86f && leftRightCorrelation > topBottomCorrelation + 0.12f) {
                return StereoLayout.SIDE_BY_SIDE_LR
            }
        }
        return StereoLayout.MONO_2D
    }

    fun buildDirectCinemaLaunchPlan(
        displayName: String,
        width: Int,
        height: Int,
        audioChannelCount: Int,
        cropTopPx: Int = 0,
        cropBottomPx: Int = height,
        matroskaStereoMode: Int = -1,
        mp4St3d: Int = -1,
        preferRogOffload: Boolean = false,
    ): CinemaLaunchPlan {
        val safeHeight = height.coerceAtLeast(2)
        val safeWidth = width.coerceAtLeast(2)
        val safeTop = ((cropTopPx.coerceIn(0, safeHeight - 2)) / 2) * 2
        val safeBottom = (((cropBottomPx.coerceIn(safeTop + 2, safeHeight)) + 1) / 2) * 2
        val crop = ActiveCropRect(safeTop, safeBottom.coerceAtMost(safeHeight), safeWidth, safeHeight)
        val layout = classifyLayout(
            displayName = displayName,
            width = safeWidth,
            height = safeHeight,
            matroskaStereoMode = matroskaStereoMode,
            mp4St3d = mp4St3d,
        )
        val convert2dToOu3d = (layout == StereoLayout.MONO_2D)
        val fillMode = if (crop.activeAspectRatio >= 2.20f) {
            FrameFillMode.SMART_SALIENCY_SAFE_FULL_FILL
        } else {
            FrameFillMode.ANAMORPHIC_NATIVE_CURVE
        }
        val radiusM = if (crop.activeAspectRatio >= 2.20f) 14.5f else 16.0f
        val upscaler = if (preferRogOffload) {
            UpscalerProfile.FSR1_EASU_RCAS_CINEMA
        } else {
            UpscalerProfile.SGSR_V1_MOBILE_EDGE
        }
        return CinemaLaunchPlan(
            detectedLayout = layout,
            enableRealtime2dToOu3d = convert2dToOu3d,
            outputStereoFormat = "OVER_UNDER_3D_SEAM_CLAMPED",
            frameFillMode = fillMode,
            upscalerProfile = upscaler,
            cropRect = crop,
            skipLobbyDirectToCinema = true,
            yawOnlyHorizonLockedRecenter = true,
            curvedScreenRadiusMeters = radiusM,
            trueSurroundActive = audioChannelCount >= 6,
            virtualSpeakerChannels = 8,
        )
    }
}
