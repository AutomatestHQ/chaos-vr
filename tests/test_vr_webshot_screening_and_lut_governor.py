# SPDX-License-Identifier: MIT
"""Unit tests for vr_webshot_screening_and_lut_governor (OPF-CVR-E1)."""
from __future__ import annotations

import pathlib
import sys
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[1]
BAKER_ROOT = ROOT / "tools" / "rog-baker"
if str(BAKER_ROOT) not in sys.path:
    sys.path.insert(0, str(BAKER_ROOT))

from chaos_vr_baker import vr_webshot_screening_and_lut_governor as vr


class TestVrWebShotScreeningAndLutGovernor(unittest.TestCase):
    def test_valid_lut_job_passes(self) -> None:
        res = vr.evaluate_vr_lut_job(17, 4, 2048)
        self.assertTrue(res["ok"])
        self.assertEqual(res["lut_entries"], 4913)
        res_max = vr.evaluate_vr_lut_job(33, 8, 4740)
        self.assertTrue(res_max["ok"])
        self.assertEqual(res_max["lut_entries"], 35937)

    def test_rejects_oversized_and_invalid_lut_dim(self) -> None:
        for bad_dim in (0, 1, -3, 65, True, 17.0):
            res = vr.evaluate_vr_lut_job(bad_dim, 2, 1024)  # type: ignore[arg-type]
            self.assertFalse(res["ok"])
            self.assertEqual(res["reason"], "lut_dim_out_of_bounds")

    def test_rejects_webgl_context_overflow_and_negative(self) -> None:
        for bad_ctx in (-1, 9, 12, True, 4.0):
            res = vr.evaluate_vr_lut_job(17, bad_ctx, 1024)  # type: ignore[arg-type]
            self.assertFalse(res["ok"])
            self.assertEqual(res["reason"], "webgl_context_cap_exceeded")

    def test_rejects_vram_budget_overflow_and_negative(self) -> None:
        for bad_vram in (-1, 4741, 6000, True, 1024.5):
            res = vr.evaluate_vr_lut_job(17, 2, bad_vram)  # type: ignore[arg-type]
            self.assertFalse(res["ok"])
            self.assertEqual(res["reason"], "vram_budget_exceeded")

    def test_stereo_frame_lock(self) -> None:
        self.assertTrue(vr.check_frame_lock_for_stereo_pair(0, 0))
        self.assertTrue(vr.check_frame_lock_for_stereo_pair(42, 42))
        self.assertFalse(vr.check_frame_lock_for_stereo_pair(42, 43))
        self.assertFalse(vr.check_frame_lock_for_stereo_pair(-1, -1))
        self.assertFalse(vr.check_frame_lock_for_stereo_pair(True, 1))  # type: ignore[arg-type]
        self.assertFalse(vr.check_frame_lock_for_stereo_pair(1, False))  # type: ignore[arg-type]
        self.assertFalse(vr.check_frame_lock_for_stereo_pair(1.0, 1.0))  # type: ignore[arg-type]


if __name__ == "__main__":
    unittest.main()
