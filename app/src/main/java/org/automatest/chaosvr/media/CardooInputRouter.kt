// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.media

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure-Kotlin hands-free input router for CardoO VR Max (mechanical capacitive Action Button
 * + built-in Bluetooth headset media/volume buttons). Keeps all mode/display toggling inside
 * the headset so the wearer never has to remove the glasses to tap the phone screen.
 */
object CardooInputRouter {
    // Android KeyEvent integer codes (pure constants so JVM unit tests run without Robolectric).
    const val KEY_DPAD_LEFT = 21
    const val KEY_DPAD_RIGHT = 22
    const val KEY_DPAD_CENTER = 23
    const val KEY_VOLUME_UP = 24
    const val KEY_VOLUME_DOWN = 25
    const val KEY_SPACE = 62
    const val KEY_HEADSETHOOK = 79
    const val KEY_MEDIA_PLAY_PAUSE = 85
    const val KEY_MEDIA_NEXT = 87
    const val KEY_MEDIA_PREVIOUS = 88
    const val KEY_MEDIA_REWIND = 89
    const val KEY_MEDIA_FAST_FORWARD = 90
    const val KEY_MEDIA_PLAY = 126
    const val KEY_MEDIA_PAUSE = 127

    const val SEEK_STEP_MS = 15_000L

    const val DIEGETIC_SLOT_LOOK = 0
    const val DIEGETIC_SLOT_EXPERIENCE = 1
    const val DIEGETIC_SLOT_CINEMA = 2
    const val DIEGETIC_SLOT_TOGGLE_IMMERSIVE = 3
    const val DIEGETIC_SLOT_EXIT_VR = 4
    const val DIEGETIC_SLOT_COUNT = 5

    // 3D Stereo Control Deck geometry, dwell, nadir-open, and toast constants.
    const val DECK_DWELL_MS = 1_200L
    const val DECK_DWELL_COOLDOWN_MS = 350L
    const val DECK_NADIR_PITCH_DEG = -62f
    const val DECK_NADIR_EXIT_PITCH_DEG = -55f
    const val DECK_NADIR_DWELL_MS = 1_200L
    const val DECK_TOAST_DURATION_MS = 1_400L

    const val DECK_RADIUS_M = 2.4f
    const val DECK_Y_OFFSET_M = -0.15f
    const val DECK_ARC_HALF_DEG = 34f
    const val DECK_ARC_HALF_RAD = (DECK_ARC_HALF_DEG * PI / 180.0).toFloat()
    // Match 1024x512 (2:1) texture aspect ratio so rendered pixels remain square on the arc.
    const val DECK_HEIGHT_M = DECK_RADIUS_M * DECK_ARC_HALF_RAD
    const val DECK_TEX_WIDTH = 1024
    const val DECK_TEX_HEIGHT = 512
    const val TOAST_TEX_WIDTH = 512
    const val TOAST_TEX_HEIGHT = 96

    const val DECK_PAGE_CONTROL = 0
    const val DECK_PAGE_LIBRARY = 1
    const val DECK_PAGE_COUNT = 2

    // Page 1 (14 tiles: 4x3 grid + 2 wide bottom tiles).
    const val DECK_TILE_LOOK = 0
    const val DECK_TILE_EXPERIENCE = 1
    const val DECK_TILE_CINEMA = 2
    const val DECK_TILE_PAGE_LIBRARY = 3
    const val DECK_TILE_SEEK_BACK = 4
    const val DECK_TILE_PLAY_PAUSE = 5
    const val DECK_TILE_SEEK_FWD = 6
    const val DECK_TILE_TOGGLE_IMMERSIVE = 7
    const val DECK_TILE_AUTO_WALK = 8
    const val DECK_TILE_STEREO_MODE = 9
    const val DECK_TILE_RECLINE = 10
    const val DECK_TILE_RECENTER = 11
    const val DECK_TILE_RESUME = 12
    const val DECK_TILE_EXIT_VR = 13
    const val DECK_PAGE1_TILE_COUNT = 14

    // Page 2 Library Browser (4 sub-tabs + 8 item slots + 3 bottom nav = 15 tiles).
    const val DECK_LIBRARY_ITEMS_PER_PAGE = 8
    const val DECK_TILE_BACK_PAGE1 = 100
    const val DECK_TILE_P2_RESUME = 101
    const val DECK_TILE_P2_TAB_WORLDS = 102
    const val DECK_TILE_P2_TAB_RIDES = 103
    const val DECK_TILE_P2_TAB_MOVIES = 104
    const val DECK_TILE_P2_PREV = 105
    const val DECK_TILE_P2_NEXT = 106
    const val DECK_TILE_P2_ITEM_BASE = 200
    const val DECK_PAGE2_TILE_COUNT = 15

    private const val DECK_PAD_X = 24f
    private const val DECK_GRID_TOP = 84f
    private const val DECK_GRID_BOTTOM = 488f
    private const val DECK_GAP = 14f
    private const val DECK_COLS = 4
    private const val DECK_ROWS = 4

    const val HEAD_SHAKE_MIN_REVERSALS = 3
    const val HEAD_SHAKE_MIN_SWING_DEG = 18f
    const val HEAD_SHAKE_MIN_SPEED_DPS = 110f
    const val HEAD_SHAKE_WINDOW_MS = 900L
    const val HEAD_SHAKE_COOLDOWN_MS = 800L
    private const val HEAD_SHAKE_REBOUND_DEADBAND_DEG = 4f
    private const val HEAD_SHAKE_IDLE_DEADBAND_DEG = 0.8f

    const val MEDIUM_HOLD_MIN_MS = 700L
    const val MEDIUM_HOLD_MAX_MS = 999L
    const val RECENTER_HOLD_MIN_MS = 1_000L
    const val RECENTER_HOLD_MAX_MS = 1_800L
    const val GAZE_RECENTER_PITCH_DEG = -65f
    const val GAZE_RECENTER_EXIT_PITCH_DEG = -58f
    const val GAZE_RECENTER_DWELL_MS = 2_000L
    const val DEFAULT_MIN_KEY_INTERVAL_MS = 180L
    const val DEFAULT_DOUBLE_CLICK_WINDOW_MS = 450L
    const val DEFAULT_CONTACT_BOUNCE_MS = 35L
    const val FEEDBACK_CUE_DURATION_MS = DECK_TOAST_DURATION_MS

