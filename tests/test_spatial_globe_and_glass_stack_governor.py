# SPDX-License-Identifier: MIT
"""Unit and adversarial tests for spatial_globe_and_glass_stack_governor (Issue #188 / UDB-CVR-E1)."""

from __future__ import annotations

import json
from pathlib import Path
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "tools" / "rog-baker"))

from chaos_vr_baker.spatial_globe_and_glass_stack_governor import (  # noqa: E402
    MAX_COMFORT_DEPTH_M,
    MAX_GLASS_OVERDRAW_LAYERS,
    MAX_SHARED_ROG_VRAM_MIB,
    MAX_STEREO_DISPARITY_DEG,
    MAX_YAW_AUTO_ROT_DEG_S,
    MIN_COMFORT_DEPTH_M,
    NEAR_PLANE_DIPLOPIA_M,
    SUPPORTED_REFRESH_HZ,
    VALID_SHADER_MODES,
    SpatialGlobeSceneSpec,
    clamp_vergence_depth_m,
    evaluate_spatial_globe_json,
    evaluate_spatial_globe_payload,
    govern_spatial_globe_and_glass_stack,
)


def _healthy_spec(**overrides: object) -> SpatialGlobeSceneSpec:
    defaults: dict[str, object] = {
        "bar_apex_depths_m": (1.4, 1.8, 2.2),
        "stereo_disparity_deg": 1.1,
        "stack_glass_layers": 2,
        "shader_mode": "single_pass_tinted_msaa",
        "target_refresh_hz": 90,
        "estimated_frame_ms": 9.5,
        "yaw_auto_rotate_deg_s": 0.4,
    }
    defaults.update(overrides)
    return SpatialGlobeSceneSpec(**defaults)  # type: ignore[arg-type]


def _healthy_payload(**overrides: object) -> dict[str, object]:
    payload: dict[str, object] = {
        "bar_apex_depths_m": [1.4, 1.8, 2.2],
        "stereo_disparity_deg": 1.1,
        "stack_glass_layers": 2,
        "shader_mode": "single_pass_tinted_msaa",
        "target_refresh_hz": 90,
        "estimated_frame_ms": 9.5,
        "yaw_auto_rotate_deg_s": 0.4,
    }
    payload.update(overrides)
    return payload


