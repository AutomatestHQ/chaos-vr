// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.vr

enum class ThermalTierLevel { NOMINAL, LIGHT, MODERATE, SEVERE }

data class ThermalTierDecision(
    val tier: ThermalTierLevel,
    val renderScale: Float,
    val opticalFlowEnabled: Boolean,
    val depthPaused2dSafe: Boolean,
    val atwLockPreserved: Boolean,
    val alertDadCopilot: Boolean,
)

class AdpfThermalGovernor {
    companion object {
        const val TIER1_ENTER_C = 39.0f
        const val TIER2_ENTER_C = 41.0f
        const val TIER3_ENTER_C = 43.0f
        const val HYSTERESIS_C = 0.8f
        const val MIN_DWELL_MS = 10_000L
    }

    private var tier: ThermalTierLevel = ThermalTierLevel.NOMINAL
    private var lastTransitionMs: Long = -100_000L
    private var initialized: Boolean = false

    fun update(skinTempC: Float, nowMs: Long): ThermalTierDecision {
        if (!initialized) {
            initialized = true
            lastTransitionMs = nowMs
            tier = when {
                skinTempC >= TIER3_ENTER_C -> ThermalTierLevel.SEVERE
                skinTempC >= TIER2_ENTER_C -> ThermalTierLevel.MODERATE
                skinTempC >= TIER1_ENTER_C -> ThermalTierLevel.LIGHT
                else -> ThermalTierLevel.NOMINAL
            }
            return decisionFor(tier)
        }
        if (nowMs - lastTransitionMs < MIN_DWELL_MS) return decisionFor(tier)

        val next = when (tier) {
            ThermalTierLevel.NOMINAL -> when {
                skinTempC >= TIER3_ENTER_C -> ThermalTierLevel.SEVERE
                skinTempC >= TIER2_ENTER_C -> ThermalTierLevel.MODERATE
                skinTempC >= TIER1_ENTER_C -> ThermalTierLevel.LIGHT
                else -> tier
            }
            ThermalTierLevel.LIGHT -> when {
                skinTempC >= TIER3_ENTER_C -> ThermalTierLevel.SEVERE
                skinTempC >= TIER2_ENTER_C -> ThermalTierLevel.MODERATE
                skinTempC < TIER1_ENTER_C - HYSTERESIS_C -> ThermalTierLevel.NOMINAL
                else -> tier
            }
            ThermalTierLevel.MODERATE -> when {
                skinTempC >= TIER3_ENTER_C -> ThermalTierLevel.SEVERE
                skinTempC < TIER2_ENTER_C - HYSTERESIS_C -> ThermalTierLevel.LIGHT
                else -> tier
            }
            ThermalTierLevel.SEVERE -> if (skinTempC < TIER3_ENTER_C - HYSTERESIS_C) {
                ThermalTierLevel.MODERATE
            } else {
                tier
            }
        }
        if (next != tier) {
            tier = next
            lastTransitionMs = nowMs
        }
        return decisionFor(tier)
    }

    private fun decisionFor(t: ThermalTierLevel): ThermalTierDecision = when (t) {
        ThermalTierLevel.NOMINAL -> ThermalTierDecision(t, 1.00f, true, false, true, false)
        ThermalTierLevel.LIGHT -> ThermalTierDecision(t, 0.85f, true, false, true, false)
        ThermalTierLevel.MODERATE -> ThermalTierDecision(t, 0.72f, false, false, true, false)
        ThermalTierLevel.SEVERE -> ThermalTierDecision(t, 0.60f, false, true, true, true)
    }
}