    const val CUE_SHAPE_RING = 0
    const val CUE_SHAPE_RIGHT_ARC = 1
    const val CUE_SHAPE_LEFT_ARC = 2
    const val CUE_SHAPE_DUAL_BARS = 3

    enum class FeedbackCueKind {
        MODE_SWITCH,
        CINEMA_FULL_3D,
        CINEMA_HALL,
        STEREO_CYCLE,
        RECENTER,
        TOOL_CYCLE,
        SEEK_FORWARD,
        SEEK_BACKWARD,
        PLAY_PAUSE,
        RESUME,
    }

    sealed class CardooCommand {
        object None : CardooCommand()
        object ToggleDiegeticMenu : CardooCommand()
        object ToggleCinemaViewMode : CardooCommand()
        object CycleStereoMode : CardooCommand()
        object NextItem : CardooCommand()
        object PrevItemOrSurround : CardooCommand()
        object CycleHotbar : CardooCommand()
        object BuildOrWalkPulse : CardooCommand()
        object Recenter : CardooCommand()
        object SeekForward : CardooCommand()
        object SeekBackward : CardooCommand()
        object TogglePlayPause : CardooCommand()
        object DeckNextPage : CardooCommand()
        object DeckPrevPage : CardooCommand()
        object DeckSelectGazed : CardooCommand()
    }

    data class DeckTileBounds(
        val id: Int,
        val page: Int,
        val leftPx: Float,
        val topPx: Float,
        val rightPx: Float,
        val bottomPx: Float,
    ) {
        fun containsPx(px: Float, py: Float): Boolean =
            px >= leftPx && px <= rightPx && py >= topPx && py <= bottomPx

        fun toGlUvRect(): FloatArray = floatArrayOf(
            leftPx / DECK_TEX_WIDTH.toFloat(),
            1f - bottomPx / DECK_TEX_HEIGHT.toFloat(),
            rightPx / DECK_TEX_WIDTH.toFloat(),
            1f - topPx / DECK_TEX_HEIGHT.toFloat(),
        )
    }

    enum class DeckLibraryTab {
        WORLDS,
        RIDES,
        MOVIES,
    }

    enum class DeckLibraryStatus(val label: String) {
        BUILT_IN("BUILT-IN"),
        OFFLINE("OFFLINE"),
        STREAM("STREAM"),
        SYNC_PC("SYNC PC"),
    }

    enum class DeckLibraryItemKind {
        WORLD,
        EXPERIENCE_CURATED,
        EXPERIENCE_EXTRA,
        MOVIE_LOCAL,
        MOVIE_REMOTE,
    }

    data class DeckWorldSummary(
        val slug: String,
        val title: String,
    )

    data class DeckLibraryEntry(
        val id: String,
        val title: String,
        val status: DeckLibraryStatus,
        val kind: DeckLibraryItemKind,
        val isActive: Boolean = false,
        val mediaFilename: String? = null,
        val stereoMode: CinemaStereoMode = CinemaStereoMode.REALTIME_2D_TO_3D,
        val expectedSizeBytes: Long = 0L,
    )

    data class DeckRenderState(
        val page: Int = DECK_PAGE_CONTROL,
        val activePillar: ChaosPillar = ChaosPillar.LOOK,
        val immersiveFullscreen: Boolean = false,
        val autoWalkEnabled: Boolean = false,
        val cinemaStereoLabel: String = "2D→3D",
        val reclineEnabled: Boolean = false,
        val cinemaPlaying: Boolean = false,
        val libraryTab: DeckLibraryTab = DeckLibraryTab.WORLDS,
        val libraryPage: Int = 0,
        val libraryPageCount: Int = 1,
        val worldCount: Int = 10,
        val rideCount: Int = ExperienceCatalog.ALL_EXPERIENCES.size,
        val movieCount: Int = 0,
        val libraryPageItems: List<DeckLibraryEntry> = emptyList(),
    )

    data class DeckDwellSnapshot(
        val tileId: Int,
        val progress: Float,
        val firedTileId: Int,
    )

    val PAGE1_TILES: List<DeckTileBounds> = buildList {
        val colW = (DECK_TEX_WIDTH - 2f * DECK_PAD_X - (DECK_COLS - 1) * DECK_GAP) / DECK_COLS
        val rowH = (DECK_GRID_BOTTOM - DECK_GRID_TOP - (DECK_ROWS - 1) * DECK_GAP) / DECK_ROWS
        fun tile(id: Int, row: Int, col: Int, colSpan: Int = 1): DeckTileBounds {
            val l = DECK_PAD_X + col * (colW + DECK_GAP)
            val t = DECK_GRID_TOP + row * (rowH + DECK_GAP)
            val r = l + colSpan * colW + (colSpan - 1) * DECK_GAP
            val b = t + rowH
            return DeckTileBounds(id, DECK_PAGE_CONTROL, l, t, r, b)
        }
        add(tile(DECK_TILE_LOOK, 0, 0))
        add(tile(DECK_TILE_EXPERIENCE, 0, 1))
        add(tile(DECK_TILE_CINEMA, 0, 2))
        add(tile(DECK_TILE_PAGE_LIBRARY, 0, 3))
        add(tile(DECK_TILE_SEEK_BACK, 1, 0))
        add(tile(DECK_TILE_PLAY_PAUSE, 1, 1))
        add(tile(DECK_TILE_SEEK_FWD, 1, 2))
        add(tile(DECK_TILE_TOGGLE_IMMERSIVE, 1, 3))
        add(tile(DECK_TILE_AUTO_WALK, 2, 0))
        add(tile(DECK_TILE_STEREO_MODE, 2, 1))
        add(tile(DECK_TILE_RECLINE, 2, 2))
        add(tile(DECK_TILE_RECENTER, 2, 3))
        add(tile(DECK_TILE_RESUME, 3, 0, colSpan = 2))
        add(tile(DECK_TILE_EXIT_VR, 3, 2, colSpan = 2))
    }

