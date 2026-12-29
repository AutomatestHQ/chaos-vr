// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.media

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import org.automatest.chaosvr.NativeBridge
import org.automatest.chaosvr.gl.ImuSensorDriver
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.min

/**
 * Decodes local movie multi-channel audio (5.1 / 7.1 / stereo / mono) via MediaExtractor + MediaCodec,
 * routes every frame through NativeBridge.mixHrtfSurround() with live IMU head pose and mandatory
 * <= 82.0 dBA AcousticSafetyLimiter cap, and outputs binaural stereo via AudioTrack.
 */
class SurroundAudioDecoder(
    private val context: Context,
    private val imuDriver: ImuSensorDriver,
) {
    private val running = AtomicBoolean(false)
    private val paused = AtomicBoolean(false)
    @Volatile var roomPresetIndex: Int = 1 // 0=DRY, 1=WARM, 2=HALL
    @Volatile var looping: Boolean = true
    private var workerThread: Thread? = null
    @Volatile private var activeChannelCount: Int = 0
    private val seekTargetUs = AtomicLong(-1L)
    private val sessionGen = AtomicLong(0L)

    fun channelCount(): Int = activeChannelCount

    fun start(file: File?, uri: Uri?, initialSeekMs: Long = 0L): Boolean {
        stop()
        val extractor = MediaExtractor()
        return try {
            when {
                file != null && file.isFile -> extractor.setDataSource(file.absolutePath)
                uri != null -> extractor.setDataSource(context, uri, null)
                else -> {
                    extractor.release()
                    return false
                }
            }
            startWithExtractor(extractor, initialSeekMs)
        } catch (_: Throwable) {
            try {
                extractor.release()
            } catch (_: Throwable) {
            }
            activeChannelCount = 0
            false
        }
    }

    fun startStream(dataSource: MediaDataSource, initialSeekMs: Long = 0L): Boolean {
        stop()
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(dataSource)
            startWithExtractor(extractor, initialSeekMs)
        } catch (_: Throwable) {
            try {
                extractor.release()
            } catch (_: Throwable) {
            }
            try {
                dataSource.close()
            } catch (_: Throwable) {
            }
            activeChannelCount = 0
            false
        }
    }

    private fun startWithExtractor(extractor: MediaExtractor, initialSeekMs: Long): Boolean {
        var codec: MediaCodec? = null
        return try {
            var audioTrackIndex = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    audioTrackIndex = i
                    format = f
                    break
                }
            }
            if (audioTrackIndex < 0 || format == null) {
                extractor.release()
                return false
            }
            val mime = format.getString(MediaFormat.KEY_MIME) ?: run {
                extractor.release()
                return false
            }
            val sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            if (channels !in HrtfAcousticAudioProcessor.SUPPORTED_CHANNEL_COUNTS ||
                sampleRate !in HrtfAcousticAudioProcessor.MIN_SAMPLE_RATE_HZ..HrtfAcousticAudioProcessor.MAX_SAMPLE_RATE_HZ
            ) {
                extractor.release()
                return false
            }
            activeChannelCount = channels
            extractor.selectTrack(audioTrackIndex)
            if (initialSeekMs > 0L) {
                extractor.seekTo(initialSeekMs * 1000L, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
            }
            seekTargetUs.set(-1L)

            val createdCodec = MediaCodec.createDecoderByType(mime)
            codec = createdCodec
            createdCodec.configure(format, null, null, 0)
            createdCodec.start()

            val myGen = sessionGen.incrementAndGet()
            running.set(true)
            paused.set(false)
            workerThread = Thread({
                decodeLoop(extractor, createdCodec, sampleRate, channels, myGen)
            }, "chaosvr-hrtf-audio").apply { start() }
            true
        } catch (_: Throwable) {
            try {
                codec?.stop()
            } catch (_: Throwable) {
            }
            try {
                codec?.release()
            } catch (_: Throwable) {
            }
            try {
                extractor.release()
            } catch (_: Throwable) {
            }
            activeChannelCount = 0
            false
        }
    }

    fun setPaused(isPaused: Boolean) {
        paused.set(isPaused)
    }

    fun seekToMs(positionMs: Long) {
        seekTargetUs.set((positionMs.coerceAtLeast(0L)) * 1000L)
    }

    fun stop() {
        sessionGen.incrementAndGet()
        running.set(false)
        paused.set(false)
        seekTargetUs.set(-1L)
        workerThread?.let { t ->
            t.interrupt()
            try {
                t.join(1_500L)
            } catch (_: InterruptedException) {
            }
        }
        workerThread = null
        activeChannelCount = 0
    }

    private fun decodeLoop(
        extractor: MediaExtractor,
        codec: MediaCodec,
        sampleRate: Int,
        channels: Int,
        myGen: Long,
    ) {
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_STEREO,
            AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(4096)
        val audioTrack = try {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(sampleRate)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .build(),
                )
                .setBufferSizeInBytes(minBuf * 2)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
                .apply { play() }
        } catch (_: Throwable) {
            null
        }

        val info = MediaCodec.BufferInfo()
        val headQuat = FloatArray(4)
        var inputDone = false
        var trackPaused = false
        var curChannels = channels
        var curSampleRate = sampleRate
        var curPcmEncoding = AudioFormat.ENCODING_PCM_16BIT
        if (sessionGen.get() == myGen) {
            NativeBridge.resetHrtfSession()
        }

        try {
            while (running.get() && sessionGen.get() == myGen) {
                if (paused.get()) {
                    if (!trackPaused) {
                        try {
                            audioTrack?.pause()
                            audioTrack?.flush()
                        } catch (_: Throwable) {
                        }
                        trackPaused = true
                    }
                    Thread.sleep(20L)
                    continue
                }
                if (trackPaused) {
                    try {
                        audioTrack?.play()
                    } catch (_: Throwable) {
                    }
                    trackPaused = false
                }
                val reqSeek = seekTargetUs.getAndSet(-1L)
                if (reqSeek >= 0L) {
                    try {
                        audioTrack?.pause()
                        audioTrack?.flush()
                        audioTrack?.play()
                    } catch (_: Throwable) {
                    }
                    extractor.seekTo(reqSeek, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                    codec.flush()
                    NativeBridge.resetHrtfSession()
                    inputDone = false
                }
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(10_000L)
                    if (inIdx >= 0) {
                        val buf = codec.getInputBuffer(inIdx)
                        if (buf != null) {
                            val read = extractor.readSampleData(buf, 0)
                            if (read < 0) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                codec.queueInputBuffer(inIdx, 0, read, extractor.sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }
                }
                val outIdx = codec.dequeueOutputBuffer(info, 10_000L)
                if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val outFmt = codec.outputFormat
                    if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                        curChannels = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    }
                    if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                        curSampleRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    }
                    curPcmEncoding = if (outFmt.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                        outFmt.getInteger(MediaFormat.KEY_PCM_ENCODING)
                    } else {
                        AudioFormat.ENCODING_PCM_16BIT
                    }
                    if (curChannels !in HrtfAcousticAudioProcessor.SUPPORTED_CHANNEL_COUNTS ||
                        curSampleRate !in HrtfAcousticAudioProcessor.MIN_SAMPLE_RATE_HZ..HrtfAcousticAudioProcessor.MAX_SAMPLE_RATE_HZ ||
                        curSampleRate != sampleRate ||
                        (curPcmEncoding != AudioFormat.ENCODING_PCM_16BIT &&
                            curPcmEncoding != AudioFormat.ENCODING_PCM_FLOAT)
                    ) {
                        if (sessionGen.get() == myGen) {
                            running.set(false)
                        }
                        break
                    }
                    if (sessionGen.get() == myGen) {
                        activeChannelCount = curChannels
                    }
                } else if (outIdx >= 0) {
                    val outBuf = codec.getOutputBuffer(outIdx)
                    if (outBuf != null && info.size > 0 && audioTrack != null) {
                        val pcmBytes = ByteArray(info.size)
                        outBuf.position(info.offset)
                        outBuf.get(pcmBytes, 0, info.size)
                        val floats = if (curPcmEncoding == AudioFormat.ENCODING_PCM_FLOAT) {
                            val sampleCount = pcmBytes.size / 4
                            FloatArray(sampleCount) { i ->
                                val o = i * 4
                                val bits = (pcmBytes[o].toInt() and 0xFF) or
                                    ((pcmBytes[o + 1].toInt() and 0xFF) shl 8) or
                                    ((pcmBytes[o + 2].toInt() and 0xFF) shl 16) or
                                    (pcmBytes[o + 3].toInt() shl 24)
                                val f = Float.fromBits(bits)
                                if (f.isFinite()) f.coerceIn(-1f, 1f) else 0f
                            }
                        } else {
                            val sampleCount = pcmBytes.size / 2
                            FloatArray(sampleCount) { i ->
                                val lo = pcmBytes[i * 2].toInt() and 0xFF
                                val hi = pcmBytes[i * 2 + 1].toInt() shl 8
                                ((hi or lo).toShort()).toFloat() / 32768f
                            }
                        }
                        imuDriver.getHeadQuaternion(headQuat)
                        val safeStereo = NativeBridge.mixHrtfSurround(
                            channelCount = curChannels,
                            interleavedPcm = floats,
                            sampleRateHz = curSampleRate,
                            qx = headQuat[0],
                            qy = headQuat[1],
                            qz = headQuat[2],
                            qw = headQuat[3],
                            roomPreset = roomPresetIndex,
                        )
                        val pcm16 = ShortArray(safeStereo.size) { i ->
                            val s = safeStereo[i]
                            val clamped = if (s.isFinite()) {
                                s.coerceIn(
                                    -HrtfAcousticAudioProcessor.MAX_SAFE_PEAK_82DBA,
                                    HrtfAcousticAudioProcessor.MAX_SAFE_PEAK_82DBA,
                                )
                            } else {
                                0f
                            }
                            (clamped * 32767f).toInt().toShort()
                        }
                        var written = 0
                        while (written < pcm16.size && running.get() && !paused.get()) {
                            val chunk = min(pcm16.size - written, 2048)
                            val n = audioTrack.write(pcm16, written, chunk)
                            if (n <= 0) break
                            written += n
                        }
                    }
                    codec.releaseOutputBuffer(outIdx, false)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        if (looping) {
                            extractor.seekTo(0L, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                            codec.flush()
                            NativeBridge.resetHrtfSession()
                            inputDone = false
                        } else {
                            running.set(false)
                            break
                        }
                    }
                }
            }
        } catch (_: Throwable) {
            // Headless environments or EOF exits cleanly.
        } finally {
            try {
                audioTrack?.stop()
                audioTrack?.release()
            } catch (_: Throwable) {
            }
            try {
                codec.stop()
                codec.release()
            } catch (_: Throwable) {
            }
            try {
                extractor.release()
            } catch (_: Throwable) {
            }
        }
    }
}
