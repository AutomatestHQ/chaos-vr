// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.media

import org.automatest.chaosvr.safety.AcousticSafetyBus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CinemaRuntimeBridgeTest {
    @Test
    fun preparesLocalAndProtectedMediaAndCapsAudioThroughSafetyBus() {
        val bus = AcousticSafetyBus()
        val hrtf = ResonanceHrtfAudioProcessor(bus)
        val player = CinemaPlayerController()
        val bridge = CinemaRuntimeBridge(player, hrtf, bus)

        val openPol = bridge.prepareLocalUri("file:///offline/demo.mp4", isDrmProtected = false, hasEglProtectedExt = false)
        assertEquals(CinemaDrmTier.TIER_A_UNPROTECTED, openPol.tier)
        assertTrue(openPol.allowLiveDepthIngest)

        val loud = FloatArray(512) { 1.0f }
        val safe = bridge.processCinemaAudioFrame(loud, 48_000)
        assertTrue(bus.estimateSplDba(safe) <= AcousticSafetyBus.MAX_SPL_DBA + 0.05)

        bridge.setSubtitleDistanceM(1.2f)
        assertEquals(CinemaPlayerController.MIN_SUBTITLE_DISTANCE_M, bridge.snapshot().subtitleDistanceM, 1e-4f)
        assertEquals(1L, bridge.snapshot().audioBlocksRouted)

        val protPol = bridge.prepareLocalUri("content://drm/movie", isDrmProtected = true, hasEglProtectedExt = false)
        assertEquals(CinemaDrmTier.TIER_B_WIDEVINE_PROTECTED, protPol.tier)
        assertFalse(protPol.allowLiveDepthIngest)
        assertTrue(protPol.showHonestFallbackCard)
    }
}