    val PAGE2_TILES: List<DeckTileBounds> = buildList {
        val colW = (DECK_TEX_WIDTH - 2f * DECK_PAD_X - (DECK_COLS - 1) * DECK_GAP) / DECK_COLS
        val rowH = (DECK_GRID_BOTTOM - DECK_GRID_TOP - (DECK_ROWS - 1) * DECK_GAP) / DECK_ROWS
        fun tile(id: Int, row: Int, col: Int, colSpan: Int = 1): DeckTileBounds {
            val l = DECK_PAD_X + col * (colW + DECK_GAP)
            val t = DECK_GRID_TOP + row * (rowH + DECK_GAP)
            val r = l + colSpan * colW + (colSpan - 1) * DECK_GAP
            val b = t + rowH
            return DeckTileBounds(id, DECK_PAGE_LIBRARY, l, t, r, b)
        }
        add(tile(DECK_TILE_P2_TAB_WORLDS, 0, 0))
        add(tile(DECK_TILE_P2_TAB_RIDES, 0, 1))
        add(tile(DECK_TILE_P2_TAB_MOVIES, 0, 2))
        add(tile(DECK_TILE_BACK_PAGE1, 0, 3))
        for (i in 0 until DECK_LIBRARY_ITEMS_PER_PAGE) {
            add(tile(DECK_TILE_P2_ITEM_BASE + i, 1 + i / DECK_COLS, i % DECK_COLS))
        }
        add(tile(DECK_TILE_P2_PREV, 3, 0))
        add(tile(DECK_TILE_P2_RESUME, 3, 1, colSpan = 2))
        add(tile(DECK_TILE_P2_NEXT, 3, 3))
    }

    fun libraryPageCount(itemCount: Int): Int =
        if (itemCount <= 0) 1 else (itemCount + DECK_LIBRARY_ITEMS_PER_PAGE - 1) / DECK_LIBRARY_ITEMS_PER_PAGE

    fun sliceLibraryPage(items: List<DeckLibraryEntry>, page: Int): List<DeckLibraryEntry> {
        if (items.isEmpty()) return emptyList()
        val safePage = page.coerceIn(0, libraryPageCount(items.size) - 1)
        val start = safePage * DECK_LIBRARY_ITEMS_PER_PAGE
        val end = minOf(start + DECK_LIBRARY_ITEMS_PER_PAGE, items.size)
        return items.subList(start, end)
    }

    fun buildLibraryEntries(
        tab: DeckLibraryTab,
        worlds: List<DeckWorldSummary>,
        activeWorldSlug: String,
        activePillar: ChaosPillar,
        activeExperienceId: String,
        activeCinemaMediaKey: String?,
        localExperiences: List<LocalMovieItem>,
        remoteExperiences: List<CompanionMediaItem>,
        localMovies: List<LocalMovieItem>,
        remoteMovies: List<CompanionMediaItem>,
    ): List<DeckLibraryEntry> = when (tab) {
        DeckLibraryTab.WORLDS -> worlds.map { w ->
            DeckLibraryEntry(
                id = w.slug,
                title = w.title,
                status = DeckLibraryStatus.BUILT_IN,
                kind = DeckLibraryItemKind.WORLD,
                isActive = w.slug == activeWorldSlug,
            )
        }
        DeckLibraryTab.RIDES -> buildList {
            val matchedLocalNames = mutableSetOf<String>()
            val remoteExpByName = remoteExperiences.associateBy { it.filename.lowercase() }
            for (exp in ExperienceCatalog.ALL_EXPERIENCES) {
                val active = activePillar == ChaosPillar.EXPERIENCE && activeExperienceId == exp.id
                if (exp.isBuiltInProcedural) {
                    add(
                        DeckLibraryEntry(
                            id = exp.id,
                            title = exp.title,
                            status = DeckLibraryStatus.BUILT_IN,
                            kind = DeckLibraryItemKind.EXPERIENCE_CURATED,
                            isActive = active,
                            stereoMode = exp.defaultStereoMode,
                        ),
                    )
                    continue
                }
                val remote = ExperienceCatalog.matchCompanionItem(exp, remoteExperiences)
                val local = ExperienceCatalog.matchLocalFileVerified(
                    exp,
                    localExperiences,
                    preferredFilename = remote?.filename,
                    expectedSizeBytes = remote?.sizeBytes ?: 0L,
                )
                if (local != null) {
                    matchedLocalNames += local.videoFile.name.lowercase()
                    add(
                        DeckLibraryEntry(
                            id = exp.id,
                            title = exp.title,
                            status = DeckLibraryStatus.OFFLINE,
                            kind = DeckLibraryItemKind.EXPERIENCE_CURATED,
                            isActive = active,
                            mediaFilename = local.videoFile.name,
                            stereoMode = local.detectedStereoMode,
                            expectedSizeBytes = remote?.sizeBytes ?: 0L,
                        ),
                    )
                } else if (remote != null) {
                    add(
                        DeckLibraryEntry(
                            id = exp.id,
                            title = exp.title,
                            status = DeckLibraryStatus.STREAM,
                            kind = DeckLibraryItemKind.EXPERIENCE_CURATED,
                            isActive = active,
                            mediaFilename = remote.filename,
                            stereoMode = remote.stereoMode,
                            expectedSizeBytes = remote.sizeBytes,
                        ),
                    )
                } else {
                    add(
                        DeckLibraryEntry(
                            id = exp.id,
                            title = exp.title,
                            status = DeckLibraryStatus.SYNC_PC,
                            kind = DeckLibraryItemKind.EXPERIENCE_CURATED,
                            isActive = active,
                            stereoMode = exp.defaultStereoMode,
                        ),
                    )
                }
            }
            for (extra in ExperienceCatalog.extraCompanionExperiences(remoteExperiences)) {
                val key = extra.filename.lowercase()
                val local = localExperiences.firstOrNull { it.videoFile.name.equals(extra.filename, ignoreCase = true) }
                val active = activePillar == ChaosPillar.EXPERIENCE && activeExperienceId == extra.id
                if (local != null && DownloadProgressFormatter.isExistingFileReady(true, local.sizeBytes, extra.sizeBytes)) {
                    matchedLocalNames += key
                    add(
                        DeckLibraryEntry(
                            id = extra.id,
                            title = extra.title,
                            status = DeckLibraryStatus.OFFLINE,
                            kind = DeckLibraryItemKind.EXPERIENCE_EXTRA,
                            isActive = active,
                            mediaFilename = local.videoFile.name,
                            stereoMode = local.detectedStereoMode,
                            expectedSizeBytes = extra.sizeBytes,
                        ),
                    )
                } else {
                    add(
                        DeckLibraryEntry(
                            id = extra.id,
                            title = extra.title,
                            status = DeckLibraryStatus.STREAM,
                            kind = DeckLibraryItemKind.EXPERIENCE_EXTRA,
                            isActive = active,
                            mediaFilename = extra.filename,
                            stereoMode = extra.stereoMode,
                            expectedSizeBytes = extra.sizeBytes,
                        ),
                    )
                }
            }
            for (local in localExperiences) {
                val key = local.videoFile.name.lowercase()
                if (key in matchedLocalNames) continue
                val remote = remoteExpByName[key]
                if (!DownloadProgressFormatter.isExistingFileReady(true, local.sizeBytes, remote?.sizeBytes ?: 0L)) continue
                matchedLocalNames += key
                val id = "local:${local.videoFile.name}"
                add(
                    DeckLibraryEntry(
                        id = id,
                        title = local.title,
                        status = DeckLibraryStatus.OFFLINE,
                        kind = DeckLibraryItemKind.EXPERIENCE_EXTRA,
                        isActive = activePillar == ChaosPillar.EXPERIENCE && activeExperienceId == id,
                        mediaFilename = local.videoFile.name,
                        stereoMode = local.detectedStereoMode,
                        expectedSizeBytes = remote?.sizeBytes ?: 0L,
                    ),
                )
            }
        }
        DeckLibraryTab.MOVIES -> buildList {
            val remoteByName = remoteMovies.associateBy { it.filename.lowercase() }
            val seen = mutableSetOf<String>()
            for (local in localMovies) {
                val key = local.videoFile.name.lowercase()
                val remote = remoteByName[key]
                if (!DownloadProgressFormatter.isExistingFileReady(true, local.sizeBytes, remote?.sizeBytes ?: 0L)) continue
                seen += key
                add(
                    DeckLibraryEntry(
                        id = "local:${local.videoFile.name}",
                        title = local.title,
                        status = DeckLibraryStatus.OFFLINE,
                        kind = DeckLibraryItemKind.MOVIE_LOCAL,
                        isActive = activePillar == ChaosPillar.CINEMA &&
                            activeCinemaMediaKey != null &&
                            activeCinemaMediaKey.equals(local.videoFile.name, ignoreCase = true),
                        mediaFilename = local.videoFile.name,
                        stereoMode = local.detectedStereoMode,
                        expectedSizeBytes = remote?.sizeBytes ?: 0L,
                    ),
                )
            }
            for (remote in remoteMovies) {
                val key = remote.filename.lowercase()
                if (!seen.add(key)) continue
                add(
                    DeckLibraryEntry(
                        id = remote.id,
                        title = remote.title,
                        status = DeckLibraryStatus.STREAM,
                        kind = DeckLibraryItemKind.MOVIE_REMOTE,
                        isActive = activePillar == ChaosPillar.CINEMA &&
                            activeCinemaMediaKey != null &&
                            activeCinemaMediaKey.equals(remote.filename, ignoreCase = true),
                        mediaFilename = remote.filename,
                        stereoMode = remote.stereoMode,
                        expectedSizeBytes = remote.sizeBytes,
                    ),
                )
            }
        }
    }

