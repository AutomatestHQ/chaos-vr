// SPDX-License-Identifier: MIT
#pragma once

#include <algorithm>
#include <array>
#include <cmath>
#include <cstddef>
#include <cstdint>

namespace chaosvr::mcvr::nether {

enum class DimensionKind : uint8_t {
    OVERWORLD = 0,
    NETHER = 1,
};

enum class NetherBlock : uint8_t {
    AIR = 0,
    OBSIDIAN = 49,
    NETHERRACK = 87,
    SOUL_SAND = 88,
    GLOWSTONE = 89,
    NETHER_PORTAL = 90,
};

enum class CombatItem : uint16_t {
    NONE = 0,
    FLINT_AND_STEEL = 259,
    BOW = 261,
    ARROW = 262,
    IRON_INGOT = 265,
    GOLD_INGOT = 266,
    IRON_ARMOR_SET = 307,
    GOLD_HELMET = 314,
    ENDER_PEARL = 368,
    SHIELD = 442,
};

struct ArrowState {
    float x = 0.0f;
    float y = 0.0f;
    float z = 0.0f;
    float vx = 0.0f;
    float vy = 0.0f;
    float vz = 0.0f;
    bool active = true;
};

inline float computeBowDrawSpeedMps(float pull_seconds) {
    if (!std::isfinite(pull_seconds)) return 6.0f;
    const float t = std::clamp(pull_seconds, 0.0f, 1.0f);
    const float f = std::clamp((t * t + 2.0f * t) / 3.0f, 0.0f, 1.0f);
    return 6.0f + 24.0f * f;
}

inline int computeArrowImpactDamage(float speed_mps, bool critical_full_draw) {
    if (!std::isfinite(speed_mps) || speed_mps <= 0.0f) return 1;
    const float bounded = std::min(speed_mps, 100.0f);
    const int base = std::max(1, static_cast<int>(std::ceil(bounded * 0.22f)));
    return critical_full_draw ? (base + 3) : base;
}

inline void stepArrowFlight60Hz(ArrowState& a) {
    if (!a.active) return;
    if (
        !std::isfinite(a.x) || !std::isfinite(a.y) || !std::isfinite(a.z) ||
        !std::isfinite(a.vx) || !std::isfinite(a.vy) || !std::isfinite(a.vz)
    ) {
        a.active = false;
        return;
    }
    constexpr float dt = 1.0f / 60.0f;
    a.x += a.vx * dt;
    a.y += a.vy * dt;
    a.z += a.vz * dt;
    a.vx *= 0.995f;
    a.vz *= 0.995f;
    a.vy = (a.vy - 20.0f * dt) * 0.995f;
    if (
        !std::isfinite(a.x) || !std::isfinite(a.y) || !std::isfinite(a.z) ||
        !std::isfinite(a.vx) || !std::isfinite(a.vy) || !std::isfinite(a.vz)
    ) {
        a.active = false;
        return;
    }
    if (a.y <= 0.0f) {
        a.y = 0.0f;
        a.active = false;
    }
}

inline int mitigateIncomingDamage(int raw_damage, int armor_points, bool frontal_shield_raised) {
    if (raw_damage <= 0 || frontal_shield_raised) return 0;
    const int pts = std::clamp(armor_points, 0, 20);
    const double factor = 1.0 - static_cast<double>(pts) * 0.04;
    const long long scaled = std::llround(static_cast<double>(raw_damage) * factor);
    return static_cast<int>(std::clamp(scaled, 1LL, static_cast<long long>(raw_damage)));
}

// Validates a 4-wide x 5-tall Obsidian portal frame (2x3 interior AIR) and ignites NETHER_PORTAL blocks.
inline bool igniteObsidianPortalFrame4x5(
    std::array<std::array<NetherBlock, 4>, 5>& frame,
    CombatItem igniter
) {
    if (igniter != CombatItem::FLINT_AND_STEEL) return false;
    for (std::size_t r = 0; r < 5; ++r) {
        for (std::size_t c = 0; c < 4; ++c) {
            const bool corner = (r == 0 || r == 4) && (c == 0 || c == 3);
            const bool border = (r == 0 || r == 4 || c == 0 || c == 3);
            if (border && !corner && frame[r][c] != NetherBlock::OBSIDIAN) return false;
            if (!border && frame[r][c] != NetherBlock::AIR) return false;
        }
    }
    for (std::size_t r = 1; r <= 3; ++r) {
        frame[r][1] = NetherBlock::NETHER_PORTAL;
        frame[r][2] = NetherBlock::NETHER_PORTAL;
    }
    return true;
}

struct PortalTraveler {
    DimensionKind dimension = DimensionKind::OVERWORLD;
    float x = 0.0f;
    float z = 0.0f;
    int portal_ticks = 0;
    bool wearing_gold_helmet = false;
};

inline bool stepPortalWarp20Hz(PortalTraveler& tr, bool inside_portal) {
    if (!inside_portal || !std::isfinite(tr.x) || !std::isfinite(tr.z)) {
        tr.portal_ticks = 0;
        return false;
    }
    const int ticks = std::max(0, tr.portal_ticks);
    if (ticks < 79) {
        tr.portal_ticks = ticks + 1;
        return false;
    }
    tr.portal_ticks = 0;
    if (tr.dimension == DimensionKind::OVERWORLD) {
        const float nx = tr.x * 0.125f;
        const float nz = tr.z * 0.125f;
        if (!std::isfinite(nx) || !std::isfinite(nz)) return false;
        tr.dimension = DimensionKind::NETHER;
        tr.x = nx;
        tr.z = nz;
        return true;
    }
    if (tr.dimension == DimensionKind::NETHER) {
        const float nx = tr.x * 8.0f;
        const float nz = tr.z * 8.0f;
        if (!std::isfinite(nx) || !std::isfinite(nz)) return false;
        tr.dimension = DimensionKind::OVERWORLD;
        tr.x = nx;
        tr.z = nz;
        return true;
    }
    return false;
}

inline bool canSleepInDimension(DimensionKind dim) {
    return dim == DimensionKind::OVERWORLD;
}

inline float surfaceSpeedMultiplier(NetherBlock floor_block) {
    return (floor_block == NetherBlock::SOUL_SAND) ? 0.40f : 1.00f;
}

struct PiglinTradeOutcome {
    bool piglin_hostile = false;
    CombatItem reward_item = CombatItem::NONE;
    int reward_count = 0;
};

inline PiglinTradeOutcome evaluatePiglinBarter(const PortalTraveler& tr, CombatItem offered) {
    if (tr.dimension != DimensionKind::NETHER) return {false, CombatItem::NONE, 0};
    if (!tr.wearing_gold_helmet) return {true, CombatItem::NONE, 0};
    if (offered == CombatItem::GOLD_INGOT) {
        return {false, CombatItem::ENDER_PEARL, 2};
    }
    return {false, CombatItem::NONE, 0};
}

}  // namespace chaosvr::mcvr::nether
