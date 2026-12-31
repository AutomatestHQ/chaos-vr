// SPDX-License-Identifier: MIT
package org.automatest.chaosvr

import org.automatest.chaosvr.copilot.ChaosEnvelopeV3
import org.automatest.chaosvr.copilot.CommandReceipt
import org.automatest.chaosvr.copilot.DadCopilotCommandRouter
import org.automatest.chaosvr.copilot.SealedEnvelopeV3
import org.automatest.chaosvr.depth.DepthRuntimeController
import org.automatest.chaosvr.gl.StereoWorldScene
import org.automatest.chaosvr.media.CardooInputRouter
import org.automatest.chaosvr.media.ChaosPillar
import org.automatest.chaosvr.media.CinemaPlayerController
import org.automatest.chaosvr.media.CinemaPreferencesState
import org.automatest.chaosvr.media.CinemaStereoMode
import org.automatest.chaosvr.media.CompanionCatalog
import org.automatest.chaosvr.media.CompanionPairingConfig
import org.automatest.chaosvr.media.ExperienceCatalog
import org.automatest.chaosvr.media.RemotePlayImmersiveMode
import org.automatest.chaosvr.media.RemotePlaySessionConfig
import org.automatest.chaosvr.media.RemotePlayTargetApp
import org.automatest.chaosvr.media.RemotePlayUpscaleTier
import org.automatest.chaosvr.media.ResonanceHrtfAudioProcessor
import org.automatest.chaosvr.media.WidevineTierController
import org.automatest.chaosvr.optics.KidIpdController
import org.automatest.chaosvr.safety.AcousticSafetyBus
import org.automatest.chaosvr.safety.RestTimerPolicy
import org.automatest.chaosvr.safety.VisorTouchShield
import org.automatest.chaosvr.vr.AdpfThermalGovernor
import org.automatest.chaosvr.vr.DisplayCadenceNegotiator
import org.automatest.chaosvr.worlds.BastionSlot
import org.automatest.chaosvr.worlds.VoxelBastionController
import org.automatest.chaosvr.worlds.VoxelHit
import org.automatest.chaosvr.worlds.VoxelKind
import org.automatest.chaosvr.worlds.VoxelSandboxGrid

class ChaosVrSessionController {
    val thermalGovernor = AdpfThermalGovernor()
    val touchShield = VisorTouchShield()
    val restTimer = RestTimerPolicy(sessionCapMinutes = 20)
    val acousticBus = AcousticSafetyBus()
    val hrtfProcessor = ResonanceHrtfAudioProcessor(acousticBus)
    val cinemaPlayer = CinemaPlayerController()
    val bastionController = VoxelBastionController()
    val voxelGrid = VoxelSandboxGrid()

    var activePillar: ChaosPillar = ChaosPillar.LOOK
        private set
    var activeExperienceId: String = ExperienceCatalog.PROCEDURAL_COASTER_ID
        private set
    var activeWorld: String = StereoWorldScene.VOXEL_BASTION_SLUG
        private set
    var blocksMined: Int = 0
        private set
    var blocksBuilt: Int = 0
        private set
    var diegeticMenuOpen: Boolean = false
        private set
    var diegeticSelectedSlot: Int = 0
        private set
    var deckPage: Int = CardooInputRouter.DECK_PAGE_CONTROL
        private set
    var deckLibraryTab: CardooInputRouter.DeckLibraryTab = CardooInputRouter.DeckLibraryTab.WORLDS
        private set
    var deckLibraryPage: Int = 0
        private set
    var localMovies: List<org.automatest.chaosvr.media.LocalMovieItem> = emptyList()
        private set
    var localExperiences: List<org.automatest.chaosvr.media.LocalMovieItem> = emptyList()
        private set
    var autoWalkEnabled: Boolean = false
        private set
    var companionConfig: CompanionPairingConfig? = null
        private set
    var companionCatalog: CompanionCatalog = CompanionCatalog(emptyList(), emptyList())
        private set
    var kidIpdMm: Float = KidIpdController.DEFAULT_KID_IPD_MM
        private set
    var parallaxDeg: Float = DepthRuntimeController.DEFAULT_PARALLAX_DEG
        private set
    var refreshHz: Int = DisplayCadenceNegotiator.negotiateRefreshRateHz(intArrayOf(60, 90, 120))
        private set
    var isVrMode: Boolean = false
        private set
    var parentDrawerOpen: Boolean = false
        private set
    var preRestWorld: String = StereoWorldScene.VOXEL_BASTION_SLUG
        private set
    var thermalLabel: String = "NOMINAL"
        private set

    var wallsPlaced: Int = 0
        private set
    var beaconsLit: Int = 0
        private set
    var crystalsHarvested: Int = 0
        private set
    var spritesDissolved: Int = 0
        private set
    var elapsedNightSeconds: Float = 0f
        private set
    var activeSlot: BastionSlot = BastionSlot.WALL
        private set

