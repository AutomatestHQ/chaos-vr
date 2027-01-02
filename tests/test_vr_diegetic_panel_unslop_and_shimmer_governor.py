# SPDX-License-Identifier: MIT
"""Unit tests for Quest 3 (90 Hz) spatial panel unslop and stereo shimmer governor."""

from __future__ import annotations

from pathlib import Path
import sys
import unittest

_BAKER_ROOT = str(Path(__file__).resolve().parents[1] / "tools" / "rog-baker")
if _BAKER_ROOT not in sys.path:
    sys.path.insert(0, _BAKER_ROOT)

from chaos_vr_baker.vr_diegetic_panel_unslop_and_shimmer_governor import (  # noqa: E402
    QUEST3_HZ,
    govern_vr_panel,
)


class TestVrDiegeticPanelUnslopGovernor(unittest.TestCase):
    def test_ok(self) -> None:
        res = govern_vr_panel(2, "z0_hud", 0.42, 1.45, 3.0, 240.0)
        self.assertTrue(res.passed)
        self.assertFalse(res.ungrounded_floating)
        self.assertEqual(res.effective_reveal_ms, 240.0)
        self.assertEqual(QUEST3_HZ, 90)

    def test_nest_float(self) -> None:
        res = govern_vr_panel(3, "free", 0.2, 1.0, 1.0, 120.0)
        self.assertFalse(res.passed)
        self.assertTrue(res.ungrounded_floating)
        self.assertTrue({"nesting_depth_gt_2", "ungrounded_floating"} <= set(res.violations))

    def test_shimmer_disp(self) -> None:
        res = govern_vr_panel(1, "surface_normal", 0.55, 1.8, 0.0, 180.0)
        self.assertFalse(res.passed)
        self.assertTrue(
            {"grain_moire_shimmer", "stereo_disparity_gt_1_45"} <= set(res.violations)
        )

    def test_flash_reveal(self) -> None:
        res = govern_vr_panel(1, "z0_hud", 0.1, 0.5, 4.0, 320.0)
        self.assertFalse(res.passed)
        self.assertTrue({"wcag_flash_gt_3hz", "reveal_ms_gt_240"} <= set(res.violations))

    def test_reduced_motion(self) -> None:
        res = govern_vr_panel(1, "surface_normal", 0.3, 0.8, 0.0, 320.0, True)
        self.assertTrue(res.passed)
        self.assertEqual(res.effective_reveal_ms, 0.0)

    def test_fail_closed_on_invalid_types_and_non_finite(self) -> None:
        res = govern_vr_panel(
            True,  # type: ignore[arg-type]
            None,  # type: ignore[arg-type]
            float("nan"),
            -0.1,
            float("inf"),
            -5.0,
            "yes",  # type: ignore[arg-type]
        )
        self.assertFalse(res.passed)
        self.assertTrue(res.ungrounded_floating)
        self.assertEqual(
            set(res.violations),
            {
                "nesting_depth_gt_2",
                "ungrounded_floating",
                "grain_moire_shimmer",
                "stereo_disparity_gt_1_45",
                "wcag_flash_gt_3hz",
                "reveal_ms_gt_240",
            },
        )
        bad_rm = govern_vr_panel(1, "z0_hud", 0.1, 0.5, 0.0, float("nan"), True)
        self.assertFalse(bad_rm.passed)
        self.assertIn("reveal_ms_gt_240", bad_rm.violations)

        float_nest = govern_vr_panel(1.0, "z0_hud", 0.1, 0.5, 0.0, 100.0)  # type: ignore[arg-type]
        self.assertFalse(float_nest.passed)
        self.assertIn("nesting_depth_gt_2", float_nest.violations)

        huge_grain = govern_vr_panel(1, "z0_hud", 10**400, 0.5, 0.0, 100.0)  # type: ignore[arg-type]
        self.assertFalse(huge_grain.passed)
        self.assertIn("grain_moire_shimmer", huge_grain.violations)


if __name__ == "__main__":
    unittest.main()
