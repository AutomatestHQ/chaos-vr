// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.media

import org.automatest.chaosvr.gl.ChaosVrGlRenderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CinemaMoviePlayerStateTest {
    @Test
    fun generationTokenRejectsStalePrepareAndSizeCallbacks() {
        val coord = CinemaPlaybackCoordinator<String, String>()
        coord.attachSurface("surface-1")

        val first = coord.beginOpenOrQueue("movie-a")
        assertTrue(first is CinemaPlaybackCoordinator.OpenDecision.Ready)
        val gen1 = (first as CinemaPlaybackCoordinator.OpenDecision.Ready).generation
        assertTrue(coord.isCurrent(gen1))
        assertFalse(coord.isPrepared())

        // Before movie-a prepares, movie-b supersedes it.
        val second = coord.beginOpenOrQueue("movie-b")
        val gen2 = (second as CinemaPlaybackCoordinator.OpenDecision.Ready).generation
        assertTrue(gen2 > gen1)

        // Late prepareAsync() and videoSize callbacks from gen1 must be rejected.
        assertFalse(coord.isCurrent(gen1))
        assertFalse(coord.markPrepared(gen1, "Movie A"))
        assertFalse(coord.recordVideoSize(gen1, 1920, 1080))
        assertFalse(coord.isPrepared())
        assertNull(coord.currentTitle())

        // Current generation prepares and records video dimensions cleanly.
        assertTrue(coord.markPrepared(gen2, "Movie B"))
        assertTrue(coord.isPrepared())
        assertEquals("Movie B", coord.currentTitle())
        assertTrue(coord.recordVideoSize(gen2, 3840, 1080))
        assertEquals(3840 to 1080, coord.videoSize())

        // Invalid video dimensions ignored.
        assertFalse(coord.recordVideoSize(gen2, 0, 1080))
        assertEquals(3840 to 1080, coord.videoSize())

        // InvalidateIfCurrent ignores stale tokens and only invalidates the active generation.
        assertFalse(coord.invalidateIfCurrent(gen1))
        assertTrue(coord.isPrepared())
        assertTrue(coord.invalidateIfCurrent(gen2))
        assertFalse(coord.isPrepared())
        assertFalse(coord.isCurrent(gen2))
        assertNull(coord.currentTitle())
        assertEquals(0 to 0, coord.videoSize())

        // Invalidate (release) advances generation again cleanly.
        val gen4 = coord.invalidate()
        assertTrue(gen4 > gen2)
    }

    @Test
    fun pendingPlayQueueDefersUntilSurfaceAttachedAndReplacesStaleQueuedItem() {
        val coord = CinemaPlaybackCoordinator<String, String>()
        assertFalse(coord.hasSurface())

        // Open requested on UI thread before GL thread creates SurfaceTexture.
        val q1 = coord.beginOpenOrQueue("movie-1")
        assertTrue(q1 is CinemaPlaybackCoordinator.OpenDecision.Queued)
        val q2 = coord.beginOpenOrQueue("movie-2")
        assertTrue(q2 is CinemaPlaybackCoordinator.OpenDecision.Queued)

        // GL thread attaches surface -> receives latest queued request with its original generation.
        val (surf, queued) = coord.attachSurface("gl-surface-1")
        assertEquals("gl-surface-1", surf)
        assertEquals("movie-2", queued?.request)
        assertEquals((q2 as CinemaPlaybackCoordinator.OpenDecision.Queued).generation, queued?.generation)
        assertTrue(coord.hasSurface())

        // If release() runs after attachSurface() pops queued, queued.generation is invalidated.
        coord.invalidate(clearPending = true)
        assertFalse(coord.isCurrent(queued!!.generation))

        // Second attachSurface (e.g., EGL resume) has no pending request.
        val (surf2, queued2) = coord.attachSurface("gl-surface-2")
        assertEquals("gl-surface-2", surf2)
        assertNull(queued2)

        // Releasing before surface attach clears pending queue.
        val coord2 = CinemaPlaybackCoordinator<String, String>()
        assertTrue(coord2.beginOpenOrQueue("movie-3") is CinemaPlaybackCoordinator.OpenDecision.Queued)
        coord2.invalidate(clearPending = true)
        val (_, afterRelease) = coord2.attachSurface("gl-surface-3")
        assertNull(afterRelease)
    }

    @Test
    fun seekToAndSeekByClampAcrossBoundsAndOverflowAndLoopingToggle() {
        assertEquals(0L, CinemaPlaybackCoordinator.clampSeekTarget(-5000L, 120_000L))
        assertEquals(45_000L, CinemaPlaybackCoordinator.clampSeekTarget(45_000L, 120_000L))
        assertEquals(120_000L, CinemaPlaybackCoordinator.clampSeekTarget(999_000L, 120_000L))
        assertEquals(50_000L, CinemaPlaybackCoordinator.clampSeekTarget(50_000L, 0L))
        assertEquals(0L, CinemaPlaybackCoordinator.clampSeekTarget(-10L, 0L))

        assertEquals(20_000L, CinemaPlaybackCoordinator.computeSeekByTarget(10_000L, 10_000L, 60_000L))
        assertEquals(0L, CinemaPlaybackCoordinator.computeSeekByTarget(5_000L, -15_000L, 60_000L))
        assertEquals(60_000L, CinemaPlaybackCoordinator.computeSeekByTarget(55_000L, 30_000L, 60_000L))
        assertEquals(60_000L, CinemaPlaybackCoordinator.computeSeekByTarget(10_000L, Long.MAX_VALUE, 60_000L))
        assertEquals(0L, CinemaPlaybackCoordinator.computeSeekByTarget(10_000L, Long.MIN_VALUE, 60_000L))

        val coord = CinemaPlaybackCoordinator<String, String>()
        assertTrue(coord.looping)
        coord.looping = false
        assertFalse(coord.looping)

        // Resume start position resolution: ignores <=0 and positions within 5s completion margin.
        assertEquals(0L, CinemaPlaybackCoordinator.resolveResumeStartMs(0L, 120_000L))
        assertEquals(0L, CinemaPlaybackCoordinator.resolveResumeStartMs(-100L, 120_000L))
        assertEquals(45_000L, CinemaPlaybackCoordinator.resolveResumeStartMs(45_000L, 120_000L))
        assertEquals(0L, CinemaPlaybackCoordinator.resolveResumeStartMs(115_000L, 120_000L))
        assertEquals(0L, CinemaPlaybackCoordinator.resolveResumeStartMs(119_500L, 120_000L))
        assertEquals(114_999L, CinemaPlaybackCoordinator.resolveResumeStartMs(114_999L, 120_000L))
        assertEquals(45_000L, CinemaPlaybackCoordinator.resolveResumeStartMs(45_000L, 0L))
    }

    @Test
    fun rendererClampsVideoFboDimensionsForFullSbs4kAndGlMaxTextureSize() {
        // Full-SBS 3D 3840x1080 preserved at native sharpness when GL_MAX_TEXTURE_SIZE >= 4096.
        assertEquals(3840 to 1080, ChaosVrGlRenderer.clampVideoFboDimensions(3840, 1080, 4096))

        // Standard 1080p preserved untouched.
        assertEquals(1920 to 1080, ChaosVrGlRenderer.clampVideoFboDimensions(1920, 1080, 4096))

        // Older GPU with GL_MAX_TEXTURE_SIZE = 2048 scales Full-SBS proportionally without exceeding 2048.
        val (w2k, h2k) = ChaosVrGlRenderer.clampVideoFboDimensions(3840, 1080, 2048)
        assertEquals(2048, w2k)
        assertEquals(576, h2k)

        // 8K source clamped down to 3840x2160 max.
        assertEquals(3840 to 2160, ChaosVrGlRenderer.clampVideoFboDimensions(7680, 4320, 8192))

        // Tiny source clamped up to minimum [320 x 180].
        assertEquals(320 to 180, ChaosVrGlRenderer.clampVideoFboDimensions(160, 90, 4096))

        // Defensive tiny GL_MAX_TEXTURE_SIZE never exceeds hardware limit or throws.
        val (wTiny, hTiny) = ChaosVrGlRenderer.clampVideoFboDimensions(1920, 1080, 256)
        assertTrue(wTiny in 64..256)
        assertTrue(hTiny in 64..256)
    }
}
