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
 * Media3 AudioProcessor routing decoded 16-bit PCM (1..8 channels) through
 * NativeBridge.mixHrtfSurround() with live IMU head pose and mandatory <= 82.0 dBA cap
 * directly on ExoPlayer's unified media clock (eliminates VFR/MKV A/V drift).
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
    private var sampleRateHz: Int = 48_000

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT || inputAudioFormat.channelCount !in 1..8) {
            inputChannels = 0
            activeInputChannels = 0
            return AudioProcessor.AudioFormat.NOT_SET
        }
        inputChannels = inputAudioFormat.channelCount
        activeInputChannels = inputChannels
        sampleRateHz = inputAudioFormat.sampleRate.coerceAtLeast(8_000)
        return AudioProcessor.AudioFormat(
            sampleRateHz,
            /* channelCount = */ 2,
            C.ENCODING_PCM_16BIT,
        )
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val ch = inputChannels
        if (ch <= 0) return
        val remaining = inputBuffer.remaining()
        val frameBytes = ch * 2
        val frames = remaining / frameBytes
        if (frames <= 0) {
            inputBuffer.position(inputBuffer.limit())
            return
        }

        val floatCount = frames * ch
        val floats = FloatArray(floatCount)
        val prevOrder = inputBuffer.order()
        inputBuffer.order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until floatCount) {
            floats[i] = inputBuffer.short.toFloat() / 32768f
        }
        val consumed = frames * frameBytes
        val leftover = remaining - consumed
        if (leftover > 0) {
            inputBuffer.position(inputBuffer.position() + leftover)
        }
        inputBuffer.order(prevOrder)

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

    override fun onFlush() {
        NativeBridge.resetHrtfSession()
    }

    override fun onReset() {
        inputChannels = 0
        activeInputChannels = 0
        NativeBridge.resetHrtfSession()
    }
}
