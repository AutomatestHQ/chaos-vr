// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.vr

object DisplayCadenceNegotiator {
    private val preferredHz = intArrayOf(120, 90, 60)

    fun negotiateRefreshRateHz(supportedHz: IntArray): Int {
        for (target in preferredHz) {
            if (supportedHz.any { it == target }) return target
        }
        return 60
    }
}

class AtwCompositorController(
    private val hasContextPriorityExt: Boolean,
    private val hasMutableRenderBuffer: Boolean,
    private val deviceFrontBufferAllowlisted: Boolean,
) {
    val activeBufferMode: String
        get() = if (hasMutableRenderBuffer && deviceFrontBufferAllowlisted && !widevineTierBActive) {
            "FRONT_BUFFER_MUTABLE"
        } else {
            "TRIPLE_BUFFERED"
        }

    val priorityMode: String
        get() = if (hasContextPriorityExt) "HIGH_MEDIUM_SPLIT" else "DEFAULT_FALLBACK"

    var widevineTierBActive: Boolean = false
        private set

    fun setWidevineTierB(active: Boolean) {
        widevineTierBActive = active
    }
}

data class AtwFramePacingSnapshot(
    val tier: ThermalTierLevel,
    val renderScale: Float,
    val scaledSceneGpuMs: Double,
    val atwWarpMs: Double,
    val totalFrameMs: Double,
    val budgetMs: Double,
    val within120HzBudget: Boolean,
    val atwLockPreserved: Boolean,
)

object AtwFramePacingBudget {
    const val ATW_120HZ_BUDGET_MS: Double = 1000.0 / 120.0

    fun evaluate(
        decision: ThermalTierDecision,
        baselineSceneGpuMs: Double,
        atwWarpMs: Double,
    ): AtwFramePacingSnapshot {
        val valid = baselineSceneGpuMs.isFinite() && baselineSceneGpuMs >= 0.0 &&
            atwWarpMs.isFinite() && atwWarpMs >= 0.0
        if (!valid) {
            return AtwFramePacingSnapshot(
                tier = decision.tier,
                renderScale = decision.renderScale,
                scaledSceneGpuMs = Double.NaN,
                atwWarpMs = Double.NaN,
                totalFrameMs = Double.NaN,
                budgetMs = ATW_120HZ_BUDGET_MS,
                within120HzBudget = false,
                atwLockPreserved = decision.atwLockPreserved,
            )
        }
        val pixelScale = decision.renderScale.toDouble() * decision.renderScale.toDouble()
        val scaledScene = baselineSceneGpuMs * (0.30 + 0.70 * pixelScale)
        val total = scaledScene + atwWarpMs
        return AtwFramePacingSnapshot(
            tier = decision.tier,
            renderScale = decision.renderScale,
            scaledSceneGpuMs = scaledScene,
            atwWarpMs = atwWarpMs,
            totalFrameMs = total,
            budgetMs = ATW_120HZ_BUDGET_MS,
            within120HzBudget = atwWarpMs <= ATW_120HZ_BUDGET_MS && total <= ATW_120HZ_BUDGET_MS,
            atwLockPreserved = decision.atwLockPreserved,
        )
    }
}
