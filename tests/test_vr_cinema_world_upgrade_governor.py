# SPDX-License-Identifier: MIT
"""Unit tests for the 10-stage progressive VR world upgrade compiler and governor."""
from __future__ import annotations

import math
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "tools" / "rog-baker"))
from chaos_vr_baker import vr_cinema_world_upgrade_governor as gov


def _valid_scene() -> dict:
    return {
        "independent_eye_auto_exposure": False,
        "monocular_ssr_water_uv": False,
        "uncoupled_eye_bloom": False,
        "stereo_disparity_deg": 0.9,
        "world_space_shoreline_foam_sdf": True,
        "shared_stereo_exposure_buffer": True,
        "horizon_roll_deg": 0.0,
        "beam_rpm": 12.0,
        "beams_per_rev": 2,
        "specular_flash_hz": 1.5,
    }


def _valid_assets() -> list[dict]:
    return [
        {
            "id": "lighthouse_cliff",
            "source_repo": "Auburn/FastNoise2",
            "spdx": "MIT",
            "ext_meshopt_compression_version": 0,
            "quadric_error": 0.0006,
            "displacement_bounds": [-8.0, 24.5],
        },
        {
            "id": "tower_stone_pbr",
            "source_repo": "RodZill4/material-maker",
            "spdx": "MIT",
            "license_mask": 0,
            "ext_meshopt_compression_version": 0,
            "quadric_error": 0.0009,
        },
    ]


def _stage_deltas(heavy_optional: bool = False) -> dict[str, dict]:
    return {
        "01_noise_displacement": {"frame_ms": 1.1, "tris_per_eye": 6000, "draw_calls_per_eye": 4, "shader_instructions": 48, "vram_mib": 64},
        "02_procedural_modeling": {"frame_ms": 1.4, "tris_per_eye": 10000, "draw_calls_per_eye": 10, "shader_instructions": 64, "vram_mib": 96},
        "03_instanced_foliage": {"frame_ms": 1.6, "tris_per_eye": 9000, "draw_calls_per_eye": 8, "shader_instructions": 72, "vram_mib": 80},
        "04_pbr_materials": {"frame_ms": 1.8, "tris_per_eye": 4000, "draw_calls_per_eye": 10, "shader_instructions": 112, "vram_mib": 140},
        "05_shadow_mapping": {"frame_ms": 2.0, "tris_per_eye": 2000, "draw_calls_per_eye": 6, "shader_instructions": 128, "vram_mib": 128},
        "06_water_shader": {"frame_ms": 1.9, "tris_per_eye": 3000, "draw_calls_per_eye": 4, "shader_instructions": 148, "vram_mib": 96},
        "07_volumetric_lighting": {"frame_ms": 8.5 if heavy_optional else 1.2, "tris_per_eye": 1000, "draw_calls_per_eye": 3, "shader_instructions": 168, "vram_mib": 64},
        "08_atmospheric_particles": {"frame_ms": 0.9, "alive_particles": 2048 if heavy_optional else 256, "draw_calls_per_eye": 2, "shader_instructions": 160, "vram_mib": 32},
        "09_post_processing_bloom": {"frame_ms": 0.8, "draw_calls_per_eye": 2, "shader_instructions": 176, "vram_mib": 32},
        "10_aces_filmic_grade": {"frame_ms": 0.6, "draw_calls_per_eye": 1, "shader_instructions": 180, "vram_mib": 16},
    }


