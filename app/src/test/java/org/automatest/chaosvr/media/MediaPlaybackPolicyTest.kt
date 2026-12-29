// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.media

import org.automatest.chaosvr.ChaosVrSessionController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaPlaybackPolicyTest {
    @Test
    fun fallbackStateMachineProgressesDirectRemuxTranscodeAndStops() {
        assertEquals(PlaybackStreamMode.REMUX, MediaPlaybackPolicy.fallbackModeAfterError(PlaybackStreamMode.DIRECT, 0))
        assertEquals(PlaybackStreamMode.TRANSCODE, MediaPlaybackPolicy.fallbackModeAfterError(PlaybackStreamMode.REMUX, 1))
        assertNull(MediaPlaybackPolicy.fallbackModeAfterError(PlaybackStreamMode.TRANSCODE, 2))
        assertNull(MediaPlaybackPolicy.fallbackModeAfterError(PlaybackStreamMode.DIRECT, 2, maxAttempts = 3))
        assertNull(MediaPlaybackPolicy.fallbackModeAfterError(PlaybackStreamMode.DIRECT, 0, maxAttempts = 1))
        assertEquals(PlaybackStreamMode.DIRECT, PlaybackStreamMode.fromRaw("unknown"))
        assertEquals(PlaybackStreamMode.REMUX, PlaybackStreamMode.fromRaw(" REMUX "))
        assertEquals(PlaybackStreamMode.TRANSCODE, PlaybackStreamMode.fromRaw("transcode"))
    }

    @Test
    fun hdrPolicySelectsDeviceToneMapOnApi31AndCompanionOnLegacyOrDovi() {
        val sdr = MediaPlaybackPolicy.resolveHdrPolicy(apiLevel = 34, hdrFormat = "", codec = "h264")
        assertFalse(sdr.isHdr)
        assertFalse(sdr.useDeviceToneMap)
        assertFalse(sdr.requireCompanionToneMap)
        assertEquals("sdr", sdr.targetColorTransfer)
        assertEquals(PlaybackStreamMode.REMUX, MediaPlaybackPolicy.initialStreamMode("remux", sdr))

        val hdr10Api34 = MediaPlaybackPolicy.resolveHdrPolicy(apiLevel = 34, hdrFormat = "hdr10", codec = "hevc")
        assertTrue(hdr10Api34.isHdr)
        assertFalse(hdr10Api34.useDeviceToneMap)
        assertTrue(hdr10Api34.requireCompanionToneMap)
        assertEquals("sdr_companion", hdr10Api34.targetColorTransfer)
        assertEquals(PlaybackStreamMode.TRANSCODE, MediaPlaybackPolicy.initialStreamMode("direct", hdr10Api34))

        val hdr10Api29 = MediaPlaybackPolicy.resolveHdrPolicy(apiLevel = 29, hdrFormat = "smpte2084", codec = "hevc")
        assertTrue(hdr10Api29.isHdr)
        assertFalse(hdr10Api29.useDeviceToneMap)
        assertTrue(hdr10Api29.requireCompanionToneMap)
        assertEquals("sdr_companion", hdr10Api29.targetColorTransfer)
        assertEquals(PlaybackStreamMode.TRANSCODE, MediaPlaybackPolicy.initialStreamMode("direct", hdr10Api29))

        val dovi = MediaPlaybackPolicy.resolveHdrPolicy(apiLevel = 35, hdrFormat = "dolby_vision", codec = "dvh1")
        assertTrue(dovi.isHdr)
        assertTrue(dovi.requireCompanionToneMap)
        assertEquals(PlaybackStreamMode.TRANSCODE, MediaPlaybackPolicy.initialStreamMode("remux", dovi))
    }

    @Test
    fun validatesStreamAndSubtitlePathsAndBuildsSafeUrls() {
        assertTrue(MediaPlaybackPolicy.isValidRemoteStreamPath("/api/v1/media/movies/dune.mkv"))
        assertTrue(MediaPlaybackPolicy.isValidRemoteStreamPath("/api/v1/stream/experiences/ride.mp4?mode=remux"))
        assertTrue(MediaPlaybackPolicy.isValidRemoteStreamPath("/api/v1/stream/movies/a.mkv?mode=transcode&audio=1&start=5.5&tonemap=on"))
        assertFalse(MediaPlaybackPolicy.isValidRemoteStreamPath("/api/v1/media/movies/dune.mkv?mode=remux"))
        assertFalse(MediaPlaybackPolicy.isValidRemoteStreamPath("/api/v1/stream/movies/a.mkv?evil=1"))
        assertFalse(MediaPlaybackPolicy.isValidRemoteStreamPath("/api/v1/stream/movies/a.mkv?"))
        assertFalse(MediaPlaybackPolicy.isValidRemoteStreamPath("/api/v1/stream/movies/a.mkv?mode=.."))
        assertFalse(MediaPlaybackPolicy.isValidRemoteStreamPath("/api/v1/media/movies/dune\u0085.mkv"))
        assertFalse(MediaPlaybackPolicy.isValidRemoteStreamPath(" /api/v1/media/movies/dune.mkv"))
        assertFalse(MediaPlaybackPolicy.isValidRemoteStreamPath("/api/v1/media/movies/dune\u007F.mkv"))
        assertFalse(MediaPlaybackPolicy.isValidRemoteStreamPath(""))
        assertFalse(MediaPlaybackPolicy.isValidRemoteStreamPath("/api/v1/stream/movies/../secret.mkv"))
        assertFalse(MediaPlaybackPolicy.isValidRemoteStreamPath("/api/v1/stream/movies/%2e%2e/secret.mkv"))
        assertFalse(MediaPlaybackPolicy.isValidRemoteStreamPath("/api/v1/other/movies/a.mkv"))
        assertFalse(MediaPlaybackPolicy.isValidRemoteStreamPath("/api/v1/media/movies/.hidden.mkv"))
        assertFalse(MediaPlaybackPolicy.isValidRemoteStreamPath("/api/v1/media/movies/a.mkv\\x"))
        assertFalse(MediaPlaybackPolicy.isValidRemoteStreamPath("/api/v1/media/movies/a.mkv#frag"))
        assertFalse(MediaPlaybackPolicy.isValidRemoteStreamPath("/api/v1/media/movies/a\n.mkv"))

        assertTrue(MediaPlaybackPolicy.isValidRemoteSubtitlePath("/api/v1/subtitle/movies/dune.mkv/0"))
        assertTrue(MediaPlaybackPolicy.isValidRemoteSubtitlePath("/api/v1/subtitle/experiences/ride.mkv/sidecar-1"))
        assertFalse(MediaPlaybackPolicy.isValidRemoteSubtitlePath("/api/v1/subtitle/experiences/ride.mkv/sidecar-1234567"))
        assertFalse(MediaPlaybackPolicy.isValidRemoteSubtitlePath(" /api/v1/subtitle/movies/dune.mkv/0"))
        assertFalse(MediaPlaybackPolicy.isValidRemoteSubtitlePath("/api/v1/subtitle/movies/dune\u007F.mkv/0"))
        assertFalse(MediaPlaybackPolicy.isValidRemoteSubtitlePath("/api/v1/subtitle/movies/dune.mkv/0?x=1"))
        assertFalse(MediaPlaybackPolicy.isValidRemoteSubtitlePath("/api/v1/subtitle/movies/..%2Fetc/0"))
        assertFalse(MediaPlaybackPolicy.isValidRemoteSubtitlePath("/api/v1/subtitle/movies/dune.mkv/bad"))
        assertFalse(MediaPlaybackPolicy.isValidRemoteSubtitlePath("/api/v1/thumb/movies/dune.mkv"))

        assertEquals(
            "/api/v1/media/movies/dune.mkv",
            MediaPlaybackPolicy.buildStreamRequestPath("/api/v1/media/movies/dune.mkv", PlaybackStreamMode.DIRECT),
        )
        assertEquals(
            "/api/v1/stream/movies/dune.mkv?mode=remux&audio=2&start=12.50",
            MediaPlaybackPolicy.buildStreamRequestPath(
                "/api/v1/media/movies/dune.mkv",
                PlaybackStreamMode.REMUX,
                startPositionMs = 12_500L,
                audioTrackIndex = 2,
            ),
        )
        assertEquals(
            "/api/v1/stream/movies/dune.mkv?mode=transcode",
            MediaPlaybackPolicy.buildStreamRequestPath(
                "/api/v1/media/movies/dune.mkv",
                PlaybackStreamMode.TRANSCODE,
                startPositionMs = 0L,
                audioTrackIndex = 0,
                transcodePath = "/api/v1/stream/movies/dune.mkv?mode=transcode",
            ),
        )
    }

    @Test
    fun computesPortraitAndManualRotationAspectFitWithoutStretch() {
        val landscape = MediaPlaybackPolicy.computeScreenAspectFit(1920, 1080, 0, 0)
        assertEquals(1f, landscape.scaleX, 0.01f)
        assertEquals(1f, landscape.scaleY, 0.01f)
        assertEquals(0, landscape.effectiveRotationDeg)

        val portraitMeta = MediaPlaybackPolicy.computeScreenAspectFit(1920, 1080, 90, 0)
        assertEquals(90, portraitMeta.effectiveRotationDeg)
        assertEquals(1080, portraitMeta.effectiveWidth)
        assertEquals(1920, portraitMeta.effectiveHeight)
        assertTrue(portraitMeta.scaleX < 0.4f)
        assertEquals(1f, portraitMeta.scaleY, 0.01f)

        val manualFlip = MediaPlaybackPolicy.computeScreenAspectFit(1920, 1080, 90, 90)
        assertEquals(180, manualFlip.effectiveRotationDeg)
        assertEquals(1f, manualFlip.scaleX, 0.01f)

        val ultrawide = MediaPlaybackPolicy.computeScreenAspectFit(3840, 1200, 0, 0)
        assertEquals(1f, ultrawide.scaleX, 0.01f)
        assertTrue(ultrawide.scaleY < 0.7f)

        val empty = MediaPlaybackPolicy.computeScreenAspectFit(0, 0, 270, 90)
        assertEquals(1f, empty.scaleX, 0.01f)
        assertEquals(1f, empty.scaleY, 0.01f)
        assertEquals(0, empty.effectiveRotationDeg)

        val fullSbs = MediaPlaybackPolicy.computeScreenAspectFit(
            videoWidth = 3840,
            videoHeight = 1080,
            metadataRotationDeg = 0,
            manualRotationDeg = 0,
            screenAspect = MediaPlaybackPolicy.THEATER_SCREEN_ASPECT,
            stereoMode = CinemaStereoMode.FULL_SBS,
        )
        assertEquals(1920, fullSbs.effectiveWidth)
        assertEquals(1080, fullSbs.effectiveHeight)
        assertEquals(1f, fullSbs.scaleY, 0.01f)
        assertTrue(fullSbs.scaleX > 0.85f)

        val fullOu = MediaPlaybackPolicy.computeScreenAspectFit(
            videoWidth = 1920,
            videoHeight = 2160,
            metadataRotationDeg = 0,
            manualRotationDeg = 0,
            screenAspect = MediaPlaybackPolicy.FULLSCREEN_SCREEN_ASPECT,
            stereoMode = CinemaStereoMode.FULL_OU,
        )
        assertEquals(1920, fullOu.effectiveWidth)
        assertEquals(1080, fullOu.effectiveHeight)
        assertEquals(1f, fullOu.scaleY, 0.01f)
        assertTrue(fullOu.scaleX > 0.90f)
    }

    @Test
    fun chapterSteppingAndRtlSubtitleFormattingWorkCorrectly() {
        val chapters = listOf(
            CompanionChapterInfo("3", "Finale", 180_000L, 240_000L),
            CompanionChapterInfo("1", "Intro", 0L, 60_000L),
            CompanionChapterInfo("2", "Launch", 60_000L, 180_000L),
            CompanionChapterInfo("2b", "Launch Dup", 60_000L, 180_000L),
        )
        assertNull(MediaPlaybackPolicy.nextChapterStartMs(emptyList(), 0L))
        assertNull(MediaPlaybackPolicy.prevChapterStartMs(emptyList(), 0L))
        assertEquals(60_000L, MediaPlaybackPolicy.nextChapterStartMs(chapters, 10_000L))
        assertNull(MediaPlaybackPolicy.nextChapterStartMs(chapters, 200_000L))
        assertEquals(0L, MediaPlaybackPolicy.prevChapterStartMs(chapters, 61_000L))
        assertEquals(60_000L, MediaPlaybackPolicy.prevChapterStartMs(chapters, 75_000L))
        assertEquals(0L, MediaPlaybackPolicy.prevChapterStartMs(chapters, 2_000L))

        assertTrue(MediaPlaybackPolicy.containsRtlArabic("مرحباً بالعالم"))
        assertFalse(MediaPlaybackPolicy.containsRtlArabic("Hello VR World"))
        assertEquals("", MediaPlaybackPolicy.formatSubtitleDisplay(null))
        val bidiCue = SubtitleCue(0L, 1_000L, "Hello\u202E\u0007\nWorld")
        assertEquals("Hello\nWorld", MediaPlaybackPolicy.formatSubtitleDisplay(bidiCue))
    }

    @Test
    fun parsesEnrichedCatalogMetadataAndSessionControls() {
        val json = """
        {
          "movies": [
            {
              "id": "m1",
              "filename": "dune.mkv",
              "title": "Dune",
              "kind": "movies",
              "extension": ".mkv",
              "size_bytes": 123456,
              "stereo_mode": "FULL_SBS",
              "enhanced": true,
              "audio_channels": 8,
              "stream_path": "/api/v1/media/movies/dune.mkv",
              "download_path": "/api/v1/media/movies/dune.mkv",
              "stream_remux_path": "/api/v1/stream/movies/dune.mkv?mode=remux",
              "stream_transcode_path": "/api/v1/stream/movies/../evil.mkv?mode=transcode",
              "rotation_deg": 270,
              "hdr_format": "hdr10",
              "recommended_mode": "remux",
              "audio_tracks": [
                {"index": 0, "codec": "truehd", "channels": 8, "language": "eng", "title": "Atmos", "default": true},
                {"index": 1, "codec": "aac", "channels": 2, "language": "ara"}
              ],
              "subtitle_tracks": [
                {"id": "sidecar-0", "codec": "srt", "language": "ara", "title": "Arabic", "sidecar": true, "fetch_path": "/api/v1/subtitle/movies/dune.mkv/sidecar-0"},
                {"id": "bad", "fetch_path": "/api/v1/subtitle/movies/../evil/0"}
              ],
              "chapters": [
                {"id": "c1", "title": "Arrakis", "start_s": 0.0, "end_s": 90.0},
                {"id": "c2", "start_ms": 90000, "end_ms": 180000}
              ]
            }
          ],
          "experiences": []
        }
        """.trimIndent()
        val cat = CompanionLanClient.parseCatalogJson(json)
        assertEquals(1, cat.movies.size)
        val item = cat.movies[0]
        assertEquals(270, item.rotationDeg)
        assertEquals("hdr10", item.hdrFormat)
        assertEquals("remux", item.recommendedMode)
        assertEquals("/api/v1/stream/movies/dune.mkv?mode=remux", item.streamRemuxPath)
        assertEquals("", item.streamTranscodePath)
        assertEquals(2, item.audioTracks.size)
        assertEquals("Atmos TRUEHD 8ch", item.audioTracks[0].displayLabel())
        assertEquals("ARA AAC 2ch", item.audioTracks[1].displayLabel())
        assertEquals(1, item.subtitleTracks.size)
        assertEquals("Arabic (file)", item.subtitleTracks[0].displayLabel())
        assertEquals(2, item.chapters.size)
        assertEquals("Arrakis", item.chapters[0].title)
        assertEquals(90_000L, item.chapters[1].startMs)

        val session = ChaosVrSessionController()
        assertEquals(0, session.cinemaManualRotationDeg)
        assertEquals(90, session.cycleCinemaRotationDeg())
        assertEquals(180, session.cycleCinemaRotationDeg())
        session.resetCinemaRotationDeg()
        assertEquals(0, session.cinemaManualRotationDeg)
        assertTrue(session.cinemaSubtitlesEnabled)
        assertFalse(session.toggleCinemaSubtitles())
        session.setCinemaTrackLabels(audioLabel = "Atmos 8ch", subtitleLabel = "Arabic")
        assertEquals("Atmos 8ch", session.cinemaAudioTrackLabel)
        assertEquals("Arabic", session.cinemaSubtitleTrackLabel)
    }
}
