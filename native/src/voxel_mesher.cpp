// SPDX-License-Identifier: MIT
#include "chaosvr/voxel_mesher.h"

#include <algorithm>
#include <cmath>

namespace chaosvr {

VoxelKind VoxelChunk::get(int x, int y, int z) const {
    if (x < 0 || x >= kSize || y < 0 || y >= kSize || z < 0 || z >= kSize) {
        return VoxelKind::Air;
    }
    return voxels_[static_cast<size_t>((z * kSize + y) * kSize + x)];
}

void VoxelChunk::set(int x, int y, int z, VoxelKind kind) {
    if (x < 0 || x >= kSize || y < 0 || y >= kSize || z < 0 || z >= kSize) {
        return;
    }
    voxels_[static_cast<size_t>((z * kSize + y) * kSize + x)] = kind;
}

bool VoxelChunk::isOpaque(int x, int y, int z) const {
    return get(x, y, z) != VoxelKind::Air;
}

uint8_t VoxelChunk::computeVertexAo(bool side1, bool side2, bool corner) const {
    if (side1 && side2) return 0;
    return static_cast<uint8_t>(3 - (side1 ? 1 : 0) - (side2 ? 1 : 0) - (corner ? 1 : 0));
}

float VoxelChunk::emeraldLightAt(float dist_m) {
    const float d = std::max(0.0f, dist_m);
    return 1.0f / (1.0f + 0.18f * d + 0.08f * d * d);
}

std::vector<VoxelQuad> VoxelChunk::buildGreedyMesh(VoxelMeshStats& stats) const {
    stats = VoxelMeshStats{};
    std::vector<VoxelQuad> quads;

    // Count naive exposed cube faces across 16x16x16 (for >=60% reduction verification).
    for (int z = 0; z < kSize; ++z) {
        for (int y = 0; y < kSize; ++y) {
            for (int x = 0; x < kSize; ++x) {
                if (get(x, y, z) == VoxelKind::Air) continue;
                stats.naive_quads += 6;
            }
        }
    }

    struct MaskCell {
        bool valid = false;
        VoxelKind kind = VoxelKind::Air;
        std::array<uint8_t, 4> ao{3, 3, 3, 3};
        bool operator==(const MaskCell& o) const {
            return valid == o.valid && kind == o.kind && ao == o.ao;
        }
    };

    // Sweep each of the 3 axes, both directions (6 face orientations).
    for (int axis = 0; axis < 3; ++axis) {
        const int u_axis = (axis + 1) % 3;
        const int v_axis = (axis + 2) % 3;

        for (int dir = -1; dir <= 1; dir += 2) {
            const uint8_t face_id = static_cast<uint8_t>(axis * 2 + (dir > 0 ? 0 : 1));
            std::array<MaskCell, kSize * kSize> mask{};

            for (int d = 0; d < kSize; ++d) {
                mask.fill(MaskCell{});
                for (int v = 0; v < kSize; ++v) {
                    for (int u = 0; u < kSize; ++u) {
                        int p[3] = {0, 0, 0};
                        p[axis] = d;
                        p[u_axis] = u;
                        p[v_axis] = v;
                        const VoxelKind k = get(p[0], p[1], p[2]);
                        if (k == VoxelKind::Air) continue;

                        int n[3] = {p[0], p[1], p[2]};
                        n[axis] += dir;
                        if (isOpaque(n[0], n[1], n[2])) continue;

                        auto sample = [&](int du, int dv) -> bool {
                            int s[3] = {n[0], n[1], n[2]};
                            s[u_axis] += du;
                            s[v_axis] += dv;
                            return isOpaque(s[0], s[1], s[2]);
                        };

                        MaskCell cell;
                        cell.valid = true;
                        cell.kind = k;
                        cell.ao = {
                            computeVertexAo(sample(-1, 0), sample(0, -1), sample(-1, -1)),
                            computeVertexAo(sample(1, 0), sample(0, -1), sample(1, -1)),
                            computeVertexAo(sample(1, 0), sample(0, 1), sample(1, 1)),
                            computeVertexAo(sample(-1, 0), sample(0, 1), sample(-1, 1)),
                        };
                        mask[static_cast<size_t>(v * kSize + u)] = cell;
                    }
                }

                // Greedy rectangle merge over the 16x16 slice mask.
                for (int v = 0; v < kSize; ++v) {
                    for (int u = 0; u < kSize;) {
                        const MaskCell& cur = mask[static_cast<size_t>(v * kSize + u)];
                        if (!cur.valid) {
                            ++u;
                            continue;
                        }
                        int w = 1;
                        while (u + w < kSize && mask[static_cast<size_t>(v * kSize + (u + w))] == cur) {
                            ++w;
                        }
                        int h = 1;
                        bool done = false;
                        while (v + h < kSize && !done) {
                            for (int k = 0; k < w; ++k) {
                                if (!(mask[static_cast<size_t>((v + h) * kSize + (u + k))] == cur)) {
                                    done = true;
                                    break;
                                }
                            }
                            if (!done) ++h;
                        }

                        int p[3] = {0, 0, 0};
                        p[axis] = d;
                        p[u_axis] = u;
                        p[v_axis] = v;
                        VoxelQuad q;
                        q.x = p[0];
                        q.y = p[1];
                        q.z = p[2];
                        q.w = w;
                        q.h = h;
                        q.face = face_id;
                        q.kind = cur.kind;
                        q.vertex_ao = cur.ao;
                        quads.push_back(q);

                        for (int dy = 0; dy < h; ++dy) {
                            for (int dx = 0; dx < w; ++dx) {
                                mask[static_cast<size_t>((v + dy) * kSize + (u + dx))].valid = false;
                            }
                        }
                        u += w;
                    }
                }
            }
        }
    }

    stats.greedy_quads = quads.size();
    stats.triangles = quads.size() * 2;
    return quads;
}

}  // namespace chaosvr
