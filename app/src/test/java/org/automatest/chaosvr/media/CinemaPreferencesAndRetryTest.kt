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
            preparedLocalFiles = setOf("My Movie 3D.mp4", "/storage/movies/demo,clip.mkv"),
        )
        val raw = original.serialize()
        val parsed = CinemaPreferencesState.deserialize(raw)
        assertTrue(parsed.immersiveFullscreen)
        assertFalse(parsed.sgsrEnabled)
        assertTrue(parsed.interpEnabled)
        assertEquals(2, parsed.surroundPreset)
        assertEquals(setOf("My Movie 3D.mp4", "demo,clip.mkv"), parsed.preparedLocalFiles)

        val fallback = CinemaPreferencesState.deserialize("not-valid\nsurroundPreset=99\nimmersiveFullscreen=oops")
        assertFalse(fallback.immersiveFullscreen)
        assertTrue(fallback.sgsrEnabled)
        assertTrue(fallback.interpEnabled)
        assertEquals(2, fallback.surroundPreset)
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
}
