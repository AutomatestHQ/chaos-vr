// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.media

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOffloadSupport
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import org.automatest.chaosvr.NativeBridge
import org.automatest.chaosvr.gl.ImuSensorDriver
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Media3 AudioProcessor routing decoded PCM (16/24/32-bit int & float, 1/2/6/8 channels) through
 * NativeBridge.mixHrtfSurround() with live IMU head pose and mandatory <= 82.0 dBA cap
 * directly on ExoPlayer's unified media clock (eliminates VFR/MKV A/V drift).
 *
 * Fails closed (throws UnhandledAudioFormatException) on unsupported/passthrough encodings,
 * unsupported channel counts, or invalid sample rates so audio can never bypass the acoustic
 * limiter, and preserves sub-frame carry bytes across buffers.
 */
@OptIn(UnstableApi::class)
class HrtfAcousticAudioProcessor(
    private val headQuaternionProvider: (FloatArray) -> Unit,
) : BaseAudioProcessor() {
    constructor(imuDriver: ImuSensorDriver) : this(imuDriver::getHeadQuaternion)

    @Volatile var roomPresetIndex: Int = 1
    @Volatile var activeInputChannels: Int = 0
        private set

    private val headQuat = FloatArray(4)
    private var inputChannels: Int = 0
    private var inputEncoding: Int = C.ENCODING_INVALID
    private var bytesPerSample: Int = 2
    private var sampleRateHz: Int = 48_000
    private var carryBytes = ByteArray(64)
    private var carryLen = 0
    private var floatScratch = FloatArray(0)

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        val enc = inputAudioFormat.encoding
        val bps = when (enc) {
            C.ENCODING_PCM_16BIT -> 2
            C.ENCODING_PCM_24BIT -> 3
            C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT -> 4
            else -> throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        if (inputAudioFormat.channelCount !in SUPPORTED_CHANNEL_COUNTS) {
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        if (inputAudioFormat.sampleRate !in MIN_SAMPLE_RATE_HZ..MAX_SAMPLE_RATE_HZ) {
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        inputChannels = inputAudioFormat.channelCount
        inputEncoding = enc
        bytesPerSample = bps
        activeInputChannels = inputChannels
        sampleRateHz = inputAudioFormat.sampleRate
        val frameBytes = inputChannels * bytesPerSample
        if (carryBytes.size < frameBytes) {
            carryBytes = ByteArray(frameBytes)
        }
        carryLen = 0
        return AudioProcessor.AudioFormat(
            sampleRateHz,
            /* channelCount = */ 2,
            C.ENCODING_PCM_16BIT,
        )
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val ch = inputChannels
        if (ch <= 0) return
        val frameBytes = ch * bytesPerSample
        val remaining = inputBuffer.remaining()
        val totalBytes = carryLen + remaining
        val frames = totalBytes / frameBytes
        if (frames <= 0) {
            inputBuffer.get(carryBytes, carryLen, remaining)
            carryLen += remaining
            return
        }

        val alignedBytes = frames * frameBytes
        val raw = ByteArray(alignedBytes)
        if (carryLen > 0) {
            System.arraycopy(carryBytes, 0, raw, 0, carryLen)
        }
        val fromInput = alignedBytes - carryLen
        inputBuffer.get(raw, carryLen, fromInput)
        val newCarry = remaining - fromInput
        if (newCarry > 0) {
            inputBuffer.get(carryBytes, 0, newCarry)
        }
        carryLen = newCarry

        val floatCount = frames * ch
        if (floatScratch.size < floatCount) {
            floatScratch = FloatArray(floatCount)
        }
        val floats = if (floatScratch.size == floatCount) floatScratch else FloatArray(floatCount)
        decodeToNormalizedFloats(raw, floatCount, inputEncoding, floats)

        headQuaternionProvider(headQuat)
        val safeStereo = NativeBridge.mixHrtfSurround(
            channelCount = ch,
            interleavedPcm = floats,
            sampleRateHz = sampleRateHz,
            qx = headQuat[0],
            qy = headQuat[1],
            qz = headQuat[2],
            qw = headQuat[3],
            roomPreset = roomPresetIndex,
        )
        if (safeStereo.isEmpty()) return

        val out = replaceOutputBuffer(safeStereo.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (sample in safeStereo) {
            val clamped = if (sample.isFinite()) {
                sample.coerceIn(-MAX_SAFE_PEAK_82DBA, MAX_SAFE_PEAK_82DBA)
            } else {
                0f
            }
            out.putShort((clamped * 32767f).toInt().toShort())
        }
        out.flip()
    }

    private fun decodeToNormalizedFloats(src: ByteArray, sampleCount: Int, encoding: Int, dst: FloatArray) {
        when (encoding) {
            C.ENCODING_PCM_16BIT -> {
                for (i in 0 until sampleCount) {
                    val o = i * 2
                    val lo = src[o].toInt() and 0xFF
                    val hi = src[o + 1].toInt() shl 8
                    dst[i] = (hi or lo).toShort().toFloat() / 32768f
                }
            }
            C.ENCODING_PCM_24BIT -> {
                for (i in 0 until sampleCount) {
                    val o = i * 3
                    val b0 = src[o].toInt() and 0xFF
                    val b1 = src[o + 1].toInt() and 0xFF
                    val b2 = src[o + 2].toInt()
                    val v = (b2 shl 16) or (b1 shl 8) or b0
                    dst[i] = (v / 8388608f).coerceIn(-1f, 1f)
                }
            }
            C.ENCODING_PCM_32BIT -> {
                for (i in 0 until sampleCount) {
                    val o = i * 4
                    val v = (src[o].toInt() and 0xFF) or
                        ((src[o + 1].toInt() and 0xFF) shl 8) or
                        ((src[o + 2].toInt() and 0xFF) shl 16) or
                        (src[o + 3].toInt() shl 24)
                    dst[i] = (v.toDouble() / 2147483648.0).toFloat().coerceIn(-1f, 1f)
                }
            }
            C.ENCODING_PCM_FLOAT -> {
                for (i in 0 until sampleCount) {
                    val o = i * 4
                    val bits = (src[o].toInt() and 0xFF) or
                        ((src[o + 1].toInt() and 0xFF) shl 8) or
                        ((src[o + 2].toInt() and 0xFF) shl 16) or
                        (src[o + 3].toInt() shl 24)
                    val f = Float.fromBits(bits)
                    dst[i] = if (f.isFinite()) f.coerceIn(-1f, 1f) else 0f
                }
            }
        }
    }

    override fun onFlush() {
        carryLen = 0
        if (inputChannels > 0) {
            NativeBridge.resetHrtfSession()
        }
    }

    override fun onReset() {
        val hadActive = inputChannels > 0
        inputChannels = 0
        inputEncoding = C.ENCODING_INVALID
        activeInputChannels = 0
        carryLen = 0
        if (hadActive) {
            NativeBridge.resetHrtfSession()
        }
    }

    companion object {
        val SUPPORTED_CHANNEL_COUNTS: Set<Int> = NativeBridge.SUPPORTED_HRTF_CHANNELS
        val SUPPORTED_PCM_ENCODINGS: Set<Int> = setOf(
            C.ENCODING_PCM_16BIT,
            C.ENCODING_PCM_24BIT,
            C.ENCODING_PCM_32BIT,
            C.ENCODING_PCM_FLOAT,
        )
        const val MIN_SAMPLE_RATE_HZ: Int = 8_000
        const val MAX_SAMPLE_RATE_HZ: Int = 192_000
        const val MAX_SAFE_PEAK_82DBA: Float = 0.12589254f
    }
}

/**
 * Non-bypassable AudioSink guard wrapping ExoPlayer's DefaultAudioSink:
 *  - Rejects ALL compressed/passthrough formats with SINK_FORMAT_UNSUPPORTED
 *  - Rejects unsupported PCM encodings, channel counts, or invalid sample rates
 *  - Forces AudioOffloadSupport.DEFAULT_UNSUPPORTED and OFFLOAD_MODE_DISABLED
 * so every audio sample is guaranteed to decode to PCM and traverse HrtfAcousticAudioProcessor (<= 82.0 dBA).
 */
@OptIn(UnstableApi::class)
class AcousticSafetyAudioSink(
    delegate: AudioSink,
) : ForwardingAudioSink(delegate) {
    override fun supportsFormat(format: Format): Boolean =
        isSafePcmFormat(format, requireExplicitSampleRate = false) && super.supportsFormat(format)

    override fun getFormatSupport(format: Format): Int =
        if (isSafePcmFormat(format, requireExplicitSampleRate = false)) {
            super.getFormatSupport(format)
        } else {
            AudioSink.SINK_FORMAT_UNSUPPORTED
        }

    override fun getFormatOffloadSupport(format: Format): AudioOffloadSupport =
        AudioOffloadSupport.DEFAULT_UNSUPPORTED

    override fun setOffloadMode(offloadMode: Int) {
        super.setOffloadMode(DefaultAudioSink.OFFLOAD_MODE_DISABLED)
    }

    override fun enableTunnelingV21() {
        super.disableTunneling()
        throw UnsupportedOperationException(
            "FAIL-CLOSED: hardware audio tunneling is disabled to enforce <= 82.0 dBA limiter",
        )
    }

    @Throws(AudioSink.ConfigurationException::class)
    override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
        if (!isSafePcmFormat(inputFormat, requireExplicitSampleRate = true)) {
            throw AudioSink.ConfigurationException(
                "FAIL-CLOSED: acoustic safety sink rejected unsupported or compressed audio format",
                inputFormat,
            )
        }
        super.configure(inputFormat, specifiedBufferSize, outputChannels)
    }

    companion object {
        fun isSafePcmFormat(format: Format, requireExplicitSampleRate: Boolean = true): Boolean {
            if (format.sampleMimeType != MimeTypes.AUDIO_RAW) return false
            if (format.pcmEncoding !in HrtfAcousticAudioProcessor.SUPPORTED_PCM_ENCODINGS) return false
            if (format.channelCount !in HrtfAcousticAudioProcessor.SUPPORTED_CHANNEL_COUNTS) return false
            val rate = format.sampleRate
            return if (requireExplicitSampleRate) {
                rate in HrtfAcousticAudioProcessor.MIN_SAMPLE_RATE_HZ..HrtfAcousticAudioProcessor.MAX_SAMPLE_RATE_HZ
            } else {
                rate == Format.NO_VALUE ||
                    rate in HrtfAcousticAudioProcessor.MIN_SAMPLE_RATE_HZ..HrtfAcousticAudioProcessor.MAX_SAMPLE_RATE_HZ
            }
        }
    }
}
