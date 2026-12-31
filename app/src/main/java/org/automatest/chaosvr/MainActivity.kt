// SPDX-License-Identifier: MIT
package org.automatest.chaosvr

import android.animation.ValueAnimator
import android.app.Activity
import android.app.ActivityManager
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Rect
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.opengl.GLSurfaceView
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.OpenableColumns
import android.view.Display
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.Surface
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import java.nio.ByteBuffer
import org.automatest.chaosvr.diagnostics.ChaosVrDiagnosticRingLogger
import org.automatest.chaosvr.gl.ChaosVrGlRenderer
import org.automatest.chaosvr.gl.ImuSensorDriver
import org.automatest.chaosvr.media.CardooInputRouter
import org.automatest.chaosvr.media.ChaosPillar
import org.automatest.chaosvr.media.CinemaLibraryManager
import org.automatest.chaosvr.media.CinemaMediaIntentAndFormatDetector
import org.automatest.chaosvr.media.CinemaMoviePlayer
import org.automatest.chaosvr.media.CinemaPreferencesState
import org.automatest.chaosvr.media.CinemaRuntimeBridge
import org.automatest.chaosvr.media.CompanionCatalog
import org.automatest.chaosvr.media.CompanionCatalogCoordinator
import org.automatest.chaosvr.media.CompanionLanClient
import org.automatest.chaosvr.media.CompanionMediaItem
import org.automatest.chaosvr.media.CompanionPairingConfig
import org.automatest.chaosvr.media.CompanionPersistencePolicy
import org.automatest.chaosvr.media.DownloadProgressFormatter
import org.automatest.chaosvr.media.DownloadProgressSnapshot
import org.automatest.chaosvr.media.ExperienceCatalog
import org.automatest.chaosvr.media.LocalMovieItem
import org.automatest.chaosvr.media.MediaPlaybackPolicy
import org.automatest.chaosvr.media.PinnedHttpsMediaDataSource
import org.automatest.chaosvr.media.PlaybackStreamMode
import org.automatest.chaosvr.media.RemotePlaySessionConfig
import org.automatest.chaosvr.media.RemotePlayTargetApp
import org.automatest.chaosvr.media.SubtitleFormat
import org.automatest.chaosvr.media.SubtitleTrackEngine
import org.automatest.chaosvr.media.UniversalMediaFormatRegistry
import org.automatest.chaosvr.media.VrExperienceItem
import org.automatest.chaosvr.navigation.ChaosVrBackNavigationEngine
import org.automatest.chaosvr.remoteplay.PlayStationGamepadRouter
import org.automatest.chaosvr.remoteplay.RemotePlayAndroidHost
import org.automatest.chaosvr.remoteplay.RemotePlayApiClient
import org.automatest.chaosvr.remoteplay.RemotePlayPreferencesStore
import org.automatest.chaosvr.remoteplay.RemotePlayProjectionService
import org.automatest.chaosvr.remoteplay.RemotePlayStreamPlayer
import org.automatest.chaosvr.safety.RestMode
import org.automatest.chaosvr.safety.ShieldState
import org.automatest.chaosvr.ui.CaliberDiagnosticsSheetView
import org.automatest.chaosvr.ui.CaliberFloatingExitToastView
import org.automatest.chaosvr.ui.CompanionPairDialog
import org.automatest.chaosvr.ui.KeepScreenOnPolicy
import org.automatest.chaosvr.ui.KidHubOverlay
import org.automatest.chaosvr.ui.MediaThumbnailLoader
import org.automatest.chaosvr.ui.ParentDrawerView
import org.automatest.chaosvr.ui.RestSanctuaryOverlay
import org.automatest.chaosvr.ui.SafeRetroAudioEngine
import org.automatest.chaosvr.ui.TouchShieldRingView
import org.automatest.chaosvr.ui.caliber.CaliberAsyncAction
import org.automatest.chaosvr.ui.caliber.CaliberAsyncActionController
import org.automatest.chaosvr.worlds.BastionSlot
import org.automatest.chaosvr.worlds.VoxelSandboxGrid
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicLong

class MainActivity : Activity() {
    private val session = ChaosVrSessionController()
    private val cinemaBridge by lazy {
        CinemaRuntimeBridge(session.cinemaPlayer, session.hrtfProcessor, session.acousticBus)
    }
    private val handler = Handler(Looper.getMainLooper())
    private val ioPool = Executors.newFixedThreadPool(2)
    private val catalogPool = Executors.newSingleThreadExecutor()
    private val statPool = Executors.newSingleThreadExecutor()
    private val diagPool = Executors.newSingleThreadExecutor { r ->
        Thread(r, "chaosvr-diag-writer").apply { isDaemon = true }
    }

    private val backNavEngine = ChaosVrBackNavigationEngine()
    private val networkSwitchTracker = CompanionPersistencePolicy.NetworkSwitchTracker()
    private lateinit var diagnosticLogger: ChaosVrDiagnosticRingLogger
    private lateinit var exitToastView: CaliberFloatingExitToastView
    private var activeCompanionDialog: Dialog? = null
    private var activeDiagnosticsDialog: Dialog? = null
    private var processStartElapsedMs: Long = 0L
    private var backInvokedCallback: Any? = null
    private var networkCallbackRegistered: Boolean = false
    private var edgeSwipeTracking: Boolean = false
    private var edgeSwipeStartX: Float = 0f
    private var edgeSwipeStartY: Float = 0f
    private var edgeSwipeTriggered: Boolean = false
    private val diagFlushScheduled = java.util.concurrent.atomic.AtomicBoolean(false)
    private var lastProcessStateSummary: String? = null

    private val clearColdCrashCounterRunnable = Runnable {
        if (!isFinishing && !isDestroyed) {
            getSharedPreferences(DIAG_PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putInt(DIAG_KEY_COLD_CRASHES, 0)
                .apply()
        }
    }

    private val hideExitToastRunnable = Runnable {
        if (::exitToastView.isInitialized) {
            exitToastView.hideToast()
        }
        backNavEngine.resetExitArm()
    }

    private val connectivityManager by lazy {
        getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    }

    private val defaultNetworkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            dispatchNetworkCapabilitiesUpdate(networkCapabilities)
        }