    fun tilesForPage(page: Int): List<DeckTileBounds> =
        if (page == DECK_PAGE_LIBRARY) PAGE2_TILES else PAGE1_TILES

    fun tileBoundsById(tileId: Int, page: Int): DeckTileBounds? =
        tilesForPage(page).firstOrNull { it.id == tileId }

    fun hitTestDeckUv(u: Float, v: Float, page: Int): Int {
        if (!u.isFinite() || !v.isFinite() || u < 0f || u > 1f || v < 0f || v > 1f) return -1
        val px = u * DECK_TEX_WIDTH.toFloat()
        val py = (1f - v) * DECK_TEX_HEIGHT.toFloat()
        return tilesForPage(page).firstOrNull { it.containsPx(px, py) }?.id ?: -1
    }

    fun hitTestDeckState(u: Float, v: Float, state: DeckRenderState): Int {
        val raw = hitTestDeckUv(u, v, state.page)
        if (state.page == DECK_PAGE_LIBRARY && raw >= DECK_TILE_P2_ITEM_BASE) {
            val slot = raw - DECK_TILE_P2_ITEM_BASE
            if (slot >= state.libraryPageItems.size) return -1
        }
        return raw
    }

    /**
     * Exact ray-cylinder intersection against the yaw-anchored curved Control Deck.
     * Local deck frame places center straight along -Z at radius [radiusM], arc ±[halfArcRad],
     * height ±[halfHeightM]. Returns (u, v) in [0, 1] (u left->right, v bottom->top) or null.
     */
    fun raycastCurvedDeckUv(
        rayOriginX: Float,
        rayOriginY: Float,
        rayOriginZ: Float,
        rayDirX: Float,
        rayDirY: Float,
        rayDirZ: Float,
        anchorX: Float,
        anchorY: Float,
        anchorZ: Float,
        anchorYawRad: Float,
        radiusM: Float = DECK_RADIUS_M,
        halfArcRad: Float = DECK_ARC_HALF_RAD,
        halfHeightM: Float = DECK_HEIGHT_M * 0.5f,
    ): Pair<Float, Float>? {
        val out = FloatArray(2)
        return if (raycastCurvedDeckUv(
                rayOriginX, rayOriginY, rayOriginZ,
                rayDirX, rayDirY, rayDirZ,
                anchorX, anchorY, anchorZ, anchorYawRad,
                radiusM, halfArcRad, halfHeightM, out,
            )
        ) {
            out[0] to out[1]
        } else {
            null
        }
    }

