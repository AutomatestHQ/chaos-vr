// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.remoteplay

import org.automatest.chaosvr.media.PlayStationControllerModel
import java.util.Locale

/**
 * Pure-Kotlin PlayStation / Bluetooth gamepad router (PS-D2):
 * - Identifies DualSense (054C:0CE6), DualSense Edge (054C:0DF2), DS4 (054C:09CC), XInput/HID.
 * - Detects glasses-on hotkeys without disturbing IMU head-tracking or CardoO Touch-Shield:
 *   - Short L3+R3 or Create+Options (< 600ms) -> ToggleVrDeck
 *   - Long hold L3+R3 or Create+Options (>= 600ms) or PS button -> RecenterHeadset
 * - Builds normalized JSON payloads for PS-D2 Remote Fallback relay over /api/v1/remoteplay/input.
 */
class PlayStationGamepadRouter {
    sealed class GamepadAction {
        data object None : GamepadAction()
        data object ToggleVrDeck : GamepadAction()
        data object RecenterHeadset : GamepadAction()
    }

    data class GamepadStateSnapshot(
        val model: PlayStationControllerModel,
        val buttonsMask: Int,
        val lx: Float,
        val ly: Float,
        val rx: Float,
        val ry: Float,
        val l2: Float,
        val r2: Float,
        val dpadX: Int,
        val dpadY: Int,
        val timestampMs: Long = 0L,
    ) {
        /**
         * Canonical nested JSON schema accepted by Python validate_gamepad_input():
         * hat is HID 8-way integer (-1 centered, 0=N, 1=NE, 2=E, 3=SE, 4=S, 5=SW, 6=W, 7=NW).
         */
        fun toInputJson(): String = String.format(
            Locale.US,
            "{\"vid\":%d,\"pid\":%d,\"buttons\":%d,\"timestamp_ms\":%d,\"hat\":%d,\"sticks\":{\"lx\":%.4f,\"ly\":%.4f,\"rx\":%.4f,\"ry\":%.4f},\"triggers\":{\"l2\":%.4f,\"r2\":%.4f}}",
            model.vid,
            model.pid,
            buttonsMask,
            timestampMs.coerceAtLeast(0L),
            encodeHat(dpadX, dpadY),
            lx,
            ly,
            rx,
            ry,
            l2,
            r2,
        )
    }

    private val pressedKeys = mutableSetOf<Int>()
    private var comboStartMs: Long = -1L
    private var comboFiredRecenter: Boolean = false
    private var lastModel: PlayStationControllerModel = PlayStationControllerModel.GENERIC_GAMEPAD

    var lx: Float = 0f; private set
    var ly: Float = 0f; private set
    var rx: Float = 0f; private set
    var ry: Float = 0f; private set
    var l2: Float = 0f; private set
    var r2: Float = 0f; private set
    var dpadX: Int = 0; private set
    var dpadY: Int = 0; private set

    fun isGamepadSource(inputSource: Int): Boolean =
        (inputSource and SOURCE_GAMEPAD) == SOURCE_GAMEPAD ||
            (inputSource and SOURCE_JOYSTICK) == SOURCE_JOYSTICK

    fun classifyDevice(vendorId: Int, productId: Int): PlayStationControllerModel {
        val model = PlayStationControllerModel.identify(vendorId, productId)
        lastModel = model
        return model
    }

    fun onKeyDown(
        keyCode: Int,
        vendorId: Int,
        productId: Int,
        repeatCount: Int,
        nowMs: Long,
    ): GamepadAction {
        classifyDevice(vendorId, productId)
        if (keyCode == KEYCODE_BUTTON_MODE) {
            return if (repeatCount == 0) GamepadAction.RecenterHeadset else GamepadAction.None
        }
        pressedKeys.add(keyCode)
        if (isComboActive()) {
            if (comboStartMs < 0L) {
                comboStartMs = nowMs
                comboFiredRecenter = false
            } else if (!comboFiredRecenter && (nowMs - comboStartMs) >= RECENTER_HOLD_MS) {
                comboFiredRecenter = true
                return GamepadAction.RecenterHeadset
            }
        }
        return GamepadAction.None
    }

    fun onKeyUp(
        keyCode: Int,
        vendorId: Int,
        productId: Int,
        nowMs: Long,
    ): GamepadAction {
        classifyDevice(vendorId, productId)
        val wasCombo = isComboActive()
        pressedKeys.remove(keyCode)
        if (wasCombo && !isComboActive() && comboStartMs >= 0L) {
            val heldMs = nowMs - comboStartMs
            val alreadyRecentered = comboFiredRecenter
            comboStartMs = -1L
            comboFiredRecenter = false
            return when {
                alreadyRecentered -> GamepadAction.None
                heldMs >= RECENTER_HOLD_MS -> GamepadAction.RecenterHeadset
                else -> GamepadAction.ToggleVrDeck
            }
        }
        return GamepadAction.None
    }

