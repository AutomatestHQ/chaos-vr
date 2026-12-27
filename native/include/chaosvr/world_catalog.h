// SPDX-License-Identifier: MIT
#pragma once

#include <array>
#include <cstddef>
#include <cstdint>

namespace chaosvr {

struct WorldDescriptor {
    const char* slug;
    uint32_t target_triangles_per_eye;
    uint32_t max_triangles_per_eye;
    bool is_rest_sanctuary;
};

class WorldCatalog {
public:
    static constexpr size_t kOfflineWorldCount = 9;
    static constexpr uint32_t kVoxelBastionMaxTrisPerEye = 400000;

    static const std::array<WorldDescriptor, kOfflineWorldCount>& worlds();
    static bool isWithinBudget(const char* slug, uint32_t measured_tris_per_eye);
    static const char* defaultFallbackSlug() { return "01-caliber-obsidian-cinema"; }
    static const char* restSanctuarySlug() { return "09-zen-lantern-courtyard"; }
};

}  // namespace chaosvr
