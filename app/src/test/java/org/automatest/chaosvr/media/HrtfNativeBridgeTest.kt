// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.media

import org.automatest.chaosvr.NativeBridge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sqrt

class HrtfNativeBridgeTest {
    @Test
    fun downmixesSurroundLayoutsAndCapsAt82Dba() {
        val frames = 128
        for (ch in listOf(1, 2, 6, 8)) {
            // Deliberately hot full-scale signal to verify brickwall + RMS cap (<= 0.12589254).
            val pcm = FloatArray(frames * ch) { if (it % 2 == 0) 1.0f else -1.0f }
            val out = NativeBridge.mixHrtfSurround(
                channelCount = ch,
                interleavedPcm = pcm,
                sampleRateHz = 48000,
                qx = 0f,
                qy = 0f,
                qz = 0f,
                qw = 1f,
                roomPreset = 1,
            )
            assertEquals(frames * 2, out.size)
            var sumSq = 0.0
            for (s in out) {
                assertTrue("Sample exceeded safe peak cap: $s", abs(s) <= 0.1259f)
                sumSq += (s * s).toDouble()
            }
            val rms = sqrt(sumSq / out.size)
            assertTrue("RMS exceeded 82 dBA cap: $rms", rms <= 0.126)
        }
    }

    @Test
    fun headYawShiftsSurroundImageAndInvalidInputsReturnEmpty() {
        assertEquals(0, NativeBridge.mixHrtfSurround(0, FloatArray(4), 48000, 0f, 0f, 0f, 1f, 0).size)
        assertEquals(0, NativeBridge.mixHrtfSurround(6, FloatArray(2), 48000, 0f, 0f, 0f, 1f, 0).size)

        // Single front-left tone in 5.1 (ch0 = FL).
        val pcm = FloatArray(6 * 16)
        for (i in 0 until 16) pcm[i * 6] = 0.1f

        val dryCenter = NativeBridge.mixHrtfFallback(6, pcm, 0f, 0f, 0f, 1f, roomPreset = 0)
        // Yaw +90 deg (quat around Y).
        val s = kotlin.math.sin(Math.PI / 4.0).toFloat()
        val c = kotlin.math.cos(Math.PI / 4.0).toFloat()
        val dryTurned = NativeBridge.mixHrtfFallback(6, pcm, 0f, s, 0f, c, roomPreset = 2)

        assertEquals(32, dryCenter.size)
        assertEquals(32, dryTurned.size)
        // Turning head changes L/R balance relative to center.
        val diff = abs(dryCenter[0] - dryTurned[0]) + abs(dryCenter[1] - dryTurned[1])
        assertTrue("Expected head rotation to shift HRTF balance, diff=$diff", diff > 1e-3f)
    }
}