        override fun onLost(network: Network) {
            networkSwitchTracker.recordTransition(
                CompanionPersistencePolicy.NetworkTransport.OFFLINE,
                companionClient != null,
                SystemClock.elapsedRealtime(),
            )
        }
    }

    private lateinit var glView: GLSurfaceView
    private lateinit var imuDriver: ImuSensorDriver
    private lateinit var renderer: ChaosVrGlRenderer
    private lateinit var audioEngine: SafeRetroAudioEngine
    private lateinit var moviePlayer: CinemaMoviePlayer

    private lateinit var hubOverlay: KidHubOverlay
    private lateinit var shieldRing: TouchShieldRingView
    private lateinit var restOverlay: RestSanctuaryOverlay
    private lateinit var parentDrawer: ParentDrawerView
    private lateinit var thumbnailLoader: MediaThumbnailLoader

    private val displayManager by lazy { getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager }
    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Display.DEFAULT_DISPLAY || displayId == currentDisplayId()) {
                updateDisplayRotation()
            }
        }
    }

    private var cachedLocalMovies: List<LocalMovieItem> = emptyList()
    private var cachedLocalExperiences: List<LocalMovieItem> = emptyList()
    @Volatile private var companionClient: CompanionLanClient? = null
    private var companionStatusText: String = CompanionCatalogCoordinator.DEFAULT_UNPAIRED_STATUS
    private var companionWasInFlight: Boolean = false
    private var companionRefreshResetRunnable: Runnable? = null
    private var localRefreshResetRunnable: Runnable? = null
    private val companionRefreshAction: CaliberAsyncActionController by lazy {
        CaliberAsyncActionController(
            idleLabel = CaliberAsyncAction.DEFAULT_IDLE_LABEL,
            reduceMotionProvider = { !ValueAnimator.areAnimatorsEnabled() },
            scheduleReset = { delayMs, task ->
                companionRefreshResetRunnable?.let { handler.removeCallbacks(it) }
                companionRefreshResetRunnable = task
                handler.postDelayed(task, delayMs)
            },
            cancelPendingResets = {
                companionRefreshResetRunnable?.let { handler.removeCallbacks(it) }
                companionRefreshResetRunnable = null
            },
            uiExecutor = Executor { runnable -> runOnUiThread(runnable) },
            onStateChanged = { snap ->
                if (!isFinishing && !isDestroyed && ::hubOverlay.isInitialized) {
                    hubOverlay.updateCompanionRefreshAction(snap)
                }
            },
        )
    }
    private val localLibraryRefreshAction: CaliberAsyncActionController by lazy {
        CaliberAsyncActionController(
            idleLabel = "RESCAN",
            reduceMotionProvider = { !ValueAnimator.areAnimatorsEnabled() },
            scheduleReset = { delayMs, task ->
                localRefreshResetRunnable?.let { handler.removeCallbacks(it) }
                localRefreshResetRunnable = task
                handler.postDelayed(task, delayMs)
            },
            cancelPendingResets = {
                localRefreshResetRunnable?.let { handler.removeCallbacks(it) }
                localRefreshResetRunnable = null
            },
            uiExecutor = Executor { runnable -> runOnUiThread(runnable) },
            onStateChanged = { snap ->
                if (!isFinishing && !isDestroyed && ::hubOverlay.isInitialized) {
                    hubOverlay.updateLocalRefreshAction(snap)
                }
            },
        )
    }
    private val companionCatalogCoordinator: CompanionCatalogCoordinator by lazy {
        CompanionCatalogCoordinator(
            ioExecutor = catalogPool,
            uiExecutor = Executor { runnable -> runOnUiThread(runnable) },
            onPersistRotatedConfig = { updatedCfg ->
                if (!isFinishing && !isDestroyed) {
                    saveCompanionConfig(updatedCfg)
                    companionClient = companionCatalogCoordinator.activeClient
                }
            },
            onStateChanged = { snap ->
                if (isFinishing || isDestroyed) return@CompanionCatalogCoordinator
                companionClient = companionCatalogCoordinator.activeClient
                companionStatusText = snap.statusText
                session.setCompanionState(snap.config, snap.catalog)
                val wasLoading = companionWasInFlight
                companionWasInFlight = snap.inFlight
                when {
                    snap.inFlight -> companionRefreshAction.syncExternalLoading()
                    snap.lastFailed -> {
                        companionRefreshAction.completeError(snap.errorReason)
                        if (::hubOverlay.isInitialized) {
                            hubOverlay.showHint(
                                snap.errorReason ?: CaliberAsyncAction.redactErrorReason(null),
                                onRetry = ::refreshOrPairCompanion,
                            )
                        }
                    }
                    (wasLoading || companionRefreshAction.isInFlight()) && snap.config != null -> {
                        companionRefreshAction.completeSuccess(snap.lastSeenEpochMs ?: System.currentTimeMillis())
                    }
                    snap.config == null -> companionRefreshAction.resetToIdle(clearLastUpdated = true)
                }
                if (session.diegeticMenuOpen) syncDeckStateToRenderer()
                if (snap.hideHint && ::hubOverlay.isInitialized) {
                    hubOverlay.hideHint()
                }
                if (::hubOverlay.isInitialized) {
                    syncHubData()
                }
            },
        )
    }
    private val remotePlayHost by lazy {
        RemotePlayAndroidHost(this).apply {
            onProjectionStopped = {
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    if (session.remotePlayActive) {
                        stopRemotePlayRuntime()
                        session.exitVrMode()
                        renderer.vrStereoMode = false
                        syncOverlays()
                        hubOverlay.showHint("Screen projection stopped — Console VR ended.")
                    }
                }
            }
        }
    }
    private val remotePlayPrefs by lazy {
        RemotePlayPreferencesStore.fromSharedPreferences(
            getSharedPreferences(RemotePlayPreferencesStore.PREFS_NAME, Context.MODE_PRIVATE),
        )
    }
    private val gamepadRouter = PlayStationGamepadRouter()
    private var remotePlayStreamPlayer: RemotePlayStreamPlayer? = null
    private var remotePlaySurface: Surface? = null
    private var remotePlayOesTexture: android.graphics.SurfaceTexture? = null
    private var remotePlayBlackoutDetected = false
    private var remotePlayFps = 0f
    private var remotePlayRttMs = -1
    private var lastControllerVid = 0
    private var lastControllerPid = 0
    private var pendingProjectionStart = false
    private val downloadProgress = ConcurrentHashMap<String, DownloadProgressSnapshot>()
    private val downloadErrors = ConcurrentHashMap<String, String>()
    private val activeDownloads = ConcurrentHashMap<String, Long>()
    private val downloadEpoch = AtomicLong(0L)
    private val downloadAttemptSeq = AtomicLong(0L)
    private var isActivityResumed = false
    private var headsetProximityNear = false
    private var lastKeepScreenOn: Boolean? = null
    private val sensorManager by lazy { getSystemService(Context.SENSOR_SERVICE) as? SensorManager }
    private val proximitySensor by lazy { sensorManager?.getDefaultSensor(Sensor.TYPE_PROXIMITY) }
    private val proximityListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            if (!isActivityResumed) return
            val dist = event.values.firstOrNull() ?: return
            val near = KeepScreenOnPolicy.isProximityNear(dist, event.sensor.maximumRange)
            if (near != headsetProximityNear) {
                headsetProximityNear = near
                syncKeepScreenOn()
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }
    private val playbackEpoch = AtomicLong(0L)
    private var lastPlaybackTitle: String? = null
    private var lastPlaybackRetry: (() -> Unit)? = null

    // CardoO VR Max mechanical Action Button & Touch-Shield state
    private val cardooDebouncer = CardooInputRouter.CardooKeyDebouncer()
    private val pendingLongPressKeys = mutableSetOf<Int>()
    private val consumedLongPressKeys = mutableSetOf<Int>()
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var draggingOrbit = false
    private var parentHoldActive = false
    private var vrButtonDownMs = 0L
    private var lastVrTapUpMs = 0L
    private var vrWalkTriggered = false
    private val deckLaunchEpoch = AtomicLong(0L)
    private var resumePersistTicks = 0
    private var pendingScrubTargetMs: Long? = null
    private var pendingScrubUntilNs: Long = 0L

    private fun clearPendingScrub() {
        pendingScrubTargetMs = null
        pendingScrubUntilNs = 0L
    }

    private val pendingSingleTapRunnable = Runnable {
        if (session.isVrMode && !session.parentDrawerOpen) {
            dispatchCardooSingleTap()
        }
    }

    private val holdTickRunnable = object : Runnable {
        override fun run() {
            if (!parentHoldActive) return
            val nowMs = System.currentTimeMillis()
            val heldMs = nowMs - vrButtonDownMs
            val unlocked = session.touchShield.onHoldTick(nowMs)
            // Keep VR 100% zero-HUD on brief taps/walks/recenter holds; show mono 5s Parent-Lock ring only past 1.85s.
            if (session.isVrMode && !session.diegeticMenuOpen && session.restTimer.mode == RestMode.ACTIVE && heldMs >= 450L && heldMs < 650L && session.activePillar == ChaosPillar.LOOK && !vrWalkTriggered) {
                vrWalkTriggered = true
                imuDriver.walkForwardPulse(0.65f)
                renderer.triggerWalkVignettePulse()
            }
            if (!session.isVrMode || heldMs >= 1_850L) {
                shieldRing.update(
                    session.touchShield.state,
                    session.touchShield.holdProgress(nowMs),
                    session.touchShield.remainingHoldSeconds(nowMs),
                )
            }
            if (unlocked) {
                parentHoldActive = false
                audioEngine.playUnlockChime()
                openParentDrawer()
            } else {
                handler.postDelayed(this, 60L)
            }
        }
    }

    private val clearAbortFlashRunnable = Runnable {
        if (session.touchShield.state == ShieldState.ABORT_FLASH) {
            session.touchShield.lock()
            shieldRing.update(ShieldState.SHIELDED, 0f, 5)
            hubOverlay.hideHint()
        }
    }

    private val sessionTickRunnable = object : Runnable {
        override fun run() {
            if (session.isVrMode && session.restTimer.mode == RestMode.ACTIVE) {
                session.restTimer.tickActive(1L)
                session.advanceBastionNight(1f)
            } else if (session.restTimer.mode == RestMode.REST_BREAK_20S) {
                session.restTimer.tickRest(1L)
                if (session.finishRestBreakIfElapsed()) {
                    renderer.requestWorldSwitch(session.activeWorld)
                    hubOverlay.selectWorld(session.activeWorld)
                }
            }
            val activeKey = session.cinemaActiveMediaKey
            if (activeKey != null && ::moviePlayer.isInitialized && moviePlayer.isPlaying()) {
                val posMs = moviePlayer.positionMs()
                val durMs = moviePlayer.durationMs()
                val prevResume = session.resumePositionFor(activeKey)
                session.recordCinemaResumePosition(activeKey, posMs, durMs)
                resumePersistTicks++
                val cleared = prevResume > 0L && session.resumePositionFor(activeKey) == 0L
                if (cleared || resumePersistTicks >= 5) {
                    resumePersistTicks = 0
                    saveCinemaPreferences()
                }
            }
            syncOverlays()
            if (!session.isVrMode && ::hubOverlay.isInitialized && companionClient != null) {
                hubOverlay.updateCompanionStatusText(formatCompanionStatusWithFreshness())
            }
            handler.postDelayed(this, 1000L)
        }
    }

    private var activeSubtitleCycleIdx: Int = -1
    private var activeRemoteSubtitleItem: CompanionMediaItem? = null
    private var activeLocalSubtitleMovie: LocalMovieItem? = null
    private val subtitleReqToken = java.util.concurrent.atomic.AtomicLong(0L)

    private fun resetCinemaMediaExtras(
        remoteItem: CompanionMediaItem? = null,
        localItem: LocalMovieItem? = null,
        metadataRotationDeg: Int = 0,
        audioLabel: String = "AUTO",
    ) {
        subtitleReqToken.incrementAndGet()
        activeRemoteSubtitleItem = remoteItem
        activeLocalSubtitleMovie = localItem
        activeSubtitleCycleIdx = -1
        session.resetCinemaRotationDeg()
        session.setCinemaTrackLabels(audioLabel = audioLabel, subtitleLabel = "OFF")
        if (::renderer.isInitialized) {
            renderer.cinemaMetadataRotationDeg = metadataRotationDeg
            renderer.cinemaManualRotationDeg = 0
            renderer.setActiveSubtitleText("")
        }
    }

    private val subtitleTickRunnable = object : Runnable {
        override fun run() {
            if (::renderer.isInitialized && ::moviePlayer.isInitialized && moviePlayer.isPlaying()) {
                val text = if (session.cinemaSubtitlesEnabled) moviePlayer.activeSubtitleCueText() else ""
                renderer.setActiveSubtitleText(text)
                handler.postDelayed(this, 200L)
            } else if (::renderer.isInitialized) {
                renderer.setActiveSubtitleText("")
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        processStartElapsedMs = SystemClock.elapsedRealtime()
        initDiagnosticForensics()
        registerPredictiveBackCallback()
        enableImmersiveSticky()
        cinemaBridge.prepareLocalUri("cas://01-caliber-obsidian-cinema", isDrmProtected = false, hasEglProtectedExt = false)

        audioEngine = SafeRetroAudioEngine(session.acousticBus)
        thumbnailLoader = MediaThumbnailLoader(this)
        imuDriver = ImuSensorDriver(this)
        updateDisplayRotation()
        moviePlayer = CinemaMoviePlayer(this, imuDriver) { playing, title, channels ->
            val stateEpoch = playbackEpoch.get()
            runOnUiThread {
                if (isFinishing || isDestroyed || playbackEpoch.get() != stateEpoch) return@runOnUiThread
                session.updateCinemaPlayback(playing, title, channels)
                renderer.cinemaPlayingVideo = playing
                handler.removeCallbacks(subtitleTickRunnable)
                if (playing) {
                    handler.post(subtitleTickRunnable)
                } else {
                    renderer.setActiveSubtitleText("")
                }
                syncDeckStateToRenderer()
                syncKeepScreenOn()
                if (playing && ::hubOverlay.isInitialized) {
                    hubOverlay.hideHint()
                }
            }
        }.apply {
            onVideoSizeChanged = { width, height ->
                renderer.requestVideoFboResize(width, height)
                renderer.cinemaVideoWidth = width
                renderer.cinemaVideoHeight = height
            }
            onVideoMetadataChanged = { width, height, rotDeg ->
                renderer.cinemaVideoWidth = width
                renderer.cinemaVideoHeight = height
                renderer.cinemaMetadataRotationDeg = rotDeg
            }
            onFallbackModeChanged = { mode, title ->
                val fbEpoch = playbackEpoch.get()
                runOnUiThread {
                    if (isFinishing || isDestroyed || playbackEpoch.get() != fbEpoch) return@runOnUiThread
                    if (::renderer.isInitialized) {
                        if (mode == PlaybackStreamMode.TRANSCODE) {
                            renderer.cinemaMetadataRotationDeg = 0
                        }
                        renderer.showToast("STREAM: ${mode.queryValue.uppercase()}")
                        if (::hubOverlay.isInitialized) {
                            hubOverlay.showHint("Switching $title to ${mode.queryValue.uppercase()} stream...")
                        }
                    }
                }
            }
            onAudioLabelChanged = { label ->
                val audioEpoch = playbackEpoch.get()
                runOnUiThread {
                    if (isFinishing || isDestroyed || playbackEpoch.get() != audioEpoch) return@runOnUiThread
                    session.setCinemaTrackLabels(audioLabel = label)
                    if (::hubOverlay.isInitialized) {
                        syncHubData()
                    }
                }
            }
            onError = { what, extra ->
                val errorEpoch = playbackEpoch.get()
                runOnUiThread {
                    if (isFinishing || isDestroyed || !::hubOverlay.isInitialized) return@runOnUiThread
                    if (playbackEpoch.get() != errorEpoch) return@runOnUiThread
                    handlePlaybackFailure(
                        title = lastPlaybackTitle ?: session.cinemaNowPlaying,
                        reasonTag = ChaosVrSessionController.mediaErrorTag(what, extra),
                    )
                }
            }
            onCompletion = { finishedTitle ->
                runOnUiThread {
                    clearPendingScrub()
                    val key = session.cinemaActiveMediaKey
                    if (key != null && (finishedTitle == null || session.cinemaNowPlaying == finishedTitle)) {
                        session.clearCinemaResumePosition(key)
                        saveCinemaPreferences()
                    }
                    syncHubData()
                }
            }
            onResumeApplied = { _, _ ->
                renderer.triggerFeedbackCue(CardooInputRouter.FeedbackCueKind.RESUME)
            }
        }
        renderer = ChaosVrGlRenderer(
            imuDriver = imuDriver,
            initialWorldSlug = session.activeWorld,
            initialIpdMm = session.kidIpdMm,
            assetManager = assets,
        ).apply {
            setVoxelSandbox(session.voxelGrid)
            onSpriteDissolved = { total ->
                session.recordSpriteDissolved(total)
                audioEngine.playSpritePop()
            }
            onCinemaSurfaceReady = { surface ->
                moviePlayer.attachSurface(surface)
            }
            onRemotePlaySurfaceReady = { surface ->
                remotePlaySurface = surface
                remotePlayStreamPlayer?.attachSurface(surface)
            }
            onRemotePlaySurfaceTextureReady = { st ->
                remotePlayOesTexture = st
                if (remotePlayHost.isProjectionActive) {
                    remotePlayHost.rebindSurface(st)
                }
            }
            onRemotePlayBlackoutDetected = {
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    handleRemotePlayBlackout()
                }
            }
            onGazeRecenterTriggered = {
                runOnUiThread {
                    if (!isFinishing && !isDestroyed && ::audioEngine.isInitialized) {
                        audioEngine.playBeaconChime()
                        renderer.showToast("RECENTERED")
                    }
                }
            }
            onDeckOpenedByNadir = {
                runOnUiThread {
                    if (!isFinishing && !isDestroyed &&
                        session.isVrMode && !session.parentDrawerOpen &&
                        session.restTimer.mode == RestMode.ACTIVE && !session.diegeticMenuOpen
                    ) {
                        session.toggleDiegeticMenu()
                        syncDeckStateToRenderer()
                        audioEngine.playBeaconChime()
                        renderer.showToast("CONTROL DECK")
                    }
                }
            }
            onDeckDismissedByHeadShake = {
                runOnUiThread {
                    if (!isFinishing && !isDestroyed && session.diegeticMenuOpen) {
                        session.closeDiegeticMenu()
                        syncDeckStateToRenderer()
                        audioEngine.playDeckDismiss()
                        renderer.showToast("DECK CLOSED")
                    }
                }
            }
            onDeckTileActivated = { tileId, expectedTargetKey ->
                runOnUiThread {
                    if (!isFinishing && !isDestroyed && session.diegeticMenuOpen) {
                        activateDeckTile(tileId, viaDwell = true, expectedTargetKey = expectedTargetKey)
                    }
                }
            }
        }

        val root = FrameLayout(this).apply {
            setBackgroundColor(getColor(R.color.caliber_obsidian))
        }

        glView = GLSurfaceView(this).apply {
            setEGLContextClientVersion(3)
            setRenderer(renderer)
            renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
        }
        root.addView(glView, matchParent())
        negotiatePreferredRefreshRate()

        hubOverlay = KidHubOverlay(
            context = this,
            initialWorldSlug = session.activeWorld,
            onSelectPillar = { pillar ->
                hubOverlay.hideHint()
                session.selectPillar(pillar)
                renderer.requestWorldSwitch(session.activeWorld)
                syncCinemaParamsToRenderer()
                if (pillar == ChaosPillar.CINEMA) {
                    companionCatalogCoordinator.onCinemaTabOpened()
                }
                syncOverlays()
                audioEngine.playWorldSwitch()
            },
            onWorldSelected = { theme ->
                hubOverlay.hideHint()
                session.selectWorld(theme.slug)
                renderer.requestWorldSwitch(theme.slug)
                audioEngine.playWorldSwitch()
            },
            onSelectExperience = { item ->
                hubOverlay.hideHint()
                session.selectExperience(item.id)
                renderer.requestWorldSwitch(session.activeWorld)
                syncCinemaParamsToRenderer()
                syncHubData()
                audioEngine.playWorldSwitch()
            },
            onStreamExperience = { item, remote ->
                if (ExperienceCatalog.ALL_EXPERIENCES.any { it.id == item.id }) {
                    session.selectExperience(item.id)
                } else {
                    session.selectCustomExperience(remote.id, remote.stereoMode)
                }
                enterVrModeForActivePillar(streamOverride = remote)
            },
            onDownloadExperience = { _, remote ->
                startCompanionDownload(remote, experiencesDir())
            },
            onPlaySavedExperience = { item, remote ->
                playSavedExperience(item, remote)
            },
            onStreamExtraExperience = { remote ->
                session.selectCustomExperience(remote.id, remote.stereoMode)
                enterVrModeForActivePillar()
            },
            onRefreshCompanion = ::refreshOrPairCompanion,
            onPullRefreshCompanion = {
                if (companionClient != null) {
                    refreshOrPairCompanion()
                }
            },
            onRefreshLocalLibraries = { refreshLocalLibraries(userInitiated = true) },
            onConnectCompanion = { showCompanionPairingDialog() },
            onStreamMovie = { remote ->
                session.selectPillar(ChaosPillar.CINEMA)
                enterVrModeForActivePillar(streamOverride = remote)
            },
            onDownloadMovie = { remote ->
                startCompanionDownload(remote, moviesDir())
            },
            onPlaySavedMovie = { remote ->
                playSavedMovie(remote)
            },
            onEnhanceMovie = { remote ->
                triggerRemoteEnhance("movies", remote)
            },
            onSelectLocalMovie = { local ->
                session.selectPillar(ChaosPillar.CINEMA)
                if (playLocalMovie(local)) {
                    enterVrModeForActivePillar()
                }
            },
            onPrepareLocalMovie = { local ->
                session.prepareLocalMovieProfile(local.detectedStereoMode, local.videoFile.name)
                saveCinemaPreferences()
                if (playLocalMovie(local)) {
                    hubOverlay.showHint("Prepared 3D+ real-time profile for ${local.title}")
                    enterVrModeForActivePillar()
                }
            },
            onPickLocalMovie = ::launchMoviePicker,
            onToggleCinemaViewMode = {
                session.toggleCinemaImmersiveFullscreen()
                syncCinemaParamsToRenderer()
                audioEngine.playWorldSwitch()
                syncHubData()
            },
            onToggleRecline = {
                val on = session.toggleCinemaReclineMode()
                imuDriver.setReclineMode(on && session.activePillar == ChaosPillar.CINEMA)
                saveCinemaPreferences()
                audioEngine.playWorldSwitch()
                syncHubData()
            },
            onCycleStereoMode = {
                session.cycleCinemaStereoMode()
                syncCinemaParamsToRenderer()
                syncHubData()
            },
            onToggleSgsr = {
                session.toggleCinemaSgsr()
                syncCinemaParamsToRenderer()
                syncHubData()
            },
            onToggleInterp = {
                session.toggleCinemaInterp()
                syncCinemaParamsToRenderer()
                syncHubData()
            },
            onCycleSurround = {
                val preset = session.cycleCinemaSurroundPreset()
                moviePlayer.setRoomPreset(preset)
                saveCinemaPreferences()
                syncHubData()
            },
            onSeekCinema = { deltaMs ->
                clearPendingScrub()
                if (moviePlayer.seekBy(deltaMs)) {
                    persistCurrentMovieResume()
                    renderer.triggerFeedbackCue(
                        if (deltaMs >= 0L) CardooInputRouter.FeedbackCueKind.SEEK_FORWARD
                        else CardooInputRouter.FeedbackCueKind.SEEK_BACKWARD,
                    )
                    syncHubData()
                }
            },
            onScrubToCinema = { targetMs ->
                val durMs = moviePlayer.durationMs()
                if (moviePlayer.seekTo(targetMs)) {
                    pendingScrubTargetMs = targetMs
                    pendingScrubUntilNs = System.nanoTime() + SCRUB_SETTLE_WINDOW_NS
                    session.cinemaActiveMediaKey?.let { key ->
                        session.recordCinemaResumePosition(key, targetMs, durMs)
                        saveCinemaPreferences()
                    }
                    hubOverlay.updateCinemaTimeline(targetMs, durMs)
                    syncHubData()
                }
            },
            onTogglePlayPauseCinema = {
                if (session.cinemaActiveMediaKey != null || moviePlayer.isPlaying()) {
                    moviePlayer.togglePlayPause()
                    persistCurrentMovieResume()
                    renderer.triggerFeedbackCue(CardooInputRouter.FeedbackCueKind.PLAY_PAUSE)
                    syncHubData()
                }
            },
            onRotateCinema = {
                val deg = session.cycleCinemaRotationDeg()
                renderer.cinemaManualRotationDeg = deg
                renderer.showToast("ROTATE ${deg}°")
                syncHubData()
            },
            onCycleAudioTrack = {
                val label = moviePlayer.cycleAudioTrack()
                session.setCinemaTrackLabels(audioLabel = label)
                renderer.showToast("AUDIO: $label")
                syncHubData()
            },
            onCycleSubtitleTrack = {
                cycleSubtitleTrack()
            },
            onChapterStep = { next ->
                val chTitle = moviePlayer.jumpToChapter(next)
                if (chTitle != null) {
                    persistCurrentMovieResume()
                    renderer.showToast(chTitle)
                    syncHubData()
                }
            },
            onPlayVr = { enterVrModeForActivePillar() },
            onToggleExplore = { audioEngine.playWorldSwitch() },
            onRecenter = {
                imuDriver.recenter()
                audioEngine.playWorldSwitch()
            },
            onParentHoldStart = ::startParentHold,
            onParentHoldEnd = ::endParentHold,
            onCycleConsoleMode = {
                val mode = session.cycleRemotePlayImmersiveMode()
                remotePlayPrefs.saveConfig(session.remotePlayConfig)
                renderer.remotePlayMode = mode
                syncHubData()
            },
            onCycleConsoleTarget = {
                val targets = listOf(
                    RemotePlayTargetApp.PXPLAY,
                    RemotePlayTargetApp.PS_REMOTE_PLAY,
                    RemotePlayTargetApp.ROG_COMPANION_RELAY,
                )
                val idx = targets.indexOf(session.remotePlayConfig.targetApp)
                val next = targets[(idx + 1) % targets.size]
                session.configureRemotePlay(session.remotePlayConfig.copy(targetApp = next))
                remotePlayPrefs.saveConfig(session.remotePlayConfig)
                syncHubData()
            },
            onSwitchConsoleToBridge = ::switchConsoleToPxplayOrBridge,
            onDismissConsoleBlackout = {
                remotePlayBlackoutDetected = false
                renderer.resetRemotePlayBlackoutDetector()
                syncHubData()
            },
            onStartConsoleVr = ::startConsoleVrSession,
            thumbnailLoader = thumbnailLoader,
        )
        root.addView(hubOverlay, matchParent())

        restOverlay = RestSanctuaryOverlay(this)
        root.addView(restOverlay, matchParent())

        parentDrawer = ParentDrawerView(
            context = this,
            onExitVr = {
                stopRemotePlayRuntime()
                persistCurrentMovieResume()
                if (moviePlayer.isPlaying()) moviePlayer.togglePlayPause()
                session.closeDiegeticMenu()
                session.exitVrMode()
                renderer.vrStereoMode = false
                syncDeckStateToRenderer()
                syncKeepScreenOn()
                syncOverlays()
            },
            onIpdDelta = { delta ->
                val ipd = session.setKidIpdMm(session.kidIpdMm + delta)
                renderer.kidIpdMm = ipd
                syncParentDrawer()
            },
            onParallaxDelta = { delta ->
                val p = session.setParallaxDeg(session.parallaxDeg + delta)
                renderer.cinemaParallaxDeg = p
                syncParentDrawer()
            },
            onSelectCap = { minVal ->
                session.setSessionCapMinutes(minVal)
                syncParentDrawer()
            },
            onToggleGazeRecenter = {
                val on = session.toggleGazeRecenter()
                renderer.gazeRecenterEnabled = on
                saveCinemaPreferences()
                syncParentDrawer()
            },
            onToggleRemotePlayWhitelist = {
                val next = !session.remotePlayParentWhitelisted
                session.setRemotePlayParentWhitelist(next)
                remotePlayPrefs.saveWhitelist(next)
                if (!next) stopRemotePlayRuntime()
                syncParentDrawer()
                syncHubData()
            },
            onOpenDiagnostics = ::openDiagnosticsSheet,
            onTriggerRest = {
                persistCurrentMovieResume()
                if (moviePlayer.isPlaying()) moviePlayer.togglePlayPause()
                session.triggerRestBreak()
                renderer.requestWorldSwitch(session.activeWorld)
                syncOverlays()
            },
            onCloseLock = {
                session.closeParentDrawerAndLock()
                syncOverlays()
            },
        )
        root.addView(parentDrawer, matchParent())

        val ringPx = (140f * resources.displayMetrics.density).toInt()
        shieldRing = TouchShieldRingView(this)
        root.addView(shieldRing, FrameLayout.LayoutParams(ringPx, ringPx, Gravity.CENTER))

        exitToastView = CaliberFloatingExitToastView(this)
        root.addView(exitToastView, matchParent())

        setContentView(root)
        CinemaLibraryManager.cleanupStalePartFiles(moviesDir())
        CinemaLibraryManager.cleanupStalePartFiles(experiencesDir())
        loadCinemaPreferences()
        loadRemotePlayPreferences()
        loadSavedCompanionConfig()
        refreshLocalLibraries()
        syncCinemaParamsToRenderer()
        syncOverlays()
        if (savedInstanceState == null && (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) == 0) {
            handleIncomingViewIntent(intent)
        }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (intent != null) {
            setIntent(intent)
            handleIncomingViewIntent(intent)
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // In-place Caliber v2.1 Light/Dark theme & layout sync with zero Activity.recreate().
        if (::hubOverlay.isInitialized) {
            syncHubData()
        }
    }

    override fun onResume() {
        super.onResume()
        isActivityResumed = true
        enableImmersiveSticky()
        updateDisplayRotation()
        registerNetworkSwitchCallback()
        displayManager?.registerDisplayListener(displayListener, handler)
        proximitySensor?.let { sensor ->
            sensorManager?.registerListener(proximityListener, sensor, SensorManager.SENSOR_DELAY_NORMAL)
        }
        refreshLocalLibraries()
        if (companionClient != null) {
            companionCatalogCoordinator.onForegroundResume(SystemClock.elapsedRealtime())
        }
        imuDriver.start()
        glView.onResume()
        if (remotePlayHost.isProjectionActive && session.remotePlayActive) {
            renderer.remotePlayActive = true
            renderer.remotePlayMode = session.remotePlayConfig.immersiveMode
            renderer.vrStereoMode = true
            scheduleRemotePlayBlackoutProbe()
            syncOverlays()
        }
        syncKeepScreenOn()
        handler.postDelayed(sessionTickRunnable, 1000L)
    }

    override fun onPause() {
        isActivityResumed = false
        headsetProximityNear = false
        unregisterNetworkSwitchCallback()
        sensorManager?.unregisterListener(proximityListener)
        syncKeepScreenOn(forceClear = true)
        displayManager?.unregisterDisplayListener(displayListener)
        handler.removeCallbacks(sessionTickRunnable)
        handler.removeCallbacks(subtitleTickRunnable)
        handler.removeCallbacks(holdTickRunnable)
        handler.removeCallbacks(clearAbortFlashRunnable)
        handler.removeCallbacks(pendingSingleTapRunnable)
        handler.removeCallbacks(hideExitToastRunnable)
        handler.removeCallbacks(clearColdCrashCounterRunnable)
        if (::exitToastView.isInitialized) {
            exitToastView.hideToast()
        }
        backNavEngine.resetExitArm()
        pendingLongPressKeys.clear()
        consumedLongPressKeys.clear()
        deckLaunchEpoch.incrementAndGet()
        clearPendingScrub()
        if (::moviePlayer.isInitialized) {
            persistCurrentMovieResume()
            if (moviePlayer.isPlaying()) {
                moviePlayer.togglePlayPause()
            }
        }
        session.setAutoWalkEnabled(false)
        syncDeckStateToRenderer()
        saveVoxelGrid()
        if (::renderer.isInitialized) {
            renderer.resetGazeRecenter()
        }
        handler.removeCallbacks(remotePlayBlackoutProbeRunnable)
        if (!pendingProjectionStart && !remotePlayHost.isProjectionActive) {
            stopRemotePlayRuntime()
        }
        glView.onPause()
        imuDriver.stop()
        super.onPause()
    }

    override fun onDestroy() {
        handler.removeCallbacks(clearColdCrashCounterRunnable)
        handler.removeCallbacks(hideExitToastRunnable)
        companionRefreshAction.dispose()
        localLibraryRefreshAction.dispose()
        unregisterPredictiveBackCallback()
        unregisterNetworkSwitchCallback()
        activeCompanionDialog?.dismiss()
        activeCompanionDialog = null
        activeDiagnosticsDialog?.dismiss()
        activeDiagnosticsDialog = null
        stopRemotePlayRuntime()
        statPool.shutdownNow()
        catalogPool.shutdownNow()
        ioPool.shutdownNow()
        diagPool.shutdownNow()
        if (::thumbnailLoader.isInitialized) {
            thumbnailLoader.shutdown()
        }
        if (::moviePlayer.isInitialized) {
            moviePlayer.release()
        }
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_PICK_MOVIE && resultCode == RESULT_OK) {
            val uri: Uri = data?.data ?: return
            val name = resolveDisplayName(uri)
            openPickedMovieUri(uri, name)
        } else if (requestCode == RemotePlayAndroidHost.REQ_MEDIA_PROJECTION) {
            if (resultCode == RESULT_OK && data != null && pendingProjectionStart) {
                pendingProjectionStart = false
                RemotePlayProjectionService.start(this) {
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        val tex = remotePlayOesTexture
                        if (tex == null) {
                            stopRemotePlayRuntime()
                            session.exitVrMode()
                            renderer.vrStereoMode = false
                            syncOverlays()
                            hubOverlay.showHint("VR surface not ready — try again.")
                            return@runOnUiThread
                        }
                        val started = remotePlayHost.startMediaProjectionCapture(
                            resultCode = resultCode,
                            data = data,
                            oesTexture = tex,
                        )
                        if (started) {
                            if (!session.remotePlayActive) {
                                session.startRemotePlaySession(session.remotePlayConfig.targetApp)
                            }
                            renderer.setRemotePlayInputSize(
                                RemotePlayAndroidHost.STREAM_WIDTH,
                                RemotePlayAndroidHost.STREAM_HEIGHT,
                            )
                            renderer.remotePlayActive = true
                            renderer.remotePlayMode = session.remotePlayConfig.immersiveMode
                            renderer.vrStereoMode = true
                            syncKeepScreenOn()
                            syncOverlays()
                            scheduleRemotePlayBlackoutProbe()
                            remotePlayHost.launchTargetApp(session.remotePlayConfig.targetApp)
                        } else {
                            stopRemotePlayRuntime()
                            session.exitVrMode()
                            renderer.vrStereoMode = false
                            syncOverlays()
                            hubOverlay.showHint("Could not start single-app screen projection.")
                        }
                    }
                }
            } else {
                pendingProjectionStart = false
                stopRemotePlayRuntime()
                session.exitVrMode()
                renderer.vrStereoMode = false
                syncOverlays()
                hubOverlay.showHint("Screen projection canceled — Console VR stopped.")
            }
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val dev = event.device
        if (dev != null && gamepadRouter.isGamepadSource(event.source)) {
            lastControllerVid = dev.vendorId
            lastControllerPid = dev.productId
            val action = when (event.action) {
                KeyEvent.ACTION_DOWN -> gamepadRouter.onKeyDown(
                    keyCode = event.keyCode,
                    vendorId = dev.vendorId,
                    productId = dev.productId,
                    repeatCount = event.repeatCount,
                    nowMs = System.currentTimeMillis(),
                )
                KeyEvent.ACTION_UP -> gamepadRouter.onKeyUp(
                    keyCode = event.keyCode,
                    vendorId = dev.vendorId,
                    productId = dev.productId,
                    nowMs = System.currentTimeMillis(),
                )
                else -> PlayStationGamepadRouter.GamepadAction.None
            }
            when (action) {
                PlayStationGamepadRouter.GamepadAction.ToggleVrDeck -> {
                    val open = session.toggleDiegeticMenu()
                    syncDeckStateToRenderer()
                    renderer.showToast(if (open) "CONTROL DECK" else "RESUMED")
                    return true
                }
                PlayStationGamepadRouter.GamepadAction.RecenterHeadset -> {
                    imuDriver.recenter()
                    renderer.triggerFeedbackCue(CardooInputRouter.FeedbackCueKind.RECENTER)
                    renderer.showToast("RECENTERED")
                    return true
                }
                PlayStationGamepadRouter.GamepadAction.None -> {
                    if (session.remotePlayActive) {
                        remotePlayStreamPlayer?.sendGamepadInput(
                            gamepadRouter.snapshot(System.currentTimeMillis()).toInputJson(),
                        )
                    }
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun dispatchGenericMotionEvent(ev: MotionEvent): Boolean {
        val dev = ev.device
        if (dev != null && gamepadRouter.isGamepadSource(ev.source) && ev.action == MotionEvent.ACTION_MOVE) {
            lastControllerVid = dev.vendorId
            lastControllerPid = dev.productId
            val snap = gamepadRouter.onMotionAxes(
                vendorId = dev.vendorId,
                productId = dev.productId,
                lx = ev.getAxisValue(MotionEvent.AXIS_X),
                ly = ev.getAxisValue(MotionEvent.AXIS_Y),
                rx = ev.getAxisValue(MotionEvent.AXIS_Z),
                ry = ev.getAxisValue(MotionEvent.AXIS_RZ),
                l2 = ev.getAxisValue(MotionEvent.AXIS_LTRIGGER),
                r2 = ev.getAxisValue(MotionEvent.AXIS_RTRIGGER),
                dpadX = ev.getAxisValue(MotionEvent.AXIS_HAT_X),
                dpadY = ev.getAxisValue(MotionEvent.AXIS_HAT_Y),
            )
            if (session.remotePlayActive) {
                remotePlayStreamPlayer?.sendGamepadInput(snap.toInputJson())
                return true
            }
        }
        return super.dispatchGenericMotionEvent(ev)
    }

    private fun openPickedMovieUri(
        uri: Uri,
        name: String,
        stereoOverride: org.automatest.chaosvr.media.CinemaStereoMode? = null,
    ): Boolean {
        clearPendingScrub()
        persistCurrentMovieResume()
        playbackEpoch.incrementAndGet()
        lastPlaybackTitle = name
        lastPlaybackRetry = { openPickedMovieUri(uri, name, stereoOverride) }
        session.selectPillar(ChaosPillar.CINEMA)
        session.setCinemaStereoMode(stereoOverride ?: CinemaLibraryManager.detectStereoMode(name))
        session.setActiveCinemaMediaKey(name)
        resetCinemaMediaExtras()
        syncCinemaParamsToRenderer()
        moviePlayer.looping = false
        moviePlayer.setRoomPreset(session.cinemaSurroundPreset)
        val started = moviePlayer.openAndPlay(
            uri = uri,
            title = name,
            startPositionMs = session.resumePositionFor(name),
        )
        if (!started) {
            handlePlaybackFailure(name, "OPEN_FAILED")
        } else {
            syncHubData()
        }
        return started
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (!session.isVrMode || session.parentDrawerOpen || session.restTimer.mode != RestMode.ACTIVE) {
            return super.onKeyDown(keyCode, event)
        }
        val repeat = event?.repeatCount ?: 0
        if (session.diegeticMenuOpen) {
            val cmd = cardooDebouncer.routeKeyDown(
                session.activePillar,
                keyCode,
                repeat,
                System.currentTimeMillis(),
                deckOpen = true,
            )
            return dispatchCardooKeyCommand(cmd, repeat) || super.onKeyDown(keyCode, event)
        }
        val hasLongPress = CardooInputRouter.routeKeyLongPress(session.activePillar, keyCode) !=
            CardooInputRouter.CardooCommand.None
        if (hasLongPress) {
            if (repeat == 0) {
                pendingLongPressKeys.add(keyCode)
                consumedLongPressKeys.remove(keyCode)
                event?.startTracking()
            }
            return true
        }
        val cmd = cardooDebouncer.routeKeyDown(
            session.activePillar,
            keyCode,
            repeat,
            System.currentTimeMillis(),
            deckOpen = false,
        )
        return dispatchCardooKeyCommand(cmd, repeat) || super.onKeyDown(keyCode, event)
    }

    override fun onKeyLongPress(keyCode: Int, event: KeyEvent?): Boolean {
        if (!session.isVrMode || session.parentDrawerOpen || session.diegeticMenuOpen || session.restTimer.mode != RestMode.ACTIVE) {
            return super.onKeyLongPress(keyCode, event)
        }
        val cmd = CardooInputRouter.routeKeyLongPress(session.activePillar, keyCode)
        if (cmd == CardooInputRouter.CardooCommand.None) {
            return super.onKeyLongPress(keyCode, event)
        }
        pendingLongPressKeys.remove(keyCode)
        consumedLongPressKeys.add(keyCode)
        return dispatchCardooKeyCommand(cmd, repeat = 0) || super.onKeyLongPress(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        if (consumedLongPressKeys.remove(keyCode)) {
            return true
        }
        if (pendingLongPressKeys.remove(keyCode)) {
            if (event?.isCanceled == true || !session.isVrMode || session.parentDrawerOpen || session.diegeticMenuOpen || session.restTimer.mode != RestMode.ACTIVE) {
                return true
            }
            val cmd = cardooDebouncer.routeKeyDown(
                session.activePillar,
                keyCode,
                repeatCount = 0,
                nowMs = System.currentTimeMillis(),
                deckOpen = false,
            )
            return dispatchCardooKeyCommand(cmd, repeat = 0) || super.onKeyUp(keyCode, event)
        }
        if (keyCode == KeyEvent.KEYCODE_BACK && event?.isCanceled != true) {
            handleBackTrigger(ChaosVrBackNavigationEngine.BackSource.HARDWARE_OR_BT_KEY_BACK)
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    @Deprecated("Deprecated in Android API 33+; OnBackInvokedCallback handles API 33+")
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        handleBackTrigger(ChaosVrBackNavigationEngine.BackSource.HARDWARE_OR_BT_KEY_BACK)
    }

    private fun dispatchCardooKeyCommand(
        cmd: CardooInputRouter.CardooCommand,
        repeat: Int,
    ): Boolean = when (cmd) {
            CardooInputRouter.CardooCommand.CycleHotbar -> {
                val all = BastionSlot.values()
                session.selectHotbarSlot(all[(session.activeSlot.ordinal + 1) % all.size])
                renderer.triggerFeedbackCue(CardooInputRouter.FeedbackCueKind.TOOL_CYCLE)
                audioEngine.playWorldSwitch()
                true
            }
            CardooInputRouter.CardooCommand.NextItem -> {
                cycleNextExperienceOrMovie()
                renderer.triggerFeedbackCue(CardooInputRouter.FeedbackCueKind.MODE_SWITCH)
                true
            }
            CardooInputRouter.CardooCommand.BuildOrWalkPulse -> {
                val hit = renderer.gazedVoxelHit
                if (hit != null && session.buildVoxel(hit)) {
                    saveVoxelGrid()
                    audioEngine.playBlockPlace()
                } else {
                    imuDriver.walkForwardPulse(0.75f)
                    renderer.triggerWalkVignettePulse()
                }
                true
            }
            CardooInputRouter.CardooCommand.CycleStereoMode -> {
                session.cycleCinemaStereoMode()
                syncCinemaParamsToRenderer()
                renderer.triggerFeedbackCue(CardooInputRouter.FeedbackCueKind.STEREO_CYCLE)
                audioEngine.playWorldSwitch()
                true
            }
            CardooInputRouter.CardooCommand.PrevItemOrSurround -> {
                val preset = session.cycleCinemaSurroundPreset()
                moviePlayer.setRoomPreset(preset)
                saveCinemaPreferences()
                renderer.triggerFeedbackCue(CardooInputRouter.FeedbackCueKind.STEREO_CYCLE)
                audioEngine.playWorldSwitch()
                true
            }
            CardooInputRouter.CardooCommand.ToggleDiegeticMenu -> {
                val open = session.toggleDiegeticMenu()
                syncDeckStateToRenderer()
                renderer.triggerFeedbackCue(CardooInputRouter.FeedbackCueKind.MODE_SWITCH)
                if (open) {
                    audioEngine.playWorldSwitch()
                    renderer.showToast("CONTROL DECK")
                } else {
                    audioEngine.playDeckDismiss()
                    renderer.showToast("RESUMED")
                }
                true
            }
            CardooInputRouter.CardooCommand.DeckNextPage -> {
                deckLaunchEpoch.incrementAndGet()
                val (p, lp) = session.stepDeckForward()
                syncDeckStateToRenderer()
                val msg = if (p == CardooInputRouter.DECK_PAGE_CONTROL) {
                    "PAGE 1: CONTROLS"
                } else {
                    "${session.deckLibraryTab.name} ${lp + 1}/${session.deckLibraryPageCount()}"
                }
                renderer.showToast(msg)
                audioEngine.playWorldSwitch()
                true
            }
            CardooInputRouter.CardooCommand.DeckPrevPage -> {
                deckLaunchEpoch.incrementAndGet()
                val (p, lp) = session.stepDeckBackward()
                syncDeckStateToRenderer()
                val msg = if (p == CardooInputRouter.DECK_PAGE_CONTROL) {
                    "PAGE 1: CONTROLS"
                } else {
                    "${session.deckLibraryTab.name} ${lp + 1}/${session.deckLibraryPageCount()}"
                }
                renderer.showToast(msg)
                audioEngine.playWorldSwitch()
                true
            }
            CardooInputRouter.CardooCommand.DeckSelectGazed -> {
                val target = renderer.gazedDeckTarget
                if (target != null) {
                    activateDeckTile(target.first, viaDwell = false, expectedTargetKey = target.second)
                } else {
                    session.closeDiegeticMenu()
                    syncDeckStateToRenderer()
                    audioEngine.playDeckDismiss()
                    renderer.showToast("RESUMED")
                }
                true
            }
            CardooInputRouter.CardooCommand.Recenter -> {
                imuDriver.recenter()
                renderer.triggerFeedbackCue(CardooInputRouter.FeedbackCueKind.RECENTER)
                audioEngine.playWorldSwitch()
                true
            }
            CardooInputRouter.CardooCommand.SeekForward -> {
                clearPendingScrub()
                if (moviePlayer.seekBy(CardooInputRouter.SEEK_STEP_MS)) {
                    persistCurrentMovieResume()
                }
                renderer.triggerFeedbackCue(CardooInputRouter.FeedbackCueKind.SEEK_FORWARD)
                audioEngine.playWorldSwitch()
                true
            }
            CardooInputRouter.CardooCommand.SeekBackward -> {
                clearPendingScrub()
                if (moviePlayer.seekBy(-CardooInputRouter.SEEK_STEP_MS)) {
                    persistCurrentMovieResume()
                }
                renderer.triggerFeedbackCue(CardooInputRouter.FeedbackCueKind.SEEK_BACKWARD)
                audioEngine.playWorldSwitch()
                true
            }
            CardooInputRouter.CardooCommand.TogglePlayPause -> {
                moviePlayer.togglePlayPause()
                persistCurrentMovieResume()
                renderer.triggerFeedbackCue(CardooInputRouter.FeedbackCueKind.PLAY_PAUSE)
                audioEngine.playWorldSwitch()
                true
            }
            CardooInputRouter.CardooCommand.None -> repeat > 0
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        val nowMs = System.currentTimeMillis()
        val w = window.decorView.width.coerceAtLeast(1).toFloat()
        val h = window.decorView.height.coerceAtLeast(1).toFloat()

        // Always allow 3-finger parent unlock chord anywhere outside the drawer.
        if (ev.actionMasked == MotionEvent.ACTION_POINTER_DOWN && ev.pointerCount >= 3 && !session.parentDrawerOpen) {
            session.touchShield.onPointerDown(0.5f, 0.5f, ev.pointerCount, nowMs)
            if (session.touchShield.state == ShieldState.UNLOCKED) {
                handler.removeCallbacks(pendingSingleTapRunnable)
                parentHoldActive = false
                audioEngine.playUnlockChime()
                openParentDrawer()
                return true
            }
        }

        // One UI immersive-sticky <= 28dp inward edge-swipe back fallback (#102).
        // Never intercept touches while mandatory ADR-007 RestSanctuary or ParentDrawer is visible.
        val edgeSwipeAllowed = session.restTimer.mode == RestMode.ACTIVE && !session.parentDrawerOpen
        if (edgeSwipeAllowed) {
            val density = resources.displayMetrics.density
            val onScrubberForEdge = ::hubOverlay.isInitialized &&
                hubOverlay.visibility == View.VISIBLE &&
                hubOverlay.isPointInsideTimelineScrubber(ev.rawX, ev.rawY)
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val gutterPx = ChaosVrBackNavigationEngine.MAX_EDGE_GUTTER_DP * density
                    val nearEdge = ev.x <= gutterPx || ev.x >= (w - gutterPx)
                    edgeSwipeTracking = nearEdge && !onScrubberForEdge && ev.pointerCount == 1
                    edgeSwipeStartX = ev.x
                    edgeSwipeStartY = ev.y
                    edgeSwipeTriggered = false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (edgeSwipeTracking && !edgeSwipeTriggered && ev.pointerCount == 1 &&
                        ChaosVrBackNavigationEngine.isQualifyingInwardEdgeSwipe(
                            edgeSwipeStartX,
                            edgeSwipeStartY,
                            ev.x,
                            ev.y,
                            w.toInt(),
                            density,
                        )
                    ) {
                        edgeSwipeTriggered = true
                        edgeSwipeTracking = false
                        val cancelEv = MotionEvent.obtain(ev).apply { action = MotionEvent.ACTION_CANCEL }
                        try {
                            super.dispatchTouchEvent(cancelEv)
                        } finally {
                            cancelEv.recycle()
                        }
                        handleBackTrigger(ChaosVrBackNavigationEngine.BackSource.EDGE_SWIPE_FALLBACK)
                        return true
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (edgeSwipeTracking && !edgeSwipeTriggered && ev.actionMasked == MotionEvent.ACTION_UP &&
                        ChaosVrBackNavigationEngine.isQualifyingInwardEdgeSwipe(
                            edgeSwipeStartX,
                            edgeSwipeStartY,
                            ev.x,
                            ev.y,
                            w.toInt(),
                            density,
                        )
                    ) {
                        edgeSwipeTracking = false
                        edgeSwipeTriggered = true
                        val cancelEv = MotionEvent.obtain(ev).apply { action = MotionEvent.ACTION_CANCEL }
                        try {
                            super.dispatchTouchEvent(cancelEv)
                        } finally {
                            cancelEv.recycle()
                        }
                        handleBackTrigger(ChaosVrBackNavigationEngine.BackSource.EDGE_SWIPE_FALLBACK)
                        return true
                    }
                    edgeSwipeTracking = false
                    edgeSwipeTriggered = false
                }
            }
        } else {
            edgeSwipeTracking = false
            edgeSwipeTriggered = false
        }

        // In zero-HUD VR mode, route center-zone taps/holds through CardoO Action Button + Touch-Shield.
        if (session.isVrMode && !session.parentDrawerOpen &&
            session.restTimer.mode == RestMode.ACTIVE
        ) {
            val nx = ev.x / w
            val ny = ev.y / h
            val inEdgeDeadzone = nx < 0.04f || nx > 0.96f || ny < 0.04f || ny > 0.96f
            if (inEdgeDeadzone) return true

            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    vrButtonDownMs = nowMs
                    vrWalkTriggered = false
                    parentHoldActive = true
                    session.touchShield.onPointerDown(nx, ny, 1, nowMs)
                    handler.postDelayed(holdTickRunnable, 60L)
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val heldMs = nowMs - vrButtonDownMs
                    parentHoldActive = false
                    handler.removeCallbacks(holdTickRunnable)
                    session.touchShield.onPointerUp(nowMs)
                    shieldRing.update(ShieldState.SHIELDED, 0f, 5)
                    if (session.touchShield.state == ShieldState.UNLOCKED) {
                        audioEngine.playUnlockChime()
                        openParentDrawer()
                        return true
                    }
                    if (CardooInputRouter.isHoldRecenter(heldMs) && ev.actionMasked == MotionEvent.ACTION_UP) {
                        session.closeDiegeticMenu()
                        syncDeckStateToRenderer()
                        imuDriver.recenter()
                        renderer.triggerFeedbackCue(CardooInputRouter.FeedbackCueKind.RECENTER)
                        audioEngine.playBeaconChime()
                        renderer.showToast("RECENTERED")
                        return true
                    }
                    if (CardooInputRouter.isMediumHoldDiegeticToggle(heldMs) && ev.actionMasked == MotionEvent.ACTION_UP) {
                        val open = session.toggleDiegeticMenu()
                        syncDeckStateToRenderer()
                        if (open) {
                            audioEngine.playWorldSwitch()
                            renderer.showToast("CONTROL DECK")
                        } else {
                            audioEngine.playDeckDismiss()
                            renderer.showToast("RESUMED")
                        }
                        return true
                    }
                    if (heldMs < 350L && ev.actionMasked == MotionEvent.ACTION_UP) {
                        if (nowMs - lastVrTapUpMs <= 280L) {
                            handler.removeCallbacks(pendingSingleTapRunnable)
                            lastVrTapUpMs = 0L
                            dispatchCardooDoubleTap()
                        } else {
                            lastVrTapUpMs = nowMs
                            handler.postDelayed(pendingSingleTapRunnable, 280L)
                        }
                    }
                    return true
                }
            }
            return true
        }

        // Magic Window orbit drag inside Hub
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastTouchX = ev.x
                lastTouchY = ev.y
                val onScrubber = ::hubOverlay.isInitialized && hubOverlay.isPointInsideTimelineScrubber(ev.rawX, ev.rawY)
                draggingOrbit = !session.parentDrawerOpen && !parentHoldActive && !onScrubber
            }
            MotionEvent.ACTION_MOVE -> {
                if (draggingOrbit && !parentHoldActive && ev.pointerCount == 1) {
                    imuDriver.applyTouchOrbit((ev.x - lastTouchX) / w, -(ev.y - lastTouchY) / h)
                    lastTouchX = ev.x
                    lastTouchY = ev.y
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> draggingOrbit = false
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun dispatchCardooSingleTap() {
        if (session.restTimer.mode != RestMode.ACTIVE) return
        if (session.diegeticMenuOpen) {
            val target = renderer.gazedDeckTarget
            if (target != null) {
                activateDeckTile(target.first, viaDwell = false, expectedTargetKey = target.second)
            } else {
                session.closeDiegeticMenu()
                syncDeckStateToRenderer()
                audioEngine.playDeckDismiss()
                renderer.showToast("RESUMED")
            }
            return
        }
        val spriteHit = (session.activePillar == ChaosPillar.LOOK) && renderer.tryTapGazeSprite()
        val action = session.onCardooSingleTap(renderer.gazedVoxelHit, spriteHit)
        syncDeckStateToRenderer()
        when {
            action == "DISSOLVE_SPRITE" || action == "MINE_VOXEL" -> {
                if (action == "MINE_VOXEL") saveVoxelGrid()
                audioEngine.playSpritePop()
            }
            action == "BUILD_VOXEL" || action == "PLACE_WALL" -> {
                if (action == "BUILD_VOXEL") saveVoxelGrid()
                audioEngine.playBlockPlace()
            }
            action == "LIGHT_BEACON" -> audioEngine.playBeaconChime()
            action == "TOGGLE_PLAY_PAUSE" -> {
                moviePlayer.togglePlayPause()
                persistCurrentMovieResume()
                renderer.triggerFeedbackCue(CardooInputRouter.FeedbackCueKind.PLAY_PAUSE)
                renderer.showToast(if (moviePlayer.isPlaying()) "PLAYING" else "PAUSED")
            }
            action == "NEXT_ITEM" -> cycleNextExperienceOrMovie()
            action == "EXIT_VR" -> {
                persistCurrentMovieResume()
                if (moviePlayer.isPlaying()) moviePlayer.togglePlayPause()
                renderer.vrStereoMode = false
                syncDeckStateToRenderer()
                syncKeepScreenOn()
                syncOverlays()
            }
            action.startsWith("SWITCH_PILLAR:") -> {
                renderer.requestWorldSwitch(session.activeWorld)
                syncCinemaParamsToRenderer()
                renderer.triggerFeedbackCue(CardooInputRouter.FeedbackCueKind.MODE_SWITCH)
                audioEngine.playWorldSwitch()
            }
            action == "CINEMA_FULL_3D" -> {
                syncCinemaParamsToRenderer()
                renderer.triggerFeedbackCue(CardooInputRouter.FeedbackCueKind.CINEMA_FULL_3D)
                audioEngine.playWorldSwitch()
            }
            action == "CINEMA_HALL" -> {
                syncCinemaParamsToRenderer()
                renderer.triggerFeedbackCue(CardooInputRouter.FeedbackCueKind.CINEMA_HALL)
                audioEngine.playWorldSwitch()
            }
            action.startsWith("CYCLE_STEREO:") -> {
                syncCinemaParamsToRenderer()
                renderer.triggerFeedbackCue(CardooInputRouter.FeedbackCueKind.STEREO_CYCLE)
                audioEngine.playWorldSwitch()
            }
        }
    }

    private fun activateDeckTile(tileId: Int, viaDwell: Boolean, expectedTargetKey: String) {
        if (session.restTimer.mode != RestMode.ACTIVE) return
        val deckSnap = session.snapshotDeckRenderState()
        if (CardooInputRouter.dwellTargetKey(tileId, deckSnap) != expectedTargetKey) return
        deckLaunchEpoch.incrementAndGet()
        fun playActionChime(fallback: () -> Unit) {
            if (viaDwell) audioEngine.playDwellLock() else fallback()
        }
        when (tileId) {
            CardooInputRouter.DECK_TILE_LOOK -> {
                stopActiveMediaPlayback()
                session.selectPillar(ChaosPillar.LOOK)
                session.closeDiegeticMenu()
                renderer.requestWorldSwitch(session.activeWorld)
                syncCinemaParamsToRenderer()
                syncDeckStateToRenderer()
                renderer.triggerFeedbackCue(CardooInputRouter.FeedbackCueKind.MODE_SWITCH)
                renderer.showToast("LOOK")
                playActionChime { audioEngine.playWorldSwitch() }
            }
            CardooInputRouter.DECK_TILE_EXPERIENCE -> {
                if (session.activePillar == ChaosPillar.CINEMA || session.activeExperienceId == ExperienceCatalog.PROCEDURAL_COASTER_ID) {
                    stopActiveMediaPlayback()
                }
                session.selectPillar(ChaosPillar.EXPERIENCE)
                session.closeDiegeticMenu()
                renderer.requestWorldSwitch(session.activeWorld)
                syncCinemaParamsToRenderer()
                syncDeckStateToRenderer()
                renderer.triggerFeedbackCue(CardooInputRouter.FeedbackCueKind.MODE_SWITCH)
                renderer.showToast("EXPERIENCE")
                playActionChime { audioEngine.playWorldSwitch() }
            }
            CardooInputRouter.DECK_TILE_CINEMA -> {
                if (session.activePillar == ChaosPillar.EXPERIENCE) {
                    stopActiveMediaPlayback()
                }
                session.selectPillar(ChaosPillar.CINEMA)
                session.closeDiegeticMenu()
                renderer.requestWorldSwitch(session.activeWorld)
                syncCinemaParamsToRenderer()
                syncDeckStateToRenderer()
                renderer.triggerFeedbackCue(CardooInputRouter.FeedbackCueKind.MODE_SWITCH)
                renderer.showToast("CINEMA")
                playActionChime { audioEngine.playWorldSwitch() }
            }
            CardooInputRouter.DECK_TILE_PAGE_LIBRARY -> {
                session.setDeckPage(CardooInputRouter.DECK_PAGE_LIBRARY)
                syncDeckStateToRenderer()
                renderer.showToast("PAGE 2: LIBRARY")
                playActionChime { audioEngine.playWorldSwitch() }
            }
            CardooInputRouter.DECK_TILE_BACK_PAGE1 -> {
                session.setDeckPage(CardooInputRouter.DECK_PAGE_CONTROL)
                syncDeckStateToRenderer()
                renderer.showToast("PAGE 1: CONTROLS")
                playActionChime { audioEngine.playWorldSwitch() }
            }
            CardooInputRouter.DECK_TILE_P2_TAB_WORLDS -> {
                session.selectDeckLibraryTab(CardooInputRouter.DeckLibraryTab.WORLDS)
                syncDeckStateToRenderer()
                renderer.showToast("WORLDS (${session.deckLibraryEntries().size})")
                playActionChime { audioEngine.playWorldSwitch() }
            }
            CardooInputRouter.DECK_TILE_P2_TAB_RIDES -> {
                session.selectDeckLibraryTab(CardooInputRouter.DeckLibraryTab.RIDES)
                syncDeckStateToRenderer()
                renderer.showToast("RIDES (${session.deckLibraryEntries().size})")
                playActionChime { audioEngine.playWorldSwitch() }
            }
            CardooInputRouter.DECK_TILE_P2_TAB_MOVIES -> {
                session.selectDeckLibraryTab(CardooInputRouter.DeckLibraryTab.MOVIES)
                syncDeckStateToRenderer()
                renderer.showToast("MOVIES (${session.deckLibraryEntries().size})")
                playActionChime { audioEngine.playWorldSwitch() }
            }
            CardooInputRouter.DECK_TILE_P2_PREV -> {
                val count = session.deckLibraryPageCount()
                val p = session.prevDeckLibraryPage()
                syncDeckStateToRenderer()
                renderer.showToast(if (count <= 1) "PAGE 1/1" else "${session.deckLibraryTab.name} ${p + 1}/$count")
                playActionChime { audioEngine.playWorldSwitch() }
            }
            CardooInputRouter.DECK_TILE_P2_NEXT -> {
                val count = session.deckLibraryPageCount()
                val p = session.nextDeckLibraryPage()
                syncDeckStateToRenderer()
                renderer.showToast(if (count <= 1) "PAGE 1/1" else "${session.deckLibraryTab.name} ${p + 1}/$count")
                playActionChime { audioEngine.playWorldSwitch() }
            }
            in CardooInputRouter.DECK_TILE_P2_ITEM_BASE until (CardooInputRouter.DECK_TILE_P2_ITEM_BASE + CardooInputRouter.DECK_LIBRARY_ITEMS_PER_PAGE) -> {
                val entry = deckSnap.libraryPageItems.getOrNull(tileId - CardooInputRouter.DECK_TILE_P2_ITEM_BASE)
                if (entry != null) {
                    launchDeckLibraryEntry(entry, viaDwell)
                }
            }
            CardooInputRouter.DECK_TILE_SEEK_BACK -> {
                clearPendingScrub()
                if (moviePlayer.seekBy(-CardooInputRouter.SEEK_STEP_MS)) {
                    persistCurrentMovieResume()
                }
                renderer.triggerFeedbackCue(CardooInputRouter.FeedbackCueKind.SEEK_BACKWARD)
                renderer.showToast("◀ -15s")
                playActionChime { audioEngine.playBlockPlace() }
            }
            CardooInputRouter.DECK_TILE_PLAY_PAUSE -> {
                session.setAutoWalkEnabled(false)
                moviePlayer.togglePlayPause()
                persistCurrentMovieResume()
                syncDeckStateToRenderer()
                renderer.triggerFeedbackCue(CardooInputRouter.FeedbackCueKind.PLAY_PAUSE)
                renderer.showToast(if (moviePlayer.isPlaying()) "PLAYING" else "PAUSED")
                playActionChime { audioEngine.playBlockPlace() }
            }
            CardooInputRouter.DECK_TILE_SEEK_FWD -> {
                clearPendingScrub()
                if (moviePlayer.seekBy(CardooInputRouter.SEEK_STEP_MS)) {
                    persistCurrentMovieResume()
                }
                renderer.triggerFeedbackCue(CardooInputRouter.FeedbackCueKind.SEEK_FORWARD)
                renderer.showToast("+15s ▶")
                playActionChime { audioEngine.playBlockPlace() }
            }
            CardooInputRouter.DECK_TILE_TOGGLE_IMMERSIVE -> {
                val full = session.toggleCinemaImmersiveFullscreen()
                syncCinemaParamsToRenderer()
                syncDeckStateToRenderer()
                renderer.triggerFeedbackCue(
                    if (full) CardooInputRouter.FeedbackCueKind.CINEMA_FULL_3D
                    else CardooInputRouter.FeedbackCueKind.CINEMA_HALL,
                )
                renderer.showToast(if (full) "FULL 3D" else "HALL VIEW")
                playActionChime { audioEngine.playWorldSwitch() }
            }
            CardooInputRouter.DECK_TILE_AUTO_WALK -> {
                val on = session.toggleAutoWalk()
                syncDeckStateToRenderer()
                val msg = when {
                    on -> "AUTO-WALK: ON"
                    session.activePillar == ChaosPillar.LOOK && session.cinemaPlaying -> "AUTO-WALK: PAUSE VIDEO"
                    !session.isAutoWalkAllowed() && session.activePillar == ChaosPillar.LOOK && !session.cinemaPlaying -> "AUTO-WALK: UNAVAILABLE"
                    !session.isAutoWalkAllowed() -> "AUTO-WALK: LOOK ONLY"
                    else -> "AUTO-WALK: OFF"
                }
                renderer.showToast(msg)
                playActionChime {
                    if (on) audioEngine.playBlockPlace() else audioEngine.playDeckDismiss()
                }
            }
            CardooInputRouter.DECK_TILE_STEREO_MODE -> {
                val mode = session.cycleCinemaStereoMode()
                syncCinemaParamsToRenderer()
                syncDeckStateToRenderer()
                renderer.triggerFeedbackCue(CardooInputRouter.FeedbackCueKind.STEREO_CYCLE)
                renderer.showToast("3D: ${mode.label}")
                playActionChime { audioEngine.playWorldSwitch() }
            }
            CardooInputRouter.DECK_TILE_RECLINE -> {
                val on = session.toggleCinemaReclineMode()
                imuDriver.setReclineMode(on && session.activePillar == ChaosPillar.CINEMA)
                saveCinemaPreferences()
                syncDeckStateToRenderer()
                renderer.showToast(if (on) "RECLINE: ON" else "RECLINE: OFF")
                playActionChime { audioEngine.playWorldSwitch() }
            }
            CardooInputRouter.DECK_TILE_RECENTER -> {
                imuDriver.recenter()
                session.closeDiegeticMenu()
                syncDeckStateToRenderer()
                renderer.triggerFeedbackCue(CardooInputRouter.FeedbackCueKind.RECENTER)
                renderer.showToast("RECENTERED")
                playActionChime { audioEngine.playBeaconChime() }
            }
            CardooInputRouter.DECK_TILE_RESUME, CardooInputRouter.DECK_TILE_P2_RESUME -> {
                session.closeDiegeticMenu()
                syncDeckStateToRenderer()
                renderer.triggerFeedbackCue(CardooInputRouter.FeedbackCueKind.RESUME)
                renderer.showToast("RESUMED")
                audioEngine.playDeckDismiss()
            }
            CardooInputRouter.DECK_TILE_EXIT_VR -> {
                session.closeDiegeticMenu()
                session.setAutoWalkEnabled(false)
                persistCurrentMovieResume()
                if (moviePlayer.isPlaying()) moviePlayer.togglePlayPause()
                session.exitVrMode()
                renderer.vrStereoMode = false
                syncDeckStateToRenderer()
                syncKeepScreenOn()
                syncOverlays()
                audioEngine.playDeckDismiss()
            }
        }
    }

    private fun stopActiveMediaPlayback() {
        persistCurrentMovieResume()
        clearPendingScrub()
        handler.removeCallbacks(subtitleTickRunnable)
        session.setActiveCinemaMediaKey(null)
        resetCinemaMediaExtras()
        playbackEpoch.incrementAndGet()
        if (::moviePlayer.isInitialized) {
            moviePlayer.looping = false
            moviePlayer.release()
        }
        session.updateCinemaPlayback(false, null, 0)
        renderer.cinemaPlayingVideo = false
        syncKeepScreenOn()
    }

    private fun playCustomLocalExperience(expId: String, title: String, localExtra: LocalMovieItem): Boolean {
        clearPendingScrub()
        persistCurrentMovieResume()
        session.setActiveCinemaMediaKey(null)
        playbackEpoch.incrementAndGet()
        lastPlaybackTitle = title
        lastPlaybackRetry = {
            session.selectCustomExperience(expId, localExtra.detectedStereoMode)
            enterVrModeForActivePillar(localFileOverride = localExtra.videoFile)
        }
        session.setCinemaStereoMode(localExtra.detectedStereoMode)
        resetCinemaMediaExtras(localItem = localExtra)
        syncCinemaParamsToRenderer()
        moviePlayer.looping = true
        moviePlayer.setRoomPreset(session.cinemaSurroundPreset)
        val started = moviePlayer.openAndPlay(file = localExtra.videoFile, title = title)
        if (!started) {
            handlePlaybackFailure(title, "OPEN_FAILED")
        }
        return started
    }

    private fun checkLocalReadyAsync(
        file: File,
        expectedSizeBytes: Long,
        onResult: (Boolean) -> Unit,
    ) {
        val launchEpoch = deckLaunchEpoch.incrementAndGet()
        if (statPool.isShutdown) return
        try {
            statPool.execute {
                val ready = DownloadProgressFormatter.isExistingFileReady(file.isFile, file.length(), expectedSizeBytes)
                runOnUiThread {
                    if (!isFinishing && !isDestroyed &&
                        session.isVrMode && !session.parentDrawerOpen &&
                        session.diegeticMenuOpen &&
                        session.restTimer.mode == RestMode.ACTIVE &&
                        deckLaunchEpoch.get() == launchEpoch
                    ) {
                        onResult(ready)
                    }
                }
            }
        } catch (_: RejectedExecutionException) {
            // Activity shutting down: ignore pending deck file stat.
        }
    }

    private fun launchDeckLibraryEntry(entry: CardooInputRouter.DeckLibraryEntry, viaDwell: Boolean) {
        fun playChime(fallback: () -> Unit) {
            if (viaDwell) audioEngine.playDwellLock() else fallback()
        }
        when (entry.kind) {
            CardooInputRouter.DeckLibraryItemKind.WORLD -> {
                if (entry.id == ChaosVrSessionController.CINEMA_WORLD_SLUG) {
                    if (session.activePillar == ChaosPillar.EXPERIENCE) {
                        stopActiveMediaPlayback()
                    }
                    session.selectPillar(ChaosPillar.CINEMA)
                } else {
                    stopActiveMediaPlayback()
                    session.selectPillar(ChaosPillar.LOOK)
                    session.selectWorld(entry.id)
                }
                session.closeDiegeticMenu()
                renderer.requestWorldSwitch(session.activeWorld)
                syncCinemaParamsToRenderer()
                renderer.triggerFeedbackCue(CardooInputRouter.FeedbackCueKind.MODE_SWITCH)
                renderer.showToast(entry.title)
                playChime { audioEngine.playWorldSwitch() }
            }
            CardooInputRouter.DeckLibraryItemKind.EXPERIENCE_CURATED -> {
                val exp = ExperienceCatalog.byId(entry.id)
                if (exp.isBuiltInProcedural) {
                    stopActiveMediaPlayback()
                    session.selectExperience(exp.id)
                    session.closeDiegeticMenu()
                    renderer.requestWorldSwitch(session.activeWorld)
                    syncCinemaParamsToRenderer()
                    renderer.showToast(exp.title)
                    playChime { audioEngine.playBeaconChime() }
                    return
                }
                if (entry.status == CardooInputRouter.DeckLibraryStatus.SYNC_PC) {
                    renderer.showToast("SYNC PC: ${exp.title}")
                    audioEngine.playDeckDismiss()
                    return
                }
                fun launchCuratedRemote() {
                    val remote = ExperienceCatalog.matchCompanionItem(exp, session.companionCatalog.experiences)
                    if (remote == null || companionClient == null) {
                        renderer.showToast(if (remote != null) "COMPANION OFFLINE" else "SYNC PC: ${exp.title}")
                        audioEngine.playDeckDismiss()
                        return
                    }
                    if (session.activePillar == ChaosPillar.EXPERIENCE && session.activeExperienceId == exp.id && moviePlayer.isPlaying()) {
                        session.closeDiegeticMenu()
                        syncDeckStateToRenderer()
                        renderer.showToast("PLAYING: ${exp.title}")
                        playChime { audioEngine.playWorldSwitch() }
                    } else {
                        session.selectExperience(exp.id)
                        session.closeDiegeticMenu()
                        renderer.requestWorldSwitch(session.activeWorld)
                        syncCinemaParamsToRenderer()
                        if (playCompanionStream(remote)) {
                            renderer.showToast(exp.title)
                            playChime { audioEngine.playWorldSwitch() }
                        } else {
                            audioEngine.playDeckDismiss()
                        }
                    }
                }
                val local = entry.mediaFilename?.let { fn ->
                    cachedLocalExperiences.firstOrNull { it.videoFile.name.equals(fn, ignoreCase = true) }
                } ?: ExperienceCatalog.matchLocalFileVerified(exp, cachedLocalExperiences, expectedSizeBytes = entry.expectedSizeBytes)
                if (local != null) {
                    checkLocalReadyAsync(local.videoFile, entry.expectedSizeBytes) { ready ->
                        if (ready) {
                            if (session.activePillar == ChaosPillar.EXPERIENCE && session.activeExperienceId == exp.id && moviePlayer.isPlaying()) {
                                session.closeDiegeticMenu()
                                syncDeckStateToRenderer()
                                renderer.showToast("PLAYING: ${exp.title}")
                                playChime { audioEngine.playWorldSwitch() }
                            } else {
                                session.selectExperience(exp.id)
                                session.closeDiegeticMenu()
                                renderer.requestWorldSwitch(session.activeWorld)
                                syncCinemaParamsToRenderer()
                                if (playExperienceMediaIfAvailable(exp, localFileOverride = local.videoFile)) {
                                    renderer.showToast(exp.title)
                                    playChime { audioEngine.playWorldSwitch() }
                                } else {
                                    audioEngine.playDeckDismiss()
                                }
                            }
                        } else {
                            launchCuratedRemote()
                        }
                    }
                } else {
                    launchCuratedRemote()
                }
            }
            CardooInputRouter.DeckLibraryItemKind.EXPERIENCE_EXTRA -> {
                fun launchExtraRemote() {
                    val remoteExtra = session.companionCatalog.experiences.firstOrNull {
                        it.id == entry.id || (entry.mediaFilename != null && it.filename.equals(entry.mediaFilename, ignoreCase = true))
                    }
                    if (remoteExtra == null || companionClient == null) {
                        renderer.showToast(if (remoteExtra != null) "COMPANION OFFLINE" else "SYNC PC: ${entry.title}")
                        audioEngine.playDeckDismiss()
                        return
                    }
                    if (session.activePillar == ChaosPillar.EXPERIENCE && session.activeExperienceId == remoteExtra.id && moviePlayer.isPlaying()) {
                        session.closeDiegeticMenu()
                        syncDeckStateToRenderer()
                        renderer.showToast("PLAYING: ${remoteExtra.title}")
                        playChime { audioEngine.playWorldSwitch() }
                    } else {
                        session.selectCustomExperience(remoteExtra.id, remoteExtra.stereoMode)
                        session.closeDiegeticMenu()
                        renderer.requestWorldSwitch(session.activeWorld)
                        syncCinemaParamsToRenderer()
                        if (playCompanionStream(remoteExtra)) {
                            renderer.showToast(remoteExtra.title)
                            playChime { audioEngine.playWorldSwitch() }
                        } else {
                            audioEngine.playDeckDismiss()
                        }
                    }
                }
                val localExtra = entry.mediaFilename?.let { fn ->
                    cachedLocalExperiences.firstOrNull { it.videoFile.name.equals(fn, ignoreCase = true) }
                }
                if (localExtra != null) {
                    checkLocalReadyAsync(localExtra.videoFile, entry.expectedSizeBytes) { ready ->
                        if (ready) {
                            if (session.activePillar == ChaosPillar.EXPERIENCE && session.activeExperienceId == entry.id && moviePlayer.isPlaying()) {
                                session.closeDiegeticMenu()
                                syncDeckStateToRenderer()
                                renderer.showToast("PLAYING: ${entry.title}")
                                playChime { audioEngine.playWorldSwitch() }
                            } else {
                                session.selectCustomExperience(entry.id, localExtra.detectedStereoMode)
                                session.closeDiegeticMenu()
                                renderer.requestWorldSwitch(session.activeWorld)
                                if (playCustomLocalExperience(entry.id, entry.title, localExtra)) {
                                    renderer.showToast(entry.title)
                                    playChime { audioEngine.playWorldSwitch() }
                                } else {
                                    audioEngine.playDeckDismiss()
                                }
                            }
                        } else {
                            launchExtraRemote()
                        }
                    }
                } else {
                    launchExtraRemote()
                }
            }
            CardooInputRouter.DeckLibraryItemKind.MOVIE_LOCAL,
            CardooInputRouter.DeckLibraryItemKind.MOVIE_REMOTE -> {
                fun launchMovieRemote() {
                    val remoteMovie = session.companionCatalog.movies.firstOrNull {
                        it.id == entry.id || (entry.mediaFilename != null && it.filename.equals(entry.mediaFilename, ignoreCase = true))
                    }
                    if (remoteMovie == null || companionClient == null) {
                        renderer.showToast(if (remoteMovie != null) "COMPANION OFFLINE" else "SYNC PC: ${entry.title}")
                        audioEngine.playDeckDismiss()
                        return
                    }
                    if (session.activePillar == ChaosPillar.CINEMA &&
                        session.cinemaActiveMediaKey.equals(remoteMovie.filename, ignoreCase = true) &&
                        moviePlayer.isPlaying()
                    ) {
                        session.closeDiegeticMenu()
                        syncDeckStateToRenderer()
                        renderer.showToast("PLAYING: ${remoteMovie.title}")
                        playChime { audioEngine.playBeaconChime() }
                    } else {
                        session.selectPillar(ChaosPillar.CINEMA)
                        session.closeDiegeticMenu()
                        renderer.requestWorldSwitch(session.activeWorld)
                        syncCinemaParamsToRenderer()
                        if (playCompanionStream(remoteMovie)) {
                            renderer.showToast(remoteMovie.title)
                            playChime { audioEngine.playBeaconChime() }
                        } else {
                            audioEngine.playDeckDismiss()
                        }
                    }
                }
                val localMovie = entry.mediaFilename?.let { fn ->
                    cachedLocalMovies.firstOrNull { it.videoFile.name.equals(fn, ignoreCase = true) }
                }
                if (localMovie != null) {
                    checkLocalReadyAsync(localMovie.videoFile, entry.expectedSizeBytes) { ready ->
                        if (ready) {
                            if (session.activePillar == ChaosPillar.CINEMA &&
                                session.cinemaActiveMediaKey.equals(localMovie.videoFile.name, ignoreCase = true) &&
                                moviePlayer.isPlaying()
                            ) {
                                session.closeDiegeticMenu()
                                syncDeckStateToRenderer()
                                renderer.showToast("PLAYING: ${localMovie.title}")
                                playChime { audioEngine.playBeaconChime() }
                            } else {
                                session.selectPillar(ChaosPillar.CINEMA)
                                session.closeDiegeticMenu()
                                renderer.requestWorldSwitch(session.activeWorld)
                                syncDeckStateToRenderer()
                                if (playLocalMovie(localMovie)) {
                                    renderer.showToast(localMovie.title)
                                    playChime { audioEngine.playBeaconChime() }
                                } else {
                                    audioEngine.playDeckDismiss()
                                }
                            }
                        } else {
                            launchMovieRemote()
                        }
                    }
                } else {
                    launchMovieRemote()
                }
            }
        }
    }

    private fun dispatchCardooDoubleTap() {
        if (session.diegeticMenuOpen || session.restTimer.mode != RestMode.ACTIVE) return
        val action = session.onCardooDoubleTap(renderer.gazedVoxelHit)
        when {
            action == "BUILD_VOXEL" -> {
                saveVoxelGrid()
                audioEngine.playBlockPlace()
            }
            action == "CINEMA_FULL_3D" -> {
                syncCinemaParamsToRenderer()
                renderer.triggerFeedbackCue(CardooInputRouter.FeedbackCueKind.CINEMA_FULL_3D)
                audioEngine.playWorldSwitch()
            }
            action == "CINEMA_HALL" -> {
                syncCinemaParamsToRenderer()
                renderer.triggerFeedbackCue(CardooInputRouter.FeedbackCueKind.CINEMA_HALL)
                audioEngine.playWorldSwitch()
            }
            action.startsWith("CYCLE_STEREO:") -> {
                syncCinemaParamsToRenderer()
                renderer.triggerFeedbackCue(CardooInputRouter.FeedbackCueKind.STEREO_CYCLE)
                audioEngine.playWorldSwitch()
            }
            action.startsWith("CYCLE_TOOL:") -> {
                renderer.triggerFeedbackCue(CardooInputRouter.FeedbackCueKind.TOOL_CYCLE)
                audioEngine.playWorldSwitch()
            }
            else -> audioEngine.playWorldSwitch()
        }
    }

    private fun cycleNextExperienceOrMovie() {
        if (session.activePillar == ChaosPillar.EXPERIENCE) {
            val idx = ExperienceCatalog.ALL_EXPERIENCES.indexOfFirst { it.id == session.activeExperienceId }
            val next = ExperienceCatalog.ALL_EXPERIENCES[(idx + 1) % ExperienceCatalog.ALL_EXPERIENCES.size]
            session.selectExperience(next.id)
            renderer.requestWorldSwitch(session.activeWorld)
            syncCinemaParamsToRenderer()
            playExperienceMediaIfAvailable(next)
        } else if (cachedLocalMovies.isNotEmpty()) {
            val idx = cachedLocalMovies.indexOfFirst { it.title == session.cinemaNowPlaying }
            val next = cachedLocalMovies[(idx + 1) % cachedLocalMovies.size]
            playLocalMovie(next)
        }
        audioEngine.playWorldSwitch()
    }

    private fun enterVrModeForActivePillar(streamOverride: CompanionMediaItem? = null, localFileOverride: File? = null) {
        if (streamOverride == null && localFileOverride == null && session.activePillar == ChaosPillar.CONSOLE) {
            startConsoleVrSession()
            return
        }
        session.enterVrMode()
        session.closeDiegeticMenu()
        renderer.vrStereoMode = true
        renderer.requestWorldSwitch(session.activeWorld)
        syncCinemaParamsToRenderer()
        syncDeckStateToRenderer()
        imuDriver.setReclineMode(session.cinemaReclineMode && session.activePillar == ChaosPillar.CINEMA)
        imuDriver.recenter()
        syncKeepScreenOn()
        syncOverlays()

        if (streamOverride != null) {
            playCompanionStream(streamOverride)
        } else if (session.activePillar == ChaosPillar.EXPERIENCE) {
            val isCurated = ExperienceCatalog.ALL_EXPERIENCES.any { it.id == session.activeExperienceId }
            if (isCurated) {
                playExperienceMediaIfAvailable(ExperienceCatalog.byId(session.activeExperienceId), localFileOverride)
            } else {
                val extra = session.companionCatalog.experiences.firstOrNull { it.id == session.activeExperienceId }
                if (extra != null) {
                    val localExtra = if (localFileOverride != null) {
                        cachedLocalExperiences.firstOrNull { it.videoFile.name.equals(localFileOverride.name, ignoreCase = true) }
                    } else {
                        cachedLocalExperiences.firstOrNull { it.videoFile.name.equals(extra.filename, ignoreCase = true) }
                    }
                    if (localExtra != null) {
                        playCustomLocalExperience(extra.id, extra.title, localExtra)
                    } else {
                        playCompanionStream(extra)
                    }
                } else {
                    val localTargetName = localFileOverride?.name
                        ?: session.activeExperienceId.takeIf { it.startsWith("local:") }?.removePrefix("local:")
                    val localOnly = localTargetName?.let { name ->
                        cachedLocalExperiences.firstOrNull { it.videoFile.name.equals(name, ignoreCase = true) }
                    }
                    if (localOnly != null) {
                        playCustomLocalExperience(session.activeExperienceId, localOnly.title, localOnly)
                    } else {
                        session.selectExperience(ExperienceCatalog.PROCEDURAL_COASTER_ID)
                        renderer.requestWorldSwitch(session.activeWorld)
                        playExperienceMediaIfAvailable(ExperienceCatalog.byId(ExperienceCatalog.PROCEDURAL_COASTER_ID))
                    }
                }
            }
        }
    }

    private fun playExperienceMediaIfAvailable(item: VrExperienceItem, localFileOverride: File? = null): Boolean {
        if (item.isBuiltInProcedural) {
            stopActiveMediaPlayback()
            return true
        }
        clearPendingScrub()
        persistCurrentMovieResume()
        session.setActiveCinemaMediaKey(null)
        val local = if (localFileOverride != null) {
            cachedLocalExperiences.firstOrNull { it.videoFile.name.equals(localFileOverride.name, ignoreCase = true) }
        } else {
            ExperienceCatalog.matchLocalFile(item, cachedLocalExperiences)
        }
        if (local != null) {
            playbackEpoch.incrementAndGet()
            lastPlaybackTitle = item.title
            lastPlaybackRetry = {
                session.selectExperience(item.id)
                enterVrModeForActivePillar(localFileOverride = local.videoFile)
            }
            session.setCinemaStereoMode(local.detectedStereoMode)
            resetCinemaMediaExtras(localItem = local)
            syncCinemaParamsToRenderer()
            moviePlayer.looping = true
            moviePlayer.setRoomPreset(session.cinemaSurroundPreset)
            val started = moviePlayer.openAndPlay(file = local.videoFile, title = item.title)
            if (!started) {
                handlePlaybackFailure(item.title, "OPEN_FAILED")
            }
            return started
        }
        val remote = ExperienceCatalog.matchCompanionItem(item, session.companionCatalog.experiences)
        if (remote != null) {
            return playCompanionStream(remote)
        }
        playbackEpoch.incrementAndGet()
        lastPlaybackTitle = item.title
        lastPlaybackRetry = null
        handlePlaybackFailure(item.title, "MEDIA_MISSING")
        return false
    }

    private fun playCompanionStream(item: CompanionMediaItem): Boolean {
        val client = companionClient
        if (client == null) {
            playbackEpoch.incrementAndGet()
            lastPlaybackTitle = item.title
            lastPlaybackRetry = null
            handlePlaybackFailure(item.title, "COMPANION_OFFLINE")
            return false
        }
        persistCurrentMovieResume()
        clearPendingScrub()
        playbackEpoch.incrementAndGet()
        val targetPillar = session.activePillar
        val isMovie = targetPillar == ChaosPillar.CINEMA
        lastPlaybackTitle = item.title
        lastPlaybackRetry = {
            session.selectPillar(targetPillar)
            enterVrModeForActivePillar(streamOverride = item)
        }
        session.setCinemaStereoMode(item.stereoMode)
        session.setActiveCinemaMediaKey(if (isMovie) item.filename else null)
        val hdrPolicy = MediaPlaybackPolicy.resolveHdrPolicy(Build.VERSION.SDK_INT, item.hdrFormat)
        val startMode = MediaPlaybackPolicy.initialStreamMode(item.recommendedMode, hdrPolicy)
        resetCinemaMediaExtras(
            remoteItem = item,
            metadataRotationDeg = if (startMode == PlaybackStreamMode.TRANSCODE) 0 else item.rotationDeg,
            audioLabel = item.audioTracks.firstOrNull()?.displayLabel() ?: "AUTO",
        )
        syncCinemaParamsToRenderer()
        moviePlayer.looping = !isMovie
        moviePlayer.setRoomPreset(session.cinemaSurroundPreset)
        val started = moviePlayer.openAndPlayCompanion(
            client = client,
            item = item,
            startPositionMs = if (isMovie) session.resumePositionFor(item.filename) else 0L,
        )
        if (!started) {
            handlePlaybackFailure(item.title, "STREAM_FAILED")
        }
        return started
    }

    private fun cycleSubtitleTrack() {
        val remote = activeRemoteSubtitleItem
        val local = activeLocalSubtitleMovie
        val client = companionClient
        if (remote != null && client != null && remote.subtitleTracks.isNotEmpty()) {
            val nextIdx = activeSubtitleCycleIdx + 1
            if (nextIdx >= remote.subtitleTracks.size) {
                subtitleReqToken.incrementAndGet()
                activeSubtitleCycleIdx = -1
                moviePlayer.setSubtitleTrack(null)
                renderer.setActiveSubtitleText("")
                session.setCinemaTrackLabels(subtitleLabel = "OFF")
                renderer.showToast("SUBS: OFF")
                syncHubData()
                return
            }
            val sub = remote.subtitleTracks[nextIdx]
            activeSubtitleCycleIdx = nextIdx
            if (sub.fetchPath.isBlank()) {
                subtitleReqToken.incrementAndGet()
                moviePlayer.setSubtitleTrack(null)
                renderer.setActiveSubtitleText("")
                session.setCinemaTrackLabels(subtitleLabel = "OFF")
                syncHubData()
                return
            }
            val loadEpoch = playbackEpoch.get()
            val reqToken = subtitleReqToken.incrementAndGet()
            session.setCinemaTrackLabels(subtitleLabel = sub.displayLabel())
            renderer.showToast("SUBS: ${sub.displayLabel()}")
            syncHubData()
            Thread {
                val parsed = try {
                    val vtt = client.fetchSubtitleWebVtt(sub.fetchPath)
                    SubtitleTrackEngine.parse(vtt, SubtitleFormat.VTT, distanceM = 2.6f)
                } catch (_: Throwable) {
                    null
                }
                runOnUiThread {
                    if (isFinishing || isDestroyed ||
                        playbackEpoch.get() != loadEpoch ||
                        subtitleReqToken.get() != reqToken
                    ) {
                        return@runOnUiThread
                    }
                    if (parsed != null) {
                        moviePlayer.setSubtitleTrack(parsed)
                    } else {
                        activeSubtitleCycleIdx = -1
                        moviePlayer.setSubtitleTrack(null)
                        renderer.setActiveSubtitleText("")
                        session.setCinemaTrackLabels(subtitleLabel = "OFF")
                        syncHubData()
                    }
                }
            }.apply { isDaemon = true; start() }
            return
        }
        if (local != null && local.subtitleSidecars.isNotEmpty()) {
            val nextIdx = activeSubtitleCycleIdx + 1
            if (nextIdx >= local.subtitleSidecars.size) {
                subtitleReqToken.incrementAndGet()
                activeSubtitleCycleIdx = -1
                moviePlayer.setSubtitleTrack(null)
                renderer.setActiveSubtitleText("")
                session.setCinemaTrackLabels(subtitleLabel = "OFF")
                renderer.showToast("SUBS: OFF")
                syncHubData()
                return
            }
            val file = local.subtitleSidecars[nextIdx]
            activeSubtitleCycleIdx = nextIdx
            val loadEpoch = playbackEpoch.get()
            val reqToken = subtitleReqToken.incrementAndGet()
            val suffix = file.nameWithoutExtension.substringAfterLast('.', "")
            val label = if (suffix.length in 2..3 && suffix.all { it in 'a'..'z' || it in 'A'..'Z' }) {
                suffix.uppercase()
            } else {
                "SUB ${nextIdx + 1}"
            }
            session.setCinemaTrackLabels(subtitleLabel = label)
            renderer.showToast("SUBS: $label")
            syncHubData()
            val movieDir = local.videoFile.parentFile
            Thread {
                val parsed = try {
                    val maxBytes = CompanionLanClient.MAX_SUBTITLE_BYTES
                    val path = file.toPath()
                    val sameParent = movieDir != null && file.canonicalFile.parentFile == movieDir.canonicalFile
                    if (!sameParent || java.nio.file.Files.isSymbolicLink(path) || !file.isFile) {
                        null
                    } else {
                        val out = java.io.ByteArrayOutputStream()
                        file.inputStream().use { input ->
                            val buf = ByteArray(16 * 1024)
                            var total = 0
                            while (true) {
                                val n = input.read(buf)
                                if (n <= 0) break
                                total += n
                                if (total > maxBytes) {
                                    throw java.io.IOException("Subtitle sidecar exceeds 2 MB limit")
                                }
                                out.write(buf, 0, n)
                            }
                        }
                        val text = out.toByteArray().toString(Charsets.UTF_8)
                        val fmt = when (file.extension.lowercase()) {
                            "vtt" -> SubtitleFormat.VTT
                            "ass", "ssa" -> SubtitleFormat.ASS
                            else -> SubtitleFormat.SRT
                        }
                        SubtitleTrackEngine.parse(text, fmt, distanceM = 2.6f)
                    }
                } catch (_: Throwable) {
                    null
                }
                runOnUiThread {
                    if (isFinishing || isDestroyed ||
                        playbackEpoch.get() != loadEpoch ||
                        subtitleReqToken.get() != reqToken
                    ) {
                        return@runOnUiThread
                    }
                    if (parsed != null) {
                        moviePlayer.setSubtitleTrack(parsed)
                    } else {
                        activeSubtitleCycleIdx = -1
                        moviePlayer.setSubtitleTrack(null)
                        renderer.setActiveSubtitleText("")
                        session.setCinemaTrackLabels(subtitleLabel = "OFF")
                        syncHubData()
                    }
                }
            }.apply { isDaemon = true; start() }
            return
        }
        renderer.showToast("NO SUBTITLES")
    }

    private fun handlePlaybackFailure(title: String?, reasonTag: String) {
        recordDiagnostic(
            ChaosVrDiagnosticRingLogger.Severity.ERROR,
            ChaosVrDiagnosticRingLogger.Subsystem.CODEC,
            reasonTag,
            "Playback failed for ${title ?: "unknown"} ($reasonTag)",
            "PlaybackException",
        )
        clearPendingScrub()
        val displayTitle = title ?: lastPlaybackTitle ?: session.cinemaNowPlaying
        if (::moviePlayer.isInitialized) {
            moviePlayer.release()
        }
        session.recoverFromPlaybackError()
        renderer.cinemaPlayingVideo = false
        renderer.vrStereoMode = false
        syncDeckStateToRenderer()
        syncKeepScreenOn()
        syncOverlays()
        val hint = ChaosVrSessionController.formatPlaybackErrorHint(displayTitle, reasonTag)
        hubOverlay.showHint(hint, lastPlaybackRetry)
    }

    private fun playSavedExperience(item: VrExperienceItem, remote: CompanionMediaItem) {
        refreshLocalLibraries()
        val curated = ExperienceCatalog.ALL_EXPERIENCES.firstOrNull { !it.isBuiltInProcedural && it.id == item.id }
        if (curated != null) {
            val local = ExperienceCatalog.matchLocalFileVerified(
                curated,
                cachedLocalExperiences,
                preferredFilename = remote.filename,
                expectedSizeBytes = remote.sizeBytes,
            )
            if (local != null &&
                DownloadProgressFormatter.isExistingFileReady(local.videoFile.isFile, local.videoFile.length(), remote.sizeBytes)
            ) {
                session.selectExperience(curated.id)
                hubOverlay.showHint("Already saved offline — playing ${curated.title}")
                enterVrModeForActivePillar(localFileOverride = local.videoFile)
                return
            }
        } else {
            val localExtra = cachedLocalExperiences.firstOrNull {
                it.videoFile.name.equals(remote.filename, ignoreCase = true)
            }
            if (localExtra != null &&
                DownloadProgressFormatter.isExistingFileReady(localExtra.videoFile.isFile, localExtra.videoFile.length(), remote.sizeBytes)
            ) {
                session.selectCustomExperience(remote.id, localExtra.detectedStereoMode)
                hubOverlay.showHint("Already saved offline — playing ${remote.title}")
                enterVrModeForActivePillar(localFileOverride = localExtra.videoFile)
                return
            }
        }
        startCompanionDownload(remote, experiencesDir())
    }

    private fun playSavedMovie(remote: CompanionMediaItem) {
        refreshLocalLibraries()
        val localMovie = cachedLocalMovies.firstOrNull {
            it.videoFile.name.equals(remote.filename, ignoreCase = true)
        }
        if (localMovie != null &&
            DownloadProgressFormatter.isExistingFileReady(localMovie.videoFile.isFile, localMovie.videoFile.length(), remote.sizeBytes)
        ) {
            session.selectPillar(ChaosPillar.CINEMA)
            hubOverlay.showHint("Already saved offline — playing ${remote.title}")
            if (playLocalMovie(localMovie)) {
                enterVrModeForActivePillar()
            }
            return
        }
        startCompanionDownload(remote, moviesDir())
    }

    private fun playExistingOfflineItem(item: CompanionMediaItem, destDir: File, safeName: String): Boolean {
        if (destDir.absolutePath == experiencesDir().absolutePath) {
            val curated = ExperienceCatalog.ALL_EXPERIENCES.firstOrNull {
                !it.isBuiltInProcedural && ExperienceCatalog.matchCompanionItem(it, listOf(item)) != null
            }
            if (curated != null) {
                val local = ExperienceCatalog.matchLocalFileVerified(
                    curated,
                    cachedLocalExperiences,
                    preferredFilename = safeName,
                    expectedSizeBytes = item.sizeBytes,
                )
                if (local != null &&
                    DownloadProgressFormatter.isExistingFileReady(local.videoFile.isFile, local.videoFile.length(), item.sizeBytes)
                ) {
                    session.selectExperience(curated.id)
                    enterVrModeForActivePillar(localFileOverride = local.videoFile)
                    return true
                }
            }
            val localExtra = cachedLocalExperiences.firstOrNull {
                it.videoFile.name.equals(safeName, ignoreCase = true)
            }
            if (localExtra != null &&
                DownloadProgressFormatter.isExistingFileReady(localExtra.videoFile.isFile, localExtra.videoFile.length(), item.sizeBytes)
            ) {
                session.selectCustomExperience(item.id, localExtra.detectedStereoMode)
                enterVrModeForActivePillar(localFileOverride = localExtra.videoFile)
                return true
            }
            return false
        }
        val localMovie = cachedLocalMovies.firstOrNull {
            it.videoFile.name.equals(safeName, ignoreCase = true)
        }
        if (localMovie != null) {
            session.selectPillar(ChaosPillar.CINEMA)
            if (playLocalMovie(localMovie)) {
                enterVrModeForActivePillar()
            }
            return true
        }
        return false
    }

    private fun startCompanionDownload(item: CompanionMediaItem, destDir: File) {
        if (item.filename.contains('\\')) return
        val safeName = File(item.filename).name
        if (safeName.isEmpty() || safeName == "." || safeName == "..") return
        val existing = File(destDir, safeName)
        if (!safeName.endsWith(".part", ignoreCase = true) &&
            DownloadProgressFormatter.isExistingFileReady(existing.isFile, existing.length(), item.sizeBytes)
        ) {
            refreshLocalLibraries()
            if (playExistingOfflineItem(item, destDir, safeName)) {
                hubOverlay.showHint("Already saved offline — playing ${item.title}")
            } else {
                hubOverlay.showHint("File already exists on device — ${item.title}")
            }
            return
        }
        val client = companionClient
        if (client == null) {
            hubOverlay.showHint("Offline copy unavailable — pair Companion to download ${item.title}")
            return
        }
        val dlKey = DownloadProgressFormatter.downloadKey(item.kind, safeName)
        val attemptId = downloadAttemptSeq.incrementAndGet()
        if (activeDownloads.putIfAbsent(dlKey, attemptId) != null) return
        val dlEpoch = downloadEpoch.get()
        downloadErrors.remove(dlKey)
        downloadProgress[dlKey] = DownloadProgressSnapshot(
            bytesDownloaded = 0L,
            totalBytes = item.sizeBytes,
            percent = 0,
            title = item.title,
            kind = item.kind,
        )
        syncKeepScreenOn()
        hubOverlay.showHint("Downloading ${item.title}...")
        hubOverlay.updateDownloadProgressOnly(downloadProgress.toMap(), downloadErrors.toMap())
        ioPool.execute {
            try {
                client.downloadFileWithProgress(item, destDir) { snap ->
                    if (downloadEpoch.get() != dlEpoch || companionClient !== client) return@downloadFileWithProgress
                    downloadProgress[dlKey] = snap
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed && ::hubOverlay.isInitialized &&
                            downloadEpoch.get() == dlEpoch && companionClient === client
                        ) {
                            hubOverlay.updateDownloadProgressOnly(downloadProgress.toMap(), downloadErrors.toMap())
                        }
                    }
                }
                runOnUiThread {
                    if (!isFinishing && !isDestroyed &&
                        downloadEpoch.get() == dlEpoch && companionClient === client
                    ) {
                        refreshLocalLibraries()
                        if (::hubOverlay.isInitialized) {
                            hubOverlay.showHint("Saved ${item.title}")
                        }
                        audioEngine.playBeaconChime()
                    }
                }
            } catch (err: Throwable) {
                val tag = CompanionLanClient.redactedErrorTag(err)
                val stillSameServer = downloadEpoch.get() == dlEpoch && companionClient === client
                if (stillSameServer) {
                    downloadErrors[dlKey] = tag
                    downloadProgress.remove(dlKey)
                }
                activeDownloads.remove(dlKey, attemptId)
                if (stillSameServer) {
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed && ::hubOverlay.isInitialized &&
                            downloadEpoch.get() == dlEpoch && companionClient === client
                        ) {
                            hubOverlay.showHint("Download failed $tag — ${item.title}") {
                                if (downloadEpoch.get() == dlEpoch && companionClient === client) {
                                    startCompanionDownload(item, destDir)
                                }
                            }
                            hubOverlay.updateDownloadProgressOnly(downloadProgress.toMap(), downloadErrors.toMap())
                        }
                    }
                }
            } finally {
                activeDownloads.remove(dlKey, attemptId)
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        syncKeepScreenOn()
                    }
                }
            }
        }
    }

    private fun triggerRemoteEnhance(kind: String, item: CompanionMediaItem) {
        val client = companionClient ?: return
        hubOverlay.showHint("Queued 3D+ enhance for ${item.title} on PC...")
        ioPool.execute {
            val ok = try {
                client.requestEnhance(kind, item.filename)
            } catch (_: Throwable) {
                false
            }
            runOnUiThread {
                hubOverlay.showHint(
                    if (ok) "3D+ enhance started on PC (${client.activeTransportLabel()})"
                    else "Could not start PC enhance — check connection",
                )
            }
        }
    }

    private fun refreshOrPairCompanion() {
        if (companionClient != null) {
            if (!companionRefreshAction.beginAction()) {
                return
            }
            if (!companionCatalogCoordinator.onManualRefresh(force = false) && !companionCatalogCoordinator.inFlight) {
                companionRefreshAction.resetToIdle()
            }
        } else {
            showCompanionPairingDialog()
        }
    }

    internal fun applyDadCopilotCommand(command: String, arg: String): org.automatest.chaosvr.copilot.CommandReceipt {
        val receipt = session.handleParentCommand(command, arg)
        applyDadCopilotSideEffects(command, arg, receipt)
        return receipt
    }

    internal fun applySealedDadCopilotCommand(
        envelope: org.automatest.chaosvr.copilot.SealedEnvelopeV3,
        channel: org.automatest.chaosvr.copilot.ChaosEnvelopeV3,
    ): org.automatest.chaosvr.copilot.CommandReceipt {
        val receipt = session.handleSealedParentCommand(envelope, channel)
        val cmd = when (receipt) {
            is org.automatest.chaosvr.copilot.CommandReceipt.Accepted -> receipt.command
            is org.automatest.chaosvr.copilot.CommandReceipt.Rejected -> receipt.command
        }
        val arg = when (receipt) {
            is org.automatest.chaosvr.copilot.CommandReceipt.Accepted -> receipt.detail.substringAfter('=', "")
            is org.automatest.chaosvr.copilot.CommandReceipt.Rejected -> ""
        }
        applyDadCopilotSideEffects(cmd, arg, receipt)
        return receipt
    }

    private fun applyDadCopilotSideEffects(
        command: String,
        arg: String,
        receipt: org.automatest.chaosvr.copilot.CommandReceipt,
    ) {
        if (receipt !is org.automatest.chaosvr.copilot.CommandReceipt.Accepted) return
        if (::moviePlayer.isInitialized) {
            when (command) {
                "media.transport" -> when (arg) {
                    "pause", "stop" -> if (moviePlayer.isPlaying()) moviePlayer.togglePlayPause()
                    "play" -> if (!moviePlayer.isPlaying() && session.cinemaPlaying) moviePlayer.togglePlayPause()
                }
                "safety.trigger_rest", "safety.end_session" -> {
                    if (moviePlayer.isPlaying()) moviePlayer.togglePlayPause()
                }
            }
        }
        if ((command == "safety.trigger_rest" || command == "safety.end_session" || command == "world.switch") &&
            ::renderer.isInitialized
        ) {
            renderer.requestWorldSwitch(session.activeWorld)
        }
        syncOverlays()
    }

    private fun showCompanionPairingDialog() {
        val currentCfg = companionClient?.config ?: session.companionConfig
        activeCompanionDialog?.dismiss()
        activeCompanionDialog = CompanionPairDialog.show(
            context = this,
            existing = currentCfg,
            onPaired = { cfg ->
                saveCompanionConfig(cfg)
                val client = CompanionLanClient(cfg)
                companionClient = client
                companionCatalogCoordinator.onPaired(client)
            },
            onClear = ::clearCompanionConfig,
            onDismiss = { activeCompanionDialog = null },
        )
    }

    private fun loadSavedCompanionConfig() {
        val prefs = getSharedPreferences(CompanionPairingConfig.PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(CompanionPairingConfig.PREF_KEY_PAIRING_URI, null)
        val manualUnpaired = prefs.getBoolean(CompanionPairingConfig.PREF_KEY_MANUAL_UNPAIRED, false)
        val pendingBeaconRefresh = prefs.getBoolean(CompanionPersistencePolicy.PREF_KEY_PENDING_BEACON_REFRESH, false)
        val (cfg, autoImported) = CompanionPairingConfig.resolveStartupPairing(
            savedUri = raw,
            manualUnpaired = manualUnpaired,
            loadSealedAsset = ::loadOwnerSealedCompanionAsset,
        )
        if (cfg == null) return
        if (autoImported || pendingBeaconRefresh) {
            prefs.edit()
                .putString(CompanionPairingConfig.PREF_KEY_PAIRING_URI, cfg.toPairingUri())
                .putBoolean(CompanionPairingConfig.PREF_KEY_MANUAL_UNPAIRED, false)
                .putBoolean(CompanionPersistencePolicy.PREF_KEY_PENDING_BEACON_REFRESH, false)
                .apply()
        }
        session.setCompanionState(cfg, session.companionCatalog)
        val client = CompanionLanClient(cfg)
        companionClient = client
        if (pendingBeaconRefresh) {
            companionCatalogCoordinator.attachClient(client, session.companionCatalog)
            companionCatalogCoordinator.requestFetch(force = true)
        } else {
            companionCatalogCoordinator.onStartup(client)
        }
    }

    private fun loadOwnerSealedCompanionAsset(): CompanionPairingConfig? = try {
        assets.open(OWNER_COMPANION_ASSET).bufferedReader(Charsets.UTF_8).use { reader ->
            CompanionPairingConfig.parsePairingUri(reader.readText())
        }
    } catch (_: Throwable) {
        null
    }

    private fun saveCompanionConfig(cfg: CompanionPairingConfig) {
        val prefs = getSharedPreferences(CompanionPairingConfig.PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putString(CompanionPairingConfig.PREF_KEY_PAIRING_URI, cfg.toPairingUri())
            .putBoolean(CompanionPairingConfig.PREF_KEY_MANUAL_UNPAIRED, false)
            .commit()
        val prev = session.companionConfig
        val sameServer = prev != null &&
            prev.spkiPinHex.equals(cfg.spkiPinHex, ignoreCase = true) &&
            prev.host.equals(cfg.host, ignoreCase = true) &&
            prev.port == cfg.port
        if (!sameServer) {
            downloadEpoch.incrementAndGet()
            downloadProgress.clear()
            downloadErrors.clear()
        }
        val nextCat = if (sameServer) session.companionCatalog else CompanionCatalog(emptyList(), emptyList())
        session.setCompanionState(cfg, nextCat)
    }

    private fun clearCompanionConfig() {
        val prefs = getSharedPreferences(CompanionPairingConfig.PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .remove(CompanionPairingConfig.PREF_KEY_PAIRING_URI)
            .putBoolean(CompanionPairingConfig.PREF_KEY_MANUAL_UNPAIRED, true)
            .commit()
        downloadEpoch.incrementAndGet()
        downloadProgress.clear()
        downloadErrors.clear()
        companionCatalogCoordinator.onCleared()
    }

    private fun loadCinemaPreferences() {
        val prefs = getSharedPreferences(CinemaPreferencesState.PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(CinemaPreferencesState.PREF_KEY_CINEMA_STATE, null)
        if (raw != null) {
            session.applyCinemaPreferences(CinemaPreferencesState.deserialize(raw))
            moviePlayer.setRoomPreset(session.cinemaSurroundPreset)
            if (::renderer.isInitialized) {
                renderer.gazeRecenterEnabled = session.gazeRecenterEnabled
            }
        }
        val rawVoxel = prefs.getString(VoxelSandboxGrid.PREF_KEY_VOXEL_GRID, null)
        if (rawVoxel != null) {
            session.restoreVoxelGrid(rawVoxel)
        }
    }

    private fun saveCinemaPreferences() {
        val prefs = getSharedPreferences(CinemaPreferencesState.PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putString(CinemaPreferencesState.PREF_KEY_CINEMA_STATE, session.snapshotCinemaPreferences().serialize())
            .apply()
    }

    private fun saveVoxelGrid() {
        val prefs = getSharedPreferences(CinemaPreferencesState.PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putString(VoxelSandboxGrid.PREF_KEY_VOXEL_GRID, session.snapshotVoxelGrid())
            .apply()
    }

    private fun persistCurrentMovieResume() {
        val key = session.cinemaActiveMediaKey ?: return
        if (!::moviePlayer.isInitialized) return
        val posMs = moviePlayer.positionMs()
        val durMs = moviePlayer.durationMs()
        if (durMs > 0L || posMs > 0L) {
            session.recordCinemaResumePosition(key, posMs, durMs)
            saveCinemaPreferences()
        }
    }

    private fun moviesDir(): File = getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: File(filesDir, "Movies")

    private fun experiencesDir(): File = File(getExternalFilesDir(null) ?: filesDir, "Experiences")

    private fun refreshLocalLibraries(userInitiated: Boolean = false) {
        if (!userInitiated) {
            applyLocalLibraryScan(
                movies = CinemaLibraryManager.scanMoviesDir(moviesDir()),
                experiences = CinemaLibraryManager.scanExperiencesDir(experiencesDir()),
            )
            return
        }
        if (!localLibraryRefreshAction.beginAction()) return
        val mDir = moviesDir()
        val eDir = experiencesDir()
        try {
            ioPool.execute {
                try {
                    val scannedMovies = CinemaLibraryManager.scanMoviesDir(mDir)
                    val scannedExps = CinemaLibraryManager.scanExperiencesDir(eDir)
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        applyLocalLibraryScan(scannedMovies, scannedExps)
                        localLibraryRefreshAction.completeSuccess()
                    }
                } catch (err: Throwable) {
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        val reason = CaliberAsyncAction.redactErrorReason(err.javaClass.simpleName)
                        localLibraryRefreshAction.completeError(reason)
                        if (::hubOverlay.isInitialized) {
                            hubOverlay.showHint(reason) { refreshLocalLibraries(userInitiated = true) }
                        }
                    }
                }
            }
        } catch (err: RejectedExecutionException) {
            val reason = CaliberAsyncAction.redactErrorReason(err.javaClass.simpleName)
            localLibraryRefreshAction.completeError(reason)
            if (!isFinishing && !isDestroyed && ::hubOverlay.isInitialized) {
                hubOverlay.showHint(reason) { refreshLocalLibraries(userInitiated = true) }
            }
        }
    }

    private fun applyLocalLibraryScan(
        movies: List<LocalMovieItem>,
        experiences: List<LocalMovieItem>,
    ) {
        cachedLocalMovies = movies
        cachedLocalExperiences = experiences
        session.updateLocalLibraries(cachedLocalMovies, cachedLocalExperiences)
        if (session.diegeticMenuOpen) syncDeckStateToRenderer()
        val localMovieNames = cachedLocalMovies.mapTo(HashSet()) { it.videoFile.name.lowercase() }
        val localExpNames = cachedLocalExperiences.mapTo(HashSet()) { it.videoFile.name.lowercase() }
        downloadProgress.entries.removeIf { (_, snap) -> snap.percent >= 100 }
        downloadErrors.entries.removeIf { (key, _) ->
            val name = key.substringAfter('/').lowercase()
            if (key.substringBefore('/') == "experiences") name in localExpNames else name in localMovieNames
        }
        if (::hubOverlay.isInitialized) {
            syncHubData()
        }
    }

    private fun formatCompanionStatusWithFreshness(): String {
        val paired = companionClient != null
        if (!paired) return companionStatusText
        val nowMs = System.currentTimeMillis()
        val lastSeen = companionCatalogCoordinator.lastSeenEpochMs
        if (companionCatalogCoordinator.lastFailed) {
            val age = CaliberAsyncAction.formatRelativeAge(lastSeen, nowMs)
            return "$companionStatusText • $age"
        }
        val freshness = CaliberAsyncAction.formatCompanionFreshness(
            isPaired = true,
            isOnline = !companionCatalogCoordinator.inFlight,
            lastSeenEpochMs = lastSeen,
            nowEpochMs = nowMs,
        )
        return "$companionStatusText • $freshness"
    }

    private fun startParentHold() {
        handler.removeCallbacks(clearAbortFlashRunnable)
        val nowMs = System.currentTimeMillis()
        vrButtonDownMs = nowMs
        session.touchShield.onPointerDown(0.5f, 0.5f, 1, nowMs)
        parentHoldActive = true
        draggingOrbit = false
        hubOverlay.showHint("Keep holding 5s for Parents…")
        shieldRing.update(ShieldState.HOLDING, 0f, 5)
        handler.postDelayed(holdTickRunnable, 60L)
    }

    private fun endParentHold() {
        if (!parentHoldActive) return
        parentHoldActive = false
        handler.removeCallbacks(holdTickRunnable)
        val nowMs = System.currentTimeMillis()
        session.touchShield.onPointerUp(nowMs)
        if (session.touchShield.state == ShieldState.UNLOCKED) {
            shieldRing.update(ShieldState.UNLOCKED, 1f, 0)
            audioEngine.playUnlockChime()
            openParentDrawer()
        } else {
            shieldRing.update(ShieldState.ABORT_FLASH, 0f, 5)
            hubOverlay.showHint("Hold Parents 5s or tap with 3 fingers")
            handler.postDelayed(clearAbortFlashRunnable, 1200L)
        }
    }

    private fun openParentDrawer() {
        deckLaunchEpoch.incrementAndGet()
        session.openParentDrawer()
        hubOverlay.hideHint()
        shieldRing.update(ShieldState.SHIELDED, 0f, 5)
        syncOverlays()
    }

    private fun syncOverlays() {
        syncKeepScreenOn()
        updateProcessStateBreadcrumb()
        val restMode = session.restTimer.mode
        session.enforceRestStateGuards()
        if (::renderer.isInitialized) {
            syncDeckStateToRenderer()
            val suppressGaze = session.parentDrawerOpen || restMode != RestMode.ACTIVE
            renderer.gazeRecenterSuppressed = suppressGaze
            if (suppressGaze) renderer.resetGazeRecenter()
        }
        when {
            restMode == RestMode.REST_BREAK_20S || restMode == RestMode.SESSION_CAP_REACHED -> {
                // ADR-007: mandatory RestSanctuary must never be covered by interactive dialogs.
                activeCompanionDialog?.dismiss()
                activeCompanionDialog = null
                activeDiagnosticsDialog?.dismiss()
                activeDiagnosticsDialog = null
                hubOverlay.visibility = View.GONE
                parentDrawer.visibility = View.GONE
                restOverlay.updateCountdown(
                    session.restTimer.remainingRestSeconds(),
                    restMode == RestMode.SESSION_CAP_REACHED,
                )
            }
            session.parentDrawerOpen -> {
                restOverlay.hide()
                hubOverlay.visibility = View.GONE
                parentDrawer.visibility = View.VISIBLE
                syncParentDrawer()
            }
            session.isVrMode -> {
                // Zero-HUD full-viewport VR mode: 100% screen real estate belongs to the stereo experience!
                restOverlay.hide()
                hubOverlay.visibility = View.GONE
                parentDrawer.visibility = View.GONE
            }
            else -> {
                restOverlay.hide()
                parentDrawer.visibility = View.GONE
                hubOverlay.visibility = View.VISIBLE
                hubOverlay.setActivePillar(session.activePillar)
                hubOverlay.selectWorld(session.activeWorld)
                syncHubData()
            }
        }
    }

    private fun syncKeepScreenOn(forceClear: Boolean = false) {
        val keep = if (forceClear) {
            false
        } else {
            val playing = ::moviePlayer.isInitialized && moviePlayer.isPlaying()
            KeepScreenOnPolicy.shouldKeepScreenOn(
                isResumed = isActivityResumed,
                isVrMode = session.isVrMode,
                isPlayingVideo = playing || session.cinemaPlaying,
                activeDownloadCount = activeDownloads.size,
                headsetProximityNear = headsetProximityNear,
            )
        }
        if (forceClear || lastKeepScreenOn != keep) {
            lastKeepScreenOn = keep
            if (keep) {
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            } else {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
            if (::glView.isInitialized) {
                glView.keepScreenOn = keep
            }
        }
    }

    private fun syncHubData() {
        val progressSnapshot = downloadProgress.toMap()
        val errorsSnapshot = downloadErrors.toMap()
        val displayStatus = formatCompanionStatusWithFreshness()
        hubOverlay.updateExperiences(
            selectedId = session.activeExperienceId,
            localFiles = cachedLocalExperiences,
            remoteItems = session.companionCatalog.experiences,
            connectedLabel = displayStatus,
            companionClient = companionClient,
            downloadProgress = progressSnapshot,
            failedDownloads = errorsSnapshot,
        )
        hubOverlay.updateCinemaPanel(
            statusText = displayStatus,
            remoteMovies = session.companionCatalog.movies,
            localMovies = cachedLocalMovies,
            stereoMode = session.cinemaStereoMode,
            immersiveFullscreen = session.cinemaImmersiveFullscreen,
            reclineOn = session.cinemaReclineMode,
            sgsrOn = session.cinemaSgsrEnabled,
            interpOn = session.cinemaInterpEnabled,
            surroundLabel = session.cinemaSurroundLabel(),
            downloadProgress = progressSnapshot,
            preparedLocalMovies = session.preparedLocalMovies,
            resumePositionsMs = session.cinemaResumePositionsMs,
            companionClient = companionClient,
            failedDownloads = errorsSnapshot,
            rotationDeg = session.cinemaManualRotationDeg,
            audioLabel = session.cinemaAudioTrackLabel,
            subtitleLabel = session.cinemaSubtitleTrackLabel,
        )
        if (::moviePlayer.isInitialized) {
            val nowNs = System.nanoTime()
            val pending = pendingScrubTargetMs
            val displayPos = if (pending != null && nowNs < pendingScrubUntilNs) {
                pending
            } else {
                clearPendingScrub()
                moviePlayer.positionMs()
            }
            hubOverlay.updateCinemaTimeline(displayPos, moviePlayer.durationMs())
        }
        val report = evaluateConsolePreflight()
        hubOverlay.updateConsolePanel(
            report = report,
            mode = session.remotePlayConfig.immersiveMode,
            target = session.remotePlayConfig.targetApp,
            companionPaired = companionClient != null,
            fps = if (::renderer.isInitialized && renderer.remotePlayFps > 0f) renderer.remotePlayFps else remotePlayFps,
            rttMs = remotePlayRttMs,
            blackoutDetected = remotePlayBlackoutDetected,
        )
    }

    private fun loadRemotePlayPreferences() {
        session.setRemotePlayParentWhitelist(remotePlayPrefs.loadWhitelist())
        session.configureRemotePlay(remotePlayPrefs.loadConfig())
        if (::renderer.isInitialized) {
            renderer.remotePlayMode = session.remotePlayConfig.immersiveMode
            renderer.remotePlayParallaxDeg = session.remotePlayConfig.parallaxDeg
            renderer.remotePlayPaniniD = session.remotePlayConfig.paniniD
            renderer.remotePlayHorizontalFovDeg = session.remotePlayConfig.domeHorizontalFovDeg
        }
    }

    @Suppress("DEPRECATION")
    private fun isWifi5GhzOr6Ghz(): Boolean = try {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val net = cm?.activeNetwork
        val caps = net?.let { cm.getNetworkCapabilities(it) }
        if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) != true) {
            false
        } else {
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                caps.transportInfo as? WifiInfo
            } else {
                null
            } ?: (applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager)?.connectionInfo
            val freq = info?.frequency ?: -1
            freq >= 4900
        }
    } catch (_: Throwable) {
        false
    }

    private fun evaluateConsolePreflight() = remotePlayHost.preflight(
        target = session.remotePlayConfig.targetApp,
        companionPaired = companionClient != null,
        parentWhitelisted = session.remotePlayParentWhitelisted,
        controllerVid = lastControllerVid,
        controllerPid = lastControllerPid,
        usbOtg = false,
        btHeadset = false,
        wifi5Ghz = isWifi5GhzOr6Ghz(),
    )

    private fun startConsoleVrSession() {
        val report = evaluateConsolePreflight()
        if (!report.parentApproved) {
            hubOverlay.showHint("Console / PS5 VR is locked — unlock inside PARENTS drawer (5s hold).")
            return
        }
        if (!report.canStartSession) {
            hubOverlay.showHint("Install PXPlay or pair ROG Companion Bridge to start Console VR.")
            return
        }
        remotePlayBlackoutDetected = false
        renderer.resetRemotePlayBlackoutDetector()

        val client = companionClient
        if (report.ingestTier == org.automatest.chaosvr.media.RemotePlayIngestTier.ROG_COMPANION_STREAM && client != null) {
            if (!session.startRemotePlaySession(report.selectedTarget)) return
            renderer.remotePlayActive = true
            renderer.remotePlayMode = session.remotePlayConfig.immersiveMode
            renderer.vrStereoMode = true
            syncKeepScreenOn()
            syncOverlays()

            val api = RemotePlayApiClient(client)
            val player = RemotePlayStreamPlayer(
                apiClient = api,
                onDepthMap = { depth, w, h -> renderer.uploadRemotePlayDepthMap(depth, w, h) },
                onStatusUpdate = { fps, rtt ->
                    remotePlayFps = fps
                    remotePlayRttMs = rtt
                },
                headQuatProvider = { imuDriver.currentHeadQuaternion() },
                onVideoSizeChanged = { w, h -> renderer.setRemotePlayInputSize(w, h) },
                onFatalError = { errMsg ->
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        stopRemotePlayRuntime()
                        session.exitVrMode()
                        renderer.vrStereoMode = false
                        syncOverlays()
                        hubOverlay.showHint(errMsg)
                    }
                },
            )
            remotePlaySurface?.let { player.attachSurface(it) }
            remotePlayStreamPlayer = player
            player.start(session.remotePlayConfig)
        } else {
            // Keep Hub visible until single-app MediaProjection consent succeeds so cancellation never traps the wearer.
            pendingProjectionStart = true
            try {
                startActivityForResult(
                    remotePlayHost.createSingleAppCaptureIntent(),
                    RemotePlayAndroidHost.REQ_MEDIA_PROJECTION,
                )
            } catch (_: Throwable) {
                pendingProjectionStart = false
                stopRemotePlayRuntime()
                session.exitVrMode()
                renderer.vrStereoMode = false
                syncOverlays()
                hubOverlay.showHint("Could not request single-app capture consent.")
            }
        }
    }

    private fun handleRemotePlayBlackout() {
        recordDiagnostic(
            ChaosVrDiagnosticRingLogger.Severity.WARN,
            ChaosVrDiagnosticRingLogger.Subsystem.GL_STEREO,
            "FLAG_SECURE_BLACKOUT",
            "Remote play FLAG_SECURE black screen detected",
            "BlackoutDetected",
        )
        remotePlayBlackoutDetected = true
        stopRemotePlayRuntime()
        session.exitVrMode()
        session.selectPillar(ChaosPillar.CONSOLE)
        renderer.vrStereoMode = false
        renderer.remotePlayActive = false
        syncOverlays()
        hubOverlay.showHint(getString(R.string.console_blackout_recovery))
    }

    private fun switchConsoleToPxplayOrBridge() {
        val next = remotePlayHost.preferredStandaloneTarget(companionClient != null)
        session.configureRemotePlay(session.remotePlayConfig.copy(targetApp = next))
        remotePlayPrefs.saveConfig(session.remotePlayConfig)
        remotePlayBlackoutDetected = false
        renderer.resetRemotePlayBlackoutDetector()
        syncHubData()
        hubOverlay.showHint("Switched target to ${next.displayName}. Tap ENTER VR GAMING.")
    }

    private val remotePlayBlackoutProbeRunnable = object : Runnable {
        override fun run() {
            if (!isActivityResumed || !session.remotePlayActive || !remotePlayHost.isProjectionActive ||
                !::renderer.isInitialized || !renderer.remotePlayActive
            ) {
                return
            }
            if (!session.diegeticMenuOpen) {
                try {
                    val winW = window.decorView.width
                    val winH = window.decorView.height
                    if (winW >= 64 && winH >= 36) {
                        // Sample an off-center patch inside the left-eye video region, avoiding the center reticle,
                        // top toast bar, and outer lens vignette so solid-black FLAG_SECURE frames measure ~0 variance.
                        val srcRect = if (renderer.vrStereoMode) {
                            Rect(winW / 12, winH / 6, (winW * 3) / 16, (winH * 3) / 8)
                        } else {
                            Rect(winW / 8, winH / 6, (winW * 3) / 8, (winH * 3) / 8)
                        }
                        val probeW = 32
                        val probeH = 18
                        val bmp = Bitmap.createBitmap(probeW, probeH, Bitmap.Config.ARGB_8888)
                        PixelCopy.request(
                            window,
                            srcRect,
                            bmp,
                            { copyResult ->
                                try {
                                    if (copyResult == PixelCopy.SUCCESS && session.remotePlayActive && !session.diegeticMenuOpen) {
                                        val buf = ByteBuffer.allocate(bmp.byteCount)
                                        bmp.copyPixelsToBuffer(buf)
                                        buf.rewind()
                                        val variance = RemotePlayAndroidHost.computeRgbaLumaVariance(
                                            buffer = buf,
                                            width = probeW,
                                            height = probeH,
                                            rowStride = bmp.rowBytes,
                                            pixelStride = 4,
                                            sampleStep = 1,
                                        )
                                        renderer.reportRemotePlayFrameLumaVariance(variance)
                                    }
                                } finally {
                                    bmp.recycle()
                                }
                            },
                            handler,
                        )
                    }
                } catch (_: Throwable) {
                    // Headless or transitioning surface; wall-clock stall guard remains active in renderer.
                }
            }
            if (isActivityResumed && session.remotePlayActive && remotePlayHost.isProjectionActive) {
                handler.postDelayed(this, REMOTE_PLAY_BLACKOUT_PROBE_MS)
            }
        }
    }

    private fun scheduleRemotePlayBlackoutProbe() {
        handler.removeCallbacks(remotePlayBlackoutProbeRunnable)
        handler.postDelayed(remotePlayBlackoutProbeRunnable, REMOTE_PLAY_BLACKOUT_PROBE_START_DELAY_MS)
    }

    private fun stopRemotePlayRuntime() {
        handler.removeCallbacks(remotePlayBlackoutProbeRunnable)
        remotePlayStreamPlayer?.shutdown()
        remotePlayStreamPlayer = null
        remotePlayHost.release()
        RemotePlayProjectionService.stop(this)
        if (::renderer.isInitialized) {
            renderer.remotePlayActive = false
        }
        session.stopRemotePlaySession()
    }

    @Suppress("DEPRECATION")
    private fun launchMoviePicker() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, UniversalMediaFormatRegistry.buildDocumentPickerMimeTypes())
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            startActivityForResult(intent, REQ_PICK_MOVIE)
        } catch (_: Throwable) {
            // Minimal image without picker stays cleanly on demo reel.
        }
    }

    private fun playLocalMovie(item: LocalMovieItem): Boolean {
        clearPendingScrub()
        persistCurrentMovieResume()
        playbackEpoch.incrementAndGet()
        lastPlaybackTitle = item.title
        lastPlaybackRetry = {
            session.selectPillar(ChaosPillar.CINEMA)
            if (playLocalMovie(item)) {
                enterVrModeForActivePillar()
            }
        }
        session.setCinemaStereoMode(item.detectedStereoMode)
        session.setActiveCinemaMediaKey(item.videoFile.name)
        resetCinemaMediaExtras(localItem = item)
        syncCinemaParamsToRenderer()
        moviePlayer.looping = false
        moviePlayer.setRoomPreset(session.cinemaSurroundPreset)
        val started = moviePlayer.openAndPlay(
            file = item.videoFile,
            title = item.title,
            startPositionMs = session.resumePositionFor(item.videoFile.name),
        )
        if (!started) {
            handlePlaybackFailure(item.title, "OPEN_FAILED")
        }
        return started
    }

    private fun resolveDisplayName(uri: Uri): String = try {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        } ?: (uri.lastPathSegment ?: "Local Movie")
    } catch (_: Throwable) {
        uri.lastPathSegment ?: "Local Movie"
    }

    private fun syncCinemaParamsToRenderer() {
        renderer.cinemaStereoMode = session.cinemaStereoMode
        renderer.cinemaSgsrEnabled = session.cinemaSgsrEnabled
        renderer.cinemaInterpEnabled = session.cinemaInterpEnabled
        renderer.cinemaParallaxDeg = session.parallaxDeg
        renderer.cinemaImmersiveFullscreen = session.cinemaImmersiveFullscreen
        renderer.cinemaManualRotationDeg = session.cinemaManualRotationDeg
        renderer.gazeRecenterEnabled = session.gazeRecenterEnabled
        if (::imuDriver.isInitialized) {
            imuDriver.setReclineMode(session.cinemaReclineMode && session.activePillar == ChaosPillar.CINEMA)
        }
        syncDeckStateToRenderer()
        saveCinemaPreferences()
    }

    private fun syncDeckStateToRenderer() {
        val deckOpen = session.diegeticMenuOpen
        if (!deckOpen) {
            deckLaunchEpoch.incrementAndGet()
        }
        if (::renderer.isInitialized) {
            val snap = session.snapshotDeckRenderState()
            if (deckOpen) {
                renderer.deckState = snap
                renderer.diegeticMenuOpen = true
            } else {
                renderer.diegeticMenuOpen = false
                renderer.clearGazedDeckTarget()
                renderer.deckState = snap
            }
        }
        if (::imuDriver.isInitialized) {
            // Pause auto-walk and step pulses while Deck, Parent Drawer, or Eye Break is active.
            imuDriver.setWalkInputSuppressed(deckOpen || session.parentDrawerOpen || session.restTimer.mode != RestMode.ACTIVE)
            imuDriver.setAutoWalkEnabled(session.autoWalkEnabled && session.isAutoWalkAllowed() && !deckOpen)
        }
    }

    private fun syncParentDrawer() {
        parentDrawer.updateValues(
            inVrMode = session.isVrMode,
            ipdMm = session.kidIpdMm,
            parallaxDeg = session.parallaxDeg,
            sessionCapMin = session.restTimer.sessionCapMinutes,
            thermalLabel = session.thermalLabel,
            gazeRecenterEnabled = session.gazeRecenterEnabled,
            remotePlayWhitelisted = session.remotePlayParentWhitelisted,
        )
    }

    @Suppress("DEPRECATION")
    private fun currentDisplayId(): Int {
        val disp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) display else windowManager.defaultDisplay
        return disp?.displayId ?: Display.DEFAULT_DISPLAY
    }

    @Suppress("DEPRECATION")
    private fun updateDisplayRotation() {
        val disp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) display else windowManager.defaultDisplay
        imuDriver.setDisplayRotation(disp)
    }

    @Suppress("DEPRECATION")
    private fun negotiatePreferredRefreshRate() {
        val disp: Display? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) display else windowManager.defaultDisplay
        val modes = disp?.supportedModes ?: return
        val supportedHz = modes.map { it.refreshRate.toInt() }.distinct().toIntArray()
        val targetHz = NativeBridge.negotiateRefreshHz(supportedHz)
        val best = modes.minByOrNull { kotlin.math.abs(it.refreshRate - targetHz.toFloat()) } ?: return
        val params = window.attributes
        params.preferredDisplayModeId = best.modeId
        window.attributes = params
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            glView.holder.surface?.takeIf { it.isValid }?.setFrameRate(
                targetHz.toFloat(),
                Surface.FRAME_RATE_COMPATIBILITY_DEFAULT,
            )
        }
    }

    @Suppress("DEPRECATION")
    private fun enableImmersiveSticky() {
        window.decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
            )
    }

    private fun matchParent() = FrameLayout.LayoutParams(
        FrameLayout.LayoutParams.MATCH_PARENT,
        FrameLayout.LayoutParams.MATCH_PARENT,
    )

    // --- Wave CMC (#101): Native Android "Open with" Direct-to-Cinema Fast-Path ---

    private fun isSafeExternalFilePath(rawPath: String): Boolean {
        if (rawPath.isBlank() || rawPath.contains("..")) return false
        return try {
            val canonical = File(rawPath).canonicalPath
            val privatePrefixes = listOfNotNull(
                "/data/data/",
                "/data/user/",
                "/data/user_de/",
                "/proc/",
                applicationInfo?.dataDir?.let { File(it).canonicalPath.trimEnd('/') + "/" },
                filesDir.canonicalPath.trimEnd('/') + "/",
            )
            privatePrefixes.none { canonical.startsWith(it) || canonical == it.trimEnd('/') }
        } catch (_: Throwable) {
            false
        }
    }

    private fun handleIncomingViewIntent(incoming: Intent?) {
        if (incoming == null || incoming.action != Intent.ACTION_VIEW) return
        if (session.restTimer.mode != RestMode.ACTIVE) return
        val uri = incoming.data ?: return
        val scheme = uri.scheme?.lowercase() ?: return
        if (scheme != "content" && scheme != "file") return
        val rawPath = uri.path.orEmpty()
        val mime = incoming.type
        try {
            ioPool.execute {
                if (scheme == "file" && !isSafeExternalFilePath(rawPath)) {
                    return@execute
                }
                val displayName = resolveDisplayName(uri)
                val candidatePath = if (displayName.contains('.')) displayName else rawPath
                if (!CinemaMediaIntentAndFormatDetector.isSupportedOpenWithCandidate(candidatePath, mime)) {
                    return@execute
                }
                var probedW = 1920
                var probedH = 1080
                val mmr = android.media.MediaMetadataRetriever()
                try {
                    mmr.setDataSource(this@MainActivity, uri)
                    mmr.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull()?.let { if (it > 0) probedW = it }
                    mmr.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()?.let { if (it > 0) probedH = it }
                } catch (_: Throwable) {
                    // Best-effort probe; fall back to 1080p dimensions.
                } finally {
                    try {
                        mmr.release()
                    } catch (_: Throwable) {
                        // Ignore release errors.
                    }
                }
                val plan = CinemaMediaIntentAndFormatDetector.buildDirectCinemaLaunchPlan(
                    displayName = displayName,
                    width = probedW,
                    height = probedH,
                    audioChannelCount = 6,
                )
                val mappedStereo = when (plan.detectedLayout) {
                    CinemaMediaIntentAndFormatDetector.StereoLayout.MONO_2D -> org.automatest.chaosvr.media.CinemaStereoMode.REALTIME_2D_TO_3D
                    CinemaMediaIntentAndFormatDetector.StereoLayout.OVER_UNDER_LR,
                    CinemaMediaIntentAndFormatDetector.StereoLayout.OVER_UNDER_RL -> org.automatest.chaosvr.media.CinemaStereoMode.FULL_OU
                    CinemaMediaIntentAndFormatDetector.StereoLayout.SIDE_BY_SIDE_LR,
                    CinemaMediaIntentAndFormatDetector.StereoLayout.SIDE_BY_SIDE_RL -> org.automatest.chaosvr.media.CinemaStereoMode.HALF_SBS
                    CinemaMediaIntentAndFormatDetector.StereoLayout.VR180_SBS -> org.automatest.chaosvr.media.CinemaStereoMode.VR180_SBS
                    CinemaMediaIntentAndFormatDetector.StereoLayout.VR360_MONO -> org.automatest.chaosvr.media.CinemaStereoMode.VR360_MONO
                    CinemaMediaIntentAndFormatDetector.StereoLayout.VR360_OU -> org.automatest.chaosvr.media.CinemaStereoMode.VR360_OU
                }
                runOnUiThread {
                    if (isFinishing || isDestroyed || session.restTimer.mode != RestMode.ACTIVE) return@runOnUiThread
                    if (session.parentDrawerOpen) {
                        session.closeParentDrawerAndLock()
                    }
                    val started = openPickedMovieUri(uri, displayName, stereoOverride = mappedStereo)
                    if (!started) return@runOnUiThread
                    if (plan.skipLobbyDirectToCinema) {
                        session.enterVrMode()
                        session.closeDiegeticMenu()
                        renderer.vrStereoMode = true
                        renderer.cinemaImmersiveFullscreen =
                            (plan.frameFillMode == CinemaMediaIntentAndFormatDetector.FrameFillMode.SMART_SALIENCY_SAFE_FULL_FILL)
                        renderer.requestWorldSwitch(session.activeWorld)
                        syncCinemaParamsToRenderer()
                        syncDeckStateToRenderer()
                        if (plan.yawOnlyHorizonLockedRecenter) {
                            imuDriver.recenter()
                        }
                        syncKeepScreenOn()
                        syncOverlays()
                    }
                    recordDiagnostic(
                        ChaosVrDiagnosticRingLogger.Severity.INFO,
                        ChaosVrDiagnosticRingLogger.Subsystem.CODEC,
                        "OPEN_WITH_DIRECT_CINEMA",
                        "Direct Cinema launch layout=${plan.detectedLayout}",
                        "None",
                    )
                }
            }
        } catch (_: RejectedExecutionException) {
            // Activity shutting down.
        }
    }

    // --- Wave #106: ConnectivityManager.NetworkCallback Instant Failover ---

    private fun registerNetworkSwitchCallback() {
        if (networkCallbackRegistered) return
        try {
            connectivityManager?.registerDefaultNetworkCallback(defaultNetworkCallback)
            networkCallbackRegistered = true
        } catch (_: Throwable) {
            networkCallbackRegistered = false
        }
    }

    private fun unregisterNetworkSwitchCallback() {
        if (!networkCallbackRegistered) return
        try {
            connectivityManager?.unregisterNetworkCallback(defaultNetworkCallback)
        } catch (_: Throwable) {
            // Already unregistered by framework.
        } finally {
            networkCallbackRegistered = false
        }
    }

    private fun dispatchNetworkCapabilitiesUpdate(caps: NetworkCapabilities?) {
        val nextTransport = when {
            caps == null || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) ->
                CompanionPersistencePolicy.NetworkTransport.OFFLINE
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ->
                CompanionPersistencePolicy.NetworkTransport.WIFI
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ->
                CompanionPersistencePolicy.NetworkTransport.CELLULAR
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ->
                CompanionPersistencePolicy.NetworkTransport.ETHERNET
            else -> CompanionPersistencePolicy.NetworkTransport.OTHER
        }
        val nowMs = SystemClock.elapsedRealtime()
        val decision = networkSwitchTracker.recordTransition(nextTransport, companionClient != null, nowMs)
        when (decision.action) {
            CompanionPersistencePolicy.NetworkReconnectAction.FAILOVER_CELLULAR_TUNNEL -> {
                companionCatalogCoordinator.onNetworkSwitch(
                    isCellular = true,
                    transportChanged = decision.transportChanged || decision.recoveredFromOffline,
                    nowElapsedMs = nowMs,
                )
            }
            CompanionPersistencePolicy.NetworkReconnectAction.RECONNECT_LAN_OR_TUNNEL -> {
                if (nextTransport != CompanionPersistencePolicy.NetworkTransport.OTHER) {
                    companionCatalogCoordinator.onNetworkSwitch(
                        isCellular = false,
                        transportChanged = decision.transportChanged || decision.recoveredFromOffline,
                        nowElapsedMs = nowMs,
                    )
                }
            }
            else -> Unit
        }
    }

    // --- Wave CVX-CVR-E1 (#102): Predictive Back + Dual-Mode Caliber Floating Exit Toast ---

    private fun registerPredictiveBackCallback() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val cb = OnBackInvokedCallback {
                handleBackTrigger(ChaosVrBackNavigationEngine.BackSource.ON_BACK_INVOKED_CALLBACK)
            }
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                cb,
            )
            backInvokedCallback = cb
        }
    }

    private fun unregisterPredictiveBackCallback() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val cb = backInvokedCallback as? OnBackInvokedCallback
            if (cb != null) {
                try {
                    onBackInvokedDispatcher.unregisterOnBackInvokedCallback(cb)
                } catch (_: Throwable) {
                    // Ignore during teardown.
                }
            }
            backInvokedCallback = null
        }
    }

    private fun handleBackTrigger(source: ChaosVrBackNavigationEngine.BackSource) {
        val restActive = session.restTimer.mode == RestMode.REST_BREAK_20S ||
            session.restTimer.mode == RestMode.SESSION_CAP_REACHED
        val dialogOpen = (activeCompanionDialog?.isShowing == true) ||
            (activeDiagnosticsDialog?.isShowing == true)
        val snap = ChaosVrBackNavigationEngine.RuntimeSnapshot(
            restActive,
            session.isVrMode && session.touchShield.state == ShieldState.SHIELDED,
            dialogOpen,
            session.parentDrawerOpen,
            session.diegeticMenuOpen,
            session.remotePlayActive,
            session.cinemaActiveMediaKey != null || (::moviePlayer.isInitialized && (moviePlayer.isPlaying() || session.cinemaPlaying)),
            session.isVrMode,
        )
        val darkTheme = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) != Configuration.UI_MODE_NIGHT_NO
        val decision = backNavEngine.dispatchBack(source, snap, SystemClock.elapsedRealtime(), darkTheme)
        when (decision.action()) {
            ChaosVrBackNavigationEngine.NavigationAction.IGNORED_DEDUP,
            ChaosVrBackNavigationEngine.NavigationAction.BLOCKED_REST_SANCTUARY_MANDATORY,
            ChaosVrBackNavigationEngine.NavigationAction.BLOCKED_VISOR_TOUCH_SHIELD_LOCKED -> Unit

            ChaosVrBackNavigationEngine.NavigationAction.DISMISS_COMPANION_DIALOG -> {
                activeDiagnosticsDialog?.dismiss()
                activeDiagnosticsDialog = null
                activeCompanionDialog?.dismiss()
                activeCompanionDialog = null
            }

            ChaosVrBackNavigationEngine.NavigationAction.CLOSE_PARENT_DRAWER -> {
                session.closeParentDrawerAndLock()
                syncOverlays()
            }

            ChaosVrBackNavigationEngine.NavigationAction.CLOSE_DIEGETIC_VR_MENU -> {
                session.closeDiegeticMenu()
                syncDeckStateToRenderer()
                audioEngine.playDeckDismiss()
            }

            ChaosVrBackNavigationEngine.NavigationAction.STOP_REMOTE_PLAY_TO_HUB -> {
                stopRemotePlayRuntime()
                session.exitVrMode()
                renderer.vrStereoMode = false
                syncOverlays()
            }

            ChaosVrBackNavigationEngine.NavigationAction.STOP_CINEMA_PLAYBACK_TO_LIBRARY -> {
                persistCurrentMovieResume()
                stopActiveMediaPlayback()
                session.exitVrMode()
                renderer.vrStereoMode = false
                syncOverlays()
            }

            ChaosVrBackNavigationEngine.NavigationAction.EXIT_VR_WORLD_TO_MAIN_MENU -> {
                saveVoxelGrid()
                session.exitVrMode()
                renderer.vrStereoMode = false
                syncOverlays()
            }

            ChaosVrBackNavigationEngine.NavigationAction.SHOW_FLOATING_EXIT_TOAST -> {
                if (decision.triggerConfirmHaptic()) {
                    window.decorView.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                }
                if (::exitToastView.isInitialized) {
                    exitToastView.showSpec(decision.toastSpec())
                }
                handler.removeCallbacks(hideExitToastRunnable)
                handler.postDelayed(hideExitToastRunnable, ChaosVrBackNavigationEngine.EXIT_CONFIRM_WINDOW_MS)
            }

            ChaosVrBackNavigationEngine.NavigationAction.EXIT_APPLICATION -> {
                handler.removeCallbacks(hideExitToastRunnable)
                if (::exitToastView.isInitialized) {
                    exitToastView.hideToast()
                }
                finish()
            }
        }
    }

    // --- Wave CVX-CVR-E2 (#103): 90Hz-Safe Zero-PII Ring Logger, Crash Self-Heal & Diagnostics Sheet ---

    private fun initDiagnosticForensics() {
        val appCtx = applicationContext
        diagnosticLogger = ChaosVrDiagnosticRingLogger(File(appCtx.filesDir, "diagnostics").toPath())
        activeAppContext = appCtx
        activeDiagLogger = diagnosticLogger
        activeProcessStartElapsedMs = processStartElapsedMs

        // Only clear cold-start crash counter once the app survives past CRASH_LOOP_WINDOW_MS (15s).
        handler.removeCallbacks(clearColdCrashCounterRunnable)
        handler.postDelayed(clearColdCrashCounterRunnable, ChaosVrDiagnosticRingLogger.CRASH_LOOP_WINDOW_MS)

        if (uncaughtHandlerInstalled.compareAndSet(false, true)) {
            val prevHandler = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
                try {
                    val ctx = activeAppContext
                    val logger = activeDiagLogger
                    val startMs = activeProcessStartElapsedMs
                    if (ctx != null && logger != null) {
                        val uptimeMs = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(0L)
                        val frames = throwable.stackTrace.take(5).map { "${it.fileName ?: it.className}:${it.lineNumber}" }
                        logger.appendCrashLedgerRecord(
                            ChaosVrDiagnosticRingLogger.LogEvent(
                                System.currentTimeMillis(),
                                System.nanoTime(),
                                ChaosVrDiagnosticRingLogger.Severity.FATAL,
                                ChaosVrDiagnosticRingLogger.Subsystem.UI,
                                "UNCAUGHT_${thread.name}",
                                throwable.message ?: throwable.javaClass.simpleName,
                                throwable.javaClass.name,
                                frames,
                            ),
                        )
                        val prefs = ctx.getSharedPreferences(DIAG_PREFS_NAME, Context.MODE_PRIVATE)
                        val currentCrashes = prefs.getInt(DIAG_KEY_COLD_CRASHES, 0)
                        val nextCrashes = if (uptimeMs <= ChaosVrDiagnosticRingLogger.CRASH_LOOP_WINDOW_MS) currentCrashes + 1 else 0
                        prefs.edit().putInt(DIAG_KEY_COLD_CRASHES, nextCrashes).commit()
                        if (ChaosVrDiagnosticRingLogger.shouldSelfHealShaderCaches(nextCrashes, uptimeMs)) {
                            // Purge ONLY shader/code caches; never wipe user thumbnails or diagnosticsDir.
                            ctx.codeCacheDir.listFiles()?.forEach { it.deleteRecursively() }
                            File(ctx.cacheDir, "shaders").takeIf { it.exists() }?.deleteRecursively()
                        }
                    }
                } catch (_: Throwable) {
                    // Never mask original crash propagation.
                } finally {
                    prevHandler?.uncaughtException(thread, throwable)
                }
            }
        }

        // Background API 30+ ApplicationExitInfo harvest (SIGKILL=9 OOM folding, tie-safe watermark).
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                diagPool.execute {
                    try {
                        val am = appCtx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return@execute
                        val diagPrefs = appCtx.getSharedPreferences(DIAG_PREFS_NAME, Context.MODE_PRIVATE)
                        val watermark = diagPrefs.getLong(DIAG_KEY_EXIT_WATERMARK_MS, 0L)
                        val seenKeys = HashSet(diagPrefs.getStringSet(DIAG_KEY_EXIT_SEEN_IDS, emptySet()) ?: emptySet())
                        var maxTs = watermark
                        val exits = am.getHistoricalProcessExitReasons(appCtx.packageName, 0, 10)
                        for (info in exits) {
                            val entryKey = "${info.timestamp}:${info.pid}:${info.reason}:${info.status}"
                            if (info.timestamp < watermark || seenKeys.contains(entryKey)) continue
                            if (info.timestamp > maxTs) maxTs = info.timestamp
                            seenKeys.add(entryKey)
                            val code = ChaosVrDiagnosticRingLogger.classifyExitReason(info.reason, info.status)
                            val desc = info.description ?: code
                            diagnosticLogger.appendCrashLedgerRecord(
                                ChaosVrDiagnosticRingLogger.LogEvent(
                                    info.timestamp,
                                    System.nanoTime(),
                                    ChaosVrDiagnosticRingLogger.Severity.WARN,
                                    ChaosVrDiagnosticRingLogger.Subsystem.SAFETY,
                                    code,
                                    "Historical exit: $desc (pss=${info.pss}KB)",
                                    "ApplicationExitInfo",
                                    listOf("reason=${info.reason}", "status=${info.status}"),
                                ),
                            )
                        }
                        if (maxTs > watermark || seenKeys.size != (diagPrefs.getStringSet(DIAG_KEY_EXIT_SEEN_IDS, emptySet())?.size ?: 0)) {
                            val bounded = seenKeys
                                .sortedBy { it.substringBefore(':').toLongOrNull() ?: 0L }
                                .takeLast(32)
                                .toSet()
                            diagPrefs.edit()
                                .putLong(DIAG_KEY_EXIT_WATERMARK_MS, maxTs)
                                .putStringSet(DIAG_KEY_EXIT_SEEN_IDS, bounded)
                                .apply()
                        }
                    } catch (_: Throwable) {
                        // Best-effort forensic read; never fail startup.
                    }
                }
            } catch (_: RejectedExecutionException) {
                // Shutting down.
            }
        }
    }

    private fun recordDiagnostic(
        severity: ChaosVrDiagnosticRingLogger.Severity,
        subsystem: ChaosVrDiagnosticRingLogger.Subsystem,
        code: String,
        message: String,
        excClass: String,
    ) {
        if (!::diagnosticLogger.isInitialized) return
        diagnosticLogger.offerNonBlocking(
            ChaosVrDiagnosticRingLogger.LogEvent(
                System.currentTimeMillis(),
                System.nanoTime(),
                severity,
                subsystem,
                code,
                message,
                excClass,
                emptyList(),
            ),
        )
        // Coalesce disk flushes so 90Hz error bursts enqueue at most one background writer task.
        if (diagFlushScheduled.compareAndSet(false, true)) {
            try {
                diagPool.execute {
                    try {
                        diagnosticLogger.flushPendingToDisk()
                    } catch (_: Throwable) {
                        // Bounded background flush; never impact UI/GLThread.
                    } finally {
                        diagFlushScheduled.set(false)
                    }
                }
            } catch (_: RejectedExecutionException) {
                diagFlushScheduled.set(false)
            }
        }
    }

    private fun updateProcessStateBreadcrumb() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        try {
            val payload = ChaosVrDiagnosticRingLogger.encodeProcessStateSummary(
                session.activePillar.name,
                session.activeWorld,
                session.cinemaStereoMode.name,
                session.cinemaAudioTrackLabel,
            )
            val key = String(payload, Charsets.UTF_8)
            if (key == lastProcessStateSummary) return
            val am = getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return
            am.setProcessStateSummary(payload)
            lastProcessStateSummary = key
        } catch (_: Throwable) {
            // Non-fatal on restricted environments.
        }
    }

    private fun openDiagnosticsSheet() {
        if (!::diagnosticLogger.isInitialized) return
        try {
            diagPool.execute {
                val payload = try {
                    diagnosticLogger.flushPendingToDisk()
                    diagnosticLogger.readRecentScrubbedBundle(60)
                } catch (_: Throwable) {
                    ""
                }
                val dropped = diagnosticLogger.droppedEventsCount()
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    activeDiagnosticsDialog?.dismiss()
                    activeDiagnosticsDialog = CaliberDiagnosticsSheetView.show(
                        context = this,
                        scrubbedJsonl = payload,
                        droppedEvents = dropped,
                        onStatusFeedback = { msg ->
                            if (::hubOverlay.isInitialized) hubOverlay.showHint(msg)
                        },
                    ).apply {
                        setOnDismissListener { activeDiagnosticsDialog = null }
                    }
                }
            }
        } catch (_: RejectedExecutionException) {
            // Activity tearing down.
        }
    }

    companion object {
        private const val REQ_PICK_MOVIE = 4102
        private const val OWNER_COMPANION_ASSET = "owner-companion.uri"
        private const val SCRUB_SETTLE_WINDOW_NS = 1_200_000_000L
        private const val REMOTE_PLAY_BLACKOUT_PROBE_START_DELAY_MS = 1_500L
        private const val REMOTE_PLAY_BLACKOUT_PROBE_MS = 120L
        private const val DIAG_PREFS_NAME = "chaos_vr_diag_state"
        private const val DIAG_KEY_COLD_CRASHES = "cold_start_crashes"
        private const val DIAG_KEY_EXIT_WATERMARK_MS = "last_exit_watermark_ms"
        private const val DIAG_KEY_EXIT_SEEN_IDS = "last_exit_seen_ids"
        private val uncaughtHandlerInstalled = java.util.concurrent.atomic.AtomicBoolean(false)
        @Volatile private var activeProcessStartElapsedMs: Long = 0L
        @Volatile private var activeAppContext: Context? = null
        @Volatile private var activeDiagLogger: ChaosVrDiagnosticRingLogger? = null
    }
}