    var cinemaStereoMode: CinemaStereoMode = CinemaStereoMode.REALTIME_2D_TO_3D
        private set
    var cinemaSgsrEnabled: Boolean = true
        private set
    var cinemaInterpEnabled: Boolean = true
        private set
    var cinemaSurroundPreset: Int = 1 // 0=DRY, 1=WARM, 2=HALL
        private set
    var cinemaReclineMode: Boolean = false
        private set
    var gazeRecenterEnabled: Boolean = false
        private set
    var remotePlayConfig: RemotePlaySessionConfig = RemotePlaySessionConfig()
        private set
    var remotePlayParentWhitelisted: Boolean = false
        private set
    var remotePlayActive: Boolean = false
        private set
    var cinemaImmersiveFullscreen: Boolean = false
        private set
    var cinemaManualRotationDeg: Int = 0
        private set
    var cinemaSubtitlesEnabled: Boolean = true
        private set
    var cinemaAudioTrackLabel: String = "AUTO"
        private set
    var cinemaSubtitleTrackLabel: String = "OFF"
        private set
    private val resumeLock = Any()
    var preparedLocalMovies: Set<String> = emptySet()
        private set
    @Volatile
    var cinemaResumePositionsMs: Map<String, Long> = emptyMap()
        private set
    @Volatile
    var cinemaActiveMediaKey: String? = null
        private set
    @Volatile
    var cinemaNowPlaying: String? = null
        private set
    @Volatile
    var cinemaPlaying: Boolean = false
        private set
    @Volatile
    var dadCopilotPaused: Boolean = false
        private set
    @Volatile
    var cinemaChannels: Int = 0
        private set
    var selectedBuildVoxelKind: VoxelKind? = null
        private set

    fun selectWorld(slug: String) {
        if (StereoWorldScene.ALL_THEMES.any { it.slug == slug }) {
            activeWorld = slug
            if (!isAutoWalkAllowed()) {
                autoWalkEnabled = false
            }
        }
    }

    fun setKidIpdMm(mm: Float): Float {
        kidIpdMm = KidIpdController.clampAndSnapMm(mm)
        return kidIpdMm
    }

    fun setParallaxDeg(deg: Float): Float {
        parallaxDeg = DepthRuntimeController.clampParallaxDeg(deg)
        return parallaxDeg
    }

    fun setSessionCapMinutes(minutes: Int) {
        restTimer.setSessionCapMinutes(minutes)
    }

    fun enterVrMode() {
        isVrMode = true
        touchShield.lock()
        parentDrawerOpen = false
    }

    fun exitVrMode() {
        isVrMode = false
        autoWalkEnabled = false
        remotePlayActive = false
        parentDrawerOpen = false
        dadCopilotPaused = false
        closeDiegeticMenu()
        touchShield.lock()
    }

    fun openParentDrawer() {
        autoWalkEnabled = false
        parentDrawerOpen = true
    }

    fun closeParentDrawerAndLock() {
        parentDrawerOpen = false
        touchShield.lock()
    }

    fun triggerRestBreak() {
        if (activeWorld != RestTimerPolicy.REST_SANCTUARY_WORLD) {
            preRestWorld = activeWorld
        }
        autoWalkEnabled = false
        cinemaPlaying = false
        closeDiegeticMenu()
        remotePlayActive = false
        restTimer.parentTriggerRest()
        activeWorld = RestTimerPolicy.REST_SANCTUARY_WORLD
        parentDrawerOpen = false
    }

    fun finishRestBreakIfElapsed(): Boolean {
        if (restTimer.mode == org.automatest.chaosvr.safety.RestMode.ACTIVE &&
            activeWorld == RestTimerPolicy.REST_SANCTUARY_WORLD &&
            preRestWorld != RestTimerPolicy.REST_SANCTUARY_WORLD
        ) {
            activeWorld = preRestWorld
            return true
        }
        return false
    }

    fun updateThermal(skinTempC: Float, nowMs: Long) {
        thermalLabel = thermalGovernor.update(skinTempC, nowMs).tier.name
    }

    fun selectHotbarSlot(slot: BastionSlot) {
        activeSlot = slot
    }

    fun onBastionTap(pitchDeg: Float = 0f): String {
        val action = if (pitchDeg <= -60.0f) {
            val all = BastionSlot.values()
            activeSlot = all[(activeSlot.ordinal + 1) % all.size]
            bastionController.handleTrigger(pitchDeg, 0f)
            "CYCLE_HOTBAR:${activeSlot.name}"
        } else {
            when (activeSlot) {
                BastionSlot.WALL -> {
                    wallsPlaced += 1
                    "PLACE_WALL"
                }
                BastionSlot.EMERALD_BEACON -> {
                    beaconsLit += 1
                    "LIGHT_BEACON"
                }
                BastionSlot.PICK -> {
                    crystalsHarvested += 1
                    "HARVEST_CRYSTAL"
                }
            }
        }
        return action
    }

