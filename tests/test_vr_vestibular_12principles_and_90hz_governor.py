# SPDX-License-Identifier: MIT
"""Unit tests for Quest 3 & ROG VR Vestibular 12-Principles Governor (DMP-CVR-E1)."""

from __future__ import annotations

import importlib.util
import pathlib
import sys
import unittest


def _load_governor():
    root = pathlib.Path(__file__).resolve().parents[1]
    mod_path = root / "tools" / "rog-baker" / "chaos_vr_baker" / "vr_vestibular_12principles_and_90hz_governor.py"
    spec = importlib.util.spec_from_file_location("vr_vestibular_12principles_and_90hz_governor", mod_path)
    if spec is None or spec.loader is None:
        raise RuntimeError(f"Unable to load {mod_path}")
    module = importlib.util.module_from_spec(spec)
    sys.modules[spec.name] = module
    spec.loader.exec_module(module)
    return module


class VrVestibular12PrinciplesGovernorTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls) -> None:
        cls.mod = _load_governor()

    def test_analytic_spring_is_refresh_consistent_across_72hz_90hz_and_120hz(self) -> None:
        s72 = self.mod.solve_refresh_invariant_vr_spring(visual_duration_s=0.30, bounce=0.10, refresh_hz=72)
        s90 = self.mod.solve_refresh_invariant_vr_spring(visual_duration_s=0.30, bounce=0.10, refresh_hz=90)
        s120 = self.mod.solve_refresh_invariant_vr_spring(visual_duration_s=0.30, bounce=0.10, refresh_hz=120)
        # t = 0.10s -> index 9 @ 90Hz == index 12 @ 120Hz
        self.assertAlmostEqual(s90[9], s120[12], places=6)
        # t = 0.25s -> index 18 @ 72Hz == index 30 @ 120Hz
        self.assertAlmostEqual(s72[18], s120[30], places=6)
        self.assertAlmostEqual(s90[-1], 1.0, delta=0.03)

        # Critically damped branch (bounce == 0.0 -> zeta == 1.0)
        crit90 = self.mod.solve_refresh_invariant_vr_spring(visual_duration_s=0.25, bounce=0.0, refresh_hz=90)
        crit120 = self.mod.solve_refresh_invariant_vr_spring(visual_duration_s=0.25, bounce=0.0, refresh_hz=120)
        self.assertAlmostEqual(crit90[9], crit120[12], places=6)
        self.assertAlmostEqual(crit90[0], 0.0, places=6)

    def test_excessive_vr_bounce_and_invalid_spring_params_rejected(self) -> None:
        with self.assertRaises(ValueError):
            self.mod.solve_refresh_invariant_vr_spring(visual_duration_s=0.30, bounce=0.45, refresh_hz=90)
        with self.assertRaises(ValueError):
            self.mod.solve_refresh_invariant_vr_spring(visual_duration_s=0.30, bounce=0.10, refresh_hz=60)
        with self.assertRaises(ValueError):
            self.mod.solve_refresh_invariant_vr_spring(visual_duration_s=0.05, bounce=0.10, refresh_hz=90)
        with self.assertRaises(ValueError):
            self.mod.solve_refresh_invariant_vr_spring(visual_duration_s=float("nan"), bounce=0.10, refresh_hz=90)
        with self.assertRaises(ValueError):
            self.mod.solve_refresh_invariant_vr_spring(
                visual_duration_s=0.30, bounce=0.10, refresh_hz=90, initial_velocity_m_s=float("inf")
            )

    def test_wrist_throw_arc_curves_off_diagonal_and_snaps_on_reduced_motion(self) -> None:
        pts = self.mod.plan_wrist_throw_arc((0.0, 0.0), (1.0, 1.0), steps=10)
        self.assertEqual(pts[0], (0.0, 0.0))
        self.assertEqual(pts[-1], (1.0, 1.0))
        mid_x, mid_y = pts[5]
        self.assertNotAlmostEqual(mid_x, mid_y, places=2)
        snapped = self.mod.plan_wrist_throw_arc((0.0, 0.0), (1.0, 1.0), vestibular_reduced_motion=True)
        self.assertEqual(snapped, [(1.0, 1.0)])
        with self.assertRaises(ValueError):
            self.mod.plan_wrist_throw_arc((0.0, 0.0), (1.0, 1.0), steps=1)
        with self.assertRaises(ValueError):
            self.mod.plan_wrist_throw_arc((float("nan"), 0.0), (1.0, 1.0), steps=6)

    def test_vestibular_and_vram_firewall_catches_all_eight_violations(self) -> None:
        bad = self.mod.audit_vr_vestibular_and_vram_contract(
            {
                "refresh_hz": 90,
                "world_horizon_locked": False,
                "panel_depth_m": 0.20,
                "stereo_disparity_deg": 2.1,
                "flash_hz": 4.5,
                "receding_darkening_ratio": 0.45,
                "estimated_vram_mib": 5100,
                "radial_wheel_stagger_slots": 9,
                "palette_hex": [self.mod.FORBIDDEN_LEGACY_BLUE],
            }
        )
        self.assertFalse(bad.safe)
        self.assertEqual(len(bad.violations), 8)

        # Fail-closed against string truthiness, negative values, NaN, and 8-digit hex alpha suffix
        sneaky = self.mod.audit_vr_vestibular_and_vram_contract(
            {
                "refresh_hz": 120,
                "world_horizon_locked": "false",
                "panel_depth_m": float("nan"),
                "stereo_disparity_deg": -0.5,
                "flash_hz": float("inf"),
                "receding_darkening_ratio": -0.1,
                "estimated_vram_mib": True,
                "radial_wheel_stagger_slots": -1,
                "palette_hex": [self.mod.FORBIDDEN_LEGACY_BLUE + "FF"],
            }
        )
        self.assertFalse(sneaky.safe)
        self.assertEqual(len(sneaky.violations), 8)
        self.assertEqual(sneaky.frame_budget_ms, 8.33)

    def test_green_lantern_emerald_90hz_and_120hz_contracts_pass(self) -> None:
        ok90 = self.mod.audit_vr_vestibular_and_vram_contract(
            {
                "refresh_hz": 90,
                "world_horizon_locked": True,
                "panel_depth_m": 1.25,
                "stereo_disparity_deg": 0.9,
                "flash_hz": 1.0,
                "receding_darkening_ratio": 0.22,
                "estimated_vram_mib": 3400,
                "radial_wheel_stagger_slots": 6,
                "palette_hex": ["#3C8527", "#4ADE32"],
            }
        )
        self.assertTrue(ok90.safe)
        self.assertEqual(ok90.frame_budget_ms, 11.11)

        # End-to-end Quest 3 spatial HUD flow: audit contract -> solve spring -> plan wrist arc
        ok120 = self.mod.audit_vr_vestibular_and_vram_contract(
            {
                "refresh_hz": 120,
                "world_horizon_locked": True,
                "panel_depth_m": 0.45,
                "stereo_disparity_deg": 1.5,
                "flash_hz": 3.0,
                "receding_darkening_ratio": 0.30,
                "estimated_vram_mib": 4740,
                "radial_wheel_stagger_slots": 6,
                "palette_hex": [self.mod.VR_EMERALD_PRIMARY, self.mod.VR_EMERALD_BRIGHT],
            }
        )
        self.assertTrue(ok120.safe)
        self.assertEqual(ok120.frame_budget_ms, 8.33)
        spring = self.mod.solve_refresh_invariant_vr_spring(visual_duration_s=0.25, bounce=0.12, refresh_hz=120)
        arc = self.mod.plan_wrist_throw_arc((-0.35, -0.20), (0.0, 0.15), steps=12)
        self.assertGreater(len(spring), 10)
        self.assertEqual(len(arc), 13)

    def test_sources_have_zero_em_dash_and_zero_legacy_blue_literal(self) -> None:
        root = pathlib.Path(__file__).resolve().parents[1]
        for rel in (
            "tools/rog-baker/chaos_vr_baker/vr_vestibular_12principles_and_90hz_governor.py",
            "tests/test_vr_vestibular_12principles_and_90hz_governor.py",
        ):
            text = (root / rel).read_text(encoding="utf-8")
            self.assertNotIn("\u2014", text, f"Em-dash forbidden in {rel}")
            self.assertNotIn("#00" + "5596", text.upper(), f"Legacy blue forbidden in {rel}")


if __name__ == "__main__":
    unittest.main()
