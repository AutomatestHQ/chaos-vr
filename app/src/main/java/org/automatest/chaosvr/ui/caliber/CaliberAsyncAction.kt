// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.ui.caliber

import java.util.concurrent.Executor
import kotlin.math.abs
import kotlin.math.max

/**
 * Haptic feedback cues mapped by CaliberAsyncAction to Android HapticFeedbackConstants
 * (VIRTUAL_KEY / CONFIRM / REJECT) without requiring Android framework classes in JVM unit tests.
 */
enum class CaliberHapticCue {
    NONE,
    VIRTUAL_KEY,
    CONFIRM,
    REJECT,
}

/**
 * 4-phase interactive async lifecycle for Refresh / Sync / Retry controls (#124):
 *   IDLE -> LOADING (in-flight deduped) -> SUCCESS ("✓ Updated" 1.2s) | ERROR (redacted + 1-tap Retry) -> IDLE.
 */
enum class CaliberAsyncActionPhase {
    IDLE,
    LOADING,
    SUCCESS,
    ERROR,
}

data class CaliberAsyncActionSnapshot(
    val phase: CaliberAsyncActionPhase,
    val inFlight: Boolean,
    val label: String,
    val errorMessage: String? = null,
    val lastUpdatedEpochMs: Long? = null,
    val hapticCue: CaliberHapticCue = CaliberHapticCue.NONE,
    val pressScale: Float = CaliberAsyncAction.PRESS_SCALE,
    val opticalSwapMs: Int = CaliberAsyncAction.OPTICAL_ICON_SWAP_MS,
    val confirmPulseMs: Int = CaliberAsyncAction.CONFIRM_PULSE_MS,
    val settledHoldMs: Long = CaliberAsyncAction.SETTLED_SUCCESS_RESET_MS,
    val minWidthDp: Float = CaliberAsyncAction.FIXED_MIN_WIDTH_DP,
    val minHeightDp: Float = CaliberAsyncAction.QUIET_K03_MIN_HEIGHT_DP,
    val eventSeq: Long = 0L,
) {
    val preserveZeroCls: Boolean
        get() = minWidthDp >= CaliberAsyncAction.FIXED_MIN_WIDTH_DP &&
            minHeightDp >= CaliberAsyncAction.QUIET_K03_MIN_HEIGHT_DP
}

data class CaliberPressTransition(
    val targetScale: Float,
    val durationMs: Long,
)

data class CaliberOpticalAlignmentDelta(
    val deltaXDp: Float,
    val deltaYDp: Float,
) {
    fun isWithinTolerance(toleranceDp: Float = CaliberAsyncAction.OPTICAL_ALIGNMENT_TOLERANCE_DP): Boolean =
        deltaXDp.isFinite() && deltaYDp.isFinite() &&
            toleranceDp.isFinite() && toleranceDp >= 0f &&
            abs(deltaXDp) <= toleranceDp && abs(deltaYDp) <= toleranceDp
}

/**
 * Pure-JVM Caliber v2.1 interactive async action tokens, relative freshness formatters,
 * and fail-closed secret/URL/path redaction for error banners.
 */
object CaliberAsyncAction {
    const val PRESS_SCALE: Float = 0.97f
    const val MIN_ENTER_SCALE: Float = 0.92f
    const val PRESS_SCALE_DOWN_MS: Long = 70L
    const val PRESS_SCALE_UP_MS: Long = 90L
    const val OPTICAL_ICON_SWAP_MS: Int = CaliberVrMotion.OpticalIconSwap.DURATION_MS // 180ms
    const val CONFIRM_PULSE_MS: Int = CaliberVrMotion.ConfirmPulse.DURATION_MS // 220ms
    const val SETTLED_SUCCESS_RESET_MS: Long = 1_200L
    const val QUIET_K03_MIN_HEIGHT_DP: Float = CaliberVrMotion.FittsHitTargetGuard.ANDROID_MIN_DP // 48dp
    const val FIXED_MIN_WIDTH_DP: Float = 104f
    const val OPTICAL_ALIGNMENT_TOLERANCE_DP: Float = 1.0f
    const val SPINNER_SIZE_DP: Float = 18f
    const val HORIZONTAL_PADDING_DP: Float = 12f
    const val VERTICAL_PADDING_DP: Float = 8f

