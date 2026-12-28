// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.media

import android.content.Context
import android.media.MediaDataSource
import android.media.MediaPlayer
import android.net.Uri
import android.view.Surface
import org.automatest.chaosvr.gl.ImuSensorDriver
import java.io.File
import java.util.concurrent.Executor
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Pure-JVM thread-safe playback coordinator guarding surface attachment, pending-play queuing
 * across GL/UI threads, generation-token invalidation for stale prepareAsync() callbacks, and
 * clamped seek math.
 */
class CinemaPlaybackCoordinator<S, R> {
    data class QueuedPlay<R>(val generation: Long, val request: R)

    sealed class OpenDecision<out S> {
        data class Queued(val generation: Long) : OpenDecision<Nothing>()
        data class Ready<S>(val surface: S, val generation: Long) : OpenDecision<S>()
    }

    private val lock = Any()
    private var attachedSurface: S? = null
    private var pendingPlay: QueuedPlay<R>? = null
    private var generation: Long = 0L
    private var preparedGeneration: Long = 0L
    private var activeTitle: String? = null
    private var videoWidth: Int = 0
    private var videoHeight: Int = 0

    @Volatile var looping: Boolean = true

    fun attachSurface(surface: S): Pair<S, QueuedPlay<R>?> = synchronized(lock) {
        attachedSurface = surface
        val queued = pendingPlay
        pendingPlay = null
        surface to queued
    }

    fun hasSurface(): Boolean = synchronized(lock) { attachedSurface != null }

    fun beginOpenOrQueue(request: R): OpenDecision<S> = synchronized(lock) {
        generation++
        preparedGeneration = 0L
        activeTitle = null
        videoWidth = 0
        videoHeight = 0
        val surf = attachedSurface
        if (surf == null) {
            pendingPlay = QueuedPlay(generation, request)
            OpenDecision.Queued(generation)
        } else {
            pendingPlay = null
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
            pendingPlay = null
        }
        generation
    }

    fun invalidateIfCurrent(token: Long, clearPending: Boolean = false): Boolean = synchronized(lock) {
        if (token != generation) return false
        generation++
        preparedGeneration = 0L
        activeTitle = null
        videoWidth = 0
        videoHeight = 0
        if (clearPending) {
            pendingPlay = null
        }
        true
    }

    /**
     * Dispatches [task] onto [executor] off the calling thread, executing it only if [token] is
     * still the active generation; otherwise runs [onSkipped].
     */
    fun dispatchIfCurrent(
        executor: Executor,
        token: Long,
        task: () -> Unit,
        onSkipped: () -> Unit = {},
    ) {
        executor.execute {
            if (isCurrent(token)) {
                task()
            } else {
                onSkipped()
            }
        }
    }

