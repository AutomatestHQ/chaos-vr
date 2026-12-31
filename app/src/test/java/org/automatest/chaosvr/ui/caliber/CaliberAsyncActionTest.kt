// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.ui.caliber

import org.automatest.chaosvr.media.CompanionCatalog
import org.automatest.chaosvr.media.CompanionCatalogCoordinator
import org.automatest.chaosvr.media.CompanionLanClient
import org.automatest.chaosvr.media.CompanionPairingConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.SocketTimeoutException
import java.util.ArrayDeque
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger

class CaliberAsyncActionTest {

    @Test
    fun fourPhaseLifecycleDeduplicatesInFlightAndResetsSafelyAfter1200ms() {
        var nowMs = 1_766_952_000_000L
        var reduceMotion = false
        val scheduled = mutableListOf<Pair<Long, Runnable>>()
        var cancelCount = 0
        val snapshots = mutableListOf<CaliberAsyncActionSnapshot>()

        val controller = CaliberAsyncActionController(
            idleLabel = "REFRESH",
            reduceMotionProvider = { reduceMotion },
            clockMs = { nowMs },
            scheduleReset = { delayMs, task -> scheduled += delayMs to task },
            cancelPendingResets = { cancelCount++ },
            onStateChanged = { snapshots += it },
        )

        // Phase 0: IDLE
        assertEquals(CaliberAsyncActionPhase.IDLE, controller.currentSnapshot.phase)
        assertEquals("REFRESH", controller.currentSnapshot.label)
        assertTrue(controller.currentSnapshot.preserveZeroCls)
        assertEquals(48f, controller.currentSnapshot.minHeightDp, 0.0001f)
        assertEquals(104f, controller.currentSnapshot.minWidthDp, 0.0001f)
        assertFalse(controller.isInFlight())
        assertFalse(controller.isDisposed())

        // Phase 1 -> 2: IDLE -> LOADING (0.97 press + VIRTUAL_KEY haptic + OpticalIconSwap 180ms + dedupe lock)
        assertTrue(controller.beginAction())
        assertTrue(controller.isInFlight())
        assertEquals(1, snapshots.size)
        val loading = snapshots.last()
        assertEquals(CaliberAsyncActionPhase.LOADING, loading.phase)
        assertEquals(CaliberHapticCue.VIRTUAL_KEY, loading.hapticCue)
        assertEquals(0.97f, loading.pressScale, 0.0001f)
        assertEquals(180, loading.opticalSwapMs)
        assertEquals(220, loading.confirmPulseMs)
        assertEquals("SYNCING", loading.label)

        // Concurrent tap & external sync while LOADING must be deduped (0 duplicate events)
        assertFalse(controller.beginAction())
        assertFalse(controller.syncExternalLoading())
        assertEquals(1, snapshots.size)

        // Phase 3: LOADING -> SUCCESS ("✓ Updated" 1.2s + ConfirmPulse 220ms + CONFIRM haptic + freshness timestamp)
        nowMs += 500L
        assertTrue(controller.completeSuccess())
        assertFalse(controller.isInFlight())
        val success = snapshots.last()
        assertEquals(CaliberAsyncActionPhase.SUCCESS, success.phase)
        assertEquals("✓ Updated", success.label)
        assertEquals(CaliberHapticCue.CONFIRM, success.hapticCue)
        assertEquals(nowMs, success.lastUpdatedEpochMs)
        assertEquals(1_200L, success.settledHoldMs)
        assertNull(success.errorMessage)
        assertEquals(1, scheduled.size)
        assertEquals(1_200L, scheduled.first().first)

        // Phase 4: Scheduled 1.2s reset returns cleanly to IDLE while keeping lastUpdatedEpochMs
        scheduled.first().second.run()
        val idleAfter = snapshots.last()
        assertEquals(CaliberAsyncActionPhase.IDLE, idleAfter.phase)
        assertEquals("REFRESH", idleAfter.label)
        assertEquals(CaliberHapticCue.NONE, idleAfter.hapticCue)
        assertEquals(nowMs, idleAfter.lastUpdatedEpochMs)

        // External background loading uses NONE haptic
        assertTrue(controller.syncExternalLoading())
        assertEquals(CaliberHapticCue.NONE, snapshots.last().hapticCue)

        // Error path: REJECT haptic + redacted error message + 1-tap RETRY
        assertTrue(controller.completeError("https://192.168.1.9:8765/api?token=supersecret123456"))
        val err = snapshots.last()
        assertEquals(CaliberAsyncActionPhase.ERROR, err.phase)
        assertEquals("RETRY", err.label)
        assertEquals(CaliberHapticCue.REJECT, err.hapticCue)
        assertNotNull(err.errorMessage)
        assertFalse(err.errorMessage!!.contains("supersecret123456"))
        assertFalse(err.errorMessage!!.contains("192.168.1.9"))
        assertTrue(err.errorMessage!!.lowercase().contains("retry"))

        // Reduced motion collapses pressScale -> 1.0f, opticalSwapMs -> 0, confirmPulseMs -> 0
        reduceMotion = true
        assertTrue(controller.beginAction())
        val reducedLoading = snapshots.last()
        assertEquals(1.0f, reducedLoading.pressScale, 0.0001f)
        assertEquals(0, reducedLoading.opticalSwapMs)
        assertEquals(0, reducedLoading.confirmPulseMs)

        // Reset to idle with clearLastUpdated clears timestamp
        controller.resetToIdle(clearLastUpdated = true)
        assertEquals(CaliberAsyncActionPhase.IDLE, controller.currentSnapshot.phase)
        assertNull(controller.currentSnapshot.lastUpdatedEpochMs)
        assertTrue(cancelCount > 0)
    }

