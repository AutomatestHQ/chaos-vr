# SPDX-License-Identifier: MIT
"""Unit tests for vr_spatial_twenty_terms_typography_and_morph_governor (#159 / CDT-CVR-E1)."""

from __future__ import annotations

import math
import pathlib
import sys
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parents[1] / "tools" / "rog-baker"))
from chaos_vr_baker import (  # noqa: E402
    vr_spatial_twenty_terms_typography_and_morph_governor as mod,
)


class TestVrSpatialTwentyTermsTypographyAndMorphGovernor(unittest.TestCase):
    def test_angular_x_height_legibility_and_recommended_roundtrip(self) -> None:
        good = mod.check_spatial_legibility(0.015, 2.0)
        self.assertTrue(good["legible"])
        self.assertGreaterEqual(good["angular_x_height_arcmin"], 20.0)
        bad = mod.check_spatial_legibility(0.005, 2.5)
        self.assertFalse(bad["legible"])
        self.assertGreater(bad["recommended_x_height_m"], 0.005)

        for dist in (0.53, 1.0, 1.75, 2.5):
            rec = mod.check_spatial_legibility(0.001, dist)["recommended_x_height_m"]
            self.assertTrue(mod.check_spatial_legibility(rec, dist)["legible"])

        just_below_m = 2.0 * 2.0 * math.tan(math.radians(19.9996 / 60.0) * 0.5)
        self.assertFalse(mod.check_spatial_legibility(just_below_m, 2.0)["legible"])

    def test_stereo_frustum_safe_area_and_narrow_fov(self) -> None:
        ok = mod.check_stereo_frustum_safe_area(20.0, 10.0)
        self.assertTrue(ok["in_safe_zone"])
        self.assertEqual(ok["max_safe_az_deg"], 45.0)
        self.assertEqual(ok["max_safe_el_deg"], 40.0)
        self.assertFalse(mod.check_stereo_frustum_safe_area(52.0, 0.0)["in_safe_zone"])
        self.assertFalse(mod.check_stereo_frustum_safe_area(0.0, 41.0)["in_safe_zone"])
        self.assertFalse(
            mod.check_stereo_frustum_safe_area(0.0, 0.0, hfov_deg=10.0, vfov_deg=10.0)["in_safe_zone"]
        )

    def test_spring_retarget_stability_and_strict_stagger(self) -> None:
        res = mod.retarget_spatial_panel_spring_c1(
            (0.0, 0.0, -1.5), (0.1, 0.0, 0.0), (0.5, 0.0, -1.5)
        )
        self.assertTrue(res["c1_continuous"])
        self.assertFalse(res["reduced_motion_snapped"])
        self.assertEqual(res["preserved_t0_vel_mps"], (0.1, 0.0, 0.0))
        self.assertGreater(res["next_pos_m"][0], 0.0)

        pos = (0.0, 0.0, -1.5)
        vel = (0.0, 0.0, 0.0)
        target = (0.5, 0.0, -1.5)
        for _ in range(10):
            step = mod.retarget_spatial_panel_spring_c1(pos, vel, target, dt=0.1)
            pos = step["next_pos_m"]
            vel = step["next_vel_mps"]
            self.assertLess(abs(pos[0] - target[0]), 0.6)
        self.assertAlmostEqual(pos[0], 0.5, places=3)

        # Overdamped extreme c (1e155) and soft underdamped (zeta=0.5) must stay finite & accurate
        overdamped = mod.retarget_spatial_panel_spring_c1(
            (0.0, 0.0, 0.0), (0.0, 0.0, 0.0), (1.0, 0.0, 0.0), k=100.0, c=1e155, dt=0.01
        )
        self.assertTrue(all(math.isfinite(x) for x in overdamped["next_pos_m"]))
        self.assertTrue(all(math.isfinite(x) for x in overdamped["next_vel_mps"]))

        soft_under = mod.retarget_spatial_panel_spring_c1(
            (0.0, 0.0, 0.0), (0.0, 0.0, 0.0), (1e12, 0.0, 0.0), k=1e-14, c=1e-7, dt=0.1
        )
        self.assertAlmostEqual(soft_under["next_vel_mps"][0], 0.001, places=5)

        # Huge item_count short-circuits cleanly to 0.0 without OverflowError
        self.assertEqual(mod.compute_spatial_menu_stagger_ms(10**400), 0.0)
        # Strict <= 180.0 ms cascade cap (no rounding overflow)
        self.assertLessEqual(mod.compute_spatial_menu_stagger_ms(20) * 19, 180.0)

        snapped = mod.retarget_spatial_panel_spring_c1(
            (0.0, 0.0, -1.5),
            (0.4, 0.1, 0.0),
            (0.5, 0.2, -1.5),
            prefers_reduced_motion=True,
        )
        self.assertFalse(snapped["c1_continuous"])
        self.assertTrue(snapped["reduced_motion_snapped"])
        self.assertEqual(snapped["next_pos_m"], (0.5, 0.2, -1.5))
        self.assertEqual(snapped["next_vel_mps"], (0.0, 0.0, 0.0))
        self.assertEqual(mod.compute_spatial_menu_stagger_ms(20, prefers_reduced_motion=True), 0.0)

    def test_depth_morph_clamp_vram_and_reduced_motion(self) -> None:
        clamped = mod.clamp_shared_element_depth_morph(-2.0, -1.0, 0.5, vram_budget_mib=4740)
        self.assertTrue(clamped["vram_within_budget"])
        self.assertTrue(clamped["was_clamped"])
        self.assertLessEqual(clamped["clamped_speed_mps"], 0.35)
        self.assertEqual(clamped["voxel_emerald_tokens"]["cta_bg"], "#3C8527")

        over_vram = mod.clamp_shared_element_depth_morph(-2.0, -1.9, 1.0, vram_budget_mib=4900)
        self.assertFalse(over_vram["vram_within_budget"])

        rm = mod.clamp_shared_element_depth_morph(
            -2.0, -1.0, 0.5, vram_budget_mib=4096, prefers_reduced_motion=True
        )
        self.assertTrue(rm["reduced_motion_crossfade"])
        self.assertEqual(rm["clamped_speed_mps"], 0.0)
        self.assertEqual(rm["effective_end_z_m"], -2.0)

        with self.assertRaises(TypeError):
            mod.VOXEL_EMERALD_TOKENS["cta_bg"] = "#000000"  # type: ignore[index]

    def test_arabic_tracking_lock_and_optimistic_lease_firewall(self) -> None:
        ar = mod.solve_arabic_tracking_lock(36.0, is_arabic=True, line_height=1.2)
        self.assertEqual(ar["letter_spacing_em"], 0.0)
        self.assertGreaterEqual(ar["effective_line_height"], 1.5)
        self.assertTrue(ar["arabic_cursive_locked"])

        lat = mod.solve_arabic_tracking_lock(36.0, is_arabic=False)
        self.assertGreater(lat["letter_spacing_em"], -0.035)
        self.assertFalse(lat["arabic_cursive_locked"])
        # Subnormal positive font size must not underflow math.log(size / 16.0)
        sub = mod.solve_arabic_tracking_lock(1e-323, is_arabic=False)
        self.assertEqual(sub["letter_spacing_em"], 0.08)

        blocked = mod.check_optimistic_mutation_lease(
            is_leased_approval_gate=True,
            has_idempotency_key=True,
            has_rollback_snapshot=True,
        )
        self.assertFalse(blocked["allowed"])
        self.assertEqual(blocked["reason"], "OPTIMISTIC_MUTATION_FORBIDDEN_ON_LEASED_GATE")

        ok = mod.check_optimistic_mutation_lease(
            is_leased_approval_gate=False,
            has_idempotency_key=True,
            has_rollback_snapshot=True,
        )
        self.assertTrue(ok["allowed"])

    def test_invalid_numeric_inputs_rejected(self) -> None:
        with self.assertRaises(ValueError):
            mod.solve_angular_x_height_arcmin(math.nan, 2.0)
        with self.assertRaises(ValueError):
            mod.check_spatial_legibility(0.015, -2.0)
        with self.assertRaises(ValueError):
            mod.check_spatial_legibility(-0.01, 2.0)
        with self.assertRaises(ValueError):
            mod.check_spatial_legibility(0.015, 2.0, min_arcmin=10800.0)
        with self.assertRaises(ValueError):
            mod.check_stereo_frustum_safe_area(0.0, 0.0, hfov_deg=400.0)
        with self.assertRaises(ValueError):
            mod.solve_arabic_tracking_lock(24.0, line_height=-1.0)
        with self.assertRaises(ValueError):
            mod.retarget_spatial_panel_spring_c1((0.0, 0.0, 0.0), (0.0, 0.0, 0.0), (1.0, 0.0, 0.0), k=0.0)
        with self.assertRaises(ValueError):
            mod.retarget_spatial_panel_spring_c1((0.0, 0.0, 0.0), (0.0, 0.0, 0.0), (1.0, 0.0, 0.0), dt=0.5)
        with self.assertRaises(ValueError):
            mod.compute_spatial_menu_stagger_ms(-1)
        with self.assertRaises(ValueError):
            mod.check_spatial_legibility(1.0, 1e308)
        with self.assertRaises(ValueError):
            mod.retarget_spatial_panel_spring_c1(
                (-1e308, 0.0, 0.0), (0.0, 0.0, 0.0), (1e308, 0.0, 0.0)
            )
        # Extreme k=1e308 scales via omega0=sqrt(k) cleanly without 4*k overflow crash
        extreme_k = mod.retarget_spatial_panel_spring_c1(
            (0.0, 0.0, 0.0), (0.0, 0.0, 0.0), (1.0, 0.0, 0.0), k=1e308, c=1.0, dt=0.01
        )
        self.assertTrue(all(math.isfinite(x) for x in extreme_k["next_pos_m"]))
        self.assertTrue(all(math.isfinite(x) for x in extreme_k["next_vel_mps"]))
        with self.assertRaises(ValueError):
            mod.clamp_shared_element_depth_morph(0.0, 1.0, 1e-320)
        with self.assertRaises(ValueError):
            mod.clamp_shared_element_depth_morph(-2.0, -1.0, 0.0)
        with self.assertRaises(ValueError):
            mod.clamp_shared_element_depth_morph(-2.0, -1.0, -5.0)


if __name__ == "__main__":
    unittest.main()
