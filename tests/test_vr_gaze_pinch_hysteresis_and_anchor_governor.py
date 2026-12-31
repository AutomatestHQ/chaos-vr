# SPDX-License-Identifier: MIT
"""Unit tests for vr_gaze_pinch_hysteresis_and_anchor_governor."""

from __future__ import annotations

import importlib.util
import pathlib
import sys
import unittest

_MOD_PATH = (
    pathlib.Path(__file__).resolve().parents[1]
    / "tools"
    / "rog-baker"
    / "chaos_vr_baker"
    / "vr_gaze_pinch_hysteresis_and_anchor_governor.py"
)
_SPEC = importlib.util.spec_from_file_location("vr_gaze_pinch_hysteresis_and_anchor_governor", _MOD_PATH)
assert _SPEC is not None and _SPEC.loader is not None
vr = importlib.util.module_from_spec(_SPEC)
sys.modules[_SPEC.name] = vr
_SPEC.loader.exec_module(vr)


class TestVrGazePinchHysteresisGovernor(unittest.TestCase):
    def test_schmitt_hysteresis_freezes_anchor_on_pinch_release(self) -> None:
        hold = vr.evaluate_gaze_pinch_hysteresis(0.55, was_engaged=True, gaze_ray_deg_delta_on_release=0.0)
        self.assertTrue(hold["engaged"])

        rel = vr.evaluate_gaze_pinch_hysteresis(0.30, was_engaged=True, gaze_ray_deg_delta_on_release=1.4)
        self.assertFalse(rel["engaged"])
        self.assertTrue(rel["released_this_frame"])
        self.assertTrue(rel["freeze_target_anchor"])

    def test_quest3_90hz_clean_comfort_pass(self) -> None:
        ok = vr.audit_spatial_hud_anchor_and_comfort(
            depth_m=1.25,
            world_horizon_pitch_drift_deg=0.1,
            refresh_hz=90,
            settle_ms=200.0,
            rog_vram_mib=4320,
        )
        self.assertTrue(ok["ok"])
        self.assertEqual(ok["settle_frames"], 18)

    def test_vergence_and_horizon_drift_blocked(self) -> None:
        bad = vr.audit_spatial_hud_anchor_and_comfort(
            depth_m=0.20,
            world_horizon_pitch_drift_deg=2.0,
            refresh_hz=90,
            settle_ms=200.0,
            rog_vram_mib=3200,
        )
        self.assertIn("VERGENCE_DEPTH_OUTSIDE_COMFORT_BAND", bad["violations"])
        self.assertIn("WORLD_HORIZON_ANCHOR_DRIFT_EXCEEDED", bad["violations"])

    def test_rog_vram_cap_and_legacy_blue_enforced(self) -> None:
        bad = vr.audit_spatial_hud_anchor_and_comfort(
            depth_m=1.4,
            world_horizon_pitch_drift_deg=0.0,
            refresh_hz=120,
            settle_ms=180.0,
            rog_vram_mib=5100,
            accent_hex="#" + "005596",
        )
        self.assertIn("ROG_SHARED_VRAM_4740MIB_CAP_EXCEEDED", bad["violations"])
        self.assertIn("LEGACY_FORBIDDEN_BLUE_HEX", bad["violations"])

    def test_reduced_motion_dissolve_cap_and_non_finite_fail_closed(self) -> None:
        bad = vr.audit_spatial_hud_anchor_and_comfort(
            depth_m=1.2,
            world_horizon_pitch_drift_deg=0.0,
            refresh_hz=72,
            settle_ms=260.0,
            rog_vram_mib=2400,
            reduced_motion=True,
        )
        self.assertIn("VR_REDUCED_MOTION_DISSOLVE_EXCEEDED", bad["violations"])

        nan_res = vr.audit_spatial_hud_anchor_and_comfort(
            depth_m=float("nan"),
            world_horizon_pitch_drift_deg=float("nan"),
            refresh_hz=90,
            settle_ms=float("nan"),
            rog_vram_mib=-1,
        )
        self.assertFalse(nan_res["ok"])
        self.assertIn("VERGENCE_DEPTH_OUTSIDE_COMFORT_BAND", nan_res["violations"])
        self.assertIn("WORLD_HORIZON_ANCHOR_DRIFT_EXCEEDED", nan_res["violations"])
        self.assertIn("VR_SETTLE_BUDGET_EXCEEDED", nan_res["violations"])
        self.assertIn("ROG_SHARED_VRAM_4740MIB_CAP_EXCEEDED", nan_res["violations"])
        with self.assertRaises(ValueError):
            vr.evaluate_gaze_pinch_hysteresis(float("nan"), was_engaged=True, gaze_ray_deg_delta_on_release=0.0)


if __name__ == "__main__":
    unittest.main()
