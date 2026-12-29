// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.ui

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import org.automatest.chaosvr.safety.AcousticSafetyBus
import kotlin.math.PI
import kotlin.math.sin

/**
 * Pure procedural chiptune/chime SFX engine unconditionally piped through AcousticSafetyBus
 * (hard <= 82.0 dBA cap at 100 dB/mW sensitivity) before playback.
 */
class SafeRetroAudioEngine(
    private val acousticBus: AcousticSafetyBus,
) {
    fun playBlockPlace() = playNotes(floatArrayOf(330f, 440f), 55)
    fun playBeaconChime() = playNotes(floatArrayOf(523.25f, 659.25f, 783.99f), 70)
    fun playSpritePop() = playNotes(floatArrayOf(660f, 990f), 60)
    fun playWorldSwitch() = playNotes(floatArrayOf(392f, 523.25f), 50)
    fun playUnlockChime() = playNotes(floatArrayOf(440f, 554.37f, 659.25f), 65)
    fun playDeckDismiss() = playNotes(floatArrayOf(440f, 330f), 55)
    fun playDwellLock() = playNotes(floatArrayOf(587f, 880f), 55)

    private fun playNotes(freqs: FloatArray, noteMs: Int) {
        val sampleRate = DEFAULT_SAMPLE_RATE
        val stereo = synthesizeSafeStereoPcm(acousticBus, freqs, noteMs, sampleRate)
        val pcm16 = floatToPcm16(stereo)
        Thread {
            try {
                val track = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_GAME)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build(),
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setSampleRate(sampleRate)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                            .build(),
                    )
                    .setBufferSizeInBytes(pcm16.size * 2)
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build()
                track.write(pcm16, 0, pcm16.size)
                track.play()
                Thread.sleep((freqs.size * noteMs + 40).toLong())
                track.release()
            } catch (_: Throwable) {
                // Headless/emulator environments without audio sink fail softly.
            }
        }.start()
    }

    companion object {
        const val DEFAULT_SAMPLE_RATE = 22_050

        fun synthesizeSafeStereoPcm(
            bus: AcousticSafetyBus,
            freqsHz: FloatArray,
            noteDurationMs: Int,
            sampleRateHz: Int = DEFAULT_SAMPLE_RATE,
        ): FloatArray {
            val framesPerNote = ((sampleRateHz * noteDurationMs) / 1000).coerceAtLeast(16)
            val totalFrames = framesPerNote * freqsHz.size
            val rawStereo = FloatArray(totalFrames * 2)
            for (n in freqsHz.indices) {
                val freq = freqsHz[n].toDouble()
                for (i in 0 until framesPerNote) {
                    val t = i.toDouble() / sampleRateHz.toDouble()
                    val env = sin(PI * i.toDouble() / framesPerNote.toDouble()).toFloat()
                    val sample = (sin(2.0 * PI * freq * t) * 0.55 * env).toFloat()
                    val base = (n * framesPerNote + i) * 2
                    rawStereo[base] = sample
                    rawStereo[base + 1] = sample
                }
            }
            return bus.submitStereoPcm(rawStereo, sampleRateHz)
        }

        fun floatToPcm16(samples: FloatArray): ShortArray = ShortArray(samples.size) { i ->
            (samples[i].coerceIn(-1f, 1f) * 32767f).toInt().toShort()
        }
    }
}