    const val DEFAULT_IDLE_LABEL: String = "REFRESH"
    const val LOADING_LABEL: String = "SYNCING"
    const val SUCCESS_LABEL: String = "✓ Updated"
    const val RETRY_LABEL: String = "RETRY"

    // Quiet K03 secondary neutral styling + Voxel Emerald accent on Obsidian-First dark canvas.
    const val QUIET_FILL_HEX: String = CaliberVrTokens.DARK_SURFACE_L1 // #162033
    const val QUIET_ACTIVE_FILL_HEX: String = CaliberVrTokens.DARK_SURFACE_L2 // #1E293B
    const val QUIET_BORDER_HEX: String = CaliberVrTokens.DARK_BORDER_INTERACTIVE // #64748B
    const val QUIET_TEXT_HEX: String = CaliberVrTokens.DARK_TEXT_PRIMARY // #FFFFFF
    const val SUCCESS_ACCENT_HEX: String = CaliberVrTokens.VOXEL_EMERALD_DARK // #4ADE32
    const val ERROR_FILL_HEX: String = CaliberVrTokens.GARNET_ERROR // #C4162A
    const val ERROR_BORDER_HEX: String = CaliberVrTokens.DARK_TEXT_PRIMARY // #FFFFFF (WCAG SC 1.4.11)

    private const val ESC_DQ_VAL = """\\"(?:[^"\\]|\\(?:\\\\"|\\|[^"\\]))*(?:\\"|"|\\?$)"""
    private const val ESC_SQ_VAL = """\\'(?:[^'\\]|\\(?:\\\\'|\\|[^'\\]))*(?:\\'|'|\\?$)"""
    private const val DQ_VAL = """"(?:\\.|[^"\\])*(?:"|\\?$)"""
    private const val SQ_VAL = """'(?:\\.|[^'\\])*(?:'|\\?$)"""
    private const val SECRET_VAL = """(?:$ESC_DQ_VAL|$ESC_SQ_VAL|$DQ_VAL|$SQ_VAL|[^\s"',;&}]+)"""
    private const val DIGEST_VAL = """(?:$ESC_DQ_VAL|$ESC_SQ_VAL|$DQ_VAL|$SQ_VAL|[^\s",;&}\]]+)"""

