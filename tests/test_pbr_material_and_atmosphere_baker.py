# SPDX-License-Identifier: MIT
"""Unit tests for pbr_material_and_atmosphere_baker and C++20 GLES 3.2 header."""
from __future__ import annotations

import importlib.util
import math
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

_ROOT = Path(__file__).resolve().parents[1]
_MOD_PATH = _ROOT / "tools/rog-baker/chaos_vr_baker/pbr_material_and_atmosphere_baker.py"
_HDR_PATH = _ROOT / "native/include/pbr_gles32_realism_pipeline.hpp"
_SPEC = importlib.util.spec_from_file_location("pbr_material_and_atmosphere_baker", _MOD_PATH)
assert _SPEC and _SPEC.loader
baker = importlib.util.module_from_spec(_SPEC)
_SPEC.loader.exec_module(baker)


class TestPbrMaterialAndAtmosphereBaker(unittest.TestCase):
    def test_twelve_primitives_exact(self) -> None:
        self.assertEqual(len(baker.PBR_PRIMITIVES), 12)

    def test_bake_orm_tile_deterministic_and_clamped(self) -> None:
        a = baker.bake_pbr_orm_tile(size=16, seed=42)
        b = baker.bake_pbr_orm_tile(size=16, seed=42)
        c = baker.bake_pbr_orm_tile(size=16, seed=99)
        self.assertEqual(a["sha256"], b["sha256"])
        self.assertNotEqual(a["sha256"], c["sha256"])
        self.assertEqual(a["colorspace"], "NoColorSpace")
        self.assertEqual(a["channel_layout"], "ORM")
        self.assertEqual(a["byte_length"], 16 * 16 * 3)
        self.assertEqual(a["min_perceptual_roughness"], 0.045)
        small = baker.bake_pbr_orm_tile(size=2, seed=7, metallic=-0.5)
        self.assertEqual(small["size"], 4)
        self.assertEqual(small["byte_length"], 4 * 4 * 3)
        large = baker.bake_pbr_orm_tile(size=256, seed=10**20_000, metallic=1.5)
        self.assertEqual(large["size"], 128)
        self.assertEqual(large["byte_length"], 128 * 128 * 3)

    def test_spdx_gate_blocks_copyleft_compound_and_obfuscated(self) -> None:
        blocked = (
            "GPL-3.0-or-later",
            "AGPL-3.0-only",
            "LGPL-2.1-only",
            "CC-BY-SA-4.0",
            "CC-BY-NC-4.0",
            "CC-BY-ND-4.0",
            "NOASSERTION",
            "NONE",
            "UNKNOWN",
            "SSPL-1.0",
            "MPL-2.0",
            "EPL-2.0",
            "CDDL-1.0",
            "EUPL-1.2",
            "BUSL-1.1",
            "PROPRIETARY",
            "BLENDER_DERIVATIVE_PROVENANCE_TAINT",
            "BLENDER-TAINT",
            "UE_CUSTOM_EULA",
            "MIT OR GPL-3.0-only",
            "Apache-2.0 AND CC-BY-SA-4.0",
            "(MIT OR CC-BY-ND-4.0)",
            "CC0-1.0 AND NOASSERTION",
            "MIT+GPL-2.0-only",
            "Apache-2.0/NONE",
            "\uff27\uff30\uff2c-3.0-only",
            "G\u200bPL-3.0-only",
            "CC\u2011BY\u2011ND\u20114.0",
            "CC\u2212BY\u2212SA\u22124.0",
            "NO\u00adASSERTION",
            "MIT\u200bOR\u200bGPL-3.0-only",
            "DocumentRef-foo:LicenseRef-MPL-2.0",
            "CUSTOM-CDDL-1.0",
            "CUSTOM-EUPL-1.2",
            "CUSTOM-UNKNOWN",
            "CUSTOM-NONE",
            "MIT OR DocumentRef-x:LicenseRef-MPL-2.0",
            "UE CUSTOM EULA",
            "BLENDER TAINT",
            "BLENDER DERIVATIVE PROVENANCE TAINT",
            "CC BY SA 4.0",
            "CC BY NC 4.0",
            "CC BY ND 4.0",
            "UE\u200bCUSTOM\u200bEULA",
            "CC_BY SA 4.0",
        )
        for lic in blocked:
            with self.subTest(spdx=lic):
                with self.assertRaisesRegex(ValueError, "SPDX_BLOCKED"):
                    baker.bake_pbr_orm_tile(spdx_license=lic)
        for invalid in ("", "   ", "\u200b", None, 123, True):
            with self.subTest(invalid=invalid):
                with self.assertRaisesRegex(ValueError, "SPDX_REQUIRED"):
                    baker.assert_permissive_spdx(invalid)  # type: ignore[arg-type]
        with self.assertRaisesRegex(ValueError, "SPDX_TOO_LONG"):
            baker.assert_permissive_spdx("MIT " * 200)
        for allowed in (
            "CC0-1.0",
            "MIT",
            "Apache-2.0",
            "CC-BY-4.0",
            "BSD-3-Clause",
            "MIT OR Apache-2.0",
            "CC0-1.0 AND MIT",
            "SIMPLE",
            "NONEMPTY",
            "REPLACE",
        ):
            self.assertTrue(baker.assert_permissive_spdx(allowed))

    def test_numeric_and_bounded_config_guards(self) -> None:
        for bad_val in (float("nan"), float("inf"), float("-inf"), True, False, "1.0"):
            with self.assertRaises(ValueError):
                baker.value_noise_2d(bad_val, 0.0, 1)  # type: ignore[arg-type]
            with self.assertRaises(ValueError):
                baker.fbm_2d(0.0, bad_val, 1)  # type: ignore[arg-type]
            with self.assertRaises(ValueError):
                baker.bake_pbr_orm_tile(metallic=bad_val)  # type: ignore[arg-type]
        for bad_int in (True, False, 4.5, "4", 0, -1):
            with self.assertRaises(ValueError):
                baker.bake_pbr_orm_tile(size=bad_int)  # type: ignore[arg-type]
            with self.assertRaises(ValueError):
                baker.fbm_2d(0.0, 0.0, 1, octaves=bad_int)  # type: ignore[arg-type]
        for bad_seed in (True, False, 1.5, "1"):
            with self.assertRaises(ValueError):
                baker.bake_pbr_orm_tile(seed=bad_seed)  # type: ignore[arg-type]
        with self.assertRaisesRegex(ValueError, "NON_FINITE_NOISE_COORD"):
            baker.fbm_2d(1e308, 0.0, 1, octaves=4)
        self.assertGreaterEqual(baker.fbm_2d(1.25, 2.5, 7, octaves=16), 0.0)
        self.assertLessEqual(baker.fbm_2d(1.25, 2.5, 7, octaves=16), 1.0)

        with self.assertRaisesRegex(ValueError, "INVALID_CONFIG"):
            baker.compile_gles32_uniform_preset([])  # type: ignore[arg-type]
        with self.assertRaisesRegex(ValueError, "CONFIG_TOO_LARGE"):
            baker.compile_gles32_uniform_preset({f"k{i}": i for i in range(65)})

    def test_gles32_preset_defaults_and_wcag_clamp(self) -> None:
        preset = baker.compile_gles32_uniform_preset({"bloom_pulse_hz": 2.0, "tone_mapper": "AgX"})
        self.assertEqual(preset["mediump_flt_max"], 65504.0)
        self.assertEqual(preset["planar_reflections_cap"], 1)
        self.assertEqual(preset["fog_mode"], "analytical_height_exp_fog")
        self.assertEqual(preset["agx_ev_range"], [-12.47393, 4.026069])
        aces = baker.compile_gles32_uniform_preset({"bloom_pulse_hz": 3.0, "tone_mapper": "ACES_Hill"})
        self.assertIsNone(aces["agx_ev_range"])
        neg_zero = baker.compile_gles32_uniform_preset({"bloom_pulse_hz": -0.0})
        self.assertEqual(neg_zero["bloom_pulse_hz"], 0.0)
        self.assertGreater(math.copysign(1.0, neg_zero["bloom_pulse_hz"]), 0.0)
        huge_str = "x" * 100_000
        short = baker._short_repr(huge_str)
        self.assertEqual(len(short), 35)
        self.assertTrue(short.endswith("..."))
        self.assertEqual(len(baker._short_repr("\n" * 100_000)), 35)
        self.assertEqual(baker._short_repr("ok"), "'ok'")
        with self.assertRaisesRegex(ValueError, "WCAG_BLOOM_FLASH_EXCEEDED"):
            baker.compile_gles32_uniform_preset({"bloom_pulse_hz": 4.0})
        for bad_hz in (float("nan"), float("inf"), float("-inf"), -0.1, True, "2.0"):
            with self.assertRaisesRegex(ValueError, "INVALID_BLOOM_PULSE_HZ"):
                baker.compile_gles32_uniform_preset({"bloom_pulse_hz": bad_hz})
        for bad_spdx in ("", None, 123, "MIT AND GPL-3.0-only"):
            with self.assertRaises(ValueError):
                baker.compile_gles32_uniform_preset({"spdx_license": bad_spdx})
        for bad_tm in ("", None, 123, "Reinhard"):
            with self.assertRaisesRegex(ValueError, "UNSUPPORTED_TONE_MAPPER"):
                baker.compile_gles32_uniform_preset({"tone_mapper": bad_tm})

    def test_cpp20_header_compiles_and_passes_fp16_invariants(self) -> None:
        gpp = shutil.which("g++")
        if gpp is None:
            self.skipTest("g++ unavailable")
        src = f"""
#include <cassert>
#include <cmath>
#include <limits>
#include "{_HDR_PATH}"
int main() {{
    using namespace chaos_vr::pbr;
    constexpr float kNaN = std::numeric_limits<float>::quiet_NaN();
    constexpr float kInf = std::numeric_limits<float>::infinity();

    for (int i = 0; i <= 1000; ++i) {{
        const float ndh = static_cast<float>(i) / 1000.0f;
        const float cross_sq = std::max(0.0f, 1.0f - ndh * ndh);
        const float d = d_ggx_lagrange_fp16(ndh, cross_sq, kMinPerceptualRoughness);
        assert(std::isfinite(d) && d >= 0.0f && d <= kMediumpFltMax);
    }}
    assert(std::isfinite(d_ggx_lagrange_fp16(1.0f, 0.0f, 0.0f)));
    assert(d_ggx_lagrange_fp16(1.0f, 0.0f, 0.0f) <= kMediumpFltMax);
    assert(d_ggx_lagrange_fp16(kNaN, kNaN, kNaN) == 0.0f);
    assert(d_ggx_lagrange_fp16(kInf, kInf, kInf) == 0.0f);

    assert(v_smith_ggx_correlated_fp16(0.0f, 0.0f, 0.0f) <= kMediumpFltMax);
    assert(std::isfinite(v_smith_ggx_correlated_fp16(1.5f, 1.5f, 2.0f)));
    assert(v_smith_ggx_correlated_fp16(kNaN, kInf, kNaN) == 0.0f);

    auto f = schlick_fresnel(0.0f, {{0.04f, 0.04f, 0.04f}});
    assert(std::fabs(f.x - 1.0f) < 1e-5f);
    auto f_nan = schlick_fresnel(kNaN, {{kNaN, kInf, -1.0f}});
    assert(std::isfinite(f_nan.x) && std::isfinite(f_nan.y) && std::isfinite(f_nan.z));

    assert(std::fabs(voxel_ao_4corner(1.0f, 1.0f, 0.0f) - 0.25f) < 1e-5f);
    assert(std::isfinite(voxel_ao_4corner(kNaN, kInf, -1.0f)));
    auto mb = multibounce_ao(kNaN, {{kInf, kNaN, 2.0f}});
    assert(std::isfinite(mb.x) && mb.x >= 0.0f && mb.x <= 1.0f);

    assert(clamp_bloom_pulse_hz(10.0f) == 3.0f);
    assert(clamp_bloom_pulse_hz(kNaN) == 0.0f);
    assert(clamp_bloom_pulse_hz(kInf) == 0.0f);
    assert(clamp_bloom_pulse_hz(-kInf) == 0.0f);

    auto aces = tone_map_aces_hill({{1.0f, 0.5f, 0.25f}});
    auto aces_ext = tone_map_aces_hill({{kNaN, kInf, 1e30f}});
    auto agx = tone_map_agx({{1.0f, 0.5f, 0.25f}});
    auto agx_ext = tone_map_agx({{kNaN, kInf, -1.0f}});
    assert(aces.x >= 0.0f && aces.x <= 1.0f);
    assert(aces_ext.x == 0.0f && aces_ext.y == 1.0f && aces_ext.z == 1.0f);
    assert(agx.x >= 0.0f && agx.x <= 1.0f);
    assert(std::isfinite(agx_ext.x) && std::isfinite(agx_ext.y) && std::isfinite(agx_ext.z));
    assert(std::isfinite(agx_sigmoid(100.0f)) && agx_sigmoid(kNaN) == 0.0f);

    assert(analytical_height_fog(100.0f, 0.0f, 0.02f, 0.1f) > 0.5f);
    assert(analytical_height_fog(kInf, kInf, 0.0f, 0.0f) == 0.0f);
    assert(wrap_subsurface_scattering(0.0f, 0.5f, 0.2f) > 0.0f);
    assert(std::isfinite(wrap_subsurface_scattering(kNaN, kInf, kNaN)));
    assert(water_caustics_dual_wave(1.0f, 2.0f, 0.5f, 1.0f, 0.5f) >= 0.0f);
    assert(std::isfinite(water_caustics_dual_wave(kInf, kNaN, kInf, kNaN, kNaN)));
    return 0;
}}
"""
        with tempfile.TemporaryDirectory() as td:
            cpp = Path(td) / "t.cpp"
            exe = Path(td) / "t"
            cpp.write_text(src, encoding="utf-8")
            r1 = subprocess.run(
                [gpp, "-std=c++20", "-Wall", "-Wextra", "-Wpedantic", "-Werror", str(cpp), "-o", str(exe)],
                capture_output=True,
                text=True,
                check=False,
            )
            self.assertEqual(r1.returncode, 0, r1.stderr)
            r2 = subprocess.run([str(exe)], capture_output=True, text=True, check=False)
            self.assertEqual(r2.returncode, 0, r2.stderr)

    def test_no_brand_bleed_or_device_pii(self) -> None:
        for path in (_MOD_PATH, _HDR_PATH):
            text = path.read_text(encoding="utf-8").lower()
            self.assertNotIn("#00" + "5596", text)
            self.assertNotIn("s" + "25", text)


if __name__ == "__main__":
    unittest.main()
