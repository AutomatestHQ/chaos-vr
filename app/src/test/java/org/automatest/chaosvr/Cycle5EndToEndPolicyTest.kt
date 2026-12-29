// SPDX-License-Identifier: MIT
package org.automatest.chaosvr

import org.automatest.chaosvr.gl.StereoWorldScene
import org.automatest.chaosvr.media.CardooInputRouter
import org.automatest.chaosvr.media.ChaosPillar
import org.automatest.chaosvr.media.CinemaStereoMode
import org.automatest.chaosvr.media.CompanionCatalog
import org.automatest.chaosvr.media.CompanionMediaItem
import org.automatest.chaosvr.media.CompanionPairingConfig
import org.automatest.chaosvr.media.DownloadProgressFormatter
import org.automatest.chaosvr.media.DownloadProgressFormatter.SaveActionKind
import org.automatest.chaosvr.media.ExperienceCatalog
import org.automatest.chaosvr.media.LocalMovieItem
import org.automatest.chaosvr.ui.KeepScreenOnPolicy
import org.automatest.chaosvr.ui.OverlayLayoutPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Cycle 5 end-to-end solidification tests (#73):
 *  - Glasses-only transitions across Control Deck Page 1 & Page 2 (LOOK / EXPERIENCE / CINEMA)
 *  - DeckDwellTracker target-key refresh safety, cooldown transitions & non-monotonic clock guard
 *  - Pagination clamping across local/remote library changes
 *  - Universal X close IDs, 3-band non-overlap, ADR-007 non-skippable RestSanctuaryOverlay
 *  - Idempotent SAVED playback, KeepScreenOnPolicy & scoped non-null stale-target guard contracts
 */
class Cycle5EndToEndPolicyTest {
    private fun remote(id: String, fn: String, title: String, kind: String, size: Long) =
        CompanionMediaItem(
            id = id,
            filename = fn,
            title = title,
            kind = kind,
            extension = "mp4",
            sizeBytes = size,
            stereoMode = CinemaStereoMode.REALTIME_2D_TO_3D,
            enhanced = false,
            audioChannels = 2,
            streamPath = "/s/$fn",
            downloadPath = "/d/$fn",
            sha256 = "abc",
            thumbPath = "",
        )

    private fun local(title: String, fn: String, size: Long, mode: CinemaStereoMode = CinemaStereoMode.REALTIME_2D_TO_3D) =
        LocalMovieItem(title, File("/tmp/$fn"), null, mode, size)

    private fun sliceBetween(src: String, start: String, end: String): String {
        val s = src.indexOf(start)
        assertTrue("Missing start delimiter: $start", s >= 0)
        val e = src.indexOf(end, s + start.length)
        assertTrue("Missing end delimiter: $end", e >= 0)
        return src.substring(s, e)
    }

    @Test
    fun deckDwellTrackerResetsWhenLibraryRefreshReplacesEntryAtSameSlot() {
        val entryA = CardooInputRouter.DeckLibraryEntry(
            id = "movie-a",
            title = "Alpha",
            status = CardooInputRouter.DeckLibraryStatus.STREAM,
            kind = CardooInputRouter.DeckLibraryItemKind.MOVIE_REMOTE,
            mediaFilename = "alpha.mp4",
        )
        val entryB = entryA.copy(id = "movie-b", title = "Beta", mediaFilename = "beta.mp4")
        val stateBefore = CardooInputRouter.DeckRenderState(
            page = CardooInputRouter.DECK_PAGE_LIBRARY,
            libraryTab = CardooInputRouter.DeckLibraryTab.MOVIES,
            libraryPageItems = listOf(entryA, entryB),
        )
        val stateRefreshedSame = stateBefore.copy(libraryPageItems = listOf(entryA, entryB.copy(title = "Beta v2")))
        val stateRefreshedShifted = stateBefore.copy(libraryPageItems = listOf(entryB, entryA))
        val stateSameIdDifferentTab = stateBefore.copy(libraryTab = CardooInputRouter.DeckLibraryTab.RIDES)
        val stateSameIdDifferentKind = stateBefore.copy(
            libraryPageItems = listOf(entryA.copy(kind = CardooInputRouter.DeckLibraryItemKind.MOVIE_LOCAL)),
        )
        val stateSameIdDifferentFile = stateBefore.copy(
            libraryPageItems = listOf(entryA.copy(mediaFilename = "alpha-directors-cut.mp4")),
        )

        val slot0 = CardooInputRouter.DECK_TILE_P2_ITEM_BASE
        val keyA = CardooInputRouter.dwellTargetKey(slot0, stateBefore)
        val keyASame = CardooInputRouter.dwellTargetKey(slot0, stateRefreshedSame)
        val keyB = CardooInputRouter.dwellTargetKey(slot0, stateRefreshedShifted)
        val keyTab = CardooInputRouter.dwellTargetKey(slot0, stateSameIdDifferentTab)
        val keyKind = CardooInputRouter.dwellTargetKey(slot0, stateSameIdDifferentKind)
        val keyFile = CardooInputRouter.dwellTargetKey(slot0, stateSameIdDifferentFile)

        assertNotNull(keyA)
        assertEquals(keyA, keyASame)
        assertTrue(keyA != keyB)
        assertTrue(keyA != keyTab)
        assertTrue(keyA != keyKind)
        assertTrue(keyA != keyFile)
        assertNull(CardooInputRouter.dwellTargetKey(-1, stateBefore))
        assertNull(CardooInputRouter.dwellTargetKey(999, CardooInputRouter.DeckRenderState()))
        assertNull(CardooInputRouter.dwellTargetKey(slot0 + 5, stateBefore))
        assertEquals("p0:tile:${CardooInputRouter.DECK_TILE_LOOK}", CardooInputRouter.dwellTargetKey(CardooInputRouter.DECK_TILE_LOOK, CardooInputRouter.DeckRenderState()))

        val dwell = CardooInputRouter.DeckDwellTracker()
        assertEquals(0f, dwell.update(true, slot0, 1_000L, keyA).progress, 1e-4f)
        // Benign refresh keeping movie-a in slot 0 preserves dwell progress.
        assertEquals(0.5f, dwell.update(true, slot0, 1_600L, keyASame).progress, 1e-3f)
        // Refresh replacing slot 0 with movie-b resets dwell to 0 and refuses to fire early.
        val shifted = dwell.update(true, slot0, 2_200L, keyB)
        assertEquals(slot0, shifted.tileId)
        assertEquals(0f, shifted.progress, 1e-4f)
        assertEquals(-1, shifted.firedTileId)
        // Holding movie-b for full 1.2s fires exactly once.
        assertEquals(-1, dwell.update(true, slot0, 3_399L, keyB).firedTileId)
        assertEquals(slot0, dwell.update(true, slot0, 3_400L, keyB).firedTileId)
        // Staying on movie-b during cooldown does not re-arm.
        assertEquals(-1, dwell.update(true, slot0, 3_450L, keyB).firedTileId)
        // Target change during cooldown stays disarmed across multiple cooldown frames,
        // then requires a full 1.2s dwell after cooldown ends.
        assertEquals(-1, dwell.update(true, slot0, 3_500L, keyTab).firedTileId)
        assertEquals(-1, dwell.update(true, slot0, 3_600L, keyTab).firedTileId)
        assertEquals(0f, dwell.update(true, slot0, 3_800L, keyTab).progress, 1e-4f)
        assertEquals(-1, dwell.update(true, slot0, 4_999L, keyTab).firedTileId)
        assertEquals(slot0, dwell.update(true, slot0, 5_000L, keyTab).firedTileId)
        // Same slot id with different entry kind also resets cleanly.
        assertEquals(0f, dwell.update(true, slot0, 5_500L, keyKind).progress, 1e-4f)
        assertEquals(-1, dwell.update(true, slot0, 6_000L, keyKind).firedTileId)
        assertEquals(slot0, dwell.update(true, slot0, 6_700L, keyKind).firedTileId)
        // Backward clock jump resets active cooldown cleanly without locking dwell out.
        assertEquals(0f, dwell.update(true, slot0, 100L, keyFile).progress, 1e-4f)
        assertEquals(slot0, dwell.update(true, slot0, 1_300L, keyFile).firedTileId)
        // Discriminating cooldown saturation near Long.MAX_VALUE (wraparound would fire keyB early).
        val satDwell = CardooInputRouter.DeckDwellTracker(dwellMs = 10L, cooldownMs = 350L)
        assertEquals(0f, satDwell.update(true, slot0, Long.MAX_VALUE - 110L, keyA).progress, 1e-4f)
        assertEquals(slot0, satDwell.update(true, slot0, Long.MAX_VALUE - 100L, keyA).firedTileId)
        assertEquals(-1, satDwell.update(true, slot0, Long.MAX_VALUE - 50L, keyB).firedTileId)
        assertEquals(-1, satDwell.update(true, slot0, Long.MAX_VALUE - 10L, keyB).firedTileId)
        // Glancing off (!active / tileId < 0) preserves active cooldown when cooldownMs > dwellMs.
        val longCd = CardooInputRouter.DeckDwellTracker(dwellMs = 300L, cooldownMs = 1_000L)
        assertEquals(0f, longCd.update(true, slot0, 700L, keyA).progress, 1e-4f)
        assertEquals(slot0, longCd.update(true, slot0, 1_000L, keyA).firedTileId)
        assertEquals(-1, longCd.update(false, -1, 1_016L, null).tileId)
        assertEquals(-1, longCd.update(true, slot0, 1_032L, keyA).firedTileId)
        assertEquals(-1, longCd.update(true, slot0, 1_332L, keyA).firedTileId)
        assertEquals(0f, longCd.update(true, slot0, 2_000L, keyA).progress, 1e-4f)
        assertEquals(slot0, longCd.update(true, slot0, 2_300L, keyA).firedTileId)
        // Negative timestamps do not lock out cooldown or overflow elapsed subtraction.
        val negDwell = CardooInputRouter.DeckDwellTracker(dwellMs = 1_200L, cooldownMs = 350L)
        assertEquals(0f, negDwell.update(true, slot0, -100L, keyA).progress, 1e-4f)
        assertEquals(slot0, negDwell.update(true, slot0, 1_100L, keyA).firedTileId)
        assertEquals(0f, negDwell.update(true, slot0, -100L, keyB).progress, 1e-4f)
        assertEquals(slot0, negDwell.update(true, slot0, Long.MAX_VALUE, keyB).firedTileId)
    }

    @Test
    fun glassesOnlyPage1AndPage2FlowWithPaginationClampingIsCohesive() {
        val pin = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
        val cfg = CompanionPairingConfig("192.168.100.25", 8765, pin, "0123456789abcdef0123456789abcdef")
        val s = ChaosVrSessionController()

        s.setCompanionState(
            cfg,
            CompanionCatalog(
                movies = (1..10).map { remote("m$it", "mov-$it.mp4", "Movie $it", "movies", 1_024L) },
                experiences = (1..3).map { remote("r$it", "exp-$it.360.mp4", "Ride $it", "experiences", 2_048L) },
            ),
        )
        s.updateLocalLibraries(
            movies = listOf(local("Movie 1", "mov-1.mp4", 1_024L)),
            experiences = emptyList(),
        )

        // Enter VR -> open Deck Page 1 -> cycle pillars & toggles -> jump to Page 2.
        s.enterVrMode()
        assertTrue(s.isVrMode)
        assertTrue(s.toggleDiegeticMenu())
        assertTrue(s.diegeticMenuOpen)
        assertEquals(CardooInputRouter.DECK_PAGE_CONTROL, s.deckPage)
        assertTrue(s.toggleAutoWalk())
        assertTrue(s.autoWalkEnabled)

        s.selectPillar(ChaosPillar.EXPERIENCE)
        assertFalse(s.autoWalkEnabled)
        s.selectExperience("01-hyper-rollercoaster")
        assertEquals(CinemaStereoMode.VR360_SBS, s.cinemaStereoMode)

        s.selectPillar(ChaosPillar.CINEMA)
        assertFalse(s.autoWalkEnabled)
        assertTrue(s.toggleCinemaImmersiveFullscreen())
        assertTrue(s.toggleCinemaReclineMode())
        assertEquals(CinemaStereoMode.FULL_SBS, s.cycleCinemaStereoMode())

        // BT step traverses Page 1 -> Page 2 page 0 -> Page 2 page 1 -> Page 1 wrap.
        s.selectDeckLibraryTab(CardooInputRouter.DeckLibraryTab.MOVIES)
        assertEquals(CardooInputRouter.DECK_PAGE_LIBRARY to 0, s.stepDeckForward())
        assertEquals(8, s.deckLibraryPageItems().size)
        assertEquals(CardooInputRouter.DeckLibraryStatus.OFFLINE, s.deckLibraryPageItems().first().status)
        assertEquals(CardooInputRouter.DECK_PAGE_LIBRARY to 1, s.stepDeckForward())
        assertEquals(2, s.deckLibraryPageItems().size)
        assertEquals(CardooInputRouter.DECK_PAGE_CONTROL to 0, s.stepDeckForward())

        // Background shrink from 2 pages to 1 clamps deckLibraryPage back to 0.
        assertEquals(CardooInputRouter.DECK_PAGE_LIBRARY to 0, s.stepDeckForward())
        assertEquals(CardooInputRouter.DECK_PAGE_LIBRARY to 1, s.stepDeckForward())
        s.setCompanionState(
            cfg,
            CompanionCatalog(
                movies = listOf(remote("m2", "mov-2.mp4", "Movie 2", "movies", 1_024L)),
                experiences = emptyList(),
            ),
        )
        assertEquals(1, s.deckLibraryPageCount())
        assertEquals(0, s.deckLibraryPage)
        assertEquals(2, s.deckLibraryPageItems().size)

        // Switching to WORLDS & RIDES exposes all 10 worlds and 10 curated rides.
        s.selectDeckLibraryTab(CardooInputRouter.DeckLibraryTab.WORLDS)
        assertEquals(10, s.deckLibraryEntries().size)
        s.selectDeckLibraryTab(CardooInputRouter.DeckLibraryTab.RIDES)
        assertEquals(ExperienceCatalog.ALL_EXPERIENCES.size, s.deckLibraryEntries().size)
        assertEquals(CardooInputRouter.DECK_PAGE_CONTROL to 0, s.stepDeckBackward())

        // Returning to LOOK switches activeWorld back to Voxel Bastion while preserving cinema prefs.
        s.selectPillar(ChaosPillar.LOOK)
        assertEquals(StereoWorldScene.VOXEL_BASTION_SLUG, s.activeWorld)
        assertTrue(s.cinemaImmersiveFullscreen)
        assertTrue(s.cinemaReclineMode)
        s.exitVrMode()
        assertFalse(s.isVrMode)
        assertFalse(s.diegeticMenuOpen)
        assertFalse(s.autoWalkEnabled)
    }

    @Test
    fun overlayEscapeSavedKeepScreenOnAndScopedDwellGuardsHold() {
        // 3-band non-overlap at 360dp landscape (3x density) with positive scroll budgets.
        val vp = 360 * 3
        val topChrome = 130 * 3
        val cinemaFixed = 176 * 3
        val expFixed = 92 * 3
        val cinemaMax = OverlayLayoutPolicy.computeCinemaScrollMaxHeightPx(vp, topChrome, cinemaFixed)
        val expMax = OverlayLayoutPolicy.computePanelScrollMaxHeightPx(vp, topChrome, expFixed)
        assertEquals(54 * 3, cinemaMax)
        assertEquals(138 * 3, expMax)
        assertTrue(topChrome + cinemaMax + cinemaFixed <= vp)
        assertTrue(topChrome + expMax + expFixed <= vp)

        // Idempotent SAVED guard never re-downloads ready offline media or trusts stale percent=100.
        assertEquals(SaveActionKind.PLAY_LOCAL, DownloadProgressFormatter.resolveSaveAction(false, true, false))
        assertTrue(DownloadProgressFormatter.isExistingFileReady(true, 4_096L, 4_096L))
        assertFalse(DownloadProgressFormatter.isSlotSaved(isLocalReady = false, hasError = false))
        assertTrue(DownloadProgressFormatter.isSlotSaved(isLocalReady = true, hasError = false))
        assertFalse(DownloadProgressFormatter.isSlotSaved(isLocalReady = true, hasError = true))

        // KeepScreenOnPolicy remains awake only while resumed with an active reason.
        assertFalse(KeepScreenOnPolicy.shouldKeepScreenOn(false, true, true, 2, true))
        assertTrue(KeepScreenOnPolicy.shouldKeepScreenOn(true, true, false, 0, false))
        assertFalse(KeepScreenOnPolicy.shouldKeepScreenOn(true, false, false, 0, false))

        // Scoped source contracts across renderer, MainActivity, overlays & ADR-007 rest screen.
        val renderer = File("src/main/java/org/automatest/chaosvr/gl/ChaosVrGlRenderer.kt").readText()
        val main = File("src/main/java/org/automatest/chaosvr/MainActivity.kt").readText()
        val hub = File("src/main/java/org/automatest/chaosvr/ui/KidHubOverlay.kt").readText()
        val parent = File("src/main/java/org/automatest/chaosvr/ui/ParentDrawerView.kt").readText()
        val pair = File("src/main/java/org/automatest/chaosvr/ui/CompanionPairDialog.kt").readText()
        val rest = File("src/main/java/org/automatest/chaosvr/ui/RestSanctuaryOverlay.kt").readText()

        assertTrue(renderer.contains("CardooInputRouter.dwellTargetKey(hitTile, state)"))
        assertTrue(renderer.contains("deckDwellTracker.update(true, activeHitTile, nowMs, dwellKey)"))
        assertTrue(renderer.contains("gazedDeckTarget = if (dwellSnap.tileId >= 0 && dwellKey != null) dwellSnap.tileId to dwellKey else null"))
        assertTrue(renderer.contains("onDeckTileActivated?.invoke(dwellSnap.firedTileId, dwellKey)"))

        val onActivated = sliceBetween(main, "onDeckTileActivated = {", "val root = FrameLayout")
        assertTrue(onActivated.contains("activateDeckTile(tileId, viaDwell = true, expectedTargetKey = expectedTargetKey)"))

        val btSelect = sliceBetween(main, "CardooInputRouter.CardooCommand.DeckSelectGazed -> {", "CardooInputRouter.CardooCommand.ToggleCinemaViewMode")
        assertTrue(btSelect.contains("renderer.gazedDeckTarget"))
        assertTrue(btSelect.contains("expectedTargetKey = target.second"))

        val singleTap = sliceBetween(main, "private fun dispatchCardooSingleTap()", "val spriteHit =")
        assertTrue(singleTap.contains("renderer.gazedDeckTarget"))
        assertTrue(singleTap.contains("expectedTargetKey = target.second"))

        val activateFn = sliceBetween(main, "private fun activateDeckTile(tileId: Int, viaDwell: Boolean, expectedTargetKey: String)", "CardooInputRouter.DECK_TILE_SEEK_BACK")
        assertTrue(activateFn.contains("CardooInputRouter.dwellTargetKey(tileId, deckSnap) != expectedTargetKey"))
        assertTrue(activateFn.contains("deckSnap.libraryPageItems.getOrNull("))

        val syncDeck = sliceBetween(main, "private fun syncDeckStateToRenderer()", "private fun syncParentDrawer()")
        assertTrue(syncDeck.indexOf("renderer.deckState = snap") < syncDeck.indexOf("renderer.diegeticMenuOpen = true"))
        assertTrue(syncDeck.contains("renderer.clearGazedDeckTarget()"))

        for (id in listOf("hint_dismiss_btn", "active_downloads_dismiss_btn", "look_panel_close_btn", "exp_panel_close_btn", "enjoy_panel_close_btn")) {
            assertTrue("Missing $id in KidHubOverlay.kt", hub.contains("\"$id\""))
        }
        assertTrue(parent.contains("\"parent_close_x_btn\""))
        assertTrue(pair.contains("\"companion_pair_close_x\""))
        assertFalse(rest.contains("✕"))
        assertFalse(rest.contains("setOnClickListener"))
    }
}