    private val URI_SCHEME_RE = Regex("""[a-zA-Z][a-zA-Z0-9+.\-]*://\S+""")
    private val AUTH_HEADER_QUOTED_SCHEME_RE = Regex(
        """(?i)["']?\b(?:authorization|proxy-authorization)["']?\s*[:=]\s*(?:\\"\s*(?:Bearer|Basic|Digest|Token)\b(?:[^"\\]|\\(?:\\\\"|\\|[^"\\]))*(?:\\"|"|\\?$)|\\'\s*(?:Bearer|Basic|Digest|Token)\b(?:[^'\\]|\\(?:\\\\'|\\|[^'\\]))*(?:\\'|'|\\?$)|"\s*(?:Bearer|Basic|Digest|Token)\b(?:\\.|[^"\\])*(?:"|\\?$)|'\s*(?:Bearer|Basic|Digest|Token)\b(?:\\.|[^'\\])*(?:'|\\?$))""",
    )
    private val DIGEST_HEADER_RE = Regex(
        """(?i)["']?\b(?:authorization|proxy-authorization)["']?\s*[:=]\s*["']?Digest\b[^\r\n}\]]*(?:["'])?""",
    )
    private val AUTH_HEADER_SCHEME_RE = Regex(
        """(?i)["']?\b(?:authorization|proxy-authorization)["']?\s*[:=]\s*(?:Bearer|Basic|Digest|Token)(?:\s+|[:=]\s*|(?=\\?["'](?!\s*[:=])))$SECRET_VAL""",
    )
    private val COOKIE_HEADER_RE = Regex(
        """(?i)["']?\b(?:set-)?cookie["']?\s*[:=]\s*(?:$ESC_DQ_VAL|$ESC_SQ_VAL|$DQ_VAL|$SQ_VAL|[^\r\n}\]]+)""",
    )
    private val STANDALONE_DIGEST_RE = Regex(
        """(?i)\bDigest(?:\s+|[:=]\s*)[A-Za-z0-9_*-]+\s*=\s*$DIGEST_VAL(?:(?:\s*[,;]\s*|\s+)[A-Za-z0-9_*-]+\s*=\s*$DIGEST_VAL)*""",
    )
    private val AUTH_SCHEME_RE = Regex(
        """(?i)\b(Bearer|Basic|Digest|Token)(?:\s+|[:=]\s*|(?=\\?["'](?!\s*[:=])))$SECRET_VAL""",
    )
    private val SECRET_KV_RE = Regex(
        """(?i)["']?(token|pin|spki|secret|password|passwd|key|auth|authorization|cookie|bearer|basic|digest)["']?\s*(?:[:=]|%3D)\s*$SECRET_VAL""",
    )
    private val HEX_SECRET_RE = Regex("""\b[0-9a-fA-F]{32,}\b""")
    private val IPV4_RE = Regex("""\b(?:\d{1,3}\.){3}\d{1,3}(?::\d+)?\b""")
    private val IPV6_RE = Regex("""\[?(?:[0-9a-fA-F]{0,4}:){2,7}[0-9a-fA-F]{0,4}\]?(?::\d+)?""")
    private val UNIX_PATH_RE = Regex("""(?:/[^\s/:,;'"\\]+){2,}""")
    private val WIN_PATH_RE = Regex("""[A-Za-z]:\\[^\s,;'"\\]+(?:\\[^\s,;'"\\]+)*""")
    private val ZERO_WIDTH_RE = Regex("""[\u00AD\u034F\u061C\u180E\u200B-\u200F\u202A-\u202E\u2060-\u206F\uFEFF]+""")
    private val MULTI_SPACE_RE = Regex(""" {2,}""")
    private val CONTROL_AND_BIDI_RE = Regex(
        """[\r\n\t\u0000-\u001F\u007F\u0085\u00A0\u00AD\u034F\u061C\u1680\u180E\u2000-\u200F\u2028\u2029\u202A-\u202E\u202F\u205F\u2060-\u206F\u3000\uFEFF]+""",
    )

    fun pressScaleFor(reduceMotion: Boolean): Float =
        if (reduceMotion) 1.0f else PRESS_SCALE

    fun enterStartScaleFor(reduceMotion: Boolean): Float =
        if (reduceMotion) 1.0f else MIN_ENTER_SCALE

    fun resolveTouchPressTransition(isDown: Boolean, reduceMotion: Boolean): CaliberPressTransition =
        if (isDown) {
            CaliberPressTransition(
                targetScale = pressScaleFor(reduceMotion),
                durationMs = if (reduceMotion) 0L else PRESS_SCALE_DOWN_MS,
            )
        } else {
            CaliberPressTransition(
                targetScale = 1.0f,
                durationMs = if (reduceMotion) 0L else PRESS_SCALE_UP_MS,
            )
        }

    fun sizerLabelsFor(idleLabel: String): List<String> =
        listOf(idleLabel, LOADING_LABEL, SUCCESS_LABEL, RETRY_LABEL).distinct()

    fun reserveSizerWidthPx(phaseWidthsPx: Iterable<Int>, horizontalPaddingPx: Int): Int {
        val pad = max(0, horizontalPaddingPx)
        val maxContent = phaseWidthsPx.maxOfOrNull { max(0, it) } ?: 0
        return maxContent + (pad * 2)
    }