    fun onBastionHoldWalk(holdSeconds: Float = 0.5f): String =
        bastionController.handleTrigger(0f, holdSeconds.coerceAtLeast(0.4f))

    fun recordSpriteDissolved(totalCount: Int) {
        spritesDissolved = totalCount
        crystalsHarvested += 1
    }

    fun advanceBastionNight(dtSeconds: Float) {
        if (dtSeconds > 0f) {
            elapsedNightSeconds = (elapsedNightSeconds + dtSeconds).coerceAtMost(240f)
        }
    }

    fun bastionDawnFraction(): Float = (elapsedNightSeconds / 240f).coerceIn(0f, 1f)

    fun handleParentCommand(command: String, arg: String): CommandReceipt {
        val receipt = DadCopilotCommandRouter.dispatch(command, arg)
        if (receipt is CommandReceipt.Accepted) {
            when (command) {
                "comfort.set_ipd" -> setKidIpdMm(arg.toFloat())
                "comfort.set_parallax" -> setParallaxDeg(arg.toFloat())
                "world.switch" -> {
                    activeWorld = arg
                    if (!isAutoWalkAllowed()) {
                        autoWalkEnabled = false
                    }
                }
                "safety.trigger_rest" -> triggerRestBreak()
                "safety.end_session" -> {
                    autoWalkEnabled = false
                    cinemaPlaying = false
                    remotePlayActive = false
                    parentDrawerOpen = false
                    closeDiegeticMenu()
                    restTimer.parentEndSession()
                }
                "media.transport" -> when (arg) {
                    "pause" -> {
                        dadCopilotPaused = true
                        cinemaPlaying = false
                    }
                    "play" -> {
                        if (restTimer.mode != org.automatest.chaosvr.safety.RestMode.ACTIVE || !isVrMode) {
                            return CommandReceipt.Rejected(command, "REST_OR_NON_VR_LOCKED")
                        }
                        dadCopilotPaused = false
                        if (cinemaNowPlaying != null || cinemaActiveMediaKey != null) {
                            cinemaPlaying = true
                        }
                    }
                    "stop" -> {
                        dadCopilotPaused = false
                        cinemaPlaying = false
                    }
                }
            }
        }
        return receipt
    }

    /**
     * Authenticates and decrypts a sealed ChaosEnvelopeV3 parent command (ECDSA-P256 + HKDF-SHA256 +
     * AES-256-GCM + monotonic anti-replay) and dispatches it through DadCopilotCommandRouter.
     * Throws SecurityException (fail-closed) on tampered signature or replayed sequence.
     */
    fun handleSealedParentCommand(
        envelope: SealedEnvelopeV3,
        channel: ChaosEnvelopeV3,
    ): CommandReceipt {
        val raw = channel.open(envelope).toString(Charsets.UTF_8).trim()
        val sep = raw.indexOf('|')
        val command = if (sep >= 0) raw.substring(0, sep).trim() else raw
        val arg = if (sep >= 0) raw.substring(sep + 1).trim() else ""
        return handleParentCommand(command, arg)
    }

    fun evaluateWidevine(protected: Boolean, hasEglExt: Boolean) =
        WidevineTierController.evaluatePolicy(protected, hasEglExt)

    fun isCinemaWorld(): Boolean = activeWorld == CINEMA_WORLD_SLUG

    fun selectPillar(pillar: ChaosPillar) {
        activePillar = pillar
        when (pillar) {
            ChaosPillar.LOOK -> if (activeWorld == CINEMA_WORLD_SLUG ||
                activeWorld == ExperienceCatalog.PLAYER_360_WORLD_SLUG ||
                activeWorld == ExperienceCatalog.PROCEDURAL_COASTER_ID
            ) {
                activeWorld = StereoWorldScene.VOXEL_BASTION_SLUG
            }
            ChaosPillar.EXPERIENCE -> activeWorld = if (activeExperienceId == ExperienceCatalog.PROCEDURAL_COASTER_ID) {
                ExperienceCatalog.PROCEDURAL_COASTER_ID
            } else {
                ExperienceCatalog.PLAYER_360_WORLD_SLUG
            }
            ChaosPillar.CINEMA -> {
                activeWorld = CINEMA_WORLD_SLUG
                if (cinemaStereoMode.isSpherical) {
                    cinemaStereoMode = CinemaStereoMode.REALTIME_2D_TO_3D
                }
            }
            ChaosPillar.CONSOLE -> {
                activeWorld = CINEMA_WORLD_SLUG
            }
        }
        if (!isAutoWalkAllowed()) {
            autoWalkEnabled = false
        }
    }

