// SPDX-License-Identifier: MIT
#include "chaosvr/cardoo_optics.h"

#include <algorithm>
#include <cmath>
#include <cstdio>
#include <cstdlib>

namespace chaosvr {

namespace {

bool extractFloat(const std::string& json, const char* key, float& out) {
    const std::string pat = std::string("\"") + key + "\"";
    const size_t pos = json.find(pat);
    if (pos == std::string::npos) {
        return false;
    }
    const size_t colon = json.find(':', pos + pat.size());
    if (colon == std::string::npos) {
        return false;
    }
    char* end = nullptr;
    const float v = std::strtof(json.c_str() + colon + 1, &end);
    if (end == json.c_str() + colon + 1 || !std::isfinite(v)) {
        return false;
    }
    out = v;
    return true;
}

bool extractString(const std::string& json, const char* key, std::string& out) {
    const std::string pat = std::string("\"") + key + "\"";
    const size_t pos = json.find(pat);
    if (pos == std::string::npos) {
        return false;
    }
    const size_t colon = json.find(':', pos + pat.size());
    if (colon == std::string::npos) {
        return false;
    }
    const size_t q1 = json.find('"', colon + 1);
    if (q1 == std::string::npos) {
        return false;
    }
    const size_t q2 = json.find('"', q1 + 1);
    if (q2 == std::string::npos) {
        return false;
    }
    out = json.substr(q1 + 1, q2 - q1 - 1);
    return !out.empty();
}

}  // namespace

float CardooOptics::distortRadius(float r_u, float k1, float k2) {
    const float r2 = r_u * r_u;
    return r_u * (1.0f + k1 * r2 + k2 * r2 * r2);
}

EyeDistortionMesh CardooOptics::buildEyeMesh(const LensProfile& profile,
                                             bool is_right_eye,
                                             int cells) {
    EyeDistortionMesh mesh;
    const int n = std::max(8, cells);
    mesh.cells_x = n;
    mesh.cells_y = n;
    const int stride = n + 1;
    mesh.vertices.reserve(static_cast<size_t>(stride) * static_cast<size_t>(stride));
    mesh.indices.reserve(static_cast<size_t>(n) * static_cast<size_t>(n) * 6);

    const float x_offset = is_right_eye ? 0.5f : -0.5f;
    for (int row = 0; row <= n; ++row) {
        const float v = static_cast<float>(row) / static_cast<float>(n);
        const float ndc_y = 1.0f - 2.0f * v;
        for (int col = 0; col <= n; ++col) {
            const float u = static_cast<float>(col) / static_cast<float>(n);
            const float local_x = -1.0f + 2.0f * u;
            const float r_u = std::sqrt(local_x * local_x + ndc_y * ndc_y);
            const float factor = (r_u > 1e-6f) ? (distortRadius(r_u, profile.k1, profile.k2) / r_u) : 1.0f;

            DistortionVertex vert;
            vert.pos_x = x_offset + 0.5f * local_x;
            vert.pos_y = ndc_y;
            vert.uv_r_x = 0.5f + 0.5f * local_x * factor * profile.chroma_r;
            vert.uv_r_y = 0.5f - 0.5f * ndc_y * factor * profile.chroma_r;
            vert.uv_g_x = 0.5f + 0.5f * local_x * factor * profile.chroma_g;
            vert.uv_g_y = 0.5f - 0.5f * ndc_y * factor * profile.chroma_g;
            vert.uv_b_x = 0.5f + 0.5f * local_x * factor * profile.chroma_b;
            vert.uv_b_y = 0.5f - 0.5f * ndc_y * factor * profile.chroma_b;
            vert.scanline_t = v;
            mesh.vertices.push_back(vert);
        }
    }

    for (int row = 0; row < n; ++row) {
        for (int col = 0; col < n; ++col) {
            const uint32_t i0 = static_cast<uint32_t>(row * stride + col);
            const uint32_t i1 = i0 + 1;
            const uint32_t i2 = i0 + static_cast<uint32_t>(stride);
            const uint32_t i3 = i2 + 1;
            mesh.indices.push_back(i0);
            mesh.indices.push_back(i2);
            mesh.indices.push_back(i1);
            mesh.indices.push_back(i1);
            mesh.indices.push_back(i2);
            mesh.indices.push_back(i3);
        }
    }
    return mesh;
}

std::string CardooOptics::toJson(const LensProfile& p) {
    char buf[512];
    std::snprintf(
        buf, sizeof(buf),
        "{\"id\":\"%s\",\"lens_diameter_mm\":%.3f,\"screen_to_lens_mm\":%.3f,"
        "\"tray_to_bottom_mm\":%.3f,\"k1\":%.5f,\"k2\":%.5f,"
        "\"chroma_r\":%.5f,\"chroma_g\":%.5f,\"chroma_b\":%.5f,\"fov_half_deg\":%.3f}",
        p.id.c_str(), p.lens_diameter_mm, p.screen_to_lens_mm, p.tray_to_bottom_mm,
        p.k1, p.k2, p.chroma_r, p.chroma_g, p.chroma_b, p.fov_half_deg);
    return std::string(buf);
}

bool CardooOptics::fromJson(const std::string& json, LensProfile& out) {
    LensProfile p;
    if (!extractString(json, "id", p.id)) return false;
    if (!extractFloat(json, "lens_diameter_mm", p.lens_diameter_mm)) return false;
    if (!extractFloat(json, "screen_to_lens_mm", p.screen_to_lens_mm)) return false;
    if (!extractFloat(json, "tray_to_bottom_mm", p.tray_to_bottom_mm)) return false;
    if (!extractFloat(json, "k1", p.k1)) return false;
    if (!extractFloat(json, "k2", p.k2)) return false;
    if (!extractFloat(json, "chroma_r", p.chroma_r)) return false;
    if (!extractFloat(json, "chroma_g", p.chroma_g)) return false;
    if (!extractFloat(json, "chroma_b", p.chroma_b)) return false;
    if (!extractFloat(json, "fov_half_deg", p.fov_half_deg)) return false;
    if (p.lens_diameter_mm <= 0.0f || p.screen_to_lens_mm <= 0.0f) return false;
    out = p;
    return true;
}

}  // namespace chaosvr
