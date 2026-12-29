// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.remoteplay

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import org.automatest.chaosvr.NativeBridge

/**
 * Low-latency stereo AudioTrack sink that routes every CVRP audio frame unconditionally through
 * NativeBridge.mixRemotePlaySurround71 (enforcing the <= 82.0 dBA kid-safe limiter).
 * Phone-Only Standalone preserves COPPA zero-mic compliance (ADR-019) without RECORD_AUDIO.
 */
class RemotePlayAudioSink(private val sampleRateHz: Int = 48_000) {
    private val trackLock = Any()
    private var audioTrack: AudioTrack? = null
    @Volatile var lastWriteStatus: Int = 0
        private set

    fun start() = synchronized(trackLock) {
        if (audioTrack != null) return@synchronized
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRateHz,
            AudioFormat.CHANNEL_OUT_STEREO,
            AudioFormat.ENCODING_PCM_FLOAT,
        ).coerceAtLeast(4096)
        audioTrack = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_GAME)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setSampleRate(sampleRateHz)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .build(),
            )
            .setBufferSizeInBytes(minBuf * 2)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            .build()
            .also { it.play() }
    }

    fun writeCvrpAudio(
        inputChannels: Int,
        pcmF32LeBytes: ByteArray,
        qx: Float,
        qy: Float,
        qz: Float,
        qw: Float,
        roomPreset: Int,
    ): Int {
        if (pcmF32LeBytes.isEmpty() || inputChannels <= 0) return 0
        val samples = CvrpPacketCodec.decodePcmF32Le(pcmF32LeBytes)
        val safeStereo = NativeBridge.mixRemotePlaySurround71(
            inputChannels = inputChannels,
            interleavedPcm = samples,
            sampleRateHz = sampleRateHz,
            qx = qx,
            qy = qy,
            qz = qz,
            qw = qw,
            roomPreset = roomPreset,
        )
        if (safeStereo.isEmpty()) return 0
        return synchronized(trackLock) {
            val track = audioTrack ?: return@synchronized 0
            val written = track.write(safeStereo, 0, safeStereo.size, AudioTrack.WRITE_NON_BLOCKING)
            lastWriteStatus = written
            if (written < 0) {
                android.util.Log.w("RemotePlayAudioSink", "AudioTrack.write returned error code $written")
            }
            written
        }
    }

    fun release() = synchronized(trackLock) {
        try {
            audioTrack?.stop()
        } catch (_: Throwable) {
        }
        try {
            audioTrack?.release()
        } catch (_: Throwable) {
        }
        audioTrack = null
        lastWriteStatus = 0
    }
}
