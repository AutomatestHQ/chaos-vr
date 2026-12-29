// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleTrackEngineTest {
    @Test
    fun parsesSrtWithBomCrlfHtmlAndRtlArabic() {
        val raw = "\uFEFF" +
            "2\r\n" +
            "00:00:05,000 --> 00:00:08,500\r\n" +
            "<i>أهلاً بكم في عالم الواقع الافتراضي</i>\r\n\r\n" +
            "1\r\n" +
            "00:00:01,000 --> 00:00:03,200\r\n" +
            "<b>Hello</b> World\r\n\r\n" +
            "3\r\n" +
            "-00:00:01,000 --> 00:00:02,000\r\n" +
            "Invalid negative\r\n\r\n" +
            "4\r\n" +
            "00:00:10,000 --> 00:00:09,000\r\n" +
            "Invalid reversed\r\n"

        val track = SubtitleTrackEngine.parse(raw, distanceM = 1.1f)
        assertEquals(SubtitleFormat.SRT, track.format)
        assertEquals(2, track.cues.size)
        assertEquals("Hello World", track.cues[0].text)
        assertEquals("أهلاً بكم في عالم الواقع الافتراضي", track.cues[1].text)
        assertEquals(CinemaPlayerController.MIN_SUBTITLE_DISTANCE_M, track.distanceM, 1e-4f)

        assertNull(track.activeCueAt(500L))
        assertEquals("Hello World", track.activeCueAt(1500L)?.text)
        assertNull(track.activeCueAt(3200L))
        assertEquals("أهلاً بكم في عالم الواقع الافتراضي", track.activeCueAt(6000L)?.text)
    }

    @Test
    fun parsesWebVttWithHeaderNotesAndSettings() {
        val raw = """
            WEBVTT

            NOTE ignore this comment

            cue-1
            00:01.000 --> 00:04.000 align:start position:10%
            <c.yellow>First line</c>

            00:00:05.500 --> 00:00:08.000
            مرحبا يا صديقي
        """.trimIndent()

        val track = SubtitleTrackEngine.parse(raw)
        assertEquals(SubtitleFormat.VTT, track.format)
        assertEquals(2, track.cues.size)
        assertEquals("First line", track.cues[0].text)
        assertEquals(1000L, track.cues[0].startMs)
        assertEquals("مرحبا يا صديقي", track.cues[1].text)
        assertEquals(5500L, track.cues[1].startMs)
    }

    @Test
    fun parsesAssStrippingOverrideTagsAndPreservingCommasAndArabic() {
        val raw = """
            [Script Info]
            Title: Sample

            [Events]
            Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
            Dialogue: 0,0:00:02.00,0:00:05.50,Default,,0,0,0,,{\pos(320,240)\i1}مرحبا, بالعالم!\Nسطر ثانٍ
            Dialogue: 0,0:00:06.00,0:00:04.00,Default,,0,0,0,,Reversed cue
        """.trimIndent()

        val track = SubtitleTrackEngine.parse(raw)
        assertEquals(SubtitleFormat.ASS, track.format)
        assertEquals(1, track.cues.size)
        assertEquals("مرحبا, بالعالم!\nسطر ثانٍ", track.cues[0].text)
        assertEquals(2000L, track.cues[0].startMs)
        assertEquals(5500L, track.cues[0].endMs)
        assertEquals("مرحبا, بالعالم!\nسطر ثانٍ", track.activeCueAt(2500L)?.text)
        track.setDistanceM(Float.NaN)
        assertEquals(CinemaPlayerController.MIN_SUBTITLE_DISTANCE_M, track.distanceM, 1e-4f)
    }

    @Test
    fun resolvesOverlappingCuesViaBinarySearchPrefix() {
        val raw = """
            1
            00:00:01,000 --> 00:00:10,000
            Long spanning cue

            2
            00:00:03,000 --> 00:00:04,000
            Short inner cue
        """.trimIndent()
        val track = SubtitleTrackEngine.parse(raw)
        assertEquals("Long spanning cue", track.activeCueAt(2000L)?.text)
        assertEquals("Short inner cue", track.activeCueAt(3500L)?.text)
        assertEquals("Long spanning cue", track.activeCueAt(6000L)?.text)
        assertNull(track.activeCueAt(10000L))
    }

    @Test
    fun handlesRedosInputsMathOperatorsNoteIdsOverflowAndCueCap() {
        val startNs = System.nanoTime()
        val unclosedBraces = "{".repeat(30_000) + "ok"
        val unclosedSpaces = "<a" + " ".repeat(30_000) + "end"
        val unclosedTags = "<a ".repeat(10_000)
        val srt = buildString {
            append("1\n00:00:01,000 --> 00:00:02,000\n")
            append("1 < 2 and 3 > 2\n\n")
            append("2\n00:00:03,000 --> 00:00:04,000\n")
            append(unclosedBraces).append("\n\n")
            append("3\n00:00:05,000 --> 00:00:06,000\n")
            append(unclosedSpaces).append("\n\n")
            append("4\n00:00:07,000 --> 00:00:08,000\n")
            append(unclosedTags).append("\n\n")
            append("5\n2562047788015:00:00,000 --> 2562047788015:00:01,000\n")
            append("overflow hours\n\n")
            append("6\n99999999999999999:00:00,000 --> 99999999999999999:00:01,000\n")
            append("huge hours\n")
        }
        val track = SubtitleTrackEngine.parse(srt)
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
        assertTrue("ReDoS guard took ${elapsedMs}ms", elapsedMs < 2_000L)
        assertEquals(4, track.cues.size)
        assertEquals("1 < 2 and 3 > 2", track.cues[0].text)

        val vtt = """
            WEBVTT

            NOTE
            dropped bare note

            NOTE-1
            00:01.000 --> 00:02.000
            kept cue id

            NOTE\tdropped tab comment

            STYLE-1
            00:03.000 --> 00:04.000
            kept style id
        """.trimIndent().replace("\\t", "\t")
        val vttTrack = SubtitleTrackEngine.parse(vtt)
        assertEquals(2, vttTrack.cues.size)
        assertEquals("kept cue id", vttTrack.cues[0].text)
        assertEquals("kept style id", vttTrack.cues[1].text)

        val manySrt = buildString {
            for (i in 1..SubtitleTrackEngine.MAX_SUBTITLE_CUES + 1) {
                append(i).append("\n00:00:01,000 --> 00:00:02,000\na\n\n")
            }
        }
        val capped = SubtitleTrackEngine.parse(manySrt)
        assertEquals(SubtitleTrackEngine.MAX_SUBTITLE_CUES, capped.cues.size)
    }
}
