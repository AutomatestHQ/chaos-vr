// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CinemaMediaIntentAndFormatDetectorTest {

    @Test
    fun acceptsMultiDotOctetStreamMkvAndRejectsUnsupportedOrQueryInjected() {
        assertTrue(
            CinemaMediaIntentAndFormatDetector.isSupportedOpenWithCandidate(
                "/Movies/Batman.V.Superman.2016.1080p.AAC5.1-[YTS.MX].mkv",
                "application/octet-stream",
            ),
        )
        assertTrue(
            CinemaMediaIntentAndFormatDetector.isSupportedOpenWithCandidate(
                "content://media/external/video/media/42",
                "video/mp4",
            ),
        )
        assertTrue(
            CinemaMediaIntentAndFormatDetector.isSupportedOpenWithCandidate(
                "content://doc/film.mkv",
                "application/x-matroska",
            ),
        )
        assertFalse(
            CinemaMediaIntentAndFormatDetector.isSupportedOpenWithCandidate(
                "https://evil.example/x?q=.mkv",
                "application/octet-stream",
            ),
        )
        assertFalse(
            CinemaMediaIntentAndFormatDetector.isSupportedOpenWithCandidate(
                "/Downloads/notes.pdf",
                "application/pdf",
            ),
        )
        assertFalse(
            CinemaMediaIntentAndFormatDetector.isSupportedOpenWithCandidate(
                "/Downloads/archive.bin",
                "application/octet-stream",
            ),
        )
    }

    @Test
    fun classifiesAllThreeTiersWithoutPortraitOr360pFalsePositives() {
        // Tier 1: Container EBML & MP4 st3d take precedence over misleading filenames
        assertEquals(
            CinemaMediaIntentAndFormatDetector.StereoLayout.MONO_2D,
            CinemaMediaIntentAndFormatDetector.classifyLayout("fake_vr180.mkv", 1920, 1080, matroskaStereoMode = 0),
        )
        assertEquals(
            CinemaMediaIntentAndFormatDetector.StereoLayout.SIDE_BY_SIDE_LR,
            CinemaMediaIntentAndFormatDetector.classifyLayout("a.mkv", 1920, 1080, matroskaStereoMode = 1),
        )
        assertEquals(
            CinemaMediaIntentAndFormatDetector.StereoLayout.VR180_SBS,
            CinemaMediaIntentAndFormatDetector.classifyLayout("a.mkv", 1920, 1080, matroskaStereoMode = 1, matroskaProjectionType = 1),
        )
        assertEquals(
            CinemaMediaIntentAndFormatDetector.StereoLayout.OVER_UNDER_RL,
            CinemaMediaIntentAndFormatDetector.classifyLayout("a.mkv", 1920, 1080, matroskaStereoMode = 2),
        )
        assertEquals(
            CinemaMediaIntentAndFormatDetector.StereoLayout.VR360_OU,
            CinemaMediaIntentAndFormatDetector.classifyLayout("a.mkv", 1920, 1080, matroskaStereoMode = 3, matroskaProjectionType = 1),
        )
        assertEquals(
            CinemaMediaIntentAndFormatDetector.StereoLayout.SIDE_BY_SIDE_RL,
            CinemaMediaIntentAndFormatDetector.classifyLayout("a.mkv", 1920, 1080, matroskaStereoMode = 11),
        )
        assertEquals(
            CinemaMediaIntentAndFormatDetector.StereoLayout.OVER_UNDER_LR,
            CinemaMediaIntentAndFormatDetector.classifyLayout("a.mp4", 1920, 1080, mp4St3d = 1),
        )
        assertEquals(
            CinemaMediaIntentAndFormatDetector.StereoLayout.VR360_OU,
            CinemaMediaIntentAndFormatDetector.classifyLayout("a.mp4", 1920, 1080, mp4St3d = 1, mp4Sv3dEquirect = true),
        )
        assertEquals(
            CinemaMediaIntentAndFormatDetector.StereoLayout.SIDE_BY_SIDE_LR,
            CinemaMediaIntentAndFormatDetector.classifyLayout("a.mp4", 1920, 1080, mp4St3d = 2),
        )
        assertEquals(
            CinemaMediaIntentAndFormatDetector.StereoLayout.VR180_SBS,
            CinemaMediaIntentAndFormatDetector.classifyLayout("a.mp4", 1920, 1080, mp4St3d = 3, mp4Sv3dEquirect = true),
        )
        assertEquals(
            CinemaMediaIntentAndFormatDetector.StereoLayout.VR360_MONO,
            CinemaMediaIntentAndFormatDetector.classifyLayout("ocean_360.mp4", 3840, 1920),
        )
        assertEquals(
            CinemaMediaIntentAndFormatDetector.StereoLayout.VR180_SBS,
            CinemaMediaIntentAndFormatDetector.classifyLayout("safari_vr180.mp4", 3840, 1920),
        )

        // Regression: 360p, 3600kbps, portrait 9:16 phone video (1080x1920), and plain "tab" stay MONO_2D
        assertEquals(
            CinemaMediaIntentAndFormatDetector.StereoLayout.MONO_2D,
            CinemaMediaIntentAndFormatDetector.classifyLayout("clip_360p_3600kbps.mp4", 640, 360),
        )
        assertEquals(
            CinemaMediaIntentAndFormatDetector.StereoLayout.MONO_2D,
            CinemaMediaIntentAndFormatDetector.classifyLayout("phone_vertical_reel.mp4", 1080, 1920),
        )
        assertEquals(
            CinemaMediaIntentAndFormatDetector.StereoLayout.MONO_2D,
            CinemaMediaIntentAndFormatDetector.classifyLayout("guitar_tab_lesson.mp4", 1920, 1080),
        )

        // Tier 2: Explicit stereo tokens & genuine 16:18 Full-OU (1920x2160)
        assertEquals(
            CinemaMediaIntentAndFormatDetector.StereoLayout.OVER_UNDER_LR,
            CinemaMediaIntentAndFormatDetector.classifyLayout("film.HOU.mkv", 1920, 1080),
        )
        assertEquals(
            CinemaMediaIntentAndFormatDetector.StereoLayout.OVER_UNDER_LR,
            CinemaMediaIntentAndFormatDetector.classifyLayout("tall_ou.mp4", 1920, 2160),
        )
        assertEquals(
            CinemaMediaIntentAndFormatDetector.StereoLayout.SIDE_BY_SIDE_LR,
            CinemaMediaIntentAndFormatDetector.classifyLayout("film.HSBS.mkv", 1920, 1080),
        )
        assertEquals(
            CinemaMediaIntentAndFormatDetector.StereoLayout.SIDE_BY_SIDE_LR,
            CinemaMediaIntentAndFormatDetector.classifyLayout("wide.mp4", 3840, 1080),
        )

        // Tier 3: Structural correlation fallback
        assertEquals(
            CinemaMediaIntentAndFormatDetector.StereoLayout.OVER_UNDER_LR,
            CinemaMediaIntentAndFormatDetector.classifyLayout("plain.mkv", 1920, 1080, topBottomCorrelation = 0.91f, leftRightCorrelation = 0.40f),
        )
        assertEquals(
            CinemaMediaIntentAndFormatDetector.StereoLayout.SIDE_BY_SIDE_LR,
            CinemaMediaIntentAndFormatDetector.classifyLayout("plain.mkv", 1920, 1080, topBottomCorrelation = 0.30f, leftRightCorrelation = 0.92f),
        )
        assertEquals(
            CinemaMediaIntentAndFormatDetector.StereoLayout.MONO_2D,
            CinemaMediaIntentAndFormatDetector.classifyLayout("Batman.V.Superman.2016.mkv", 1920, 1080),
        )
    }

    @Test
    fun buildsDirectCinemaLaunchPlanForWideAndNativeAspect() {
        val planWide = CinemaMediaIntentAndFormatDetector.buildDirectCinemaLaunchPlan(
            displayName = "Batman.V.Superman.2016.1080p.AAC5.1.mkv",
            width = 1920,
            height = 1080,
            audioChannelCount = 6,
            cropTopPx = 139,
            cropBottomPx = 941,
            preferRogOffload = true,
        )
        assertEquals(CinemaMediaIntentAndFormatDetector.StereoLayout.MONO_2D, planWide.detectedLayout)
        assertTrue(planWide.enableRealtime2dToOu3d)
        assertEquals(CinemaMediaIntentAndFormatDetector.FrameFillMode.SMART_SALIENCY_SAFE_FULL_FILL, planWide.frameFillMode)
        assertEquals(CinemaMediaIntentAndFormatDetector.UpscalerProfile.FSR1_EASU_RCAS_CINEMA, planWide.upscalerProfile)
        assertTrue(planWide.skipLobbyDirectToCinema)
        assertTrue(planWide.yawOnlyHorizonLockedRecenter)
        assertTrue(planWide.trueSurroundActive)
        assertEquals(8, planWide.virtualSpeakerChannels)
        assertEquals(0, planWide.cropRect.topPx % 2)
        assertEquals(0, planWide.cropRect.bottomPx % 2)
        assertEquals(14.5f, planWide.curvedScreenRadiusMeters, 0.01f)

        val planNative = CinemaMediaIntentAndFormatDetector.buildDirectCinemaLaunchPlan(
            displayName = "doc_16x9.mp4",
            width = 1920,
            height = 1080,
            audioChannelCount = 2,
            preferRogOffload = false,
        )
        assertEquals(CinemaMediaIntentAndFormatDetector.FrameFillMode.ANAMORPHIC_NATIVE_CURVE, planNative.frameFillMode)
        assertEquals(CinemaMediaIntentAndFormatDetector.UpscalerProfile.SGSR_V1_MOBILE_EDGE, planNative.upscalerProfile)
        assertFalse(planNative.trueSurroundActive)
        assertEquals(16.0f, planNative.curvedScreenRadiusMeters, 0.01f)
    }
}
