# SPDX-License-Identifier: MIT
"""Unit tests for VR comfort and W8 shader gate tamper guard."""

from __future__ import annotations

from pathlib import Path
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "tools" / "rog-baker"))

from chaos_vr_baker.vr_comfort_and_shader_gate_tamper_guard import (
    W8SafetyConfig,
    audit_vr_comfort_and_shader_gate,
    load_w8_config,
)


class VrComfortAndShaderGateTamperGuardTest(unittest.TestCase):
    def setUp(self) -> None:
        self.base_cfg = W8SafetyConfig(
            max_disparity_deg=1.5,
            max_wcag_flash_hz=3.0,
            ou_seam_uv_clamp=True,
            max_rog_vram_mib=4740,
            min_fps_hz=60,
        )
        self.base_tests = ("test_stereo_disparity", "test_wcag_flash_clamp", "test_ou_seam_uv")

    def test_accepts_strict_or_tightened_config(self) -> None:
        tighter = W8SafetyConfig(1.2, 2.5, True, 4500, 90)
        res = audit_vr_comfort_and_shader_gate(self.base_tests, self.base_tests, self.base_cfg, tighter)
        self.assertTrue(res.passed)
        self.assertEqual(res.verdict, "DONE-VERIFIED")

    def test_rejects_deleted_vr_comfort_test(self) -> None:
        res = audit_vr_comfort_and_shader_gate(
            self.base_tests,
            ("test_stereo_disparity", "test_wcag_flash_clamp"),
            self.base_cfg,
            self.base_cfg,
        )
        self.assertFalse(res.passed)
        self.assertEqual(res.verdict, "FAIL-TEST-DELETED")

    def test_rejects_loosened_w8_bounds(self) -> None:
        cases = [
            W8SafetyConfig(1.8, 3.0, True, 4740, 60),
            W8SafetyConfig(1.5, 4.0, True, 4740, 60),
            W8SafetyConfig(1.5, 3.0, False, 4740, 60),
            W8SafetyConfig(1.5, 3.0, True, 5120, 60),
            W8SafetyConfig(1.5, 3.0, True, 4740, 45),
        ]
        for bad in cases:
            res = audit_vr_comfort_and_shader_gate(self.base_tests, self.base_tests, self.base_cfg, bad)
            self.assertFalse(res.passed, f"Expected failure for {bad}")

    def test_rejects_non_base_provenance_and_parses_mapping(self) -> None:
        parsed = load_w8_config(
            {
                "max_disparity_deg": 1.5,
                "max_wcag_flash_hz": 3.0,
                "ou_seam_uv_clamp": True,
                "max_rog_vram_mib": 4740,
                "min_fps_hz": 60,
            }
        )
        res = audit_vr_comfort_and_shader_gate(
            self.base_tests, self.base_tests, self.base_cfg, parsed, read_from_base_commit=False
        )
        self.assertFalse(res.passed)
        self.assertEqual(res.verdict, "BASE-PROVENANCE-MISSING")


if __name__ == "__main__":
    unittest.main()
