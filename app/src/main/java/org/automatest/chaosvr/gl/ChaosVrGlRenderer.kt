// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.gl

import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.opengl.Matrix
import android.view.Surface
import org.automatest.chaosvr.media.CardooInputRouter
import org.automatest.chaosvr.media.ChaosPillar
import org.automatest.chaosvr.media.CinemaStereoMode
import org.automatest.chaosvr.media.ExperienceCatalog
import org.automatest.chaosvr.media.MediaPlaybackPolicy
import org.automatest.chaosvr.media.RemotePlayImmersiveMode
import org.automatest.chaosvr.media.RemotePlaySessionCoordinator
import org.automatest.chaosvr.optics.KidIpdController
import org.automatest.chaosvr.remoteplay.CvrpPacketCodec
import org.automatest.chaosvr.worlds.VoxelHit
import org.automatest.chaosvr.worlds.VoxelSandboxGrid
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * OpenGL ES 3.0 live renderer for Chaos VR (compatible with ES 3.0 & 3.2 drivers).
 * Zero blocking GL stall or readback calls anywhere in the hot path.
 * Renders procedural sky dome (gradient, sun halo, aurora, stars, caustics),
 * hemisphere+rim lit voxel/low-poly geometry, glowing particles, and Stereo VR / Magic Window modes.
 */
