# SPDX-License-Identifier: MIT
"""Unit tests for Quest 3 spatial spring-panel and 3D chart comfort governor (FBM-CVR-E1)."""

from __future__ import annotations

import math
import pathlib
import sys
import unittest

_BAKER_ROOT = str(pathlib.Path(__file__).resolve().parents[1] / "tools" / "rog-baker")
if _BAKER_ROOT not in sys.path:
    sys.path.insert(0, _BAKER_ROOT)

from chaos_vr_baker import spatial_spring_panel_and_chart_comfort_governor as mod  # noqa: E402


class TestSpatialSpringPanelAndChartComfortGovernor(unittest.TestCase):
    def _base_kwargs(self) -> dict:
        return {
            "refresh_hz": 120,
            "damping_ratio_zeta": 0.92,
            "world_locked": True,
            "angular_sweep_deg_s": 24.0,
            "comfort_vignette_active": False,
            "has_ray_pinch": True,
            "has_thumbstick_fallback": True,
            "target_subtense_deg": 2.5,
            "vram_mib": 4120.0,
        }

    def test_valid_quest3_120hz_config_passes(self) -> None:
        res = mod.evaluate_spatial_comfort(mod.SpatialPanelConfig(**self._base_kwargs()))
        self.assertTrue(res.ok, res.errors)
        self.assertEqual(res.errors, ())

    def test_underdamped_world_locked_panel_rejected(self) -> None:
        kw = self._base_kwargs()
        kw.update(refresh_hz=90, damping_ratio_zeta=0.60, angular_sweep_deg_s=18.0, vram_mib=3900.0)
        res = mod.evaluate_spatial_comfort(mod.SpatialPanelConfig(**kw))
        self.assertFalse(res.ok)
        self.assertTrue(any("damping ratio" in err for err in res.errors))

    def test_fast_sweep_requires_comfort_vignette(self) -> None:
        kw = self._base_kwargs()
        kw.update(refresh_hz=72, damping_ratio_zeta=0.90, angular_sweep_deg_s=42.0, target_subtense_deg=2.0)
        kw["comfort_vignette_active"] = False
        self.assertFalse(mod.evaluate_spatial_comfort(mod.SpatialPanelConfig(**kw)).ok)
        kw["comfort_vignette_active"] = True
        self.assertTrue(mod.evaluate_spatial_comfort(mod.SpatialPanelConfig(**kw)).ok)

    def test_sc257_subtense_vram_and_legacy_hex_enforced(self) -> None:
        kw = self._base_kwargs()
        kw.update(
            refresh_hz=60,
            damping_ratio_zeta=0.90,
            angular_sweep_deg_s=10.0,
            has_thumbstick_fallback=False,
            target_subtense_deg=1.4,
            vram_mib=4900.0,
            primary_hex=mod.LEGACY_BLUE_HEX,
        )
        res = mod.evaluate_spatial_comfort(mod.SpatialPanelConfig(**kw))
        self.assertFalse(res.ok)
        self.assertGreaterEqual(len(res.errors), 5)

    def test_critically_settled_decay_helper(self) -> None:
        self.assertTrue(mod.is_critically_settled(0.9, 12.0, 0.5))
        self.assertFalse(mod.is_critically_settled(0.5, 12.0, 0.5))
        self.assertFalse(mod.is_critically_settled(0.9, 0.0, 0.5))
        self.assertFalse(mod.is_critically_settled(0.9, -1.0, 0.5))
        self.assertFalse(mod.is_critically_settled(0.9, 12.0, -0.01))
        self.assertFalse(mod.is_critically_settled(True, 12.0, 0.5))
        self.assertFalse(mod.is_critically_settled(0.9, True, 0.5))
        self.assertFalse(mod.is_critically_settled(0.9, 12.0, True))
        self.assertFalse(mod.is_critically_settled(math.nan, 12.0, 0.5))
        self.assertFalse(mod.is_critically_settled(0.9, math.inf, 0.5))
        self.assertFalse(mod.is_critically_settled(0.9, 12.0, -math.inf))

    def test_rejects_non_config_input(self) -> None:
        with self.assertRaises(ValueError):
            mod.evaluate_spatial_comfort({})  # type: ignore[arg-type]

    def test_adversarial_types_nonfinite_negatives_and_hex_hygiene(self) -> None:
        other_forbidden_hex = "#" + "2F" + "7DFF"
        bad_cases: list[dict] = [
            {"refresh_hz": True},
            {"refresh_hz": 90.0},
            {"damping_ratio_zeta": True},
            {"damping_ratio_zeta": math.nan},
            {"damping_ratio_zeta": -0.1, "world_locked": False},
            {"world_locked": 1},
            {"angular_sweep_deg_s": math.inf},
            {"angular_sweep_deg_s": -1.0},
            {"comfort_vignette_active": "yes"},
            {"has_ray_pinch": 1},
            {"has_thumbstick_fallback": None},
            {"target_subtense_deg": math.nan},
            {"target_subtense_deg": -2.0},
            {"vram_mib": True},
            {"vram_mib": math.inf},
            {"vram_mib": 10**400},
            {"vram_mib": -1.0},
            {"primary_hex": "#3C8527\n"},
            {"primary_hex": " #3C8527"},
            {"primary_hex": "#3C8527\x00"},
            {"accent_hex": other_forbidden_hex},
            {"accent_hex": 123456},
        ]
        for patch in bad_cases:
            kw = self._base_kwargs()
            kw.update(patch)
            res = mod.evaluate_spatial_comfort(mod.SpatialPanelConfig(**kw))
            self.assertFalse(res.ok, f"expected rejection for {patch!r}")
            self.assertGreaterEqual(len(res.errors), 1)

    def test_boundary_values_pass(self) -> None:
        kw = self._base_kwargs()
        kw.update(
            refresh_hz=72,
            damping_ratio_zeta=0.85,
            angular_sweep_deg_s=30.0,
            comfort_vignette_active=False,
            target_subtense_deg=2.0,
            vram_mib=4740.0,
        )
        res = mod.evaluate_spatial_comfort(mod.SpatialPanelConfig(**kw))
        self.assertTrue(res.ok, res.errors)


if __name__ == "__main__":
    unittest.main()
