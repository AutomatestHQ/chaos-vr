// SPDX-License-Identifier: MIT
#include "chaosvr/nether_and_bow_combat.hpp"
#include "cvr_test.h"

#include <limits>

using namespace chaosvr::mcvr::nether;

int main() {
    // 1. Bow quadratic draw curve maps [0, 1]s -> [6, 30] m/s (NaN-safe).
    CVR_NEAR(computeBowDrawSpeedMps(0.0f), 6.0, 1e-4);
    CVR_NEAR(computeBowDrawSpeedMps(0.5f), 16.0, 1e-3);
    CVR_NEAR(computeBowDrawSpeedMps(1.0f), 30.0, 1e-4);
    CVR_NEAR(computeBowDrawSpeedMps(std::numeric_limits<float>::quiet_NaN()), 6.0, 1e-4);

    // 2. Full-draw critical arrow deals higher impact damage than tap-shot (bounded on NaN/Inf).
    CVR_CHECK(computeArrowImpactDamage(30.0f, true) > computeArrowImpactDamage(6.0f, false));
    CVR_CHECK(computeArrowImpactDamage(std::numeric_limits<float>::infinity(), false) == 1);
    CVR_CHECK(computeArrowImpactDamage(1e20f, false) == 22);

    // 3. Parabolic arrow flight advances downrange, drops cleanly to ground, deactivates on NaN.
    ArrowState arrow{0.0f, 3.0f, 0.0f, 24.0f, 2.0f, 0.0f, true};
    for (int i = 0; i < 120; ++i) stepArrowFlight60Hz(arrow);
    CVR_CHECK(!arrow.active && arrow.x > 10.0f && std::fabs(arrow.y) < 1e-5f);
    ArrowState nan_arrow{std::numeric_limits<float>::quiet_NaN(), 3.0f, 0.0f, 0.0f, 0.0f, 0.0f, true};
    stepArrowFlight60Hz(nan_arrow);
    CVR_CHECK(!nan_arrow.active);

    // 4. Frontal shield blocks 100% damage; 15-pt Iron Armor mitigates 60%; INT_MAX overflow-safe.
    CVR_CHECK(mitigateIncomingDamage(10, 15, true) == 0);
    CVR_CHECK(mitigateIncomingDamage(10, 15, false) == 4);
    CVR_CHECK(mitigateIncomingDamage(0, 0, false) == 0);
    CVR_CHECK(mitigateIncomingDamage(-5, 0, false) == 0);
    CVR_CHECK(mitigateIncomingDamage(std::numeric_limits<int>::max(), 20, false) == 429496729);

    // 5. 4x5 Obsidian frame ignites only with Flint & Steel and clean 2x3 interior (corners optional).
    std::array<std::array<NetherBlock, 4>, 5> frame{};
    for (auto& r : frame) r.fill(NetherBlock::AIR);
    frame[0][1] = frame[0][2] = NetherBlock::OBSIDIAN;
    frame[4][1] = frame[4][2] = NetherBlock::OBSIDIAN;
    for (std::size_t r = 1; r <= 3; ++r) { frame[r][0] = frame[r][3] = NetherBlock::OBSIDIAN; }
    CVR_CHECK(!igniteObsidianPortalFrame4x5(frame, CombatItem::BOW));
    frame[2][1] = NetherBlock::NETHERRACK;
    CVR_CHECK(!igniteObsidianPortalFrame4x5(frame, CombatItem::FLINT_AND_STEEL));
    frame[2][1] = NetherBlock::AIR;
    CVR_CHECK(igniteObsidianPortalFrame4x5(frame, CombatItem::FLINT_AND_STEEL));
    CVR_CHECK(frame[2][1] == NetherBlock::NETHER_PORTAL && frame[3][2] == NetherBlock::NETHER_PORTAL);

    // 6. 80-tick portal warp applies canonical 1:8 Overworld <-> Nether scaling & resets on exit.
    PortalTraveler tr{DimensionKind::OVERWORLD, 240.0f, -160.0f, 0, false};
    CVR_CHECK(canSleepInDimension(tr.dimension));
    for (int t = 0; t < 40; ++t) CVR_CHECK(!stepPortalWarp20Hz(tr, true));
    CVR_CHECK(!stepPortalWarp20Hz(tr, false) && tr.portal_ticks == 0);
    for (int t = 0; t < 79; ++t) CVR_CHECK(!stepPortalWarp20Hz(tr, true));
    CVR_CHECK(stepPortalWarp20Hz(tr, true));
    CVR_CHECK(tr.dimension == DimensionKind::NETHER && !canSleepInDimension(tr.dimension));
    CVR_NEAR(tr.x, 30.0, 1e-4);
    CVR_NEAR(tr.z, -20.0, 1e-4);

    // 7. Soul Sand applies 0.40x walk multiplier.
    CVR_NEAR(surfaceSpeedMultiplier(NetherBlock::SOUL_SAND), 0.40, 1e-5);
    CVR_NEAR(surfaceSpeedMultiplier(NetherBlock::NETHERRACK), 1.00, 1e-5);

    // 8. Piglin aggro without Gold Helmet vs Ender Pearl bartering with Gold Helmet + Gold Ingot.
    CVR_CHECK(evaluatePiglinBarter(tr, CombatItem::GOLD_INGOT).piglin_hostile);
    tr.wearing_gold_helmet = true;
    const auto trade = evaluatePiglinBarter(tr, CombatItem::GOLD_INGOT);
    CVR_CHECK(!trade.piglin_hostile && trade.reward_item == CombatItem::ENDER_PEARL && trade.reward_count == 2);
    const auto no_trade = evaluatePiglinBarter(tr, CombatItem::IRON_INGOT);
    CVR_CHECK(!no_trade.piglin_hostile && no_trade.reward_item == CombatItem::NONE && no_trade.reward_count == 0);

    // Return warp 1:8 -> Overworld and verify Piglin inert outside Nether.
    for (int t = 0; t < 79; ++t) CVR_CHECK(!stepPortalWarp20Hz(tr, true));
    CVR_CHECK(stepPortalWarp20Hz(tr, true));
    CVR_CHECK(tr.dimension == DimensionKind::OVERWORLD);
    CVR_NEAR(tr.x, 240.0, 1e-4);
    CVR_NEAR(tr.z, -160.0, 1e-4);
    const auto overworld_piglin = evaluatePiglinBarter(tr, CombatItem::GOLD_INGOT);
    CVR_CHECK(!overworld_piglin.piglin_hostile && overworld_piglin.reward_item == CombatItem::NONE);

    return cvr_test::summary("w10_nether_and_bow_combat");
}
