// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.ui

import org.automatest.chaosvr.media.DownloadProgressFormatter
import org.automatest.chaosvr.media.DownloadProgressFormatter.SaveActionKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class OverlayZeroTrapPolicyTest {
    @Test
    fun cinemaAndExperienceScrollHeightsStayBelowTopChromeAt360dpLandscape() {
        // 360dp viewport at 3x density = 1080px; actual topBar(46dp) + both banners(42+42=84dp) = 130dp
        val viewportPx = 360 * 3
        val topChromePx = 130 * 3
        val fixedCinemaBottomPx = 176 * 3
        val maxCinemaPx = OverlayLayoutPolicy.computeCinemaScrollMaxHeightPx(viewportPx, topChromePx, fixedCinemaBottomPx)
        // 1 full 48dp-thumb movie row (52dp row + 1dp+1dp list vpad = 54dp) fits cleanly with both banners open
        assertEquals(54 * 3, maxCinemaPx)
        assertTrue(maxCinemaPx >= 54 * 3)
        assertTrue(topChromePx + maxCinemaPx + fixedCinemaBottomPx <= viewportPx)

        // When banners are hidden (topChrome=46dp), cap enforces 0.28 * viewportHeight = 100dp (302px)
        val cappedNoBanners = OverlayLayoutPolicy.computeCinemaScrollMaxHeightPx(viewportPx, 46 * 3, fixedCinemaBottomPx)
        assertEquals((viewportPx * 0.28f).toInt(), cappedNoBanners)

        // EXPERIENCE panel: expHeader(40) + expPanelPad(2) + ctaRow(48) + bottomColPad(2) = 92dp fixed
        val expScrollPx = OverlayLayoutPolicy.computePanelScrollMaxHeightPx(viewportPx, topChromePx, 92 * 3)
        assertEquals(138 * 3, expScrollPx)
        assertTrue(topChromePx + expScrollPx + 92 * 3 <= viewportPx)

        // Extreme / invalid inputs fail closed to 0
        assertEquals(0, OverlayLayoutPolicy.computeCinemaScrollMaxHeightPx(0, 100, 100))
        assertEquals(0, OverlayLayoutPolicy.computeCinemaScrollMaxHeightPx(360, 200, 200))
        assertEquals(0, OverlayLayoutPolicy.computeCinemaScrollMaxHeightPx(360, 60, 60, Float.NaN))
        assertEquals(0, OverlayLayoutPolicy.computeCinemaScrollMaxHeightPx(360, 60, 60, -0.5f))
        assertEquals(0, OverlayLayoutPolicy.computePanelScrollMaxHeightPx(0, 100, 100))
        assertEquals(0, OverlayLayoutPolicy.computePanelScrollMaxHeightPx(360, 250, 200))
    }

    @Test
    fun bannerDismissStaysClosedAndPrunesFinishedKeys() {
        assertFalse(OverlayLayoutPolicy.isBannerDismissed(emptySet(), setOf("movies/a.mp4")))
        assertFalse(OverlayLayoutPolicy.isBannerDismissed(setOf("movies/a.mp4"), emptySet()))
        assertTrue(OverlayLayoutPolicy.isBannerDismissed(setOf("movies/a.mp4"), setOf("movies/a.mp4")))
        assertFalse(
            OverlayLayoutPolicy.isBannerDismissed(
                setOf("movies/a.mp4"),
                setOf("movies/a.mp4", "experiences/01.mp4"),
            ),
        )
        // Pruning A when only B remains active ensures restarting A re-shows the banner
        val pruned = OverlayLayoutPolicy.pruneDismissedKeys(setOf("A", "B"), setOf("B"))
        assertEquals(setOf("B"), pruned)
        assertFalse(OverlayLayoutPolicy.isBannerDismissed(pruned, setOf("A", "B")))
        assertEquals(emptySet<String>(), OverlayLayoutPolicy.pruneDismissedKeys(setOf("A"), emptySet()))
    }

    @Test
    fun idempotentSavedAndExistingFileGuardsRouteProperly() {
        assertEquals(SaveActionKind.PLAY_LOCAL, DownloadProgressFormatter.resolveSaveAction(false, true, false))
        assertEquals(SaveActionKind.DOWNLOAD, DownloadProgressFormatter.resolveSaveAction(false, false, false))
        assertEquals(SaveActionKind.DOWNLOAD, DownloadProgressFormatter.resolveSaveAction(false, false, true))
        assertEquals(SaveActionKind.DOWNLOAD, DownloadProgressFormatter.resolveSaveAction(false, true, true))
        assertEquals(SaveActionKind.DISABLED, DownloadProgressFormatter.resolveSaveAction(true, true, false))

        assertTrue(DownloadProgressFormatter.isExistingFileReady(true, 1024L, 1024L))
        assertTrue(DownloadProgressFormatter.isExistingFileReady(true, 1024L, 0L))
        assertFalse(DownloadProgressFormatter.isExistingFileReady(false, 1024L, 1024L))
        assertFalse(DownloadProgressFormatter.isExistingFileReady(true, 0L, 0L))
        assertFalse(DownloadProgressFormatter.isExistingFileReady(true, 512L, 1024L))

        // Stale percent=100 snapshot must never force SAVED / OFFLINE READY when isLocalReady == false
        assertFalse(DownloadProgressFormatter.isSlotSaved(isLocalReady = false, hasError = false))
        assertFalse(DownloadProgressFormatter.isSlotSaved(isLocalReady = true, hasError = true))
        assertTrue(DownloadProgressFormatter.isSlotSaved(isLocalReady = true, hasError = false))
    }

    @Test
    fun overlaySourceContractsEnforceZeroTrapAndNonSkippableRest() {
        val hub = File("src/main/java/org/automatest/chaosvr/ui/KidHubOverlay.kt").readText()
        val parent = File("src/main/java/org/automatest/chaosvr/ui/ParentDrawerView.kt").readText()
        val pair = File("src/main/java/org/automatest/chaosvr/ui/CompanionPairDialog.kt").readText()
        val rest = File("src/main/java/org/automatest/chaosvr/ui/RestSanctuaryOverlay.kt").readText()
        val main = File("src/main/java/org/automatest/chaosvr/MainActivity.kt").readText()

        // 3-band LinearLayout(VERTICAL), no fixed 112dp moviesScroll
        assertTrue(hub.contains(") : LinearLayout(context)"))
        assertTrue(hub.contains("orientation = VERTICAL"))
        assertTrue(hub.contains("LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f)"))
        assertFalse(hub.contains("112f * density"))
        assertTrue(hub.contains("class MaxHeightScrollView"))
        assertTrue(hub.contains("override fun onInterceptTouchEvent"))
        assertTrue(hub.contains("if (maxHeightPx == Int.MAX_VALUE)"))
        assertTrue(hub.contains("local != null && localReady"))
        assertTrue(hub.contains("append(loc.videoFile.name).append(':').append(loc.sizeBytes)"))
        assertTrue(hub.contains("expContentScroll"))
        assertTrue(hub.contains("pruneDismissedKeys"))
        assertFalse(hub.contains("snap?.percent == 100 || slot.isLocalReady"))
        assertTrue(hub.contains("DownloadProgressFormatter.isSlotSaved(slot.isLocalReady"))
        assertTrue(main.contains("downloadProgress.entries.removeIf { (_, snap) -> snap.percent >= 100 }"))
        assertTrue(main.contains("matchLocalFileVerified("))
        assertTrue(main.contains("localFileOverride"))

        // Required unique X close/dismiss buttons
        for (id in listOf(
            "hint_dismiss_btn",
            "active_downloads_dismiss_btn",
            "look_panel_close_btn",
            "exp_panel_close_btn",
            "enjoy_panel_close_btn",
        )) {
            assertTrue("Missing $id in KidHubOverlay.kt", hub.contains("\"$id\""))
        }
        assertTrue(parent.contains("\"parent_close_x_btn\""))
        assertTrue(parent.contains("48f * density"))
        assertTrue(parent.contains("ScrollView(context)"))
        assertTrue(pair.contains("\"companion_pair_close_x\""))

        // ADR-007: RestSanctuaryOverlay stays non-skippable (zero dismiss/close buttons)
        assertFalse(rest.contains("✕"))
        assertFalse(rest.contains("dismiss", ignoreCase = true))
        assertFalse(rest.contains("setOnClickListener"))

        // Dual-layer idempotent SAVED routing
        assertTrue(hub.contains("onPlaySavedExperience"))
        assertTrue(hub.contains("onPlaySavedMovie"))
        assertTrue(hub.contains("resolveSaveAction"))
        assertTrue(main.contains(".part"))
        assertTrue(main.contains("Offline copy unavailable"))
        val readyIdx = main.indexOf("isExistingFileReady(")
        val reserveIdx = main.indexOf("activeDownloads.putIfAbsent(")
        assertTrue(readyIdx > 0 && reserveIdx > readyIdx)
    }
}
