# SPDX-License-Identifier: MIT
"""Unit tests for vr_kinetic_typography_comfort_governor (KTX-CVR-E1)."""

from __future__ import annotations

import math
import pathlib
import sys
import unittest

_BAKER_ROOT = str(pathlib.Path(__file__).resolve().parents[1] / "tools" / "rog-baker")
if _BAKER_ROOT not in sys.path:
    sys.path.insert(0, _BAKER_ROOT)

from chaos_vr_baker import vr_kinetic_typography_comfort_governor as vr  # noqa: E402


class TestVrKineticTypographyComfortGovernor(unittest.TestCase):
    def test_vection_downgrade_and_quest3_bounds(self) -> None:
        d = vr.audit_vr_kinetic_typography("TX24", depth_m=1.8, velocity_mps=0.2, refresh_hz=90)
        self.assertEqual((d.downgraded, d.effective_id, d.velocity_mps, d.renderer), (True, "TX09", 0.0, "msdf_static_reveal"))
        ok = vr.audit_vr_kinetic_typography("TX23", depth_m=2.0, velocity_mps=0.25, refresh_hz=120)
        self.assertFalse(ok.downgraded)
        self.assertEqual(ok.renderer, "msdf_spatial")
        with self.assertRaises(ValueError):
            vr.audit_vr_kinetic_typography("TX09", depth_m=0.6)
        with self.assertRaises(ValueError):
            vr.audit_vr_kinetic_typography("TX09", vram_mib=5000)

    def test_all_downgraded_and_boundary_effects(self) -> None:
        for eid in sorted(vr.VR_DOWNGRADED_EFFECTS):
            plan = vr.audit_vr_kinetic_typography(eid, depth_m=1.2, velocity_mps=0.35, refresh_hz=72, vram_mib=4740)
            self.assertTrue(plan.downgraded)
            self.assertEqual(plan.effective_id, "TX09")
            self.assertEqual(plan.velocity_mps, 0.0)
        for eid in ("TX01", "TX02", "TX09", "TX16", "TX23", "TX30", "TX35"):
            plan = vr.audit_vr_kinetic_typography(eid, depth_m=2.5, velocity_mps=0.0, refresh_hz=120, vram_mib=0)
            self.assertFalse(plan.downgraded)
            self.assertEqual(plan.effective_id, eid)

    def test_invalid_effect_ids_rejected(self) -> None:
        bad_ids = ("", "TX00", "TX37", "TX99", "TX9", "tx09", "TX09 ", " TX09", "TX09\n", "TX09\x00", "TX\u0660\u0669", None, 9)
        for bad in bad_ids:
            with self.assertRaises(ValueError) as ctx:
                vr.audit_vr_kinetic_typography(bad)  # type: ignore[arg-type]
            self.assertEqual(str(ctx.exception), "UNKNOWN_KINETIC_TEXT_EFFECT", repr(bad))

    def test_adversarial_numeric_and_bool_inputs_rejected(self) -> None:
        cases = [
            {"refresh_hz": True},
            {"refresh_hz": 90.0},
            {"refresh_hz": 60},
            {"vram_mib": True},
            {"vram_mib": 2048.0},
            {"vram_mib": -1},
            {"depth_m": True},
            {"depth_m": math.nan},
            {"depth_m": math.inf},
            {"depth_m": 10**400},
            {"depth_m": 2.51},
            {"velocity_mps": True},
            {"velocity_mps": math.nan},
            {"velocity_mps": -0.01},
            {"velocity_mps": 0.36},
        ]
        for kw in cases:
            with self.assertRaises(ValueError, msg=f"expected ValueError for {kw!r}"):
                vr.audit_vr_kinetic_typography("TX09", **kw)


if __name__ == "__main__":
    unittest.main()