    fun selectExperience(id: String) {
        val exp = ExperienceCatalog.byId(id)
        activeExperienceId = exp.id
        activePillar = ChaosPillar.EXPERIENCE
        autoWalkEnabled = false
        if (exp.isBuiltInProcedural) {
            activeWorld = ExperienceCatalog.PROCEDURAL_COASTER_ID
        } else {
            activeWorld = ExperienceCatalog.PLAYER_360_WORLD_SLUG
            cinemaStereoMode = exp.defaultStereoMode
        }
    }

    fun selectCustomExperience(id: String, stereoMode: CinemaStereoMode) {
        activeExperienceId = id
        activePillar = ChaosPillar.EXPERIENCE
        autoWalkEnabled = false
        activeWorld = ExperienceCatalog.PLAYER_360_WORLD_SLUG
        cinemaStereoMode = stereoMode
    }

    fun setCompanionState(config: CompanionPairingConfig?, catalog: CompanionCatalog) {
        companionConfig = config
        companionCatalog = catalog
        deckLibraryPage = deckLibraryPage.coerceIn(0, deckLibraryPageCount() - 1)
    }

    fun currentVoxelKind(): VoxelKind = selectedBuildVoxelKind ?: when (activeSlot) {
        BastionSlot.WALL -> VoxelKind.STONE
        BastionSlot.EMERALD_BEACON -> VoxelKind.EMERALD_BEACON
        BastionSlot.PICK -> VoxelKind.TIMBER
    }

    fun selectBuildVoxelKind(kind: VoxelKind?) {
        selectedBuildVoxelKind = kind?.takeIf { it != VoxelKind.AIR }
    }

    fun undoVoxelAction(): Boolean = voxelGrid.undo()

    fun resetVoxelFort() {
        voxelGrid.resetFort()
    }

    fun snapshotVoxelGrid(): String = voxelGrid.serialize()

    fun restoreVoxelGrid(raw: String?): Boolean = voxelGrid.deserialize(raw)

    fun mineVoxel(hit: VoxelHit): Boolean {
        val ok = voxelGrid.mineBlock(hit.blockX, hit.blockY, hit.blockZ)
        if (ok) {
            blocksMined += 1
            crystalsHarvested += 1
        }
        return ok
    }

    fun buildVoxel(hit: VoxelHit): Boolean {
        val kind = currentVoxelKind()
        val ok = voxelGrid.placeBlock(hit.placeX, hit.placeY, hit.placeZ, kind)
        if (ok) {
            blocksBuilt += 1
            if (kind == VoxelKind.EMERALD_BEACON) beaconsLit += 1 else wallsPlaced += 1
        }
        return ok
    }

    fun toggleDiegeticMenu(): Boolean {
        diegeticMenuOpen = !diegeticMenuOpen
        if (!diegeticMenuOpen) {
            deckPage = CardooInputRouter.DECK_PAGE_CONTROL
            deckLibraryPage = 0
        }
        return diegeticMenuOpen
    }

    fun closeDiegeticMenu() {
        diegeticMenuOpen = false
        deckPage = CardooInputRouter.DECK_PAGE_CONTROL
        deckLibraryPage = 0
    }

    fun setDeckPage(page: Int): Int {
        deckPage = page.coerceIn(0, CardooInputRouter.DECK_PAGE_COUNT - 1)
        if (deckPage == CardooInputRouter.DECK_PAGE_CONTROL) {
            deckLibraryPage = 0
        } else {
            deckLibraryPage = deckLibraryPage.coerceIn(0, deckLibraryPageCount() - 1)
        }
        return deckPage
    }

    fun nextDeckPage(): Int {
        deckPage = (deckPage + 1) % CardooInputRouter.DECK_PAGE_COUNT
        return deckPage
    }

    fun prevDeckPage(): Int {
        deckPage = (deckPage + CardooInputRouter.DECK_PAGE_COUNT - 1) % CardooInputRouter.DECK_PAGE_COUNT
        return deckPage
    }

    fun updateLocalLibraries(
        movies: List<org.automatest.chaosvr.media.LocalMovieItem>,
        experiences: List<org.automatest.chaosvr.media.LocalMovieItem>,
    ) {
        localMovies = movies
        localExperiences = experiences
        deckLibraryPage = deckLibraryPage.coerceIn(0, deckLibraryPageCount() - 1)
    }

    fun selectDeckLibraryTab(tab: CardooInputRouter.DeckLibraryTab) {
        deckLibraryTab = tab
        deckLibraryPage = 0
    }

