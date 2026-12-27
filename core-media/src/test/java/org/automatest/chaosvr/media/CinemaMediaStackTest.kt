// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CinemaMediaStackTest {
    @Test
    fun enforcesTierBProtectionAndHonestFallback() {
        val tierA = WidevineTierController.evaluatePolicy(
            isDrmProtected = false,
            hasEglProtectedContentExt = false,
        )
        assertEquals(CinemaDrmTier.TIER_A_UNPROTECTED, tierA.tier)
        assertTrue(tierA.allowLiveDepthIngest)
        assertTrue(tierA.allowOpticalFlow)

        val tierB = WidevineTierController.evaluatePolicy(
            isDrmProtected = true,
            hasEglProtectedContentExt = true,
        )
        assertEquals(CinemaDrmTier.TIER_B_WIDEVINE_PROTECTED, tierB.tier)
        assertTrue(tierB.useProtectedEglContext)
        assertTrue(tierB.useProtectedAhbUsage)
        assertTrue(tierB.setSurfaceSecure)
        assertTrue(tierB.setFlagSecure)
        assertFalse(tierB.allowLiveDepthIngest)
        assertFalse(tierB.allowOpticalFlow)
        assertFalse(tierB.allowCpuGpuReadback)

        val fallback = WidevineTierController.evaluatePolicy(
            isDrmProtected = true,
            hasEglProtectedContentExt = false,
        )
        assertTrue(fallback.showHonestFallbackCard)
        assertNotNull(fallback.fallbackMessage)
        assertFalse(fallback.allowLiveDepthIngest)
    }

    @Test
    fun routesAllHrtfAudioThroughMandatorySinkAndSubtitleDepth() {
        var calls = 0
        val sink = object : MandatoryAcousticSink {
            override fun submitStereoPcm(interleavedStereo: FloatArray, sampleRateHz: Int): FloatArray {
                calls += 1
                return FloatArray(interleavedStereo.size) { interleavedStereo[it] * 0.5f }
            }
        }
        val proc = ResonanceHrtfAudioProcessor(sink)
        val out = proc.processBlock(floatArrayOf(1.0f, -1.0f), 48_000)
        assertEquals(1, calls)
        assertEquals(1L, proc.sinkDispatches)
        assertEquals(0.5f, out[0], 1e-4f)

        val player = CinemaPlayerController()
        player.setSubtitleDistanceM(1.2f)
        assertEquals(2.5f, player.subtitleDistanceM, 1e-4f)
    }
}