    fun computeOpticalCenterDeltaDp(
        containerWidthDp: Float,
        containerHeightDp: Float,
        childLeftDp: Float,
        childTopDp: Float,
        childWidthDp: Float,
        childHeightDp: Float,
    ): CaliberOpticalAlignmentDelta {
        val containerCenterX = containerWidthDp / 2f
        val containerCenterY = containerHeightDp / 2f
        val childCenterX = childLeftDp + childWidthDp / 2f
        val childCenterY = childTopDp + childHeightDp / 2f
        return CaliberOpticalAlignmentDelta(
            deltaXDp = abs(containerCenterX - childCenterX),
            deltaYDp = abs(containerCenterY - childCenterY),
        )
    }

    fun opticalSwapDurationMs(reduceMotion: Boolean): Int =
        if (reduceMotion) CaliberVrMotion.REDUCED_MOTION_MS else OPTICAL_ICON_SWAP_MS

    fun confirmPulseDurationMs(reduceMotion: Boolean): Int =
        if (reduceMotion) CaliberVrMotion.REDUCED_MOTION_MS else CONFIRM_PULSE_MS

    /**
     * Formats relative age for tabular-nums display (e.g. "Just now", "12s ago", "31m ago", "2h ago").
     */
    fun formatRelativeAge(lastSeenEpochMs: Long?, nowEpochMs: Long): String {
        if (lastSeenEpochMs == null || lastSeenEpochMs <= 0L) return "Never synced"
        val deltaMs = (nowEpochMs - lastSeenEpochMs).coerceAtLeast(0L)
        val seconds = deltaMs / 1_000L
        return when {
            seconds < 5L -> "Just now"
            seconds < 60L -> "${seconds}s ago"
            seconds < 3_600L -> "${seconds / 60L}m ago"
            seconds < 86_400L -> "${seconds / 3_600L}h ago"
            else -> "${seconds / 86_400L}d ago"
        }
    }

    /**
     * Formats companion staleness/freshness suffix for tabular-nums status pills.
     */
    fun formatCompanionFreshness(
        isPaired: Boolean,
        isOnline: Boolean,
        lastSeenEpochMs: Long?,
        nowEpochMs: Long,
    ): String {
        if (!isPaired) return "Not paired"
        val age = formatRelativeAge(lastSeenEpochMs, nowEpochMs)
        return when {
            isOnline && lastSeenEpochMs != null -> "Synced · $age"
            !isOnline && lastSeenEpochMs != null -> "Offline · $age"
            !isOnline -> "Offline · Not synced"
            else -> "Connected"
        }
    }

    private fun applyRedactionRules(input: String): String {
        var safe = URI_SCHEME_RE.replace(input, "[redacted]")
        safe = AUTH_HEADER_QUOTED_SCHEME_RE.replace(safe, "[redacted]")
        safe = DIGEST_HEADER_RE.replace(safe, "[redacted]")
        safe = AUTH_HEADER_SCHEME_RE.replace(safe, "[redacted]")
        safe = COOKIE_HEADER_RE.replace(safe, "[redacted]")
        safe = STANDALONE_DIGEST_RE.replace(safe, "Digest [redacted]")
        safe = AUTH_SCHEME_RE.replace(safe) { match -> "${match.groupValues[1]} [redacted]" }
        safe = SECRET_KV_RE.replace(safe, "[redacted]")
        safe = HEX_SECRET_RE.replace(safe, "[redacted]")
        safe = IPV4_RE.replace(safe, "[host]")
        safe = IPV6_RE.replace(safe, "[host]")
        safe = UNIX_PATH_RE.replace(safe, "[path]")
        safe = WIN_PATH_RE.replace(safe, "[path]")
        return safe.trim()
    }

