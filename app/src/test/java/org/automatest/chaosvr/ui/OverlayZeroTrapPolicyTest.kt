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
    fun cinemaScrollHeightStaysBelowTopChromeAt360dpLandscape() {
        // 360dp viewport at 3x density = 1080px; both banners visible: topChrome=144dp (432px), fixed bottom=182dp (546px)
        val viewportPx = 360 * 3
        val topChromePx = 144 * 3
        val fixedBottomPx = 182 * 3
        val maxScrollPx = OverlayLayoutPolicy.computeCinemaScrollMaxHeightPx(viewportPx, topChromePx, fixedBottomPx)
        assertEquals(34 * 3, maxScrollPx)
        assertTrue(topChromePx + maxScrollPx + fixedBottomPx <= viewportPx)

        // When banners are hidden (topChrome=60dp), cap enforces 0.28 * viewportHeight = 100dp (302px)
        val cappedNoBanners = OverlayLayoutPolicy.computeCinemaScrollMaxHeightPx(viewportPx, 60 * 3, fixedBottomPx)
        assertEquals((viewportPx * 0.28f).toInt(), cappedNoBanners)

        // Extreme / invalid inputs fail closed to 0
        assertEquals(0, OverlayLayoutPolicy.computeCinemaScrollMaxHeightPx(0, 100, 100))
        assertEquals(0, OverlayLayoutPolicy.computeCinemaScrollMaxHeightPx(360, 200, 200))
        assertEquals(0, OverlayLayoutPolicy.computeCinemaScrollMaxHeightPx(360, 60, 60, Float.NaN))
        assertEquals(0, OverlayLayoutPolicy.computeCinemaScrollMaxHeightPx(360, 60, 60, -0.5f))
    }

    @Test
    fun bannerDismissStaysClosedUntilNewDownloadOrEmpty() {
        assertFalse(OverlayLayoutPolicy.isBannerDismissed(emptySet(), setOf("movies/a.mp4")))
        assertFalse(OverlayLayoutPolicy.isBannerDismissed(setOf("movies/a.mp4"), emptySet()))
        assertTrue(OverlayLayoutPolicy.isBannerDismissed(setOf("movies/a.mp4"), setOf("movies/a.mp4")))
        assertFalse(
            OverlayLayoutPolicy.isBannerDismissed(
                setOf("movies/a.mp4"),
                setOf("movies/a.mp4", "experiences/01.mp4"),
            ),
        )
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
        assertTrue(pair.contains("\"companion_pair_close_x\""))

        // ADR-007: RestSanctuaryOverlay stays non-skippable (zero dismiss/close buttons)
        assertFalse(rest.contains("✕"))
        assertFalse(rest.contains("dismiss", ignoreCase = true))
        assertFalse(rest.contains("setOnClickListener"))

        // Dual-layer idempotent SAVED routing
        assertTrue(hub.contains("onPlaySavedExperience"))
        assertTrue(hub.contains("onPlaySavedMovie"))
        assertTrue(hub.contains("resolveSaveAction"))
        val readyIdx = main.indexOf("isExistingFileReady(")
        val reserveIdx = main.indexOf("activeDownloads.putIfAbsent(")
        assertTrue(readyIdx > 0 && reserveIdx > readyIdx)
    }
}
