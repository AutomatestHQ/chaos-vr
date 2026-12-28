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