    /**
     * Redacts sensitive tokens, URLs, IP addresses, and filesystem paths from async error strings
     * before displaying them in CaliberToastBanner / hint banners with 1-tap Retry.
     */
    fun redactErrorReason(raw: String?): String {
        if (raw.isNullOrBlank()) return "Sync failed — tap Retry"
        val cleaned = CONTROL_AND_BIDI_RE.replace(raw, " ").trim()
        val hasZeroWidth = ZERO_WIDTH_RE.containsMatchIn(raw)
        val stripped = if (hasZeroWidth) {
            CONTROL_AND_BIDI_RE.replace(ZERO_WIDTH_RE.replace(raw, ""), " ").trim()
        } else {
            cleaned
        }
        if (cleaned.isEmpty() && stripped.isEmpty()) return "Sync failed — tap Retry"
        val low = cleaned.lowercase()
        val lowStripped = stripped.lowercase()
        return when {
            "sockettimeout" in low || "timed out" in low || "timeout" in low ||
                "sockettimeout" in lowStripped || "timed out" in lowStripped || "timeout" in lowStripped ->
                "Companion timed out — tap Retry"
            "sslhandshake" in low || "ssl" in low || "certificate" in low || "spki" in low || "pin mismatch" in low ||
                "sslhandshake" in lowStripped || "ssl" in lowStripped || "certificate" in lowStripped || "spki" in lowStripped || "pin mismatch" in lowStripped ->
                "Companion security pin mismatch — tap Retry"
            "unknownhost" in low || "connectexception" in low || "unreachable" in low ||
                "unknownhost" in lowStripped || "connectexception" in lowStripped || "unreachable" in lowStripped ->
                "Companion unreachable — check PC & tap Retry"
            "rejectedexecution" in low || "rejectedexecution" in lowStripped ->
                "Sync busy — tap Retry"
            "ioexception" in low || "securityexception" in low ||
                "ioexception" in lowStripped || "securityexception" in lowStripped ->
                "Library scan error — tap Retry"
            else -> {
                val redactedSpace = applyRedactionRules(cleaned)
                val safe = if (!hasZeroWidth) {
                    redactedSpace
                } else {
                    val redactedStrip = applyRedactionRules(stripped)
                    val spaceChanged = redactedSpace != cleaned
                    val stripChanged = redactedStrip != stripped
                    val spaceNorm = MULTI_SPACE_RE.replace(redactedSpace, " ")
                    val stripNorm = MULTI_SPACE_RE.replace(redactedStrip, " ")
                    when {
                        !spaceChanged && !stripChanged -> redactedSpace
                        spaceChanged && stripChanged && spaceNorm == stripNorm -> redactedSpace
                        else -> ""
                    }
                }.take(72)
                if (safe.isEmpty() || safe == "[redacted]") {
                    "Sync failed — tap Retry"
                } else if ("retry" in safe.lowercase()) {
                    safe
                } else {
                    "$safe — tap Retry"
                }
            }
        }
    }
}

/**
 * Pure-JVM pull-to-refresh physics & Caliber v2.1 Voxel Emerald color contract.
 */
object CaliberPullToRefreshPolicy {
    const val TRIGGER_THRESHOLD_DP: Float = 72f
    const val MAX_PULL_DP: Float = 112f

    const val CANVAS_BG_HEX: String = CaliberVrTokens.DARK_BG_L0 // #0F172A
    const val WELL_BG_HEX: String = CaliberVrTokens.DARK_SURFACE_L1 // #162033
    const val SPINNER_ACCENT_HEX: String = CaliberVrTokens.VOXEL_EMERALD_DARK // #4ADE32
    const val PRIMARY_FILL_HEX: String = CaliberVrTokens.VOXEL_EMERALD_LIGHT // #3C8527
    const val PRIMARY_ON_TEXT_HEX: String = CaliberVrTokens.PRIMARY_CTA_TEXT_HEX // #FFFFFF
    const val BORDER_HEX: String = CaliberVrTokens.DARK_BORDER_INTERACTIVE // #64748B

    fun dampedPullDp(rawDeltaDp: Float): Float {
        if (!rawDeltaDp.isFinite() || rawDeltaDp <= 0f) return 0f
        return CaliberVrMotion.RubberBandBoundary.dampedDisplacement(rawDeltaDp, MAX_PULL_DP)
            .coerceIn(0f, MAX_PULL_DP)
    }