    @Test
    fun lifecycleSafetyDisposeCancelsTimersAndBlocksStaleCallbacks() {
        val scheduled = mutableListOf<Runnable>()
        var cancelCalls = 0
        val events = mutableListOf<CaliberAsyncActionSnapshot>()

        val controller = CaliberAsyncActionController(
            scheduleReset = { _, r -> scheduled += r },
            cancelPendingResets = { cancelCalls++ },
            onStateChanged = { events += it },
        )

        assertTrue(controller.beginAction())
        assertTrue(controller.completeSuccess(nowEpochMs = 1_000L, emitHaptic = false))
        assertEquals(CaliberHapticCue.NONE, events.last().hapticCue)
        assertEquals(1, scheduled.size)

        // Re-trigger before first 1.2s timer fires -> stale timer must be ignored!
        assertTrue(controller.beginAction())
        scheduled.first().run()
        assertEquals(CaliberAsyncActionPhase.LOADING, controller.currentSnapshot.phase)

        // Complete again and dispose before reset fires -> timer & subsequent completions are suppressed!
        assertTrue(controller.completeSuccess(nowEpochMs = 2_000L))
        val eventsBeforeDispose = events.size
        controller.dispose()
        assertTrue(controller.isDisposed())
        assertTrue(cancelCalls >= 3)

        scheduled.last().run()
        assertFalse(controller.beginAction())
        assertFalse(controller.syncExternalLoading())
        assertFalse(controller.completeSuccess(nowEpochMs = 3_000L))
        assertFalse(controller.completeError("SocketTimeoutException", emitHaptic = false))
        controller.resetToIdle()
        assertEquals(eventsBeforeDispose, events.size)
    }

