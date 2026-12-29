// SPDX-License-Identifier: MIT
package org.automatest.chaosvr

import org.automatest.chaosvr.copilot.CommandReceipt
import org.automatest.chaosvr.gl.StereoWorldScene
import org.automatest.chaosvr.media.CardooInputRouter
import org.automatest.chaosvr.media.ChaosPillar
import org.automatest.chaosvr.media.CinemaStereoMode
import org.automatest.chaosvr.media.CompanionCatalog
import org.automatest.chaosvr.media.CompanionPairingConfig
import org.automatest.chaosvr.media.ExperienceCatalog
import org.automatest.chaosvr.safety.RestMode
import org.automatest.chaosvr.worlds.BastionSlot
import org.automatest.chaosvr.worlds.VoxelHit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChaosVrSessionControllerTest {
    @Test
    fun defaultsToVoxelBastionAndHandlesModeWorldAndParentSettings() {
        val session = ChaosVrSessionController()
        assertEquals(StereoWorldScene.VOXEL_BASTION_SLUG, session.activeWorld)
        assertEquals(ChaosPillar.LOOK, session.activePillar)
        assertFalse(session.isVrMode)
        assertFalse(session.parentDrawerOpen)

        session.selectWorld("02-starlight-observatory")
        assertEquals("02-starlight-observatory", session.activeWorld)
        session.selectWorld("unknown-world-slug")
        assertEquals("02-starlight-observatory", session.activeWorld)

        assertEquals(54.5f, session.setKidIpdMm(54.5f), 1e-4f)
        assertEquals(50.0f, session.setKidIpdMm(40.0f), 1e-4f)
        assertEquals(1.5f, session.setParallaxDeg(2.5f), 1e-4f)
        session.setSessionCapMinutes(40)
        assertEquals(40, session.restTimer.sessionCapMinutes)

        session.enterVrMode()
        assertTrue(session.isVrMode)
        session.openParentDrawer()
        assertTrue(session.parentDrawerOpen)
        session.closeParentDrawerAndLock()
        assertFalse(session.parentDrawerOpen)
        session.exitVrMode()
        assertFalse(session.isVrMode)
    }

    @Test
    fun bastionActionsSpritesDawnAndRestBreakRoundTrip() {
        val session = ChaosVrSessionController()
        assertEquals("PLACE_WALL", session.onBastionTap())
        assertEquals(1, session.wallsPlaced)
        session.selectHotbarSlot(BastionSlot.EMERALD_BEACON)
        assertEquals("LIGHT_BEACON", session.onBastionTap())
        assertEquals(1, session.beaconsLit)
        session.selectHotbarSlot(BastionSlot.PICK)
        assertEquals("HARVEST_CRYSTAL", session.onBastionTap())
        assertEquals(1, session.crystalsHarvested)
        assertEquals("CYCLE_HOTBAR:WALL", session.onBastionTap(pitchDeg = -65f))
        assertEquals("WALK_FORWARD", session.onBastionHoldWalk(0.6f))
        session.recordSpriteDissolved(2)
        assertEquals(2, session.spritesDissolved)
        assertEquals(2, session.crystalsHarvested)
        session.advanceBastionNight(120f)
        assertEquals(0.5f, session.bastionDawnFraction(), 1e-3f)

        session.updateThermal(43.5f, 1000L)
        assertEquals("SEVERE", session.thermalLabel)

        session.triggerRestBreak()
        assertEquals(RestMode.REST_BREAK_20S, session.restTimer.mode)
        assertEquals("09-zen-lantern-courtyard", session.activeWorld)
        assertFalse(session.finishRestBreakIfElapsed())
        session.restTimer.tickRest(20L)
        assertTrue(session.finishRestBreakIfElapsed())
        assertEquals(StereoWorldScene.VOXEL_BASTION_SLUG, session.activeWorld)
    }

    @Test
    fun parentCommandsAndWidevinePolicyDelegateCorrectly() {
        val session = ChaosVrSessionController()
        val ok = session.handleParentCommand("comfort.set_ipd", "58.0")
        assertTrue(ok is CommandReceipt.Accepted)
        assertEquals(58.0f, session.kidIpdMm, 1e-4f)
        assertTrue(session.handleParentCommand("comfort.set_parallax", "1.2") is CommandReceipt.Accepted)
        assertTrue(session.handleParentCommand("world.switch", "03-coral-reef-sanctuary") is CommandReceipt.Accepted)
        assertEquals("03-coral-reef-sanctuary", session.activeWorld)
        assertTrue(session.handleParentCommand("safety.trigger_rest", "") is CommandReceipt.Accepted)
        assertTrue(session.handleParentCommand("safety.end_session", "") is CommandReceipt.Accepted)
        assertTrue(session.handleParentCommand("bad.command", "x") is CommandReceipt.Rejected)
        assertEquals(org.automatest.chaosvr.media.CinemaDrmTier.TIER_B_WIDEVINE_PROTECTED, session.evaluateWidevine(true, false).tier)
    }

    @Test
    fun cinemaControlsCycleAllFormatsToggleSgsrInterpAndSurround() {
        val session = ChaosVrSessionController()
        assertFalse(session.isCinemaWorld())
        session.selectWorld(ChaosVrSessionController.CINEMA_WORLD_SLUG)
        assertTrue(session.isCinemaWorld())

        assertEquals(CinemaStereoMode.REALTIME_2D_TO_3D, session.cinemaStereoMode)
        assertEquals(CinemaStereoMode.FULL_SBS, session.cycleCinemaStereoMode())
        assertEquals(CinemaStereoMode.HALF_SBS, session.cycleCinemaStereoMode())
        assertEquals(CinemaStereoMode.FULL_OU, session.cycleCinemaStereoMode())
        assertEquals(CinemaStereoMode.HALF_OU, session.cycleCinemaStereoMode())
        assertEquals(CinemaStereoMode.ANAGLYPH_RC, session.cycleCinemaStereoMode())
        assertEquals(CinemaStereoMode.VR180_SBS, session.cycleCinemaStereoMode())
        assertEquals(CinemaStereoMode.VR360_MONO, session.cycleCinemaStereoMode())
        assertEquals(CinemaStereoMode.VR360_OU, session.cycleCinemaStereoMode())
        assertEquals(CinemaStereoMode.VR360_SBS, session.cycleCinemaStereoMode())
        assertEquals(CinemaStereoMode.FLAT_2D, session.cycleCinemaStereoMode())
        assertEquals(CinemaStereoMode.REALTIME_2D_TO_3D, session.cycleCinemaStereoMode())
        session.setCinemaStereoMode(CinemaStereoMode.FULL_SBS)
        assertEquals(CinemaStereoMode.FULL_SBS, session.cinemaStereoMode)

        assertTrue(session.cinemaSgsrEnabled)
        assertFalse(session.toggleCinemaSgsr())
        assertTrue(session.toggleCinemaSgsr())

        assertTrue(session.cinemaInterpEnabled)
        assertFalse(session.toggleCinemaInterp())
        assertTrue(session.toggleCinemaInterp())

        assertEquals("WARM", session.cinemaSurroundLabel())
        assertEquals(2, session.cycleCinemaSurroundPreset())
        assertEquals("HALL", session.cinemaSurroundLabel())
        assertEquals(0, session.cycleCinemaSurroundPreset())
        assertEquals("DRY", session.cinemaSurroundLabel())
        assertEquals(1, session.cycleCinemaSurroundPreset())

        session.updateCinemaPlayback(playing = true, title = "Space Adventure", channels = 6)
        assertTrue(session.cinemaPlaying)
        assertEquals("Space Adventure", session.cinemaNowPlaying)
        assertEquals(6, session.cinemaChannels)
    }

    @Test
    fun threePillarsCardooButtonsDiegeticMenuAndVoxelInteractionsWork() {
        val session = ChaosVrSessionController()
        val pin = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
        val cfg = CompanionPairingConfig("192.168.100.25", 8765, pin, "0123456789abcdef0123456789abcdef")
        session.setCompanionState(cfg, CompanionCatalog(emptyList(), emptyList()))
        assertEquals(cfg, session.companionConfig)

        // LOOK pillar voxel mine & build via CardoO single/double taps
        val hit = VoxelHit(0, 1, -1, 0, 1, 0)
        session.selectHotbarSlot(BastionSlot.PICK)
        assertEquals("MINE_VOXEL", session.onCardooSingleTap(hit, spriteDissolved = false))
        assertEquals(1, session.blocksMined)
        assertEquals("BUILD_VOXEL", session.onCardooDoubleTap(hit))
        assertEquals(1, session.blocksBuilt)
        assertEquals("DISSOLVE_SPRITE", session.onCardooSingleTap(null, spriteDissolved = true))
        session.selectHotbarSlot(BastionSlot.EMERALD_BEACON)
        assertEquals(org.automatest.chaosvr.worlds.VoxelKind.EMERALD_BEACON, session.currentVoxelKind())
        val beaconHit = VoxelHit(1, 1, -1, 1, 1, 0)
        assertEquals("BUILD_VOXEL", session.onCardooSingleTap(beaconHit, spriteDissolved = false))
        assertEquals(1, session.beaconsLit)

        // assert-justified: 5-orb diegetic switcher ring replaced legacy 4-orb slot mapping (0=LOOK, 1=EXPERIENCE, 2=CINEMA, 3=HALL<->FULL3D, 4=EXIT_VR)
        assertTrue(session.toggleDiegeticMenu())
        session.selectDiegeticSlot(0)
        assertEquals("SWITCH_PILLAR:LOOK", session.onCardooSingleTap(null, false))
        session.toggleDiegeticMenu()
        session.selectDiegeticSlot(1)
        assertEquals("SWITCH_PILLAR:EXPERIENCE", session.onCardooSingleTap(null, false))
        assertEquals(ChaosPillar.EXPERIENCE, session.activePillar)
        assertEquals(ExperienceCatalog.PROCEDURAL_COASTER_ID, session.activeWorld)
        assertEquals("NEXT_ITEM", CardooInputRouter.routeKeyDown(ChaosPillar.EXPERIENCE, CardooInputRouter.KEY_VOLUME_UP).javaClass.simpleName.let { "NEXT_ITEM".takeIf { _ -> it == "NextItem" } })

        session.selectExperience("01-hyper-rollercoaster")
        assertEquals(ExperienceCatalog.PLAYER_360_WORLD_SLUG, session.activeWorld)
        assertEquals(CinemaStereoMode.VR360_SBS, session.cinemaStereoMode)
        assertEquals("TOGGLE_PLAY_PAUSE", session.onCardooSingleTap(null, false))
        assertTrue(session.onCardooDoubleTap(null).startsWith("CYCLE_STEREO:"))

        session.toggleDiegeticMenu()
        session.selectDiegeticSlot(0)
        assertEquals("SWITCH_PILLAR:LOOK", session.onCardooSingleTap(null, false))
        session.toggleDiegeticMenu()
        session.selectDiegeticSlot(1)
        assertEquals("SWITCH_PILLAR:EXPERIENCE", session.onCardooSingleTap(null, false))
        session.toggleDiegeticMenu()
        session.selectDiegeticSlot(2)
        assertEquals("SWITCH_PILLAR:CINEMA", session.onCardooSingleTap(null, false))
        assertTrue(session.isCinemaWorld())
        // assert-justified: prior double-tap in EXPERIENCE cycled VR360_SBS -> FLAT_2D (non-spherical preserved by CINEMA)
        assertEquals(CinemaStereoMode.FLAT_2D, session.cinemaStereoMode)

        assertEquals("CINEMA_FULL_3D", session.onCardooDoubleTap(null))
        assertTrue(session.cinemaImmersiveFullscreen)
        session.toggleDiegeticMenu()
        session.selectDiegeticSlot(3)
        assertEquals("CINEMA_HALL", session.onCardooSingleTap(null, false))
        assertFalse(session.cinemaImmersiveFullscreen)

        session.enterVrMode()
        session.toggleDiegeticMenu()
        session.selectDiegeticSlot(4)
        assertEquals("EXIT_VR", session.onCardooSingleTap(null, false))
        assertFalse(session.isVrMode)
        session.closeDiegeticMenu()
        assertFalse(session.diegeticMenuOpen)

        session.selectExperience("01-hyper-rollercoaster")
        assertEquals(CinemaStereoMode.VR360_SBS, session.cinemaStereoMode)
        session.selectPillar(ChaosPillar.CINEMA)
        assertEquals(CinemaStereoMode.REALTIME_2D_TO_3D, session.cinemaStereoMode)
        session.prepareLocalMovieProfile(CinemaStereoMode.HALF_SBS)
        assertEquals(CinemaStereoMode.HALF_SBS, session.cinemaStereoMode)
        assertTrue(session.cinemaSgsrEnabled)
        assertTrue(session.cinemaInterpEnabled)
        session.selectPillar(ChaosPillar.LOOK)
        assertEquals(StereoWorldScene.VOXEL_BASTION_SLUG, session.activeWorld)
    }

    @Test
    fun playbackErrorRecoveryExitsVrClearsPlayingAndFormatsRedactedHints() {
        val session = ChaosVrSessionController()
        session.selectPillar(ChaosPillar.CINEMA)
        session.enterVrMode()
        session.toggleDiegeticMenu()
        session.updateCinemaPlayback(playing = true, title = "Space Trip", channels = 6)

        assertTrue(session.recoverFromPlaybackError())
        assertFalse(session.isVrMode)
        assertFalse(session.cinemaPlaying)
        assertFalse(session.diegeticMenuOpen)
        // Second call when already out of VR is idempotent and returns false.
        assertFalse(session.recoverFromPlaybackError())

        assertEquals("[MEDIA_ERROR_IO]", ChaosVrSessionController.mediaErrorTag(1, -1004))
        assertEquals("[MEDIA_ERROR_MALFORMED]", ChaosVrSessionController.mediaErrorTag(1, -1007))
        assertEquals("[MEDIA_ERROR_UNSUPPORTED]", ChaosVrSessionController.mediaErrorTag(1, -1010))
        assertEquals("[MEDIA_ERROR_TIMED_OUT]", ChaosVrSessionController.mediaErrorTag(1, -110))
        assertEquals("[MEDIA_ERROR_SERVER_DIED]", ChaosVrSessionController.mediaErrorTag(100, 0))
        assertEquals("[MEDIA_ERROR_1_42]", ChaosVrSessionController.mediaErrorTag(1, 42))

        assertEquals(
            "Couldn't play Space Trip [OPEN_FAILED] — pick another video or retry",
            ChaosVrSessionController.formatPlaybackErrorHint("Space Trip", "OPEN_FAILED"),
        )
        assertEquals(
            "Couldn't play video [MEDIA_ERROR_IO] — pick another video or retry",
            ChaosVrSessionController.formatPlaybackErrorHint("  ", "[MEDIA_ERROR_IO]"),
        )
        assertEquals(
            "Couldn't play Space Trip — pick another video or retry",
            ChaosVrSessionController.formatPlaybackErrorHint("Space Trip", null),
        )
    }

    @Test
    fun autoWalkSafetyGuardsAndDeckPageStateEnforceSafeDisables() {
        val session = ChaosVrSessionController()
        assertFalse(session.autoWalkEnabled)
        assertTrue(session.isAutoWalkAllowed())
        assertTrue(session.toggleAutoWalk())
        assertTrue(session.autoWalkEnabled)

        // Switching to Cinema / Experience / Coaster disables auto-walk safely and refuses re-enable.
        session.selectPillar(ChaosPillar.CINEMA)
        assertFalse(session.autoWalkEnabled)
        assertFalse(session.setAutoWalkEnabled(true))
        session.selectExperience(ExperienceCatalog.PROCEDURAL_COASTER_ID)
        assertFalse(session.autoWalkEnabled)
        assertFalse(session.toggleAutoWalk())
        session.selectExperience("01-hyper-rollercoaster")
        assertFalse(session.autoWalkEnabled)
        assertFalse(session.setAutoWalkEnabled(true))

        // LOOK pillar allows auto-walk; cinema playing/pause, parent drawer, rest break, exitVr disable it.
        session.selectPillar(ChaosPillar.LOOK)
        assertTrue(session.setAutoWalkEnabled(true))
        session.updateCinemaPlayback(playing = true, title = "Clip", channels = 2)
        assertFalse(session.autoWalkEnabled)
        assertFalse(session.setAutoWalkEnabled(true))
        session.updateCinemaPlayback(playing = false, title = "Clip", channels = 2)
        assertFalse(session.autoWalkEnabled)
        assertTrue(session.setAutoWalkEnabled(true))
        session.openParentDrawer()
        assertFalse(session.autoWalkEnabled)
        session.closeParentDrawerAndLock()
        assertTrue(session.setAutoWalkEnabled(true))
        session.triggerRestBreak()
        assertFalse(session.autoWalkEnabled)
        assertFalse(session.setAutoWalkEnabled(true))

        // Fresh session for deck page wrapping + reset on close + render state snapshot.
        val s2 = ChaosVrSessionController()
        s2.toggleDiegeticMenu()
        assertEquals(CardooInputRouter.DECK_PAGE_CONTROL, s2.deckPage)
        assertEquals(CardooInputRouter.DECK_PAGE_LIBRARY, s2.nextDeckPage())
        assertEquals(CardooInputRouter.DECK_PAGE_CONTROL, s2.nextDeckPage())
        assertEquals(CardooInputRouter.DECK_PAGE_LIBRARY, s2.prevDeckPage())
        assertEquals(CardooInputRouter.DECK_PAGE_CONTROL, s2.setDeckPage(-4))
        assertEquals(CardooInputRouter.DECK_PAGE_LIBRARY, s2.setDeckPage(9))
        val snap = s2.snapshotDeckRenderState()
        assertEquals(CardooInputRouter.DECK_PAGE_LIBRARY, snap.page)
        assertEquals(ChaosPillar.LOOK, snap.activePillar)
        s2.toggleDiegeticMenu()
        assertEquals(CardooInputRouter.DECK_PAGE_CONTROL, s2.deckPage)

        s2.setAutoWalkEnabled(true)
        assertTrue(s2.autoWalkEnabled)
        assertTrue(s2.handleParentCommand("world.switch", ChaosVrSessionController.CINEMA_WORLD_SLUG) is CommandReceipt.Accepted)
        assertFalse(s2.autoWalkEnabled)
        s2.selectWorld(StereoWorldScene.VOXEL_BASTION_SLUG)
        assertTrue(s2.setAutoWalkEnabled(true))
        s2.enterVrMode()
        s2.toggleDiegeticMenu()
        // Auto-triggered rest/cap transition closes open Deck and disables auto-walk.
        assertFalse(s2.enforceRestStateGuards())
        s2.restTimer.setSessionCapMinutes(20)
        s2.restTimer.tickActive(1200L)
        assertTrue(s2.restTimer.mode != RestMode.ACTIVE)
        assertTrue(s2.enforceRestStateGuards())
        assertFalse(s2.diegeticMenuOpen)
        assertFalse(s2.autoWalkEnabled)

        s2.exitVrMode()
        assertFalse(s2.autoWalkEnabled)
        assertFalse(s2.diegeticMenuOpen)
    }

    @Test
    fun page2LibraryNavigationBtScrollAndLocalUpdatesWorkCleanly() {
        fun remote(id: String, fn: String, title: String, kind: String, size: Long) =
            org.automatest.chaosvr.media.CompanionMediaItem(id, fn, title, kind, "mp4", size, CinemaStereoMode.REALTIME_2D_TO_3D, false, 2, "/s/$fn", "/d/$fn", "abc", "")
        fun local(title: String, fn: String, size: Long) =
            org.automatest.chaosvr.media.LocalMovieItem(title, java.io.File("/tmp/$fn"), null, CinemaStereoMode.REALTIME_2D_TO_3D, size)

        val s = ChaosVrSessionController()
        val pin = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
        val cfg = CompanionPairingConfig("192.168.100.25", 8765, pin, "0123456789abcdef0123456789abcdef")
        s.setCompanionState(
            cfg,
            CompanionCatalog(
                movies = listOf(
                    remote("m1", "Alpha.mp4", "Alpha", "movies", 100L),
                    remote("m2", "Beta.mp4", "Beta", "movies", 200L),
                ),
                experiences = listOf(
                    remote("r11", "11-mars.360.mp4", "Mars Flight", "experiences", 500L),
                    remote("r12", "12-moon.360.mp4", "Moon Hop", "experiences", 500L),
                    remote("r13", "13-ring.360.mp4", "Saturn Ring", "experiences", 500L),
                ),
            ),
        )
        s.updateLocalLibraries(
            movies = listOf(
                local("Alpha", "alpha.mp4", 100L),
                local("Gamma", "gamma.mp4", 150L),
            ),
            experiences = emptyList(),
        )

        // Default WORLDS (10 items -> 2 pages). BT Vol+/Vol- steps Page 1 <-> Page 2 (0) <-> Page 2 (1).
        s.toggleDiegeticMenu()
        assertEquals(CardooInputRouter.DeckLibraryTab.WORLDS, s.deckLibraryTab)
        assertEquals(10, s.deckLibraryEntries().size)
        assertEquals(2, s.deckLibraryPageCount())
        assertEquals(CardooInputRouter.DECK_PAGE_LIBRARY to 0, s.stepDeckForward())
        assertEquals(8, s.snapshotDeckRenderState().libraryPageItems.size)
        assertEquals(CardooInputRouter.DECK_PAGE_LIBRARY to 1, s.stepDeckForward())
        assertEquals(2, s.snapshotDeckRenderState().libraryPageItems.size)
        assertEquals(CardooInputRouter.DECK_PAGE_CONTROL to 0, s.stepDeckForward())

        assertEquals(CardooInputRouter.DECK_PAGE_LIBRARY to 1, s.stepDeckBackward())
        assertEquals(CardooInputRouter.DECK_PAGE_LIBRARY to 0, s.stepDeckBackward())
        assertEquals(CardooInputRouter.DECK_PAGE_CONTROL to 0, s.stepDeckBackward())

        // RIDES (10 curated + 3 extras = 13 -> 2 pages).
        s.selectDeckLibraryTab(CardooInputRouter.DeckLibraryTab.RIDES)
        s.setDeckPage(CardooInputRouter.DECK_PAGE_LIBRARY)
        val rideSnap0 = s.snapshotDeckRenderState()
        assertEquals(10, rideSnap0.worldCount)
        assertEquals(13, rideSnap0.rideCount)
        assertEquals(3, rideSnap0.movieCount)
        assertEquals(8, rideSnap0.libraryPageItems.size)
        assertEquals(1, s.nextDeckLibraryPage())
        assertEquals(5, s.deckLibraryPageItems().size)
        assertEquals(0, s.prevDeckLibraryPage())

        // Removing remote extras clamps deckLibraryPage back cleanly (multi-page shrink while on page 1/2).
        s.selectDeckLibraryTab(CardooInputRouter.DeckLibraryTab.MOVIES)
        s.updateLocalLibraries(
            movies = (1..17).map { local("Mov $it", "mov-$it.mp4", 100L) },
            experiences = emptyList(),
        )
        assertEquals(3, s.deckLibraryPageCount())
        assertEquals(1, s.nextDeckLibraryPage())
        assertEquals(2, s.nextDeckLibraryPage())
        assertEquals(0, s.nextDeckLibraryPage())
        assertEquals(2, s.prevDeckLibraryPage())
        // Shrink 3 pages -> 2 pages via updateLocalLibraries while sitting on page index 2.
        s.updateLocalLibraries(
            movies = (1..9).map { local("Mov $it", "mov-$it.mp4", 100L) },
            experiences = emptyList(),
        )
        assertEquals(2, s.deckLibraryPageCount())
        assertEquals(1, s.deckLibraryPage)
        // Shrink 2 pages -> 1 page via setCompanionState while sitting on page index 1.
        s.updateLocalLibraries(emptyList(), emptyList())
        s.setCompanionState(cfg, CompanionCatalog(movies = (1..10).map { remote("m$it", "m$it.mp4", "M$it", "movies", 100L) }, experiences = emptyList()))
        assertEquals(1, s.nextDeckLibraryPage())
        s.setCompanionState(cfg, CompanionCatalog(movies = listOf(remote("m1", "m1.mp4", "M1", "movies", 100L)), experiences = emptyList()))
        assertEquals(1, s.deckLibraryPageCount())
        assertEquals(0, s.deckLibraryPage)

        // 0-item MOVIES tab: BT Vol+/Vol- and PREV/NEXT stay safely on page 0.
        s.setCompanionState(cfg, CompanionCatalog(emptyList(), emptyList()))
        s.setDeckPage(CardooInputRouter.DECK_PAGE_CONTROL)
        assertEquals(CardooInputRouter.DECK_PAGE_LIBRARY to 0, s.stepDeckForward())
        assertEquals(CardooInputRouter.DECK_PAGE_CONTROL to 0, s.stepDeckForward())
        assertEquals(CardooInputRouter.DECK_PAGE_LIBRARY to 0, s.stepDeckBackward())
        assertEquals(CardooInputRouter.DECK_PAGE_CONTROL to 0, s.stepDeckBackward())
        assertEquals(0, s.nextDeckLibraryPage())
        assertEquals(0, s.prevDeckLibraryPage())

        // snapshotDeckRenderState skips heavy page-item slice when Deck is closed or on Page 1,
        // while keeping libraryPageCount accurate (ceil(activeItems.size / 8), min 1) for interop.
        s.selectDeckLibraryTab(CardooInputRouter.DeckLibraryTab.WORLDS)
        s.setDeckPage(CardooInputRouter.DECK_PAGE_LIBRARY)
        assertEquals(8, s.snapshotDeckRenderState().libraryPageItems.size)
        assertEquals(2, s.snapshotDeckRenderState().libraryPageCount)
        assertEquals(CardooInputRouter.DECK_PAGE_CONTROL, s.setDeckPage(CardooInputRouter.DECK_PAGE_CONTROL))
        assertEquals(0, s.deckLibraryPage)
        assertTrue(s.snapshotDeckRenderState().libraryPageItems.isEmpty())
        assertEquals(2, s.snapshotDeckRenderState().libraryPageCount)
        assertEquals(0, s.snapshotDeckRenderState().movieCount)
        s.setDeckPage(CardooInputRouter.DECK_PAGE_LIBRARY)
        s.closeDiegeticMenu()
        assertEquals(CardooInputRouter.DECK_PAGE_CONTROL, s.deckPage)
        assertEquals(0, s.deckLibraryPage)
        assertTrue(s.snapshotDeckRenderState().libraryPageItems.isEmpty())
        assertEquals(2, s.snapshotDeckRenderState().libraryPageCount)

        // Closed-deck libraryPageCount tracks MOVIES (0 -> 1, 9 -> 2, 16 -> 2, 17 -> 3) and RIDES accurately.
        s.selectDeckLibraryTab(CardooInputRouter.DeckLibraryTab.MOVIES)
        assertEquals(1, s.snapshotDeckRenderState().libraryPageCount)
        s.setCompanionState(cfg, CompanionCatalog(movies = (1..9).map { remote("m$it", "m$it.mp4", "M$it", "movies", 100L) }, experiences = emptyList()))
        assertEquals(2, s.snapshotDeckRenderState().libraryPageCount)
        s.setCompanionState(cfg, CompanionCatalog(movies = (1..16).map { remote("m$it", "m$it.mp4", "M$it", "movies", 100L) }, experiences = emptyList()))
        assertEquals(2, s.snapshotDeckRenderState().libraryPageCount)
        s.setCompanionState(cfg, CompanionCatalog(movies = (1..17).map { remote("m$it", "m$it.mp4", "M$it", "movies", 100L) }, experiences = emptyList()))
        assertEquals(3, s.snapshotDeckRenderState().libraryPageCount)
        s.selectDeckLibraryTab(CardooInputRouter.DeckLibraryTab.RIDES)
        assertEquals(2, s.snapshotDeckRenderState().libraryPageCount)
    }
}
