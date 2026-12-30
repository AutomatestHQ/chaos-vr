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

        # Critically damped branch (bounce == 0.0 -> zeta == 1.0) with non-zero initial velocity
        crit90 = self.mod.solve_refresh_invariant_vr_spring(
            visual_duration_s=0.25, bounce=0.0, refresh_hz=90, initial_velocity_m_s=2.5
        )
        crit120 = self.mod.solve_refresh_invariant_vr_spring(
            visual_duration_s=0.25, bounce=0.0, refresh_hz=120, initial_velocity_m_s=2.5
        )
        self.assertAlmostEqual(crit90[9], crit120[12], places=6)
        self.assertAlmostEqual(crit90[0], 0.0, places=6)

    def test_excessive_vr_bounce_and_invalid_spring_params_rejected(self) -> None:
        bad_calls = [
            dict(visual_duration_s=0.30, bounce=0.45, refresh_hz=90),
            dict(visual_duration_s=0.30, bounce=0.10, refresh_hz=60),
            dict(visual_duration_s=0.30, bounce=0.10, refresh_hz=True),
            dict(visual_duration_s=0.05, bounce=0.10, refresh_hz=90),
            dict(visual_duration_s=True, bounce=0.10, refresh_hz=90),
            dict(visual_duration_s=float("nan"), bounce=0.10, refresh_hz=90),
            dict(visual_duration_s=0.30, bounce=0.10, refresh_hz=90, initial_velocity_m_s=float("inf")),
            dict(visual_duration_s=0.30, bounce=0.10, refresh_hz=90, initial_velocity_m_s=1e308),
            dict(visual_duration_s=0.30, bounce=0.10, refresh_hz=90, initial_velocity_m_s=10**400),
        ]
        for kwargs in bad_calls:
            with self.assertRaises(ValueError, msg=f"Expected ValueError for {kwargs}"):
                self.mod.solve_refresh_invariant_vr_spring(**kwargs)

    def test_wrist_throw_arc_curves_off_diagonal_and_validates_inputs(self) -> None:
        pts = self.mod.plan_wrist_throw_arc((0.0, 0.0), (1.0, 1.0), steps=10)
        self.assertEqual(pts[0], (0.0, 0.0))
        self.assertEqual(pts[-1], (1.0, 1.0))
        mid_x, mid_y = pts[5]
        # Fast x ease-out (pow 3.0) leads gentle y curve (pow 1.8)
        self.assertGreater(mid_x, mid_y)
        self.assertNotAlmostEqual(mid_x, mid_y, places=2)

        snapped = self.mod.plan_wrist_throw_arc((0.0, 0.0), (1.0, 1.0), vestibular_reduced_motion=True)
        self.assertEqual(snapped, [(1.0, 1.0)])

        invalid_inputs = [
            ((0.0, 0.0), (1.0, 1.0), {"steps": 1}),
            ((0.0, 0.0), (1.0, 1.0), {"steps": True}),
            ((0.0, 0.0), (1.0, 1.0), {"vestibular_reduced_motion": "yes"}),
            ((float("nan"), 0.0), (1.0, 1.0), {"steps": 6}),
            ((10**400, 0.0), (1.0, 1.0), {"steps": 6}),
            (b"12", b"34", {"steps": 6}),
            (bytearray(b"12"), bytearray(b"34"), {"steps": 6}),
            ({0: 1.0, 1: 2.0}, (1.0, 1.0), {"steps": 6}),
            ({1.0, 2.0}, (1.0, 1.0), {"steps": 6}),
            (None, (1.0, 1.0), {"steps": 6}),
        ]
        for start, target, kwargs in invalid_inputs:
            with self.assertRaises(ValueError, msg=f"Expected ValueError for {start!r}, {target!r}, {kwargs}"):
                self.mod.plan_wrist_throw_arc(start, target, **kwargs)

    def test_vestibular_and_vram_firewall_catches_all_eight_violations_and_bypass_attempts(self) -> None:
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
        self.assertEqual(
            bad.violations,
            (
                "VESTIBULAR_HORIZON_BOUNCE_FORBIDDEN",
                "VERGENCE_DEPTH_OUT_OF_ZONE:0.20m",
                "STEREO_DISPARITY_EXCEEDED:2.10deg",
                "PHOTOSENSITIVE_FLASH_EXCEEDED:4.50Hz",
                "SOLID_DRAWING_DARKENING_OVER_30PCT:0.45",
                "ROG_VRAM_CEILING_EXCEEDED:5100>4740",
                "RADIAL_STAGGER_SLOTS_EXCEED_6:9",
                "FORBIDDEN_LEGACY_BLUE_HEX",
            ),
        )

        # Fail-closed on empty spec and misspelled safety keys
        empty = self.mod.audit_vr_vestibular_and_vram_contract({})
        self.assertFalse(empty.safe)
        self.assertEqual(empty.violations, ("EMPTY_CONTRACT_SPEC",))

        typo = self.mod.audit_vr_vestibular_and_vram_contract(
            {"world_horizon_lock": False, "panel_depth_m": 3.10}
        )
        self.assertFalse(typo.safe)
        self.assertIn("UNKNOWN_CONTRACT_KEY:world_horizon_lock", typo.violations)
        self.assertIn("VESTIBULAR_HORIZON_BOUNCE_FORBIDDEN", typo.violations)
        self.assertIn("VERGENCE_DEPTH_OUT_OF_ZONE:3.10m", typo.violations)

        # Fail-closed against string truthiness, overflow ints, NaN, bool-as-int, and 0x/no-hash/alpha legacy blue
        sneaky = self.mod.audit_vr_vestibular_and_vram_contract(
            {
                "refresh_hz": 120,
                "world_horizon_locked": "false",
                "panel_depth_m": 10**400,
                "stereo_disparity_deg": -0.5,
                "flash_hz": float("inf"),
                "receding_darkening_ratio": -0.1,
                "estimated_vram_mib": True,
                "radial_wheel_stagger_slots": -1,
                "palette_hex": ["0x" + "00" + "5596", "00" + "5596", self.mod.FORBIDDEN_LEGACY_BLUE + "FF"],
            }
        )
        self.assertFalse(sneaky.safe)
        self.assertEqual(sneaky.frame_budget_ms, 8.33)
        self.assertIn("FORBIDDEN_LEGACY_BLUE_HEX", sneaky.violations)
        self.assertEqual(len(sneaky.violations), 8)

        # Reject invalid palette containers and non-string/empty entries explicitly
        for bad_palette in (
            self.mod.FORBIDDEN_LEGACY_BLUE,
            b"#3C8527",
            bytearray(b"#" + b"00" + b"5596"),
            [],
            [None],
            [123],
            ["not-a-hex"],
        ):
            res = self.mod.audit_vr_vestibular_and_vram_contract(
                {"refresh_hz": 72, "world_horizon_locked": True, "palette_hex": bad_palette}
            )
            self.assertFalse(res.safe, f"Expected failure for palette_hex={bad_palette!r}")
            self.assertEqual(res.frame_budget_ms, 13.89)
            self.assertIn("INVALID_PALETTE_HEX", res.violations)

    def test_voxel_emerald_72hz_90hz_and_120hz_contracts_pass(self) -> None:
        ok72 = self.mod.audit_vr_vestibular_and_vram_contract(
            {
                "refresh_hz": 72,
                "world_horizon_locked": True,
                "panel_depth_m": 2.50,
                "stereo_disparity_deg": 0.0,
                "flash_hz": 0.0,
                "receding_darkening_ratio": 0.0,
                "estimated_vram_mib": 2800,
                "radial_wheel_stagger_slots": 4,
                "palette_hex": ["#3C8527", "#4ADE32"],
            }
        )
        self.assertTrue(ok72.safe)
        self.assertEqual(ok72.frame_budget_ms, 13.89)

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

    def test_sources_have_spdx_zero_em_dash_and_zero_legacy_blue_literal(self) -> None:
        root = pathlib.Path(__file__).resolve().parents[1]
        for rel in (
            "tools/rog-baker/chaos_vr_baker/vr_vestibular_12principles_and_90hz_governor.py",
            "tests/test_vr_vestibular_12principles_and_90hz_governor.py",
        ):
            text = (root / rel).read_text(encoding="utf-8")
            self.assertIn("SPDX-License-Identifier: MIT", "\n".join(text.splitlines()[:6]))
            self.assertNotIn("\u2014", text, f"Em-dash forbidden in {rel}")
            self.assertNotIn("#00" + "5596", text.upper(), f"Legacy blue forbidden in {rel}")


if __name__ == "__main__":
    unittest.main()
