// SPDX-License-Identifier: MIT
#include <cstring>
#include "chaosvr/voxel_bastion.h"
#include "chaosvr/voxel_mesher.h"
#include "chaosvr/world_catalog.h"
#include "cvr_test.h"

int main() {
    using namespace chaosvr;

    // 1. Greedy mesher >= 60% quad reduction on 16x16x16 solid slab & full block fixtures.
    VoxelChunk slab;
    for (int z = 0; z < VoxelChunk::kSize; ++z) {
        for (int y = 0; y < 4; ++y) {
            for (int x = 0; x < VoxelChunk::kSize; ++x) {
                slab.set(x, y, z, VoxelKind::TitaniumWall);
            }
        }
    }
    VoxelMeshStats stats{};
    const auto quads = slab.buildGreedyMesh(stats);
    CVR_CHECK(!quads.empty());
    CVR_CHECK(stats.reductionRatio() >= 0.60);
    CVR_CHECK(stats.triangles == quads.size() * 2);
    CVR_CHECK(stats.triangles <= WorldCatalog::kVoxelBastionMaxTrisPerEye);
    CVR_CHECK(VoxelChunk::emeraldLightAt(0.0f) > VoxelChunk::emeraldLightAt(4.0f));

    // 2. 1-button + gaze grammar: tap, 0.4 s hold locomotion, -60 deg hotbar cycle.
    VoxelBastionStateMachine game;
    CVR_CHECK(game.activeSlot() == HotbarSlot::Wall);
    CVR_CHECK(game.onButtonPress(0.0f, 0.1f) == BastionAction::PlaceWall);
    CVR_CHECK(game.wallsPlaced() == 1);

    CVR_CHECK(game.onButtonPress(-65.0f, 0.1f) == BastionAction::CycleHotbar);
    CVR_CHECK(game.activeSlot() == HotbarSlot::EmeraldBeacon);
    CVR_CHECK(game.onButtonPress(0.0f, 0.12f) == BastionAction::LightEmeraldBeacon);
    CVR_CHECK(game.beaconsLit() == 1);
    game.illuminateShadowSprite();
    CVR_CHECK(game.shadowSpritesDissolved() == 1);

    CVR_CHECK(game.onButtonPress(-70.0f, 0.08f) == BastionAction::CycleHotbar);
    CVR_CHECK(game.activeSlot() == HotbarSlot::Pick);
    CVR_CHECK(game.onButtonPress(5.0f, 0.1f) == BastionAction::HarvestCrystal);

    CVR_CHECK(game.onButtonPress(0.0f, 0.4f) == BastionAction::WalkForward);
    CVR_CHECK(game.comfortVignette() > 0.5f);

    game.advanceTime(240.0f);
    CVR_CHECK(game.isDawnReached());

    // 3. All 9 offline worlds + Voxel Bastion fit declared triangle budgets.
    const auto& worlds = WorldCatalog::worlds();
    CVR_CHECK(worlds.size() == 9);
    for (const auto& w : worlds) {
        CVR_CHECK(WorldCatalog::isWithinBudget(w.slug, w.target_triangles_per_eye));
        CVR_CHECK(!WorldCatalog::isWithinBudget(w.slug, w.max_triangles_per_eye + 1));
    }
    CVR_CHECK(std::strcmp(WorldCatalog::defaultFallbackSlug(), "01-caliber-obsidian-cinema") == 0);
    CVR_CHECK(std::strcmp(WorldCatalog::restSanctuarySlug(), "09-zen-lantern-courtyard") == 0);
    CVR_CHECK(WorldCatalog::isWithinBudget("voxel-bastion", 350000));
    CVR_CHECK(!WorldCatalog::isWithinBudget("voxel-bastion", 400001));

    return cvr_test::summary("w5_worlds");
}