class TestVrCinemaWorldUpgradeGovernor(unittest.TestCase):
    def test_mobile_cardoo_nominal_compile_and_ca_prewarp(self) -> None:
        res = gov.compile_progressive_vr_world(
            "mobile_cardoo_60hz", _stage_deltas(False), _valid_scene(), _valid_assets()
        )
        self.assertTrue(res["ok"])
        self.assertEqual(res["cardoo_ca_prewarp_mm"], 40)
        self.assertEqual(len(res["applied_stages"]), 10)
        self.assertEqual(res["clamped_stages"], [])

    def test_mobile_cardoo_gracefully_clamps_heavy_stages_7_8(self) -> None:
        res = gov.compile_progressive_vr_world(
            "mobile_cardoo_60hz", _stage_deltas(True), _valid_scene(), _valid_assets()
        )
        self.assertTrue(res["ok"])
        self.assertIn("07_volumetric_lighting", res["clamped_stages"])
        self.assertIn("08_atmospheric_particles", res["clamped_stages"])
        self.assertLessEqual(res["totals"]["frame_ms"], 16.67)
        self.assertLessEqual(res["totals"]["alive_particles"], 512)

    def test_rog_pcvr_90hz_enforces_strict_no_clamp_budget(self) -> None:
        res = gov.compile_progressive_vr_world(
            "rog_pcvr_90hz", _stage_deltas(True), _valid_scene(), _valid_assets()
        )
        self.assertFalse(res["ok"])
        self.assertTrue(any(e.startswith("frame_ms_exceeded:") for e in res["errors"]))
        self.assertEqual(res["clamped_stages"], [])

    def test_rog_pcvr_90hz_vram_ceiling(self) -> None:
        deltas = _stage_deltas(False)
        deltas["04_pbr_materials"]["vram_mib"] = 4500
        res = gov.compile_progressive_vr_world(
            "rog_pcvr_90hz", deltas, _valid_scene(), _valid_assets()
        )
        self.assertFalse(res["ok"])
        self.assertTrue(any(e.startswith("vram_exceeded:") for e in res["errors"]))

    def test_rejects_eye_divergent_post_fx(self) -> None:
        scene = _valid_scene()
        scene["independent_eye_auto_exposure"] = True
        scene["monocular_ssr_water_uv"] = True
        scene["uncoupled_eye_bloom"] = True
        res = gov.validate_stereo_and_comfort_invariants(scene)
        self.assertFalse(res["ok"])
        self.assertIn("eye_divergent_fx:independent_eye_auto_exposure", res["errors"])
        self.assertIn("eye_divergent_fx:monocular_ssr_water_uv", res["errors"])
        self.assertIn("eye_divergent_fx:uncoupled_eye_bloom", res["errors"])

    def test_rejects_stereo_disparity_and_horizon_roll_violations(self) -> None:
        scene = _valid_scene()
        scene["stereo_disparity_deg"] = 2.1
        scene["horizon_roll_deg"] = 0.5
        scene["world_space_shoreline_foam_sdf"] = False
        scene["shared_stereo_exposure_buffer"] = False
        res = gov.validate_stereo_and_comfort_invariants(scene)
        self.assertFalse(res["ok"])
        self.assertTrue(any("stereo_disparity_exceeded" in e for e in res["errors"]))
        self.assertTrue(any("horizon_roll_nonzero" in e for e in res["errors"]))
        self.assertIn("missing_world_space_shoreline_foam_sdf", res["errors"])
        self.assertIn("missing_shared_stereo_exposure_buffer", res["errors"])

    def test_clamps_wcag_231_lighthouse_beam_and_specular_flash(self) -> None:
        scene = _valid_scene()
        scene["beam_rpm"] = 120.0
        scene["beams_per_rev"] = 2
        scene["specular_flash_hz"] = 4.2
        res = gov.validate_stereo_and_comfort_invariants(scene)
        self.assertFalse(res["ok"])
        self.assertTrue(any("wcag_beam_flash_exceeded" in e for e in res["errors"]))
        self.assertTrue(any("wcag_specular_flash_exceeded" in e for e in res["errors"]))

    def test_rejects_meshopt_v1_and_excess_quadric_error(self) -> None:
        bad = [
            {
                "id": "bad_mesh",
                "source_repo": "zeux/meshoptimizer",
                "spdx": "MIT",
                "ext_meshopt_compression_version": 1,
                "quadric_error": 0.005,
            }
        ]
        res = gov.validate_asset_provenance_and_bounds(bad)
        self.assertFalse(res["ok"])
        self.assertTrue(any("ext_meshopt_version_must_be_0" in e for e in res["errors"]))
        self.assertTrue(any("quadric_error_exceeded" in e for e in res["errors"]))

    def test_rejects_non_finite_fastnoise2_displacement(self) -> None:
        bad = [
            {
                "id": "bad_noise",
                "source_repo": "Auburn/FastNoise2",
                "spdx": "MIT",
                "displacement_bounds": [0.0, math.nan],
            }
        ]
        res = gov.validate_asset_provenance_and_bounds(bad)
        self.assertFalse(res["ok"])
        self.assertIn("non_finite_noise_displacement:bad_noise", res["errors"])

    def test_blocks_gpl_blender_mcp_and_cc_by_sa_materials(self) -> None:
        bad = [
            {
                "id": "dcc_bridge",
                "source_repo": "ahujasid/mcp-for-blender",
                "spdx": "GPL-3.0",
            },
            {
                "id": "shared_tex",
                "source_repo": "https://materialmaker.org/library",
                "spdx": "CC-BY-SA",
                "license_mask": 1,
            },
        ]
        res = gov.validate_asset_provenance_and_bounds(bad)
        self.assertFalse(res["ok"])
        self.assertTrue(any("blocked_license:dcc_bridge:GPL-3.0" == e for e in res["errors"]))
        self.assertTrue(any("firewalled_gpl_blender_mcp:dcc_bridge" == e for e in res["errors"]))
        self.assertTrue(any("firewalled_cc_by_sa_material:shared_tex" == e for e in res["errors"]))

    def test_deterministic_compile_sha256_and_missing_stage_rejection(self) -> None:
        r1 = gov.compile_progressive_vr_world(
            "mobile_cardoo_60hz", _stage_deltas(False), _valid_scene(), _valid_assets()
        )
        r2 = gov.compile_progressive_vr_world(
            "mobile_cardoo_60hz", _stage_deltas(False), _valid_scene(), _valid_assets()
        )
        self.assertEqual(r1["compile_sha256"], r2["compile_sha256"])

        incomplete = _stage_deltas(False)
        incomplete.pop("10_aces_filmic_grade")
        bad = gov.compile_progressive_vr_world(
            "mobile_cardoo_60hz", incomplete, _valid_scene(), _valid_assets()
        )
        self.assertFalse(bad["ok"])
        self.assertIsNone(bad["compile_sha256"])
        self.assertIn("missing_stage:10_aces_filmic_grade", bad["errors"])

    def test_stage_deltas_reject_nan_neg_bool_float_trunc_and_overflow(self) -> None:
        bad_frame_values = [math.nan, math.inf, -math.inf, -0.01, True, False, "1.0", 10**400]
        for bad_val in bad_frame_values:
            deltas = _stage_deltas(False)
            deltas["01_noise_displacement"]["frame_ms"] = bad_val
            res = gov.compile_progressive_vr_world(
                "mobile_cardoo_60hz", deltas, _valid_scene(), _valid_assets()
            )
            self.assertFalse(res["ok"], f"expected fail for frame_ms={bad_val!r}")
            self.assertIsNone(res["compile_sha256"])
            self.assertIn("invalid_stage_counter:01_noise_displacement:frame_ms", res["errors"])

        deltas_ovf = _stage_deltas(False)
        deltas_ovf["01_noise_displacement"]["frame_ms"] = 1e308
        deltas_ovf["02_procedural_modeling"]["frame_ms"] = 1e308
        res_ovf = gov.compile_progressive_vr_world(
            "mobile_cardoo_60hz", deltas_ovf, _valid_scene(), _valid_assets()
        )
        self.assertFalse(res_ovf["ok"])
        self.assertIsNone(res_ovf["compile_sha256"])
        self.assertIn("invalid_stage_counter:02_procedural_modeling:frame_ms", res_ovf["errors"])
        self.assertTrue(math.isfinite(res_ovf["totals"]["frame_ms"]))

        int_counters = (
            "tris_per_eye",
            "draw_calls_per_eye",
            "alive_particles",
            "shader_instructions",
            "vram_mib",
        )
        for counter in int_counters:
            for bad_int in (1.0, 1.5, -1, True, False, "5", math.nan):
                deltas = _stage_deltas(False)
                deltas["01_noise_displacement"][counter] = bad_int
                res = gov.compile_progressive_vr_world(
                    "mobile_cardoo_60hz", deltas, _valid_scene(), _valid_assets()
                )
                self.assertFalse(res["ok"], f"expected fail for {counter}={bad_int!r}")
                self.assertIsNone(res["compile_sha256"])
                self.assertIn(f"invalid_stage_counter:01_noise_displacement:{counter}", res["errors"])

    def test_spdx_firewall_compound_cf_nfkc_empty_and_license_mask(self) -> None:
        invalid_spdx_cases = [None, 123, "", "   ", "()", "AND", "OR", "\u200b\u180e", "M" * 600]
        for bad_spdx in invalid_spdx_cases:
            res = gov.validate_asset_provenance_and_bounds(
                [{"id": "a", "source_repo": "org/repo", "spdx": bad_spdx}]
            )
            self.assertFalse(res["ok"], f"expected fail for spdx={bad_spdx!r}")
            self.assertTrue(
                any(e.startswith(("invalid_spdx:", "spdx_too_long:")) for e in res["errors"])
            )

        blocked_spdx_cases = [
            "MIT AND GPL-3.0-only",
            "(MIT OR LGPL-2.1-or-later)",
            "Apache-2.0 WITH GPL-3.0",
            "MIT OR AGPL-3.0-only",
            "CC-BY-SA-4.0",
            "MIT OR CC-BY-NC-4.0",
            "SSPL-1.0",
            "MPL-2.0",
            "EUPL-1.2",
            "BUSL-1.1",
            "PROPRIETARY",
            "LicenseRef-Proprietary",
            "MIT / GPL-2.0+",
            "G\u200bPL-3.0",
            "G\u180ePL-3.0",
            "MIT\u200bAND\u200bGPL-3.0",
            "MIT\u180eOR\u180eLGPL-2.1",
            "\uff27\uff30\uff2c-3.0",
        ]
        for spdx in blocked_spdx_cases:
            res = gov.validate_asset_provenance_and_bounds(
                [{"id": "a", "source_repo": "org/repo", "spdx": spdx}]
            )
            self.assertFalse(res["ok"], f"expected blocked for spdx={spdx!r}")
            self.assertTrue(any(e.startswith("blocked_license:a:") for e in res["errors"]))

        allowed_spdx_cases = ["MIT", "MIT OR Apache-2.0", "Apache-2.0 WITH LLVM-exception", "CC0-1.0"]
        for spdx in allowed_spdx_cases:
            res = gov.validate_asset_provenance_and_bounds(
                [{"id": "a", "source_repo": "org/repo", "spdx": spdx}]
            )
            self.assertTrue(res["ok"], f"expected allowed for spdx={spdx!r}: {res['errors']}")

        for repo in (
            "m\u200bcp-for-blender",
            "m\u180ecp-for-blender",
            "org/blender-mcp",
            "org/b\u200blender-mcp",
            "\uff42\uff4c\uff45\uff4e\uff44\uff45\uff52-mcp",
        ):
            res = gov.validate_asset_provenance_and_bounds(
                [{"id": "r", "source_repo": repo, "spdx": "MIT"}]
            )
            self.assertFalse(res["ok"], f"expected firewalled repo={repo!r}")
            self.assertIn("firewalled_gpl_blender_mcp:r", res["errors"])

        mm_res = gov.validate_asset_provenance_and_bounds(
            [{"id": "mm", "source_repo": "https://material\u200bmaker.org/lib", "spdx": "MIT"}]
        )
        self.assertFalse(mm_res["ok"])
        self.assertIn("firewalled_cc_by_sa_material:mm", mm_res["errors"])

        for bad_mask in (1, 3, True, False, "1", "0", 0.0, None, -1, -2):
            res = gov.validate_asset_provenance_and_bounds(
                [{"id": "m", "source_repo": "org/repo", "spdx": "MIT", "license_mask": bad_mask}]
            )
            self.assertFalse(res["ok"], f"expected fail for license_mask={bad_mask!r}")
            self.assertIn("firewalled_cc_by_sa_material:m", res["errors"])

        for good_mask in (0, 2):
            res = gov.validate_asset_provenance_and_bounds(
                [{"id": "m", "source_repo": "org/repo", "spdx": "MIT", "license_mask": good_mask}]
            )
            self.assertTrue(res["ok"], f"expected pass for license_mask={good_mask!r}")

    def test_wcag_beam_and_specular_strict_types_and_overflow(self) -> None:
        for bad_beams in (1.5, 2.0, True, False, 0, -1, "2"):
            scene = _valid_scene()
            scene["beams_per_rev"] = bad_beams
            res = gov.validate_stereo_and_comfort_invariants(scene)
            self.assertFalse(res["ok"], f"expected fail for beams_per_rev={bad_beams!r}")
            self.assertIn("invalid_beam_sweep_params", res["errors"])
            self.assertIsNone(res["beam_flash_hz"])

        # Guard 0.0 * 10**400 OverflowError
        scene_ovf = _valid_scene()
        scene_ovf["beam_rpm"] = 0.0
        scene_ovf["beams_per_rev"] = 10**400
        res_ovf = gov.validate_stereo_and_comfort_invariants(scene_ovf)
        self.assertFalse(res_ovf["ok"])
        self.assertIn("invalid_beam_sweep_params", res_ovf["errors"])
        self.assertIsNone(res_ovf["beam_flash_hz"])

        for bad_rpm in (math.nan, math.inf, -1.0, True, False, "12", 10**400):
            scene = _valid_scene()
            scene["beam_rpm"] = bad_rpm
            res = gov.validate_stereo_and_comfort_invariants(scene)
            self.assertFalse(res["ok"], f"expected fail for beam_rpm={bad_rpm!r}")
            self.assertIn("invalid_beam_sweep_params", res["errors"])
            self.assertIsNone(res["beam_flash_hz"])

        for bad_spec in (math.nan, math.inf, -0.1, True, False, "1.0", 3.01, 10**400):
            scene = _valid_scene()
            scene["specular_flash_hz"] = bad_spec
            res = gov.validate_stereo_and_comfort_invariants(scene)
            self.assertFalse(res["ok"], f"expected fail for specular_flash_hz={bad_spec!r}")
            self.assertTrue(any("wcag_specular_flash_exceeded" in e for e in res["errors"]))

        scene_boundary = _valid_scene()
        scene_boundary["beam_rpm"] = 90.0
        scene_boundary["beams_per_rev"] = 2
        scene_boundary["specular_flash_hz"] = 3.0
        res_b = gov.validate_stereo_and_comfort_invariants(scene_boundary)
        self.assertTrue(res_b["ok"])
        self.assertEqual(res_b["beam_flash_hz"], 3.0)

    def test_meshopt_quadric_error_and_displacement_bounds_strict(self) -> None:
        for bad_ver in (False, True, 0.0, None, "0", 1):
            res = gov.validate_asset_provenance_and_bounds(
                [
                    {
                        "id": "m",
                        "source_repo": "zeux/meshoptimizer",
                        "spdx": "MIT",
                        "ext_meshopt_compression_version": bad_ver,
                    }
                ]
            )
            self.assertFalse(res["ok"], f"expected fail for meshopt={bad_ver!r}")
            self.assertTrue(any("ext_meshopt_version_must_be_0:m:" in e for e in res["errors"]))

        for bad_qerr in (False, True, -0.0001, math.nan, math.inf, "0.0001", 10**400):
            res = gov.validate_asset_provenance_and_bounds(
                [{"id": "q", "source_repo": "org/repo", "spdx": "MIT", "quadric_error": bad_qerr}]
            )
            self.assertFalse(res["ok"], f"expected fail for quadric_error={bad_qerr!r}")
            self.assertTrue(any("quadric_error_exceeded:q:" in e for e in res["errors"]))

        for bad_bounds in ([False, True], [math.nan, 1.0], [0.0, math.inf], [0.0, 10**400]):
            res = gov.validate_asset_provenance_and_bounds(
                [{"id": "b", "source_repo": "org/repo", "spdx": "MIT", "displacement_bounds": bad_bounds}]
            )
            self.assertFalse(res["ok"], f"expected fail for bounds={bad_bounds!r}")
            self.assertIn("non_finite_noise_displacement:b", res["errors"])

        for oor_bounds in ([10.0, 5.0], [-250.1, 0.0], [0.0, 250.1]):
            res = gov.validate_asset_provenance_and_bounds(
                [{"id": "b", "source_repo": "org/repo", "spdx": "MIT", "displacement_bounds": oor_bounds}]
            )
            self.assertFalse(res["ok"], f"expected fail for bounds={oor_bounds!r}")
            self.assertTrue(any("displacement_out_of_range:b:" in e for e in res["errors"]))

    def test_stereo_flags_require_strict_bools(self) -> None:
        for flag in gov.BANNED_EYE_DIVERGENT_FX:
            for bad in ("false", "true", 0, 1, None):
                scene = _valid_scene()
                scene[flag] = bad
                res = gov.validate_stereo_and_comfort_invariants(scene)
                self.assertFalse(res["ok"], f"expected fail for {flag}={bad!r}")
                self.assertIn(f"invalid_stereo_flag:{flag}", res["errors"])

        for req in ("world_space_shoreline_foam_sdf", "shared_stereo_exposure_buffer"):
            for bad in ("true", 1, 1.0, None, False):
                scene = _valid_scene()
                scene[req] = bad
                res = gov.validate_stereo_and_comfort_invariants(scene)
                self.assertFalse(res["ok"], f"expected fail for {req}={bad!r}")
                self.assertIn(f"missing_{req}", res["errors"])

        scene_nan = _valid_scene()
        scene_nan["stereo_disparity_deg"] = math.nan
        scene_nan["horizon_roll_deg"] = math.inf
        res_nan = gov.validate_stereo_and_comfort_invariants(scene_nan)
        self.assertFalse(res_nan["ok"])
        self.assertIsNone(res_nan["stereo_disparity_deg"])
        self.assertIsNone(res_nan["horizon_roll_deg"])

    def test_bounded_containers_and_structured_error_returns(self) -> None:
        gen_assets = (a for a in _valid_assets())
        res_gen = gov.compile_progressive_vr_world(
            "mobile_cardoo_60hz", _stage_deltas(False), _valid_scene(), gen_assets  # type: ignore[arg-type]
        )
        self.assertFalse(res_gen["ok"])
        self.assertIsNone(res_gen["compile_sha256"])
        self.assertIn("invalid_assets_container", res_gen["errors"])

        many_assets = [{"id": f"a{i}", "source_repo": "org/r", "spdx": "MIT"} for i in range(257)]
        res_many = gov.validate_asset_provenance_and_bounds(many_assets)
        self.assertFalse(res_many["ok"])
        self.assertTrue(any(e.startswith("too_many_assets:") for e in res_many["errors"]))

        res_bad_deltas = gov.compile_progressive_vr_world(
            "mobile_cardoo_60hz", [], _valid_scene(), _valid_assets()  # type: ignore[arg-type]
        )
        self.assertFalse(res_bad_deltas["ok"])
        self.assertIsNone(res_bad_deltas["compile_sha256"])
        self.assertIn("invalid_stage_deltas_container", res_bad_deltas["errors"])

        big_deltas = {f"s{i}": {} for i in range(65)}
        res_big_deltas = gov.compile_progressive_vr_world(
            "mobile_cardoo_60hz", big_deltas, _valid_scene(), _valid_assets()
        )
        self.assertFalse(res_big_deltas["ok"])
        self.assertIsNone(res_big_deltas["compile_sha256"])
        self.assertTrue(any(e.startswith("too_many_stages:") for e in res_big_deltas["errors"]))

        res_bad_scene = gov.compile_progressive_vr_world(
            "mobile_cardoo_60hz", _stage_deltas(False), "not-a-dict", _valid_assets()  # type: ignore[arg-type]
        )
        self.assertFalse(res_bad_scene["ok"])
        self.assertIsNone(res_bad_scene["compile_sha256"])
        self.assertIn("invalid_scene_config", res_bad_scene["errors"])

        res_unknown = gov.compile_progressive_vr_world(
            "unknown_profile", _stage_deltas(False), _valid_scene(), _valid_assets()
        )
        self.assertFalse(res_unknown["ok"])
        self.assertIsNone(res_unknown["compile_sha256"])
        self.assertIn("unknown_profile", res_unknown["errors"])

        res_unhashable = gov.compile_progressive_vr_world(
            ["mobile_cardoo_60hz"], _stage_deltas(False), _valid_scene(), _valid_assets()  # type: ignore[arg-type]
        )
        self.assertFalse(res_unhashable["ok"])
        self.assertIsNone(res_unhashable["profile"])
        self.assertIsNone(res_unhashable["compile_sha256"])
        self.assertIn("unknown_profile", res_unhashable["errors"])

        deltas_non_dict = _stage_deltas(False)
        deltas_non_dict["01_noise_displacement"] = "bad"  # type: ignore[assignment]
        res_nd = gov.compile_progressive_vr_world(
            "mobile_cardoo_60hz", deltas_non_dict, _valid_scene(), _valid_assets()
        )
        self.assertFalse(res_nd["ok"])
        self.assertIsNone(res_nd["compile_sha256"])
        self.assertIn("invalid_stage_delta:01_noise_displacement", res_nd["errors"])

    def test_compile_sha256_covers_full_payload_and_fails_on_non_serializable(self) -> None:
        base = gov.compile_progressive_vr_world(
            "mobile_cardoo_60hz", _stage_deltas(False), _valid_scene(), _valid_assets()
        )
        self.assertTrue(base["ok"])
        self.assertIsInstance(base["compile_sha256"], str)

        scene2 = _valid_scene()
        scene2["specular_flash_hz"] = 1.4
        diff_scene = gov.compile_progressive_vr_world(
            "mobile_cardoo_60hz", _stage_deltas(False), scene2, _valid_assets()
        )
        self.assertTrue(diff_scene["ok"])
        self.assertNotEqual(base["compile_sha256"], diff_scene["compile_sha256"])

        assets2 = _valid_assets()
        assets2[0]["quadric_error"] = 0.0005
        diff_assets = gov.compile_progressive_vr_world(
            "mobile_cardoo_60hz", _stage_deltas(False), _valid_scene(), assets2
        )
        self.assertTrue(diff_assets["ok"])
        self.assertNotEqual(base["compile_sha256"], diff_assets["compile_sha256"])

        # Unrounded float difference below 1e-4 rounding threshold must change compile_sha256.
        d1 = _stage_deltas(False)
        d2 = _stage_deltas(False)
        d1["01_noise_displacement"]["frame_ms"] = 1.10001
        d2["01_noise_displacement"]["frame_ms"] = 1.10002
        r1 = gov.compile_progressive_vr_world("mobile_cardoo_60hz", d1, _valid_scene(), _valid_assets())
        r2 = gov.compile_progressive_vr_world("mobile_cardoo_60hz", d2, _valid_scene(), _valid_assets())
        self.assertEqual(r1["totals"]["frame_ms"], r2["totals"]["frame_ms"])
        self.assertNotEqual(r1["compile_sha256"], r2["compile_sha256"])

        light_deltas = {
            stage: {"frame_ms": 0.5, "tris_per_eye": 1000, "draw_calls_per_eye": 2, "shader_instructions": 32, "vram_mib": 16}
            for stage in gov.PIPELINE_STAGES
        }
        light_mobile = gov.compile_progressive_vr_world(
            "mobile_cardoo_60hz", light_deltas, _valid_scene(), _valid_assets()
        )
        light_rog = gov.compile_progressive_vr_world(
            "rog_pcvr_90hz", light_deltas, _valid_scene(), _valid_assets()
        )
        self.assertTrue(light_mobile["ok"])
        self.assertTrue(light_rog["ok"])
        self.assertNotEqual(light_mobile["compile_sha256"], light_rog["compile_sha256"])

        scene_nan_extra = _valid_scene()
        scene_nan_extra["extra"] = math.nan
        res_nan_extra = gov.compile_progressive_vr_world(
            "mobile_cardoo_60hz", _stage_deltas(False), scene_nan_extra, _valid_assets()
        )
        self.assertFalse(res_nan_extra["ok"])
        self.assertIsNone(res_nan_extra["compile_sha256"])
        self.assertIn("unserializable_compile_payload", res_nan_extra["errors"])

        scene_obj_extra = _valid_scene()
        scene_obj_extra["extra"] = object()
        res_obj_extra = gov.compile_progressive_vr_world(
            "mobile_cardoo_60hz", _stage_deltas(False), scene_obj_extra, _valid_assets()
        )
        self.assertFalse(res_obj_extra["ok"])
        self.assertIsNone(res_obj_extra["compile_sha256"])
        self.assertIn("unserializable_compile_payload", res_obj_extra["errors"])

        reversed_scene = dict(reversed(list(_valid_scene().items())))
        reordered = gov.compile_progressive_vr_world(
            "mobile_cardoo_60hz", _stage_deltas(False), reversed_scene, _valid_assets()
        )
        self.assertEqual(base["compile_sha256"], reordered["compile_sha256"])

    def test_adr_citations_match_repo_adrs(self) -> None:
        doc = f"{gov.__doc__}\n{gov.validate_stereo_and_comfort_invariants.__doc__}"
        for adr in ("ADR-002", "ADR-004", "ADR-012", "ADR-014"):
            self.assertIn(adr, doc)
        self.assertNotIn("ADR-018", doc)

    def test_r2_spdx_delimiters_cc_unicode_dashes_and_huge_ints(self) -> None:
        for bad_spdx in (
            "DocumentRef-spdx:LicenseRef-GPL-3.0",
            "MIT:GPL-3.0",
            "MIT|GPL-3.0",
            "MIT&GPL-3.0",
            "[GPL-3.0]",
            "CC\u2011BY\u2011SA-4.0",
            "CC\u2010BY\u2010NC-4.0",
            "G\x00PL-3.0",
            "NOASSERTION",
            "NONE",
            "UNKNOWN",
            "CC-BY-ND-4.0",
            "EPL-2.0",
            "CDDL-1.0",
            "CUSTOM-GPL-3.0",
        ):
            res = gov.validate_asset_provenance_and_bounds(
                [{"id": "a1", "spdx": bad_spdx, "source_repo": "example/ok"}]
            )
            self.assertFalse(res["ok"], f"expected reject for spdx={bad_spdx!r}")

        for bad_repo in ("ahujasid/mcp\u2011for\u2011blender", "org/blender\u2011mcp"):
            res = gov.validate_asset_provenance_and_bounds(
                [{"id": "a1", "spdx": "MIT", "source_repo": bad_repo}]
            )
            self.assertFalse(res["ok"], f"expected reject for repo={bad_repo!r}")

        huge_deltas = _stage_deltas(False)
        huge_deltas["01_noise_displacement"]["tris_per_eye"] = 10**5000
        res_huge = gov.compile_progressive_vr_world(
            "mobile_cardoo_60hz", huge_deltas, _valid_scene(), _valid_assets()
        )
        self.assertFalse(res_huge["ok"])
        self.assertIsNone(res_huge["compile_sha256"])
        self.assertTrue(any("bits>" in e for e in res_huge["errors"]), res_huge["errors"])


if __name__ == "__main__":
    unittest.main()