    fun deckLibraryEntries(tab: CardooInputRouter.DeckLibraryTab = deckLibraryTab): List<CardooInputRouter.DeckLibraryEntry> =
        CardooInputRouter.buildLibraryEntries(
            tab = tab,
            worlds = StereoWorldScene.ALL_THEMES.map { CardooInputRouter.DeckWorldSummary(it.slug, it.title) },
            activeWorldSlug = activeWorld,
            activePillar = activePillar,
            activeExperienceId = activeExperienceId,
            activeCinemaMediaKey = cinemaActiveMediaKey,
            localExperiences = localExperiences,
            remoteExperiences = companionCatalog.experiences,
            localMovies = localMovies,
            remoteMovies = companionCatalog.movies,
        )

    fun deckLibraryPageCount(tab: CardooInputRouter.DeckLibraryTab = deckLibraryTab): Int =
        CardooInputRouter.libraryPageCount(deckLibraryEntries(tab).size)

    fun deckLibraryPageItems(): List<CardooInputRouter.DeckLibraryEntry> =
        CardooInputRouter.sliceLibraryPage(deckLibraryEntries(deckLibraryTab), deckLibraryPage)

    fun nextDeckLibraryPage(): Int {
        val count = deckLibraryPageCount()
        deckLibraryPage = (deckLibraryPage + 1) % count
        return deckLibraryPage
    }

    fun prevDeckLibraryPage(): Int {
        val count = deckLibraryPageCount()
        deckLibraryPage = (deckLibraryPage - 1 + count) % count
        return deckLibraryPage
    }

    /**
     * BT Vol+/Next/Right navigation across Page 1 and every Page 2 list page (wraps cleanly).
     */
    fun stepDeckForward(): Pair<Int, Int> {
        if (deckPage == CardooInputRouter.DECK_PAGE_CONTROL) {
            deckPage = CardooInputRouter.DECK_PAGE_LIBRARY
            deckLibraryPage = 0
        } else {
            val count = deckLibraryPageCount()
            if (deckLibraryPage + 1 < count) {
                deckLibraryPage += 1
            } else {
                deckPage = CardooInputRouter.DECK_PAGE_CONTROL
                deckLibraryPage = 0
            }
        }
        return deckPage to deckLibraryPage
    }

    /**
     * BT Vol-/Prev/Left navigation across Page 2 list pages and back to Page 1 (wraps cleanly).
     */
    fun stepDeckBackward(): Pair<Int, Int> {
        if (deckPage == CardooInputRouter.DECK_PAGE_CONTROL) {
            deckPage = CardooInputRouter.DECK_PAGE_LIBRARY
            deckLibraryPage = (deckLibraryPageCount() - 1).coerceAtLeast(0)
        } else if (deckLibraryPage > 0) {
            deckLibraryPage -= 1
        } else {
            deckPage = CardooInputRouter.DECK_PAGE_CONTROL
            deckLibraryPage = 0
        }
        return deckPage to deckLibraryPage
    }

    fun isAutoWalkAllowed(): Boolean =
        activePillar == ChaosPillar.LOOK &&
            activeWorld != ExperienceCatalog.PROCEDURAL_COASTER_ID &&
            activeWorld != CINEMA_WORLD_SLUG &&
            activeWorld != ExperienceCatalog.PLAYER_360_WORLD_SLUG &&
            activeWorld != org.automatest.chaosvr.safety.RestTimerPolicy.REST_SANCTUARY_WORLD &&
            !cinemaPlaying &&
            !parentDrawerOpen &&
            restTimer.mode == org.automatest.chaosvr.safety.RestMode.ACTIVE

    fun setAutoWalkEnabled(enabled: Boolean): Boolean {
        autoWalkEnabled = enabled && isAutoWalkAllowed()
        return autoWalkEnabled
    }

    fun toggleAutoWalk(): Boolean = setAutoWalkEnabled(!autoWalkEnabled)

    /**
     * Closes the Control Deck and stops auto-walk whenever a mandatory rest/cap break is active
     * (including automatic transitions from sessionTickRunnable).
     */
    fun enforceRestStateGuards(): Boolean {
        if (restTimer.mode == org.automatest.chaosvr.safety.RestMode.ACTIVE) return false
        val changed = diegeticMenuOpen || autoWalkEnabled
        closeDiegeticMenu()
        autoWalkEnabled = false
        return changed
    }

