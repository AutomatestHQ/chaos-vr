// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.worlds

import kotlin.math.roundToLong

enum class SurvivalDimension(val skyHexCaliberSafe: String, val coordinateScaleToOverworld: Float) {
    OVERWORLD("#0F172A", 1.0f),
    NETHER("#162033", 8.0f),
}

data class BowAndArmorLoadout(
    val hasBow: Boolean,
    val arrowCount: Int,
    val armorPoints: Int,
    val wearingGoldHelmet: Boolean,
    val shieldRaised: Boolean,
) {
    init {
        require(arrowCount >= 0) { "arrowCount must be non-negative" }
    }

    fun canFireBow(): Boolean = hasBow && arrowCount > 0 && !shieldRaised

    fun effectiveDamage(rawDamage: Int): Int {
        if (rawDamage <= 0 || shieldRaised) return 0
        val clamped = armorPoints.coerceIn(0, 20)
        val scaled = (rawDamage.toDouble() * (1.0 - clamped * 0.04)).roundToLong()
        return scaled.coerceIn(1L, rawDamage.toLong()).toInt()
    }
}
