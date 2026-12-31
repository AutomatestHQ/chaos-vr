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
            "Auth fail chaosvr://10.0.0.5:8765 Bearer tok123456 Authorization: Basic dXNlcjpwYXNz Proxy-Authorization: Digest c2VjcmV0 \"token\":\"secret999\" C:\\Users\\admin\\k.pem /etc/shadow/file [fe80::1]:8443\u202E\nline2",
        )
        assertFalse(redactedMixed.contains("secret999"))
        assertFalse(redactedMixed.contains("tok123456"))
        assertFalse(redactedMixed.contains("dXNlcjpwYXNz"))
        assertFalse(redactedMixed.contains("c2VjcmV0"))
        assertFalse(redactedMixed.contains("10.0.0.5"))
        assertFalse(redactedMixed.contains("fe80::1"))
        assertFalse(redactedMixed.contains("/etc/shadow"))
        assertFalse(redactedMixed.contains("Users\\admin"))
        assertFalse(redactedMixed.contains("\u202E"))
        assertFalse(redactedMixed.contains("\n"))
        assertTrue(redactedMixed.endsWith("tap Retry"))
        val redactedBasicOnly = CaliberAsyncAction.redactErrorReason("HTTP 401 Authorization: Basic YWRtaW46c3VwZXJzZWNyZXQ=")
        assertFalse(redactedBasicOnly.contains("YWRtaW46c3VwZXJzZWNyZXQ="))
        assertFalse(redactedBasicOnly.contains("Basic"))
        assertTrue(redactedBasicOnly.contains("[redacted]"))
        val redactedStandaloneBasic = CaliberAsyncAction.redactErrorReason("Rejected Basic c29tZTpzZWNyZXQ= credential")
        assertFalse(redactedStandaloneBasic.contains("c29tZTpzZWNyZXQ="))
        assertTrue(redactedStandaloneBasic.contains("Basic [redacted]"))
        val redactedDigest = CaliberAsyncAction.redactErrorReason(
            "401 Authorization: Digest username=\"alice\", realm=\"api\", cnonce=\"deadbeef\", response=\"cafebabe\"",
        )
        assertFalse(redactedDigest.contains("alice"))
        assertFalse(redactedDigest.contains("deadbeef"))
        assertFalse(redactedDigest.contains("cafebabe"))
        val redactedDelims = CaliberAsyncAction.redactErrorReason(
            "Err Basic: YWRtaW46c3VwZXI= Bearer=tok98765 Basic\"c2VjcmV0Mg==\" Bearer\u00A0nbspSecret42",
        )
        assertFalse(redactedDelims.contains("YWRtaW46c3VwZXI="))
        assertFalse(redactedDelims.contains("tok98765"))
        assertFalse(redactedDelims.contains("c2VjcmV0Mg=="))
        assertFalse(redactedDelims.contains("nbspSecret42"))
        val redactedCookieAndQuoted = CaliberAsyncAction.redactErrorReason(
            "Cookie: session=abc123; csrf=xyz789 {\"password\": \"my secret pass\", \"Authorization\": \"Basic YWRtaW46cGFzcw==\"}",
        )
        assertFalse(redactedCookieAndQuoted.contains("abc123"))
        assertFalse(redactedCookieAndQuoted.contains("xyz789"))
        assertFalse(redactedCookieAndQuoted.contains("secret pass"))
        assertFalse(redactedCookieAndQuoted.contains("YWRtaW46cGFzcw=="))

        // PDCA-2 RSI (#152): unclosed-quote truncated secrets, standalone Digest, and zero-width chars
        val unclosedBearer = CaliberAsyncAction.redactErrorReason("Err Bearer \"tok123truncated")
        assertFalse(unclosedBearer.contains("tok123truncated"))
        assertTrue(unclosedBearer.contains("Bearer [redacted]"))
        val unclosedSingleKv = CaliberAsyncAction.redactErrorReason("Fail password='my truncated secret")
        assertFalse(unclosedSingleKv.contains("truncated secret"))
        assertTrue(unclosedSingleKv.contains("[redacted]"))
        val unclosedAuthHeader = CaliberAsyncAction.redactErrorReason("Authorization: Bearer \"hdrTok999")
        assertFalse(unclosedAuthHeader.contains("hdrTok999"))
        val unclosedCookie = CaliberAsyncAction.redactErrorReason("Cookie: \"sess=leakedCookie77")
        assertFalse(unclosedCookie.contains("leakedCookie77"))

        val standaloneDigest = CaliberAsyncAction.redactErrorReason(
            "HTTP 401 Digest username=\"alice\", realm=\"api\", nonce=\"n123\", response=\"cafebabe\"",
        )
        assertFalse(standaloneDigest.contains("alice"))
        assertFalse(standaloneDigest.contains("n123"))
        assertFalse(standaloneDigest.contains("cafebabe"))
        assertTrue(standaloneDigest.contains("Digest [redacted]"))
        val truncatedStandaloneDigest = CaliberAsyncAction.redactErrorReason(
            "401 Digest username=\"bob\", response=\"deadbeef99",
        )
        assertFalse(truncatedStandaloneDigest.contains("bob"))
        assertFalse(truncatedStandaloneDigest.contains("deadbeef99"))

        val zwSeparator = CaliberAsyncAction.redactErrorReason(
            "Err Bearer\u200BzwTok1 Basic\u200CzwTok2 Token\u200DzwTok3 Bearer\uFEFFzwTok4",
        )
        assertFalse(zwSeparator.contains("zwTok1"))
        assertFalse(zwSeparator.contains("zwTok2"))
        assertFalse(zwSeparator.contains("zwTok3"))
        assertFalse(zwSeparator.contains("zwTok4"))
        assertFalse(zwSeparator.contains("\u200B"))
        assertFalse(zwSeparator.contains("\u200C"))
        assertFalse(zwSeparator.contains("\u200D"))
        assertFalse(zwSeparator.contains("\uFEFF"))
        val zwIntraWord = CaliberAsyncAction.redactErrorReason("Err Be\u200Barer intraTok55 to\uFEFFken=intraSec66")
        assertFalse(zwIntraWord.contains("intraTok55"))
        assertFalse(zwIntraWord.contains("intraSec66"))
        val zwAdversarialMixed = CaliberAsyncAction.redactErrorReason("Be\u200Barer mixTok1 Basic\u200BmixTok2")
        assertFalse(zwAdversarialMixed.contains("mixTok1"))
        assertFalse(zwAdversarialMixed.contains("mixTok2"))
        assertEquals("Sync failed — tap Retry", CaliberAsyncAction.redactErrorReason("\u200B\u200C\u200D\uFEFF"))

        // R1 hardening: split-token ZW, extended Cf/bidi chars, escaped quotes, outer-quoted unclosed headers, space/semicolon/* Digest
        val zwSplitToken = CaliberAsyncAction.redactErrorReason("Err Bearer\u200Bpart1\u200Bpart2")
        assertFalse(zwSplitToken.contains("part1"))
        assertFalse(zwSplitToken.contains("part2"))
        val extendedFormatChars = CaliberAsyncAction.redactErrorReason(
            "Err Be\u2060arer wjTok1 to\u00ADken=shySec2 Be\u200Earer lrmTok3",
        )
        assertFalse(extendedFormatChars.contains("wjTok1"))
        assertFalse(extendedFormatChars.contains("shySec2"))
        assertFalse(extendedFormatChars.contains("lrmTok3"))
        val escapedQuotes = CaliberAsyncAction.redactErrorReason(
            "Bearer \"tok\\\"escSec1\" {\"token\": \"abc\\\"escSec2\"} Cookie: \"sid=abc\\\"escSec3\"",
        )
        assertFalse(escapedQuotes.contains("escSec1"))
        assertFalse(escapedQuotes.contains("escSec2"))
        assertFalse(escapedQuotes.contains("escSec3"))
        val outerUnclosedAuth = CaliberAsyncAction.redactErrorReason("{\"Authorization\": \"Bearer tok1 leakedPart2")
        assertFalse(outerUnclosedAuth.contains("tok1"))
        assertFalse(outerUnclosedAuth.contains("leakedPart2"))
        val jsonEscapedDigest = CaliberAsyncAction.redactErrorReason(
            "{\"err\": \"Digest username=\\\"aliceEsc\\\", response=\\\"cafebabeEsc\\\"\"}",
        )
        assertFalse(jsonEscapedDigest.contains("aliceEsc"))
        assertFalse(jsonEscapedDigest.contains("cafebabeEsc"))
        val digestSpace = CaliberAsyncAction.redactErrorReason("401 Digest username=\"uSpace\" response=\"rSpace\"")
        assertFalse(digestSpace.contains("uSpace"))
        assertFalse(digestSpace.contains("rSpace"))
        val digestSemi = CaliberAsyncAction.redactErrorReason("401 Digest username=\"uSemi\"; response=\"rSemi\"")
        assertFalse(digestSemi.contains("uSemi"))
        assertFalse(digestSemi.contains("rSemi"))
        val digestStar = CaliberAsyncAction.redactErrorReason("401 Digest username*=UTF-8''uStar, response=\"rStar\"")
        assertFalse(digestStar.contains("uStar"))
        assertFalse(digestStar.contains("rStar"))
        val digestHeaderSemi = CaliberAsyncAction.redactErrorReason("Authorization: Digest username=\"uHdrSemi\"; response=\"rHdrSemi\"")
        assertFalse(digestHeaderSemi.contains("uHdrSemi"))
        assertFalse(digestHeaderSemi.contains("rHdrSemi"))
        val trailingBackslash = CaliberAsyncAction.redactErrorReason("Bearer \"tokBackslash\\")
        assertFalse(trailingBackslash.contains("tokBackslash"))
        val jsonEscapedBearer = CaliberAsyncAction.redactErrorReason("{\"err\": \"Bearer \\\"escTok1 escTok2\\\"\"}")
        assertFalse(jsonEscapedBearer.contains("escTok1"))
        assertFalse(jsonEscapedBearer.contains("escTok2"))
        val jsonTripleEscDigest = CaliberAsyncAction.redactErrorReason(
            "{\"err\": \"Digest username=\\\"alice\\\\\\\"bob\\\", response=\\\"rTriple\\\"\"}",
        )
        assertFalse(jsonTripleEscDigest.contains("alice"))
        assertFalse(jsonTripleEscDigest.contains("bob"))
        assertFalse(jsonTripleEscDigest.contains("rTriple"))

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
        val caliberVrKit = File(repoRoot, "ios-player/ChaosVR/UI/Caliber/CaliberVrKit.swift").readText()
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
        assertTrue(caliberVrKit.contains("CaliberPressScaleButtonStyle"))
        assertTrue(iosApp.contains(".refreshable"))
        assertTrue(iosApp.contains("CaliberRefreshButton"))
        assertTrue(iosApp.contains("TimelineView(.periodic"))
    }

    @Test
    fun caliber131MotionPivotEnterScaleSizerClsZeroAndOpticalAlignmentContractsHold() {
        // 1. Touch-down press scale (0.97f) / release (1.0f) and 0ms reduced motion
        assertEquals(0.97f, CaliberAsyncAction.PRESS_SCALE, 0.0001f)
        val downNormal = CaliberAsyncAction.resolveTouchPressTransition(isDown = true, reduceMotion = false)
        val upNormal = CaliberAsyncAction.resolveTouchPressTransition(isDown = false, reduceMotion = false)
        val downReduced = CaliberAsyncAction.resolveTouchPressTransition(isDown = true, reduceMotion = true)
        val upReduced = CaliberAsyncAction.resolveTouchPressTransition(isDown = false, reduceMotion = true)
        assertEquals(0.97f, downNormal.targetScale, 0.0001f)
        assertEquals(70L, downNormal.durationMs)
        assertEquals(1.0f, upNormal.targetScale, 0.0001f)
        assertEquals(90L, upNormal.durationMs)
        assertEquals(1.0f, downReduced.targetScale, 0.0001f)
        assertEquals(0L, downReduced.durationMs)
        assertEquals(1.0f, upReduced.targetScale, 0.0001f)
        assertEquals(0L, upReduced.durationMs)

        // 2. MIN_ENTER_SCALE == 0.92f (never 0.88f) and 1.0f under reduced motion
        assertEquals(0.92f, CaliberAsyncAction.MIN_ENTER_SCALE, 0.0001f)
        assertEquals(0.92f, CaliberAsyncAction.enterStartScaleFor(reduceMotion = false), 0.0001f)
        assertEquals(1.0f, CaliberAsyncAction.enterStartScaleFor(reduceMotion = true), 0.0001f)

        // 3. Pre-reserved sizer width yields 0px growth across IDLE -> LOADING -> SUCCESS -> ERROR -> IDLE
        // at both fontScale 1.0 and 1.5 (including when scaled label exceeds legacy static 104dp).
        val labelsDefault = CaliberAsyncAction.sizerLabelsFor(CaliberAsyncAction.DEFAULT_IDLE_LABEL)
        assertEquals(listOf("REFRESH", "SYNCING", "✓ Updated", "RETRY"), labelsDefault)
        val labelsCustom = CaliberAsyncAction.sizerLabelsFor("RESCAN")
        assertEquals(listOf("RESCAN", "SYNCING", "✓ Updated", "RETRY"), labelsCustom)
        val labelsDeduped = CaliberAsyncAction.sizerLabelsFor("RETRY")
        assertEquals(listOf("RETRY", "SYNCING", "✓ Updated"), labelsDeduped)

        val density = 2f
        val padPx = (CaliberAsyncAction.HORIZONTAL_PADDING_DP * density).toInt()
        val spinnerPx = (CaliberAsyncAction.SPINNER_SIZE_DP * density).toInt()
        for (fontScale in listOf(1.0f, 1.5f)) {
            val basePhaseWidths = mapOf(
                CaliberAsyncActionPhase.IDLE to (64f * fontScale * density).toInt(),
                CaliberAsyncActionPhase.LOADING to spinnerPx,
                CaliberAsyncActionPhase.SUCCESS to (86f * fontScale * density).toInt(),
                CaliberAsyncActionPhase.ERROR to (48f * fontScale * density).toInt(),
            )
            val reserved = CaliberAsyncAction.reserveSizerWidthPx(basePhaseWidths.values, padPx)
            val sequence = listOf(
                CaliberAsyncActionPhase.IDLE,
                CaliberAsyncActionPhase.LOADING,
                CaliberAsyncActionPhase.SUCCESS,
                CaliberAsyncActionPhase.ERROR,
                CaliberAsyncActionPhase.IDLE,
            )
            var previousWidth = reserved
            for (phase in sequence) {
                val contentW = basePhaseWidths.getValue(phase)
                val renderedWidth = maxOf(reserved, contentW + padPx * 2)
                assertEquals(
                    "CLS > 0 detected for phase=$phase at fontScale=$fontScale",
                    0,
                    renderedWidth - previousWidth,
                )
                previousWidth = renderedWidth
            }
            if (fontScale == 1.5f) {
                assertTrue(
                    "Expected fontScale=1.5 sizer ($reserved px) to exceed static 104dp (${(104f * density).toInt()} px)",
                    reserved > (104f * density).toInt(),
                )
            }
        }

        // 4. Optical alignment contract: <= 1dp horizontal/vertical center delta
        val centeredLabel = CaliberAsyncAction.computeOpticalCenterDeltaDp(
            containerWidthDp = 110f,
            containerHeightDp = 48f,
            childLeftDp = 12f,
            childTopDp = 16f,
            childWidthDp = 86f,
            childHeightDp = 16f,
        )
        assertTrue(centeredLabel.isWithinTolerance())
        assertEquals(0f, centeredLabel.deltaXDp, 0.0001f)
        assertEquals(0f, centeredLabel.deltaYDp, 0.0001f)

        val centeredSpinner = CaliberAsyncAction.computeOpticalCenterDeltaDp(
            containerWidthDp = 110f,
            containerHeightDp = 48f,
            childLeftDp = 46f,
            childTopDp = 15f,
            childWidthDp = 18f,
            childHeightDp = 18f,
        )
        assertTrue(centeredSpinner.isWithinTolerance())

        val drifted = CaliberAsyncAction.computeOpticalCenterDeltaDp(
            containerWidthDp = 110f,
            containerHeightDp = 48f,
            childLeftDp = 14f,
            childTopDp = 16f,
            childWidthDp = 86f,
            childHeightDp = 16f,
        )
        assertFalse(drifted.isWithinTolerance())

        // Direct delta tolerance checks reject NaN, negative tolerance, and signed outliers
        assertTrue(CaliberOpticalAlignmentDelta(-0.75f, -1.0f).isWithinTolerance())
        assertFalse(CaliberOpticalAlignmentDelta(-1.1f, 0f).isWithinTolerance())
        assertFalse(CaliberOpticalAlignmentDelta(0f, -1.1f).isWithinTolerance())
        assertFalse(CaliberOpticalAlignmentDelta(Float.NaN, 0f).isWithinTolerance())
        assertFalse(CaliberOpticalAlignmentDelta(0f, 0f).isWithinTolerance(toleranceDp = -0.1f))

        // 5. Contrast & palette guards
        assertTrue(CaliberVrTokens.isValidPrimaryCtaContrast("#3C8527", "#FFFFFF"))
        assertFalse(CaliberVrTokens.isValidPrimaryCtaContrast("#3C8527", "#4ADE32"))
        assertEquals("#4ADE32", CaliberAsyncAction.SUCCESS_ACCENT_HEX)
        assertEquals("#1E293B", CaliberAsyncAction.QUIET_ACTIVE_FILL_HEX)
        assertEquals("#162033", CaliberAsyncAction.QUIET_FILL_HEX)
        assertEquals("#64748B", CaliberAsyncAction.QUIET_BORDER_HEX)

        // 6. Android & iOS view wiring assertions for #131
        val repoRoot = listOf(File("."), File(".."))
            .map { it.canonicalFile }
            .first { File(it, "app/src/main/java/org/automatest/chaosvr/MainActivity.kt").isFile }
        val ptrView = File(repoRoot, "app/src/main/java/org/automatest/chaosvr/ui/CaliberPullToRefreshView.kt").readText()
        val actionBtnSrc = ptrView.substringAfter("class CaliberAsyncActionButtonView")
        assertTrue(actionBtnSrc.contains("stateListAnimator = null"))
        assertTrue(actionBtnSrc.contains("pivotX = w / 2f"))
        assertTrue(actionBtnSrc.contains("pivotY = h / 2f"))
        assertTrue(actionBtnSrc.contains("setOnTouchListener"))
        assertTrue(actionBtnSrc.contains("MotionEvent.ACTION_DOWN"))
        assertTrue(actionBtnSrc.contains("MotionEvent.ACTION_UP"))
        assertTrue(actionBtnSrc.contains("MotionEvent.ACTION_CANCEL"))
        assertTrue(actionBtnSrc.contains("view.performClick()"))
        assertTrue(actionBtnSrc.contains("override fun performClick()"))
        assertTrue(actionBtnSrc.contains("CaliberAsyncAction.enterStartScaleFor"))
        assertTrue(actionBtnSrc.contains("CaliberAsyncAction.sizerLabelsFor"))
        assertTrue(actionBtnSrc.contains("TextUtils.TruncateAt.END"))
        assertTrue(actionBtnSrc.contains("includeFontPadding = false"))
        assertTrue(actionBtnSrc.contains("visibility = INVISIBLE"))
        assertTrue(actionBtnSrc.contains("showView.resetPivot()"))
        assertTrue(actionBtnSrc.contains("addOnLayoutChangeListener"))
        val swapViewsSrc = actionBtnSrc.substringAfter("private fun swapViews(").substringBefore("private fun playConfirmPulse(")
        assertFalse("swapViews must not freeze pre-layout explicit pivot", swapViewsSrc.contains("ensureCenterPivot"))
        val renderIdleSrc = actionBtnSrc.substringAfter("CaliberAsyncActionPhase.IDLE -> {").substringBefore("CaliberAsyncActionPhase.LOADING -> {")
        assertTrue(renderIdleSrc.contains("animate().cancel()"))
        assertTrue(renderIdleSrc.contains("scaleX = 1f"))
        assertTrue(renderIdleSrc.contains("scaleY = 1f"))
        val renderLoadingSrc = actionBtnSrc.substringAfter("CaliberAsyncActionPhase.LOADING -> {").substringBefore("CaliberAsyncActionPhase.SUCCESS -> {")
        assertTrue(renderLoadingSrc.contains("animate().cancel()"))
        assertTrue(renderLoadingSrc.contains("touchDownActive = false"))
        assertTrue(renderLoadingSrc.contains("isPressed = false"))
        assertTrue(renderLoadingSrc.contains("scaleX = 1f"))
        assertTrue(renderLoadingSrc.contains("scaleY = 1f"))
        val renderErrorSrc = actionBtnSrc.substringAfter("CaliberAsyncActionPhase.ERROR -> {").substringBefore("private fun emitHaptic(")
        assertTrue(renderErrorSrc.contains("animate().cancel()"))
        assertTrue(renderErrorSrc.contains("scaleX = 1f"))
        assertTrue(renderErrorSrc.contains("scaleY = 1f"))
        assertFalse("swapViews must never use legacy 0.88f enter scale", actionBtnSrc.contains("0.88f"))
        assertFalse("static 104dp minimumWidth must be replaced by dynamic sizers", actionBtnSrc.contains("FIXED_MIN_WIDTH_DP"))
        val clickListenerBlock = actionBtnSrc.substringAfter("setOnClickListener {").substringBefore("}")
        assertFalse("onClickListener must not trigger post-release applyPressScale", clickListenerBlock.contains("applyPressScale"))

        val swiftSrc = File(repoRoot, "ios-player/ChaosVR/UI/Caliber/CaliberVrKit.swift").readText()
        val pressStyleSrc = swiftSrc.substringAfter("public struct CaliberPressScaleButtonStyle: ButtonStyle").substringBefore("public struct CaliberActionButton: View")
        assertTrue(pressStyleSrc.contains("configuration.isPressed"))
        assertTrue(pressStyleSrc.contains("anchor: .center"))
        assertTrue(pressStyleSrc.contains("@Environment(\\.accessibilityReduceMotion) private var envReduceMotion"))
        assertTrue(pressStyleSrc.contains("reduceMotion || envReduceMotion"))
        assertTrue(swiftSrc.contains("public static let minEnterScale: CGFloat = 0.92"))
        assertTrue(swiftSrc.contains("public static func sizerLabels(idleLabel: String) -> [String]"))
        val refreshBtnSrc = swiftSrc.substringAfter("public struct CaliberRefreshButton: View")
        assertTrue(refreshBtnSrc.contains("CaliberPressScaleButtonStyle("))
        assertTrue(refreshBtnSrc.contains("CaliberAsyncActionTokens.sizerLabels"))
        assertTrue(refreshBtnSrc.contains(".controlSize(.small)"))
        assertTrue(refreshBtnSrc.contains("width: CaliberAsyncActionTokens.spinnerSizePt"))
        assertTrue(refreshBtnSrc.contains("height: CaliberAsyncActionTokens.spinnerSizePt"))
        assertTrue(refreshBtnSrc.contains(".hidden()"))
        assertTrue(refreshBtnSrc.contains(".accessibilityHidden(true)"))
        assertTrue(refreshBtnSrc.contains(".lineLimit(1)"))
        assertTrue(refreshBtnSrc.contains(".truncationMode(.tail)"))
        assertFalse(refreshBtnSrc.contains("minWidth: CaliberAsyncActionTokens.fixedMinWidthPt"))
        assertFalse(refreshBtnSrc.contains("pressTask"))
        assertFalse(swiftSrc.contains("#" + "005596"))
        val actionBtnSwift = swiftSrc.substringAfter("public struct CaliberActionButton: View").substringBefore("public struct CaliberCloseButton: View")
        assertTrue(actionBtnSwift.contains("CaliberPressScaleButtonStyle("))
        assertFalse(actionBtnSwift.contains("pulseTask"))
        val closeBtnSwift = swiftSrc.substringAfter("public struct CaliberCloseButton: View").substringBefore("public struct CaliberCalmPill: View")
        assertTrue(closeBtnSwift.contains("CaliberPressScaleButtonStyle("))
        assertFalse(closeBtnSwift.contains("pulseTask"))
    }
}
