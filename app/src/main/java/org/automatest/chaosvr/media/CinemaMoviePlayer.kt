// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.media

import android.content.Context
import android.media.MediaDataSource
import android.media.MediaPlayer
import android.net.Uri
import android.view.Surface
import org.automatest.chaosvr.gl.ImuSensorDriver
import java.io.File

/**
 * Pure-JVM thread-safe playback coordinator guarding surface attachment, pending-play queuing
 * across GL/UI threads, generation-token invalidation for stale prepareAsync() callbacks, and
 * clamped seek math.
 */
class CinemaPlaybackCoordinator<S, R> {
    sealed class OpenDecision<out S> {
        data class Queued(val generation: Long) : OpenDecision<Nothing>()
        data class Ready<S>(val surface: S, val generation: Long) : OpenDecision<S>()
    }

    private val lock = Any()
    private var attachedSurface: S? = null
    private var pendingRequest: R? = null
    private var generation: Long = 0L
    private var preparedGeneration: Long = 0L
    private var activeTitle: String? = null
    private var videoWidth: Int = 0
    private var videoHeight: Int = 0

    @Volatile var looping: Boolean = true

    fun attachSurface(surface: S): Pair<S, R?> = synchronized(lock) {
        attachedSurface = surface
        val queued = pendingRequest
        pendingRequest = null
        surface to queued
    }

    fun hasSurface(): Boolean = synchronized(lock) { attachedSurface != null }

    fun beginOpenOrQueue(request: R): OpenDecision<S> = synchronized(lock) {
        generation++
        preparedGeneration = 0L
        activeTitle = null
        val surf = attachedSurface
        if (surf == null) {
            pendingRequest = request
            OpenDecision.Queued(generation)
        } else {
            pendingRequest = null
            OpenDecision.Ready(surf, generation)
        }
    }

    fun markPrepared(token: Long, title: String): Boolean = synchronized(lock) {
        if (token != generation) return false
        preparedGeneration = token
        activeTitle = title
        true
    }

    fun isCurrent(token: Long): Boolean = synchronized(lock) { token == generation }

    fun isPrepared(): Boolean = synchronized(lock) { generation > 0L && preparedGeneration == generation }

    fun currentGeneration(): Long = synchronized(lock) { generation }

    fun currentTitle(): String? = synchronized(lock) { activeTitle }

    fun recordVideoSize(token: Long, width: Int, height: Int): Boolean = synchronized(lock) {
        if (token != generation || width <= 0 || height <= 0) return false
        videoWidth = width
        videoHeight = height
        true
    }

    fun videoSize(): Pair<Int, Int> = synchronized(lock) { videoWidth to videoHeight }

    fun invalidate(clearPending: Boolean = true): Long = synchronized(lock) {
        generation++
        preparedGeneration = 0L
        activeTitle = null
        videoWidth = 0
        videoHeight = 0
        if (clearPending) {
            pendingRequest = null
        }
        generation
    }

    companion object {
        fun clampSeekTarget(targetMs: Long, durationMs: Long): Long {
            val nonNegative = targetMs.coerceAtLeast(0L)
            return if (durationMs > 0L) nonNegative.coerceAtMost(durationMs) else nonNegative
        }

        fun computeSeekByTarget(currentMs: Long, deltaMs: Long, durationMs: Long): Long {
            val safeCurrent = currentMs.coerceAtLeast(0L)
            val rawTarget = when {
                deltaMs > 0L && safeCurrent > Long.MAX_VALUE - deltaMs -> Long.MAX_VALUE
                deltaMs < 0L && safeCurrent < Long.MIN_VALUE - deltaMs -> 0L
                else -> safeCurrent + deltaMs
            }
            return clampSeekTarget(rawTarget, durationMs)
        }
    }
}

/**
 * Hardware-accelerated local & streamed movie player outputting directly onto ChaosVrGlRenderer's
 * SurfaceTexture, paired with head-tracked multi-channel HRTF surround audio.
 */
