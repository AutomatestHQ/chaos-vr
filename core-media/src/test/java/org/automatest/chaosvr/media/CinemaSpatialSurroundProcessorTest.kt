// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class CinemaSpatialSurroundProcessorTest {

    @Test
    fun rendersTrueMultichannel71WithHeadTrackingAndContinuousLimiter() {
        val dsp = CinemaSpatialSurroundProcessor(48_000)
        // Hard-panned FL + LFE sample
        val bed = floatArrayOf(0.8f, 0.0f, 0.2f, 0.4f, 0.0f, 0.0f, 0.0f, 0.0f)
        val center = dsp.processInterleavedFrame(bed, headYawRadians = 0.0f)
        assertTrue(center.trueSurround)
        assertTrue("FL should be louder in left ear", center.left > center.right)
        assertTrue(abs(center.left) <= 0.892f)
        assertTrue(abs(center.right) <= 0.892f)

        // Turning head left (-90 deg = -1.57 rad) shifts center channel toward right ear
        val centerOnly = floatArrayOf(0.0f, 0.0f, 0.8f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f)
        val turnedLeft = dsp.processInterleavedFrame(centerOnly, headYawRadians = -1.5708f)
        assertTrue("Center speaker shifts to right ear on leftward head yaw", turnedLeft.right > turnedLeft.left)

        // Limiter continuity & strict monotonicity across kneeThreshold..3.0 (zero step clicks)
        var prev = 0.0f
        for (i in 1..300) {
            val x = i * 0.01f
            val y = dsp.softTruePeakLimit(x)
            assertTrue("Limiter must be monotonic at x=$x: $y >= $prev", y >= prev)
            assertTrue("Limiter step must stay continuous at x=$x", (y - prev) <= 0.015f)
            assertTrue("Limiter must stay <= -1.0 dBTP ceiling", y <= 0.8913f)
            assertEquals(-y, dsp.softTruePeakLimit(-x), 1e-6f)
            prev = y
        }

        // Non-finite inputs must never poison DSP state
        val badFrame = dsp.processInterleavedFrame(floatArrayOf(Float.NaN, Float.POSITIVE_INFINITY), Float.NaN)
        assertTrue(badFrame.left.isFinite() && badFrame.right.isFinite())
        dsp.reset()
        val postReset = dsp.processInterleavedFrame(floatArrayOf(0.5f, 0.5f))
        assertTrue(postReset.left.isFinite() && postReset.right.isFinite())
    }

    @Test
    fun upmixesMonoAndStereoInto71CinemaBedWithDialogueLockAndMonoSafeHaasSurrounds() {
        val dsp = CinemaSpatialSurroundProcessor(48_000)
        val monoFrame = dsp.processInterleavedFrame(floatArrayOf(0.5f), headYawRadians = 0.0f)
        assertFalse(monoFrame.trueSurround)
        assertEquals(monoFrame.left, monoFrame.right, 1e-4f)

        val speechBed = dsp.upmixStereoToCinema71(0.6f, 0.6f)
        assertEquals(8, speechBed.size)
        assertTrue("Correlated dialogue locks to center", speechBed[2] > 0.35f)
        // Unit correlated mono stays below limiter knee (no +4.66 dB premature clipping)
        val monoUnit = dsp.processInterleavedFrame(floatArrayOf(0.75f, 0.75f))
        assertTrue("Correlated speech stays cleanly under knee", abs(monoUnit.left) < 0.80f)

        // Feed wide stereo for >26ms so asymmetric Haas surround delay lines fill cleanly
        var lastWide = FloatArray(8)
        for (i in 0 until 1500) {
            lastWide = dsp.upmixStereoToCinema71(0.7f, -0.5f)
        }
        assertTrue("Haas side surround L populated", abs(lastWide[4]) > 0.05f)
        assertTrue("Haas side surround R populated", abs(lastWide[5]) > 0.05f)
        assertTrue("Haas rear surround L populated", abs(lastWide[6]) > 0.05f)
        assertTrue("Haas rear surround R populated", abs(lastWide[7]) > 0.05f)
        // Opposite polarity on right surround provides true low-frequency stereo decorrelation
        assertTrue("SR opposite polarity from SL for steady wide stereo", lastWide[4] * lastWide[5] < 0.0f)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsEmptyChannels() {
        CinemaSpatialSurroundProcessor().processInterleavedFrame(FloatArray(0))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsInvalidSampleRate() {
        CinemaSpatialSurroundProcessor(0)
    }
}