    fun snapshotDeckRenderState(): CardooInputRouter.DeckRenderState {
        if (!diegeticMenuOpen || deckPage != CardooInputRouter.DECK_PAGE_LIBRARY) {
            return CardooInputRouter.DeckRenderState(
                page = deckPage,
                activePillar = activePillar,
                immersiveFullscreen = cinemaImmersiveFullscreen,
                autoWalkEnabled = autoWalkEnabled && isAutoWalkAllowed(),
                cinemaStereoLabel = cinemaStereoMode.label,
                reclineEnabled = cinemaReclineMode,
                cinemaPlaying = cinemaPlaying,
                libraryTab = deckLibraryTab,
                libraryPage = deckLibraryPage,
                libraryPageCount = deckLibraryPageCount(deckLibraryTab),
                worldCount = StereoWorldScene.ALL_THEMES.size,
            )
        }
        val activeItems = deckLibraryEntries(deckLibraryTab)
        val pageCount = CardooInputRouter.libraryPageCount(activeItems.size)
        val safePage = deckLibraryPage.coerceIn(0, pageCount - 1)
        deckLibraryPage = safePage
        val rideCount = if (deckLibraryTab == CardooInputRouter.DeckLibraryTab.RIDES) {
            activeItems.size
        } else {
            deckLibraryEntries(CardooInputRouter.DeckLibraryTab.RIDES).size
        }
        val movieCount = if (deckLibraryTab == CardooInputRouter.DeckLibraryTab.MOVIES) {
            activeItems.size
        } else {
            deckLibraryEntries(CardooInputRouter.DeckLibraryTab.MOVIES).size
        }
        return CardooInputRouter.DeckRenderState(
            page = deckPage,
            activePillar = activePillar,
            immersiveFullscreen = cinemaImmersiveFullscreen,
            autoWalkEnabled = autoWalkEnabled && isAutoWalkAllowed(),
            cinemaStereoLabel = cinemaStereoMode.label,
            reclineEnabled = cinemaReclineMode,
            cinemaPlaying = cinemaPlaying,
            libraryTab = deckLibraryTab,
            libraryPage = safePage,
            libraryPageCount = pageCount,
            worldCount = StereoWorldScene.ALL_THEMES.size,
            rideCount = rideCount,
            movieCount = movieCount,
            libraryPageItems = CardooInputRouter.sliceLibraryPage(activeItems, safePage),
        )
    }

    fun selectDiegeticSlot(slot: Int) {
        diegeticSelectedSlot = slot.coerceIn(0, 4)
    }

    /**
     * Maps a single CardoO Action Button tap in zero-HUD VR mode.
     * 5-orb diegetic ring: 0=LOOK, 1=EXPERIENCE, 2=CINEMA, 3=HALL<->FULL3D, 4=EXIT_VR.
     */
    fun onCardooSingleTap(gazedVoxel: VoxelHit?, spriteDissolved: Boolean): String {
        if (diegeticMenuOpen) {
            diegeticMenuOpen = false
            return when (diegeticSelectedSlot) {
                0 -> {
                    selectPillar(ChaosPillar.LOOK)
                    "SWITCH_PILLAR:${activePillar.title}"
                }
                1 -> {
                    selectPillar(ChaosPillar.EXPERIENCE)
                    "SWITCH_PILLAR:${activePillar.title}"
                }
                2 -> {
                    selectPillar(ChaosPillar.CINEMA)
                    "SWITCH_PILLAR:${activePillar.title}"
                }
                3 -> {
                    val full = toggleCinemaImmersiveFullscreen()
                    if (full) "CINEMA_FULL_3D" else "CINEMA_HALL"
                }
                else -> {
                    exitVrMode()
                    "EXIT_VR"
                }
            }
        }
        if (activePillar == ChaosPillar.LOOK) {
            if (spriteDissolved) return "DISSOLVE_SPRITE"
            if (gazedVoxel != null) {
                return if (activeSlot == BastionSlot.PICK) {
                    if (mineVoxel(gazedVoxel)) "MINE_VOXEL" else "NO_OP"
                } else {
                    if (buildVoxel(gazedVoxel)) "BUILD_VOXEL" else "NO_OP"
                }
            }
            return onBastionTap(0f)
        }
        return "TOGGLE_PLAY_PAUSE"
    }

    fun onCardooDoubleTap(gazedVoxel: VoxelHit?): String {
        if (activePillar == ChaosPillar.LOOK) {
            if (gazedVoxel != null && buildVoxel(gazedVoxel)) {
                return "BUILD_VOXEL"
            }
            val all = BastionSlot.values()
            activeSlot = all[(activeSlot.ordinal + 1) % all.size]
            return "CYCLE_TOOL:${activeSlot.name}"
        }
        if (activePillar == ChaosPillar.CINEMA) {
            val full = toggleCinemaImmersiveFullscreen()
            return if (full) "CINEMA_FULL_3D" else "CINEMA_HALL"
        }
        return "CYCLE_STEREO:${cycleCinemaStereoMode().label}"
    }

    fun setCinemaImmersiveFullscreen(enabled: Boolean) {
        cinemaImmersiveFullscreen = enabled
    }