    /**
     * Computes world-space anchor yaw (radians) so the curved Deck center direction
     * `(sin(yaw), 0, -cos(yaw))` matches horizontal forward `(forwardX, forwardZ)`
     * under `Matrix.rotateM(..., -yawDeg, 0, 1, 0)`. Falls back cleanly near zenith/nadir.
     */
    fun computeDeckAnchorYawRad(
        forwardX: Float,
        forwardZ: Float,
        fallbackYawRad: Float = 0f,
    ): Float {
        val len = sqrt(forwardX * forwardX + forwardZ * forwardZ)
        if (!len.isFinite() || len < 0.1f) return fallbackYawRad
        return atan2(forwardX, -forwardZ)
    }

    /**
     * Zero-allocation ray-cylinder intersection against the yaw-anchored curved Control Deck.
     * Tests `t0` and `t1` independently and rejects back-face hits (`hx * dx + hz * dz <= 0`)
     * so both walking past the deck and stepping > radiusM behind the center behave cleanly.
     * Writes (u, v) in [0, 1] into [outUv] and returns true on hit.
     */
    fun raycastCurvedDeckUv(
        rayOriginX: Float,
        rayOriginY: Float,
        rayOriginZ: Float,
        rayDirX: Float,
        rayDirY: Float,
        rayDirZ: Float,
        anchorX: Float,
        anchorY: Float,
        anchorZ: Float,
        anchorYawRad: Float,
        radiusM: Float = DECK_RADIUS_M,
        halfArcRad: Float = DECK_ARC_HALF_RAD,
        halfHeightM: Float = DECK_HEIGHT_M * 0.5f,
        outUv: FloatArray,
    ): Boolean {
        val dirLen = sqrt(rayDirX * rayDirX + rayDirY * rayDirY + rayDirZ * rayDirZ)
        if (!dirLen.isFinite() || dirLen < 1e-5f || radiusM <= 0f || halfArcRad <= 0f || halfHeightM <= 0f) {
            return false
        }
        val dxW = rayDirX / dirLen
        val dy = rayDirY / dirLen
        val dzW = rayDirZ / dirLen
        val oxW = rayOriginX - anchorX
        val oy = rayOriginY - anchorY
        val ozW = rayOriginZ - anchorZ

        val cy = cos(anchorYawRad)
        val sy = sin(anchorYawRad)
        val ox = oxW * cy + ozW * sy
        val oz = -oxW * sy + ozW * cy
        val dx = dxW * cy + dzW * sy
        val dz = -dxW * sy + dzW * cy

        val a = dx * dx + dz * dz
        if (a < 1e-6f) return false
        val b = 2f * (ox * dx + oz * dz)
        val c = ox * ox + oz * oz - radiusM * radiusM
        val disc = b * b - 4f * a * c
        if (disc < 0f) return false
        val sqrtDisc = sqrt(disc)
        val t0 = (-b - sqrtDisc) / (2f * a)
        val t1 = (-b + sqrtDisc) / (2f * a)
        var i = 0
        while (i < 2) {
            val t = if (i == 0) t0 else t1
            i++
            if (t <= 0.05f) continue
            val hx = ox + dx * t
            val hy = oy + dy * t
            val hz = oz + dz * t
            // Front (concave interior) face only: outward radial normal dot ray direction must be > 0.
            if (hx * dx + hz * dz <= 0f) continue
            if (abs(hy) > halfHeightM) continue
            val angle = atan2(hx, -hz)
            if (!angle.isFinite() || abs(angle) > halfArcRad) continue
            outUv[0] = ((angle + halfArcRad) / (2f * halfArcRad)).coerceIn(0f, 1f)
            outUv[1] = ((hy + halfHeightM) / (2f * halfHeightM)).coerceIn(0f, 1f)
            return true
        }
        return false
    }

    fun dwellTargetKey(tileId: Int, state: DeckRenderState): String? {
        if (tileId < 0) return null
        if (state.page == DECK_PAGE_LIBRARY && tileId >= DECK_TILE_P2_ITEM_BASE) {
            val slot = tileId - DECK_TILE_P2_ITEM_BASE
            val entry = state.libraryPageItems.getOrNull(slot) ?: return null
            return "p2:${state.libraryTab.name}:${entry.kind.name}:${entry.id}:${entry.mediaFilename.orEmpty()}"
        }
        if (tileBoundsById(tileId, state.page) == null) return null
        return "p${state.page}:tile:$tileId"
    }

    /**
     * Stateful dwell timer for Control Deck tiles. Fires once per continuous dwell of [dwellMs],
     * resets immediately when gaze changes tiles or underlying [targetKey] (e.g. library refresh),
     * and enforces [cooldownMs] after firing.
     */
    class DeckDwellTracker(
        private val dwellMs: Long = DECK_DWELL_MS,
        private val cooldownMs: Long = DECK_DWELL_COOLDOWN_MS,
    ) {
        private var currentTileId = -1
        private var currentTargetKey: String? = null
        private var dwellStartMs = 0L
        private var firedForTile = false
        private var cooldownActive = false
        private var cooldownUntilMs = 0L
        private var lastNowMs = Long.MIN_VALUE

        fun update(active: Boolean, tileId: Int, nowMs: Long, targetKey: String? = null): DeckDwellSnapshot {
            if (!active || tileId < 0) {
                currentTileId = -1
                currentTargetKey = null
                dwellStartMs = 0L
                firedForTile = false
                return DeckDwellSnapshot(-1, 0f, -1)
            }
            val resolvedKey = targetKey ?: tileId.toString()
            if (nowMs < lastNowMs) {
                cooldownActive = false
                cooldownUntilMs = 0L
                lastNowMs = nowMs
                currentTileId = tileId
                currentTargetKey = resolvedKey
                dwellStartMs = nowMs
                firedForTile = false
                return DeckDwellSnapshot(tileId, 0f, -1)
            }
            lastNowMs = nowMs
            if (cooldownActive) {
                if (nowMs < cooldownUntilMs) {
                    if (tileId != currentTileId || resolvedKey != currentTargetKey) {
                        currentTileId = tileId
                        currentTargetKey = resolvedKey
                        firedForTile = false
                    }
                    dwellStartMs = if (firedForTile) nowMs else Long.MAX_VALUE
                    return DeckDwellSnapshot(tileId, 0f, -1)
                }
                cooldownActive = false
            }
            if (tileId != currentTileId || resolvedKey != currentTargetKey || nowMs < dwellStartMs) {
                currentTileId = tileId
                currentTargetKey = resolvedKey
                dwellStartMs = nowMs
                firedForTile = false
                return DeckDwellSnapshot(tileId, 0f, -1)
            }
            if (firedForTile) {
                return DeckDwellSnapshot(tileId, 0f, -1)
            }
            val elapsed = if (dwellStartMs < 0L && nowMs > Long.MAX_VALUE + dwellStartMs) {
                Long.MAX_VALUE
            } else {
                (nowMs - dwellStartMs).coerceAtLeast(0L)
            }
            val progress = (elapsed.toFloat() / dwellMs.coerceAtLeast(1L).toFloat()).coerceIn(0f, 1f)
            if (elapsed >= dwellMs) {
                firedForTile = true
                val safeCooldown = cooldownMs.coerceAtLeast(0L)
                cooldownActive = safeCooldown > 0L
                cooldownUntilMs = if (nowMs > Long.MAX_VALUE - safeCooldown) Long.MAX_VALUE else nowMs + safeCooldown
                return DeckDwellSnapshot(tileId, 1f, tileId)
            }
            return DeckDwellSnapshot(tileId, progress, -1)
        }

        fun reset() {
            currentTileId = -1
            currentTargetKey = null
            dwellStartMs = 0L
            firedForTile = false
            cooldownActive = false
            cooldownUntilMs = 0L
            lastNowMs = Long.MIN_VALUE
        }
    }

