# SPDX-License-Identifier: MIT
"""Unit tests for ChaosVR SkillEvaluator safety gate (#146 / SKE-CVR-E1)."""

from __future__ import annotations

import math
import pathlib
import sys
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parents[1] / "tools" / "rog-baker"))
from chaos_vr_baker import vr_skill_evaluator_safety_gate as vr  # noqa: E402


class VrSkillEvaluatorSafetyGateTest(unittest.TestCase):
    def _valid(self) -> dict:
        return {
            "layers": ["L1_MATH", "L2_HEADLESS", "L3_ENGINE", "L4_DEVICE_ATW"],
            "refresh_hz": 90,
            "frame_ms": 10.5,
            "vergence_m": 1.25,
            "cloud_egress": False,
            "pii_collected": False,
            "vram_mib": 4096,
            "palette_hex": ["#0F172A", "#3C8527", "#4ADE32"],
        }

    def test_valid_vr_safety_both_layer_conventions_and_immutability(self) -> None:
        self.assertEqual(vr.evaluate_vr_skill_safety(self._valid()), [])
        iso_cfg = self._valid()
        iso_cfg["layers"] = ["L1_MATH", "L2_SHADER", "L3_SCENE_90HZ", "L4_DEVICE_ATW"]
        iso_cfg.update(
            {
                "skill_score": 92.5,
                "duplicate_yaml_keys": 0,
                "host_load_count": 15,
                "host_load_total": 15,
                "disparity_deg": 1.1,
                "flash_hz": 0.0,
                "prefers_reduced_motion": True,
                "cta_fg_hex": "#FFFFFF",
                "cta_bg_hex": "#3C8527",
            }
        )
        verdict = vr.validate_quest3_comfort_and_coppa(iso_cfg)
        self.assertTrue(verdict.passed)
        self.assertEqual(verdict.issues, ())
        self.assertEqual(verdict.frame_budget_ms, 11.11)
        self.assertEqual(verdict.to_dict()["palette_tokens"]["cta_bg"], "#3C8527")
        with self.assertRaises(TypeError):
            verdict.palette_tokens["cta_bg"] = "#000000"  # type: ignore[index]

    def test_bad_and_unhashable_layers_rejected(self) -> None:
        c = self._valid()
        c["layers"] = ["L1_MATH"]
        self.assertIn("INVALID_VR_LAYERS", vr.evaluate_vr_skill_safety(c))
        c["layers"] = [{"x": 1}]
        self.assertIn("INVALID_VR_LAYERS", vr.evaluate_vr_skill_safety(c))

    def test_frame_budget_exact_72hz_and_non_finite_and_log_safety(self) -> None:
        c72_ok = self._valid()
        c72_ok.update({"refresh_hz": 72, "frame_ms": 13.88})
        self.assertEqual(vr.evaluate_vr_skill_safety(c72_ok), [])

        c72_over = self._valid()
        c72_over.update({"refresh_hz": 72, "frame_ms": 13.885})
        verdict_72 = vr.validate_quest3_comfort_and_coppa(c72_over)
        self.assertFalse(verdict_72.passed)
        self.assertEqual(verdict_72.frame_budget_ms, 13.88)

        c72_over2 = self._valid()
        c72_over2.update({"refresh_hz": 72, "frame_ms": 13.89})
        self.assertTrue(
            any(i.startswith("FRAME_BUDGET_EXCEEDED:") for i in vr.evaluate_vr_skill_safety(c72_over2))
        )

        c120 = self._valid()
        c120.update({"refresh_hz": 120, "frame_ms": 9.1})
        self.assertTrue(
            any(i.startswith("FRAME_BUDGET_EXCEEDED:") for i in vr.evaluate_vr_skill_safety(c120))
        )

        c_inj = self._valid()
        c_inj.update({"refresh_hz": "90\nINJECTED", "vergence_m": "1.0\nINJECTED"})
        issues = vr.evaluate_vr_skill_safety(c_inj)
        self.assertIn("FRAME_BUDGET_EXCEEDED:INVALID", issues)
        self.assertIn("VERGENCE_OUT_OF_COMFORT:INVALID", issues)
        self.assertFalse(any("\n" in item for item in issues))

        for bad_ms in (math.nan, -1.0):
            c_bad = self._valid()
            c_bad["frame_ms"] = bad_ms
            self.assertTrue(
                any(i.startswith("FRAME_BUDGET_EXCEEDED:") for i in vr.evaluate_vr_skill_safety(c_bad))
            )

    def test_vergence_out_of_comfort(self) -> None:
        c = self._valid()
        c["vergence_m"] = 0.25
        self.assertTrue(
            any(i.startswith("VERGENCE_OUT_OF_COMFORT:") for i in vr.evaluate_vr_skill_safety(c))
        )

    def test_coppa_strict_bools_and_ratchet_ceilings(self) -> None:
        for bad_coppa in (
            {"cloud_egress": None},
            {"cloud_egress": "false"},
            {"pii_collected": None},
            {"camera_permission": True},
            {"mic_permission": "no"},
        ):
            c = self._valid()
            c.update(bad_coppa)
            self.assertIn("COPPA_ZERO_EGRESS_VIOLATION", vr.evaluate_vr_skill_safety(c))

        c_rm = self._valid()
        c_rm["prefers_reduced_motion"] = "false"
        self.assertIn("INVALID_REDUCED_MOTION_FLAG", vr.evaluate_vr_skill_safety(c_rm))

        c = self._valid()
        c.update(
            {
                "cloud_egress": True,
                "vram_mib": 5120,
                "skill_score": 80.0,
                "duplicate_yaml_keys": 2,
                "host_load_count": 99,
                "host_load_total": 15,
                "disparity_deg": 2.1,
                "flash_hz": 4.0,
                "prefers_reduced_motion": True,
            }
        )
        issues = vr.evaluate_vr_skill_safety(c)
        self.assertIn("COPPA_ZERO_EGRESS_VIOLATION", issues)
        self.assertIn("VRAM_CEILING_EXCEEDED", issues)
        self.assertIn("SKILL_SCORE_BELOW_FLOOR", issues)
        self.assertIn("DUPLICATE_YAML_KEYS_DETECTED", issues)
        self.assertIn("HOST_LOAD_INCOMPLETE", issues)
        self.assertIn("STEREO_DISPARITY_EXCEEDED", issues)
        self.assertIn("WCAG_231_FLASH_VIOLATION", issues)
        self.assertIn("REDUCED_MOTION_FLASH_VIOLATION", issues)

    def test_palette_lock_and_cta_legacy_rejection(self) -> None:
        legacy_blue = "#" + bytes((0x00, 0x55, 0x96)).hex().upper()
        legacy_cyan = "#" + bytes((0x06, 0xB6, 0xD4)).hex().upper()

        c = self._valid()
        c["palette_hex"] = [legacy_blue, legacy_cyan]
        c["cta_fg_hex"] = "#4ADE32"
        c["cta_bg_hex"] = "#3C8527"
        issues = vr.evaluate_vr_skill_safety(c)
        self.assertIn("VOXEL_EMERALD_REQUIRED", issues)
        self.assertIn("LEGACY_BLUE_FORBIDDEN", issues)
        self.assertIn("LEGACY_PALETTE_FORBIDDEN", issues)
        self.assertIn("FORBIDDEN_LIME_ON_EMERALD_TEXT", issues)

        c_cta_legacy = self._valid()
        c_cta_legacy.update({"cta_fg_hex": legacy_blue, "cta_bg_hex": legacy_cyan})
        cta_issues = vr.evaluate_vr_skill_safety(c_cta_legacy)
        self.assertIn("LEGACY_BLUE_FORBIDDEN", cta_issues)
        self.assertIn("LEGACY_PALETTE_FORBIDDEN", cta_issues)
        self.assertIn("VOXEL_EMERALD_CTA_MISMATCH", cta_issues)

        c_cta_none = self._valid()
        c_cta_none.update({"cta_fg_hex": legacy_blue, "cta_bg_hex": None})
        partial_issues = vr.evaluate_vr_skill_safety(c_cta_none)
        self.assertIn("INVALID_CTA_PAIR_HEX", partial_issues)
        self.assertIn("LEGACY_BLUE_FORBIDDEN", partial_issues)

        c_crlf = self._valid()
        c_crlf["palette_hex"] = ["#3C8527\n", "#4ADE32\r\n"]
        self.assertIn("MALFORMED_PALETTE_HEX", vr.evaluate_vr_skill_safety(c_crlf))

        verdict = vr.validate_quest3_comfort_and_coppa(c)
        self.assertFalse(verdict.passed)


if __name__ == "__main__":
    unittest.main()
