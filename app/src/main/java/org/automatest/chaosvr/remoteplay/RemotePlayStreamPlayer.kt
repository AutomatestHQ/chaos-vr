// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.remoteplay

import android.media.MediaCodec
import android.media.MediaFormat
import android.view.Surface
import org.automatest.chaosvr.media.RemotePlaySessionConfig
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLException

/**
 * Hardware MediaCodec low-latency decoder + incremental `!I` length-prefixed CVRP stream client:
 * - Feeds decoded video frames directly onto ChaosVrGlRenderer's OES Surface.
 * - Routes 7.1/stereo PCM unconditionally through RemotePlayAudioSink (<= 82.0 dBA limiter).
 * - Uses a conflated latest-wins single-thread executor for gamepad input (zero unbounded thread creation).
 * - Serializes MediaCodec access under [codecLock], tracks active HttpsURLConnection for instant stop(),
 *   and guards teardown with [sessionGeneration] so stale workers never tear down a newer session.
 */
class RemotePlayStreamPlayer(
    private val apiClient: RemotePlayApiClient,
    private val onDepthMap: (depthU8: ByteArray, width: Int, height: Int) -> Unit,
    private val onStatusUpdate: (fps: Float, rttMs: Int) -> Unit,
    private val headQuatProvider: () -> FloatArray,
    private val onVideoSizeChanged: ((width: Int, height: Int) -> Unit)? = null,
    private val onFatalError: ((String) -> Unit)? = null,
) {
    private val lifecycleLock = Any()
    private val codecLock = Any()
    private val running = AtomicBoolean(false)
    private val sessionGeneration = AtomicLong(0L)
    private val activeConnectionRef = AtomicReference<HttpsURLConnection?>(null)
    private val audioSink = RemotePlayAudioSink()
    private var decoder: MediaCodec? = null
    private var decoderWidth = 0
    private var decoderHeight = 0
    private var decoderMaxInputSize = 0
    private var workerThread: Thread? = null
    private var targetSurface: Surface? = null
    private var activeMimeType: String = MediaFormat.MIMETYPE_VIDEO_AVC

    private val inputExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "ChaosVR-RemotePlay-Input").apply { isDaemon = true }
    }
    private val pendingInputJson = AtomicReference<String?>(null)
    private val inputDrainScheduled = AtomicBoolean(false)

    fun attachSurface(surface: Surface) {
        synchronized(codecLock) {
            if (targetSurface !== surface) {
                targetSurface = surface
                releaseDecoderLocked()
            }
        }
    }

    fun start(
        config: RemotePlaySessionConfig,
        mimeType: String = MediaFormat.MIMETYPE_VIDEO_AVC,
        synthetic: Boolean = false,
    ) = synchronized(lifecycleLock) {
        if (!running.compareAndSet(false, true)) return@synchronized
        val myGen = sessionGeneration.incrementAndGet()
        activeMimeType = mimeType
        audioSink.start()
        workerThread = Thread({
            var frameCount = 0L
            var fpsWindowStartMs = System.currentTimeMillis()
            var lastPacketMs = fpsWindowStartMs
            try {
                if (!synthetic) {
                    val started = try {
                        apiClient.startSession(config)
                    } catch (sec: SecurityException) {
                        onFatalError?.invoke("Console stream auth rejected: ${sec.message ?: "security error"}")
                        return@Thread
                    } catch (ssl: SSLException) {
                        onFatalError?.invoke("Console stream TLS verification failed")
                        return@Thread
                    }
                    if (!started) {
                        onFatalError?.invoke("Companion rejected console stream start")
                        return@Thread
                    }
                }
                initDecoder(
                    activeMimeType,
                    RemotePlayAndroidHost.STREAM_WIDTH,
                    RemotePlayAndroidHost.STREAM_HEIGHT,
                    MIN_CODEC_INPUT_BYTES,
                )
                while (running.get() && sessionGeneration.get() == myGen) {
                    try {
                        apiClient.streamFrames(
                            maxFrames = 60,
                            synthetic = synthetic,
                            activeConnectionRef = activeConnectionRef,
                        ) { pkt ->
                            if (!running.get() || sessionGeneration.get() != myGen) return@streamFrames false
                            val nowMs = System.currentTimeMillis()
                            val frameDeltaMs = (nowMs - lastPacketMs).toInt().coerceIn(0, 5_000)
                            lastPacketMs = nowMs
                            if (pkt.videoPayload.isNotEmpty()) {
                                feedVideoAccessUnit(
                                    pkt.videoPayload,
                                    pkt.ptsMs * 1000L,
                                    pkt.width,
                                    pkt.height,
                                )
                                frameCount++
                            }
                            if (pkt.depthU8Payload.isNotEmpty()) {
                                CvrpPacketCodec.resolveDepthDimensions(
                                    pkt.depthU8Payload,
                                    pkt.width,
                                    pkt.height,
                                )?.let { (resolvedDepth, dw, dh) ->
                                    onDepthMap(resolvedDepth, dw, dh)
                                }
                            }
                            if (pkt.audioPcmF32Le.isNotEmpty() && pkt.audioChannels > 0) {
                                val q = headQuatProvider()
                                audioSink.writeCvrpAudio(
                                    inputChannels = pkt.audioChannels,
                                    pcmF32LeBytes = pkt.audioPcmF32Le,
                                    qx = q.getOrElse(0) { 0f },
                                    qy = q.getOrElse(1) { 0f },
                                    qz = q.getOrElse(2) { 0f },
                                    qw = q.getOrElse(3) { 1f },
                                    roomPreset = config.roomPresetIndex,
                                )
                            }
                            val elapsed = nowMs - fpsWindowStartMs
                            if (elapsed >= 500L) {
                                val fps = (frameCount * 1000f) / elapsed.coerceAtLeast(1L)
                                onStatusUpdate(fps, frameDeltaMs)
                                frameCount = 0L
                                fpsWindowStartMs = nowMs
                            }
                            running.get() && sessionGeneration.get() == myGen
                        }
                    } catch (sec: SecurityException) {
                        onFatalError?.invoke("Console stream HMAC verification failed")
                        break
                    } catch (ssl: SSLException) {
                        onFatalError?.invoke("Console stream TLS pin verification failed")
                        break
                    } catch (io: IOException) {
                        if (!running.get() || sessionGeneration.get() != myGen) break
                        val msg = io.message.orEmpty()
                        if (msg.contains("HTTP 401") || msg.contains("HTTP 403") || msg.contains("HTTP 409")) {
                            onFatalError?.invoke("Console stream rejected ($msg)")
                            break
                        }
                        try {
                            Thread.sleep(50L)
                        } catch (_: InterruptedException) {
                            break
                        }
                    } catch (_: Throwable) {
                        if (!running.get() || sessionGeneration.get() != myGen) break
                        try {
                            Thread.sleep(50L)
                        } catch (_: InterruptedException) {
                            break
                        }
                    }
                }
            } finally {
                if (sessionGeneration.get() == myGen) {
                    synchronized(codecLock) {
                        releaseDecoderLocked()
                    }
                    synchronized(lifecycleLock) {
                        if (sessionGeneration.get() == myGen) {
                            audioSink.release()
                            running.set(false)
                        }
                    }
                    if (!synthetic) {
                        try {
                            apiClient.stopSession()
                        } catch (_: Throwable) {
                        }
                    }
                }
            }
        }, "ChaosVR-RemotePlay-CVRP").apply {
            isDaemon = true
            start()
        }
    }

    /**
     * Conflated latest-wins gamepad input dispatch: never spawns unbounded threads
     * and never overwrites a newer snapshot during drain rescheduling.
     */
    fun sendGamepadInput(jsonPayload: String) {
        if (!running.get()) return
        pendingInputJson.set(jsonPayload)
        scheduleInputDrain()
    }

    private fun scheduleInputDrain() {
        if (!running.get() || !inputDrainScheduled.compareAndSet(false, true)) return
        try {
            inputExecutor.execute {
                try {
                    while (running.get()) {
                        val latest = pendingInputJson.getAndSet(null) ?: break
                        try {
                            apiClient.sendInput(latest)
                        } catch (_: Throwable) {
                        }
                    }
                } finally {
                    inputDrainScheduled.set(false)
                    if (running.get() && pendingInputJson.get() != null) {
                        scheduleInputDrain()
                    }
                }
            }
        } catch (_: Throwable) {
            inputDrainScheduled.set(false)
        }
    }

    fun stop() {
        val threadToJoin: Thread?
        synchronized(lifecycleLock) {
            sessionGeneration.incrementAndGet()
            running.set(false)
            pendingInputJson.set(null)
            threadToJoin = workerThread
            workerThread = null
            activeConnectionRef.getAndSet(null)?.let { conn ->
                try {
                    conn.disconnect()
                } catch (_: Throwable) {
                }
            }
            threadToJoin?.interrupt()
        }
        if (threadToJoin != null && threadToJoin !== Thread.currentThread()) {
            try {
                threadToJoin.join(STOP_JOIN_TIMEOUT_MS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
        synchronized(codecLock) {
            releaseDecoderLocked()
        }
        synchronized(lifecycleLock) {
            audioSink.release()
        }
    }

    fun shutdown() {
        stop()
        inputExecutor.shutdownNow()
    }

    private fun initDecoder(mimeType: String, width: Int, height: Int, requiredInputBytes: Int) {
        synchronized(codecLock) {
            val surf = targetSurface ?: return
            releaseDecoderLocked()
            val maxInput = maxOf(MIN_CODEC_INPUT_BYTES, requiredInputBytes)
            val format = MediaFormat.createVideoFormat(mimeType, width, height).apply {
                setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                setInteger(MediaFormat.KEY_PRIORITY, 0)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, maxInput)
            }
            val created = MediaCodec.createDecoderByType(mimeType).apply {
                configure(format, surf, null, 0)
                start()
            }
            decoder = created
            decoderWidth = width
            decoderHeight = height
            decoderMaxInputSize = maxInput
            onVideoSizeChanged?.invoke(width, height)
        }
    }

    private fun feedVideoAccessUnit(data: ByteArray, ptsUs: Long, width: Int, height: Int) {
        val targetW = if (width >= 16) width else RemotePlayAndroidHost.STREAM_WIDTH
        val targetH = if (height >= 16) height else RemotePlayAndroidHost.STREAM_HEIGHT
        synchronized(codecLock) {
            if (decoder == null || targetW != decoderWidth || targetH != decoderHeight || data.size > decoderMaxInputSize) {
                initDecoder(activeMimeType, targetW, targetH, data.size)
            }
            val codec = decoder ?: return
            val inIdx = codec.dequeueInputBuffer(8_000L)
            if (inIdx >= 0) {
                val buf = codec.getInputBuffer(inIdx)
                if (buf != null && buf.capacity() >= data.size) {
                    buf.clear()
                    buf.put(data)
                    codec.queueInputBuffer(inIdx, 0, data.size, ptsUs, 0)
                } else {
                    codec.queueInputBuffer(inIdx, 0, 0, ptsUs, 0)
                }
            }
            val info = MediaCodec.BufferInfo()
            var outIdx = codec.dequeueOutputBuffer(info, 0L)
            while (outIdx >= 0) {
                codec.releaseOutputBuffer(outIdx, true)
                outIdx = codec.dequeueOutputBuffer(info, 0L)
            }
        }
    }

    private fun releaseDecoderLocked() {
        try {
            decoder?.stop()
        } catch (_: Throwable) {
        }
        try {
            decoder?.release()
        } catch (_: Throwable) {
        }
        decoder = null
        decoderWidth = 0
        decoderHeight = 0
        decoderMaxInputSize = 0
    }

    companion object {
        const val STOP_JOIN_TIMEOUT_MS = 1_000L
        const val MIN_CODEC_INPUT_BYTES = 2 * 1024 * 1024
    }
}
