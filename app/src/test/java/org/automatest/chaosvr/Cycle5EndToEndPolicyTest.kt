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
 *  - DeckDwellTracker target-key refresh safety (mid-dwell refresh cannot silently shift targets)
 *  - Pagination clamping across local/remote library changes
 *  - Universal X overlay escape, 3-band non-overlap, ADR-007 non-skippable RestSanctuaryOverlay
 *  - Idempotent SAVED playback, KeepScreenOnPolicy, and Caliber v2.0 restraint invariants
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

    @Test
    fun deckDwellTrackerResetsWhenLibraryRefreshReplacesEntryAtSameSlot() {
        val entryA = CardooInputRouter.DeckLibraryEntry(
            id = "movie-a",
            title = "Alpha",
            status = CardooInputRouter.DeckLibraryStatus.STREAM,
            kind = CardooInputRouter.DeckLibraryItemKind.MOVIE_REMOTE,
        )
        val entryB = entryA.copy(id = "movie-b", title = "Beta")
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

        val slot0 = CardooInputRouter.DECK_TILE_P2_ITEM_BASE
        val keyA = CardooInputRouter.dwellTargetKey(slot0, stateBefore)
        val keyASame = CardooInputRouter.dwellTargetKey(slot0, stateRefreshedSame)
        val keyB = CardooInputRouter.dwellTargetKey(slot0, stateRefreshedShifted)
        val keyTab = CardooInputRouter.dwellTargetKey(slot0, stateSameIdDifferentTab)
        val keyKind = CardooInputRouter.dwellTargetKey(slot0, stateSameIdDifferentKind)

        assertNotNull(keyA)
        assertEquals(keyA, keyASame)
        assertTrue(keyA != keyB)
        assertTrue(keyA != keyTab)
        assertTrue(keyA != keyKind)
        assertNull(CardooInputRouter.dwellTargetKey(-1, stateBefore))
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
        assertEquals(slot0, dwell.update(true, slot0, 5_000L, keyTab).firedTileId)
        // Same slot id with different entry kind also resets cleanly.
        assertEquals(0f, dwell.update(true, slot0, 5_500L, keyKind).progress, 1e-4f)
        assertEquals(-1, dwell.update(true, slot0, 6_000L, keyKind).firedTileId)
        assertEquals(slot0, dwell.update(true, slot0, 6_700L, keyKind).firedTileId)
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
        s.toggleDiegeticMenu()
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

        // BT step traverses Page 1 -> Page 2 page 0 -> Page 2 page 1 -> Page 1.
        s.selectDeckLibraryTab(CardooInputRouter.DeckLibraryTab.MOVIES)
        assertEquals(CardooInputRouter.DECK_PAGE_LIBRARY to 0, s.stepDeckForward())
        assertEquals(8, s.deckLibraryPageItems().size)
        assertEquals(CardooInputRouter.DeckLibraryStatus.OFFLINE, s.deckLibraryPageItems().first().status)
        assertEquals(CardooInputRouter.DECK_PAGE_LIBRARY to 1, s.stepDeckForward())
        assertEquals(2, s.deckLibraryPageItems().size)

        // Background shrink from 2 pages to 1 clamps deckLibraryPage back to 0.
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

        // Back to LOOK resets cinema view flags safely and EXIT VR closes Deck cleanly.
        s.selectPillar(ChaosPillar.LOOK)
        assertEquals(StereoWorldScene.VOXEL_BASTION_SLUG, s.activeWorld)
        s.exitVrMode()
        assertFalse(s.isVrMode)
        assertFalse(s.diegeticMenuOpen)
        assertFalse(s.autoWalkEnabled)
    }

    @Test
    fun endToEndOverlayEscapeSavedKeepScreenOnAndDwellGuardInvariantsHold() {
        // 3-band non-overlap at 360dp landscape (3x density).
        val vp = 360 * 3
        val topChrome = 130 * 3
        val cinemaFixed = 176 * 3
        val expFixed = 92 * 3
        assertTrue(topChrome + OverlayLayoutPolicy.computeCinemaScrollMaxHeightPx(vp, topChrome, cinemaFixed) + cinemaFixed <= vp)
        assertTrue(topChrome + OverlayLayoutPolicy.computePanelScrollMaxHeightPx(vp, topChrome, expFixed) + expFixed <= vp)

        // Idempotent SAVED guard never re-downloads ready offline media.
        assertEquals(SaveActionKind.PLAY_LOCAL, DownloadProgressFormatter.resolveSaveAction(false, true, false))
        assertTrue(DownloadProgressFormatter.isExistingFileReady(true, 4_096L, 4_096L))
        assertFalse(DownloadProgressFormatter.isSlotSaved(isLocalReady = false, hasError = false))

        // KeepScreenOnPolicy remains awake only while resumed with an active reason.
        assertFalse(KeepScreenOnPolicy.shouldKeepScreenOn(false, true, true, 2, true))
        assertTrue(KeepScreenOnPolicy.shouldKeepScreenOn(true, true, false, 0, false))
        assertFalse(KeepScreenOnPolicy.shouldKeepScreenOn(true, false, false, 0, false))

        // Source contracts: target-key dwell guard wired end-to-end across renderer & MainActivity,
        // and ADR-007 RestSanctuaryOverlay remains strictly non-skippable.
        val renderer = File("src/main/java/org/automatest/chaosvr/gl/ChaosVrGlRenderer.kt").readText()
        val main = File("src/main/java/org/automatest/chaosvr/MainActivity.kt").readText()
        val rest = File("src/main/java/org/automatest/chaosvr/ui/RestSanctuaryOverlay.kt").readText()
        assertTrue(renderer.contains("CardooInputRouter.dwellTargetKey(hitTile, state)"))
        assertTrue(renderer.contains("deckDwellTracker.update(true, activeHitTile, nowMs, dwellKey)"))
        assertTrue(renderer.contains("onDeckTileActivated?.invoke(dwellSnap.firedTileId, dwellKey)"))
        assertTrue(main.contains("CardooInputRouter.dwellTargetKey(tileId, session.snapshotDeckRenderState())"))
        assertTrue(main.contains("if (currentKey != expectedTargetKey) return@runOnUiThread"))
        assertFalse(rest.contains("✕"))
        assertFalse(rest.contains("setOnClickListener"))
    }
}