    /**
     * Detects rapid horizontal head-shakes to quickly dismiss the open 3D Control Deck.
     * Requires >= [minReversals] swings of >= [minSwingDeg] at >= [minSpeedDegPerSec]
     * occurring within [windowMs], guarded by a [cooldownMs] lockout.
     */
    class HeadShakeDismissDetector(
        private val minReversals: Int = HEAD_SHAKE_MIN_REVERSALS,
        private val minSwingDeg: Float = HEAD_SHAKE_MIN_SWING_DEG,
        private val minSpeedDegPerSec: Float = HEAD_SHAKE_MIN_SPEED_DPS,
        private val windowMs: Long = HEAD_SHAKE_WINDOW_MS,
        private val cooldownMs: Long = HEAD_SHAKE_COOLDOWN_MS,
    ) {
        private var hasSample = false
        private var lastYawDeg = 0f
        private var lastSampleMs = 0L
        private var dir = 0
        private var legStartMs = 0L
        private var extremeTimeMs = 0L
        private var legAccumDeg = 0f
        private var reboundDeg = 0f
        private val reversalTimes = ArrayDeque<Long>()
        private var hasTriggered = false
        private var lastTriggerMs = 0L

        fun update(active: Boolean, yawDeg: Float, nowMs: Long): Boolean {
            if (!active || !yawDeg.isFinite()) {
                resetMotionState()
                return false
            }
            if (!hasSample) {
                hasSample = true
                lastYawDeg = yawDeg
                lastSampleMs = nowMs
                legStartMs = nowMs
                extremeTimeMs = nowMs
                return false
            }
            val dtMs = nowMs - lastSampleMs
            if (dtMs < 0L) {
                resetMotionState()
                hasSample = true
                lastYawDeg = yawDeg
                lastSampleMs = nowMs
                legStartMs = nowMs
                extremeTimeMs = nowMs
                return false
            }
            if (dtMs == 0L) return false
            if (dtMs > windowMs) {
                resetMotionState()
                hasSample = true
                lastYawDeg = yawDeg
                lastSampleMs = nowMs
                legStartMs = nowMs
                extremeTimeMs = nowMs
                return false
            }

            val dy = wrapYawDeltaDeg(yawDeg - lastYawDeg)
            lastYawDeg = yawDeg
            lastSampleMs = nowMs

            if (hasTriggered && (nowMs - lastTriggerMs) in 0L until cooldownMs) {
                return false
            }

            if (dir == 0) {
                if (abs(dy) < HEAD_SHAKE_IDLE_DEADBAND_DEG) {
                    legStartMs = nowMs
                    extremeTimeMs = nowMs
                    return false
                }
                dir = if (dy > 0f) 1 else -1
                legAccumDeg = dy
                reboundDeg = 0f
                extremeTimeMs = nowMs
                return false
            }

            if (dy * dir >= 0f) {
                // Continuing in active sweep direction; ignore sub-deadband jitter while reversing.
                legAccumDeg += dy
                if (abs(dy) >= HEAD_SHAKE_IDLE_DEADBAND_DEG) {
                    extremeTimeMs = nowMs
                    reboundDeg = 0f
                }
                return false
            }

            // Moving opposite to active sweep; wait past noise deadband before counting reversal.
            reboundDeg += abs(dy)
            if (reboundDeg < HEAD_SHAKE_REBOUND_DEADBAND_DEG) {
                return false
            }

            val completedDeg = abs(legAccumDeg)
            val completedDtMs = (extremeTimeMs - legStartMs).coerceAtLeast(1L)
            val completedSpeed = completedDeg * 1_000f / completedDtMs.toFloat()

            val newDir = -dir
            val carried = reboundDeg * newDir.toFloat()
            legStartMs = extremeTimeMs
            extremeTimeMs = nowMs
            dir = newDir
            legAccumDeg = carried
            reboundDeg = 0f

            if (completedDeg >= minSwingDeg && completedSpeed >= minSpeedDegPerSec) {
                reversalTimes.addLast(nowMs)
                while (reversalTimes.isNotEmpty() && nowMs - reversalTimes.first() > windowMs) {
                    reversalTimes.removeFirst()
                }
                if (reversalTimes.size >= minReversals) {
                    hasTriggered = true
                    lastTriggerMs = nowMs
                    resetMotionState()
                    return true
                }
            }
            return false
        }

        private fun resetMotionState() {
            hasSample = false
            dir = 0
            legStartMs = 0L
            extremeTimeMs = 0L
            legAccumDeg = 0f
            reboundDeg = 0f
            reversalTimes.clear()
        }

        fun reset() {
            resetMotionState()
            hasTriggered = false
            lastTriggerMs = 0L
        }
    }