    fun toggleCinemaImmersiveFullscreen(): Boolean {
        cinemaImmersiveFullscreen = !cinemaImmersiveFullscreen
        return cinemaImmersiveFullscreen
    }

    fun cycleCinemaRotationDeg(): Int {
        cinemaManualRotationDeg = (cinemaManualRotationDeg + 90) % 360
        return cinemaManualRotationDeg
    }

    fun resetCinemaRotationDeg() {
        cinemaManualRotationDeg = 0
    }

    fun toggleCinemaSubtitles(): Boolean {
        cinemaSubtitlesEnabled = !cinemaSubtitlesEnabled
        return cinemaSubtitlesEnabled
    }

    fun setCinemaTrackLabels(audioLabel: String? = null, subtitleLabel: String? = null) {
        if (audioLabel != null) cinemaAudioTrackLabel = audioLabel.ifBlank { "AUTO" }
        if (subtitleLabel != null) cinemaSubtitleTrackLabel = subtitleLabel.ifBlank { "OFF" }
    }

    fun prepareLocalMovieProfile(detectedMode: CinemaStereoMode, localFileKey: String? = null) {
        selectPillar(ChaosPillar.CINEMA)
        cinemaStereoMode = detectedMode
        cinemaSgsrEnabled = true
        cinemaInterpEnabled = true
        if (cinemaSurroundPreset == 0) cinemaSurroundPreset = 1
        markLocalMoviePrepared(localFileKey)
    }

    fun markLocalMoviePrepared(fileKey: String?) = synchronized(resumeLock) {
        val norm = CinemaPreferencesState.normalizeKey(fileKey) ?: return@synchronized
        preparedLocalMovies = (preparedLocalMovies + norm).toSortedSet()
    }

    fun isLocalMoviePrepared(fileKey: String?): Boolean = synchronized(resumeLock) {
        val norm = CinemaPreferencesState.normalizeKey(fileKey) ?: return@synchronized false
        preparedLocalMovies.contains(norm)
    }

    fun setActiveCinemaMediaKey(mediaKey: String?) {
        cinemaActiveMediaKey = CinemaPreferencesState.normalizeKey(mediaKey)
    }

    fun recordCinemaResumePosition(mediaKey: String?, positionMs: Long, durationMs: Long = 0L) = synchronized(resumeLock) {
        cinemaResumePositionsMs = CinemaPreferencesState(resumePositionsMs = cinemaResumePositionsMs)
            .withResumePosition(mediaKey, positionMs, durationMs)
            .resumePositionsMs
    }

    fun clearCinemaResumePosition(mediaKey: String?) = synchronized(resumeLock) {
        cinemaResumePositionsMs = CinemaPreferencesState(resumePositionsMs = cinemaResumePositionsMs)
            .withoutResumePosition(mediaKey)
            .resumePositionsMs
    }

    fun resumePositionFor(mediaKey: String?): Long = synchronized(resumeLock) {
        CinemaPreferencesState(resumePositionsMs = cinemaResumePositionsMs).resumePositionFor(mediaKey)
    }

    fun snapshotCinemaPreferences(): CinemaPreferencesState = synchronized(resumeLock) {
        CinemaPreferencesState(
            immersiveFullscreen = cinemaImmersiveFullscreen,
            sgsrEnabled = cinemaSgsrEnabled,
            interpEnabled = cinemaInterpEnabled,
            surroundPreset = cinemaSurroundPreset,
            reclineMode = cinemaReclineMode,
            gazeRecenterEnabled = gazeRecenterEnabled,
            preparedLocalFiles = preparedLocalMovies,
            resumePositionsMs = cinemaResumePositionsMs,
        ).normalized()
    }

    fun applyCinemaPreferences(prefs: CinemaPreferencesState) = synchronized(resumeLock) {
        val norm = prefs.normalized()
        cinemaImmersiveFullscreen = norm.immersiveFullscreen
        cinemaSgsrEnabled = norm.sgsrEnabled
        cinemaInterpEnabled = norm.interpEnabled
        cinemaSurroundPreset = norm.surroundPreset
        cinemaReclineMode = norm.reclineMode
        gazeRecenterEnabled = norm.gazeRecenterEnabled
        preparedLocalMovies = norm.preparedLocalFiles
        cinemaResumePositionsMs = norm.resumePositionsMs
    }

    fun setCinemaReclineMode(enabled: Boolean) {
        cinemaReclineMode = enabled
    }

    fun toggleCinemaReclineMode(): Boolean {
        cinemaReclineMode = !cinemaReclineMode
        return cinemaReclineMode
    }

    fun setGazeRecenterEnabled(enabled: Boolean) {
        gazeRecenterEnabled = enabled
    }

    fun toggleGazeRecenter(): Boolean {
        gazeRecenterEnabled = !gazeRecenterEnabled
        return gazeRecenterEnabled
    }