    fun progressFraction(dampedPullDp: Float): Float {
        if (!dampedPullDp.isFinite() || dampedPullDp <= 0f) return 0f
        return (dampedPullDp / TRIGGER_THRESHOLD_DP).coerceIn(0f, 1f)
    }

    fun shouldTrigger(dampedPullDp: Float, alreadyRefreshing: Boolean): Boolean =
        !alreadyRefreshing && dampedPullDp.isFinite() && dampedPullDp >= TRIGGER_THRESHOLD_DP
}

/**
 * Thread-safe, lifecycle-safe 4-phase CaliberAsyncAction controller:
 * - Enforces in-flight dedupe lock (repeat taps while LOADING are no-ops).
 * - Respects reduced motion (0ms swap/pulse, 1.0f press scale).
 * - Schedules lifecycle-safe 1.2s reset after SUCCESS guarded by a monotonic generation token.
 * - dispose() cancels pending timers and ignores late completions so destroyed Views never leak.
 */
class CaliberAsyncActionController(
    private val idleLabel: String = CaliberAsyncAction.DEFAULT_IDLE_LABEL,
    private val reduceMotionProvider: () -> Boolean = { false },
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val scheduleReset: (delayMs: Long, task: Runnable) -> Unit = { _, _ -> },
    private val cancelPendingResets: () -> Unit = {},
    private val uiExecutor: Executor = Executor { it.run() },
    private val onStateChanged: (CaliberAsyncActionSnapshot) -> Unit = {},
) {
    private val lock = Any()
    private var phase: CaliberAsyncActionPhase = CaliberAsyncActionPhase.IDLE
    private var errorMessage: String? = null
    private var lastUpdatedEpochMs: Long? = null
    private var generation: Long = 0L
    private var disposed: Boolean = false
    private var lastDeliveredSeq: Long = 0L

    @Volatile
    var currentSnapshot: CaliberAsyncActionSnapshot = buildSnapshotLocked(CaliberHapticCue.NONE)
        private set

    fun isInFlight(): Boolean = synchronized(lock) { phase == CaliberAsyncActionPhase.LOADING }

    fun isDisposed(): Boolean = synchronized(lock) { disposed }

    private fun dispatchState(snap: CaliberAsyncActionSnapshot) {
        uiExecutor.execute {
            val shouldDeliver = synchronized(lock) {
                if (disposed || snap.eventSeq <= lastDeliveredSeq) {
                    false
                } else {
                    lastDeliveredSeq = snap.eventSeq
                    true
                }
            }
            if (shouldDeliver) {
                onStateChanged(snap)
            }
        }
    }

    /**
     * User-initiated tap/pull trigger. Deduplicates when already LOADING; emits VIRTUAL_KEY haptic.
     */
    fun beginAction(): Boolean {
        val snap = synchronized(lock) {
            if (disposed || phase == CaliberAsyncActionPhase.LOADING) return false
            generation++
            phase = CaliberAsyncActionPhase.LOADING
            errorMessage = null
            buildSnapshotLocked(CaliberHapticCue.VIRTUAL_KEY).also { currentSnapshot = it }
        }
        cancelPendingResets()
        dispatchState(snap)
        return true
    }

    /**
     * Mirrors an external/background loading transition (e.g. startup or network failover)
     * without firing a tap haptic.
     */
    fun syncExternalLoading(): Boolean {
        val snap = synchronized(lock) {
            if (disposed || phase == CaliberAsyncActionPhase.LOADING) return false
            generation++
            phase = CaliberAsyncActionPhase.LOADING
            errorMessage = null
            buildSnapshotLocked(CaliberHapticCue.NONE).also { currentSnapshot = it }
        }
        cancelPendingResets()
        dispatchState(snap)
        return true
    }

    /**
     * Transitions LOADING -> SUCCESS ("✓ Updated" for 1.2s + CONFIRM haptic + freshness timestamp)
     * and schedules a generation-guarded reset back to IDLE.
     */
    fun completeSuccess(nowEpochMs: Long = clockMs(), emitHaptic: Boolean = true): Boolean {
        val snap: CaliberAsyncActionSnapshot
        val settledGen: Long
        synchronized(lock) {
            if (disposed) return false
            generation++
            settledGen = generation
            phase = CaliberAsyncActionPhase.SUCCESS
            errorMessage = null
            lastUpdatedEpochMs = nowEpochMs
            snap = buildSnapshotLocked(if (emitHaptic) CaliberHapticCue.CONFIRM else CaliberHapticCue.NONE)
                .also { currentSnapshot = it }
        }
        cancelPendingResets()
        dispatchState(snap)
        scheduleReset(CaliberAsyncAction.SETTLED_SUCCESS_RESET_MS, Runnable {
            val resetSnap = synchronized(lock) {
                if (disposed || generation != settledGen || phase != CaliberAsyncActionPhase.SUCCESS) {
                    null
                } else {
                    generation++
                    phase = CaliberAsyncActionPhase.IDLE
                    buildSnapshotLocked(CaliberHapticCue.NONE).also { currentSnapshot = it }
                }
            }
            if (resetSnap != null) {
                dispatchState(resetSnap)
            }
        })
        return true
    }

    /**
     * Transitions to ERROR with redacted message, 1-tap Retry label, and REJECT haptic.
     */
    fun completeError(rawReason: String?, emitHaptic: Boolean = true): Boolean {
        val snap = synchronized(lock) {
            if (disposed) return false
            generation++
            phase = CaliberAsyncActionPhase.ERROR
            errorMessage = CaliberAsyncAction.redactErrorReason(rawReason)
            buildSnapshotLocked(if (emitHaptic) CaliberHapticCue.REJECT else CaliberHapticCue.NONE)
                .also { currentSnapshot = it }
        }
        cancelPendingResets()
        dispatchState(snap)
        return true
    }

    /**
     * Resets immediately back to IDLE (e.g. on unpair or explicit clear), preserving freshness timestamp
     * unless clearLastUpdated is requested.
     */
    fun resetToIdle(clearLastUpdated: Boolean = false) {
        val snap = synchronized(lock) {
            if (disposed) return
            generation++
            phase = CaliberAsyncActionPhase.IDLE
            errorMessage = null
            if (clearLastUpdated) lastUpdatedEpochMs = null
            buildSnapshotLocked(CaliberHapticCue.NONE).also { currentSnapshot = it }
        }
        cancelPendingResets()
        dispatchState(snap)
    }

    /**
     * Lifecycle teardown (Activity.onDestroy / View.onDetachedFromWindow). Cancels pending resets
     * and suppresses all subsequent state transitions.
     */
    fun dispose() {
        synchronized(lock) {
            disposed = true
            generation++
            phase = CaliberAsyncActionPhase.IDLE
            errorMessage = null
            currentSnapshot = buildSnapshotLocked(CaliberHapticCue.NONE)
        }
        cancelPendingResets()
    }

    private fun buildSnapshotLocked(haptic: CaliberHapticCue): CaliberAsyncActionSnapshot {
        val reduced = reduceMotionProvider()
        val label = when (phase) {
            CaliberAsyncActionPhase.IDLE -> idleLabel
            CaliberAsyncActionPhase.LOADING -> CaliberAsyncAction.LOADING_LABEL
            CaliberAsyncActionPhase.SUCCESS -> CaliberAsyncAction.SUCCESS_LABEL
            CaliberAsyncActionPhase.ERROR -> CaliberAsyncAction.RETRY_LABEL
        }
        return CaliberAsyncActionSnapshot(
            phase = phase,
            inFlight = phase == CaliberAsyncActionPhase.LOADING,
            label = label,
            errorMessage = errorMessage,
            lastUpdatedEpochMs = lastUpdatedEpochMs,
            hapticCue = haptic,
            pressScale = CaliberAsyncAction.pressScaleFor(reduced),
            opticalSwapMs = CaliberAsyncAction.opticalSwapDurationMs(reduced),
            confirmPulseMs = CaliberAsyncAction.confirmPulseDurationMs(reduced),
            eventSeq = generation,
        )
    }
}