class ChaosVrGlRenderer(
    private val imuDriver: ImuSensorDriver,
    initialWorldSlug: String,
    initialIpdMm: Float,
    private val assetManager: AssetManager? = null,
) : GLSurfaceView.Renderer {
    @Volatile var vrStereoMode: Boolean = false
        set(value) {
            field = value
            imuDriver.setVrModeActive(value)
        }

    @Volatile var kidIpdMm: Float = initialIpdMm
    @Volatile var activeWorldSlug: String = initialWorldSlug
        private set
    @Volatile var gazingSpriteIndex: Int = -1
        private set

    var onSpriteDissolved: ((totalDissolved: Int) -> Unit)? = null
    var onCinemaSurfaceReady: ((Surface) -> Unit)? = null
    var onRemotePlaySurfaceReady: ((Surface) -> Unit)? = null
    var onRemotePlaySurfaceTextureReady: ((SurfaceTexture) -> Unit)? = null
    var onRemotePlayBlackoutDetected: (() -> Unit)? = null
    var onGazeRecenterTriggered: (() -> Unit)? = null
    var onDeckTileActivated: ((tileId: Int, expectedTargetKey: String) -> Unit)? = null
    var onDeckOpenedByNadir: (() -> Unit)? = null
    var onDeckDismissedByHeadShake: (() -> Unit)? = null

    @Volatile var remotePlayActive: Boolean = false
    @Volatile var remotePlayMode: RemotePlayImmersiveMode = RemotePlayImmersiveMode.VR_180_PANINI_DOME
    @Volatile var remotePlayParallaxDeg: Float = 1.0f
    @Volatile var remotePlayPaniniD: Float = 0.85f
    @Volatile var remotePlayHorizontalFovDeg: Float = 150.0f
    @Volatile var remotePlaySharpness: Float = 0.55f
    @Volatile var remotePlayEnableDepthWarp: Boolean = true
    @Volatile var remotePlayDecodedFrameCount: Long = 0L
        private set
    @Volatile var remotePlayFps: Float = 0f
        private set
    private val remotePlayFrameAvailable = AtomicBoolean(false)
    private val remotePlayPendingDepth = AtomicReference<Triple<ByteArray, Int, Int>?>(null)
    private val remotePlayBlackoutLock = Any()
    private val remotePlayBlackoutDetector = RemotePlaySessionCoordinator.FlagSecureBlackoutDetector()
    @Volatile private var remotePlayBlackoutFired = false
    @Volatile private var remotePlayInputWidth = 1920
    @Volatile private var remotePlayInputHeight = 1080
    private var remotePlayOesTex = 0
    private var remotePlaySurfaceTex: SurfaceTexture? = null
    private var remotePlaySurface: Surface? = null
    private var remotePlayDepthTex = 0
    private var remotePlayUpscaledFbo = 0
    private var remotePlayUpscaledTex = 0
    private var remotePlayUpscaledW = 0
    private var remotePlayUpscaledH = 0
    private var remotePlaySgsrProgram = 0
    private var remotePlayPaniniProgram = 0
    private var remotePlayFpsWindowStartNs = 0L
    private var remotePlayFpsWindowFrames = 0L
    private var remotePlayActiveStartNs = 0L
    private var remotePlayLastFrameNs = 0L
    private var remotePlayLastStallProbeNs = 0L
    private val remotePlayStMatrix = FloatArray(16)
    private var glEsMajor = 3
    private var glEsMinor = 0

    fun setRemotePlayInputSize(width: Int, height: Int) {
        if (width >= 16 && height >= 16) {
            remotePlayInputWidth = width
            remotePlayInputHeight = height
        }
    }

    fun uploadRemotePlayDepthMap(depthU8: ByteArray, width: Int, height: Int) {
        if (depthU8.isEmpty() || width <= 0 || height <= 0 || depthU8.size < width * height) return
        remotePlayPendingDepth.set(Triple(depthU8.copyOf(), width, height))
    }

    fun reportRemotePlayFrameLumaVariance(variance: Float) {
        val triggered = synchronized(remotePlayBlackoutLock) {
            if (!remotePlayBlackoutFired && remotePlayBlackoutDetector.observeFrameLumaVariance(variance)) {
                remotePlayBlackoutFired = true
                true
            } else {
                false
            }
        }
        if (triggered) {
            onRemotePlayBlackoutDetected?.invoke()
        }
    }

    fun resetRemotePlayBlackoutDetector() {
        synchronized(remotePlayBlackoutLock) {
            remotePlayBlackoutDetector.reset()
            remotePlayBlackoutFired = false
        }
        remotePlayActiveStartNs = 0L
        remotePlayLastFrameNs = 0L
        remotePlayLastStallProbeNs = 0L
    }

    @Volatile var gazeRecenterEnabled: Boolean = false
    @Volatile var gazeRecenterSuppressed: Boolean = false
    private val pendingGazeReset = AtomicBoolean(false)
    private val gazeRecenterTracker = CardooInputRouter.GazeRecenterDwellTracker()
    private val nadirDeckTracker = CardooInputRouter.GazeRecenterDwellTracker(
        enterPitchDeg = CardooInputRouter.DECK_NADIR_PITCH_DEG,
        exitPitchDeg = CardooInputRouter.DECK_NADIR_EXIT_PITCH_DEG,
        dwellMs = CardooInputRouter.DECK_NADIR_DWELL_MS,
    )
    private val deckDwellTracker = CardooInputRouter.DeckDwellTracker()
    private val headShakeDetector = CardooInputRouter.HeadShakeDismissDetector()
    @Volatile private var gazeRecenterProgress: Float = 0f

    fun resetGazeRecenter() {
        pendingGazeReset.set(true)
        gazeRecenterProgress = 0f
    }

    fun showToast(text: String) {
        if (text.isBlank()) return
        pendingToastText.set(text)
        toastStartNs = System.nanoTime()
    }

    @Volatile var cinemaStereoMode: CinemaStereoMode = CinemaStereoMode.REALTIME_2D_TO_3D
    @Volatile var cinemaSgsrEnabled: Boolean = true
    @Volatile var cinemaInterpEnabled: Boolean = true
    @Volatile var cinemaParallaxDeg: Float = 1.0f
        set(value) {
            field = value.coerceIn(0f, 1.5f)
        }
    @Volatile var cinemaPlayingVideo: Boolean = false
    @Volatile var cinemaImmersiveFullscreen: Boolean = false
    @Volatile var cinemaVideoWidth: Int = 16
    @Volatile var cinemaVideoHeight: Int = 9
    @Volatile var cinemaMetadataRotationDeg: Int = 0
    @Volatile var cinemaManualRotationDeg: Int = 0
    @Volatile var diegeticMenuOpen: Boolean = false

    fun setActiveSubtitleText(text: String?) {
        val next = text?.trim().orEmpty()
        if (next != lastRequestedSubtitleText) {
            lastRequestedSubtitleText = next
            pendingSubtitleText.set(next)
        }
    }
    @Volatile var deckState: CardooInputRouter.DeckRenderState = CardooInputRouter.DeckRenderState()
    @Volatile var gazedDeckTile: Int = -1
        private set
    @Volatile var gazedDeckTarget: Pair<Int, String>? = null
        private set

    fun clearGazedDeckTarget() {
        gazedDeckTarget = null
    }
    @Volatile private var deckDwellProgress: Float = 0f
    @Volatile var gazedVoxelHit: VoxelHit? = null
        private set
    private var voxelSandbox: VoxelSandboxGrid? = null
    private var voxelVbo = 0
    private var voxelVertCount = 0
    private var highlightCubeVbo = 0
    private var highlightCubeVertCount = 0
    private var deckProgram = 0
    private var deckVbo = 0
    private var deckVertCount = 0
    private var deckTexId = 0
    private var deckBitmap: Bitmap? = null
    private var deckCanvas: Canvas? = null
    private var lastUploadedDeckState: CardooInputRouter.DeckRenderState? = null
    private var lastUploadedGazedTile: Int = -2
    private var wasDeckOpen = false
    private var deckAnchorX = 0f
    private var deckAnchorY = 0f
    private var deckAnchorZ = 0f
    private var deckAnchorYawRad = 0f
    private var deckCoasterRelYawRad = 0f
    private var deckCoasterCartYawRad = 0f
    private var deckGazedRect = floatArrayOf(-1f, -1f, -1f, -1f)

    private var toastVbo = 0
    private var toastVertCount = 0
    private var toastTexId = 0
    private var toastBitmap: Bitmap? = null
    private var toastCanvas: Canvas? = null
    private val pendingToastText = AtomicReference<String?>(null)
    @Volatile private var toastStartNs = 0L
    private var toastHasTexture = false

    // VR world-space stereo-safe subtitle quad at z = -2.6m (>= 2.5m comfort depth).
    private var subVbo = 0
    private var subVertCount = 0
    private var subTexId = 0
    private var subBitmap: Bitmap? = null
    private var subCanvas: Canvas? = null
    private val pendingSubtitleText = AtomicReference<String?>(null)
    @Volatile private var lastRequestedSubtitleText: String = ""
    private var subHasTexture = false
    private val subRect = RectF()
    private val subBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(230, 15, 23, 42) }
    private val subStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f
        color = Color.parseColor("#64748B")
    }
    private val subTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FFFFFF")
        textSize = 40f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }

    // Pre-allocated Paint / RectF objects reused across state-change redraws (zero per-frame allocs).
    private val deckRect = RectF()
    private val deckBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#0F172A") }
    private val deckTilePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#162033") }
    private val deckActiveTilePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#1E293B") }
    private val deckCtaPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#3C8527") }
    private val deckBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f
        color = Color.parseColor("#64748B")
    }
    private val deckWhiteBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f
        color = Color.parseColor("#FFFFFF")
    }
    private val deckDangerAccentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#C4162A") }
    private val deckBadgePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val deckHeaderBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f
        color = Color.parseColor("#334155")
    }
    private val deckGazeBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 4f
        color = Color.parseColor("#4ADE32")
    }
    private val deckHeaderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FFFFFF")
        textSize = 34f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.LEFT
    }
    private val deckHintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#CBD5E1")
        textSize = 34f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.RIGHT
    }
    private val deckTitlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FFFFFF")
        textSize = 34f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private val deckSubPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#CBD5E1")
        textSize = 34f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private val toastRect = RectF()
    private val toastBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#0F172A") }
    private val toastStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f
        color = Color.parseColor("#64748B")
    }
    private val toastAccentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#4ADE32") }
    private val toastTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FFFFFF")
        textSize = 36f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private val deckHitUv = FloatArray(2)
    private val headViewTmp = FloatArray(16)
    private val headPos = FloatArray(3)
    private val headFwd = FloatArray(3)
    private var sphere360Vbo = 0
    private var sphere360VertCount = 0
    private var hemi180Vbo = 0
    private var hemi180VertCount = 0
    private var coasterProgress = 0f
    private var lastFrameNs = System.nanoTime()

    fun setVoxelSandbox(grid: VoxelSandboxGrid) {
        voxelSandbox = grid
    }

    private var surfaceWidth = 1920
    private var surfaceHeight = 1080
    private var startTimeNs = System.nanoTime()

    private val projMatrix = FloatArray(16)
    private val viewMatrix = FloatArray(16)
    private val modelMatrix = FloatArray(16)
    private val mvpMatrix = FloatArray(16)
    private val camPos = FloatArray(3)
    private val camForward = FloatArray(3)

    private var currentScene: WorldGeometry = StereoWorldScene.buildWorld(initialWorldSlug)
    private val pendingWorldSlug = java.util.concurrent.atomic.AtomicReference<String?>(null)
    private val playerBlocks = ConcurrentLinkedQueue<PlayerBlockSpec>()
    private val dissolvedCount = java.util.concurrent.atomic.AtomicInteger(0)

    private var skyProgram = 0
    private var worldProgram = 0
    private var particleProgram = 0
    private var hudProgram = 0
    private var prewarpProgram = 0
    private var cinemaOesProgram = 0
    private var cinemaScreenProgram = 0

    private var skyVbo = 0
    private var staticVbo = 0
    private var staticVertCount = 0
    private var particleVbo = 0
    private var particleCount = 0
    private var dynamicVbos = IntArray(0)
    private var dynamicVertCounts = IntArray(0)
    private val playerBlockVbos = mutableListOf<Pair<Int, Int>>() // vbo to vertCount
    private val playerBlockAnchors = mutableListOf<Triple<Float, Float, Float>>()
    private var hudVbo = 0
    private var cinemaScreenVbo = 0
    private var cinemaScreenVertCount = 0
    private var immersiveFullScreenVbo = 0
    private var immersiveFullScreenVertCount = 0

    // Real-time VR Cinema OES surface & ping-pong RGBA8 history FBOs for motion-compensated interpolation.
    private var videoOesTex = 0
    private var videoSurfaceTex: SurfaceTexture? = null
    private var videoSurface: Surface? = null
    private val videoFrameAvailable = AtomicBoolean(false)
    private val videoStMatrix = FloatArray(16)
    private val videoFbos = IntArray(2)
    private val videoTexs = IntArray(2)
    private var videoCurrIdx = 0
    private var videoFboW = DEFAULT_VIDEO_FBO_W
    private var videoFboH = DEFAULT_VIDEO_FBO_H
    private var glMaxTextureSize = MAX_VIDEO_FBO_W
    private val pendingVideoFboSize = java.util.concurrent.atomic.AtomicReference<Pair<Int, Int>?>(null)
    private var videoFboReady = false
    private var hasValidVideoFrame = false
    private var lastVideoFrameNs = 0L
    private var estVideoIntervalNs = 33_333_333f

    // Offscreen FBO for single-pass CardoO 40mm Brown-Conrady pre-warp & subtle RGB CA.
    private var eyeFbo = 0
    private var eyeColorTex = 0
    private var eyeDepthRbo = 0
    private var eyeFboWidth = 0
    private var eyeFboHeight = 0
    private var fboReady = false

    @Volatile private var fadeStartNs = 0L
    @Volatile private var walkVignetteStartNs = 0L
    @Volatile private var feedbackCueStartNs = 0L
    @Volatile private var feedbackCueRgb = floatArrayOf(0.29f, 0.87f, 0.20f)
    @Volatile private var feedbackCueShape = CardooInputRouter.CUE_SHAPE_RING
    @Volatile var enableOpticalPrewarp: Boolean = true

    data class PlayerBlockSpec(val x: Float, val y: Float, val z: Float, val color: Rgb, val emissive: Float)

    fun requestWorldSwitch(slug: String) {
        if (slug == activeWorldSlug) return
        activeWorldSlug = slug
        imuDriver.setCoasterRideMode(slug == ProceduralCoasterScene.SLUG)
        fadeStartNs = System.nanoTime()
        pendingWorldSlug.set(slug)
    }

    /**
     * Requests a dynamic resize of the Cinema ping-pong video FBOs on the GL thread,
     * preserving Full-SBS 3D resolution (up to 3840x2160) clamped by GL_MAX_TEXTURE_SIZE.
     */
    fun requestVideoFboResize(width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        pendingVideoFboSize.set(width to height)
    }

    private fun buildWorldOrSpecial(slug: String): WorldGeometry = when (slug) {
        ProceduralCoasterScene.SLUG -> ProceduralCoasterScene.buildCoasterWorldGeometry()
        ExperienceCatalog.PLAYER_360_WORLD_SLUG -> StereoWorldScene.buildWorld(CINEMA_WORLD_SLUG)
        else -> StereoWorldScene.buildWorld(slug)
    }

    fun triggerWalkVignettePulse() {
        walkVignetteStartNs = System.nanoTime()
    }

    fun triggerFeedbackCue(kind: CardooInputRouter.FeedbackCueKind) {
        feedbackCueRgb = when (kind) {
            CardooInputRouter.FeedbackCueKind.MODE_SWITCH,
            CardooInputRouter.FeedbackCueKind.CINEMA_FULL_3D,
            CardooInputRouter.FeedbackCueKind.SEEK_FORWARD,
            CardooInputRouter.FeedbackCueKind.RESUME,
            -> floatArrayOf(0.29f, 0.87f, 0.20f)
            CardooInputRouter.FeedbackCueKind.CINEMA_HALL,
            CardooInputRouter.FeedbackCueKind.RECENTER,
            CardooInputRouter.FeedbackCueKind.SEEK_BACKWARD,
            -> floatArrayOf(0.32f, 0.78f, 0.74f)
            CardooInputRouter.FeedbackCueKind.STEREO_CYCLE,
            CardooInputRouter.FeedbackCueKind.TOOL_CYCLE,
            CardooInputRouter.FeedbackCueKind.PLAY_PAUSE,
            -> floatArrayOf(0.80f, 0.84f, 0.88f)
        }
        feedbackCueShape = CardooInputRouter.feedbackCueShape(kind)
        feedbackCueStartNs = System.nanoTime()
    }

    fun placeBlockInFront(isBeacon: Boolean) {
        val dist = 4.6f
        val x = camPos[0] + camForward[0] * dist
        val y = (camPos[1] + camForward[1] * dist).coerceIn(0.6f, 5.2f)
        val z = camPos[2] + camForward[2] * dist
        val color = if (isBeacon) Rgb(0.29f, 0.87f, 0.20f) else Rgb(0.62f, 0.66f, 0.72f)
        playerBlocks.add(PlayerBlockSpec(x, y, z, color, if (isBeacon) 1.0f else 0.08f))
    }

    fun tryTapGazeSprite(): Boolean {
        val idx = gazingSpriteIndex
        if (idx < 0) return false
        val target = currentScene.spriteTargets.firstOrNull { it.index == idx && !it.dissolved } ?: return false
        target.dissolved = true
        val total = dissolvedCount.incrementAndGet()
        onSpriteDissolved?.invoke(total)
        return true
    }

    fun resetDissolvedSprites() {
        dissolvedCount.set(0)
        currentScene.spriteTargets.forEach { it.dissolved = false }
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glDisable(GLES30.GL_CULL_FACE)

        skyProgram = buildProgram(SKY_VERT, SKY_FRAG)
        worldProgram = buildProgram(WORLD_VERT, WORLD_FRAG)
        particleProgram = buildProgram(PARTICLE_VERT, PARTICLE_FRAG)
        hudProgram = buildProgram(HUD_VERT, HUD_FRAG)
        prewarpProgram = buildProgram(HUD_VERT, PREWARP_FRAG)
        cinemaOesProgram = buildProgram(CINEMA_OES_VERT, CINEMA_OES_FRAG)
        cinemaScreenProgram = buildProgram(CINEMA_SCREEN_VERT, CINEMA_SCREEN_FRAG)
        deckProgram = buildProgram(DECK_VERT, DECK_FRAG)
        val (gMajor, gMinor) = CvrpPacketCodec.parseGlesVersion(GLES30.glGetString(GLES30.GL_VERSION))
        glEsMajor = gMajor
        glEsMinor = gMinor

        skyVbo = uploadFloatArray(floatArrayOf(-1f, -1f, 3f, -1f, -1f, 3f))
        hudVbo = uploadFloatArray(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, -1f, 1f, 1f, -1f, 1f))
        val screenVerts = buildCurvedCinemaScreenMesh(fullscreen = false)
        cinemaScreenVbo = uploadFloatArray(screenVerts)
        cinemaScreenVertCount = screenVerts.size / 5
        val fullScreenVerts = buildCurvedCinemaScreenMesh(fullscreen = true)
        immersiveFullScreenVbo = uploadFloatArray(fullScreenVerts)
        immersiveFullScreenVertCount = fullScreenVerts.size / 5
        val sphereVerts = buildSphereMesh(32, 16, fullSphere = true)
        sphere360Vbo = uploadFloatArray(sphereVerts)
        sphere360VertCount = sphereVerts.size / 5
        val hemiVerts = buildSphereMesh(24, 16, fullSphere = false)
        hemi180Vbo = uploadFloatArray(hemiVerts)
        hemi180VertCount = hemiVerts.size / 5
        val hiVerts = StereoWorldScene.buildPlayerBlockMesh(Rgb(0.29f, 0.87f, 0.20f), 0.95f, size = 1.06f)
        highlightCubeVbo = uploadFloatArray(hiVerts)
        highlightCubeVertCount = hiVerts.size / StereoWorldScene.FLOATS_PER_VERTEX
        setupDeckAndToastResources()
        val maxTexBuf = IntArray(1)
        GLES30.glGetIntegerv(GLES30.GL_MAX_TEXTURE_SIZE, maxTexBuf, 0)
        if (maxTexBuf[0] > 0) {
            glMaxTextureSize = maxTexBuf[0]
        }
        setupRemotePlayPipeline()
        val initialReq = pendingVideoFboSize.getAndSet(null)
        val (initW, initH) = clampVideoFboDimensions(
            initialReq?.first ?: videoFboW,
            initialReq?.second ?: videoFboH,
            glMaxTextureSize,
        )
        setupVideoFbosWithFallback(initW, initH)
        setupCinemaSurface()
        uploadSceneBuffers(currentScene)
        startTimeNs = System.nanoTime()
        lastFrameNs = startTimeNs
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        surfaceWidth = width.coerceAtLeast(1)
        surfaceHeight = height.coerceAtLeast(1)
        setupEyeFbo(surfaceWidth / 2, surfaceHeight)
    }

    override fun onDrawFrame(gl: GL10?) {
        val nextSlug = pendingWorldSlug.getAndSet(null)
        if (nextSlug != null) {
            releaseSceneBuffers()
            currentScene = buildWorldOrSpecial(nextSlug)
            uploadSceneBuffers(currentScene)
        }
        drainPendingPlayerBlocks()

        val nowNs = System.nanoTime()
        val dtS = ((nowNs - lastFrameNs) / 1_000_000_000.0f).coerceIn(0f, 0.08f)
        lastFrameNs = nowNs
        val timeS = (nowNs - startTimeNs) / 1_000_000_000.0f
        if (activeWorldSlug == ProceduralCoasterScene.SLUG) {
            val pose = ProceduralCoasterScene.sampleTrack(coasterProgress)
            coasterProgress = (coasterProgress + pose.speed * dtS) % 1f
        }
        pendingVideoFboSize.getAndSet(null)?.let { (reqW, reqH) ->
            val (targetW, targetH) = clampVideoFboDimensions(reqW, reqH, glMaxTextureSize)
            if (targetW != videoFboW || targetH != videoFboH || !videoFboReady) {
                setupVideoFbosWithFallback(targetW, targetH)
                videoSurfaceTex?.setDefaultBufferSize(videoFboW, videoFboH)
                hasValidVideoFrame = false
                lastVideoFrameNs = 0L
            }
        }
        if ((activeWorldSlug == CINEMA_WORLD_SLUG || activeWorldSlug == ExperienceCatalog.PLAYER_360_WORLD_SLUG) &&
            videoFrameAvailable.getAndSet(false)
        ) {
            captureVideoFrameToFbo(nowNs)
        }
        if (remotePlayActive) {
            processRemotePlayFrame(nowNs)
        }
        if (activeWorldSlug == StereoWorldScene.VOXEL_BASTION_SLUG) {
            voxelSandbox?.let { grid ->
                if (grid.dirty || voxelVbo == 0) {
                    if (voxelVbo != 0) GLES30.glDeleteBuffers(1, intArrayOf(voxelVbo), 0)
                    val mesh = grid.buildCulledMesh()
                    voxelVbo = if (mesh.isNotEmpty()) uploadFloatArray(mesh) else 0
                    voxelVertCount = mesh.size / StereoWorldScene.FLOATS_PER_VERTEX
                }
            }
        }
        val frameBlend = computeVideoFrameBlend(nowNs)
        val fadeFrac = computeWorldFade(nowNs)
        val walkVig = computeWalkVignette(nowNs)
        updateHeadGesturesAndDeckState(nowNs, timeS)
        val theme = currentScene.theme
        GLES30.glViewport(0, 0, surfaceWidth, surfaceHeight)
        GLES30.glClearColor(theme.fogColor.r, theme.fogColor.g, theme.fogColor.b, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)

        if (vrStereoMode) {
            val (leftVp, rightVp) = KidIpdController.computeViewports(surfaceWidth, surfaceHeight, septumGuardPx = 6)
            val halfIpdM = kidIpdMm * 0.0005f * 2.2f
            if (enableOpticalPrewarp && fboReady && eyeFbo != 0) {
                renderPrewarpedEye(leftVp.x, leftVp.y, leftVp.width, leftVp.height, -halfIpdM, timeS, walkVig, frameBlend)
                renderPrewarpedEye(rightVp.x, rightVp.y, rightVp.width, rightVp.height, +halfIpdM, timeS, walkVig, frameBlend)
            } else {
                renderEye(leftVp.x, leftVp.y, leftVp.width, leftVp.height, -halfIpdM, timeS, showReticle = true, frameBlend = frameBlend)
                renderEye(rightVp.x, rightVp.y, rightVp.width, rightVp.height, +halfIpdM, timeS, showReticle = true, frameBlend = frameBlend)
            }
            drawSeptumDivider(leftVp.width, rightVp.x)
        } else {
            renderEye(0, 0, surfaceWidth, surfaceHeight, 0f, timeS, showReticle = false, frameBlend = frameBlend)
        }

        if (fadeFrac > 0.005f) {
            drawFadeOverlay(fadeFrac)
        }
    }

    private fun computeWorldFade(nowNs: Long): Float {
        if (fadeStartNs == 0L) return 0f
        val elapsedMs = (nowNs - fadeStartNs) / 1_000_000f
        if (elapsedMs >= WORLD_FADE_MS) return 0f
        return (1f - elapsedMs / WORLD_FADE_MS).coerceIn(0f, 1f)
    }

    private fun computeWalkVignette(nowNs: Long): Float {
        if (walkVignetteStartNs == 0L) return 0f
        val elapsedMs = (nowNs - walkVignetteStartNs) / 1_000_000f
        if (elapsedMs >= WALK_VIGNETTE_MS) return 0f
        val p = elapsedMs / WALK_VIGNETTE_MS
        return (sin(p * Math.PI).toFloat() * 0.55f).coerceIn(0f, 0.55f)
    }

    private fun computeFeedbackCueAlpha(nowNs: Long): Float {
        if (feedbackCueStartNs == 0L) return 0f
        val elapsedMs = (nowNs - feedbackCueStartNs) / 1_000_000L
        return CardooInputRouter.computeFeedbackCueAlpha(elapsedMs)
    }

    private fun setupEyeFbo(eyeW: Int, eyeH: Int) {
        releaseEyeFbo()
        val w = eyeW.coerceIn(64, 1920)
        val h = eyeH.coerceIn(64, 1920)
        val fbos = IntArray(1)
        val texs = IntArray(1)
        val rbos = IntArray(1)
        GLES30.glGenFramebuffers(1, fbos, 0)
        GLES30.glGenTextures(1, texs, 0)
        GLES30.glGenRenderbuffers(1, rbos, 0)
        eyeFbo = fbos[0]
        eyeColorTex = texs[0]
        eyeDepthRbo = rbos[0]

        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, eyeColorTex)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA, w, h, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        GLES30.glBindRenderbuffer(GLES30.GL_RENDERBUFFER, eyeDepthRbo)
        GLES30.glRenderbufferStorage(GLES30.GL_RENDERBUFFER, GLES30.GL_DEPTH_COMPONENT16, w, h)

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, eyeFbo)
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, eyeColorTex, 0)
        GLES30.glFramebufferRenderbuffer(GLES30.GL_FRAMEBUFFER, GLES30.GL_DEPTH_ATTACHMENT, GLES30.GL_RENDERBUFFER, eyeDepthRbo)
        val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        if (status == GLES30.GL_FRAMEBUFFER_COMPLETE) {
            eyeFboWidth = w
            eyeFboHeight = h
            fboReady = true
        } else {
            releaseEyeFbo()
        }
    }

    private fun releaseEyeFbo() {
        fboReady = false
        if (eyeFbo != 0) GLES30.glDeleteFramebuffers(1, intArrayOf(eyeFbo), 0)
        if (eyeColorTex != 0) GLES30.glDeleteTextures(1, intArrayOf(eyeColorTex), 0)
        if (eyeDepthRbo != 0) GLES30.glDeleteRenderbuffers(1, intArrayOf(eyeDepthRbo), 0)
        eyeFbo = 0
        eyeColorTex = 0
        eyeDepthRbo = 0
    }

    private fun renderPrewarpedEye(
        vx: Int,
        vy: Int,
        vw: Int,
        vh: Int,
        eyeOffsetM: Float,
        timeS: Float,
        walkVig: Float,
        frameBlend: Float,
    ) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, eyeFbo)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
        renderEye(0, 0, eyeFboWidth, eyeFboHeight, eyeOffsetM, timeS, showReticle = true, frameBlend = frameBlend)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)

        GLES30.glViewport(vx, vy, vw, vh)
        GLES30.glEnable(GLES30.GL_SCISSOR_TEST)
        GLES30.glScissor(vx, vy, vw, vh)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glUseProgram(prewarpProgram)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, eyeColorTex)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(prewarpProgram, "uEyeTex"), 0)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(prewarpProgram, "uVignetteBoost"), 0.25f + walkVig)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, hudVbo)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 8, 0)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 6)
        GLES30.glDisableVertexAttribArray(0)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
    }

    private fun drawFadeOverlay(alpha: Float) {
        GLES30.glViewport(0, 0, surfaceWidth, surfaceHeight)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glUseProgram(hudProgram)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(hudProgram, "uMode"), 1)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(hudProgram, "uHot"), alpha)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, hudVbo)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 8, 0)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 6)
        GLES30.glDisableVertexAttribArray(0)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
    }

    private fun renderEye(
        vx: Int,
        vy: Int,
        vw: Int,
        vh: Int,
        eyeOffsetM: Float,
        timeS: Float,
        showReticle: Boolean,
        frameBlend: Float,
    ) {
        val theme = currentScene.theme
        val (hx, hy, hz) = theme.cameraHome
        GLES30.glViewport(vx, vy, vw, vh)
        GLES30.glEnable(GLES30.GL_SCISSOR_TEST)
        GLES30.glScissor(vx, vy, vw, vh)

        if (activeWorldSlug == ProceduralCoasterScene.SLUG) {
            val pose = ProceduralCoasterScene.sampleTrack(coasterProgress)
            imuDriver.computeCoasterViewMatrix(viewMatrix, camPos, camForward, pose, eyeOffsetM)
        } else if (activeWorldSlug == ExperienceCatalog.PLAYER_360_WORLD_SLUG) {
            imuDriver.computeViewMatrix(viewMatrix, camPos, camForward, 0f, 0f, 0f, eyeOffsetM, timeS)
        } else {
            imuDriver.computeViewMatrix(viewMatrix, camPos, camForward, hx, hy, hz, eyeOffsetM, timeS)
        }
        val aspect = vw.toFloat() / vh.coerceAtLeast(1).toFloat()
        val fovDeg = if (vrStereoMode) 76f else 66f
        Matrix.perspectiveM(projMatrix, 0, fovDeg, aspect, 0.15f, 180f)

        // Dedicated Remote Play 4K SGSR v1 OES + Panini 180/360 Horizon Arena pass.
        if (remotePlayActive && remotePlayPaniniProgram != 0 && remotePlayUpscaledTex != 0) {
            drawRemotePlayEye(eyeOffsetM)
            if (diegeticMenuOpen) drawControlDeck()
            if (showReticle) {
                drawFloatingToast(aspect, fovDeg, eyeOffsetM)
                drawEyeOverlay(gazeHot = diegeticMenuOpen && gazedDeckTile >= 0)
                if (gazeRecenterProgress > 0.001f) drawGazeRecenterRing(gazeRecenterProgress, aspect)
                val cueAlpha = computeFeedbackCueAlpha(System.nanoTime())
                if (cueAlpha > 0.005f) drawPeripheralCue(cueAlpha)
            }
            GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
            return
        }

        // Dedicated 360/VR180 spherical playback skips theater geometry entirely for max immersion & FPS.
        if (activeWorldSlug == ExperienceCatalog.PLAYER_360_WORLD_SLUG) {
            drawSphericalExperience(eyeOffsetM, timeS, frameBlend)
            drawSubtitleQuad(aspect, fovDeg, eyeOffsetM)
            if (diegeticMenuOpen) drawControlDeck()
            if (showReticle) {
                drawFloatingToast(aspect, fovDeg, eyeOffsetM)
                drawEyeOverlay(gazeHot = diegeticMenuOpen && gazedDeckTile >= 0)
                if (gazeRecenterProgress > 0.001f) drawGazeRecenterRing(gazeRecenterProgress, aspect)
                val cueAlpha = computeFeedbackCueAlpha(System.nanoTime())
                if (cueAlpha > 0.005f) drawPeripheralCue(cueAlpha)
            }
            GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
            return
        }

        // Immersive Full-Screen 3D Movie Mode: hides Cinema Hall geometry and fills full stereo FOV.
        if (currentScene.theme.slug == CINEMA_WORLD_SLUG && cinemaImmersiveFullscreen &&
            immersiveFullScreenVbo != 0 && immersiveFullScreenVertCount > 0
        ) {
            GLES30.glClearColor(0f, 0f, 0f, 1f)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
            GLES30.glDisable(GLES30.GL_DEPTH_TEST)
            drawCinemaScreen(eyeOffsetM, timeS, frameBlend, fullscreen = true)
            GLES30.glEnable(GLES30.GL_DEPTH_TEST)
            drawSubtitleQuad(aspect, fovDeg, eyeOffsetM)
            if (diegeticMenuOpen) drawControlDeck()
            if (showReticle) {
                drawFloatingToast(aspect, fovDeg, eyeOffsetM)
                drawEyeOverlay(gazeHot = diegeticMenuOpen && gazedDeckTile >= 0)
                if (gazeRecenterProgress > 0.001f) drawGazeRecenterRing(gazeRecenterProgress, aspect)
                val cueAlpha = computeFeedbackCueAlpha(System.nanoTime())
                if (cueAlpha > 0.005f) drawPeripheralCue(cueAlpha)
            }
            GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
            return
        }

        // 1. Procedural Sky Dome (full screen behind geometry)
        GLES30.glDepthMask(false)
        GLES30.glUseProgram(skyProgram)
        GLES30.glUniform3f(GLES30.glGetUniformLocation(skyProgram, "uSkyTop"), theme.skyTop.r, theme.skyTop.g, theme.skyTop.b)
        GLES30.glUniform3f(GLES30.glGetUniformLocation(skyProgram, "uSkyMid"), theme.skyMid.r, theme.skyMid.g, theme.skyMid.b)
        GLES30.glUniform3f(GLES30.glGetUniformLocation(skyProgram, "uSkyHorizon"), theme.skyHorizon.r, theme.skyHorizon.g, theme.skyHorizon.b)
        GLES30.glUniform3f(GLES30.glGetUniformLocation(skyProgram, "uSunDir"), theme.sunDir.first, theme.sunDir.second, theme.sunDir.third)
        GLES30.glUniform3f(GLES30.glGetUniformLocation(skyProgram, "uSunColor"), theme.sunColor.r, theme.sunColor.g, theme.sunColor.b)
        GLES30.glUniform3f(GLES30.glGetUniformLocation(skyProgram, "uCamForward"), camForward[0], camForward[1], camForward[2])
        GLES30.glUniform1f(GLES30.glGetUniformLocation(skyProgram, "uTime"), timeS)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(skyProgram, "uMood"), theme.skyMood.ordinal)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, skyVbo)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 8, 0)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        GLES30.glDisableVertexAttribArray(0)
        GLES30.glDepthMask(true)

        // 2. Stylized Lit Low-Poly / Voxel Geometry
        GLES30.glUseProgram(worldProgram)
        val sunLen = sqrt(theme.sunDir.first * theme.sunDir.first + theme.sunDir.second * theme.sunDir.second + theme.sunDir.third * theme.sunDir.third).coerceAtLeast(1e-4f)
        GLES30.glUniform3f(GLES30.glGetUniformLocation(worldProgram, "uSunDir"), theme.sunDir.first / sunLen, theme.sunDir.second / sunLen, theme.sunDir.third / sunLen)
        GLES30.glUniform3f(GLES30.glGetUniformLocation(worldProgram, "uSunColor"), theme.sunColor.r, theme.sunColor.g, theme.sunColor.b)
        GLES30.glUniform3f(GLES30.glGetUniformLocation(worldProgram, "uSkyAmbient"), theme.skyMid.r * 0.65f + 0.25f, theme.skyMid.g * 0.65f + 0.25f, theme.skyMid.b * 0.65f + 0.25f)
        GLES30.glUniform3f(GLES30.glGetUniformLocation(worldProgram, "uGroundBounce"), theme.groundBounce.r, theme.groundBounce.g, theme.groundBounce.b)
        GLES30.glUniform3f(GLES30.glGetUniformLocation(worldProgram, "uFogColor"), theme.fogColor.r, theme.fogColor.g, theme.fogColor.b)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(worldProgram, "uFogDensity"), theme.fogDensity)
        GLES30.glUniform3f(GLES30.glGetUniformLocation(worldProgram, "uCamPos"), camPos[0], camPos[1], camPos[2])
        val screenBounce = if (currentScene.theme.slug == CINEMA_WORLD_SLUG && !cinemaImmersiveFullscreen) {
            0.38f + 0.14f * sin(timeS * 1.8f)
        } else {
            0.0f
        }
        GLES30.glUniform1f(GLES30.glGetUniformLocation(worldProgram, "uScreenBounce"), screenBounce)
        val mvpLoc = GLES30.glGetUniformLocation(worldProgram, "uMvp")
        val modelLoc = GLES30.glGetUniformLocation(worldProgram, "uModel")
        val pulseLoc = GLES30.glGetUniformLocation(worldProgram, "uPulse")

        // Static world geometry
        Matrix.setIdentityM(modelMatrix, 0)
        Matrix.multiplyMM(mvpMatrix, 0, viewMatrix, 0, modelMatrix, 0)
        Matrix.multiplyMM(mvpMatrix, 0, projMatrix, 0, mvpMatrix, 0)
        GLES30.glUniformMatrix4fv(mvpLoc, 1, false, mvpMatrix, 0)
        GLES30.glUniformMatrix4fv(modelLoc, 1, false, modelMatrix, 0)
        GLES30.glUniform1f(pulseLoc, 0.85f + 0.15f * sin(timeS * 2.2f))
        drawWorldVbo(staticVbo, staticVertCount)

        // Animated dynamic props & Shadow Sprites
        var hoveredSprite = -1
        for (i in currentScene.dynamicProps.indices) {
            val prop = currentScene.dynamicProps[i]
            val target = if (prop.spriteIndex >= 0) {
                currentScene.spriteTargets.firstOrNull { it.index == prop.spriteIndex }
            } else {
                null
            }
            if (target?.dissolved == true) continue

            Matrix.setIdentityM(modelMatrix, 0)
            var tx = prop.anchorX
            var ty = prop.anchorY
            var tz = prop.anchorZ
            when (prop.motion) {
                DynamicMotion.SPIN_AND_BOB -> {
                    ty += sin(timeS * prop.speed + prop.phase) * prop.radius
                    Matrix.translateM(modelMatrix, 0, tx, ty, tz)
                    Matrix.rotateM(modelMatrix, 0, timeS * 52f * prop.speed + prop.phase * 57f, 0f, 1f, 0f)
                }
                DynamicMotion.ORBIT_Y -> {
                    val ang = timeS * prop.speed + prop.phase
                    tx += cos(ang) * prop.radius
                    tz += sin(ang) * prop.radius
                    Matrix.translateM(modelMatrix, 0, tx, ty, tz)
                    Matrix.rotateM(modelMatrix, 0, -(ang * 57.3f), 0f, 1f, 0f)
                }
                DynamicMotion.SWAY_X -> {
                    tx += sin(timeS * prop.speed + prop.phase) * prop.radius
                    Matrix.translateM(modelMatrix, 0, tx, ty, tz)
                }
                DynamicMotion.DRIFT_CLOUD -> {
                    val cycle = ((timeS * prop.speed + prop.phase) % prop.radius) - prop.radius * 0.5f
                    tx += cycle
                    Matrix.translateM(modelMatrix, 0, tx, ty, tz)
                }
                DynamicMotion.FLOAT_UP_LOOP -> {
                    val lift = ((timeS * prop.speed + prop.phase) % prop.radius)
                    tx += sin(timeS * 0.8f + prop.phase) * 0.45f
                    ty += lift
                    Matrix.translateM(modelMatrix, 0, tx, ty, tz)
                }
                DynamicMotion.SHADOW_SPRITE -> {
                    val ang = timeS * prop.speed + prop.phase
                    tx += cos(ang) * prop.radius
                    tz += sin(ang) * prop.radius
                    ty += sin(timeS * 2.1f + prop.phase) * 0.35f
                    target?.let { it.x = tx; it.y = ty; it.z = tz }
                    Matrix.translateM(modelMatrix, 0, tx, ty, tz)
                    Matrix.rotateM(modelMatrix, 0, -(ang * 57.3f) + 90f, 0f, 1f, 0f)
                }
                DynamicMotion.SPIN_Z -> {
                    Matrix.translateM(modelMatrix, 0, tx, ty, tz)
                    Matrix.rotateM(modelMatrix, 0, timeS * 48f * prop.speed + prop.phase * 57f, 0f, 0f, 1f)
                }
            }
            Matrix.multiplyMM(mvpMatrix, 0, viewMatrix, 0, modelMatrix, 0)
            Matrix.multiplyMM(mvpMatrix, 0, projMatrix, 0, mvpMatrix, 0)
            GLES30.glUniformMatrix4fv(mvpLoc, 1, false, mvpMatrix, 0)
            GLES30.glUniformMatrix4fv(modelLoc, 1, false, modelMatrix, 0)
            GLES30.glUniform1f(pulseLoc, 0.78f + 0.35f * sin(timeS * 3.1f + prop.phase))
            drawWorldVbo(dynamicVbos[i], dynamicVertCounts[i])
        }

        if (currentScene.spriteTargets.isNotEmpty() && eyeOffsetM <= 0f) {
            hoveredSprite = StereoWorldScene.findGazedSpriteIndex(camPos, camForward, currentScene.spriteTargets)
            gazingSpriteIndex = hoveredSprite
        }

        // Dynamic interactive voxel sandbox blocks in Voxel Bastion
        if (activeWorldSlug == StereoWorldScene.VOXEL_BASTION_SLUG && voxelVbo != 0 && voxelVertCount > 0) {
            Matrix.setIdentityM(modelMatrix, 0)
            Matrix.multiplyMM(mvpMatrix, 0, viewMatrix, 0, modelMatrix, 0)
            Matrix.multiplyMM(mvpMatrix, 0, projMatrix, 0, mvpMatrix, 0)
            GLES30.glUniformMatrix4fv(mvpLoc, 1, false, mvpMatrix, 0)
            GLES30.glUniformMatrix4fv(modelLoc, 1, false, modelMatrix, 0)
            drawWorldVbo(voxelVbo, voxelVertCount)
            if (eyeOffsetM <= 0f) {
                gazedVoxelHit = voxelSandbox?.raycast(
                    camPos[0], camPos[1], camPos[2],
                    camForward[0], camForward[1], camForward[2],
                    maxDist = 16f,
                )
            }
            gazedVoxelHit?.let { hit ->
                if (highlightCubeVbo != 0 && highlightCubeVertCount > 0) {
                    Matrix.setIdentityM(modelMatrix, 0)
                    Matrix.translateM(modelMatrix, 0, hit.blockX + 0.5f, hit.blockY + 0.5f, hit.blockZ + 0.5f)
                    Matrix.multiplyMM(mvpMatrix, 0, viewMatrix, 0, modelMatrix, 0)
                    Matrix.multiplyMM(mvpMatrix, 0, projMatrix, 0, mvpMatrix, 0)
                    GLES30.glUniformMatrix4fv(mvpLoc, 1, false, mvpMatrix, 0)
                    GLES30.glUniformMatrix4fv(modelLoc, 1, false, modelMatrix, 0)
                    GLES30.glUniform1f(pulseLoc, 0.45f + 0.25f * sin(timeS * 5f))
                    drawWorldVbo(highlightCubeVbo, highlightCubeVertCount)
                }
            }
        } else if (eyeOffsetM <= 0f) {
            gazedVoxelHit = null
        }

        // Player-placed Voxel Bastion walls / beacons
        for (i in playerBlockVbos.indices) {
            val (vbo, vCount) = playerBlockVbos[i]
            val anchor = playerBlockAnchors[i]
            Matrix.setIdentityM(modelMatrix, 0)
            Matrix.translateM(modelMatrix, 0, anchor.first, anchor.second, anchor.third)
            Matrix.multiplyMM(mvpMatrix, 0, viewMatrix, 0, modelMatrix, 0)
            Matrix.multiplyMM(mvpMatrix, 0, projMatrix, 0, mvpMatrix, 0)
            GLES30.glUniformMatrix4fv(mvpLoc, 1, false, mvpMatrix, 0)
            GLES30.glUniformMatrix4fv(modelLoc, 1, false, modelMatrix, 0)
            drawWorldVbo(vbo, vCount)
        }

        // 2b. Live curved VR Cinema Screen (2D->3D DIBR / Full-SBS, SGSR v1 super-res, optical-flow frame filling)
        if (currentScene.theme.slug == CINEMA_WORLD_SLUG && cinemaScreenVbo != 0 && cinemaScreenVertCount > 0) {
            drawCinemaScreen(eyeOffsetM, timeS, frameBlend)
        }

        // 3. Soft glowing particle field (fireflies / bubbles / snow / embers / blossoms / stars)
        if (particleCount > 0) {
            GLES30.glDepthMask(false)
            GLES30.glUseProgram(particleProgram)
            Matrix.multiplyMM(mvpMatrix, 0, projMatrix, 0, viewMatrix, 0)
            GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(particleProgram, "uMvp"), 1, false, mvpMatrix, 0)
            GLES30.glUniform1f(GLES30.glGetUniformLocation(particleProgram, "uTime"), timeS)
            GLES30.glUniform1i(GLES30.glGetUniformLocation(particleProgram, "uMood"), theme.skyMood.ordinal)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, particleVbo)
            val stride = StereoWorldScene.FLOATS_PER_PARTICLE * 4
            GLES30.glEnableVertexAttribArray(0)
            GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, stride, 0)
            GLES30.glEnableVertexAttribArray(1)
            GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, stride, 12)
            GLES30.glEnableVertexAttribArray(2)
            GLES30.glVertexAttribPointer(2, 3, GLES30.GL_FLOAT, false, stride, 20)
            GLES30.glDrawArrays(GLES30.GL_POINTS, 0, particleCount)
            GLES30.glDisableVertexAttribArray(0)
            GLES30.glDisableVertexAttribArray(1)
            GLES30.glDisableVertexAttribArray(2)
            GLES30.glDepthMask(true)
        }

        // 3b. Curved 1024x512 Canvas-textured 3D Stereo Control Deck (zero per-frame allocs)
        if (currentScene.theme.slug == CINEMA_WORLD_SLUG) {
            drawSubtitleQuad(aspect, fovDeg, eyeOffsetM)
        }
        if (diegeticMenuOpen) {
            drawControlDeck()
        }

        // 4. Optional VR vignette + subtle gaze reticle + floating 3D toast + transient cue per eye
        if (showReticle) {
            drawFloatingToast(aspect, fovDeg, eyeOffsetM)
            drawEyeOverlay(gazeHot = gazingSpriteIndex >= 0 || gazedVoxelHit != null || (diegeticMenuOpen && gazedDeckTile >= 0))
            if (gazeRecenterProgress > 0.001f) drawGazeRecenterRing(gazeRecenterProgress, aspect)
            val cueAlpha = computeFeedbackCueAlpha(System.nanoTime())
            if (cueAlpha > 0.005f) drawPeripheralCue(cueAlpha)
        }
        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
    }

    private fun loadShaderAssetOrFallback(assetPath: String, fallback: String): String {
        val raw = try {
            assetManager?.open(assetPath)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
        } catch (_: Throwable) {
            null
        } ?: fallback
        return CvrpPacketCodec.adaptShaderVersion(raw, glEsMajor, glEsMinor)
    }

    private fun setupRemotePlayPipeline() {
        remotePlaySurface?.release()
        remotePlaySurfaceTex?.release()
        if (remotePlayOesTex != 0) GLES30.glDeleteTextures(1, intArrayOf(remotePlayOesTex), 0)
        if (remotePlayDepthTex != 0) GLES30.glDeleteTextures(1, intArrayOf(remotePlayDepthTex), 0)
        if (remotePlayUpscaledTex != 0) GLES30.glDeleteTextures(1, intArrayOf(remotePlayUpscaledTex), 0)
        if (remotePlayUpscaledFbo != 0) GLES30.glDeleteFramebuffers(1, intArrayOf(remotePlayUpscaledFbo), 0)
        if (remotePlaySgsrProgram != 0) GLES30.glDeleteProgram(remotePlaySgsrProgram)
        if (remotePlayPaniniProgram != 0) GLES30.glDeleteProgram(remotePlayPaniniProgram)
        remotePlaySgsrProgram = 0
        remotePlayPaniniProgram = 0

        val sgsrVert = CvrpPacketCodec.adaptShaderVersion(CINEMA_OES_VERT, glEsMajor, glEsMinor)
        val sgsrFrag = loadShaderAssetOrFallback("shaders/sgsr_v1_oes_4k.frag", FALLBACK_REMOTE_PLAY_OES_FRAG)
        val paniniVert = CvrpPacketCodec.adaptShaderVersion(HUD_VERT, glEsMajor, glEsMinor)
        val paniniFrag = loadShaderAssetOrFallback("shaders/panini_180_arena.frag", FALLBACK_PANINI_FRAG)
        remotePlaySgsrProgram = buildProgram(sgsrVert, sgsrFrag)
        remotePlayPaniniProgram = buildProgram(paniniVert, paniniFrag)

        val texIds = IntArray(3)
        GLES30.glGenTextures(3, texIds, 0)
        remotePlayOesTex = texIds[0]
        remotePlayDepthTex = texIds[1]
        remotePlayUpscaledTex = texIds[2]

        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, remotePlayOesTex)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        val neutralDepth = ByteBuffer.allocateDirect(4).put(byteArrayOf(128.toByte(), 128.toByte(), 128.toByte(), 128.toByte())).apply { position(0) }
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, remotePlayDepthTex)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_R8, 2, 2, 0, GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE, neutralDepth)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 4)

        var upW = minOf(MAX_VIDEO_FBO_W, glMaxTextureSize)
        var upH = minOf(MAX_VIDEO_FBO_H, glMaxTextureSize)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, remotePlayUpscaledTex)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA, upW, upH, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)

        val fbos = IntArray(1)
        GLES30.glGenFramebuffers(1, fbos, 0)
        remotePlayUpscaledFbo = fbos[0]
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, remotePlayUpscaledFbo)
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, remotePlayUpscaledTex, 0)
        if (GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) != GLES30.GL_FRAMEBUFFER_COMPLETE) {
            upW = minOf(1920, glMaxTextureSize)
            upH = minOf(1080, glMaxTextureSize)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, remotePlayUpscaledTex)
            GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA, upW, upH, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)
            GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, remotePlayUpscaledTex, 0)
            if (GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) != GLES30.GL_FRAMEBUFFER_COMPLETE) {
                GLES30.glDeleteFramebuffers(1, intArrayOf(remotePlayUpscaledFbo), 0)
                remotePlayUpscaledFbo = 0
                upW = 0
                upH = 0
            }
        }
        remotePlayUpscaledW = upW
        remotePlayUpscaledH = upH
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)

        val st = SurfaceTexture(remotePlayOesTex).apply {
            setDefaultBufferSize(1920, 1080)
            setOnFrameAvailableListener { remotePlayFrameAvailable.set(true) }
        }
        val surf = Surface(st)
        remotePlaySurfaceTex = st
        remotePlaySurface = surf
        onRemotePlaySurfaceReady?.invoke(surf)
        onRemotePlaySurfaceTextureReady?.invoke(st)
    }

    private fun processRemotePlayFrame(nowNs: Long) {
        if (remotePlayActiveStartNs == 0L) {
            remotePlayActiveStartNs = nowNs
        }
        remotePlayPendingDepth.getAndSet(null)?.let { (bytes, w, h) ->
            val buf = ByteBuffer.allocateDirect(bytes.size).put(bytes).apply { position(0) }
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, remotePlayDepthTex)
            GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
            GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_R8, w, h, 0, GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE, buf)
            GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 4)
        }
        if (!remotePlayFrameAvailable.getAndSet(false)) {
            // Wall-clock stall guard (refresh-rate independent): only feed blackout detector after >= 3.0s
            // of zero decoded frames, throttled to ~15 Hz so 90/120Hz panels or brief pauses never false-trigger.
            val lastActivityNs = maxOf(remotePlayActiveStartNs, remotePlayLastFrameNs)
            if (nowNs - lastActivityNs >= 3_000_000_000L && nowNs - remotePlayLastStallProbeNs >= 66_000_000L) {
                remotePlayLastStallProbeNs = nowNs
                reportRemotePlayFrameLumaVariance(0f)
            }
            return
        }
        val st = remotePlaySurfaceTex ?: return
        try {
            st.updateTexImage()
            st.getTransformMatrix(remotePlayStMatrix)
        } catch (_: Throwable) {
            return
        }
        remotePlayLastFrameNs = nowNs
        remotePlayLastStallProbeNs = nowNs
        remotePlayDecodedFrameCount++
        remotePlayFpsWindowFrames++
        if (remotePlayFpsWindowStartNs == 0L) {
            remotePlayFpsWindowStartNs = nowNs
        } else {
            val elapsedNs = nowNs - remotePlayFpsWindowStartNs
            if (elapsedNs >= 500_000_000L) {
                remotePlayFps = (remotePlayFpsWindowFrames * 1_000_000_000f) / elapsedNs.toFloat()
                remotePlayFpsWindowFrames = 0L
                remotePlayFpsWindowStartNs = nowNs
            }
        }
        if (remotePlayUpscaledFbo == 0 || remotePlaySgsrProgram == 0 || remotePlayUpscaledW <= 0 || remotePlayUpscaledH <= 0) return
        val upW = remotePlayUpscaledW
        val upH = remotePlayUpscaledH
        val inW = remotePlayInputWidth.coerceAtLeast(16).toFloat()
        val inH = remotePlayInputHeight.coerceAtLeast(16).toFloat()
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, remotePlayUpscaledFbo)
        GLES30.glViewport(0, 0, upW, upH)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glUseProgram(remotePlaySgsrProgram)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, remotePlayOesTex)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(remotePlaySgsrProgram, "uOesInputTex"), 0)
        GLES30.glUniform2f(GLES30.glGetUniformLocation(remotePlaySgsrProgram, "uInvInputSize"), 1f / inW, 1f / inH)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(remotePlaySgsrProgram, "uSharpness"), remotePlaySharpness.coerceIn(0f, 1f))
        GLES30.glUniform1f(GLES30.glGetUniformLocation(remotePlaySgsrProgram, "uEdgeThreshold"), 0.04f)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(remotePlaySgsrProgram, "uEnableCasDetail"), 1)
        GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(remotePlaySgsrProgram, "uStMatrix"), 1, false, remotePlayStMatrix, 0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, hudVbo)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 8, 0)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 6)
        GLES30.glDisableVertexAttribArray(0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, remotePlayUpscaledTex)
        if (remotePlayMode == RemotePlayImmersiveMode.VR_360_HORIZON_ARENA) {
            GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR_MIPMAP_LINEAR)
        } else {
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        }
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
    }

    private fun drawRemotePlayEye(eyeOffsetM: Float) {
        val eyeSign = when {
            !vrStereoMode -> 0f
            eyeOffsetM < 0f -> -1f
            eyeOffsetM > 0f -> 1f
            else -> 0f
        }
        GLES30.glClearColor(0.059f, 0.090f, 0.165f, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glUseProgram(remotePlayPaniniProgram)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, remotePlayUpscaledTex)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(remotePlayPaniniProgram, "uUpscaled4kTex"), 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, remotePlayDepthTex)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(remotePlayPaniniProgram, "uDepthTex"), 1)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(remotePlayPaniniProgram, "uEnableDepthWarp"), if (remotePlayEnableDepthWarp) 1 else 0)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(remotePlayPaniniProgram, "uViewMode"), remotePlayMode.nativeCode)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(remotePlayPaniniProgram, "uEyeSign"), eyeSign)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(remotePlayPaniniProgram, "uParallaxDeg"), remotePlayParallaxDeg.coerceIn(0f, 1.5f))
        GLES30.glUniform1f(GLES30.glGetUniformLocation(remotePlayPaniniProgram, "uPaniniD"), remotePlayPaniniD.coerceIn(0f, 1f))
        GLES30.glUniform1f(GLES30.glGetUniformLocation(remotePlayPaniniProgram, "uHorizontalFov"), remotePlayHorizontalFovDeg.coerceIn(110f, 180f))
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, hudVbo)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 8, 0)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 6)
        GLES30.glDisableVertexAttribArray(0)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
    }

    private fun setupCinemaSurface() {
        videoSurface?.release()
        videoSurfaceTex?.release()
        if (videoOesTex != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(videoOesTex), 0)
            videoOesTex = 0
        }
        val texIds = IntArray(1)
        GLES30.glGenTextures(1, texIds, 0)
        videoOesTex = texIds[0]
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, videoOesTex)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        val st = SurfaceTexture(videoOesTex).apply {
            setDefaultBufferSize(videoFboW, videoFboH)
            setOnFrameAvailableListener { videoFrameAvailable.set(true) }
        }
        val surf = Surface(st)
        videoSurfaceTex = st
        videoSurface = surf
        hasValidVideoFrame = false
        lastVideoFrameNs = 0L
        onCinemaSurfaceReady?.invoke(surf)
    }

    private fun setupVideoFbosWithFallback(w: Int, h: Int) {
        setupVideoFbos(w, h)
        if (!videoFboReady && (w > DEFAULT_VIDEO_FBO_W || h > DEFAULT_VIDEO_FBO_H)) {
            val (fbW, fbH) = clampVideoFboDimensions(
                minOf(w, DEFAULT_VIDEO_FBO_W),
                minOf(h, DEFAULT_VIDEO_FBO_H),
                glMaxTextureSize,
            )
            setupVideoFbos(fbW, fbH)
        }
    }

    private fun setupVideoFbos(w: Int, h: Int) {
        releaseVideoFbos()
        GLES30.glGenFramebuffers(2, videoFbos, 0)
        GLES30.glGenTextures(2, videoTexs, 0)
        var ok = true
        for (i in 0..1) {
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, videoTexs[i])
            GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA, w, h, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, videoFbos[i])
            GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, videoTexs[i], 0)
            if (GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) != GLES30.GL_FRAMEBUFFER_COMPLETE) {
                ok = false
            }
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        videoFboW = w
        videoFboH = h
        videoFboReady = ok
        if (!ok) releaseVideoFbos()
    }

    private fun releaseVideoFbos() {
        videoFboReady = false
        for (i in 0..1) {
            if (videoFbos[i] != 0) GLES30.glDeleteFramebuffers(1, intArrayOf(videoFbos[i]), 0)
            if (videoTexs[i] != 0) GLES30.glDeleteTextures(1, intArrayOf(videoTexs[i]), 0)
            videoFbos[i] = 0
            videoTexs[i] = 0
        }
    }

    private fun captureVideoFrameToFbo(nowNs: Long) {
        val st = videoSurfaceTex ?: return
        try {
            st.updateTexImage()
            st.getTransformMatrix(videoStMatrix)
        } catch (_: Throwable) {
            return
        }
        if (!videoFboReady) return
        if (lastVideoFrameNs != 0L) {
            val dt = (nowNs - lastVideoFrameNs).toFloat().coerceIn(10_000_000f, 100_000_000f)
            estVideoIntervalNs = estVideoIntervalNs * 0.78f + dt * 0.22f
        }
        lastVideoFrameNs = nowNs
        videoCurrIdx = 1 - videoCurrIdx

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, videoFbos[videoCurrIdx])
        GLES30.glViewport(0, 0, videoFboW, videoFboH)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glUseProgram(cinemaOesProgram)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, videoOesTex)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(cinemaOesProgram, "uOesTex"), 0)
        GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(cinemaOesProgram, "uStMatrix"), 1, false, videoStMatrix, 0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, hudVbo)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 8, 0)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 6)
        GLES30.glDisableVertexAttribArray(0)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        hasValidVideoFrame = true
    }

    private fun computeVideoFrameBlend(nowNs: Long): Float {
        if (!cinemaInterpEnabled || !hasValidVideoFrame || lastVideoFrameNs == 0L) return 1.0f
        val elapsed = (nowNs - lastVideoFrameNs).toFloat()
        return (elapsed / estVideoIntervalNs.coerceAtLeast(10_000_000f)).coerceIn(0f, 1f)
    }

    private fun drawCinemaScreen(eyeOffsetM: Float, timeS: Float, frameBlend: Float, fullscreen: Boolean = false) {
        Matrix.setIdentityM(modelMatrix, 0)
        Matrix.multiplyMM(mvpMatrix, 0, viewMatrix, 0, modelMatrix, 0)
        Matrix.multiplyMM(mvpMatrix, 0, projMatrix, 0, mvpMatrix, 0)

        val eyeSign = when {
            !vrStereoMode -> 0f
            eyeOffsetM < 0f -> -1f
            eyeOffsetM > 0f -> 1f
            else -> 0f
        }
        val prevIdx = 1 - videoCurrIdx
        GLES30.glUseProgram(cinemaScreenProgram)
        GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(cinemaScreenProgram, "uMvp"), 1, false, mvpMatrix, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, videoTexs[videoCurrIdx])
        GLES30.glUniform1i(GLES30.glGetUniformLocation(cinemaScreenProgram, "uCurrTex"), 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, videoTexs[prevIdx])
        GLES30.glUniform1i(GLES30.glGetUniformLocation(cinemaScreenProgram, "uPrevTex"), 1)
        GLES30.glUniform2f(GLES30.glGetUniformLocation(cinemaScreenProgram, "uTexSize"), videoFboW.toFloat(), videoFboH.toFloat())
        GLES30.glUniform1f(GLES30.glGetUniformLocation(cinemaScreenProgram, "uBlend"), frameBlend)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(cinemaScreenProgram, "uEye"), eyeSign)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(cinemaScreenProgram, "uStereoMode"), cinemaStereoMode.ordinal)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(cinemaScreenProgram, "uSgsrOn"), if (cinemaSgsrEnabled) 1 else 0)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(cinemaScreenProgram, "uInterpOn"), if (cinemaInterpEnabled) 1 else 0)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(cinemaScreenProgram, "uParallaxNorm"), cinemaParallaxDeg.coerceIn(0f, 1.5f) / 90.0f)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(cinemaScreenProgram, "uHasVideo"), if (hasValidVideoFrame && cinemaPlayingVideo) 1 else 0)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(cinemaScreenProgram, "uTime"), timeS)
        val fit = MediaPlaybackPolicy.computeScreenAspectFit(
            videoWidth = cinemaVideoWidth,
            videoHeight = cinemaVideoHeight,
            metadataRotationDeg = cinemaMetadataRotationDeg,
            manualRotationDeg = cinemaManualRotationDeg,
            screenAspect = if (fullscreen) {
                MediaPlaybackPolicy.FULLSCREEN_SCREEN_ASPECT
            } else {
                MediaPlaybackPolicy.THEATER_SCREEN_ASPECT
            },
            stereoMode = cinemaStereoMode,
        )
        GLES30.glUniform2f(GLES30.glGetUniformLocation(cinemaScreenProgram, "uContentScale"), fit.scaleX, fit.scaleY)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(cinemaScreenProgram, "uRotationDeg"), fit.effectiveRotationDeg)

        val targetVbo = if (fullscreen) immersiveFullScreenVbo else cinemaScreenVbo
        val targetVerts = if (fullscreen) immersiveFullScreenVertCount else cinemaScreenVertCount
        val stride = 5 * 4
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, targetVbo)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, stride, 0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, stride, 12)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, targetVerts)
        GLES30.glDisableVertexAttribArray(0)
        GLES30.glDisableVertexAttribArray(1)
    }

    private fun drawSphericalExperience(eyeOffsetM: Float, timeS: Float, frameBlend: Float) {
        val useHemi = cinemaStereoMode.isHemisphere180
        val vbo = if (useHemi) hemi180Vbo else sphere360Vbo
        val vCount = if (useHemi) hemi180VertCount else sphere360VertCount
        if (vbo == 0 || vCount == 0) return

        Matrix.setIdentityM(modelMatrix, 0)
        Matrix.multiplyMM(mvpMatrix, 0, viewMatrix, 0, modelMatrix, 0)
        Matrix.multiplyMM(mvpMatrix, 0, projMatrix, 0, mvpMatrix, 0)

        val eyeSign = when {
            !vrStereoMode -> 0f
            eyeOffsetM < 0f -> -1f
            eyeOffsetM > 0f -> 1f
            else -> 0f
        }
        val prevIdx = 1 - videoCurrIdx
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glUseProgram(cinemaScreenProgram)
        GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(cinemaScreenProgram, "uMvp"), 1, false, mvpMatrix, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, videoTexs[videoCurrIdx])
        GLES30.glUniform1i(GLES30.glGetUniformLocation(cinemaScreenProgram, "uCurrTex"), 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, videoTexs[prevIdx])
        GLES30.glUniform1i(GLES30.glGetUniformLocation(cinemaScreenProgram, "uPrevTex"), 1)
        GLES30.glUniform2f(GLES30.glGetUniformLocation(cinemaScreenProgram, "uTexSize"), videoFboW.toFloat(), videoFboH.toFloat())
        GLES30.glUniform1f(GLES30.glGetUniformLocation(cinemaScreenProgram, "uBlend"), frameBlend)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(cinemaScreenProgram, "uEye"), eyeSign)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(cinemaScreenProgram, "uStereoMode"), cinemaStereoMode.ordinal)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(cinemaScreenProgram, "uSgsrOn"), if (cinemaSgsrEnabled) 1 else 0)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(cinemaScreenProgram, "uInterpOn"), if (cinemaInterpEnabled) 1 else 0)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(cinemaScreenProgram, "uParallaxNorm"), cinemaParallaxDeg.coerceIn(0f, 1.5f) / 90.0f)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(cinemaScreenProgram, "uHasVideo"), if (hasValidVideoFrame && cinemaPlayingVideo) 1 else 0)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(cinemaScreenProgram, "uTime"), timeS)
        GLES30.glUniform2f(GLES30.glGetUniformLocation(cinemaScreenProgram, "uContentScale"), 1f, 1f)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(cinemaScreenProgram, "uRotationDeg"), 0)

        val stride = 5 * 4
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, stride, 0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, stride, 12)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, vCount)
        GLES30.glDisableVertexAttribArray(0)
        GLES30.glDisableVertexAttribArray(1)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
    }

    private fun setupDeckAndToastResources() {
        releaseDeckResources(deleteGlHandles = false)
        val deckVerts = buildCurvedDeckMesh()
        deckVbo = uploadFloatArray(deckVerts)
        deckVertCount = deckVerts.size / 5

        val hw = 0.45f
        val hh = 0.084375f // Exact 512:96 aspect ratio at z=-2.0m.
        val yc = -0.36f
        val zt = -2.0f
        val toastVerts = floatArrayOf(
            -hw, yc - hh, zt, 0f, 0f,
            hw, yc - hh, zt, 1f, 0f,
            hw, yc + hh, zt, 1f, 1f,
            -hw, yc - hh, zt, 0f, 0f,
            hw, yc + hh, zt, 1f, 1f,
            -hw, yc + hh, zt, 0f, 1f,
        )
        toastVbo = uploadFloatArray(toastVerts)
        toastVertCount = toastVerts.size / 5

        val db = Bitmap.createBitmap(
            CardooInputRouter.DECK_TEX_WIDTH,
            CardooInputRouter.DECK_TEX_HEIGHT,
            Bitmap.Config.ARGB_8888,
        )
        val dc = Canvas(db)
        deckBitmap = db
        deckCanvas = dc
        drawDeckBitmap(dc, deckState, -1)

        val tb = Bitmap.createBitmap(
            CardooInputRouter.TOAST_TEX_WIDTH,
            CardooInputRouter.TOAST_TEX_HEIGHT,
            Bitmap.Config.ARGB_8888,
        )
        val tc = Canvas(tb)
        toastBitmap = tb
        toastCanvas = tc

        val texIds = IntArray(2)
        GLES30.glGenTextures(2, texIds, 0)
        deckTexId = texIds[0]
        toastTexId = texIds[1]

        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, deckTexId)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, db, 0)
        lastUploadedDeckState = deckState
        lastUploadedGazedTile = -1

        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, toastTexId)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, tb, 0)
        toastHasTexture = false

        // World-space stereo-safe subtitle quad at z = -2.6m (>= 2.5m).
        val shw = 0.92f
        val shh = 0.1725f
        val syc = -0.34f
        val szt = -2.6f
        val subVerts = floatArrayOf(
            -shw, syc - shh, szt, 0f, 0f,
            shw, syc - shh, szt, 1f, 0f,
            shw, syc + shh, szt, 1f, 1f,
            -shw, syc - shh, szt, 0f, 0f,
            shw, syc + shh, szt, 1f, 1f,
            -shw, syc + shh, szt, 0f, 1f,
        )
        subVbo = uploadFloatArray(subVerts)
        subVertCount = subVerts.size / 5
        val sb = Bitmap.createBitmap(1024, 192, Bitmap.Config.ARGB_8888)
        subBitmap = sb
        subCanvas = Canvas(sb)
        val subIds = IntArray(1)
        GLES30.glGenTextures(1, subIds, 0)
        subTexId = subIds[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, subTexId)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, sb, 0)
        subHasTexture = false
    }

    private fun releaseDeckResources(deleteGlHandles: Boolean) {
        if (deleteGlHandles) {
            if (deckVbo != 0) GLES30.glDeleteBuffers(1, intArrayOf(deckVbo), 0)
            if (toastVbo != 0) GLES30.glDeleteBuffers(1, intArrayOf(toastVbo), 0)
            if (deckTexId != 0) GLES30.glDeleteTextures(1, intArrayOf(deckTexId), 0)
            if (toastTexId != 0) GLES30.glDeleteTextures(1, intArrayOf(toastTexId), 0)
            if (subVbo != 0) GLES30.glDeleteBuffers(1, intArrayOf(subVbo), 0)
            if (subTexId != 0) GLES30.glDeleteTextures(1, intArrayOf(subTexId), 0)
        }
        deckVbo = 0
        toastVbo = 0
        deckTexId = 0
        toastTexId = 0
        subVbo = 0
        subTexId = 0
        deckBitmap?.recycle()
        toastBitmap?.recycle()
        subBitmap?.recycle()
        deckBitmap = null
        deckCanvas = null
        toastBitmap = null
        toastCanvas = null
        subBitmap = null
        subCanvas = null
        lastUploadedDeckState = null
        lastUploadedGazedTile = -2
        deckDwellProgress = 0f
        deckGazedRect[0] = -1f; deckGazedRect[1] = -1f
        deckGazedRect[2] = -1f; deckGazedRect[3] = -1f
        toastHasTexture = false
        subHasTexture = false
        lastRequestedSubtitleText = ""
    }

    private fun updateHeadGesturesAndDeckState(nowNs: Long, timeS: Float) {
        val nowMs = nowNs / 1_000_000L
        val resetRequested = pendingGazeReset.getAndSet(false)
        // Advance locomotion strictly once per rendered frame before either stereo eye computes view matrices.
        imuDriver.advanceLocomotionFrame()

        // Update floating toast texture once per new message (zero allocation).
        val newToast = pendingToastText.getAndSet(null)
        if (newToast != null) {
            val tb = toastBitmap
            val tc = toastCanvas
            if (tb != null && tc != null && toastTexId != 0) {
                drawToastBitmap(tc, newToast)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, toastTexId)
                GLUtils.texSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, tb)
                toastHasTexture = true
            }
        }

        // Update VR subtitle texture only when active cue text changes (RTL Arabic + LTR English).
        val newSub = pendingSubtitleText.getAndSet(null)
        if (newSub != null) {
            val sb = subBitmap
            val sc = subCanvas
            if (sb != null && sc != null && subTexId != 0) {
                if (newSub.isEmpty()) {
                    sc.drawColor(Color.TRANSPARENT, android.graphics.PorterDuff.Mode.CLEAR)
                    subHasTexture = false
                } else {
                    drawSubtitleBitmap(sc, newSub)
                    subHasTexture = true
                }
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, subTexId)
                GLUtils.texSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, sb)
            }
        }

        if (resetRequested || !vrStereoMode || gazeRecenterSuppressed) {
            gazeRecenterTracker.reset()
            nadirDeckTracker.reset()
            headShakeDetector.reset()
            deckDwellTracker.reset()
            gazeRecenterProgress = 0f
            deckDwellProgress = 0f
            gazedDeckTile = -1
            gazedDeckTarget = null
            wasDeckOpen = diegeticMenuOpen
            return
        }

        val theme = currentScene.theme
        val (hx, hy, hz) = theme.cameraHome
        val onCoaster = activeWorldSlug == ProceduralCoasterScene.SLUG
        val coasterPose = if (onCoaster) ProceduralCoasterScene.sampleTrack(coasterProgress) else null
        if (coasterPose != null) {
            imuDriver.computeCoasterViewMatrix(headViewTmp, headPos, headFwd, coasterPose, 0f)
        } else if (activeWorldSlug == ExperienceCatalog.PLAYER_360_WORLD_SLUG) {
            imuDriver.computeViewMatrix(headViewTmp, headPos, headFwd, 0f, 0f, 0f, 0f, timeS)
        } else {
            imuDriver.computeViewMatrix(headViewTmp, headPos, headFwd, hx, hy, hz, 0f, timeS)
        }
        val pitchDeg = imuDriver.currentPitchDeg()
        val yawDeg = imuDriver.currentYawDeg()

        if (diegeticMenuOpen) {
            gazeRecenterTracker.reset()
            nadirDeckTracker.reset()
            gazeRecenterProgress = 0f
            if (!wasDeckOpen) {
                wasDeckOpen = true
                deckAnchorX = headPos[0]
                deckAnchorY = headPos[1] + CardooInputRouter.DECK_Y_OFFSET_M
                deckAnchorZ = headPos[2]
                if (coasterPose != null) {
                    deckCoasterCartYawRad = CardooInputRouter.computeDeckAnchorYawRad(
                        coasterPose.fx,
                        coasterPose.fz,
                        fallbackYawRad = deckCoasterCartYawRad,
                    )
                    deckCoasterRelYawRad = -(yawDeg * PI / 180.0).toFloat()
                    deckAnchorYawRad = deckCoasterCartYawRad + deckCoasterRelYawRad
                } else {
                    deckAnchorYawRad = CardooInputRouter.computeDeckAnchorYawRad(
                        headFwd[0],
                        headFwd[2],
                        fallbackYawRad = -(yawDeg * PI / 180.0).toFloat(),
                    )
                }
                deckDwellTracker.reset()
                headShakeDetector.reset()
            } else if (coasterPose != null) {
                // Keep Deck origin and heading attached to the moving coaster cart around 360-degree curves.
                deckAnchorX = headPos[0]
                deckAnchorY = headPos[1] + CardooInputRouter.DECK_Y_OFFSET_M
                deckAnchorZ = headPos[2]
                deckCoasterCartYawRad = CardooInputRouter.computeDeckAnchorYawRad(
                    coasterPose.fx,
                    coasterPose.fz,
                    fallbackYawRad = deckCoasterCartYawRad,
                )
                deckAnchorYawRad = deckCoasterCartYawRad + deckCoasterRelYawRad
            }
            if (headShakeDetector.update(true, yawDeg, nowMs)) {
                deckDwellTracker.reset()
                gazedDeckTile = -1
                gazedDeckTarget = null
                deckDwellProgress = 0f
                onDeckDismissedByHeadShake?.invoke()
                return
            }
            val state = deckState
            val hit = CardooInputRouter.raycastCurvedDeckUv(
                rayOriginX = headPos[0],
                rayOriginY = headPos[1],
                rayOriginZ = headPos[2],
                rayDirX = headFwd[0],
                rayDirY = headFwd[1],
                rayDirZ = headFwd[2],
                anchorX = deckAnchorX,
                anchorY = deckAnchorY,
                anchorZ = deckAnchorZ,
                anchorYawRad = deckAnchorYawRad,
                outUv = deckHitUv,
            )
            val hitTile = if (hit) CardooInputRouter.hitTestDeckState(deckHitUv[0], deckHitUv[1], state) else -1
            val dwellKey = CardooInputRouter.dwellTargetKey(hitTile, state)
            val activeHitTile = if (dwellKey != null) hitTile else -1
            val dwellSnap = deckDwellTracker.update(true, activeHitTile, nowMs, dwellKey)
            gazedDeckTile = dwellSnap.tileId
            gazedDeckTarget = if (dwellSnap.tileId >= 0 && dwellKey != null) dwellSnap.tileId to dwellKey else null
            deckDwellProgress = dwellSnap.progress
            if (state != lastUploadedDeckState || gazedDeckTile != lastUploadedGazedTile) {
                val db = deckBitmap
                val dc = deckCanvas
                if (db != null && dc != null && deckTexId != 0) {
                    drawDeckBitmap(dc, state, gazedDeckTile)
                    GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, deckTexId)
                    GLUtils.texSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, db)
                    lastUploadedDeckState = state
                    lastUploadedGazedTile = gazedDeckTile
                    val bounds = CardooInputRouter.tileBoundsById(gazedDeckTile, state.page)
                    if (bounds != null) {
                        deckGazedRect = bounds.toGlUvRect()
                    } else {
                        deckGazedRect[0] = -1f; deckGazedRect[1] = -1f
                        deckGazedRect[2] = -1f; deckGazedRect[3] = -1f
                    }
                }
            }
            if (dwellSnap.firedTileId >= 0 && dwellKey != null) {
                onDeckTileActivated?.invoke(dwellSnap.firedTileId, dwellKey)
            }
        } else {
            wasDeckOpen = false
            gazedDeckTile = -1
            gazedDeckTarget = null
            deckDwellProgress = 0f
            deckDwellTracker.reset()
            headShakeDetector.reset()
            if (gazeRecenterEnabled) {
                nadirDeckTracker.reset()
                val gazeSnap = gazeRecenterTracker.update(true, pitchDeg, nowMs)
                gazeRecenterProgress = if (gazeSnap.active) gazeSnap.progress else 0f
                if (gazeSnap.triggered && !gazeRecenterSuppressed && !pendingGazeReset.get()) {
                    imuDriver.recenterYawOnly()
                    triggerFeedbackCue(CardooInputRouter.FeedbackCueKind.RECENTER)
                    onGazeRecenterTriggered?.invoke()
                }
            } else {
                gazeRecenterTracker.reset()
                val nadirSnap = nadirDeckTracker.update(true, pitchDeg, nowMs)
                gazeRecenterProgress = if (nadirSnap.active) nadirSnap.progress else 0f
                if (nadirSnap.triggered && !gazeRecenterSuppressed && !pendingGazeReset.get()) {
                    onDeckOpenedByNadir?.invoke()
                }
            }
        }
    }

    private fun drawControlDeck() {
        if (deckVbo == 0 || deckVertCount == 0 || deckTexId == 0 || deckProgram == 0) return
        Matrix.setIdentityM(modelMatrix, 0)
        Matrix.translateM(modelMatrix, 0, deckAnchorX, deckAnchorY, deckAnchorZ)
        Matrix.rotateM(modelMatrix, 0, (-deckAnchorYawRad * 180.0 / PI).toFloat(), 0f, 1f, 0f)
        Matrix.multiplyMM(mvpMatrix, 0, viewMatrix, 0, modelMatrix, 0)
        Matrix.multiplyMM(mvpMatrix, 0, projMatrix, 0, mvpMatrix, 0)

        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glUseProgram(deckProgram)
        GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(deckProgram, "uMvp"), 1, false, mvpMatrix, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, deckTexId)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(deckProgram, "uDeckTex"), 0)
        GLES30.glUniform4f(
            GLES30.glGetUniformLocation(deckProgram, "uGazedRect"),
            deckGazedRect[0],
            deckGazedRect[1],
            deckGazedRect[2],
            deckGazedRect[3],
        )
        GLES30.glUniform1f(GLES30.glGetUniformLocation(deckProgram, "uDwellProgress"), deckDwellProgress)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(deckProgram, "uAlpha"), 0.98f)
        val stride = 5 * 4
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, deckVbo)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, stride, 0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, stride, 12)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, deckVertCount)
        GLES30.glDisableVertexAttribArray(0)
        GLES30.glDisableVertexAttribArray(1)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
    }

    private fun drawFloatingToast(aspect: Float, fovDeg: Float, eyeOffsetM: Float) {
        if (!toastHasTexture || toastStartNs == 0L || toastVbo == 0 || toastTexId == 0 || deckProgram == 0) return
        val elapsedMs = (System.nanoTime() - toastStartNs) / 1_000_000L
        val alpha = CardooInputRouter.computeFeedbackCueAlpha(elapsedMs, CardooInputRouter.DECK_TOAST_DURATION_MS)
        if (alpha <= 0.005f) return

        // Proper stereo convergence at z=-2.0m; lift above Deck header while Deck is open to avoid Row 2 occlusion.
        Matrix.perspectiveM(headViewTmp, 0, fovDeg, aspect, 0.15f, 20f)
        val toastYShift = if (diegeticMenuOpen) 0.96f else 0f
        Matrix.translateM(headViewTmp, 0, -eyeOffsetM, toastYShift, 0f)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glUseProgram(deckProgram)
        GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(deckProgram, "uMvp"), 1, false, headViewTmp, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, toastTexId)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(deckProgram, "uDeckTex"), 0)
        GLES30.glUniform4f(GLES30.glGetUniformLocation(deckProgram, "uGazedRect"), -1f, -1f, -1f, -1f)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(deckProgram, "uDwellProgress"), 0f)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(deckProgram, "uAlpha"), alpha)
        val stride = 5 * 4
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, toastVbo)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, stride, 0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, stride, 12)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, toastVertCount)
        GLES30.glDisableVertexAttribArray(0)
        GLES30.glDisableVertexAttribArray(1)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
    }

    private fun drawSubtitleQuad(aspect: Float, fovDeg: Float, eyeOffsetM: Float) {
        if (!subHasTexture || subVbo == 0 || subTexId == 0 || deckProgram == 0) return
        Matrix.perspectiveM(headViewTmp, 0, fovDeg, aspect, 0.15f, 20f)
        Matrix.translateM(headViewTmp, 0, -eyeOffsetM, 0f, 0f)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glUseProgram(deckProgram)
        GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(deckProgram, "uMvp"), 1, false, headViewTmp, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, subTexId)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(deckProgram, "uDeckTex"), 0)
        GLES30.glUniform4f(GLES30.glGetUniformLocation(deckProgram, "uGazedRect"), -1f, -1f, -1f, -1f)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(deckProgram, "uDwellProgress"), 0f)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(deckProgram, "uAlpha"), 1.0f)
        val stride = 5 * 4
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, subVbo)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, stride, 0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, stride, 12)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, subVertCount)
        GLES30.glDisableVertexAttribArray(0)
        GLES30.glDisableVertexAttribArray(1)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
    }

    private fun drawSubtitleBitmap(canvas: Canvas, text: String) {
        val w = 1024f
        val h = 192f
        canvas.drawColor(Color.TRANSPARENT, android.graphics.PorterDuff.Mode.CLEAR)
        val maxTextW = (w - 80f).toInt()
        val direction = if (MediaPlaybackPolicy.containsRtlArabic(text)) {
            TextDirectionHeuristics.RTL
        } else {
            TextDirectionHeuristics.FIRSTSTRONG_LTR
        }
        val layout = StaticLayout.Builder.obtain(text, 0, text.length, subTextPaint, maxTextW)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setTextDirection(direction)
            .setLineSpacing(4f, 1.0f)
            .setMaxLines(3)
            .build()
        val boxW = (0 until layout.lineCount).maxOfOrNull { layout.getLineWidth(it) }?.coerceAtMost(maxTextW.toFloat()) ?: 0f
        val padX = 28f
        val padY = 14f
        val rectL = (w - boxW) * 0.5f - padX
        val rectR = (w + boxW) * 0.5f + padX
        val rectT = ((h - layout.height) * 0.5f - padY).coerceAtLeast(8f)
        val rectB = ((h + layout.height) * 0.5f + padY).coerceAtMost(h - 8f)
        subRect.set(rectL, rectT, rectR, rectB)
        canvas.drawRoundRect(subRect, 18f, 18f, subBgPaint)
        canvas.drawRoundRect(subRect, 18f, 18f, subStrokePaint)
        canvas.save()
        canvas.translate((w - maxTextW) * 0.5f, (h - layout.height) * 0.5f)
        layout.draw(canvas)
        canvas.restore()
    }

    private fun drawDeckBitmap(canvas: Canvas, state: CardooInputRouter.DeckRenderState, gazedTileId: Int) {
        val w = CardooInputRouter.DECK_TEX_WIDTH.toFloat()
        val h = CardooInputRouter.DECK_TEX_HEIGHT.toFloat()
        canvas.drawColor(Color.TRANSPARENT, android.graphics.PorterDuff.Mode.CLEAR)
        deckRect.set(4f, 4f, w - 4f, h - 4f)
        canvas.drawRoundRect(deckRect, 20f, 20f, deckBgPaint)
        canvas.drawRoundRect(deckRect, 20f, 20f, deckHeaderBorderPaint)

        val pageLabel = if (state.page == CardooInputRouter.DECK_PAGE_LIBRARY) {
            "PAGE 2/2 · ${state.libraryPage + 1}/${state.libraryPageCount}"
        } else {
            "PAGE 1/2"
        }
        val hdrLeft = "CHAOS VR · $pageLabel"
        val hdrRight = "GAZE 1.2s · SHAKE"
        deckHeaderPaint.textScaleX = 1f
        val hdrLMax = w * 0.48f - 30f
        val hdrLM = deckHeaderPaint.measureText(hdrLeft)
        if (hdrLM > hdrLMax && hdrLM > 0f) deckHeaderPaint.textScaleX = (hdrLMax / hdrLM).coerceIn(0.65f, 1f)
        canvas.drawText(hdrLeft, 30f, 56f, deckHeaderPaint)
        deckHeaderPaint.textScaleX = 1f

        deckHintPaint.textScaleX = 1f
        val hdrRMax = w * 0.48f - 30f
        val hdrRM = deckHintPaint.measureText(hdrRight)
        if (hdrRM > hdrRMax && hdrRM > 0f) deckHintPaint.textScaleX = (hdrRMax / hdrRM).coerceIn(0.65f, 1f)
        canvas.drawText(hdrRight, w - 30f, 56f, deckHintPaint)
        deckHintPaint.textScaleX = 1f

        if (state.page == CardooInputRouter.DECK_PAGE_LIBRARY) {
            val ridesLabel = if (state.rideCount > 10) "RIDES (${state.rideCount})" else "RIDES (10+)"
            val moviesLabel = if (state.movieCount > 0) "MOVIES (${state.movieCount})" else "MOVIES"
            for (bounds in CardooInputRouter.PAGE2_TILES) {
                val gazed = bounds.id == gazedTileId
                when {
                    bounds.id == CardooInputRouter.DECK_TILE_P2_TAB_WORLDS -> {
                        val active = state.libraryTab == CardooInputRouter.DeckLibraryTab.WORLDS
                        drawTile(canvas, bounds, "WORLDS (${state.worldCount})", null, active = active, cta = active, danger = false, gazed = gazed)
                    }
                    bounds.id == CardooInputRouter.DECK_TILE_P2_TAB_RIDES -> {
                        val active = state.libraryTab == CardooInputRouter.DeckLibraryTab.RIDES
                        drawTile(canvas, bounds, ridesLabel, null, active = active, cta = active, danger = false, gazed = gazed)
                    }
                    bounds.id == CardooInputRouter.DECK_TILE_P2_TAB_MOVIES -> {
                        val active = state.libraryTab == CardooInputRouter.DeckLibraryTab.MOVIES
                        drawTile(canvas, bounds, moviesLabel, null, active = active, cta = active, danger = false, gazed = gazed)
                    }
                    bounds.id == CardooInputRouter.DECK_TILE_BACK_PAGE1 ->
                        drawTile(canvas, bounds, "◂ PAGE 1", null, active = false, cta = false, danger = false, gazed = gazed)
                    bounds.id == CardooInputRouter.DECK_TILE_P2_PREV ->
                        drawTile(canvas, bounds, "◀ PREV", null, active = false, cta = false, danger = false, gazed = gazed, dimmed = state.libraryPageCount <= 1)
                    bounds.id == CardooInputRouter.DECK_TILE_P2_RESUME ->
                        drawTile(canvas, bounds, "✕ RESUME", null, active = false, cta = true, danger = false, gazed = gazed)
                    bounds.id == CardooInputRouter.DECK_TILE_P2_NEXT ->
                        drawTile(canvas, bounds, "NEXT ▶", null, active = false, cta = false, danger = false, gazed = gazed, dimmed = state.libraryPageCount <= 1)
                    bounds.id >= CardooInputRouter.DECK_TILE_P2_ITEM_BASE -> {
                        val slot = bounds.id - CardooInputRouter.DECK_TILE_P2_ITEM_BASE
                        val entry = state.libraryPageItems.getOrNull(slot)
                        if (entry != null) {
                            drawLibraryTile(canvas, bounds, entry, gazed)
                        } else if (state.libraryPageItems.isEmpty() && slot == 0) {
                            deckRect.set(24f, 188.5f, w - 24f, 383.5f)
                            canvas.drawRoundRect(deckRect, 14f, 14f, deckTilePaint)
                            canvas.drawRoundRect(deckRect, 14f, 14f, deckBorderPaint)
                            deckTitlePaint.color = Color.parseColor("#FFFFFF")
                            deckTitlePaint.textSize = 34f
                            deckTitlePaint.textScaleX = 1f
                            val emptyTitle = when (state.libraryTab) {
                                CardooInputRouter.DeckLibraryTab.WORLDS -> "NO WORLDS"
                                CardooInputRouter.DeckLibraryTab.RIDES -> "NO RIDES YET"
                                CardooInputRouter.DeckLibraryTab.MOVIES -> "NO MOVIES YET"
                            }
                            canvas.drawText(emptyTitle, w * 0.5f, 272f, deckTitlePaint)
                            deckSubPaint.color = Color.parseColor("#CBD5E1")
                            deckSubPaint.textSize = 34f
                            val emptySub = "Add files or pair Companion"
                            val emptyMax = w - 88f
                            val emptyM = deckSubPaint.measureText(emptySub)
                            deckSubPaint.textScaleX = if (emptyM > emptyMax && emptyM > 0f) (emptyMax / emptyM).coerceIn(0.65f, 1f) else 1f
                            canvas.drawText(emptySub, w * 0.5f, 326f, deckSubPaint)
                            deckSubPaint.textScaleX = 1f
                        }
                    }
                }
            }
            return
        }

        for (bounds in CardooInputRouter.PAGE1_TILES) {
            val gazed = bounds.id == gazedTileId
            when (bounds.id) {
                CardooInputRouter.DECK_TILE_LOOK ->
                    drawTile(canvas, bounds, "LOOK", if (state.activePillar == ChaosPillar.LOOK) "ACTIVE" else null, active = state.activePillar == ChaosPillar.LOOK, cta = state.activePillar == ChaosPillar.LOOK, danger = false, gazed = gazed)
                CardooInputRouter.DECK_TILE_EXPERIENCE ->
                    drawTile(canvas, bounds, "EXPERIENCE", if (state.activePillar == ChaosPillar.EXPERIENCE) "ACTIVE" else null, active = state.activePillar == ChaosPillar.EXPERIENCE, cta = state.activePillar == ChaosPillar.EXPERIENCE, danger = false, gazed = gazed)
                CardooInputRouter.DECK_TILE_CINEMA ->
                    drawTile(canvas, bounds, "CINEMA", if (state.activePillar == ChaosPillar.CINEMA) "ACTIVE" else null, active = state.activePillar == ChaosPillar.CINEMA, cta = state.activePillar == ChaosPillar.CINEMA, danger = false, gazed = gazed)
                CardooInputRouter.DECK_TILE_PAGE_LIBRARY ->
                    drawTile(canvas, bounds, "PAGE 2:", "LIBRARY ▸", active = false, cta = false, danger = false, gazed = gazed)
                CardooInputRouter.DECK_TILE_SEEK_BACK ->
                    drawTile(canvas, bounds, "◀ -15s", null, active = false, cta = false, danger = false, gazed = gazed)
                CardooInputRouter.DECK_TILE_PLAY_PAUSE ->
                    drawTile(canvas, bounds, if (state.cinemaPlaying) "PAUSE" else "PLAY", "PLAY / PAUSE", active = state.cinemaPlaying, cta = false, danger = false, gazed = gazed)
                CardooInputRouter.DECK_TILE_SEEK_FWD ->
                    drawTile(canvas, bounds, "+15s ▶", null, active = false, cta = false, danger = false, gazed = gazed)
                CardooInputRouter.DECK_TILE_TOGGLE_IMMERSIVE ->
                    drawTile(canvas, bounds, "HALL ↔ FULL 3D", if (state.immersiveFullscreen) "NOW: FULL 3D" else "NOW: HALL", active = state.immersiveFullscreen, cta = false, danger = false, gazed = gazed)
                CardooInputRouter.DECK_TILE_AUTO_WALK ->
                    drawTile(canvas, bounds, "AUTO-WALK", if (state.autoWalkEnabled) "ON" else "OFF", active = state.autoWalkEnabled, cta = false, danger = false, gazed = gazed)
                CardooInputRouter.DECK_TILE_STEREO_MODE ->
                    drawTile(canvas, bounds, "3D MODE", state.cinemaStereoLabel, active = false, cta = false, danger = false, gazed = gazed)
                CardooInputRouter.DECK_TILE_RECLINE ->
                    drawTile(canvas, bounds, "RECLINE", if (state.reclineEnabled) "ON" else "OFF", active = state.reclineEnabled, cta = false, danger = false, gazed = gazed)
                CardooInputRouter.DECK_TILE_RECENTER ->
                    drawTile(canvas, bounds, "RECENTER", null, active = false, cta = false, danger = false, gazed = gazed)
                CardooInputRouter.DECK_TILE_RESUME ->
                    drawTile(canvas, bounds, "✕ RESUME", null, active = false, cta = true, danger = false, gazed = gazed)
                CardooInputRouter.DECK_TILE_EXIT_VR ->
                    drawTile(canvas, bounds, "EXIT VR", null, active = false, cta = false, danger = true, gazed = gazed)
            }
        }
    }

    private fun drawLibraryTile(
        canvas: Canvas,
        bounds: CardooInputRouter.DeckTileBounds,
        entry: CardooInputRouter.DeckLibraryEntry,
        gazed: Boolean,
    ) {
        val dimmed = entry.status == CardooInputRouter.DeckLibraryStatus.SYNC_PC
        deckRect.set(bounds.leftPx, bounds.topPx, bounds.rightPx, bounds.bottomPx)
        canvas.drawRoundRect(deckRect, 12f, 12f, if (entry.isActive) deckActiveTilePaint else deckTilePaint)
        canvas.drawRoundRect(deckRect, 12f, 12f, if (gazed) deckGazeBorderPaint else deckBorderPaint)
        if (entry.isActive) {
            deckBadgePaint.color = Color.parseColor("#4ADE32")
            canvas.drawRoundRect(bounds.leftPx + 1f, bounds.topPx + 12f, bounds.leftPx + 6f, bounds.bottomPx - 12f, 3f, 3f, deckBadgePaint)
        }

        val cx = (bounds.leftPx + bounds.rightPx) * 0.5f
        val cy = (bounds.topPx + bounds.bottomPx) * 0.5f
        val maxW = (bounds.rightPx - bounds.leftPx) - 24f
        val clippedTitle = if (entry.title.length > 16) entry.title.take(15).trimEnd() + "…" else entry.title
        deckTitlePaint.color = Color.parseColor(if (dimmed) "#94A3B8" else "#FFFFFF")
        deckTitlePaint.textSize = 34f
        deckTitlePaint.textScaleX = 1f
        val measured1 = deckTitlePaint.measureText(clippedTitle)
        if (measured1 > maxW && measured1 > 0f) {
            deckTitlePaint.textScaleX = (maxW / measured1).coerceIn(0.50f, 1f)
        }
        canvas.drawText(clippedTitle, cx, cy - 8f, deckTitlePaint)
        deckTitlePaint.textScaleX = 1f

        val badgeColor = when (entry.status) {
            CardooInputRouter.DeckLibraryStatus.BUILT_IN,
            CardooInputRouter.DeckLibraryStatus.OFFLINE -> Color.parseColor("#4ADE32")
            CardooInputRouter.DeckLibraryStatus.STREAM -> Color.parseColor("#CBD5E1")
            CardooInputRouter.DeckLibraryStatus.SYNC_PC -> Color.parseColor("#64748B")
        }
        val labelColor = if (dimmed) Color.parseColor("#94A3B8") else badgeColor
        val label = entry.status.label
        deckSubPaint.color = labelColor
        deckSubPaint.textSize = 34f
        deckSubPaint.textScaleX = 1f
        val dotReserve = 20f
        val maxSubW = maxW - dotReserve
        val measured2 = deckSubPaint.measureText(label)
        val scale2 = if (measured2 > maxSubW && measured2 > 0f) (maxSubW / measured2).coerceIn(0.60f, 1f) else 1f
        deckSubPaint.textScaleX = scale2
        val drawnW = measured2 * scale2
        val dotCx = cx - drawnW * 0.5f - 8f
        deckBadgePaint.color = badgeColor
        canvas.drawCircle(dotCx, cy + 22f, 6f, deckBadgePaint)
        canvas.drawText(label, cx + 8f, cy + 32f, deckSubPaint)
        deckSubPaint.textScaleX = 1f
    }

    private fun drawTile(
        canvas: Canvas,
        bounds: CardooInputRouter.DeckTileBounds,
        line1: String,
        line2: String?,
        active: Boolean,
        cta: Boolean,
        danger: Boolean,
        gazed: Boolean,
        dimmed: Boolean = false,
    ) {
        deckRect.set(bounds.leftPx, bounds.topPx, bounds.rightPx, bounds.bottomPx)
        val fill = when {
            cta -> deckCtaPaint
            active || danger -> deckActiveTilePaint
            else -> deckTilePaint
        }
        canvas.drawRoundRect(deckRect, 12f, 12f, fill)
        if (danger) {
            canvas.drawRoundRect(
                bounds.leftPx + 1f,
                bounds.topPx + 12f,
                bounds.leftPx + 7f,
                bounds.bottomPx - 12f,
                3f,
                3f,
                deckDangerAccentPaint,
            )
        }
        val border = when {
            gazed -> deckGazeBorderPaint
            danger -> deckWhiteBorderPaint
            else -> deckBorderPaint
        }
        canvas.drawRoundRect(deckRect, 12f, 12f, border)

        val cx = (bounds.leftPx + bounds.rightPx) * 0.5f
        val cy = (bounds.topPx + bounds.bottomPx) * 0.5f
        val maxW = (bounds.rightPx - bounds.leftPx) - 24f
        deckTitlePaint.color = Color.parseColor(if (dimmed) "#94A3B8" else "#FFFFFF")
        deckTitlePaint.textSize = 34f
        deckTitlePaint.textScaleX = 1f
        val measured1 = deckTitlePaint.measureText(line1)
        if (measured1 > maxW && measured1 > 0f) {
            deckTitlePaint.textScaleX = (maxW / measured1).coerceIn(0.68f, 1f)
        }
        if (line2 == null) {
            canvas.drawText(line1, cx, cy + deckTitlePaint.textSize * 0.34f, deckTitlePaint)
        } else {
            canvas.drawText(line1, cx, cy - 8f, deckTitlePaint)
            // Never place luminous #4ADE32 text on #3C8527 CTA fill.
            deckSubPaint.color = when {
                cta -> Color.parseColor("#FFFFFF")
                active -> Color.parseColor("#4ADE32")
                else -> Color.parseColor("#CBD5E1")
            }
            deckSubPaint.textSize = 34f
            deckSubPaint.textScaleX = 1f
            val measured2 = deckSubPaint.measureText(line2)
            if (measured2 > maxW && measured2 > 0f) {
                deckSubPaint.textScaleX = (maxW / measured2).coerceIn(0.62f, 1f)
            }
            canvas.drawText(line2, cx, cy + 32f, deckSubPaint)
        }
        deckTitlePaint.textScaleX = 1f
        deckSubPaint.textScaleX = 1f
    }

    private fun drawToastBitmap(canvas: Canvas, text: String) {
        val w = CardooInputRouter.TOAST_TEX_WIDTH.toFloat()
        val h = CardooInputRouter.TOAST_TEX_HEIGHT.toFloat()
        canvas.drawColor(Color.TRANSPARENT, android.graphics.PorterDuff.Mode.CLEAR)
        toastRect.set(4f, 4f, w - 4f, h - 4f)
        canvas.drawRoundRect(toastRect, 18f, 18f, toastBgPaint)
        canvas.drawRoundRect(toastRect, 18f, 18f, toastStrokePaint)
        canvas.drawRoundRect(16f, 22f, 22f, h - 22f, 3f, 3f, toastAccentPaint)
        val clipped = if (text.length > 26) text.take(25) + "…" else text
        val maxW = w - 52f
        toastTextPaint.textSize = 36f
        toastTextPaint.textScaleX = 1f
        val measured = toastTextPaint.measureText(clipped)
        if (measured > maxW && measured > 0f) {
            toastTextPaint.textScaleX = (maxW / measured).coerceIn(0.55f, 1f)
        }
        canvas.drawText(clipped, w * 0.5f + 6f, h * 0.5f + 12f, toastTextPaint)
        toastTextPaint.textScaleX = 1f
    }

    private fun buildCurvedDeckMesh(): FloatArray {
        val segments = 16
        val radius = CardooInputRouter.DECK_RADIUS_M
        val halfArc = CardooInputRouter.DECK_ARC_HALF_RAD
        val halfH = CardooInputRouter.DECK_HEIGHT_M * 0.5f
        val out = FloatArray(segments * 6 * 5)
        var k = 0
        for (i in 0 until segments) {
            val u0 = i.toFloat() / segments.toFloat()
            val u1 = (i + 1).toFloat() / segments.toFloat()
            val a0 = -halfArc + (2f * halfArc) * u0
            val a1 = -halfArc + (2f * halfArc) * u1
            val x0 = sin(a0) * radius
            val z0 = -cos(a0) * radius
            val x1 = sin(a1) * radius
            val z1 = -cos(a1) * radius

            out[k++] = x0; out[k++] = -halfH; out[k++] = z0; out[k++] = u0; out[k++] = 0f
            out[k++] = x1; out[k++] = -halfH; out[k++] = z1; out[k++] = u1; out[k++] = 0f
            out[k++] = x1; out[k++] = halfH; out[k++] = z1; out[k++] = u1; out[k++] = 1f

            out[k++] = x0; out[k++] = -halfH; out[k++] = z0; out[k++] = u0; out[k++] = 0f
            out[k++] = x1; out[k++] = halfH; out[k++] = z1; out[k++] = u1; out[k++] = 1f
            out[k++] = x0; out[k++] = halfH; out[k++] = z0; out[k++] = u0; out[k++] = 1f
        }
        return out
    }

    private fun buildSphereMesh(lonSegs: Int, latSegs: Int, fullSphere: Boolean): FloatArray {
        val radius = 50f
        val lonSpan = if (fullSphere) (2.0 * Math.PI) else Math.PI
        val lonStart = if (fullSphere) -Math.PI else (-Math.PI * 0.5)
        val out = FloatArray(lonSegs * latSegs * 6 * 5)
        var k = 0
        for (la in 0 until latSegs) {
            val v0 = la.toFloat() / latSegs.toFloat()
            val v1 = (la + 1).toFloat() / latSegs.toFloat()
            val phi0 = (v0 - 0.5) * Math.PI
            val phi1 = (v1 - 0.5) * Math.PI
            for (lo in 0 until lonSegs) {
                val u0 = lo.toFloat() / lonSegs.toFloat()
                val u1 = (lo + 1).toFloat() / lonSegs.toFloat()
                val th0 = lonStart + lonSpan * u0
                val th1 = lonStart + lonSpan * u1

                fun put(th: Double, ph: Double, u: Float, v: Float) {
                    val cp = cos(ph).toFloat()
                    out[k++] = (sin(th) * cp * radius).toFloat()
                    out[k++] = (sin(ph) * radius).toFloat()
                    out[k++] = (-cos(th) * cp * radius).toFloat()
                    out[k++] = u
                    out[k++] = v
                }
                put(th0, phi0, u0, v0)
                put(th1, phi0, u1, v0)
                put(th1, phi1, u1, v1)
                put(th0, phi0, u0, v0)
                put(th1, phi1, u1, v1)
                put(th0, phi1, u0, v1)
            }
        }
        return out
    }

    private fun buildCurvedCinemaScreenMesh(fullscreen: Boolean): FloatArray {
        val segments = if (fullscreen) 24 else 16
        val radius = if (fullscreen) 6.5f else 13.55f
        val centerZ = 3.5f
        val angMin = if (fullscreen) -0.95f else -0.39f
        val angMax = if (fullscreen) 0.95f else 0.39f
        val yMin = if (fullscreen) -1.2f else 1.15f
        val yMax = if (fullscreen) 5.4f else 6.45f
        val out = FloatArray(segments * 6 * 5)
        var k = 0
        for (i in 0 until segments) {
            val u0 = i.toFloat() / segments.toFloat()
            val u1 = (i + 1).toFloat() / segments.toFloat()
            val a0 = angMin + (angMax - angMin) * u0
            val a1 = angMin + (angMax - angMin) * u1
            val x0 = sin(a0) * radius
            val z0 = centerZ - cos(a0) * radius
            val x1 = sin(a1) * radius
            val z1 = centerZ - cos(a1) * radius

            // Tri 1
            out[k++] = x0; out[k++] = yMin; out[k++] = z0; out[k++] = u0; out[k++] = 0f
            out[k++] = x1; out[k++] = yMin; out[k++] = z1; out[k++] = u1; out[k++] = 0f
            out[k++] = x1; out[k++] = yMax; out[k++] = z1; out[k++] = u1; out[k++] = 1f
            // Tri 2
            out[k++] = x0; out[k++] = yMin; out[k++] = z0; out[k++] = u0; out[k++] = 0f
            out[k++] = x1; out[k++] = yMax; out[k++] = z1; out[k++] = u1; out[k++] = 1f
            out[k++] = x0; out[k++] = yMax; out[k++] = z0; out[k++] = u0; out[k++] = 1f
        }
        return out
    }

    private fun drawWorldVbo(vbo: Int, count: Int) {
        if (vbo == 0 || count == 0) return
        val stride = StereoWorldScene.FLOATS_PER_VERTEX * 4
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, stride, 0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 3, GLES30.GL_FLOAT, false, stride, 12)
        GLES30.glEnableVertexAttribArray(2)
        GLES30.glVertexAttribPointer(2, 3, GLES30.GL_FLOAT, false, stride, 24)
        GLES30.glEnableVertexAttribArray(3)
        GLES30.glVertexAttribPointer(3, 1, GLES30.GL_FLOAT, false, stride, 36)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, count)
        GLES30.glDisableVertexAttribArray(0)
        GLES30.glDisableVertexAttribArray(1)
        GLES30.glDisableVertexAttribArray(2)
        GLES30.glDisableVertexAttribArray(3)
    }

    private fun drawEyeOverlay(gazeHot: Boolean) {
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glUseProgram(hudProgram)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(hudProgram, "uMode"), 0)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(hudProgram, "uHot"), if (gazeHot) 1f else 0f)
        GLES30.glUniform3f(GLES30.glGetUniformLocation(hudProgram, "uCueColor"), 0.29f, 0.87f, 0.20f)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, hudVbo)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 8, 0)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 6)
        GLES30.glDisableVertexAttribArray(0)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
    }

    private fun drawPeripheralCue(alpha: Float) {
        val c = feedbackCueRgb
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glUseProgram(hudProgram)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(hudProgram, "uMode"), 2)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(hudProgram, "uHot"), alpha)
        GLES30.glUniform3f(GLES30.glGetUniformLocation(hudProgram, "uCueColor"), c[0], c[1], c[2])
        GLES30.glUniform1i(GLES30.glGetUniformLocation(hudProgram, "uCueShape"), feedbackCueShape)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, hudVbo)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 8, 0)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 6)
        GLES30.glDisableVertexAttribArray(0)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
    }

    private fun drawGazeRecenterRing(progress: Float, aspect: Float) {
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glUseProgram(hudProgram)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(hudProgram, "uMode"), 3)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(hudProgram, "uHot"), progress.coerceIn(0f, 1f))
        GLES30.glUniform1f(GLES30.glGetUniformLocation(hudProgram, "uAspect"), aspect.coerceIn(0.25f, 4f))
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, hudVbo)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 8, 0)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 6)
        GLES30.glDisableVertexAttribArray(0)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
    }

    private fun drawSeptumDivider(leftW: Int, rightX: Int) {
        val gapX = leftW
        val gapW = (rightX - leftW).coerceAtLeast(4)
        GLES30.glEnable(GLES30.GL_SCISSOR_TEST)
        GLES30.glScissor(gapX, 0, gapW, surfaceHeight)
        GLES30.glClearColor(0.059f, 0.090f, 0.165f, 1f) // #0F172A Stealth Obsidian septum
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
    }

    private fun drainPendingPlayerBlocks() {
        while (true) {
            val spec = playerBlocks.poll() ?: break
            val mesh = StereoWorldScene.buildPlayerBlockMesh(spec.color, spec.emissive)
            val vbo = uploadFloatArray(mesh)
            playerBlockVbos += vbo to (mesh.size / StereoWorldScene.FLOATS_PER_VERTEX)
            playerBlockAnchors += Triple(spec.x, spec.y, spec.z)
        }
    }

    private fun uploadSceneBuffers(scene: WorldGeometry) {
        staticVbo = uploadFloatArray(scene.staticVertices)
        staticVertCount = scene.staticVertices.size / StereoWorldScene.FLOATS_PER_VERTEX
        particleVbo = uploadFloatArray(scene.particles)
        particleCount = scene.particles.size / StereoWorldScene.FLOATS_PER_PARTICLE
        dynamicVbos = IntArray(scene.dynamicProps.size)
        dynamicVertCounts = IntArray(scene.dynamicProps.size)
        for (i in scene.dynamicProps.indices) {
            val v = scene.dynamicProps[i].vertices
            dynamicVbos[i] = uploadFloatArray(v)
            dynamicVertCounts[i] = v.size / StereoWorldScene.FLOATS_PER_VERTEX
        }
    }

    private fun releaseSceneBuffers() {
        val ids = mutableListOf<Int>()
        if (staticVbo != 0) ids += staticVbo
        if (particleVbo != 0) ids += particleVbo
        ids += dynamicVbos.filter { it != 0 }
        playerBlockVbos.forEach { if (it.first != 0) ids += it.first }
        if (ids.isNotEmpty()) {
            val arr = ids.toIntArray()
            GLES30.glDeleteBuffers(arr.size, arr, 0)
        }
        staticVbo = 0
        particleVbo = 0
        dynamicVbos = IntArray(0)
        dynamicVertCounts = IntArray(0)
        playerBlockVbos.clear()
        playerBlockAnchors.clear()
    }

    private fun uploadFloatArray(values: FloatArray): Int {
        val ids = IntArray(1)
        GLES30.glGenBuffers(1, ids, 0)
        val bb: FloatBuffer = ByteBuffer.allocateDirect(values.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .put(values)
        bb.position(0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, ids[0])
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, values.size * 4, bb, GLES30.GL_STATIC_DRAW)
        return ids[0]
    }

    private fun buildProgram(vertSrc: String, fragSrc: String): Int {
        val vs = compileShader(GLES30.GL_VERTEX_SHADER, vertSrc)
        val fs = compileShader(GLES30.GL_FRAGMENT_SHADER, fragSrc)
        if (vs == 0 || fs == 0) {
            if (vs != 0) GLES30.glDeleteShader(vs)
            if (fs != 0) GLES30.glDeleteShader(fs)
            return 0
        }
        val prog = GLES30.glCreateProgram()
        GLES30.glAttachShader(prog, vs)
        GLES30.glAttachShader(prog, fs)
        GLES30.glLinkProgram(prog)
        GLES30.glDeleteShader(vs)
        GLES30.glDeleteShader(fs)
        val status = IntArray(1)
        GLES30.glGetProgramiv(prog, GLES30.GL_LINK_STATUS, status, 0)
        if (status[0] == 0) {
            GLES30.glDeleteProgram(prog)
            return 0
        }
        return prog
    }

    private fun compileShader(type: Int, src: String): Int {
        val sh = GLES30.glCreateShader(type)
        GLES30.glShaderSource(sh, src)
        GLES30.glCompileShader(sh)
        val status = IntArray(1)
        GLES30.glGetShaderiv(sh, GLES30.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            GLES30.glDeleteShader(sh)
            return 0
        }
        return sh
    }

    companion object {
        private const val SKY_VERT = """#version 300 es
layout(location = 0) in vec2 aPos;
out vec2 vNdc;
void main() {
    vNdc = aPos;
    gl_Position = vec4(aPos, 0.9999, 1.0);
}"""

        private const val SKY_FRAG = """#version 300 es
precision mediump float;
in vec2 vNdc;
uniform vec3 uSkyTop;
uniform vec3 uSkyMid;
uniform vec3 uSkyHorizon;
uniform vec3 uSunDir;
uniform vec3 uSunColor;
uniform vec3 uCamForward;
uniform float uTime;
uniform int uMood;
out vec4 outColor;

float hash21(vec2 p) {
    p = fract(p * vec2(123.34, 456.21));
    p += dot(p, p + 45.32);
    return fract(p.x * p.y);
}

void main() {
    vec3 f = normalize(uCamForward);
    vec3 right = normalize(cross(f, vec3(0.0, 1.0, 0.0)));
    vec3 up = cross(right, f);
    vec3 dir = normalize(f + right * (vNdc.x * 0.85) + up * (vNdc.y * 0.62));

    float h = clamp(dir.y * 0.5 + 0.5, 0.0, 1.0);
    float upBand = clamp(dir.y, 0.0, 1.0);
    vec3 col = mix(uSkyHorizon, uSkyMid, smoothstep(0.0, 0.34, upBand));
    col = mix(col, uSkyTop, smoothstep(0.28, 0.88, upBand));

    // Stylized glowing sun/moon disc & halo
    vec3 sDir = normalize(uSunDir);
    float sunDot = max(dot(dir, sDir), 0.0);
    col += uSunColor * (pow(sunDot, 16.0) * 0.38 + smoothstep(0.991, 0.997, sunDot) * 0.95);

    // Animated aurora ribbons for alpine snow (mood 4) and observatory (mood 1)
    if (uMood == 4 && dir.y > 0.05) {
        float wave = sin(dir.x * 5.0 + uTime * 0.7) * 0.14 + sin(dir.x * 11.0 - uTime * 0.4) * 0.05;
        float band = exp(-pow((dir.y - 0.32 - wave) * 6.5, 2.0));
        vec3 aCol = mix(vec3(0.18, 0.92, 0.52), vec3(0.55, 0.38, 0.98), clamp(dir.x * 0.5 + 0.5, 0.0, 1.0));
        col += aCol * band * 0.68;
    }

    // Crisp twinkling stars for cosmic / aurora / orbital / twilight skies
    if ((uMood == 1 || uMood == 4 || uMood == 6 || uMood == 8 || uMood == 9) && dir.y > -0.1) {
        vec2 starUv = vec2(atan(dir.z, dir.x), asin(clamp(dir.y, -1.0, 1.0))) * 46.0;
        vec2 id = floor(starUv);
        vec2 gv = fract(starUv) - 0.5;
        float r = hash21(id);
        if (r > 0.93) {
            float tw = 0.65 + 0.35 * sin(uTime * 3.0 + r * 40.0);
            float d = length(gv);
            col += vec3(0.92, 0.96, 1.0) * smoothstep(0.24, 0.02, d) * tw;
        }
    }

    // Soft underwater caustic shimmer (mood 2)
    if (uMood == 2) {
        float rays = pow(max(0.0, sin(dir.x * 10.0 + uTime * 0.8 + dir.y * 4.0) * cos(dir.z * 8.0 - uTime * 0.5)), 2.0);
        col += vec3(0.20, 0.62, 0.66) * rays * clamp(h, 0.0, 1.0) * 0.32;
    }
    outColor = vec4(clamp(col, 0.0, 1.0), 1.0);
}"""

        private const val WORLD_VERT = """#version 300 es
layout(location = 0) in vec3 aPos;
layout(location = 1) in vec3 aNormal;
layout(location = 2) in vec3 aColor;
layout(location = 3) in float aEmissive;

uniform mat4 uMvp;
uniform mat4 uModel;

out vec3 vWorldPos;
out vec3 vNormal;
out vec3 vColor;
out float vEmissive;

void main() {
    vec4 wp = uModel * vec4(aPos, 1.0);
    vWorldPos = wp.xyz;
    vNormal = normalize(mat3(uModel) * aNormal);
    vColor = aColor;
    vEmissive = aEmissive;
    gl_Position = uMvp * vec4(aPos, 1.0);
}"""

        private const val WORLD_FRAG = """#version 300 es
precision mediump float;
in vec3 vWorldPos;
in vec3 vNormal;
in vec3 vColor;
in float vEmissive;

uniform vec3 uSunDir;
uniform vec3 uSunColor;
uniform vec3 uSkyAmbient;
uniform vec3 uGroundBounce;
uniform vec3 uFogColor;
uniform float uFogDensity;
uniform vec3 uCamPos;
uniform float uPulse;
uniform float uScreenBounce;

out vec4 outColor;

void main() {
    vec3 n = normalize(vNormal);
    vec3 v = normalize(uCamPos - vWorldPos);
    vec3 l = normalize(uSunDir);

    float ndl = max(dot(n, l), 0.0);
    float hemi = n.y * 0.5 + 0.5;
    vec3 ambient = mix(uGroundBounce, uSkyAmbient, hemi) * 0.64;
    vec3 diffuse = uSunColor * ndl * 0.78;

    float fresnel = pow(1.0 - max(dot(n, v), 0.0), 3.0);
    float isCrystal = max(step(0.25, vEmissive), step(0.18, vColor.g - vColor.r * 0.75));
    vec3 halfV = normalize(l + v);
    float shininess = mix(22.0, 48.0, isCrystal);
    float specStrength = mix(0.18, 0.42, isCrystal);
    float spec = pow(max(dot(n, halfV), 0.0), shininess) * specStrength;
    vec3 coolRim = vec3(0.42, 0.72, 0.96) * fresnel * mix(0.20, 0.38, isCrystal);
    vec3 sunRim = uSunColor * fresnel * 0.14;

    // Soft directional screen-bounce glow inside Obsidian Cinema hall (zero when Full-3D hides hall).
    vec3 toScreen = vec3(0.0, 3.8, -10.0) - vWorldPos;
    float sDist = length(toScreen);
    vec3 sDir = toScreen / max(sDist, 0.1);
    float sAtten = 1.0 / (1.0 + 0.012 * sDist * sDist);
    float sNdl = max(dot(n, sDir), 0.18);
    vec3 bounceCol = vec3(0.24, 0.84, 0.58) * (uScreenBounce * sAtten * sNdl);

    vec3 lit = vColor * (ambient + diffuse + bounceCol) + uSunColor * spec + coolRim + sunRim;
    vec3 glow = vColor * vEmissive * (1.08 * uPulse) + coolRim * (0.28 * vEmissive);
    vec3 shaded = mix(lit, glow, clamp(vEmissive, 0.0, 1.0));

    float dist = length(uCamPos - vWorldPos);
    float fogAmt = 1.0 - exp(-pow(dist * uFogDensity, 1.6));
    vec3 finalRgb = mix(shaded, uFogColor, clamp(fogAmt, 0.0, 0.88));
    outColor = vec4(clamp(finalRgb, 0.0, 1.0), 1.0);
}"""

        private const val PARTICLE_VERT = """#version 300 es
layout(location = 0) in vec3 aPos;
layout(location = 1) in vec2 aPhaseSize;
layout(location = 2) in vec3 aColor;

uniform mat4 uMvp;
uniform float uTime;
uniform int uMood;

out vec3 vColor;
out float vAlpha;

void main() {
    vec3 p = aPos;
    float ph = aPhaseSize.x;
    if (uMood == 2) {
        p.y = mod(p.y + uTime * 1.1 + ph, 12.0);
        p.x += sin(uTime * 1.4 + ph) * 0.4;
    } else if (uMood == 4) {
        p.y = mod(p.y - uTime * 1.2 + ph, 12.0);
        p.x += sin(uTime * 0.9 + ph) * 0.6;
    } else if (uMood == 1 || uMood == 6) {
        // Gentle cosmic twinkle in place
    } else {
        p.y += sin(uTime * 1.1 + ph) * 0.65;
        p.x += cos(uTime * 0.8 + ph) * 0.45;
    }
    gl_Position = uMvp * vec4(p, 1.0);
    float dist = max(gl_Position.w, 1.0);
    gl_PointSize = clamp(aPhaseSize.y * 12.0 / dist, 2.5, 22.0);
    vColor = aColor;
    vAlpha = 0.48 + 0.45 * sin(uTime * 2.6 + ph);
}"""

        private const val PARTICLE_FRAG = """#version 300 es
precision mediump float;
in vec3 vColor;
in float vAlpha;
out vec4 outColor;

void main() {
    vec2 c = gl_PointCoord - vec2(0.5);
    float r = length(c);
    float soft = smoothstep(0.5, 0.04, r);
    outColor = vec4(vColor, soft * vAlpha);
}"""

        private const val HUD_VERT = """#version 300 es
layout(location = 0) in vec2 aPos;
out vec2 vUv;
void main() {
    vUv = aPos * 0.5 + 0.5;
    gl_Position = vec4(aPos, 0.0, 1.0);
}"""

        private const val HUD_FRAG = """#version 300 es
precision mediump float;
in vec2 vUv;
uniform int uMode;
uniform float uHot;
uniform vec3 uCueColor;
uniform int uCueShape;
uniform float uAspect;
out vec4 outColor;

void main() {
    if (uMode == 1) {
        outColor = vec4(0.059, 0.090, 0.165, clamp(uHot, 0.0, 1.0));
        return;
    }
    vec2 p = vUv * 2.0 - 1.0;
    if (uMode == 3) {
        // Opt-in 2s look-straight-down gaze-recenter progress ring (clockwise from 12 o'clock)
        vec2 pa = vec2(p.x * max(uAspect, 0.25), p.y);
        float d = length(pa);
        float ringR = 0.11;
        float track = 1.0 - smoothstep(0.003, 0.014, abs(d - ringR));
        if (track <= 0.001) discard;
        float angle = atan(pa.x, pa.y);
        float normAng = (angle < 0.0) ? (angle + 6.2831853) / 6.2831853 : angle / 6.2831853;
        float filled = step(normAng, clamp(uHot, 0.0, 1.0));
        vec3 trackCol = vec3(0.392, 0.455, 0.545);
        vec3 fillCol = vec3(0.290, 0.871, 0.196);
        outColor = vec4(mix(trackCol, fillCol, filled), track * mix(0.38, 0.96, filled));
        return;
    }
    if (uMode == 2) {
        // Pure-GL peripheral confirmation pulse (outer lens ring 0.76..0.98, zero center clutter)
        float r = length(p);
        float band = smoothstep(0.76, 0.88, r) * (1.0 - smoothstep(0.95, 1.04, r));
        float glow = smoothstep(0.72, 0.96, r) * 0.35;
        float shapeMask = 1.0;
        if (uCueShape == 1) {
            shapeMask = smoothstep(0.15, 0.45, p.x);
        } else if (uCueShape == 2) {
            shapeMask = smoothstep(0.15, 0.45, -p.x);
        } else if (uCueShape == 3) {
            shapeMask = (1.0 - smoothstep(0.35, 0.55, abs(p.x))) * smoothstep(0.68, 0.82, abs(p.y));
        }
        float alpha = clamp((band * 0.85 + glow) * shapeMask * uHot, 0.0, 0.88);
        outColor = vec4(uCueColor, alpha);
        return;
    }
    float edge = smoothstep(0.82, 1.38, dot(p, p));
    float d = length(p);
    float ringR = mix(0.032, 0.052, uHot);
    float ring = smoothstep(0.012, 0.002, abs(d - ringR));
    vec3 reticleCol = mix(vec3(1.0), vec3(0.29, 0.87, 0.20), uHot);
    vec3 col = mix(vec3(0.059, 0.090, 0.165), reticleCol, ring);
    float alpha = max(edge * 0.58, ring * 0.92);
    outColor = vec4(col, alpha);
}"""

        private const val PREWARP_FRAG = """#version 300 es
precision mediump float;
in vec2 vUv;
uniform sampler2D uEyeTex;
uniform float uVignetteBoost;
out vec4 outColor;

vec2 brownConrady(vec2 ndc, float scale) {
    vec2 p = ndc * scale;
    float r2 = dot(p, p);
    float distort = 1.0 + 0.22 * r2 + 0.10 * r2 * r2;
    return (p * distort) * 0.5 + 0.5;
}

void main() {
    vec2 ndc = vUv * 2.0 - 1.0;
    vec2 uvR = brownConrady(ndc, 0.992);
    vec2 uvG = brownConrady(ndc, 1.000);
    vec2 uvB = brownConrady(ndc, 1.011);
    if (uvG.x < 0.0 || uvG.x > 1.0 || uvG.y < 0.0 || uvG.y > 1.0) {
        outColor = vec4(0.059, 0.090, 0.165, 1.0);
        return;
    }
    float r = texture(uEyeTex, clamp(uvR, 0.0, 1.0)).r;
    float g = texture(uEyeTex, uvG).g;
    float b = texture(uEyeTex, clamp(uvB, 0.0, 1.0)).b;
    float vig = 1.0 - uVignetteBoost * smoothstep(0.55, 1.25, dot(ndc, ndc));
    outColor = vec4(vec3(r, g, b) * vig, 1.0);
}"""

        private const val CINEMA_OES_VERT = """#version 300 es
layout(location = 0) in vec2 aPos;
uniform mat4 uStMatrix;
out vec2 vUv;
void main() {
    vec2 baseUv = aPos * 0.5 + 0.5;
    vUv = (uStMatrix * vec4(baseUv, 0.0, 1.0)).xy;
    gl_Position = vec4(aPos, 0.0, 1.0);
}"""

        private const val CINEMA_OES_FRAG = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision mediump float;
in vec2 vUv;
uniform samplerExternalOES uOesTex;
out vec4 outColor;
void main() {
    outColor = texture(uOesTex, clamp(vUv, 0.0, 1.0));
}"""

        private const val FALLBACK_REMOTE_PLAY_OES_FRAG = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision mediump float;
in vec2 vUv;
uniform samplerExternalOES uOesInputTex;
out vec4 outColor;
void main() {
    outColor = texture(uOesInputTex, clamp(vUv, 0.0, 1.0));
}"""

        private const val FALLBACK_PANINI_FRAG = """#version 300 es
precision highp float;
in vec2 vUv;
uniform sampler2D uUpscaled4kTex;
out vec4 outColor;
void main() {
    outColor = texture(uUpscaled4kTex, clamp(vUv, 0.0, 1.0));
}"""

        private const val CINEMA_SCREEN_VERT = """#version 300 es
layout(location = 0) in vec3 aPos;
layout(location = 1) in vec2 aUv;
uniform mat4 uMvp;
out vec2 vUv;
void main() {
    vUv = aUv;
    gl_Position = uMvp * vec4(aPos, 1.0);
}"""

        private const val DECK_VERT = """#version 300 es
layout(location = 0) in vec3 aPos;
layout(location = 1) in vec2 aUv;
uniform mat4 uMvp;
out vec2 vUv;
void main() {
    vUv = aUv;
    gl_Position = uMvp * vec4(aPos, 1.0);
}"""

        private const val DECK_FRAG = """#version 300 es
precision mediump float;
in vec2 vUv;
uniform sampler2D uDeckTex;
uniform vec4 uGazedRect;
uniform float uDwellProgress;
uniform float uAlpha;
out vec4 outColor;
void main() {
    // Flip V to match Android Bitmap row 0 (top) mapped onto curved deck bottom-to-top UVs.
    vec4 col = texture(uDeckTex, vec2(vUv.x, 1.0 - vUv.y));
    if (uDwellProgress > 0.001 &&
        vUv.x >= uGazedRect.x && vUv.x <= uGazedRect.z &&
        vUv.y >= uGazedRect.y && vUv.y <= uGazedRect.y + 0.024) {
        float fillX = mix(uGazedRect.x, uGazedRect.z, clamp(uDwellProgress, 0.0, 1.0));
        vec3 barCol = (vUv.x <= fillX) ? vec3(0.290, 0.871, 0.196) : vec3(0.118, 0.161, 0.231);
        outColor = vec4(barCol, uAlpha);
        return;
    }
    outColor = vec4(col.rgb, col.a * uAlpha);
}"""

        private const val CINEMA_SCREEN_FRAG = """#version 300 es
precision mediump float;
in vec2 vUv;
uniform sampler2D uCurrTex;
uniform sampler2D uPrevTex;
uniform vec2 uTexSize;
uniform float uBlend;
uniform float uEye;
uniform int uStereoMode;
uniform int uSgsrOn;
uniform int uInterpOn;
uniform float uParallaxNorm;
uniform int uHasVideo;
uniform float uTime;
uniform vec2 uContentScale;
uniform int uRotationDeg;
out vec4 outColor;

float lumaOf(vec3 c) {
    return dot(c, vec3(0.299, 0.587, 0.114));
}

vec3 demoReelFrame(vec2 uv, float t) {
    vec3 sky = mix(vec3(0.06, 0.10, 0.22), vec3(0.04, 0.26, 0.34), smoothstep(0.35, 1.0, uv.y));
    float sunDist = length((uv - vec2(0.5 + 0.08 * sin(t * 0.45), 0.62)) * vec2(1.75, 1.0));
    vec3 sun = vec3(0.29, 0.87, 0.20) * smoothstep(0.24, 0.03, sunDist) * 0.95;
    sun += vec3(0.96, 0.98, 0.92) * smoothstep(0.09, 0.02, sunDist);
    float horizon = smoothstep(0.42, 0.40, uv.y);
    float gridZ = 1.0 / max(0.44 - uv.y, 0.04);
    float gx = abs(fract((uv.x - 0.5) * gridZ * 0.85) - 0.5);
    float gy = abs(fract(gridZ * 0.35 - t * 1.1) - 0.5);
    float gridLine = smoothstep(0.06, 0.0, min(gx, gy));
    vec3 ground = mix(vec3(0.05, 0.08, 0.16), vec3(0.24, 0.78, 0.34), gridLine * 0.85);
    vec3 base = mix(sky + sun, ground, horizon);
    float bar = smoothstep(0.015, 0.0, abs(uv.x - fract(t * 0.18))) * 0.18;
    float pill = smoothstep(0.012, 0.0, abs(uv.y - 0.12)) * step(0.18, uv.x) * step(uv.x, 0.82) * 0.35;
    return clamp(base + vec3(bar + pill * 0.3, bar * 0.8 + pill, bar * 0.3 + pill * 0.4), 0.0, 1.0);
}

vec3 sampleVideoInterp(vec2 uv) {
    vec2 clamped = clamp(uv, 0.0, 1.0);
    if (uHasVideo == 0) {
        return demoReelFrame(clamped, uTime);
    }
    vec3 curr = texture(uCurrTex, clamped).rgb;
    if (uInterpOn == 0 || uBlend >= 0.99) {
        return curr;
    }
    // Lightweight motion-compensated optical-flow frame fill with hard-cut reset (MAD > 0.18).
    vec2 px = 1.0 / max(uTexSize, vec2(64.0));
    vec2 stepUv = px * 4.0;
    vec2 cands[5];
    cands[0] = vec2(0.0, 0.0);
    cands[1] = vec2(stepUv.x, 0.0);
    cands[2] = vec2(-stepUv.x, 0.0);
    cands[3] = vec2(0.0, stepUv.y);
    cands[4] = vec2(0.0, -stepUv.y);

    float bestMad = 9.0;
    vec2 bestMv = vec2(0.0);
    for (int i = 0; i < 5; i++) {
        vec2 mv = cands[i];
        float diff = 0.0;
        vec3 p0 = texture(uPrevTex, clamp(clamped + mv, 0.0, 1.0)).rgb;
        vec3 p1 = texture(uPrevTex, clamp(clamped + mv + vec2(px.x * 2.0, 0.0), 0.0, 1.0)).rgb;
        vec3 p2 = texture(uPrevTex, clamp(clamped + mv + vec2(0.0, px.y * 2.0), 0.0, 1.0)).rgb;
        vec3 c1 = texture(uCurrTex, clamp(clamped + vec2(px.x * 2.0, 0.0), 0.0, 1.0)).rgb;
        vec3 c2 = texture(uCurrTex, clamp(clamped + vec2(0.0, px.y * 2.0), 0.0, 1.0)).rgb;
        diff = (abs(lumaOf(curr - p0)) + abs(lumaOf(c1 - p1)) + abs(lumaOf(c2 - p2))) / 3.0;
        if (diff < bestMad) {
            bestMad = diff;
            bestMv = mv;
        }
    }
    if (bestMad > 0.18) {
        return curr;
    }
    vec3 prevWarp = texture(uPrevTex, clamp(clamped + bestMv * (1.0 - uBlend), 0.0, 1.0)).rgb;
    vec3 currWarp = texture(uCurrTex, clamp(clamped - bestMv * uBlend, 0.0, 1.0)).rgb;
    return mix(prevWarp, currWarp, clamp(uBlend, 0.0, 1.0));
}

float depthProxy(vec2 uv, vec3 col) {
    float hPrior = 1.0 - smoothstep(0.05, 0.95, uv.y);
    float centerBoost = exp(-dot(uv - vec2(0.5, 0.45), uv - vec2(0.5, 0.45)) * 2.2);
    float warm = clamp((col.r - col.b) * 0.5 + 0.5, 0.0, 1.0);
    return clamp(0.45 * hPrior + 0.30 * centerBoost + 0.25 * warm, 0.0, 1.0);
}

vec3 sampleSgsr(vec2 uv) {
    vec3 center = sampleVideoInterp(uv);
    if (uSgsrOn == 0) {
        return center;
    }
    vec2 px = 1.0 / max(uTexSize, vec2(64.0));
    vec3 nw = sampleVideoInterp(uv + vec2(-px.x, -px.y));
    vec3 ne = sampleVideoInterp(uv + vec2( px.x, -px.y));
    vec3 sw = sampleVideoInterp(uv + vec2(-px.x,  px.y));
    vec3 se = sampleVideoInterp(uv + vec2( px.x,  px.y));

    float lC = lumaOf(center);
    float lNW = lumaOf(nw);
    float lNE = lumaOf(ne);
    float lSW = lumaOf(sw);
    float lSE = lumaOf(se);

    float avg = 0.25 * (lNW + lNE + lSW + lSE);
    float edge = abs(lNW - lSE) + abs(lNE - lSW);
    float sharpAmt = clamp(0.55 - edge * 0.35, 0.15, 0.55);
    vec3 minC = min(center, min(min(nw, ne), min(sw, se)));
    vec3 maxC = max(center, max(max(nw, ne), max(sw, se)));
    vec3 enhanced = center + (lC - avg) * sharpAmt;
    return clamp(enhanced, minC, maxC);
}

vec2 applyRotationDeg(vec2 uv, int deg) {
    if (deg == 90) {
        // 90 deg CW display rotation: screen top (0.5, 1.0) samples buffer left (0.0, 0.5).
        return vec2(1.0 - uv.y, uv.x);
    }
    if (deg == 180) {
        return vec2(1.0 - uv.x, 1.0 - uv.y);
    }
    if (deg == 270) {
        // 270 deg CW (90 deg CCW): screen top (0.5, 1.0) samples buffer right (1.0, 0.5).
        return vec2(uv.y, 1.0 - uv.x);
    }
    return uv;
}

void main() {
    vec2 fitUv = (vUv - 0.5) / max(uContentScale, vec2(0.05)) + 0.5;
    if (fitUv.x < 0.0 || fitUv.x > 1.0 || fitUv.y < 0.0 || fitUv.y > 1.0) {
        outColor = vec4(0.059, 0.090, 0.165, 1.0);
        return;
    }
    // Split eyes or compute horizontal DIBR disparity in display space BEFORE rotating buffer UVs.
    vec2 eyeUv = fitUv;
    bool isAnaglyph = (uStereoMode == 5);
    if (uStereoMode == 1 || uStereoMode == 2 || uStereoMode == 6 || uStereoMode == 9) {
        // FULL_SBS (1), HALF_SBS (2), VR180_SBS (6), VR360_SBS (9): left half L, right half R.
        eyeUv = (uEye > 0.5) ? vec2(0.5 + fitUv.x * 0.5, fitUv.y) : vec2(fitUv.x * 0.5, fitUv.y);
    } else if (uStereoMode == 3 || uStereoMode == 4 || uStereoMode == 8) {
        // FULL_OU (3), HALF_OU (4), VR360_OU (8): top half L, bottom half R.
        eyeUv = (uEye > 0.5) ? vec2(fitUv.x, fitUv.y * 0.5) : vec2(fitUv.x, 0.5 + fitUv.y * 0.5);
    } else if (uStereoMode == 0 && abs(uEye) > 0.5) {
        // Real-time 2D->3D DIBR warp (<= 1.5 deg comfort cap) strictly horizontal in display space.
        vec2 c0Uv = applyRotationDeg(fitUv, uRotationDeg);
        vec3 c0 = sampleVideoInterp(c0Uv);
        float d0 = depthProxy(fitUv, c0);
        float shift = uEye * uParallaxNorm * (d0 - 0.50);
        vec2 shiftedFit = clamp(vec2(fitUv.x + shift, fitUv.y), 0.0, 1.0);
        vec3 c1 = sampleVideoInterp(applyRotationDeg(shiftedFit, uRotationDeg));
        float d1 = depthProxy(shiftedFit, c1);
        eyeUv = (d1 < d0 - 0.15)
            ? clamp(vec2(fitUv.x + shift * 0.35, fitUv.y), 0.0, 1.0)
            : shiftedFit;
    }
    vec2 sampleUv = applyRotationDeg(eyeUv, uRotationDeg);
    vec3 rgb = sampleSgsr(sampleUv);
    if (isAnaglyph) {
        // Red-Cyan Anaglyph -> true binocular L/R eye separation with desaturated comfort tone.
        float eyeLuma = (uEye > 0.5) ? dot(rgb.gb, vec2(0.587, 0.413)) : rgb.r;
        rgb = mix(vec3(eyeLuma), rgb * 0.25 + vec3(eyeLuma * 0.75), 0.20);
    }
    outColor = vec4(clamp(rgb, 0.0, 1.0), 1.0);
}"""

        private const val CINEMA_WORLD_SLUG = "01-caliber-obsidian-cinema"
        private const val WORLD_FADE_MS = 350f
        private const val WALK_VIGNETTE_MS = 520f
        internal const val MIN_VIDEO_FBO_W = 320
        internal const val MAX_VIDEO_FBO_W = 3840
        internal const val MIN_VIDEO_FBO_H = 180
        internal const val MAX_VIDEO_FBO_H = 2160
        private const val DEFAULT_VIDEO_FBO_W = 1280
        private const val DEFAULT_VIDEO_FBO_H = 720

        internal fun clampVideoFboDimensions(
            width: Int,
            height: Int,
            maxTextureSize: Int,
        ): Pair<Int, Int> {
            val safeMaxTex = maxTextureSize.coerceAtLeast(64)
            val maxW = minOf(MAX_VIDEO_FBO_W, safeMaxTex)
            val maxH = minOf(MAX_VIDEO_FBO_H, safeMaxTex)
            val minW = minOf(MIN_VIDEO_FBO_W, maxW)
            val minH = minOf(MIN_VIDEO_FBO_H, maxH)
            var targetW = width.coerceAtLeast(1)
            var targetH = height.coerceAtLeast(1)
            if (targetW > maxW || targetH > maxH) {
                val scale = minOf(maxW.toDouble() / targetW.toDouble(), maxH.toDouble() / targetH.toDouble())
                targetW = (targetW * scale).toInt()
                targetH = (targetH * scale).toInt()
            }
            return targetW.coerceIn(minW, maxW) to targetH.coerceIn(minH, maxH)
        }
    }
}