    @Test
    fun relativeFreshnessRedactionAndPullToRefreshPolicyContractsHold() {
        val base = 1_766_952_000_000L
        assertEquals("Never synced", CaliberAsyncAction.formatRelativeAge(null, base))
        assertEquals("Never synced", CaliberAsyncAction.formatRelativeAge(0L, base))
        assertEquals("Just now", CaliberAsyncAction.formatRelativeAge(base + 5_000L, base))
        assertEquals("Just now", CaliberAsyncAction.formatRelativeAge(base - 4_000L, base))
        assertEquals("12s ago", CaliberAsyncAction.formatRelativeAge(base - 12_000L, base))
        assertEquals("31m ago", CaliberAsyncAction.formatRelativeAge(base - 31L * 60_000L, base))
        assertEquals("2h ago", CaliberAsyncAction.formatRelativeAge(base - 2L * 3_600_000L, base))
        assertEquals("3d ago", CaliberAsyncAction.formatRelativeAge(base - 3L * 86_400_000L, base))

        assertEquals("Not paired", CaliberAsyncAction.formatCompanionFreshness(false, false, null, base))
        assertEquals("Synced · Just now", CaliberAsyncAction.formatCompanionFreshness(true, true, base, base + 1_000L))
        assertEquals("Offline · 31m ago", CaliberAsyncAction.formatCompanionFreshness(true, false, base - 31L * 60_000L, base))
        assertEquals("Offline · Not synced", CaliberAsyncAction.formatCompanionFreshness(true, false, null, base))
        assertEquals("Connected", CaliberAsyncAction.formatCompanionFreshness(true, true, null, base))

        // Error redaction covers known exceptions & strips sensitive tokens/URLs/IPs/paths
        assertEquals("Sync failed — tap Retry", CaliberAsyncAction.redactErrorReason(null))
        assertEquals("Sync failed — tap Retry", CaliberAsyncAction.redactErrorReason("   "))
        assertEquals("Companion timed out — tap Retry", CaliberAsyncAction.redactErrorReason("SocketTimeoutException"))
        assertEquals("Companion security pin mismatch — tap Retry", CaliberAsyncAction.redactErrorReason("SSLHandshakeException"))
        assertEquals("Companion unreachable — check PC & tap Retry", CaliberAsyncAction.redactErrorReason("UnknownHostException"))
        assertEquals("Sync busy — tap Retry", CaliberAsyncAction.redactErrorReason("RejectedExecutionException"))
        assertEquals("Library scan error — tap Retry", CaliberAsyncAction.redactErrorReason("IOException"))
        val redactedUrl = CaliberAsyncAction.redactErrorReason("https://192.168.1.2:8765/x?token=abc")
        assertEquals("Sync failed — tap Retry", redactedUrl)
        val redactedMixed = CaliberAsyncAction.redactErrorReason(
            "Auth fail chaosvr://10.0.0.5:8765 Bearer tok123456 \"token\":\"secret999\" C:\\Users\\admin\\k.pem /etc/shadow/file [fe80::1]:8443\u202E\nline2",
        )
        assertFalse(redactedMixed.contains("secret999"))
        assertFalse(redactedMixed.contains("tok123456"))
        assertFalse(redactedMixed.contains("10.0.0.5"))
        assertFalse(redactedMixed.contains("fe80::1"))
        assertFalse(redactedMixed.contains("/etc/shadow"))
        assertFalse(redactedMixed.contains("Users\\admin"))
        assertFalse(redactedMixed.contains("\u202E"))
        assertFalse(redactedMixed.contains("\n"))
        assertTrue(redactedMixed.endsWith("tap Retry"))
        assertEquals("Please retry now", CaliberAsyncAction.redactErrorReason("Please retry now"))
        assertEquals("Mapping error — tap Retry", CaliberAsyncAction.redactErrorReason("Mapping error"))
        assertEquals("Companion security pin mismatch — tap Retry", CaliberAsyncAction.redactErrorReason("SPKI error"))

        // Pull-to-refresh rubber-band physics & Voxel Emerald palette guard
        assertEquals(0f, CaliberPullToRefreshPolicy.dampedPullDp(-10f), 0.0001f)
        assertEquals(0f, CaliberPullToRefreshPolicy.dampedPullDp(Float.NaN), 0.0001f)
        val damped = CaliberPullToRefreshPolicy.dampedPullDp(140f)
        assertTrue(damped > 0f && damped < CaliberPullToRefreshPolicy.MAX_PULL_DP)
        assertEquals(0f, CaliberPullToRefreshPolicy.progressFraction(-1f), 0.0001f)
        assertEquals(0f, CaliberPullToRefreshPolicy.progressFraction(Float.NaN), 0.0001f)
        assertEquals(0.5f, CaliberPullToRefreshPolicy.progressFraction(36f), 0.001f)
        assertEquals(1.0f, CaliberPullToRefreshPolicy.progressFraction(200f), 0.001f)
        assertFalse(CaliberPullToRefreshPolicy.shouldTrigger(71.9f, alreadyRefreshing = false))
        assertTrue(CaliberPullToRefreshPolicy.shouldTrigger(72.0f, alreadyRefreshing = false))
        assertFalse(CaliberPullToRefreshPolicy.shouldTrigger(80.0f, alreadyRefreshing = true))
        assertFalse(CaliberPullToRefreshPolicy.shouldTrigger(Float.NaN, alreadyRefreshing = false))

        assertEquals("#0F172A", CaliberPullToRefreshPolicy.CANVAS_BG_HEX)
        assertEquals("#162033", CaliberPullToRefreshPolicy.WELL_BG_HEX)
        assertEquals("#4ADE32", CaliberPullToRefreshPolicy.SPINNER_ACCENT_HEX)
        assertEquals("#3C8527", CaliberPullToRefreshPolicy.PRIMARY_FILL_HEX)
        assertEquals("#FFFFFF", CaliberPullToRefreshPolicy.PRIMARY_ON_TEXT_HEX)
        assertEquals("#64748B", CaliberPullToRefreshPolicy.BORDER_HEX)
        assertTrue(
            CaliberVrTokens.isValidPrimaryCtaContrast(
                CaliberPullToRefreshPolicy.PRIMARY_FILL_HEX,
                CaliberPullToRefreshPolicy.PRIMARY_ON_TEXT_HEX,
            ),
        )
        assertFalse(
            CaliberVrTokens.isValidPrimaryCtaContrast(
                CaliberPullToRefreshPolicy.PRIMARY_FILL_HEX,
                CaliberPullToRefreshPolicy.SPINNER_ACCENT_HEX,
            ),
        )
    }