    fun wrapYawDeltaDeg(deltaDeg: Float): Float {
        var d = deltaDeg
        while (d > 180f) d -= 360f
        while (d <= -180f) d += 360f
        return d
    }

    /**
     * Stateful debounce + repeat suppression + HEADSETHOOK double-click detector for CardoO VR Max
     * Bluetooth media/volume buttons. Uses injected timestamps so JVM tests are deterministic.
     */
    class CardooKeyDebouncer(
        val minKeyIntervalMs: Long = DEFAULT_MIN_KEY_INTERVAL_MS,
        val doubleClickWindowMs: Long = DEFAULT_DOUBLE_CLICK_WINDOW_MS,
        private val contactBounceMs: Long = DEFAULT_CONTACT_BOUNCE_MS,
    ) {
        private var lastAcceptedMs: Long = 0L
        private var hasAccepted: Boolean = false
        private var lastHeadsetHookMs: Long = 0L
        private var hasHeadsetHook: Boolean = false
        private var lastDeckOpen: Boolean = false

        fun clearPendingDoubleClick() {
            hasHeadsetHook = false
            lastHeadsetHookMs = 0L
        }

        fun routeKeyDown(
            pillar: ChaosPillar,
            keyCode: Int,
            repeatCount: Int,
            nowMs: Long,
            deckOpen: Boolean = false,
        ): CardooCommand {
            if (deckOpen != lastDeckOpen) {
                clearPendingDoubleClick()
                lastDeckOpen = deckOpen
            }
            if (repeatCount > 0) return CardooCommand.None
            if (!deckOpen && keyCode == KEY_HEADSETHOOK) {
                if (hasHeadsetHook) {
                    val dtHook = nowMs - lastHeadsetHookMs
                    if (dtHook in 0L until contactBounceMs) {
                        return CardooCommand.None
                    }
                    if (dtHook in contactBounceMs..doubleClickWindowMs) {
                        clearPendingDoubleClick()
                        hasAccepted = true
                        lastAcceptedMs = nowMs
                        return CardooCommand.ToggleCinemaViewMode
                    }
                }
                if (hasAccepted && (nowMs - lastAcceptedMs) in 0L until minKeyIntervalMs) {
                    return CardooCommand.None
                }
                hasHeadsetHook = true
                lastHeadsetHookMs = nowMs
                hasAccepted = true
                lastAcceptedMs = nowMs
                return CardooCommand.ToggleDiegeticMenu
            }
            if (hasAccepted && (nowMs - lastAcceptedMs) in 0L until minKeyIntervalMs) {
                return CardooCommand.None
            }
            val cmd = CardooInputRouter.routeKeyDown(pillar, keyCode, deckOpen)
            if (cmd != CardooCommand.None) {
                if (deckOpen) {
                    clearPendingDoubleClick()
                }
                hasAccepted = true
                lastAcceptedMs = nowMs
            }
            return cmd
        }

        fun reset() {
            lastAcceptedMs = 0L
            hasAccepted = false
            clearPendingDoubleClick()
            lastDeckOpen = false
        }
    }

    data class GazeRecenterSnapshot(
        val active: Boolean,
        val progress: Float,
        val triggered: Boolean,
    )

    /**
     * Look-straight-down nadir dwell tracker (used both for default 1.2s Control Deck open
     * at -62°/-55° and opt-in 2s gaze-recenter at -65°/-58°). Fires once per dive and cancels
     * cleanly upon exiting the nadir hysteresis band.
     */
    class GazeRecenterDwellTracker(
        private val enterPitchDeg: Float = GAZE_RECENTER_PITCH_DEG,
        private val exitPitchDeg: Float = GAZE_RECENTER_EXIT_PITCH_DEG,
        private val dwellMs: Long = GAZE_RECENTER_DWELL_MS,
    ) {
        private var dwelling = false
        private var dwellStartMs = 0L
        private var triggeredThisDive = false

        fun update(enabled: Boolean, pitchDeg: Float, nowMs: Long): GazeRecenterSnapshot {
            if (!enabled || !pitchDeg.isFinite()) {
                reset()
                return GazeRecenterSnapshot(false, 0f, false)
            }
            if (pitchDeg > exitPitchDeg) {
                reset()
                return GazeRecenterSnapshot(false, 0f, false)
            }
            if (triggeredThisDive) {
                return GazeRecenterSnapshot(false, 0f, false)
            }
            if (!dwelling) {
                if (pitchDeg <= enterPitchDeg) {
                    dwelling = true
                    dwellStartMs = nowMs
                    return GazeRecenterSnapshot(true, 0f, false)
                }
                return GazeRecenterSnapshot(false, 0f, false)
            }
            if (nowMs < dwellStartMs) {
                dwellStartMs = nowMs
                return GazeRecenterSnapshot(true, 0f, false)
            }
            val elapsed = (nowMs - dwellStartMs).coerceAtLeast(0L)
            val progress = (elapsed.toFloat() / dwellMs.coerceAtLeast(1L).toFloat()).coerceIn(0f, 1f)
            if (elapsed >= dwellMs) {
                dwelling = false
                triggeredThisDive = true
                return GazeRecenterSnapshot(false, 1f, true)
            }
            return GazeRecenterSnapshot(true, progress, false)
        }

        fun reset() {
            dwelling = false
            dwellStartMs = 0L
            triggeredThisDive = false
        }
    }

    /**
     * Smooth peripheral cue / HUD toast opacity curve (0f..1f) that decays strictly to 0f at
     * durationMs so VR stays 100% zero-HUD after confirmation.
     */
    fun computeFeedbackCueAlpha(
        elapsedMs: Long,
        durationMs: Long = FEEDBACK_CUE_DURATION_MS,
    ): Float {
        if (durationMs <= 0L || elapsedMs < 0L || elapsedMs >= durationMs) return 0f
        val fadeInMs = (durationMs * 0.12f).coerceAtLeast(1f)
        return if (elapsedMs < fadeInMs) {
            (elapsedMs.toFloat() / fadeInMs).coerceIn(0f, 1f)
        } else {
            val t = ((elapsedMs - fadeInMs) / (durationMs - fadeInMs).coerceAtLeast(1f)).coerceIn(0f, 1f)
            val rem = 1f - t
            (rem * rem).coerceIn(0f, 1f)
        }
    }