    fun setCinemaStereoMode(mode: CinemaStereoMode) {
        cinemaStereoMode = mode
    }

    fun cycleCinemaStereoMode(): CinemaStereoMode {
        val all = CinemaStereoMode.values()
        cinemaStereoMode = all[(cinemaStereoMode.ordinal + 1) % all.size]
        return cinemaStereoMode
    }

    fun toggleCinemaSgsr(): Boolean {
        cinemaSgsrEnabled = !cinemaSgsrEnabled
        return cinemaSgsrEnabled
    }

    fun toggleCinemaInterp(): Boolean {
        cinemaInterpEnabled = !cinemaInterpEnabled
        return cinemaInterpEnabled
    }

    fun cycleCinemaSurroundPreset(): Int {
        cinemaSurroundPreset = (cinemaSurroundPreset + 1) % 3
        return cinemaSurroundPreset
    }

    fun cinemaSurroundLabel(): String = when (cinemaSurroundPreset) {
        0 -> "DRY"
        2 -> "HALL"
        else -> "WARM"
    }

    fun configureRemotePlay(config: RemotePlaySessionConfig): RemotePlaySessionConfig {
        remotePlayConfig = config.normalized(); return remotePlayConfig
    }

    fun setRemotePlayParentWhitelist(allowed: Boolean) {
        remotePlayParentWhitelisted = allowed
        if (!allowed) remotePlayActive = false
    }

    fun startRemotePlaySession(target: RemotePlayTargetApp = remotePlayConfig.targetApp): Boolean {
        if (!remotePlayParentWhitelisted) return false
        remotePlayConfig = remotePlayConfig.copy(targetApp = target).normalized()
        remotePlayActive = true
        enterVrMode()
        return true
    }

    fun stopRemotePlaySession() { remotePlayActive = false }

    fun cycleRemotePlayImmersiveMode(): RemotePlayImmersiveMode {
        val all = RemotePlayImmersiveMode.entries
        val next = all[(remotePlayConfig.immersiveMode.ordinal + 1) % all.size]
        remotePlayConfig = remotePlayConfig.copy(immersiveMode = next); return next
    }

    fun cycleRemotePlayUpscaleTier(): RemotePlayUpscaleTier {
        val all = RemotePlayUpscaleTier.entries
        val next = all[(remotePlayConfig.upscaleTier.ordinal + 1) % all.size]
        remotePlayConfig = remotePlayConfig.copy(upscaleTier = next); return next
    }

    fun updateCinemaPlayback(playing: Boolean, title: String?, channels: Int) {
        val wasPlaying = cinemaPlaying
        cinemaPlaying = playing && !dadCopilotPaused && restTimer.mode == org.automatest.chaosvr.safety.RestMode.ACTIVE
        cinemaNowPlaying = title
        cinemaChannels = channels
        if (playing || wasPlaying || activePillar != ChaosPillar.LOOK) {
            autoWalkEnabled = false
        }
    }

    /**
     * Recovers cleanly from a playback failure: clears active playback state, closes any diegetic
     * menu, and exits black-screen VR mode back to KidHub. Returns true if VR mode was exited.
     */
    fun recoverFromPlaybackError(): Boolean {
        autoWalkEnabled = false
        remotePlayActive = false
        dadCopilotPaused = false
        val wasVr = isVrMode
        cinemaPlaying = false
        closeDiegeticMenu()
        if (wasVr) {
            exitVrMode()
        }
        return wasVr
    }

    companion object {
        const val CINEMA_WORLD_SLUG = "01-caliber-obsidian-cinema"

        fun mediaErrorTag(what: Int, extra: Int): String = when (extra) {
            -1004 -> "[MEDIA_ERROR_IO]"
            -1007 -> "[MEDIA_ERROR_MALFORMED]"
            -1010 -> "[MEDIA_ERROR_UNSUPPORTED]"
            -110 -> "[MEDIA_ERROR_TIMED_OUT]"
            else -> when (what) {
                100 -> "[MEDIA_ERROR_SERVER_DIED]"
                else -> "[MEDIA_ERROR_${what}_$extra]"
            }
        }

        fun formatPlaybackErrorHint(title: String?, reasonTag: String? = null): String {
            val cleanTitle = title?.trim()?.takeIf { it.isNotEmpty() } ?: "video"
            val cleanTag = reasonTag?.trim()?.takeIf { it.isNotEmpty() }
                ?.let { if (it.startsWith("[") && it.endsWith("]")) it else "[$it]" }
            return if (cleanTag != null) {
                "Couldn't play $cleanTitle $cleanTag — pick another video or retry"
            } else {
                "Couldn't play $cleanTitle — pick another video or retry"
            }
        }
    }
}
