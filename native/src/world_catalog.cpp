// SPDX-License-Identifier: MIT
#include "chaosvr/world_catalog.h"

#include <cstring>

namespace chaosvr {

const std::array<WorldDescriptor, WorldCatalog::kOfflineWorldCount>& WorldCatalog::worlds() {
    static constexpr std::array<WorldDescriptor, kOfflineWorldCount> kWorlds = {{
        {"01-caliber-obsidian-cinema", 64000, 120000, false},
        {"02-starlight-observatory", 98000, 180000, false},
        {"03-coral-reef-sanctuary", 142000, 250000, false},
        {"04-emerald-treehouse-canopy", 168000, 260000, false},
        {"05-alpine-aurora-cabin", 118000, 200000, false},
        {"06-dino-valley-overlook", 196000, 300000, false},
        {"07-orbital-station-cupola", 132000, 220000, false},
        {"08-clockwork-toy-workshop", 184000, 280000, false},
        {"09-zen-lantern-courtyard", 92000, 160000, true},
    }};
    return kWorlds;
}

bool WorldCatalog::isWithinBudget(const char* slug, uint32_t measured_tris_per_eye) {
    if (slug == nullptr) return false;
    if (std::strcmp(slug, "voxel-bastion") == 0) {
        return measured_tris_per_eye <= kVoxelBastionMaxTrisPerEye;
    }
    for (const auto& w : worlds()) {
        if (std::strcmp(w.slug, slug) == 0) {
            return measured_tris_per_eye <= w.max_triangles_per_eye;
        }
    }
    return false;
}

}  // namespace chaosvr
