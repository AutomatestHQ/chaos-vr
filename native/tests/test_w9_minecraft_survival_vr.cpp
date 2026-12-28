// SPDX-License-Identifier: MIT
#include "chaosvr/voxel_survival_sim.hpp"
#include "cvr_test.h"

#include <cmath>
#include <limits>

using namespace chaosvr::mcvr;

int main() {
    // 1. All 16 canonical Official Minecraft main character & mob UV rigs are present.
    CVR_CHECK(kCanonical16MobRigs.size() == 16);
    CVR_CHECK(kCanonical16MobRigs[0].kind == CanonicalMobKind::STEVE);
    CVR_CHECK(kCanonical16MobRigs[1].kind == CanonicalMobKind::ALEX);
    CVR_CHECK(kCanonical16MobRigs[2].kind == CanonicalMobKind::CREEPER);
    CVR_CHECK(kCanonical16MobRigs[6].kind == CanonicalMobKind::ENDERMAN);
    CVR_CHECK(kCanonical16MobRigs[9].kind == CanonicalMobKind::WOLF_TAMED);
    CVR_CHECK(kCanonical16MobRigs[15].kind == CanonicalMobKind::ENDER_DRAGON);

    // 2. Mandatory Mojang non-affiliation disclaimer is non-empty and exact.
    CVR_CHECK(kMojangMandatoryDisclaimer.find("NOT AN OFFICIAL MINECRAFT PRODUCT") != std::string_view::npos);
    CVR_CHECK(kMojangMandatoryDisclaimer.find("MOJANG OR MICROSOFT") != std::string_view::npos);

    // 3. Survival crafting progression (Oak Log -> Planks -> Crafting Table -> Wooden/Stone/Iron/Diamond Pickaxe).
    CVR_CHECK(resolveSurvivalCraft("OAK_LOG_1").item == ItemId::OAK_PLANKS);
    CVR_CHECK(resolveSurvivalCraft("OAK_LOG_1").count == 4);
    CVR_CHECK(resolveSurvivalCraft("OAK_PLANKS_2X2").item == ItemId::CRAFTING_TABLE);
    CVR_CHECK(resolveSurvivalCraft("PLANKS_3_OVER_STICKS_2").item == ItemId::WOODEN_PICKAXE);
    CVR_CHECK(resolveSurvivalCraft("COBBLE_3_OVER_STICKS_2").item == ItemId::STONE_PICKAXE);
    CVR_CHECK(resolveSurvivalCraft("IRON_3_OVER_STICKS_2").item == ItemId::IRON_PICKAXE);
    CVR_CHECK(resolveSurvivalCraft("DIAMOND_3_OVER_STICKS_2").item == ItemId::DIAMOND_PICKAXE);

    // 4. Furnace smelting converts Iron Ore -> Iron Ingot and Raw Beef -> Cooked Beef.
    CVR_CHECK(resolveFurnaceSmelt(ItemId::IRON_ORE) == ItemId::IRON_INGOT);
    CVR_CHECK(resolveFurnaceSmelt(ItemId::RAW_BEEF) == ItemId::COOKED_BEEF);

    // 5. Sneak ledge-fall safety prevents walking off a 1x1 bridge block in VR (NaN-safe).
    SurvivalPlayerState player{};
    player.sneaking = true;
    for (int i = 0; i < 120; ++i) {
        stepPlayerKinematics60Hz(player, 1.0f, 0.0f, false, true);
    }
    CVR_CHECK(player.on_ground && player.x <= 0.951f && player.y == 65.0f);
    stepPlayerKinematics60Hz(player, std::numeric_limits<float>::quiet_NaN(), 0.0f, false, true);
    CVR_CHECK(std::isfinite(player.x) && std::isfinite(player.z));

    // 6. Creeper 30-tick swell explodes at <= 3m, defuses > 7m, ignores NaN distance.
    CreeperFuseState creeper{};
    for (int t = 0; t < 20; ++t) creeper.step20Hz(2.2f, true);
    CVR_CHECK(!creeper.exploded && creeper.swell_ticks == 20);
    creeper.step20Hz(std::numeric_limits<float>::quiet_NaN(), true);
    CVR_CHECK(!creeper.exploded && creeper.swell_ticks == 20);
    for (int t = 0; t < 10; ++t) creeper.step20Hz(9.0f, true);
    CVR_CHECK(!creeper.exploded && creeper.swell_ticks == 10);
    for (int t = 0; t < 20; ++t) creeper.step20Hz(2.0f, true);
    CVR_CHECK(creeper.exploded);

    // 7. Tamed Wolf companion boosts to 20 HP on bone feed, keeps orange collar, teleports within leash, ignores NaN.
    TamedWolfState wolf{};
    CVR_CHECK(wolf.feedBone() && wolf.tamed && wolf.hp == 20);
    CVR_CHECK(wolf.collar_rgb[0] > 0.9f && wolf.collar_rgb[1] > 0.4f);
    wolf.stepFollowPlayer(25.0f, 25.0f);
    CVR_NEAR(wolf.x, 24.0, 1e-4);
    CVR_NEAR(wolf.z, 24.0, 1e-4);
    wolf.stepFollowPlayer(std::numeric_limits<float>::quiet_NaN(), 25.0f);
    CVR_CHECK(std::isfinite(wolf.x) && std::isfinite(wolf.z));

    // 8. Bed sleep skips night to dawn only when night and zero monsters nearby.
    player.world_tick = 14000u;
    CVR_CHECK(!trySleepInBedToDawn(player, true));
    CVR_CHECK(trySleepInBedToDawn(player, false));
    CVR_CHECK(player.world_tick % 24000u == 0u);

    // 9. Face-culled chunk mesher eliminates interior shared faces (2x2x2 cube = 24 exterior faces, not 48).
    std::array<BlockId, 4096> chunk{};
    chunk.fill(BlockId::AIR);
    for (int y = 0; y < 2; ++y)
        for (int z = 0; z < 2; ++z)
            for (int x = 0; x < 2; ++x)
                chunk[static_cast<std::size_t>((y * 16 + z) * 16 + x)] = BlockId::STONE;
    CVR_CHECK(countVisibleChunkFaces16(chunk) == 24);

    // Food regen check
    player.hp = 12;
    player.hunger = 12;
    consumeCookedBeef(player);
    CVR_CHECK(player.hunger == 20 && player.hp == 16);

    return cvr_test::summary("w9_minecraft_survival_vr");
}
