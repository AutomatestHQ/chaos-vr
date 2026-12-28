// SPDX-License-Identifier: MIT
#pragma once

#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>
#include <limits>
#include <string_view>

namespace chaosvr::mcvr {

inline constexpr std::string_view kMojangMandatoryDisclaimer =
    "NOT AN OFFICIAL MINECRAFT PRODUCT. NOT APPROVED BY OR ASSOCIATED WITH MOJANG OR MICROSOFT.";

enum class BlockId : uint8_t {
    AIR = 0,
    STONE = 1,
    GRASS = 2,
    DIRT = 3,
    COBBLESTONE = 4,
    OAK_PLANKS = 5,
    BEDROCK = 7,
    WATER = 8,
    OAK_LOG = 17,
    OAK_LEAVES = 18,
    COAL_ORE = 16,
    IRON_ORE = 15,
    GOLD_ORE = 14,
    DIAMOND_ORE = 56,
    EMERALD_ORE = 129,
    CRAFTING_TABLE = 58,
    FURNACE = 61,
    TORCH = 50,
    CHEST = 54,
    BED = 26,
};

enum class ItemId : uint16_t {
    NONE = 0,
    OAK_LOG = 17,
    OAK_PLANKS = 5,
    STICK = 280,
    COBBLESTONE = 4,
    COAL = 263,
    IRON_ORE = 15,
    IRON_INGOT = 265,
    DIAMOND = 264,
    EMERALD = 388,
    CRAFTING_TABLE = 58,
    FURNACE = 61,
    TORCH = 50,
    BED = 355,
    SHIELD = 442,
    WOODEN_PICKAXE = 270,
    STONE_PICKAXE = 274,
    IRON_PICKAXE = 257,
    DIAMOND_PICKAXE = 278,
    IRON_SWORD = 267,
    BONE = 352,
    RAW_BEEF = 363,
    COOKED_BEEF = 364,
};

// All 16 canonical Official Minecraft main characters & mobs supported via local .cvrmc BYOA UV rigs.
enum class CanonicalMobKind : uint8_t {
    STEVE = 0,
    ALEX = 1,
    CREEPER = 2,
    ZOMBIE = 3,
    SKELETON = 4,
    SPIDER = 5,
    ENDERMAN = 6,
    VILLAGER = 7,
    IRON_GOLEM = 8,
    WOLF_TAMED = 9,
    PIG = 10,
    COW = 11,
    SHEEP = 12,
    CHICKEN = 13,
    PIGLIN = 14,
    ENDER_DRAGON = 15,
};

struct MobRigSpec {
    CanonicalMobKind kind;
    std::string_view byoa_texture_relpath;
    int atlas_w;
    int atlas_h;
    int bone_boxes;
    int max_hp;
    bool hostile_at_night;
};

inline constexpr std::array<MobRigSpec, 16> kCanonical16MobRigs = {{
    {CanonicalMobKind::STEVE,        "assets/minecraft/textures/entity/player/wide/steve.png", 64, 64, 6, 20, false},
    {CanonicalMobKind::ALEX,         "assets/minecraft/textures/entity/player/slim/alex.png",  64, 64, 6, 20, false},
    {CanonicalMobKind::CREEPER,      "assets/minecraft/textures/entity/creeper/creeper.png",   64, 32, 6, 20, true},
    {CanonicalMobKind::ZOMBIE,       "assets/minecraft/textures/entity/zombie/zombie.png",     64, 64, 6, 20, true},
    {CanonicalMobKind::SKELETON,     "assets/minecraft/textures/entity/skeleton/skeleton.png", 64, 32, 6, 20, true},
    {CanonicalMobKind::SPIDER,       "assets/minecraft/textures/entity/spider/spider.png",     64, 32, 11, 16, true},
    {CanonicalMobKind::ENDERMAN,     "assets/minecraft/textures/entity/enderman/enderman.png", 64, 32, 6, 40, true},
    {CanonicalMobKind::VILLAGER,     "assets/minecraft/textures/entity/villager/villager.png", 64, 64, 5, 20, false},
    {CanonicalMobKind::IRON_GOLEM,   "assets/minecraft/textures/entity/iron_golem/iron_golem.png", 128, 128, 6, 100, false},
    {CanonicalMobKind::WOLF_TAMED,   "assets/minecraft/textures/entity/wolf/wolf_tame.png",    64, 32, 7, 20, false},
    {CanonicalMobKind::PIG,          "assets/minecraft/textures/entity/pig/pig.png",           64, 32, 6, 10, false},
    {CanonicalMobKind::COW,          "assets/minecraft/textures/entity/cow/cow.png",           64, 32, 6, 10, false},
    {CanonicalMobKind::SHEEP,        "assets/minecraft/textures/entity/sheep/sheep.png",       64, 32, 6, 8, false},
    {CanonicalMobKind::CHICKEN,      "assets/minecraft/textures/entity/chicken.png",           64, 32, 8, 4, false},
    {CanonicalMobKind::PIGLIN,       "assets/minecraft/textures/entity/piglin/piglin.png",     64, 64, 7, 16, true},
    {CanonicalMobKind::ENDER_DRAGON, "assets/minecraft/textures/entity/enderdragon/dragon.png", 256, 256, 12, 200, true},
}};

struct CraftOutput {
    ItemId item = ItemId::NONE;
    int count = 0;
};

// Clean-room deterministic Survival crafting resolver covering core progression recipes.
inline CraftOutput resolveSurvivalCraft(std::string_view recipe_key) {
    if (recipe_key == "OAK_LOG_1") return {ItemId::OAK_PLANKS, 4};
    if (recipe_key == "OAK_PLANKS_2_VERTICAL") return {ItemId::STICK, 4};
    if (recipe_key == "OAK_PLANKS_2X2") return {ItemId::CRAFTING_TABLE, 1};
    if (recipe_key == "COBBLESTONE_RING_8") return {ItemId::FURNACE, 1};
    if (recipe_key == "COAL_OVER_STICK") return {ItemId::TORCH, 4};
    if (recipe_key == "PLANKS_3_OVER_STICKS_2") return {ItemId::WOODEN_PICKAXE, 1};
    if (recipe_key == "COBBLE_3_OVER_STICKS_2") return {ItemId::STONE_PICKAXE, 1};
    if (recipe_key == "IRON_3_OVER_STICKS_2") return {ItemId::IRON_PICKAXE, 1};
    if (recipe_key == "DIAMOND_3_OVER_STICKS_2") return {ItemId::DIAMOND_PICKAXE, 1};
    if (recipe_key == "IRON_2_OVER_STICK_1") return {ItemId::IRON_SWORD, 1};
    if (recipe_key == "PLANKS_6_IRON_1_SHIELD") return {ItemId::SHIELD, 1};
    if (recipe_key == "WOOL_3_OVER_PLANKS_3") return {ItemId::BED, 1};
    return {ItemId::NONE, 0};
}

inline ItemId resolveFurnaceSmelt(ItemId input_ore_or_food) {
    switch (input_ore_or_food) {
        case ItemId::IRON_ORE: return ItemId::IRON_INGOT;
        case ItemId::RAW_BEEF: return ItemId::COOKED_BEEF;
        default: return ItemId::NONE;
    }
}

struct SurvivalPlayerState {
    float x = 0.5f;
    float y = 65.0f;
    float z = 0.5f;
    float vx = 0.0f;
    float vy = 0.0f;
    float vz = 0.0f;
    int hp = 20;
    int hunger = 20;
    int armor = 0;
    bool on_ground = true;
    bool sneaking = false;
    uint32_t world_tick = 6000;  // 0..23999 (20-min day/night cycle)
};

// Creeper 30-tick (1.5s @ 20 TPS) swell/cancel Survival AI.
struct CreeperFuseState {
    int swell_ticks = 0;
    bool exploded = false;

