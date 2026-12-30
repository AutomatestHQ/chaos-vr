# SPDX-License-Identifier: MIT
"""Unit tests for chaos_vr_baker.byte_cap_stereo_capture_guard."""

from __future__ import annotations

import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "tools" / "rog-baker"))

from chaos_vr_baker.byte_cap_stereo_capture_guard import validate_stereo_byte_cap_capture


class ByteCapStereoCaptureGuardTest(unittest.TestCase):
    def test_valid_sbs_mobile_and_pcvr(self) -> None:
        v1 = validate_stereo_byte_cap_capture(
            "sbs", 1920, 1080, 5_000_000, 7_864_320, 1.1, 2.0, "mobile_cardoo_60hz"
        )
        self.assertTrue(v1.passed)
        v2 = validate_stereo_byte_cap_capture(
            "ou", 1920, 1080, 6_000_000, 9_961_472, 0.8, 1.5, "rog_pcvr_90hz", projected_vram_mib=4_400
        )
        self.assertTrue(v2.passed)

    def test_rejects_bad_alignment_disparity_flash_and_vram(self) -> None:
        bad = validate_stereo_byte_cap_capture(
            "sbs", 1922, 1080, 9_000_000, 7_864_320, 2.1, 4.0, "rog_pcvr_90hz", projected_vram_mib=5_000
        )
        self.assertFalse(bad.passed)
        self.assertIn("sbs_width_not_divisible_by_4_yuv420p", bad.reasons)
        self.assertIn("exceeds_byte_cap", bad.reasons)
        self.assertIn("stereo_disparity_exceeds_1_5_deg", bad.reasons)
        self.assertIn("wcag_231_flash_rate_exceeded", bad.reasons)
        self.assertIn("exceeds_pcvr_vram_ceiling_4740mib", bad.reasons)


if __name__ == "__main__":
    unittest.main()