    /**
     * Runs multi-channel surround extractor/decoder startup strictly off the calling thread.
     * Invokes [onAttached] only if [startSurround] succeeds and [token] is still current;
     * invokes [onStaleStop] if [startSurround] succeeded after [token] was superseded/invalidated.
     */
    fun dispatchSurroundAttach(
        executor: Executor,
        token: Long,
        startSurround: () -> Boolean,
        onAttached: () -> Unit,
        onStaleStop: () -> Unit,
    ) {
        executor.execute {
            if (!isCurrent(token)) return@execute
            val started = try {
                startSurround()
            } catch (_: Throwable) {
                false
            }
            if (!started) return@execute
            if (isCurrent(token)) {
                onAttached()
            } else {
                onStaleStop()
            }
        }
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

        fun resolveResumeStartMs(
            savedPositionMs: Long,
            durationMs: Long,
            completionMarginMs: Long = CinemaPreferencesState.RESUME_COMPLETION_THRESHOLD_MS,
        ): Long {
            if (savedPositionMs <= 0L) return 0L
            if (durationMs > 0L && (durationMs - savedPositionMs) <= completionMarginMs.coerceAtLeast(0L)) {
                return 0L
            }
            return clampSeekTarget(savedPositionMs, durationMs)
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
        data class Local(
            val file: File?,
            val uri: Uri?,
            val title: String,
            val startPositionMs: Long = 0L,
        ) : PendingRequest()
        data class Stream(
            val dataSourceFactory: () -> MediaDataSource,
            val title: String,
            val startPositionMs: Long = 0L,
        ) : PendingRequest()
    }

    private val surroundDecoder = SurroundAudioDecoder(context, imuDriver)
    private val coordinator = CinemaPlaybackCoordinator<Surface, PendingRequest>()
    private val playerLock = Any()
    private val surroundStateLock = Any()
    private var surroundOwnerGen: Long = 0L

    private val streamExecutor = newDaemonPool("chaosvr-stream-open", maxThreads = 2)
    private val surroundExecutor = newDaemonPool("chaosvr-surround-init", maxThreads = 1)

    private var mediaPlayer: MediaPlayer? = null
    private var activeVideoSource: MediaDataSource? = null
    private var activeAudioSource: MediaDataSource? = null

    @Volatile var onError: ((what: Int, extra: Int) -> Unit)? = null
    @Volatile var onInfo: ((what: Int, extra: Int) -> Unit)? = null
    @Volatile var onCompletion: ((title: String?) -> Unit)? = null
    @Volatile var onVideoSizeChanged: ((width: Int, height: Int) -> Unit)? = null
    @Volatile var onBufferingChanged: ((buffering: Boolean) -> Unit)? = null
    @Volatile var onResumeApplied: ((title: String, positionMs: Long) -> Unit)? = null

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
            when (val req = queued.request) {
                is PendingRequest.Local -> openLocalWithGeneration(
                    attached,
                    queued.generation,
                    req,
                    notifyOnError = true,
                )
                is PendingRequest.Stream -> {
                    // Dispatch queued stream setup strictly off the GL/UI thread (never do HEAD/Range I/O on main/GL thread).
                    coordinator.dispatchIfCurrent(
                        executor = streamExecutor,
                        token = queued.generation,
                        task = { openStreamWithGeneration(attached, queued.generation, req) },
                    )
                }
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

    fun openAndPlay(
        file: File? = null,
        uri: Uri? = null,
        title: String,
        startPositionMs: Long = 0L,
    ): Boolean {
        val hasLocalFile = file != null && file.isFile
        if (!hasLocalFile && uri == null) return false

        val req = PendingRequest.Local(file, uri, title, startPositionMs.coerceAtLeast(0L))
        val decision = coordinator.beginOpenOrQueue(req)
        // Release prior resources AFTER advancing generation so stale listeners cannot restart playback.
        releaseResourcesOnly()
        val ready = when (decision) {
            is CinemaPlaybackCoordinator.OpenDecision.Queued -> return true
            is CinemaPlaybackCoordinator.OpenDecision.Ready -> decision
        }
        return openLocalWithGeneration(ready.surface, ready.generation, req)
    }

    private fun openLocalWithGeneration(
        surface: Surface,
        gen: Long,
        req: PendingRequest.Local,
        notifyOnError: Boolean = false,
    ): Boolean {
        if (!coordinator.isCurrent(gen)) return false
        val hasLocalFile = req.file != null && req.file.isFile
        if (!hasLocalFile && req.uri == null) {
            if (notifyOnError && releaseIfCurrent(gen)) {
                onError?.invoke(MediaPlayer.MEDIA_ERROR_UNKNOWN, MediaPlayer.MEDIA_ERROR_IO)
                onStateChanged(false, null, 0)
            }
            return false
        }

        var mp: MediaPlayer? = null
        var installed = false
        return try {
            mp = MediaPlayer()
            when {
                hasLocalFile -> mp.setDataSource(requireNotNull(req.file).absolutePath)
                req.uri != null -> mp.setDataSource(context, req.uri)
            }
            configurePlayer(mp, surface, gen, req.title, req.startPositionMs) { resumeMs ->
                surroundDecoder.looping = coordinator.looping
                surroundDecoder.start(req.file, req.uri, initialSeekMs = resumeMs)
            }
            val displaced = installPlayerIfCurrent(gen, mp, videoDs = null, audioDs = null)
            if (displaced == null) {
                safeReleaseMediaPlayer(mp)
                return false
            }
            installed = true
            releaseDisplaced(displaced)
            mp.prepareAsync()
            true
        } catch (_: Throwable) {
            if (!installed) {
                safeReleaseMediaPlayer(mp)
            }
            if (releaseIfCurrent(gen)) {
                if (notifyOnError) {
                    onError?.invoke(MediaPlayer.MEDIA_ERROR_UNKNOWN, MediaPlayer.MEDIA_ERROR_IO)
                }
                onStateChanged(false, null, 0)
            }
            false
        }
    }

    /**
     * Streams video and multi-channel surround audio directly over a pinned TLSv1.3 MediaDataSource,
     * sharing one SharedRangeChunkStore across video and audio extractors when available.
     */
    fun openAndPlayStream(
        dataSourceFactory: () -> MediaDataSource,
        title: String,
        startPositionMs: Long = 0L,
    ): Boolean {
        val req = PendingRequest.Stream(dataSourceFactory, title, startPositionMs.coerceAtLeast(0L))
        val decision = coordinator.beginOpenOrQueue(req)
        // Release prior resources AFTER advancing generation so stale listeners cannot restart playback.
        releaseResourcesOnly()
        val ready = when (decision) {
            is CinemaPlaybackCoordinator.OpenDecision.Queued -> return true
            is CinemaPlaybackCoordinator.OpenDecision.Ready -> decision
        }
        // Always dispatch MediaDataSource setup off the calling thread to prevent NetworkOnMainThreadException.
        coordinator.dispatchIfCurrent(
            executor = streamExecutor,
            token = ready.generation,
            task = { openStreamWithGeneration(ready.surface, ready.generation, req) },
        )
        return true
    }

    private fun openStreamWithGeneration(
        surface: Surface,
        gen: Long,
        req: PendingRequest.Stream,
    ): Boolean {
        if (!coordinator.isCurrent(gen)) return false
        var mp: MediaPlayer? = null
        var videoDs: MediaDataSource? = null
        var audioDs: MediaDataSource? = null
        var installed = false
        return try {
            videoDs = req.dataSourceFactory()
            audioDs = if (videoDs is PinnedHttpsMediaDataSource) {
                videoDs.forkSharedView()
            } else {
                req.dataSourceFactory()
            }
            if (!coordinator.isCurrent(gen)) {
                safeCloseDataSource(videoDs)
                safeCloseDataSource(audioDs)
                return false
            }
            val streamAudio = audioDs
            mp = MediaPlayer()
            mp.setDataSource(videoDs)
            if (!coordinator.isCurrent(gen)) {
                safeReleaseMediaPlayer(mp)
                safeCloseDataSource(videoDs)
                safeCloseDataSource(audioDs)
                return false
            }
            configurePlayer(mp, surface, gen, req.title, req.startPositionMs) { resumeMs ->
                surroundDecoder.looping = coordinator.looping
                surroundDecoder.startStream(streamAudio, initialSeekMs = resumeMs)
            }
            val displaced = installPlayerIfCurrent(gen, mp, videoDs, audioDs)
            if (displaced == null) {
                safeReleaseMediaPlayer(mp)
                safeCloseDataSource(videoDs)
                safeCloseDataSource(audioDs)
                return false
            }
            installed = true
            releaseDisplaced(displaced)
            mp.prepareAsync()
            true
        } catch (_: Throwable) {
            if (!installed) {
                safeReleaseMediaPlayer(mp)
                safeCloseDataSource(videoDs)
                safeCloseDataSource(audioDs)
            }
            if (releaseIfCurrent(gen)) {
                onError?.invoke(MediaPlayer.MEDIA_ERROR_UNKNOWN, MediaPlayer.MEDIA_ERROR_IO)
                onStateChanged(false, null, 0)
            }
            false
        }
    }

    private data class DisplacedResources(
        val mediaPlayer: MediaPlayer?,
        val videoSource: MediaDataSource?,
        val audioSource: MediaDataSource?,
    )

    private fun installPlayerIfCurrent(
        gen: Long,
        mp: MediaPlayer,
        videoDs: MediaDataSource?,
        audioDs: MediaDataSource?,
    ): DisplacedResources? = synchronized(playerLock) {
        if (!coordinator.isCurrent(gen)) return@synchronized null
        val prev = DisplacedResources(mediaPlayer, activeVideoSource, activeAudioSource)
        mediaPlayer = mp
        activeVideoSource = videoDs
        activeAudioSource = audioDs
        prev
    }

    private fun releaseDisplaced(prev: DisplacedResources) {
        safeReleaseMediaPlayer(prev.mediaPlayer)
        safeCloseDataSource(prev.videoSource)
        safeCloseDataSource(prev.audioSource)
    }

    private fun configurePlayer(
        mp: MediaPlayer,
        surface: Surface,
        gen: Long,
        title: String,
        startPositionMs: Long,
        startSurround: (resumeMs: Long) -> Boolean,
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
            if (!releaseIfCurrent(gen)) return@setOnErrorListener true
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
            val durMs = try {
                prepared.duration.toLong().coerceAtLeast(0L)
            } catch (_: Throwable) {
                0L
            }
            val resumeMs = CinemaPlaybackCoordinator.resolveResumeStartMs(startPositionMs, durMs)
            if (!coordinator.markPrepared(gen, title)) {
                safeReleaseMediaPlayer(prepared)
                return@setOnPreparedListener
            }
            try {
                // Start immediately at safe fallback volume (~ -18 dB) on the main thread;
                // never block OnPreparedListener with network MediaExtractor.setDataSource() I/O.
                prepared.setVolume(0.12f, 0.12f)
                prepared.isLooping = coordinator.looping
                if (resumeMs > 0L) {
                    try {
                        prepared.seekTo(resumeMs, MediaPlayer.SEEK_CLOSEST_SYNC)
                        onResumeApplied?.invoke(title, resumeMs)
                    } catch (_: Throwable) {
                    }
                }
                prepared.start()
                onStateChanged(true, title, 0)
            } catch (_: Throwable) {
                if (releaseIfCurrent(gen)) {
                    onError?.invoke(MediaPlayer.MEDIA_ERROR_UNKNOWN, MediaPlayer.MEDIA_ERROR_IO)
                    onStateChanged(false, null, 0)
                }
                return@setOnPreparedListener
            }

            // Attach multi-channel HRTF surround asynchronously on background daemon thread.
            coordinator.dispatchSurroundAttach(
                executor = surroundExecutor,
                token = gen,
                startSurround = {
                    synchronized(surroundStateLock) {
                        if (!coordinator.isCurrent(gen)) return@dispatchSurroundAttach false
                        surroundOwnerGen = gen
                    }
                    startSurround(resumeMs)
                },
                onAttached = {
                    var attachedPlaying: Boolean? = null
                    synchronized(playerLock) {
                        if (coordinator.isCurrent(gen) && mediaPlayer === prepared) {
                            try {
                                val curPos = prepared.currentPosition.toLong().coerceAtLeast(0L)
                                if (curPos > resumeMs + 300L) {
                                    surroundDecoder.seekToMs(curPos)
                                }
                                val playingNow = prepared.isPlaying
                                if (!playingNow) {
                                    surroundDecoder.setPaused(true)
                                }
                                prepared.setVolume(0f, 0f)
                                attachedPlaying = playingNow
                            } catch (_: Throwable) {
                            }
                        }
                    }
                    val playingState = attachedPlaying
                    if (playingState != null) {
                        onStateChanged(playingState, title, surroundDecoder.channelCount())
                    } else {
                        stopSurroundIfOwner(gen)
                    }
                },
                onStaleStop = {
                    stopSurroundIfOwner(gen)
                },
            )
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
        if (!coordinator.isPrepared()) return false
        val nowPlaying: Boolean = synchronized(playerLock) {
            val mp = mediaPlayer ?: return false
            try {
                if (mp.isPlaying) {
                    mp.pause()
                    false
                } else {
                    mp.start()
                    true
                }
            } catch (_: Throwable) {
                return false
            }
        }
        surroundDecoder.setPaused(!nowPlaying)
        onStateChanged(nowPlaying, coordinator.currentTitle(), surroundDecoder.channelCount())
        return nowPlaying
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

    private fun releaseIfCurrent(gen: Long): Boolean {
        if (!coordinator.invalidateIfCurrent(gen, clearPending = false)) return false
        releaseResourcesOnly()
        return true
    }

    private fun stopSurroundIfOwner(gen: Long) {
        val shouldStop = synchronized(surroundStateLock) {
            if (surroundOwnerGen == gen) {
                surroundOwnerGen = 0L
                true
            } else {
                false
            }
        }
        if (shouldStop) {
            surroundDecoder.stop()
        }
    }

    private fun releaseResourcesOnly() {
        synchronized(surroundStateLock) {
            surroundOwnerGen = 0L
        }
        surroundDecoder.stop()
        val displaced = synchronized(playerLock) {
            val prev = DisplacedResources(mediaPlayer, activeVideoSource, activeAudioSource)
            mediaPlayer = null
            activeVideoSource = null
            activeAudioSource = null
            prev
        }
        releaseDisplaced(displaced)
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

    companion object {
        private fun newDaemonPool(prefix: String, maxThreads: Int): ThreadPoolExecutor {
            val seq = AtomicInteger(1)
            val factory = ThreadFactory { runnable ->
                Thread(runnable, "$prefix-${seq.getAndIncrement()}").apply { isDaemon = true }
            }
            return ThreadPoolExecutor(
                maxThreads,
                maxThreads,
                15L,
                TimeUnit.SECONDS,
                LinkedBlockingQueue(),
                factory,
            ).apply {
                allowCoreThreadTimeOut(true)
            }
        }
    }
}
