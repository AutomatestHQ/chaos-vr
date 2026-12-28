// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.worlds

enum class MinecraftVrExecutionTier {
    TIER1_ROG_VIVECRAFT_PCVR_STREAM,
    TIER1B_PS5_BEDROCK_REMOTE_COOP,
    TIER2_ON_DEVICE_BYOA_SURVIVAL,
}

enum class SurvivalControlAction {
    ATTACK_OR_MINE,
    USE_OR_PLACE,
    JUMP,
    SNEAK_TOGGLE,
    CYCLE_HOTBAR_NEXT,
    OPEN_CRAFTING_RADIAL,
    RECENTER_YAW,
    PAUSE_AND_AUTOSAVE,
}

data class MinecraftByoaStatus(
    val packLoaded: Boolean,
    val schemaVersion: String,
    val verifiedMobCount: Int,
    val fallbackCc0Active: Boolean,
    val disclaimer: String = MOJANG_DISCLAIMER,
) {
    init {
        require(schemaVersion.isNotBlank()) { "schemaVersion must be non-blank" }
        require(disclaimer == MOJANG_DISCLAIMER) { "disclaimer must match MOJANG_DISCLAIMER exactly" }
        if (packLoaded) {
            require(verifiedMobCount == REQUIRED_CANONICAL_MOBS) {
                "loaded BYOA pack must verify all $REQUIRED_CANONICAL_MOBS canonical mobs"
            }
            require(!fallbackCc0Active) { "fallbackCc0Active must be false when packLoaded is true" }
        } else {
            require(verifiedMobCount in 0..REQUIRED_CANONICAL_MOBS) {
                "verifiedMobCount must be in 0..$REQUIRED_CANONICAL_MOBS when packLoaded is false"
            }
        }
    }

    companion object {
        const val MOJANG_DISCLAIMER =
            "NOT AN OFFICIAL MINECRAFT PRODUCT. NOT APPROVED BY OR ASSOCIATED WITH MOJANG OR MICROSOFT."
        const val REQUIRED_CANONICAL_MOBS = 16
    }
}

object MinecraftSurvivalVrCoordinator {
    fun selectRecommendedTier(
        rogVivecraftReachable: Boolean,
        ps5RemotePlayActive: Boolean,
    ): MinecraftVrExecutionTier = when {
        rogVivecraftReachable -> MinecraftVrExecutionTier.TIER1_ROG_VIVECRAFT_PCVR_STREAM
        ps5RemotePlayActive -> MinecraftVrExecutionTier.TIER1B_PS5_BEDROCK_REMOTE_COOP
        else -> MinecraftVrExecutionTier.TIER2_ON_DEVICE_BYOA_SURVIVAL
    }

    fun mapCardooSingleButtonPulse(
        holdDurationMs: Long,
        doubleTap: Boolean,
        gazeOnCraftingTable: Boolean,
    ): SurvivalControlAction {
        require(holdDurationMs >= 0L) { "holdDurationMs must be non-negative" }
        return when {
            holdDurationMs in 1000L..1800L -> SurvivalControlAction.RECENTER_YAW
            holdDurationMs > 1800L -> SurvivalControlAction.PAUSE_AND_AUTOSAVE
            doubleTap -> SurvivalControlAction.CYCLE_HOTBAR_NEXT
            gazeOnCraftingTable -> SurvivalControlAction.OPEN_CRAFTING_RADIAL
            holdDurationMs >= 320L -> SurvivalControlAction.ATTACK_OR_MINE
            else -> SurvivalControlAction.USE_OR_PLACE
        }
    }
}