class CinemaMoviePlayer(
    private val context: Context,
    private val imuDriver: ImuSensorDriver,
    private val onStateChanged: (playing: Boolean, title: String?, channels: Int) -> Unit,
) {
    private sealed class PendingRequest {
        data class Local(val file: File?, val uri: Uri?, val title: String) : PendingRequest()
        data class Stream(val dataSourceFactory: () -> MediaDataSource, val title: String) : PendingRequest()
    }

    private val surroundDecoder = SurroundAudioDecoder(context, imuDriver)
    private val coordinator = CinemaPlaybackCoordinator<Surface, PendingRequest>()
    private val playerLock = Any()

    private var mediaPlayer: MediaPlayer? = null
    private var usingHrtfAudio = false
    private var activeVideoSource: MediaDataSource? = null
    private var activeAudioSource: MediaDataSource? = null

    @Volatile var onError: ((what: Int, extra: Int) -> Unit)? = null
    @Volatile var onInfo: ((what: Int, extra: Int) -> Unit)? = null
    @Volatile var onCompletion: ((title: String?) -> Unit)? = null
    @Volatile var onVideoSizeChanged: ((width: Int, height: Int) -> Unit)? = null
    @Volatile var onBufferingChanged: ((buffering: Boolean) -> Unit)? = null

    var looping: Boolean
        get() = coordinator.looping
        set(value) {
            coordinator.looping = value
            surroundDecoder.looping = value
            synchronized(playerLock) {
                try {
                    mediaPlayer?.isLooping = value
                } catch (_: Throwable) {
                }
            }
        }

    fun attachSurface(surface: Surface) {
        val (attached, queued) = coordinator.attachSurface(surface)
        if (queued != null) {
            when (queued) {
                is PendingRequest.Local -> openAndPlay(queued.file, queued.uri, queued.title)
                is PendingRequest.Stream -> openAndPlayStream(queued.dataSourceFactory, queued.title)
            }
            return
        }
        synchronized(playerLock) {
            try {
                mediaPlayer?.setSurface(attached)
            } catch (_: Throwable) {
            }
        }
    }

    fun setRoomPreset(presetIndex: Int) {
        surroundDecoder.roomPresetIndex = presetIndex.coerceIn(0, 2)
    }

    fun openAndPlay(file: File? = null, uri: Uri? = null, title: String): Boolean {
        val hasLocalFile = file != null && file.isFile
        if (!hasLocalFile && uri == null) return false

        releaseResourcesOnly()
        val decision = coordinator.beginOpenOrQueue(PendingRequest.Local(file, uri, title))
        val ready = when (decision) {
            is CinemaPlaybackCoordinator.OpenDecision.Queued -> return true
            is CinemaPlaybackCoordinator.OpenDecision.Ready -> decision
        }

        val gen = ready.generation
        var mp: MediaPlayer? = null
        return try {
            mp = MediaPlayer()
            when {
                hasLocalFile -> mp.setDataSource(requireNotNull(file).absolutePath)
                uri != null -> mp.setDataSource(context, uri)
            }
            configurePlayer(mp, ready.surface, gen, title) {
                surroundDecoder.looping = coordinator.looping
                surroundDecoder.start(file, uri)
            }
            synchronized(playerLock) {
                if (!coordinator.isCurrent(gen)) {
                    safeReleaseMediaPlayer(mp)
                    return false
                }
                mediaPlayer = mp
            }
            mp.prepareAsync()
            true
        } catch (_: Throwable) {
            safeReleaseMediaPlayer(mp)
            release()
            onStateChanged(false, null, 0)
            false
        }
    }

    /**
     * Streams video and multi-channel surround audio directly over a pinned TLSv1.3 MediaDataSource,
     * sharing one SharedRangeChunkStore across video and audio extractors when available.
     */
    fun openAndPlayStream(dataSourceFactory: () -> MediaDataSource, title: String): Boolean {
        releaseResourcesOnly()
        val decision = coordinator.beginOpenOrQueue(PendingRequest.Stream(dataSourceFactory, title))
        val ready = when (decision) {
            is CinemaPlaybackCoordinator.OpenDecision.Queued -> return true
            is CinemaPlaybackCoordinator.OpenDecision.Ready -> decision
        }

        val gen = ready.generation
        var mp: MediaPlayer? = null
        var videoDs: MediaDataSource? = null
        var audioDs: MediaDataSource? = null
        return try {
            videoDs = dataSourceFactory()
            audioDs = if (videoDs is PinnedHttpsMediaDataSource) {
                videoDs.forkSharedView()
            } else {
                dataSourceFactory()
            }
            synchronized(playerLock) {
                if (!coordinator.isCurrent(gen)) {
                    safeCloseDataSource(videoDs)
                    safeCloseDataSource(audioDs)
                    return false
                }
                activeVideoSource = videoDs
                activeAudioSource = audioDs
            }
            val streamAudio = audioDs
            mp = MediaPlayer()
            mp.setDataSource(videoDs)
            configurePlayer(mp, ready.surface, gen, title) {
                surroundDecoder.looping = coordinator.looping
                surroundDecoder.startStream(streamAudio)
            }
            synchronized(playerLock) {
                if (!coordinator.isCurrent(gen)) {
                    safeReleaseMediaPlayer(mp)
                    return false
                }
                mediaPlayer = mp
            }
            mp.prepareAsync()
            true
        } catch (_: Throwable) {
            safeReleaseMediaPlayer(mp)
            safeCloseDataSource(videoDs)
            safeCloseDataSource(audioDs)
            release()
            onStateChanged(false, null, 0)
            false
        }
    }

    private fun configurePlayer(
        mp: MediaPlayer,
        surface: Surface,
        gen: Long,
        title: String,
        startSurround: () -> Boolean,
    ) {
        mp.setSurface(surface)
        mp.isLooping = coordinator.looping
        mp.setOnVideoSizeChangedListener { _, width, height ->
            if (coordinator.recordVideoSize(gen, width, height)) {
                onVideoSizeChanged?.invoke(width, height)
            }
        }
        mp.setOnInfoListener { _, what, extra ->
            if (!coordinator.isCurrent(gen)) return@setOnInfoListener false
            when (what) {
                MediaPlayer.MEDIA_INFO_BUFFERING_START -> onBufferingChanged?.invoke(true)
                MediaPlayer.MEDIA_INFO_BUFFERING_END -> onBufferingChanged?.invoke(false)
            }
            onInfo?.invoke(what, extra)
            false
        }
        mp.setOnErrorListener { _, what, extra ->
            if (!coordinator.isCurrent(gen)) return@setOnErrorListener true
            release()
            onBufferingChanged?.invoke(false)
            onError?.invoke(what, extra)
            onStateChanged(false, null, 0)
            true
        }
        mp.setOnCompletionListener {
            if (!coordinator.isCurrent(gen)) return@setOnCompletionListener
            if (!coordinator.looping) {
                val finishedTitle = coordinator.currentTitle()
                surroundDecoder.stop()
                onStateChanged(false, finishedTitle, 0)
                onCompletion?.invoke(finishedTitle)
            }
        }
        mp.setOnPreparedListener { prepared ->
            if (!coordinator.isCurrent(gen)) {
                safeReleaseMediaPlayer(prepared)
                return@setOnPreparedListener
            }
            val hrtfStarted = try {
                startSurround()
            } catch (_: Throwable) {
                false
            }
            if (!coordinator.markPrepared(gen, title)) {
                if (hrtfStarted) surroundDecoder.stop()
                safeReleaseMediaPlayer(prepared)
                return@setOnPreparedListener
            }
            usingHrtfAudio = hrtfStarted
            try {
                if (usingHrtfAudio) {
                    prepared.setVolume(0f, 0f)
                } else {
                    // Fallback volume attenuation (~ -18 dB safe floor) when codec unavailable.
                    prepared.setVolume(0.12f, 0.12f)
                }
                prepared.isLooping = coordinator.looping
                prepared.start()
                onStateChanged(true, title, surroundDecoder.channelCount())
            } catch (_: Throwable) {
                release()
                onStateChanged(false, null, 0)
            }
        }
    }

    fun durationMs(): Long {
        if (!coordinator.isPrepared()) return 0L
        return synchronized(playerLock) {
            try {
                mediaPlayer?.duration?.toLong()?.coerceAtLeast(0L) ?: 0L
            } catch (_: Throwable) {
                0L
            }
        }
    }

    fun positionMs(): Long {
        if (!coordinator.isPrepared()) return 0L
        return synchronized(playerLock) {
            try {
                mediaPlayer?.currentPosition?.toLong()?.coerceAtLeast(0L) ?: 0L
            } catch (_: Throwable) {
                0L
            }
        }
    }

    fun seekTo(positionMs: Long): Boolean {
        if (!coordinator.isPrepared()) return false
        val target = CinemaPlaybackCoordinator.clampSeekTarget(positionMs, durationMs())
        val sought = synchronized(playerLock) {
            val mp = mediaPlayer ?: return@synchronized false
            try {
                mp.seekTo(target, MediaPlayer.SEEK_CLOSEST_SYNC)
                true
            } catch (_: Throwable) {
                false
            }
        }
        if (sought) {
            surroundDecoder.seekToMs(target)
        }
        return sought
    }

    fun seekBy(deltaMs: Long): Boolean {
        if (!coordinator.isPrepared()) return false
        val target = CinemaPlaybackCoordinator.computeSeekByTarget(positionMs(), deltaMs, durationMs())
        return seekTo(target)
    }

    fun togglePlayPause(): Boolean {
        return synchronized(playerLock) {
            val mp = mediaPlayer ?: return@synchronized false
            try {
                if (mp.isPlaying) {
                    mp.pause()
                    surroundDecoder.setPaused(true)
                    onStateChanged(false, coordinator.currentTitle(), surroundDecoder.channelCount())
                    false
                } else {
                    mp.start()
                    surroundDecoder.setPaused(false)
                    onStateChanged(true, coordinator.currentTitle(), surroundDecoder.channelCount())
                    true
                }
            } catch (_: Throwable) {
                false
            }
        }
    }

    fun isPlaying(): Boolean = synchronized(playerLock) {
        try {
            mediaPlayer?.isPlaying == true
        } catch (_: Throwable) {
            false
        }
    }

    fun release() {
        coordinator.invalidate(clearPending = true)
        releaseResourcesOnly()
    }

    private fun releaseResourcesOnly() {
        surroundDecoder.stop()
        usingHrtfAudio = false
        val mpToRelease: MediaPlayer?
        val vidToClose: MediaDataSource?
        val audToClose: MediaDataSource?
        synchronized(playerLock) {
            mpToRelease = mediaPlayer
            mediaPlayer = null
            vidToClose = activeVideoSource
            activeVideoSource = null
            audToClose = activeAudioSource
            activeAudioSource = null
        }
        safeReleaseMediaPlayer(mpToRelease)
        safeCloseDataSource(vidToClose)
        safeCloseDataSource(audToClose)
    }

    private fun safeReleaseMediaPlayer(mp: MediaPlayer?) {
        if (mp == null) return
        try {
            mp.stop()
        } catch (_: Throwable) {
        }
        try {
            mp.release()
        } catch (_: Throwable) {
        }
    }

    private fun safeCloseDataSource(ds: MediaDataSource?) {
        if (ds == null) return
        try {
            ds.close()
        } catch (_: Throwable) {
        }
    }
}
