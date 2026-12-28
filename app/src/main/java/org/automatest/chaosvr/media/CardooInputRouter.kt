// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.media

/**
 * Pure-Kotlin hands-free input router for CardoO VR Max (mechanical capacitive Action Button
 * + built-in Bluetooth headset media/volume buttons). Keeps all mode/display toggling inside
 * the headset so the wearer never has to remove the glasses to tap the phone screen.
 */
object CardooInputRouter {
    // Android KeyEvent integer codes (pure constants so JVM unit tests run without Robolectric).
    const val KEY_VOLUME_UP = 24
    const val KEY_VOLUME_DOWN = 25
    const val KEY_HEADSETHOOK = 79
    const val KEY_MEDIA_PLAY_PAUSE = 85
    const val KEY_MEDIA_NEXT = 87
    const val KEY_MEDIA_PREVIOUS = 88
    const val KEY_DPAD_CENTER = 23

    const val DIEGETIC_SLOT_LOOK = 0
    const val DIEGETIC_SLOT_EXPERIENCE = 1
    const val DIEGETIC_SLOT_CINEMA = 2
    const val DIEGETIC_SLOT_TOGGLE_IMMERSIVE = 3
    const val DIEGETIC_SLOT_EXIT_VR = 4
    const val DIEGETIC_SLOT_COUNT = 5

    const val MEDIUM_HOLD_MIN_MS = 700L
    const val MEDIUM_HOLD_MAX_MS = 1_800L
    const val DEFAULT_MIN_KEY_INTERVAL_MS = 180L
    const val DEFAULT_DOUBLE_CLICK_WINDOW_MS = 450L
    const val DEFAULT_CONTACT_BOUNCE_MS = 35L
    const val FEEDBACK_CUE_DURATION_MS = 1_400L

    enum class FeedbackCueKind {
        MODE_SWITCH,
        CINEMA_FULL_3D,
        CINEMA_HALL,
        STEREO_CYCLE,
        RECENTER,
        TOOL_CYCLE,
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
        else -> CardooCommand.None
    }

    fun isMediumHoldDiegeticToggle(heldMs: Long): Boolean =
        heldMs in MEDIUM_HOLD_MIN_MS..MEDIUM_HOLD_MAX_MS

    fun diegeticSlotLabel(slot: Int, immersiveFullscreen: Boolean): String = when (slot.coerceIn(0, DIEGETIC_SLOT_COUNT - 1)) {
        DIEGETIC_SLOT_LOOK -> "LOOK"
        DIEGETIC_SLOT_EXPERIENCE -> "EXPERIENCE"
        DIEGETIC_SLOT_CINEMA -> "CINEMA"
        DIEGETIC_SLOT_TOGGLE_IMMERSIVE -> if (immersiveFullscreen) "HALL VIEW" else "FULL 3D"
        else -> "EXIT VR"
    }
}
