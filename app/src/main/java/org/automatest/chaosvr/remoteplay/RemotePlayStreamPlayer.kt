// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.remoteplay

import android.media.MediaCodec
import android.media.MediaFormat
import android.view.Surface
import org.automatest.chaosvr.media.RemotePlaySessionConfig
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Hardware MediaCodec low-latency decoder + incremental `!I` length-prefixed CVRP stream client:
 * - Feeds decoded video frames directly onto ChaosVrGlRenderer's OES Surface (zero compressed-bitstream luma probing!).
 * - Routes 7.1/stereo PCM unconditionally through RemotePlayAudioSink (<= 82.0 dBA limiter).
 * - Uses a conflated latest-wins single-thread executor for gamepad input (zero unbounded thread creation).
 * - Serializes start/stop/teardown under [lifecycleLock] with bounded worker join(1000ms).
 */
class RemotePlayStreamPlayer(
    private val apiClient: RemotePlayApiClient,
    private val onDepthMap: (depthU8: ByteArray, width: Int, height: Int) -> Unit,
    private val onStatusUpdate: (fps: Float, rttMs: Int) -> Unit,
    private val headQuatProvider: () -> FloatArray,
    private val onFrameLumaVariance: ((Float) -> Unit)? = null,
) {
    private val lifecycleLock = Any()
    private val running = AtomicBoolean(false)
    private val audioSink = RemotePlayAudioSink()
    private var decoder: MediaCodec? = null
    private var workerThread: Thread? = null
    private var targetSurface: Surface? = null
    private var activeMimeType: String = MediaFormat.MIMETYPE_VIDEO_AVC

    private val inputExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "ChaosVR-RemotePlay-Input").apply { isDaemon = true }
    }
    private val pendingInputJson = AtomicReference<String?>(null)
    private val inputDrainScheduled = AtomicBoolean(false)

    fun attachSurface(surface: Surface) {
        synchronized(lifecycleLock) {
            targetSurface = surface
        }
    }

    fun start(
        config: RemotePlaySessionConfig,
        mimeType: String = MediaFormat.MIMETYPE_VIDEO_AVC,
        synthetic: Boolean = false,
    ) = synchronized(lifecycleLock) {
        if (!running.compareAndSet(false, true)) return@synchronized
        activeMimeType = mimeType
        audioSink.start()
        workerThread = Thread({
            var frameCount = 0L
            var fpsWindowStartMs = System.currentTimeMillis()
            try {
                if (!synthetic) {
                    apiClient.startSession(config)
                }
                initDecoder(
                    activeMimeType,
                    RemotePlayAndroidHost.STREAM_WIDTH,
                    RemotePlayAndroidHost.STREAM_HEIGHT,
                )
                while (running.get()) {
                    val t0 = System.currentTimeMillis()
                    try {
                        apiClient.streamFrames(
                            maxFrames = 60,
                            synthetic = synthetic,
                        ) { pkt ->
                            if (!running.get()) return@streamFrames false
                            val rttMs = (System.currentTimeMillis() - t0).toInt().coerceAtLeast(0)
                            if (pkt.videoPayload.isNotEmpty()) {
                                feedVideoAccessUnit(
                                    pkt.videoPayload,
                                    pkt.ptsMs * 1000L,
                                    pkt.width,
                                    pkt.height,
                                )
                                frameCount++
                            } else {
                                onFrameLumaVariance?.invoke(0f)
                            }
                            if (pkt.depthU8Payload.isNotEmpty()) {
                                CvrpPacketCodec.resolveDepthDimensions(
                                    pkt.depthU8Payload,
                                    pkt.width,
                                    pkt.height,
                                )?.let { (resolvedDepth, dw, dh) ->
                                    onDepthMap(resolvedDepth, dw, dh)
                                    onFrameLumaVariance?.invoke(
                                        CvrpPacketCodec.computeLumaVarianceFromU8(resolvedDepth),
                                    )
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
                            val nowMs = System.currentTimeMillis()
                            val elapsed = nowMs - fpsWindowStartMs
                            if (elapsed >= 500L) {
                                val fps = (frameCount * 1000f) / elapsed.coerceAtLeast(1L)
                                onStatusUpdate(fps, rttMs)
                                frameCount = 0L
                                fpsWindowStartMs = nowMs
                            }
                            running.get()
                        }
                    } catch (_: Throwable) {
                        if (!running.get()) break
                        try {
                            Thread.sleep(20L)
                        } catch (_: InterruptedException) {
                            break
                        }
                    }
                }
            } finally {
                synchronized(lifecycleLock) {
                    releaseDecoderLocked()
                    audioSink.release()
                }
                if (!synthetic) {
                    try {
                        apiClient.stopSession()
                    } catch (_: Throwable) {
                    }
                }
                running.set(false)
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
            running.set(false)
            pendingInputJson.set(null)
            threadToJoin = workerThread
            workerThread = null
            threadToJoin?.interrupt()
        }
        if (threadToJoin != null && threadToJoin !== Thread.currentThread()) {
            try {
                threadToJoin.join(STOP_JOIN_TIMEOUT_MS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
        synchronized(lifecycleLock) {
            releaseDecoderLocked()
            audioSink.release()
        }
    }

    fun shutdown() {
        stop()
        inputExecutor.shutdownNow()
    }

    private fun initDecoder(mimeType: String, width: Int, height: Int) {
        val surf = synchronized(lifecycleLock) { targetSurface } ?: return
        val format = MediaFormat.createVideoFormat(mimeType, width, height).apply {
            setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
            setInteger(MediaFormat.KEY_PRIORITY, 0)
        }
        val created = MediaCodec.createDecoderByType(mimeType).apply {
            configure(format, surf, null, 0)
            start()
        }
        synchronized(lifecycleLock) {
            decoder = created
        }
    }

    private fun feedVideoAccessUnit(data: ByteArray, ptsUs: Long, width: Int, height: Int) {
        var codec = synchronized(lifecycleLock) { decoder }
        if (codec == null) {
            val initW = if (width >= 16) width else RemotePlayAndroidHost.STREAM_WIDTH
            val initH = if (height >= 16) height else RemotePlayAndroidHost.STREAM_HEIGHT
            initDecoder(activeMimeType, initW, initH)
            codec = synchronized(lifecycleLock) { decoder } ?: return
        }
        val inIdx = codec.dequeueInputBuffer(8_000L)
        if (inIdx >= 0) {
            val buf = codec.getInputBuffer(inIdx)
            buf?.clear()
            buf?.put(data)
            codec.queueInputBuffer(inIdx, 0, data.size, ptsUs, 0)
        }
        val info = MediaCodec.BufferInfo()
        var outIdx = codec.dequeueOutputBuffer(info, 0L)
        while (outIdx >= 0) {
            codec.releaseOutputBuffer(outIdx, true)
            outIdx = codec.dequeueOutputBuffer(info, 0L)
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
    }

    companion object {
        const val STOP_JOIN_TIMEOUT_MS = 1_000L
    }
}
