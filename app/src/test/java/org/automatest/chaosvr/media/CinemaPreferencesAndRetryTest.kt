// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.media

import org.automatest.chaosvr.ChaosVrSessionController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class CinemaPreferencesAndRetryTest {
    @Test
    fun cinemaPreferencesRoundTripsAndHandlesMalformedInput() {
        val original = CinemaPreferencesState(
            immersiveFullscreen = true,
            sgsrEnabled = false,
            interpEnabled = true,
            surroundPreset = 2,
            reclineMode = true,
            preparedLocalFiles = setOf("My Movie 3D.mp4", "/storage/movies/demo,clip.mkv"),
        )
        val raw = original.serialize()
        val parsed = CinemaPreferencesState.deserialize(raw)
        assertTrue(parsed.immersiveFullscreen)
        assertFalse(parsed.sgsrEnabled)
        assertTrue(parsed.interpEnabled)
        assertEquals(2, parsed.surroundPreset)
        assertTrue(parsed.reclineMode)
        assertEquals(setOf("My Movie 3D.mp4", "demo,clip.mkv"), parsed.preparedLocalFiles)

        val fallback = CinemaPreferencesState.deserialize("not-valid\nsurroundPreset=99\nimmersiveFullscreen=oops\nreclineMode=bad")
        assertFalse(fallback.immersiveFullscreen)
        assertTrue(fallback.sgsrEnabled)
        assertTrue(fallback.interpEnabled)
        assertEquals(2, fallback.surroundPreset)
        assertFalse(fallback.reclineMode)
        assertTrue(fallback.preparedLocalFiles.isEmpty())
    }

    @Test
    fun sessionControllerPersistsPreparedLocalMovies3dReadyBadgeState() {
        val session = ChaosVrSessionController()
        assertFalse(session.isLocalMoviePrepared("family_clip.mp4"))

        session.prepareLocalMovieProfile(CinemaStereoMode.HALF_SBS, "/movies/family_clip.mp4")
        assertTrue(session.isLocalMoviePrepared("family_clip.mp4"))
        assertEquals(ChaosPillar.CINEMA, session.activePillar)
        assertTrue(session.cinemaSgsrEnabled)
        assertTrue(session.cinemaInterpEnabled)

        session.toggleCinemaImmersiveFullscreen()
        val saved = session.snapshotCinemaPreferences().serialize()

        val restored = ChaosVrSessionController()
        restored.applyCinemaPreferences(CinemaPreferencesState.deserialize(saved))
        assertTrue(restored.cinemaImmersiveFullscreen)
        assertTrue(restored.isLocalMoviePrepared("family_clip.mp4"))
    }

    @Test
    fun resumePositionsBoundedLruRoundTripsAndRejectsInvalidValues() {
        var prefs = CinemaPreferencesState()
        // Reject blank keys and negative/zero timestamps.
        prefs = prefs.withResumePosition("   ", 12_000L, 60_000L)
        prefs = prefs.withResumePosition("movie_a.mp4", -500L, 60_000L)
        prefs = prefs.withResumePosition("movie_a.mp4", 0L, 60_000L)
        assertTrue(prefs.resumePositionsMs.isEmpty())

        // Insert 28 distinct titles -> bounded LRU retains most recent 24 (evicts 0..3).
        for (i in 0 until 28) {
            prefs = prefs.withResumePosition("/movies/title_$i.mp4", (i + 1) * 10_000L, 600_000L)
        }
        assertEquals(CinemaPreferencesState.MAX_RESUME_ENTRIES, prefs.resumePositionsMs.size)
        assertEquals(0L, prefs.resumePositionFor("title_0.mp4"))
        assertEquals(0L, prefs.resumePositionFor("title_3.mp4"))
        assertEquals(50_000L, prefs.resumePositionFor("title_4.mp4"))
        assertEquals(280_000L, prefs.resumePositionFor("title_27.mp4"))

        // Touching title_4 moves it to MRU tail so inserting title_28 evicts title_5 instead of title_4.
        prefs = prefs.withResumePosition("title_4.mp4", 95_000L, 600_000L)
        prefs = prefs.withResumePosition("title_28.mp4", 42_000L, 600_000L)
        assertEquals(CinemaPreferencesState.MAX_RESUME_ENTRIES, prefs.resumePositionsMs.size)
        assertEquals(95_000L, prefs.resumePositionFor("title_4.mp4"))
        assertEquals(0L, prefs.resumePositionFor("title_5.mp4"))

        // Completing within last 5 seconds clears entry automatically.
        prefs = prefs.withResumePosition("title_4.mp4", 596_000L, 600_000L)
        assertEquals(0L, prefs.resumePositionFor("title_4.mp4"))

        // Special characters in filename round-trip safely through serialize/deserialize.
        prefs = prefs.withResumePosition("My:Movie, 3D.mp4", 125_000L, 300_000L)
        val raw = prefs.serialize()
        val parsed = CinemaPreferencesState.deserialize(raw)
        assertEquals(125_000L, parsed.resumePositionFor("My:Movie, 3D.mp4"))
        assertEquals(42_000L, parsed.resumePositionFor("title_28.mp4"))

        // Malformed serialized tokens (NaN, negative, blank key, missing colon) are safely dropped.
        val corrupted = CinemaPreferencesState.deserialize(
            "resumePositionsMs=bad_nan.mp4:NaN,neg.mp4:-100,:5000,no_colon,zero.mp4:0,good.mp4:33000"
        )
        assertEquals(mapOf("good.mp4" to 33_000L), corrupted.resumePositionsMs)

        // Time formatting helper
        assertEquals("0:00", CinemaPreferencesState.formatTimeMs(-50L))
        assertEquals("2:05", CinemaPreferencesState.formatTimeMs(125_000L))
        assertEquals("1:05:09", CinemaPreferencesState.formatTimeMs(3_909_000L))

        // Session controller integration
        val session = ChaosVrSessionController()
        session.setActiveCinemaMediaKey("/storage/Movies/adventure.mp4")
        assertEquals("adventure.mp4", session.cinemaActiveMediaKey)
        session.recordCinemaResumePosition("adventure.mp4", 45_000L, 120_000L)
        assertEquals(45_000L, session.resumePositionFor("adventure.mp4"))
        val snap = session.snapshotCinemaPreferences().serialize()
        val restored = ChaosVrSessionController()
        restored.applyCinemaPreferences(CinemaPreferencesState.deserialize(snap))
        assertEquals(45_000L, restored.resumePositionFor("adventure.mp4"))
        restored.clearCinemaResumePosition("adventure.mp4")
        assertEquals(0L, restored.resumePositionFor("adventure.mp4"))
    }

    @Test
    fun retryBackoffRecoversFromTransientErrorsAndFailsClosedOnSecurityException() {
        val sleeps = mutableListOf<Long>()
        var calls = 0
        val value = CompanionLanClient.withTransientRetry(maxRetries = 2, sleepFn = { sleeps += it }) {
            calls++
            if (calls < 3) throw IOException("transient reset")
            "ok"
        }
        assertEquals("ok", value)
        assertEquals(3, calls)
        assertEquals(listOf(150L, 350L), sleeps)

        // SecurityException must NEVER be retried.
        val secSleeps = mutableListOf<Long>()
        var secCalls = 0
        var caughtSec = false
        try {
            CompanionLanClient.withTransientRetry(maxRetries = 2, sleepFn = { secSleeps += it }) {
                secCalls++
                throw SecurityException("SPKI mismatch")
            }
        } catch (_: SecurityException) {
            caughtSec = true
        }
        assertTrue(caughtSec)
        assertEquals(1, secCalls)
        assertTrue(secSleeps.isEmpty())
    }

    @Test
    fun mediaDataSourceRetriesChunkFetchAndPropagatesSecurityException() {
        val cfg = CompanionPairingConfig(
            host = "127.0.0.1",
            port = 8765,
            spkiPinHex = "a".repeat(64),
            token = "0123456789abcdef0123",
        )
        val client = CompanionLanClient(cfg)
        val sleeps = mutableListOf<Long>()
        val ds = PinnedHttpsMediaDataSource(
            client = client,
            streamPath = "/api/v1/media/movies/test.mp4",
            knownSizeBytes = 1024L,
            maxRetries = 2,
            sleepFn = { sleeps += it },
        )

        var tries = 0
        val payload = ds.fetchChunkWithRetry(0L, 1024L) { start, end ->
            tries++
            assertEquals(0L, start)
            assertEquals(1023L, end)
            if (tries == 1) throw IOException("timeout")
            byteArrayOf(1, 2, 3, 4)
        }
        assertEquals(2, tries)
        assertEquals(listOf(150L), sleeps)
        assertEquals(4, payload?.size)

        // Exhausted transient errors return null cleanly.
        val nullSleeps = mutableListOf<Long>()
        val dsFail = PinnedHttpsMediaDataSource(client, "/api/v1/media/movies/test.mp4", 1024L, 1, { nullSleeps += it })
        assertNull(dsFail.fetchChunkWithRetry(0L, 1024L) { _, _ -> throw IOException("down") })
        assertEquals(listOf(150L), nullSleeps)

        // SecurityException must propagate immediately with zero retries.
        var secTries = 0
        var caught = false
        try {
            ds.fetchChunkWithRetry(0L, 1024L) { _, _ ->
                secTries++
                throw SecurityException("bad HMAC")
            }
        } catch (_: SecurityException) {
            caught = true
        }
        assertTrue(caught)
        assertEquals(1, secTries)
        ds.close()
    }

    @Test
    fun gazeRecenterPrefAndCinemaTimelineScrubberHelpersRoundTrip() {
        val defaultPrefs = CinemaPreferencesState()
        assertFalse(defaultPrefs.gazeRecenterEnabled)

        val session = ChaosVrSessionController()
        assertFalse(session.gazeRecenterEnabled)
        assertTrue(session.toggleGazeRecenter())
        assertTrue(session.gazeRecenterEnabled)
        val raw = session.snapshotCinemaPreferences().serialize()

        val restored = ChaosVrSessionController()
        restored.applyCinemaPreferences(CinemaPreferencesState.deserialize(raw))
        assertTrue(restored.gazeRecenterEnabled)
        restored.setGazeRecenterEnabled(false)
        assertFalse(restored.gazeRecenterEnabled)

        // Timeline scrubber formatting & seek conversion helpers
        assertEquals("0:00 / --:--", CinemaPreferencesState.formatTimelineLabel(0L, 0L))
        assertEquals("0:30 / 2:00", CinemaPreferencesState.formatTimelineLabel(30_000L, 120_000L))
        assertEquals("2:00 / 2:00", CinemaPreferencesState.formatTimelineLabel(999_000L, 120_000L))
        assertEquals(0, CinemaPreferencesState.positionToProgress(10_000L, 0L))
        assertEquals(250, CinemaPreferencesState.positionToProgress(30_000L, 120_000L))
        assertEquals(1000, CinemaPreferencesState.positionToProgress(200_000L, 120_000L))
        assertEquals(0L, CinemaPreferencesState.progressToSeekMs(500, 0L))
        assertEquals(60_000L, CinemaPreferencesState.progressToSeekMs(500, 120_000L))
        assertEquals(120_000L, CinemaPreferencesState.progressToSeekMs(1500, 120_000L))
    }
}