    @Test
    fun companionCoordinatorDeduplicatesManualRefreshAndTracksLastSeenAcrossOfflineErrors() {
        val ioQueue = ArrayDeque<Runnable>()
        val snapshots = mutableListOf<CompanionCatalogCoordinator.Snapshot>()
        val callCount = AtomicInteger(0)
        var clock = 1_766_952_000_000L

        val cfg = CompanionPairingConfig("192.168.100.25", 8765, "d".repeat(64), "0123456789abcdef0123456789abcdef")
        val client = CompanionLanClient(cfg)

        val coordinator = CompanionCatalogCoordinator(
            ioExecutor = Executor { ioQueue.add(it) },
            uiExecutor = Executor { it.run() },
            fetchCatalogFn = {
                if (callCount.incrementAndGet() == 1) {
                    CompanionLanClient.CatalogRecoveryResult(CompanionCatalog(emptyList(), emptyList()))
                } else {
                    throw SocketTimeoutException("pc asleep")
                }
            },
            onStateChanged = { snapshots += it },
            clockMs = { clock },
        )

        coordinator.attachClient(client)
        assertNull(coordinator.lastSeenEpochMs)

        // First manual refresh enters LOADING; second concurrent tap is deduplicated!
        assertTrue(coordinator.onManualRefresh())
        assertTrue(coordinator.inFlight)
        assertFalse(coordinator.onManualRefresh())
        assertEquals(1, ioQueue.size)

        // Complete success records lastSeenEpochMs
        clock += 2_000L
        ioQueue.removeFirst().run()
        assertFalse(coordinator.inFlight)
        assertFalse(coordinator.lastFailed)
        assertEquals(clock, coordinator.lastSeenEpochMs)
        assertEquals(clock, snapshots.last().lastSeenEpochMs)
        assertNull(snapshots.last().errorReason)

        // Next refresh fails offline -> preserves previous lastSeenEpochMs for "Offline · Xm ago" & sets redacted errorReason
        val seenAt = clock
        clock += 31L * 60_000L
        assertTrue(coordinator.onManualRefresh())
        ioQueue.removeFirst().run()
        assertTrue(coordinator.lastFailed)
        assertEquals(seenAt, coordinator.lastSeenEpochMs)
        assertEquals("Companion timed out — tap Retry", coordinator.lastErrorReason)
        assertEquals("Companion timed out — tap Retry", snapshots.last().errorReason)
        assertEquals(
            "Offline · 31m ago",
            CaliberAsyncAction.formatCompanionFreshness(
                isPaired = true,
                isOnline = !coordinator.lastFailed,
                lastSeenEpochMs = coordinator.lastSeenEpochMs,
                nowEpochMs = clock,
            ),
        )

        // Clearing resets lastSeenEpochMs & errorReason
        coordinator.onCleared()
        assertNull(coordinator.lastSeenEpochMs)
        assertNull(coordinator.lastErrorReason)
    }

    @Test
    fun androidAndIosSurfacesWirePullToRefreshAndCaliberAsyncAction() {
        val repoRoot = listOf(File("."), File(".."))
            .map { it.canonicalFile }
            .first { File(it, "app/src/main/java/org/automatest/chaosvr/MainActivity.kt").isFile }
        val mainActivity = File(repoRoot, "app/src/main/java/org/automatest/chaosvr/MainActivity.kt").readText()
        val hubOverlay = File(repoRoot, "app/src/main/java/org/automatest/chaosvr/ui/KidHubOverlay.kt").readText()
        val ptrView = File(repoRoot, "app/src/main/java/org/automatest/chaosvr/ui/CaliberPullToRefreshView.kt").readText()
        val iosApp = File(repoRoot, "ios-player/Sources/ChaosVRApp/ChaosVRApp.swift").readText()

        assertTrue(mainActivity.contains("CaliberAsyncActionController"))
        assertTrue(mainActivity.contains("companionRefreshAction.dispose()"))
        assertTrue(mainActivity.contains("localLibraryRefreshAction.dispose()"))
        assertTrue(hubOverlay.contains("CaliberPullToRefreshScrollView"))
        assertTrue(hubOverlay.contains("CaliberAsyncActionButtonView"))
        assertTrue(hubOverlay.contains("fontFeatureSettings = \"tnum, zero\""))
        assertTrue(ptrView.contains("HapticFeedbackConstants.VIRTUAL_KEY"))
        assertTrue(ptrView.contains("HapticFeedbackConstants.CONFIRM"))
        assertTrue(ptrView.contains("HapticFeedbackConstants.REJECT"))
        assertTrue(ptrView.contains("activePointerId"))
        assertTrue(iosApp.contains(".refreshable"))
        assertTrue(iosApp.contains("CaliberRefreshButton"))
        assertTrue(iosApp.contains("TimelineView(.periodic"))
    }
}
