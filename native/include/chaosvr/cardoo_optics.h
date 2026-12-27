// SPDX-License-Identifier: MIT
#pragma once

#include <cstdint>
#include <string>
#include <vector>

namespace chaosvr {

struct LensProfile {
    std::string id = "cardoo-vr-max-40mm";
    float lens_diameter_mm = 40.0f;
    float screen_to_lens_mm = 42.0f;
    float tray_to_bottom_mm = 4.0f;
    float k1 = 0.22f;
    float k2 = 0.10f;
    float chroma_r = 0.992f;
    float chroma_g = 1.000f;
    float chroma_b = 1.011f;
    float fov_half_deg = 48.0f;
};

struct DistortionVertex {
    float pos_x = 0.0f;
    float pos_y = 0.0f;
    float uv_r_x = 0.0f;
    float uv_r_y = 0.0f;
    float uv_g_x = 0.0f;
    float uv_g_y = 0.0f;
    float uv_b_x = 0.0f;
    float uv_b_y = 0.0f;
    float scanline_t = 0.0f;  // 0 = top scanline, 1 = bottom scanline (rolling-shutter ATW)
};

struct EyeDistortionMesh {
    int cells_x = 64;
    int cells_y = 64;
    std::vector<DistortionVertex> vertices;
    std::vector<uint32_t> indices;

    size_t triangleCount() const { return indices.size() / 3; }
};

class CardooOptics {
public:
    static LensProfile defaultCardooVrMax40mm() { return LensProfile{}; }

    // Brown-Conrady inverse mapping: r_d = r_u * (1 + k1*r_u^2 + k2*r_u^4)
    static float distortRadius(float r_u, float k1, float k2);

    // Generates 64x64 cells (65x65 vertices, 8,192 triangles) per eye.
    static EyeDistortionMesh buildEyeMesh(const LensProfile& profile,
                                          bool is_right_eye,
                                          int cells = 64);

    static std::string toJson(const LensProfile& profile);
    static bool fromJson(const std::string& json, LensProfile& out);
};

}  // namespace chaosvr