    fun onMotionAxes(
        vendorId: Int,
        productId: Int,
        lx: Float,
        ly: Float,
        rx: Float,
        ry: Float,
        l2: Float,
        r2: Float,
        dpadX: Float,
        dpadY: Float,
    ): GamepadStateSnapshot {
        classifyDevice(vendorId, productId)
        this.lx = deadzone(lx)
        this.ly = deadzone(ly)
        this.rx = deadzone(rx)
        this.ry = deadzone(ry)
        this.l2 = l2.coerceIn(0f, 1f)
        this.r2 = r2.coerceIn(0f, 1f)
        this.dpadX = if (dpadX > 0.5f) 1 else if (dpadX < -0.5f) -1 else 0
        this.dpadY = if (dpadY > 0.5f) 1 else if (dpadY < -0.5f) -1 else 0
        return snapshot()
    }

    fun snapshot(timestampMs: Long = 0L): GamepadStateSnapshot {
        var mask = 0
        for ((code, bit) in BUTTON_BITS) {
            if (code in pressedKeys) mask = mask or bit
        }
        return GamepadStateSnapshot(lastModel, mask, lx, ly, rx, ry, l2, r2, dpadX, dpadY, timestampMs)
    }

    fun reset() {
        pressedKeys.clear()
        comboStartMs = -1L
        comboFiredRecenter = false
        lx = 0f; ly = 0f; rx = 0f; ry = 0f; l2 = 0f; r2 = 0f
        dpadX = 0; dpadY = 0
    }

    private fun isComboActive(): Boolean =
        (KEYCODE_BUTTON_THUMBL in pressedKeys && KEYCODE_BUTTON_THUMBR in pressedKeys) ||
            (KEYCODE_BUTTON_SELECT in pressedKeys && KEYCODE_BUTTON_START in pressedKeys)

    private fun deadzone(raw: Float): Float {
        if (!raw.isFinite()) return 0f
        val clamped = raw.coerceIn(-1f, 1f)
        return if (kotlin.math.abs(clamped) < STICK_DEADZONE) 0f else clamped
    }

    companion object {
        const val SOURCE_GAMEPAD = 0x00000401
        const val SOURCE_JOYSTICK = 0x01000010
        const val KEYCODE_BUTTON_A = 96
        const val KEYCODE_BUTTON_B = 97
        const val KEYCODE_BUTTON_X = 99
        const val KEYCODE_BUTTON_Y = 100
        const val KEYCODE_BUTTON_L1 = 102
        const val KEYCODE_BUTTON_R1 = 103
        const val KEYCODE_BUTTON_L2 = 104
        const val KEYCODE_BUTTON_R2 = 105
        const val KEYCODE_BUTTON_THUMBL = 106
        const val KEYCODE_BUTTON_THUMBR = 107
        const val KEYCODE_BUTTON_START = 108
        const val KEYCODE_BUTTON_SELECT = 109
        const val KEYCODE_BUTTON_MODE = 110
        const val RECENTER_HOLD_MS = 600L
        const val STICK_DEADZONE = 0.08f

        /** Maps normalized d-pad (dx, dy) in {-1, 0, 1} to HID 8-way hat int (-1 centered, 0=N..7=NW). */
        fun encodeHat(dx: Int, dy: Int): Int = when {
            dx == 0 && dy < 0 -> 0
            dx > 0 && dy < 0 -> 1
            dx > 0 && dy == 0 -> 2
            dx > 0 && dy > 0 -> 3
            dx == 0 && dy > 0 -> 4
            dx < 0 && dy > 0 -> 5
            dx < 0 && dy == 0 -> 6
            dx < 0 && dy < 0 -> 7
            else -> -1
        }

        private val BUTTON_BITS = mapOf(
            KEYCODE_BUTTON_A to (1 shl 0),
            KEYCODE_BUTTON_B to (1 shl 1),
            KEYCODE_BUTTON_X to (1 shl 2),
            KEYCODE_BUTTON_Y to (1 shl 3),
            KEYCODE_BUTTON_L1 to (1 shl 4),
            KEYCODE_BUTTON_R1 to (1 shl 5),
            KEYCODE_BUTTON_L2 to (1 shl 6),
            KEYCODE_BUTTON_R2 to (1 shl 7),
            KEYCODE_BUTTON_THUMBL to (1 shl 8),
            KEYCODE_BUTTON_THUMBR to (1 shl 9),
            KEYCODE_BUTTON_START to (1 shl 10),
            KEYCODE_BUTTON_SELECT to (1 shl 11),
            KEYCODE_BUTTON_MODE to (1 shl 12),
        )
    }
}
