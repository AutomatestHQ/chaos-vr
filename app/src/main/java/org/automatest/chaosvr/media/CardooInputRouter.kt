// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.media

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
    const val FEEDBACK_CUE_DURATION_MS = 1_400L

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

        fun routeKeyDown(
            pillar: ChaosPillar,
            keyCode: Int,
            repeatCount: Int,
            nowMs: Long,
        ): CardooCommand {
            if (repeatCount > 0) return CardooCommand.None
            if (keyCode == KEY_HEADSETHOOK) {
                if (hasHeadsetHook) {
                    val dtHook = nowMs - lastHeadsetHookMs
                    if (dtHook in 0L until contactBounceMs) {
                        return CardooCommand.None
                    }
                    if (dtHook in contactBounceMs..doubleClickWindowMs) {
                        hasHeadsetHook = false
                        lastHeadsetHookMs = 0L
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
            val cmd = CardooInputRouter.routeKeyDown(pillar, keyCode)
            if (cmd != CardooCommand.None) {
                hasAccepted = true
                lastAcceptedMs = nowMs
            }
            return cmd
        }

        fun reset() {
            lastAcceptedMs = 0L
            hasAccepted = false
            lastHeadsetHookMs = 0L
            hasHeadsetHook = false
        }
    }

    data class GazeRecenterSnapshot(
        val active: Boolean,
        val progress: Float,
        val triggered: Boolean,
    )

    /**
     * Opt-in look-straight-down 2s nadir dwell tracker for CardoO headsets with stiff buttons.
     * Fires once per dive and cancels cleanly upon exiting nadir hysteresis band.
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
     * Smooth peripheral cue opacity curve (0f..1f) that decays strictly to 0f at durationMs
     * so VR stays 100% zero-HUD after confirmation.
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

    fun routeKeyDown(pillar: ChaosPillar, keyCode: Int): CardooCommand = when (keyCode) {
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
