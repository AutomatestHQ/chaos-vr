// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.media

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import org.automatest.chaosvr.NativeBridge
import org.automatest.chaosvr.gl.ImuSensorDriver
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Media3 AudioProcessor routing decoded PCM (16/24/32-bit int & float, 1..8 channels) through
 * NativeBridge.mixHrtfSurround() with live IMU head pose and mandatory <= 82.0 dBA cap
 * directly on ExoPlayer's unified media clock (eliminates VFR/MKV A/V drift).
 *
 * Fails closed (throws UnhandledAudioFormatException) on unsupported/passthrough encodings so
 * audio can never bypass the acoustic limiter, and preserves sub-frame carry bytes across buffers.
 */
@OptIn(UnstableApi::class)
class HrtfAcousticAudioProcessor(
    private val imuDriver: ImuSensorDriver,
) : BaseAudioProcessor() {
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
        if (inputAudioFormat.channelCount !in setOf(1, 2, 6, 8)) {
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        inputChannels = inputAudioFormat.channelCount
        inputEncoding = enc
        bytesPerSample = bps
        activeInputChannels = inputChannels
        sampleRateHz = inputAudioFormat.sampleRate.coerceAtLeast(8_000)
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

        imuDriver.getHeadQuaternion(headQuat)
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

        val out = replaceOutputBuffer(safeStereo.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (sample in safeStereo) {
            out.putShort((sample.coerceIn(-1f, 1f) * 32767f).toInt().toShort())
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
}