    fun routeKeyDown(pillar: ChaosPillar, keyCode: Int): CardooCommand =
        routeKeyDown(pillar, keyCode, deckOpen = false)

    fun routeKeyDown(pillar: ChaosPillar, keyCode: Int, deckOpen: Boolean): CardooCommand {
        if (deckOpen) {
            return when (keyCode) {
                KEY_VOLUME_UP, KEY_MEDIA_NEXT, KEY_DPAD_RIGHT, KEY_MEDIA_FAST_FORWARD -> CardooCommand.DeckNextPage
                KEY_VOLUME_DOWN, KEY_MEDIA_PREVIOUS, KEY_DPAD_LEFT, KEY_MEDIA_REWIND -> CardooCommand.DeckPrevPage
                KEY_MEDIA_PLAY_PAUSE, KEY_MEDIA_PLAY, KEY_MEDIA_PAUSE, KEY_HEADSETHOOK, KEY_DPAD_CENTER, KEY_SPACE ->
                    CardooCommand.DeckSelectGazed
                else -> CardooCommand.None
            }
        }
        return when (keyCode) {
            KEY_MEDIA_PLAY_PAUSE, KEY_HEADSETHOOK, KEY_DPAD_CENTER -> CardooCommand.ToggleDiegeticMenu
            KEY_VOLUME_UP, KEY_MEDIA_NEXT -> when (pillar) {
                ChaosPillar.LOOK -> CardooCommand.CycleHotbar
                ChaosPillar.EXPERIENCE, ChaosPillar.CINEMA -> CardooCommand.NextItem
            }
            KEY_VOLUME_DOWN, KEY_MEDIA_PREVIOUS -> when (pillar) {
                ChaosPillar.LOOK -> CardooCommand.BuildOrWalkPulse
                ChaosPillar.CINEMA -> CardooCommand.CycleStereoMode
                ChaosPillar.EXPERIENCE -> CardooCommand.PrevItemOrSurround
            }
            KEY_MEDIA_FAST_FORWARD, KEY_DPAD_RIGHT -> when (pillar) {
                ChaosPillar.CINEMA, ChaosPillar.EXPERIENCE -> CardooCommand.SeekForward
                ChaosPillar.LOOK -> CardooCommand.None
            }
            KEY_MEDIA_REWIND, KEY_DPAD_LEFT -> when (pillar) {
                ChaosPillar.CINEMA, ChaosPillar.EXPERIENCE -> CardooCommand.SeekBackward
                ChaosPillar.LOOK -> CardooCommand.None
            }
            KEY_MEDIA_PLAY, KEY_MEDIA_PAUSE, KEY_SPACE -> when (pillar) {
                ChaosPillar.CINEMA, ChaosPillar.EXPERIENCE -> CardooCommand.TogglePlayPause
                ChaosPillar.LOOK -> CardooCommand.None
            }
            else -> CardooCommand.None
        }
    }

    fun routeKeyLongPress(pillar: ChaosPillar, keyCode: Int): CardooCommand {
        if (pillar == ChaosPillar.LOOK) return CardooCommand.None
        return when (keyCode) {
            KEY_VOLUME_UP, KEY_MEDIA_NEXT, KEY_MEDIA_FAST_FORWARD, KEY_DPAD_RIGHT -> CardooCommand.SeekForward
            KEY_VOLUME_DOWN, KEY_MEDIA_PREVIOUS, KEY_MEDIA_REWIND, KEY_DPAD_LEFT -> CardooCommand.SeekBackward
            KEY_MEDIA_PLAY_PAUSE, KEY_HEADSETHOOK, KEY_MEDIA_PLAY, KEY_MEDIA_PAUSE -> CardooCommand.TogglePlayPause
            else -> CardooCommand.None
        }
    }

    fun feedbackCueShape(kind: FeedbackCueKind): Int = when (kind) {
        FeedbackCueKind.SEEK_FORWARD -> CUE_SHAPE_RIGHT_ARC
        FeedbackCueKind.SEEK_BACKWARD -> CUE_SHAPE_LEFT_ARC
        FeedbackCueKind.PLAY_PAUSE -> CUE_SHAPE_DUAL_BARS
        else -> CUE_SHAPE_RING
    }

    fun feedbackCueLabel(kind: FeedbackCueKind): String = when (kind) {
        FeedbackCueKind.MODE_SWITCH -> "MODE"
        FeedbackCueKind.CINEMA_FULL_3D -> "FULL 3D"
        FeedbackCueKind.CINEMA_HALL -> "HALL VIEW"
        FeedbackCueKind.STEREO_CYCLE -> "3D FORMAT"
        FeedbackCueKind.RECENTER -> "RECENTER"
        FeedbackCueKind.TOOL_CYCLE -> "TOOL"
        FeedbackCueKind.SEEK_FORWARD -> "+15s"
        FeedbackCueKind.SEEK_BACKWARD -> "-15s"
        FeedbackCueKind.PLAY_PAUSE -> "PLAY / PAUSE"
        FeedbackCueKind.RESUME -> "RESUMED"
    }

    fun isMediumHoldDiegeticToggle(heldMs: Long): Boolean =
        heldMs in MEDIUM_HOLD_MIN_MS..MEDIUM_HOLD_MAX_MS

    /**
     * Hands-free CardoO Action Button recenter window (1.0s-1.8s hold in VR mode),
     * strictly disjoint from both short diegetic toggle and 5s Parent-Lock hold.
     */
    fun isHoldRecenter(heldMs: Long): Boolean =
        heldMs in RECENTER_HOLD_MIN_MS..RECENTER_HOLD_MAX_MS

    fun diegeticSlotLabel(slot: Int, immersiveFullscreen: Boolean): String = when (slot.coerceIn(0, DIEGETIC_SLOT_COUNT - 1)) {
        DIEGETIC_SLOT_LOOK -> "LOOK"
        DIEGETIC_SLOT_EXPERIENCE -> "EXPERIENCE"
        DIEGETIC_SLOT_CINEMA -> "CINEMA"
        DIEGETIC_SLOT_TOGGLE_IMMERSIVE -> if (immersiveFullscreen) "HALL VIEW" else "FULL 3D"
        else -> "EXIT VR"
    }
}
