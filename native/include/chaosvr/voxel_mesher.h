// SPDX-License-Identifier: MIT
#pragma once

#include <array>
#include <cstdint>
#include <vector>

namespace chaosvr {

enum class VoxelKind : uint8_t {
    Air = 0,
    Obsidian = 1,
    TitaniumWall = 2,
    Timber = 3,
    EmeraldBeacon = 4,
    Crystal = 5,
};

struct VoxelQuad {
    int x = 0;
    int y = 0;
    int z = 0;
    int w = 1;
    int h = 1;
    uint8_t face = 0;  // 0..5 (+/-X, +/-Y, +/-Z)
    VoxelKind kind = VoxelKind::Obsidian;
    std::array<uint8_t, 4> vertex_ao{3, 3, 3, 3};  // Baked 4-level vertex AO (0..3)
};

struct VoxelMeshStats {
    size_t naive_quads = 0;
    size_t greedy_quads = 0;
    size_t triangles = 0;

    double reductionRatio() const {
        if (naive_quads == 0) return 0.0;
        return 1.0 - static_cast<double>(greedy_quads) / static_cast<double>(naive_quads);
    }
};

// Clean-room 16x16x16 voxel chunk with neighbor face culling, greedy meshing & baked AO.
class VoxelChunk {
public:
    static constexpr int kSize = 16;

    VoxelKind get(int x, int y, int z) const;
    void set(int x, int y, int z, VoxelKind kind);

    std::vector<VoxelQuad> buildGreedyMesh(VoxelMeshStats& stats) const;

    // Emerald point-light attenuation approximation (zero dynamic shadow maps).
    static float emeraldLightAt(float dist_m);

private:
    std::array<VoxelKind, kSize * kSize * kSize> voxels_{};
    bool isOpaque(int x, int y, int z) const;
    uint8_t computeVertexAo(bool side1, bool side2, bool corner) const;
};

}  // namespace chaosvr
