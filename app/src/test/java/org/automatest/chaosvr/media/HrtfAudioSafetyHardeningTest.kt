// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.media

import androidx.media3.common.AudioAttributes
import androidx.media3.common.AuxEffectInfo
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOffloadSupport
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import org.automatest.chaosvr.NativeBridge
import org.automatest.chaosvr.safety.AcousticSafetyBus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

@OptIn(UnstableApi::class)
class HrtfAudioSafetyHardeningTest {
    private class StubAudioSink : AudioSink {
        var lastOffloadMode: Int = -1
        var configuredFormat: Format? = null
        var tunnelingDisabledCalls: Int = 0

        override fun setListener(listener: AudioSink.Listener) = Unit
        override fun supportsFormat(format: Format): Boolean = true
        override fun getFormatSupport(format: Format): Int = AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
        override fun getCurrentPositionUs(sourceEnded: Boolean): Long = 0L
        override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
            configuredFormat = inputFormat
        }
        override fun play() = Unit
        override fun handleDiscontinuity() = Unit
        override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean = true
        override fun playToEndOfStream() = Unit
        override fun isEnded(): Boolean = false
        override fun hasPendingData(): Boolean = false
        override fun setPlaybackParameters(playbackParameters: PlaybackParameters) = Unit
        override fun getPlaybackParameters(): PlaybackParameters = PlaybackParameters.DEFAULT
        override fun setSkipSilenceEnabled(skipSilenceEnabled: Boolean) = Unit
        override fun getSkipSilenceEnabled(): Boolean = false
        override fun setAudioAttributes(audioAttributes: AudioAttributes) = Unit
        override fun getAudioAttributes(): AudioAttributes? = null
        override fun setAudioSessionId(audioSessionId: Int) = Unit
        override fun setAuxEffectInfo(auxEffectInfo: AuxEffectInfo) = Unit
        override fun enableTunnelingV21() = Unit
        override fun disableTunneling() {
            tunnelingDisabledCalls++
        }
        override fun setVolume(volume: Float) = Unit
        override fun pause() = Unit
        override fun flush() = Unit
        override fun reset() = Unit
        override fun setOffloadMode(offloadMode: Int) {
            lastOffloadMode = offloadMode
        }
    }

    @Test
    fun acousticSafetyAudioSinkBlocksCompressedPassthroughOffloadAndBadChannels() {
        val delegate = StubAudioSink()
        val guard = AcousticSafetyAudioSink(delegate)

        val compressedFormats = listOf(
            Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AC3).setChannelCount(6).setSampleRate(48_000).build(),
            Format.Builder().setSampleMimeType(MimeTypes.AUDIO_E_AC3).setChannelCount(6).setSampleRate(48_000).build(),
            Format.Builder().setSampleMimeType(MimeTypes.AUDIO_E_AC3_JOC).setChannelCount(8).setSampleRate(48_000).build(),
            Format.Builder().setSampleMimeType(MimeTypes.AUDIO_DTS).setChannelCount(6).setSampleRate(48_000).build(),
            Format.Builder().setSampleMimeType(MimeTypes.AUDIO_TRUEHD).setChannelCount(8).setSampleRate(48_000).build(),
            Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AAC).setChannelCount(2).setSampleRate(48_000).build(),
            Format.Builder().setSampleMimeType(MimeTypes.AUDIO_OPUS).setChannelCount(2).setSampleRate(48_000).build(),
            Format.Builder()
                .setSampleMimeType(MimeTypes.AUDIO_RAW)
                .setPcmEncoding(C.ENCODING_PCM_8BIT)
                .setChannelCount(2)
                .setSampleRate(48_000)
                .build(),
            Format.Builder()
                .setSampleMimeType(MimeTypes.AUDIO_RAW)
                .setPcmEncoding(C.ENCODING_PCM_16BIT)
                .setChannelCount(5)
                .setSampleRate(48_000)
                .build(),
            Format.Builder()
                .setSampleMimeType(MimeTypes.AUDIO_RAW)
                .setPcmEncoding(C.ENCODING_PCM_16BIT)
                .setChannelCount(7)
                .setSampleRate(48_000)
                .build(),
            Format.Builder()
                .setSampleMimeType(MimeTypes.AUDIO_RAW)
                .setPcmEncoding(C.ENCODING_PCM_16BIT)
                .setChannelCount(2)
                .setSampleRate(4_000)
                .build(),
        )

        for (bad in compressedFormats) {
            assertFalse("Must reject format $bad", guard.supportsFormat(bad))
            assertEquals(AudioSink.SINK_FORMAT_UNSUPPORTED, guard.getFormatSupport(bad))
            assertEquals(AudioOffloadSupport.DEFAULT_UNSUPPORTED, guard.getFormatOffloadSupport(bad))
            var threw = false
            try {
                guard.configure(bad, 0, null)
            } catch (_: AudioSink.ConfigurationException) {
                threw = true
            }
            assertTrue("configure() must fail closed for $bad", threw)
        }

        // Offload mode can NEVER be enabled and hardware tunneling fails closed on the guarded sink.
        guard.setOffloadMode(DefaultAudioSink.OFFLOAD_MODE_ENABLED_GAPLESS_REQUIRED)
        assertEquals(DefaultAudioSink.OFFLOAD_MODE_DISABLED, delegate.lastOffloadMode)
        var threwTunnel = false
        try {
            guard.enableTunnelingV21()
        } catch (_: UnsupportedOperationException) {
            threwTunnel = true
        }
        assertTrue("enableTunnelingV21() must fail closed", threwTunnel)
        assertEquals(1, delegate.tunnelingDisabledCalls)

        // Valid RAW PCM formats (1/2/6/8 channels, 16/24/32/float) pass through cleanly while still denying offload.
        for (ch in listOf(1, 2, 6, 8)) {
            for (enc in listOf(C.ENCODING_PCM_16BIT, C.ENCODING_PCM_24BIT, C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT)) {
                val okFmt = Format.Builder()
                    .setSampleMimeType(MimeTypes.AUDIO_RAW)
                    .setPcmEncoding(enc)
                    .setChannelCount(ch)
                    .setSampleRate(48_000)
                    .build()
                assertTrue("Expected support for ch=$ch enc=$enc", guard.supportsFormat(okFmt))
                assertEquals(AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY, guard.getFormatSupport(okFmt))
                assertEquals(AudioOffloadSupport.DEFAULT_UNSUPPORTED, guard.getFormatOffloadSupport(okFmt))
                guard.configure(okFmt, 0, null)
                assertEquals(okFmt, delegate.configuredFormat)
            }
        }

        // Probe without sampleRate allowed by supportsFormat, but configure() requires valid sampleRate.
        val noRateProbe = Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setPcmEncoding(C.ENCODING_PCM_16BIT)
            .setChannelCount(2)
            .build()
        assertTrue(guard.supportsFormat(noRateProbe))
        var threwNoRate = false
        try {
            guard.configure(noRateProbe, 0, null)
        } catch (_: AudioSink.ConfigurationException) {
            threwNoRate = true
        }
        assertTrue(threwNoRate)
    }

    @Test
    fun hrtfProcessorFailsClosedOnUnsupportedChannelsEncodingsAndSampleRates() {
        val proc = HrtfAcousticAudioProcessor { q ->
            q[0] = 0f; q[1] = 0f; q[2] = 0f; q[3] = 1f
        }
        val badConfigs = listOf(
            AudioProcessor.AudioFormat(48_000, 0, C.ENCODING_PCM_16BIT),
            AudioProcessor.AudioFormat(48_000, 3, C.ENCODING_PCM_16BIT),
            AudioProcessor.AudioFormat(48_000, 4, C.ENCODING_PCM_16BIT),
            AudioProcessor.AudioFormat(48_000, 5, C.ENCODING_PCM_16BIT),
            AudioProcessor.AudioFormat(48_000, 7, C.ENCODING_PCM_16BIT),
            AudioProcessor.AudioFormat(48_000, 9, C.ENCODING_PCM_16BIT),
            AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_8BIT),
            AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_AC3),
            AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_INVALID),
            AudioProcessor.AudioFormat(0, 2, C.ENCODING_PCM_16BIT),
            AudioProcessor.AudioFormat(-1, 2, C.ENCODING_PCM_16BIT),
            AudioProcessor.AudioFormat(4_000, 2, C.ENCODING_PCM_16BIT),
            AudioProcessor.AudioFormat(384_000, 2, C.ENCODING_PCM_16BIT),
        )
        for (bad in badConfigs) {
            var threw = false
            try {
                proc.configure(bad)
            } catch (_: AudioProcessor.UnhandledAudioFormatException) {
                threw = true
            }
            assertTrue("HrtfAcousticAudioProcessor must fail closed for $bad", threw)
        }
        // Reset on unconfigured processor is a safe no-op.
        proc.reset()
        assertEquals(0, proc.activeInputChannels)
    }

    @Test
    fun hrtfProcessorClampsAllEncodingsAndChannelsAt82DbaWithSubFrameCarry() {
        var yawRad = 0.0
        val proc = HrtfAcousticAudioProcessor { q ->
            q[0] = 0f
            q[1] = sin(yawRad * 0.5).toFloat()
            q[2] = 0f
            q[3] = cos(yawRad * 0.5).toFloat()
        }
        val bus = AcousticSafetyBus()
        val frames = 64

        for (enc in listOf(C.ENCODING_PCM_16BIT, C.ENCODING_PCM_24BIT, C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT)) {
            for (ch in listOf(1, 2, 6, 8)) {
                val outFmt = proc.configure(AudioProcessor.AudioFormat(48_000, ch, enc))
                assertEquals(2, outFmt.channelCount)
                assertEquals(C.ENCODING_PCM_16BIT, outFmt.encoding)
                assertEquals(48_000, outFmt.sampleRate)
                assertEquals(ch, proc.activeInputChannels)
                proc.flush()

                val rawBytes = encodeHotPcm(frames, ch, enc)
                // Feed in two unaligned chunks to exercise carryBytes across buffer boundaries.
                val splitAt = (rawBytes.size / 3).coerceAtLeast(1)
                proc.queueInput(ByteBuffer.wrap(rawBytes, 0, splitAt))
                val out1 = drainShorts(proc.getOutput())
                proc.queueInput(ByteBuffer.wrap(rawBytes, splitAt, rawBytes.size - splitAt))
                val out2 = drainShorts(proc.getOutput())

                val allShorts = out1 + out2
                assertEquals("Expected exact stereo frame count for ch=$ch enc=$enc", frames * 2, allShorts.size)

                val floats = FloatArray(allShorts.size) { i -> allShorts[i].toFloat() / 32767f }
                var sumSq = 0.0
                for (s in floats) {
                    assertTrue("Sample exceeded 82 dBA peak ceiling: $s", abs(s) <= 0.1260f)
                    sumSq += (s * s).toDouble()
                }
                val rms = sqrt(sumSq / floats.size)
                assertTrue("RMS exceeded 82 dBA cap: $rms", rms <= 0.1260)
                assertTrue("Estimated SPL exceeded 82.0 dBA", bus.estimateSplDba(floats) <= 82.05)
            }
        }

        // Tiny sub-frame chunk followed by remainder produces valid output; flush resets carry cleanly.
        proc.configure(AudioProcessor.AudioFormat(48_000, 6, C.ENCODING_PCM_FLOAT))
        proc.flush()
        val oneFrame = encodeHotPcm(1, 6, C.ENCODING_PCM_FLOAT)
        proc.queueInput(ByteBuffer.wrap(oneFrame, 0, 5))
        assertEquals(0, proc.getOutput().remaining())
        proc.queueInput(ByteBuffer.wrap(oneFrame, 5, oneFrame.size - 5))
        assertEquals(4, proc.getOutput().remaining()) // 1 stereo frame = 2 shorts = 4 bytes

        // Head yaw rotation changes spatial balance; reset clears active channels.
        proc.roomPresetIndex = 2
        yawRad = Math.PI / 2.0
        proc.queueInput(ByteBuffer.wrap(encodeHotPcm(4, 6, C.ENCODING_PCM_FLOAT)))
        assertEquals(16, proc.getOutput().remaining())
        proc.reset()
        assertEquals(0, proc.activeInputChannels)
        // Calling queueInput when reset is a safe no-op.
        proc.queueInput(ByteBuffer.wrap(oneFrame))
        assertEquals(0, proc.getOutput().remaining())
    }

    @Test
    fun nativeBridgeFailsClosedOnUnsupportedChannelsAndNonFinitePoison() {
        for (badCh in listOf(-1, 0, 3, 4, 5, 7, 9)) {
            assertEquals(
                "mixHrtfSurround must fail closed for ch=$badCh",
                0,
                NativeBridge.mixHrtfSurround(badCh, FloatArray(64) { 0.5f }, 48_000, 0f, 0f, 0f, 1f, 1).size,
            )
            assertEquals(
                "mixRemotePlaySurround71 must fail closed for ch=$badCh",
                0,
                NativeBridge.mixRemotePlaySurround71(badCh, FloatArray(64) { 0.5f }, 48_000, 0f, 0f, 0f, 1f, 1).size,
            )
        }

        // Non-finite PCM + non-finite quaternion must NEVER produce NaN or exceed 82 dBA cap.
        val poisoned = FloatArray(6 * 32) { 1.0f }
        poisoned[0] = Float.NaN
        poisoned[1] = Float.POSITIVE_INFINITY
        poisoned[6] = Float.NEGATIVE_INFINITY
        val outHrtf = NativeBridge.mixHrtfSurround(
            channelCount = 6,
            interleavedPcm = poisoned,
            sampleRateHz = 48_000,
            qx = Float.NaN,
            qy = Float.POSITIVE_INFINITY,
            qz = 0f,
            qw = 0f,
            roomPreset = 2,
        )
        assertEquals(64, outHrtf.size)
        for (s in outHrtf) {
            assertTrue("Non-finite HRTF output: $s", s.isFinite())
            assertTrue("HRTF peak exceeded 82 dBA: $s", abs(s) <= 0.1259f)
        }

        val stereoPoison = FloatArray(2 * 32) { 1.0f }.apply {
            this[0] = Float.NaN
            this[3] = Float.NEGATIVE_INFINITY
        }
        val outRp = NativeBridge.mixRemotePlaySurround71(
            inputChannels = 2,
            interleavedPcm = stereoPoison,
            sampleRateHz = 48_000,
            qx = 0f,
            qy = Float.NaN,
            qz = 0f,
            qw = 1f,
            roomPreset = 1,
        )
        assertEquals(64, outRp.size)
        for (s in outRp) {
            assertTrue("Non-finite RemotePlay output: $s", s.isFinite())
            assertTrue("RemotePlay peak exceeded 82 dBA: $s", abs(s) <= 0.1259f)
        }
    }

    private fun encodeHotPcm(frames: Int, channels: Int, encoding: Int): ByteArray {
        val sampleCount = frames * channels
        return when (encoding) {
            C.ENCODING_PCM_16BIT -> {
                val bb = ByteBuffer.allocate(sampleCount * 2).order(ByteOrder.LITTLE_ENDIAN)
                for (i in 0 until sampleCount) {
                    bb.putShort(if (i % 2 == 0) Short.MAX_VALUE else (-32000).toShort())
                }
                bb.array()
            }
            C.ENCODING_PCM_24BIT -> {
                val arr = ByteArray(sampleCount * 3)
                for (i in 0 until sampleCount) {
                    val v = if (i % 2 == 0) 0x7FFFFF else -0x7F0000
                    arr[i * 3] = (v and 0xFF).toByte()
                    arr[i * 3 + 1] = ((v ushr 8) and 0xFF).toByte()
                    arr[i * 3 + 2] = ((v ushr 16) and 0xFF).toByte()
                }
                arr
            }
            C.ENCODING_PCM_32BIT -> {
                val bb = ByteBuffer.allocate(sampleCount * 4).order(ByteOrder.LITTLE_ENDIAN)
                for (i in 0 until sampleCount) {
                    bb.putInt(if (i % 2 == 0) Int.MAX_VALUE else Int.MIN_VALUE + 1024)
                }
                bb.array()
            }
            C.ENCODING_PCM_FLOAT -> {
                val bb = ByteBuffer.allocate(sampleCount * 4).order(ByteOrder.LITTLE_ENDIAN)
                for (i in 0 until sampleCount) {
                    val v = when {
                        i == 0 -> Float.NaN
                        i == 1 -> Float.POSITIVE_INFINITY
                        i % 2 == 0 -> 1.5f
                        else -> -1.5f
                    }
                    bb.putFloat(v)
                }
                bb.array()
            }
            else -> throw IllegalArgumentException("Unsupported encoding $encoding")
        }
    }

    private fun drainShorts(buf: ByteBuffer): ShortArray {
        val dup = buf.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val count = dup.remaining() / 2
        val out = ShortArray(count) { dup.short }
        buf.position(buf.limit())
        return out
    }
}