class TestSpatialGlobeAndGlassStackGovernor(unittest.TestCase):
    def test_constants(self) -> None:
        self.assertEqual(MIN_COMFORT_DEPTH_M, 1.20)
        self.assertEqual(MAX_COMFORT_DEPTH_M, 2.50)
        self.assertEqual(NEAR_PLANE_DIPLOPIA_M, 0.85)
        self.assertEqual(MAX_STEREO_DISPARITY_DEG, 1.45)
        self.assertEqual(MAX_GLASS_OVERDRAW_LAYERS, 3)
        self.assertEqual(MAX_YAW_AUTO_ROT_DEG_S, 0.8)
        self.assertEqual(MAX_SHARED_ROG_VRAM_MIB, 4_740)
        self.assertEqual(SUPPORTED_REFRESH_HZ, {72: 13.89, 90: 11.11, 120: 8.33})
        self.assertEqual(
            VALID_SHADER_MODES,
            frozenset({"multipass_backdrop_blur", "single_pass_tinted_msaa"}),
        )

    def test_clamp_vergence_depth_and_adversarial_inputs(self) -> None:
        self.assertEqual(clamp_vergence_depth_m(0.2), MIN_COMFORT_DEPTH_M)
        self.assertEqual(clamp_vergence_depth_m(5.0), MAX_COMFORT_DEPTH_M)
        self.assertEqual(clamp_vergence_depth_m(1.75), 1.75)
        for bad in (True, False, float("nan"), float("inf"), float("-inf"), 10**400, "1.5"):
            with self.subTest(bad=bad):
                with self.assertRaises(ValueError):
                    clamp_vergence_depth_m(bad)  # type: ignore[arg-type]

    def test_healthy_scene_passes(self) -> None:
        res = govern_spatial_globe_and_glass_stack(_healthy_spec())
        self.assertEqual(res["schema"], "chaos-vr-spatial-globe-gov/v1")
        self.assertTrue(res["ok"])
        self.assertTrue(res["passed"])
        self.assertEqual(res["reasons"], [])
        self.assertEqual(res["actions"], [])
        self.assertEqual(res["effective_stack_glass_layers"], 2)
        self.assertEqual(res["texture_policy"], "procedural_vector_land_dots_only")
        self.assertEqual(res["frame_budget_ms"], 11.11)
        self.assertEqual(res["effective_shader_mode"], "single_pass_tinted_msaa")
        self.assertFalse(res["shader_downgraded"])
        self.assertEqual(res["clamped_bar_apex_depths_m"], [1.4, 1.8, 2.2])

    def test_mobile_tile_gpu_downgrades_multipass_blur(self) -> None:
        res = govern_spatial_globe_and_glass_stack(
            _healthy_spec(shader_mode="multipass_backdrop_blur", is_mobile_tile_gpu=True)
        )
        self.assertTrue(res["ok"])
        self.assertEqual(res["effective_shader_mode"], "single_pass_tinted_msaa")
        self.assertTrue(res["shader_downgraded"])

        desktop = govern_spatial_globe_and_glass_stack(
            _healthy_spec(shader_mode="multipass_backdrop_blur", is_mobile_tile_gpu=False)
        )
        self.assertTrue(desktop["ok"])
        self.assertEqual(desktop["effective_shader_mode"], "multipass_backdrop_blur")
        self.assertFalse(desktop["shader_downgraded"])

    def test_comfort_and_reduced_motion_freeze_yaw(self) -> None:
        for flag in ("comfort_mode", "prefers_reduced_motion"):
            with self.subTest(flag=flag):
                res = govern_spatial_globe_and_glass_stack(
                    _healthy_spec(yaw_auto_rotate_deg_s=-5.0, **{flag: True})
                )
                self.assertTrue(res["ok"])
                self.assertEqual(res["effective_yaw_auto_rotate_deg_s"], 0.0)

    def test_rejection_reasons(self) -> None:
        res = govern_spatial_globe_and_glass_stack(
            _healthy_spec(
                bar_apex_depths_m=(0.5, 3.0),
                stereo_disparity_deg=2.0,
                stack_glass_layers=5,
                shader_mode="raymarched_frosted_glass",
                target_refresh_hz=120,
                estimated_frame_ms=10.5,
                yaw_auto_rotate_deg_s=-1.5,
                raster_blue_marble_count=2,
                rog_shared_vram_mib=5_000,
                webgl_context_restore_hook=False,
                per_frame_head_css_restyle=True,
                watermark_text="source: u\u200bber\\u0064esigner",
            )
        )
        self.assertFalse(res["ok"])
        reasons = res["reasons"]
        self.assertIn("near_plane_diplopia_poke_detected", reasons)
        self.assertIn("stack_glass_overdraw_exceeds_3:5", reasons)
        self.assertIn("unsupported_shader_mode:raymarched_frosted_glass", reasons)
        self.assertIn("unlicensed_blue_marble_raster_three_globe_125:2", reasons)
        self.assertIn("rog_vram_exceeds_4740_mib:5000", reasons)
        self.assertIn("missing_webgl_context_restore_hook", reasons)
        self.assertIn("forbidden_per_frame_head_css_restyle", reasons)
        self.assertIn("prompt_watermark_or_firewalled_source_detected", reasons)
        self.assertTrue(any(r.startswith("stereo_disparity_exceeds_") for r in reasons))
        self.assertTrue(any(r.startswith("frame_time_exceeds_budget:") for r in reasons))
        self.assertTrue(any(r.startswith("yaw_auto_rotate_exceeds_") for r in reasons))
        self.assertEqual(res["effective_yaw_auto_rotate_deg_s"], -MAX_YAW_AUTO_ROT_DEG_S)
        self.assertEqual(res["effective_stack_glass_layers"], MAX_GLASS_OVERDRAW_LAYERS)
        self.assertFalse(res["passed"])
        self.assertTrue(any(a.startswith("capped_glass_overdraw:5->3") for a in res["actions"]))
        self.assertEqual(res["clamped_bar_apex_depths_m"], [MIN_COMFORT_DEPTH_M, MAX_COMFORT_DEPTH_M])

    def test_unsupported_refresh_hz_and_zero_width_watermark(self) -> None:
        res = govern_spatial_globe_and_glass_stack(
            _healthy_spec(target_refresh_hz=60, watermark_text="clean\u200btext")
        )
        self.assertFalse(res["ok"])
        self.assertIn("unsupported_refresh_hz:60", res["reasons"])
        self.assertIn("prompt_watermark_or_firewalled_source_detected", res["reasons"])

    def test_accented_and_escaped_uberdesigner_watermark(self) -> None:
        for wm in (
            "\u00fcberDesigner",
            "\\u0075ber\\x64esigner",
            "UBER_DESIGNER",
            r"clean\u200btext",
            "clean\x00text",
            r"clean\x00text",
        ):
            with self.subTest(wm=wm):
                res = govern_spatial_globe_and_glass_stack(_healthy_spec(watermark_text=wm))
                self.assertFalse(res["ok"])
                self.assertIn("prompt_watermark_or_firewalled_source_detected", res["reasons"])

    def test_spec_type_and_field_hardening(self) -> None:
        with self.assertRaises(ValueError):
            govern_spatial_globe_and_glass_stack({"not": "a spec"})  # type: ignore[arg-type]

        bad_cases = [
            {"bar_apex_depths_m": "1.5"},
            {"bar_apex_depths_m": {"a": 1.5}},
            {"bar_apex_depths_m": [1.5, True]},
            {"bar_apex_depths_m": [10**400]},
            {"stereo_disparity_deg": -0.1},
            {"stereo_disparity_deg": float("nan")},
            {"estimated_frame_ms": float("inf")},
            {"yaw_auto_rotate_deg_s": 10**400},
            {"target_refresh_hz": True},
            {"stack_glass_layers": -1},
            {"raster_blue_marble_count": False},
            {"rog_shared_vram_mib": 1 << 80},
            {"comfort_mode": 1},
            {"prefers_reduced_motion": "false"},
            {"is_mobile_tile_gpu": 0},
            {"webgl_context_restore_hook": 1},
            {"per_frame_head_css_restyle": "no"},
            {"shader_mode": 123},
            {"watermark_text": 123},
        ]
        for override in bad_cases:
            with self.subTest(override=override):
                with self.assertRaises(ValueError):
                    govern_spatial_globe_and_glass_stack(_healthy_spec(**override))

    def test_payload_and_json_hardening(self) -> None:
        ok_res = evaluate_spatial_globe_payload(_healthy_payload())
        self.assertTrue(ok_res["ok"])
        ok_json = evaluate_spatial_globe_json(json.dumps(_healthy_payload()))
        self.assertTrue(ok_json["ok"])

        with self.assertRaises(ValueError):
            evaluate_spatial_globe_payload(["not", "a", "mapping"])  # type: ignore[arg-type]

        missing = _healthy_payload()
        del missing["shader_mode"]
        with self.assertRaises(ValueError):
            evaluate_spatial_globe_payload(missing)

        for override in (
            {"comfort_mode": "false"},
            {"stack_glass_layers": True},
            {"bar_apex_depths_m": "123"},
            {"bar_apex_depths_m": {"a": 1.0}},
            {"estimated_frame_ms": 10**400},
            {"watermark_text": None},
        ):
            with self.subTest(override=override):
                with self.assertRaises(ValueError):
                    evaluate_spatial_globe_payload(_healthy_payload(**override))

        # JSON bombs: depth, duplicate keys, NaN
        with self.assertRaises(ValueError):
            evaluate_spatial_globe_json("[" * 100 + "]" * 100)
        with self.assertRaises(ValueError):
            evaluate_spatial_globe_json(
                '{"target_refresh_hz": 90, "target_refresh_hz": 72}'
            )
        with self.assertRaises(ValueError):
            evaluate_spatial_globe_json(
                json.dumps(_healthy_payload(estimated_frame_ms=float("nan")), allow_nan=True)
            )


if __name__ == "__main__":
    unittest.main()
