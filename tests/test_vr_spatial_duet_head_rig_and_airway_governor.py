# SPDX-License-Identifier: MIT
"""Unit tests for vr_spatial_duet_head_rig_and_airway_governor (ADR-CVS-CVR-009)."""
from __future__ import annotations

import math
import pathlib
import sys
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[1]
BAKER_ROOT = ROOT / "tools" / "rog-baker"
if str(BAKER_ROOT) not in sys.path:
    sys.path.insert(0, str(BAKER_ROOT))

from chaos_vr_baker import vr_spatial_duet_head_rig_and_airway_governor as mod


class TestVrSpatialDuet(unittest.TestCase):
    def test_upsample_60_to_120hz(self) -> None:
        up = mod.upsample_articulatory_telemetry([0.0, 1.0], 120)
        self.assertEqual(len(up), 3)
        self.assertAlmostEqual(up[1], 0.5)
        self.assertEqual(mod.upsample_articulatory_telemetry([0.25], 90), [0.25])
        self.assertEqual(mod.upsample_articulatory_telemetry([], 72), [])

    def test_invalid_refresh_rate_and_non_finite_samples_rejected(self) -> None:
        with self.assertRaises(ValueError):
            mod.upsample_articulatory_telemetry([0.0, 1.0], 144)
        with self.assertRaises(ValueError):
            mod.upsample_articulatory_telemetry([0.0, 1.0], True)  # type: ignore[arg-type]
        with self.assertRaises(ValueError):
            mod.upsample_articulatory_telemetry([0.0, math.nan], 90)
        with self.assertRaises(ValueError):
            mod.upsample_articulatory_telemetry([0.0, True], 90)  # type: ignore[list-item]

    def test_valid_comfort_envelope(self) -> None:
        res = mod.validate_spatial_duet_envelope(
            azimuth_deg=-30.0,
            spl_dba=78.0,
            true_peak_dbtp=-1.5,
            vergence_m=1.2,
            disparity_deg=0.8,
            glow_pulse_hz=1.5,
        )
        self.assertTrue(res["ok"])
        self.assertEqual(res["palette"], ["#3C8527", "#4ADE32"])

    def test_rejects_comfort_and_coppa_violations(self) -> None:
        res = mod.validate_spatial_duet_envelope(
            azimuth_deg=85.0,
            spl_dba=88.0,
            true_peak_dbtp=-0.2,
            vergence_m=0.2,
            disparity_deg=2.2,
            glow_pulse_hz=5.0,
            coppa_egress=True,
            vram_mib=4900,
        )
        self.assertFalse(res["ok"])
        self.assertEqual(len(res["errors"]), 7)

    def test_rejects_nan_negative_and_bool_inputs(self) -> None:
        res = mod.validate_spatial_duet_envelope(
            azimuth_deg=math.nan,
            spl_dba=math.nan,
            true_peak_dbtp=-1.5,
            vergence_m=math.inf,
            disparity_deg=-0.1,
            glow_pulse_hz=-1.0,
            coppa_egress=0,  # type: ignore[arg-type]
            vram_mib=True,  # type: ignore[arg-type]
        )
        self.assertFalse(res["ok"])
        self.assertEqual(len(res["errors"]), 7)


if __name__ == "__main__":
    unittest.main()
