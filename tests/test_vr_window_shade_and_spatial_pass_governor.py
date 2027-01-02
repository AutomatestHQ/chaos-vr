# SPDX-License-Identifier: MIT
"""Unit tests for vr_window_shade_and_spatial_pass_governor (WSA-CVR-E1)."""

from __future__ import annotations

import math
import pathlib
import sys
import unittest

_BAKER_ROOT = str(pathlib.Path(__file__).resolve().parents[1] / "tools" / "rog-baker")
if _BAKER_ROOT not in sys.path:
    sys.path.insert(0, _BAKER_ROOT)

from chaos_vr_baker import vr_window_shade_and_spatial_pass_governor as mod  # noqa: E402


class TestVrWindowShadeGovernor(unittest.TestCase):
    def _valid(self) -> dict:
        return {
            "refresh_hz": 90,
            "outer_r_m": 0.060,
            "pad_m": 0.012,
            "inner_r_m": 0.048,
            "vergence_depth_m": 1.25,
            "binocular_disparity_deg": 1.10,
            "peripheral_occlusion_ratio": 0.42,
            "flash_hz": 0.0,
            "estimated_vram_mib": 4096,
            "palette_hexes": ["#3C8527", "#4ADE32", "#0F172A"],
            "reduced_motion": False,
            "morph_duration_ms": 280.0,
        }

    def test_valid_quest3_spec_passes(self) -> None:
        res = mod.evaluate_spatial_window_shade(self._valid())
        self.assertTrue(res["ok"], res["violations"])
        self.assertEqual(res["effective_morph_ms"], 280.0)

    def test_reduced_motion_snaps_to_zero_ms(self) -> None:
        spec = self._valid()
        spec["reduced_motion"] = True
        spec["reported_morph_duration_ms"] = 0.0
        res = mod.evaluate_spatial_window_shade(spec)
        self.assertTrue(res["ok"], res["violations"])
        self.assertEqual(res["effective_morph_ms"], 0.0)

    def test_rejects_reduced_motion_nonzero_and_comfort_violations(self) -> None:
        spec = self._valid()
        spec["refresh_hz"] = 60
        spec["inner_r_m"] = 0.040
        spec["vergence_depth_m"] = 0.30
        spec["binocular_disparity_deg"] = 2.0
        spec["peripheral_occlusion_ratio"] = 0.20
        spec["flash_hz"] = 4.0
        spec["estimated_vram_mib"] = 5120
        spec["reduced_motion"] = True
        spec["reported_morph_duration_ms"] = 120.0
        res = mod.evaluate_spatial_window_shade(spec)
        self.assertFalse(res["ok"])
        self.assertGreaterEqual(len(res["violations"]), 8)

    def test_rejects_non_mapping_spec(self) -> None:
        for bad in (None, [], "#3C8527", 42):
            with self.assertRaises(ValueError):
                mod.evaluate_spatial_window_shade(bad)  # type: ignore[arg-type]

    def test_adversarial_types_negatives_and_palette_hygiene(self) -> None:
        other_forbidden_hex = "#" + "2F" + "7DFF"
        bad_cases: list[dict] = [
            {"refresh_hz": True},
            {"refresh_hz": 90.0},
            {"outer_r_m": math.nan},
            {"inner_r_m": -0.01},
            {"pad_m": True},
            {"vergence_depth_m": math.inf},
            {"vergence_depth_m": True},
            {"binocular_disparity_deg": -0.1},
            {"binocular_disparity_deg": "1.0"},
            {"peripheral_occlusion_ratio": 1.05},
            {"peripheral_occlusion_ratio": -0.5},
            {"flash_hz": -0.5},
            {"flash_hz": math.nan},
            {"estimated_vram_mib": True},
            {"estimated_vram_mib": 4096.0},
            {"estimated_vram_mib": -1},
            {"palette_hexes": "#3C8527"},
            {"palette_hexes": b"#3C8527"},
            {"palette_hexes": 123},
            {"palette_hexes": {"#3C8527": mod.LEGACY_FORBIDDEN_HEX}},
            {"vergence_depth_m": 10**400},
            {"palette_hexes": []},
            {"palette_hexes": ["#3C8527", "#4ADE32\n"]},
            {"palette_hexes": ["#3C8527", " #4ADE32"]},
            {"palette_hexes": ["#3C8527", "#4ADE32\x00"]},
            {"palette_hexes": ["#3C8527", 999]},
            {"palette_hexes": ["#3C8527", mod.LEGACY_FORBIDDEN_HEX]},
            {"palette_hexes": ["#3C8527", other_forbidden_hex]},
            {"reduced_motion": 1},
            {"morph_duration_ms": -10.0},
            {"morph_duration_ms": math.inf},
            {"reported_morph_duration_ms": -1.0},
            {"reported_morph_duration_ms": True},
        ]
        for patch in bad_cases:
            spec = self._valid()
            spec.update(patch)
            res = mod.evaluate_spatial_window_shade(spec)
            self.assertFalse(res["ok"], f"expected rejection for {patch!r}")
            self.assertGreaterEqual(len(res["violations"]), 1)

    def test_boundary_values_pass(self) -> None:
        spec = self._valid()
        spec.update(
            refresh_hz=120,
            vergence_depth_m=2.50,
            binocular_disparity_deg=0.0,
            peripheral_occlusion_ratio=1.0,
            flash_hz=3.0,
            estimated_vram_mib=4740,
            morph_duration_ms=0.0,
        )
        res = mod.evaluate_spatial_window_shade(spec)
        self.assertTrue(res["ok"], res["violations"])


if __name__ == "__main__":
    unittest.main()
