// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.media

import android.content.Context
import android.media.MediaDataSource
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Surface
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioOffloadSupport
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import org.automatest.chaosvr.gl.ImuSensorDriver
import java.io.File
import java.util.concurrent.Executor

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
 * Media3 ExoPlayer-backed universal movie/experience player outputting onto ChaosVrGlRenderer's
 * SurfaceTexture with a unified HRTF <= 82 dBA audio clock, automatic direct->remux->transcode
 * fallback over pinned TLSv1.3, rotation metadata, HDR policy, audio track & chapter controls,
 * and subtitle cue lookup.
 */
@OptIn(UnstableApi::class)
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

        data class Companion(
            val client: CompanionLanClient,
            val item: CompanionMediaItem,
            val startPositionMs: Long = 0L,
            val mode: PlaybackStreamMode,
            val attemptIndex: Int = 0,
            val audioTrackIndex: Int = 0,
        ) : PendingRequest()
    }

    private data class EmbeddedAudioOption(
        val groupIndex: Int,
        val trackIndex: Int,
        val label: String,
        val channels: Int,
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    private val coordinator = CinemaPlaybackCoordinator<Surface, PendingRequest>()
    private val hrtfProcessor = HrtfAcousticAudioProcessor(imuDriver)

    private var exoPlayer: ExoPlayer? = null
    private var activeSurface: Surface? = null
    private var activeCompanionReq: PendingRequest.Companion? = null
    private var activeDirectStore: SharedRangeChunkStore? = null
    private var activeSubtitleTrack: SubtitleTrack? = null
    private var embeddedAudioOptions: List<EmbeddedAudioOption> = emptyList()
    private var embeddedAudioSelectedIdx: Int = 0
    private var lastTracks: Tracks = Tracks.EMPTY
    private var resumeAnnouncedForGen: Long = 0L

    @Volatile private var cachedPositionMs: Long = 0L
    @Volatile private var cachedDurationMs: Long = 0L
    @Volatile private var cachedPlaying: Boolean = false
    @Volatile private var cachedRotationDeg: Int = 0
    @Volatile private var cachedAudioLabel: String = "DEFAULT"
    @Volatile private var cachedChapters: List<CompanionChapterInfo> = emptyList()
    @Volatile private var cachedHdrPolicy: HdrPlaybackPolicy =
        MediaPlaybackPolicy.resolveHdrPolicy(Build.VERSION.SDK_INT, null, null)

    @Volatile var onError: ((what: Int, extra: Int) -> Unit)? = null
    @Volatile var onInfo: ((what: Int, extra: Int) -> Unit)? = null
    @Volatile var onCompletion: ((title: String?) -> Unit)? = null
    @Volatile var onVideoSizeChanged: ((width: Int, height: Int) -> Unit)? = null
    @Volatile var onVideoMetadataChanged: ((width: Int, height: Int, rotationDeg: Int) -> Unit)? = null
    @Volatile var onBufferingChanged: ((buffering: Boolean) -> Unit)? = null
    @Volatile var onResumeApplied: ((title: String, positionMs: Long) -> Unit)? = null
    @Volatile var onFallbackModeChanged: ((mode: PlaybackStreamMode, title: String) -> Unit)? = null
    @Volatile var onAudioLabelChanged: ((label: String) -> Unit)? = null

    private fun currentBaseOffsetMs(): Long = activeCompanionReq?.let {
        if (it.mode != PlaybackStreamMode.DIRECT) it.startPositionMs else 0L
    } ?: 0L

    private val positionSyncRunnable = object : Runnable {
        override fun run() {
            val player = exoPlayer
            if (player != null) {
                cachedPositionMs = currentBaseOffsetMs() + player.currentPosition.coerceAtLeast(0L)
                val dur = player.duration
                cachedDurationMs = if (dur > 0L && dur != C.TIME_UNSET) dur else cachedDurationMs
                cachedPlaying = player.isPlaying
                if (player.isPlaying) {
                    mainHandler.postDelayed(this, 200L)
                }
            }
        }
    }

    var looping: Boolean
        get() = coordinator.looping
        set(value) {
            coordinator.looping = value
            runOnMain {
                exoPlayer?.repeatMode = if (value) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
            }
        }

    fun attachSurface(surface: Surface) {
        val (attached, queued) = coordinator.attachSurface(surface)
        runOnMain {
            activeSurface = attached
            exoPlayer?.setVideoSurface(attached)
            if (queued != null) {
                dispatchPendingOnMain(attached, queued.generation, queued.request)
            }
        }
    }

    fun setRoomPreset(presetIndex: Int) {
        hrtfProcessor.roomPresetIndex = presetIndex.coerceIn(0, 2)
    }

    fun setSubtitleTrack(track: SubtitleTrack?) {
        activeSubtitleTrack = track
    }

    fun activeSubtitleCueText(): String {
        val track = activeSubtitleTrack ?: return ""
        return MediaPlaybackPolicy.formatSubtitleDisplay(track.activeCueAt(positionMs()))
    }

    fun activeRotationDeg(): Int = cachedRotationDeg

    fun activeAudioLabel(): String = cachedAudioLabel

    fun activeHdrPolicy(): HdrPlaybackPolicy = cachedHdrPolicy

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
        resetCachedPlayback()
        runOnMain { releasePlayerOnMain() }
        val ready = when (decision) {
            is CinemaPlaybackCoordinator.OpenDecision.Queued -> return true
            is CinemaPlaybackCoordinator.OpenDecision.Ready -> decision
        }
        runOnMain { dispatchPendingOnMain(ready.surface, ready.generation, req) }
        return true
    }

    fun openAndPlayStream(
        dataSourceFactory: () -> MediaDataSource,
        title: String,
        startPositionMs: Long = 0L,
    ): Boolean {
        val req = PendingRequest.Stream(dataSourceFactory, title, startPositionMs.coerceAtLeast(0L))
        val decision = coordinator.beginOpenOrQueue(req)
        resetCachedPlayback()
        runOnMain { releasePlayerOnMain() }
        val ready = when (decision) {
            is CinemaPlaybackCoordinator.OpenDecision.Queued -> return true
            is CinemaPlaybackCoordinator.OpenDecision.Ready -> decision
        }
        runOnMain { dispatchPendingOnMain(ready.surface, ready.generation, req) }
        return true
    }

    fun openAndPlayCompanion(
        client: CompanionLanClient,
        item: CompanionMediaItem,
        startPositionMs: Long = 0L,
        initialMode: PlaybackStreamMode? = null,
        audioTrackIndex: Int = 0,
        attemptIndex: Int = 0,
        keepSubtitles: Boolean = false,
        preservePositionMs: Long? = null,
    ): Boolean {
        val hdrPolicy = MediaPlaybackPolicy.resolveHdrPolicy(Build.VERSION.SDK_INT, item.hdrFormat)
        cachedHdrPolicy = hdrPolicy
        val resolvedMode = initialMode ?: MediaPlaybackPolicy.initialStreamMode(item.recommendedMode, hdrPolicy)
        // FFmpeg transcode bakes rotation upright into output pixels; never double-rotate in GLSL.
        cachedRotationDeg = if (resolvedMode == PlaybackStreamMode.TRANSCODE) {
            0
        } else {
            UniversalMediaFormatRegistry.normalizeRotationDeg(item.rotationDeg)
        }
        cachedChapters = item.chapters
        val safeStart = startPositionMs.coerceAtLeast(0L)
        val req = PendingRequest.Companion(
            client = client,
            item = item,
            startPositionMs = safeStart,
            mode = resolvedMode,
            attemptIndex = attemptIndex,
            audioTrackIndex = audioTrackIndex.coerceIn(0, 63),
        )
        val decision = coordinator.beginOpenOrQueue(req)
        resetCachedPlayback(
            keepChapters = true,
            keepRotation = resolvedMode != PlaybackStreamMode.TRANSCODE,
            keepHdr = true,
            keepSubtitles = keepSubtitles,
            preservePositionMs = preservePositionMs,
        )
        runOnMain { releasePlayerOnMain() }
        val ready = when (decision) {
            is CinemaPlaybackCoordinator.OpenDecision.Queued -> return true
            is CinemaPlaybackCoordinator.OpenDecision.Ready -> decision
        }
        runOnMain { dispatchPendingOnMain(ready.surface, ready.generation, req) }
        return true
    }

    private fun dispatchPendingOnMain(surface: Surface, gen: Long, req: PendingRequest) {
        if (!coordinator.isCurrent(gen)) return
        activeSurface = surface
        when (req) {
            is PendingRequest.Local -> {
                activeCompanionReq = null
                cachedChapters = emptyList()
                cachedRotationDeg = 0
                cachedHdrPolicy = MediaPlaybackPolicy.resolveHdrPolicy(Build.VERSION.SDK_INT, null, null)
                val targetUri = when {
                    req.file != null && req.file.isFile -> Uri.fromFile(req.file)
                    req.uri != null -> req.uri
                    else -> {
                        if (coordinator.invalidateIfCurrent(gen, clearPending = false)) {
                            onError?.invoke(-1, -1004)
                            onStateChanged(false, null, 0)
                        }
                        return
                    }
                }
                startExoPlayerOnMain(
                    surface = surface,
                    gen = gen,
                    title = req.title,
                    startPositionMs = req.startPositionMs,
                    mediaUri = targetUri,
                    dataSourceFactory = DefaultDataSource.Factory(context),
                )
            }
            is PendingRequest.Stream -> {
                activeCompanionReq = null
                startExoPlayerOnMain(
                    surface = surface,
                    gen = gen,
                    title = req.title,
                    startPositionMs = req.startPositionMs,
                    mediaUri = Uri.parse("chaosvr://stream/legacy"),
                    dataSourceFactory = LegacyMediaDataSourceAdapter.Factory(req.dataSourceFactory),
                )
            }
            is PendingRequest.Companion -> {
                val requestPath = try {
                    MediaPlaybackPolicy.buildStreamRequestPath(
                        directPath = req.item.streamPath,
                        mode = req.mode,
                        startPositionMs = req.startPositionMs,
                        audioTrackIndex = req.audioTrackIndex,
                        remuxPath = req.item.streamRemuxPath,
                        transcodePath = req.item.streamTranscodePath,
                    )
                } catch (_: Throwable) {
                    activeCompanionReq = null
                    if (coordinator.invalidateIfCurrent(gen, clearPending = false)) {
                        onError?.invoke(-1, -1004)
                        onStateChanged(false, null, 0)
                    }
                    return
                }
                // For remote remux/transcode streams starting at startPositionMs, server seeks cleanly.
                val clientStartMs = if (req.mode == PlaybackStreamMode.DIRECT) req.startPositionMs else 0L
                val sharedStore = if (req.mode == PlaybackStreamMode.DIRECT) {
                    PinnedHttpsMediaDataSource(
                        client = req.client,
                        streamPath = requestPath,
                        knownSizeBytes = req.item.sizeBytes,
                    ).store
                } else {
                    null
                }
                val factory = PinnedHttpsExoDataSource.Factory(
                    client = req.client,
                    requestPath = requestPath,
                    knownSizeBytes = req.item.sizeBytes,
                    mode = req.mode,
                    sharedStore = sharedStore,
                )
                cachedAudioLabel = req.item.audioTracks.firstOrNull { it.index == req.audioTrackIndex }?.displayLabel()
                    ?: "DEFAULT"
                onAudioLabelChanged?.invoke(cachedAudioLabel)
                startExoPlayerOnMain(
                    surface = surface,
                    gen = gen,
                    title = req.item.title,
                    startPositionMs = clientStartMs,
                    mediaUri = Uri.parse("chaosvr://companion${requestPath.substringBefore('?')}"),
                    dataSourceFactory = factory,
                    directStore = sharedStore,
                    companionReq = req,
                )
            }
        }
    }

    private fun startExoPlayerOnMain(
        surface: Surface,
        gen: Long,
        title: String,
        startPositionMs: Long,
        mediaUri: Uri,
        dataSourceFactory: androidx.media3.datasource.DataSource.Factory,
        directStore: SharedRangeChunkStore? = null,
        companionReq: PendingRequest.Companion? = null,
    ) {
        releasePlayerOnMain()
        if (!coordinator.isCurrent(gen)) {
            directStore?.releaseHandle()
            return
        }
        activeCompanionReq = companionReq
        activeDirectStore = directStore

        val renderersFactory = object : DefaultRenderersFactory(context) {
            override fun buildAudioSink(
                ctx: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean,
            ): AudioSink {
                val baseSink = DefaultAudioSink.Builder(ctx)
                    .setAudioProcessors(arrayOf(hrtfProcessor))
                    .setEnableFloatOutput(false)
                    .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                    .setAudioOffloadSupportProvider { _, _ -> AudioOffloadSupport.DEFAULT_UNSUPPORTED }
                    .build()
                // Block compressed passthrough & offload so all audio decodes to PCM through hrtfProcessor (<= 82 dBA cap).
                return object : ForwardingAudioSink(baseSink) {
                    override fun supportsFormat(format: Format): Boolean =
                        format.sampleMimeType == MimeTypes.AUDIO_RAW && super.supportsFormat(format)

                    override fun getFormatSupport(format: Format): Int =
                        if (format.sampleMimeType == MimeTypes.AUDIO_RAW) {
                            super.getFormatSupport(format)
                        } else {
                            AudioSink.SINK_FORMAT_UNSUPPORTED
                        }

                    override fun getFormatOffloadSupport(format: Format): AudioOffloadSupport =
                        AudioOffloadSupport.DEFAULT_UNSUPPORTED
                }
            }
        }.setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF)

        val player = ExoPlayer.Builder(context, renderersFactory)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
            .build()
        exoPlayer = player
        player.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                .build(),
            /* handleAudioFocus = */ true,
        )
        player.repeatMode = if (coordinator.looping) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        player.setVideoSurface(surface)
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (!coordinator.isCurrent(gen)) return
                when (playbackState) {
                    Player.STATE_BUFFERING -> onBufferingChanged?.invoke(true)
                    Player.STATE_READY -> {
                        onBufferingChanged?.invoke(false)
                        val dur = player.duration.let { if (it > 0L && it != C.TIME_UNSET) it else 0L }
                        if (dur > 0L) cachedDurationMs = dur
                        val effStartMs = companionReq?.startPositionMs ?: startPositionMs
                        cachedPositionMs = currentBaseOffsetMs() + player.currentPosition.coerceAtLeast(0L)
                        if (coordinator.markPrepared(gen, title)) {
                            if (effStartMs > 0L && resumeAnnouncedForGen != gen) {
                                val resolved = CinemaPlaybackCoordinator.resolveResumeStartMs(effStartMs, cachedDurationMs)
                                if (resolved > 0L) {
                                    resumeAnnouncedForGen = gen
                                    onResumeApplied?.invoke(title, resolved)
                                }
                            }
                            onStateChanged(player.isPlaying, title, hrtfProcessor.activeInputChannels)
                        }
                    }
                    Player.STATE_ENDED -> {
                        onBufferingChanged?.invoke(false)
                        cachedPlaying = false
                        if (!coordinator.looping) {
                            onStateChanged(false, coordinator.currentTitle(), 0)
                            onCompletion?.invoke(coordinator.currentTitle())
                        }
                    }
                    Player.STATE_IDLE -> Unit
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (!coordinator.isCurrent(gen)) return
                cachedPlaying = isPlaying
                cachedPositionMs = currentBaseOffsetMs() + player.currentPosition.coerceAtLeast(0L)
                mainHandler.removeCallbacks(positionSyncRunnable)
                if (isPlaying) {
                    mainHandler.post(positionSyncRunnable)
                }
                if (coordinator.isPrepared()) {
                    onStateChanged(isPlaying, coordinator.currentTitle() ?: title, hrtfProcessor.activeInputChannels)
                }
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (!coordinator.isCurrent(gen)) return
                if (videoSize.width > 0 && videoSize.height > 0) {
                    @Suppress("DEPRECATION")
                    val unapplied = UniversalMediaFormatRegistry.normalizeRotationDeg(videoSize.unappliedRotationDegrees)
                    // Only apply unappliedRotationDegrees so SurfaceTexture-rotated or transcoded frames never double-rotate.
                    cachedRotationDeg = unapplied
                    if (coordinator.recordVideoSize(gen, videoSize.width, videoSize.height)) {
                        onVideoSizeChanged?.invoke(videoSize.width, videoSize.height)
                        onVideoMetadataChanged?.invoke(videoSize.width, videoSize.height, unapplied)
                    }
                }
            }

            override fun onTracksChanged(tracks: Tracks) {
                if (!coordinator.isCurrent(gen)) return
                lastTracks = tracks
                val opts = mutableListOf<EmbeddedAudioOption>()
                tracks.groups.forEachIndexed { gIdx, group ->
                    if (group.type == C.TRACK_TYPE_AUDIO) {
                        for (tIdx in 0 until group.length) {
                            val fmt = group.getTrackFormat(tIdx)
                            val lang = fmt.language?.uppercase().orEmpty()
                            val label = fmt.label?.takeIf { it.isNotBlank() }
                                ?: listOfNotNull(
                                    lang.ifEmpty { null },
                                    fmt.sampleMimeType?.substringAfter('/')?.uppercase(),
                                    if (fmt.channelCount > 0) "${fmt.channelCount}ch" else null,
                                ).joinToString(" ").ifEmpty { "Track ${opts.size + 1}" }
                            opts += EmbeddedAudioOption(gIdx, tIdx, label, fmt.channelCount.coerceAtLeast(0))
                        }
                    }
                }
                embeddedAudioOptions = opts
                if (opts.isNotEmpty() && (activeCompanionReq == null || activeCompanionReq?.mode == PlaybackStreamMode.DIRECT)) {
                    val label = opts.getOrNull(embeddedAudioSelectedIdx)?.label ?: opts.first().label
                    cachedAudioLabel = label
                    onAudioLabelChanged?.invoke(label)
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                if (!coordinator.isCurrent(gen)) return
                val compReq = activeCompanionReq
                val surf = activeSurface
                if (compReq != null && surf != null) {
                    val nextMode = MediaPlaybackPolicy.fallbackModeAfterError(compReq.mode, compReq.attemptIndex)
                    if (nextMode != null) {
                        val resumeAt = cachedPositionMs.coerceAtLeast(compReq.startPositionMs)
                        val nextReq = compReq.copy(
                            mode = nextMode,
                            startPositionMs = resumeAt,
                            attemptIndex = compReq.attemptIndex + 1,
                        )
                        onFallbackModeChanged?.invoke(nextMode, compReq.item.title)
                        mainHandler.post {
                            if (coordinator.isCurrent(gen) && activeSurface != null) {
                                openAndPlayCompanion(
                                    client = nextReq.client,
                                    item = nextReq.item,
                                    startPositionMs = nextReq.startPositionMs,
                                    initialMode = nextReq.mode,
                                    audioTrackIndex = nextReq.audioTrackIndex,
                                    attemptIndex = nextReq.attemptIndex,
                                    keepSubtitles = true,
                                    preservePositionMs = resumeAt,
                                )
                            }
                        }
                        return
                    }
                }
                onBufferingChanged?.invoke(false)
                activeCompanionReq = null
                if (coordinator.invalidateIfCurrent(gen, clearPending = false)) {
                    releasePlayerOnMain()
                    onError?.invoke(error.errorCode, -1010)
                    onStateChanged(false, null, 0)
                }
            }
        })

        val mediaItem = MediaItem.fromUri(mediaUri)
        if (startPositionMs > 0L) {
            player.setMediaItem(mediaItem, startPositionMs)
        } else {
            player.setMediaItem(mediaItem)
        }
        player.playWhenReady = true
        player.prepare()
    }

    fun durationMs(): Long = cachedDurationMs

    fun positionMs(): Long = cachedPositionMs

    fun seekTo(positionMs: Long): Boolean {
        val comp = activeCompanionReq
        val canServerSeek = comp != null && comp.mode != PlaybackStreamMode.DIRECT
        if (!coordinator.isPrepared() && !canServerSeek) return false
        val target = CinemaPlaybackCoordinator.clampSeekTarget(positionMs, cachedDurationMs)
        cachedPositionMs = target
        runOnMain {
            val curComp = activeCompanionReq
            if (curComp != null && curComp.mode != PlaybackStreamMode.DIRECT) {
                openAndPlayCompanion(
                    client = curComp.client,
                    item = curComp.item,
                    startPositionMs = target,
                    initialMode = curComp.mode,
                    audioTrackIndex = curComp.audioTrackIndex,
                    attemptIndex = curComp.attemptIndex,
                    keepSubtitles = true,
                    preservePositionMs = target,
                )
            } else {
                exoPlayer?.seekTo(target)
            }
        }
        return true
    }

    fun seekBy(deltaMs: Long): Boolean {
        val comp = activeCompanionReq
        val canServerSeek = comp != null && comp.mode != PlaybackStreamMode.DIRECT
        if (!coordinator.isPrepared() && !canServerSeek) return false
        val target = CinemaPlaybackCoordinator.computeSeekByTarget(cachedPositionMs, deltaMs, cachedDurationMs)
        return seekTo(target)
    }

    fun jumpToChapter(next: Boolean): String? {
        val chapters = cachedChapters
        if (chapters.isEmpty()) return null
        val targetMs = if (next) {
            MediaPlaybackPolicy.nextChapterStartMs(chapters, cachedPositionMs)
        } else {
            MediaPlaybackPolicy.prevChapterStartMs(chapters, cachedPositionMs)
        } ?: return null
        seekTo(targetMs)
        return chapters.firstOrNull { it.startMs == targetMs }?.title ?: "Chapter"
    }

    fun cycleAudioTrack(): String {
        val comp = activeCompanionReq
        if (comp != null && comp.mode != PlaybackStreamMode.DIRECT && comp.item.audioTracks.size > 1) {
            val curPos = comp.item.audioTracks.indexOfFirst { it.index == comp.audioTrackIndex }.coerceAtLeast(0)
            val nextTrack = comp.item.audioTracks[(curPos + 1) % comp.item.audioTracks.size]
            val resumeAt = cachedPositionMs.coerceAtLeast(comp.startPositionMs)
            cachedAudioLabel = nextTrack.displayLabel()
            onAudioLabelChanged?.invoke(cachedAudioLabel)
            openAndPlayCompanion(
                client = comp.client,
                item = comp.item,
                startPositionMs = resumeAt,
                initialMode = comp.mode,
                audioTrackIndex = nextTrack.index,
                attemptIndex = comp.attemptIndex,
                keepSubtitles = true,
                preservePositionMs = resumeAt,
            )
            return cachedAudioLabel
        }
        val opts = embeddedAudioOptions
        if (opts.size <= 1) return cachedAudioLabel
        embeddedAudioSelectedIdx = (embeddedAudioSelectedIdx + 1) % opts.size
        val picked = opts[embeddedAudioSelectedIdx]
        cachedAudioLabel = picked.label
        onAudioLabelChanged?.invoke(picked.label)
        runOnMain {
            val player = exoPlayer ?: return@runOnMain
            val group = lastTracks.groups.getOrNull(picked.groupIndex) ?: return@runOnMain
            player.trackSelectionParameters = player.trackSelectionParameters
                .buildUpon()
                .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
                .addOverride(TrackSelectionOverride(group.mediaTrackGroup, picked.trackIndex))
                .build()
        }
        return picked.label
    }

    fun togglePlayPause(): Boolean {
        if (!coordinator.isPrepared()) return false
        val targetPlaying = !cachedPlaying
        cachedPlaying = targetPlaying
        runOnMain {
            val player = exoPlayer ?: return@runOnMain
            if (targetPlaying) player.play() else player.pause()
        }
        onStateChanged(targetPlaying, coordinator.currentTitle(), hrtfProcessor.activeInputChannels)
        return targetPlaying
    }

    fun isPlaying(): Boolean = cachedPlaying

    fun release() {
        coordinator.invalidate(clearPending = true)
        activeCompanionReq = null
        resetCachedPlayback()
        runOnMain { releasePlayerOnMain() }
    }

    private fun resetCachedPlayback(
        keepChapters: Boolean = false,
        keepRotation: Boolean = false,
        keepHdr: Boolean = false,
        keepSubtitles: Boolean = false,
        preservePositionMs: Long? = null,
    ) {
        cachedPositionMs = preservePositionMs?.coerceAtLeast(0L) ?: 0L
        if (preservePositionMs == null) {
            cachedDurationMs = 0L
        }
        cachedPlaying = false
        embeddedAudioOptions = emptyList()
        embeddedAudioSelectedIdx = 0
        lastTracks = Tracks.EMPTY
        if (!keepChapters) cachedChapters = emptyList()
        if (!keepRotation) cachedRotationDeg = 0
        if (!keepHdr) cachedHdrPolicy = MediaPlaybackPolicy.resolveHdrPolicy(Build.VERSION.SDK_INT, null, null)
        if (!keepSubtitles) activeSubtitleTrack = null
    }

    private fun releasePlayerOnMain() {
        mainHandler.removeCallbacks(positionSyncRunnable)
        val player = exoPlayer
        exoPlayer = null
        if (player != null) {
            try {
                player.clearVideoSurface()
                player.stop()
                player.release()
            } catch (_: Throwable) {
            }
        }
        val store = activeDirectStore
        activeDirectStore = null
        store?.releaseHandle()
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }
}