    void step20Hz(float distance_to_player_m, bool line_of_sight) {
        if (exploded || !std::isfinite(distance_to_player_m) || distance_to_player_m < 0.0f) return;
        if (line_of_sight && distance_to_player_m <= 3.0f) {
            ++swell_ticks;
            if (swell_ticks >= 30) {
                exploded = true;
            }
        } else if (distance_to_player_m > 7.0f || !line_of_sight) {
            swell_ticks = std::max(0, swell_ticks - 1);
        }
    }
};

// Tamed Wolf companion AI (Faris's Survival companion: default warm orange collar RGB [0.976, 0.451, 0.086]).
struct TamedWolfState {
    bool tamed = false;
    bool sitting = false;
    float x = 0.0f;
    float z = 0.0f;
    int hp = 8;
    std::array<float, 3> collar_rgb = {0.976f, 0.451f, 0.086f};

    bool feedBone() {
        tamed = true;
        hp = 20;
        return true;
    }

    void stepFollowPlayer(float player_x, float player_z) {
        if (!tamed || sitting || !std::isfinite(player_x) || !std::isfinite(player_z)) return;
        const float dx = player_x - x;
        const float dz = player_z - z;
        const float dist = std::hypot(dx, dz);
        if (!std::isfinite(dist)) return;
        if (dist >= 12.0f) {
            // Teleport safely beside player outside 12-block leash radius.
            x = player_x - 1.0f;
            z = player_z - 1.0f;
        } else if (dist > 2.5f) {
            x += (dx / dist) * 0.25f;
            z += (dz / dist) * 0.25f;
        }
    }
};

// Steps 1/60s player kinematics with Minecraft sneak ledge-fall protection over a flat platform [0, 1] x [0, 1].
inline void stepPlayerKinematics60Hz(
    SurvivalPlayerState& p,
    float move_x,
    float move_z,
    bool jump_pressed,
    bool platform_only_unit_square = false
) {
    if (!std::isfinite(move_x)) move_x = 0.0f;
    if (!std::isfinite(move_z)) move_z = 0.0f;
    const float mag = std::hypot(move_x, move_z);
    if (mag > 1.0f) {
        move_x /= mag;
        move_z /= mag;
    }
    constexpr float dt = 1.0f / 60.0f;
    constexpr float gravity = -28.0f;
    const float speed = p.sneaking ? 1.3f : 4.317f;

    if (p.on_ground && jump_pressed) {
        p.vy = 8.4f;
        p.on_ground = false;
    }
    float next_x = p.x + move_x * speed * dt;
    float next_z = p.z + move_z * speed * dt;
    if (platform_only_unit_square && p.on_ground && p.sneaking) {
        next_x = std::clamp(next_x, 0.05f, 0.95f);
        next_z = std::clamp(next_z, 0.05f, 0.95f);
    }
    p.x = next_x;
    p.z = next_z;
    const bool over_support = !platform_only_unit_square || (p.x >= 0.0f && p.x <= 1.0f && p.z >= 0.0f && p.z <= 1.0f);
    if (!over_support && p.on_ground) {
        p.on_ground = false;
    }
    if (!p.on_ground) {
        p.vy += gravity * dt;
    }
    const float prev_y = p.y;
    p.y += p.vy * dt;
    const bool can_land = !platform_only_unit_square || (prev_y >= 65.0f && p.vy <= 0.0f);
    if (p.y <= 65.0f && over_support && can_land) {
        p.y = 65.0f;
        p.vy = 0.0f;
        p.on_ground = true;
    }
}

inline bool trySleepInBedToDawn(SurvivalPlayerState& p, bool monsters_nearby) {
    const uint32_t tod = p.world_tick % 24000u;
    const bool is_night = (tod >= 12542u && tod <= 23459u);
    if (!is_night || monsters_nearby || p.world_tick > std::numeric_limits<uint32_t>::max() - 24000u) return false;
    p.world_tick = ((p.world_tick / 24000u) + 1u) * 24000u;
    return true;
}

inline void consumeCookedBeef(SurvivalPlayerState& p) {
    if (p.hp <= 0) return;
    p.hunger = std::min(20, p.hunger + 8);
    if (p.hunger >= 18) {
        p.hp = std::min(20, p.hp + 4);
    }
}

// Counts exposed (non-occluded) quad faces in a 16x16x16 subchunk for mobile VR budget gating.
inline int countVisibleChunkFaces16(const std::array<BlockId, 4096>& blocks) {
    auto at = [&](int x, int y, int z) -> BlockId {
        if (x < 0 || x >= 16 || y < 0 || y >= 16 || z < 0 || z >= 16) return BlockId::AIR;
        return blocks[static_cast<std::size_t>((y * 16 + z) * 16 + x)];
    };
    int faces = 0;
    constexpr int dirs[6][3] = {{1,0,0},{-1,0,0},{0,1,0},{0,-1,0},{0,0,1},{0,0,-1}};
    for (int y = 0; y < 16; ++y) {
        for (int z = 0; z < 16; ++z) {
            for (int x = 0; x < 16; ++x) {
                if (at(x, y, z) == BlockId::AIR) continue;
                for (const auto& d : dirs) {
                    if (at(x + d[0], y + d[1], z + d[2]) == BlockId::AIR) {
                        ++faces;
                    }
                }
            }
        }
    }
    return faces;
}

}  // namespace chaosvr::mcvr
