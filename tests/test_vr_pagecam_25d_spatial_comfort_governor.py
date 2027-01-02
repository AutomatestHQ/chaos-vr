# SPDX-License-Identifier: MIT
"""Unit tests for vr_pagecam_25d_spatial_comfort_governor (ADR-VSC-CVR-009)."""
from __future__ import annotations

import math
import pathlib
import sys
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[1]
BAKER_ROOT = ROOT / "tools" / "rog-baker"
if str(BAKER_ROOT) not in sys.path:
    sys.path.insert(0, str(BAKER_ROOT))

from chaos_vr_baker import vr_pagecam_25d_spatial_comfort_governor as mod

LEGACY_SAPPHIRE = "#" + "005596"


class TestVrPagecam25dSpatialComfortGovernor(unittest.TestCase):
    def test_safe_pose_90hz_passes(self) -> None:
        res = mod.evaluate_vr_pagecam_comfort({
            "refresh_hz": 90,
            "accent_hex": "#4ADE32",
            "roll_deg": 0.0,
            "pitch_deg": 8.0,
            "yaw_deg": -10.0,
            "angular_velocity_deg_s": 20.0,
            "vergence_m": 1.2,
            "damping_ratio": 0.92,
            "baker_vram_mib": 4200,
        })
        self.assertTrue(res["safe"])
        self.assertFalse(res["engage_comfort_vignette"])

    def test_vignette_auto_engages_between_30_and_60_deg_s(self) -> None:
        res = mod.evaluate_vr_pagecam_comfort({
            "refresh_hz": 120,
            "angular_velocity_deg_s": 42.0,
            "vergence_m": 1.5,
            "damping_ratio": 1.0,
            "baker_vram_mib": 4740,
        })
        self.assertTrue(res["safe"])
        self.assertTrue(res["engage_comfort_vignette"])

    def test_rejects_roll_tilt_and_fast_sweep(self) -> None:
        res = mod.evaluate_vr_pagecam_comfort({
            "refresh_hz": 72,
            "roll_deg": 2.5,
            "pitch_deg": 20.0,
            "yaw_deg": -18.0,
            "angular_velocity_deg_s": 75.0,
        })
        self.assertFalse(res["safe"])
        self.assertIn("forced_camera_roll_forbidden", res["issues"])
        self.assertIn("pitch_exceeds_15deg", res["issues"])
        self.assertIn("yaw_exceeds_15deg", res["issues"])
        self.assertIn("angular_velocity_exceeds_60_deg_s", res["issues"])

    def test_rejects_vergence_and_underdamped_spring(self) -> None:
        res = mod.evaluate_vr_pagecam_comfort({
            "vergence_m": 0.3,
            "damping_ratio": 0.65,
        })
        self.assertFalse(res["safe"])
        self.assertIn("vergence_out_of_clamp:0.3", res["issues"])
        self.assertIn("underdamped_spring_zeta:0.65", res["issues"])

    def test_rejects_vram_and_legacy_sapphire(self) -> None:
        res = mod.evaluate_vr_pagecam_comfort({
            "accent_hex": LEGACY_SAPPHIRE,
            "baker_vram_mib": 5120,
        })
        self.assertFalse(res["safe"])
        self.assertIn("forbidden_legacy_sapphire", res["issues"])
        self.assertIn("baker_vram_exceeds_4740_mib:5120", res["issues"])

    def test_rejects_nan_inf_bool_and_coppa_egress(self) -> None:
        res = mod.evaluate_vr_pagecam_comfort({
            "refresh_hz": True,
            "roll_deg": math.nan,
            "pitch_deg": math.inf,
            "yaw_deg": -math.inf,
            "angular_velocity_deg_s": math.nan,
            "vergence_m": math.nan,
            "damping_ratio": math.nan,
            "baker_vram_mib": -10,
            "coppa_egress_bytes": 4,
            "accent_hex": " #3C8527 ",
        })
        self.assertFalse(res["safe"])
        self.assertGreaterEqual(len(res["issues"]), 9)
        with self.assertRaises(TypeError):
            mod.evaluate_vr_pagecam_comfort(["not-a-mapping"])  # type: ignore[arg-type]


if __name__ == "__main__":
    unittest.main()
