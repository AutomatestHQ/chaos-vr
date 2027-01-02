# SPDX-License-Identifier: MIT
"""Unit tests for vr_diegetic_panel_border_and_affordance_governor (UXE-CVR-E1)."""

from __future__ import annotations

import math
import pathlib
import sys
import unittest

_BAKER_ROOT = str(pathlib.Path(__file__).resolve().parents[1] / "tools" / "rog-baker")
if _BAKER_ROOT not in sys.path:
    sys.path.insert(0, _BAKER_ROOT)

from chaos_vr_baker import vr_diegetic_panel_border_and_affordance_governor as vr  # noqa: E402


class TestVrDiegeticPanelGovernor(unittest.TestCase):
    def _valid(self) -> dict:
        return {
            "refresh_hz": 90,
            "subpixel_1px_box_borders": 0,
            "group_z_depth_step_mm": 18.0,
            "intra_group_deg": 1.1,
            "inter_group_deg": 3.3,
            "input_resting_contrast": 3.6,
            "ray_press_feedback_ms": 18.0,
            "bezier_max_y": 1.0,
            "estimated_vram_mib": 3_480,
        }

    def test_quest3_90hz_borderless_depth_panel_passes(self) -> None:
        res = vr.evaluate_vr_diegetic_settings_panel(self._valid())
        self.assertTrue(res["ok"], res)
        self.assertEqual(res["palette"]["primary"], "#3C8527")
        self.assertEqual(res["palette"]["focus_glow"], "#4ADE32")
        self.assertEqual(res["frame_budget_ms"], round(1000.0 / 90, 3))

    def test_rejects_stereo_shimmer_borders_and_vram_overflow(self) -> None:
        bad = vr.evaluate_vr_diegetic_settings_panel(
            {
                "refresh_hz": 120,
                "subpixel_1px_box_borders": 8,
                "group_z_depth_step_mm": 2.0,
                "intra_group_deg": 2.0,
                "inter_group_deg": 2.5,
                "input_resting_contrast": 2.1,
                "ray_press_feedback_ms": 160.0,
                "bezier_max_y": 1.25,
                "estimated_vram_mib": 5_100,
            }
        )
        self.assertFalse(bad["ok"])
        self.assertEqual(len(bad["violations"]), 6)

    def test_rejects_non_mapping_and_invalid_fields(self) -> None:
        for bad in (None, [], "panel", 123):
            with self.assertRaises(ValueError):
                vr.evaluate_vr_diegetic_settings_panel(bad)  # type: ignore[arg-type]

        bad_cases: list[dict] = [
            {"refresh_hz": True},
            {"refresh_hz": 90.0},
            {"refresh_hz": 60},
            {"subpixel_1px_box_borders": True},
            {"subpixel_1px_box_borders": 1.0},
            {"subpixel_1px_box_borders": -1},
            {"group_z_depth_step_mm": math.nan},
            {"group_z_depth_step_mm": -1.0},
            {"intra_group_deg": 0.0},
            {"intra_group_deg": -0.5},
            {"intra_group_deg": math.inf},
            {"inter_group_deg": 0.0},
            {"inter_group_deg": -1.0},
            {"inter_group_deg": True},
            {"input_resting_contrast": -0.1},
            {"input_resting_contrast": math.nan},
            {"ray_press_feedback_ms": -5.0},
            {"ray_press_feedback_ms": math.inf},
            {"bezier_max_y": -0.1},
            {"bezier_max_y": True},
            {"estimated_vram_mib": True},
            {"estimated_vram_mib": 3200.0},
            {"estimated_vram_mib": -1},
            {"intra_group_deg": 1e-308, "inter_group_deg": 1e308},
            {"group_z_depth_step_mm": 10**400},
        ]
        for patch in bad_cases:
            spec = self._valid()
            spec.update(patch)
            with self.assertRaises(ValueError, msg=f"expected ValueError for {patch!r}"):
                vr.evaluate_vr_diegetic_settings_panel(spec)

    def test_boundary_values_pass(self) -> None:
        spec = self._valid()
        spec.update(
            refresh_hz=72,
            group_z_depth_step_mm=10.0,
            intra_group_deg=1.0,
            inter_group_deg=2.5,
            input_resting_contrast=3.0,
            ray_press_feedback_ms=100.0,
            bezier_max_y=1.0,
            estimated_vram_mib=4_740,
        )
        res = vr.evaluate_vr_diegetic_settings_panel(spec)
        self.assertTrue(res["ok"], res)


if __name__ == "__main__":
    unittest.main()
