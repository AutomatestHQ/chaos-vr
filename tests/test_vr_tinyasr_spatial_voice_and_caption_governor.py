# SPDX-License-Identifier: MIT
"""Unit tests for chaos_vr_baker.vr_tinyasr_spatial_voice_and_caption_governor."""

from __future__ import annotations

import pathlib
import sys
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[1]
BAKER_ROOT = ROOT / "tools" / "rog-baker"
if str(BAKER_ROOT) not in sys.path:
    sys.path.insert(0, str(BAKER_ROOT))

from chaos_vr_baker.vr_tinyasr_spatial_voice_and_caption_governor import (
    ROG_PCVR_MAX_VRAM_MIB,
    TINYASR_CPU_MAX_RAM_MIB,
    VOXEL_EMERALD_ACCENT,
    VOXEL_EMERALD_PRIMARY,
    audit_diegetic_subtitle_billboard_comfort,
    evaluate_spatial_voice_command_and_vram_budget,
)


class TestVrTinyAsrSpatialVoiceAndCaptionGovernor(unittest.TestCase):
    def test_constants_match_contract(self) -> None:
        self.assertEqual(ROG_PCVR_MAX_VRAM_MIB, 4740)
        self.assertEqual(TINYASR_CPU_MAX_RAM_MIB, 120)
        self.assertEqual(VOXEL_EMERALD_PRIMARY, "#3C8527")
        self.assertEqual(VOXEL_EMERALD_ACCENT, "#4ADE32")

    def test_blocks_any_gpu_vram_contention_for_tinyasr(self) -> None:
        res = evaluate_spatial_voice_command_and_vram_budget(
            profile="rog_pcvr_90hz",
            scene_vram_mib=4200,
            asr_gpu_vram_mib=16,
            asr_ram_mib=96,
            vad_prob=0.9,
            prev_vad_active=False,
            eou_prob=0.9,
        )
        self.assertFalse(res["allowed"])
        self.assertEqual(res["reason"], "ASR_GPU_VRAM_CONTENTION_BLOCKED")
        self.assertFalse(res["dispatch_command"])

    def test_enforces_scene_vram_and_cpu_ram_budgets(self) -> None:
        at_limit = evaluate_spatial_voice_command_and_vram_budget(
            profile="  ROG_PCVR_90HZ  ",
            scene_vram_mib=4740,
            asr_gpu_vram_mib=0,
            asr_ram_mib=120,
            vad_prob=0.60,
            prev_vad_active=False,
            eou_prob=0.51,
        )
        self.assertTrue(at_limit["allowed"])
        self.assertEqual(at_limit["reason"], "SPATIAL_VOICE_DISPATCH_READY")
        self.assertEqual(at_limit["refresh_hz"], 90)
        self.assertEqual(at_limit["cpu_simd_path"], "x86_64_avx2")
        self.assertTrue(at_limit["vad_active"])
        self.assertTrue(at_limit["dispatch_command"])

        over_vram = evaluate_spatial_voice_command_and_vram_budget(
            profile="rog_pcvr_90hz",
            scene_vram_mib=4741,
            asr_gpu_vram_mib=0,
            asr_ram_mib=90,
            vad_prob=0.8,
            prev_vad_active=False,
            eou_prob=0.8,
        )
        self.assertFalse(over_vram["allowed"])
        self.assertEqual(over_vram["reason"], "SCENE_VRAM_BUDGET_EXCEEDED")

        over_ram = evaluate_spatial_voice_command_and_vram_budget(
            profile="quest3_arm64_120hz",
            scene_vram_mib=2100,
            asr_gpu_vram_mib=0,
            asr_ram_mib=121,
            vad_prob=0.8,
            prev_vad_active=False,
            eou_prob=0.8,
        )
        self.assertFalse(over_ram["allowed"])
        self.assertEqual(over_ram["reason"], "TINYASR_CPU_RAM_BUDGET_EXCEEDED")

    def test_schmitt_vad_hysteresis_and_eou_dispatch(self) -> None:
        not_engaged = evaluate_spatial_voice_command_and_vram_budget(
            profile="quest3_arm64_90hz",
            scene_vram_mib=2000,
            asr_gpu_vram_mib=0,
            asr_ram_mib=88,
            vad_prob=0.59,
            prev_vad_active=False,
            eou_prob=0.45,
        )
        self.assertTrue(not_engaged["allowed"])
        self.assertEqual(not_engaged["reason"], "OPEN_TURN_HOLD")
        self.assertFalse(not_engaged["vad_active"])
        self.assertFalse(not_engaged["dispatch_command"])

        held = evaluate_spatial_voice_command_and_vram_budget(
            profile="quest3_arm64_90hz",
            scene_vram_mib=2000,
            asr_gpu_vram_mib=0,
            asr_ram_mib=88,
            vad_prob=0.35,
            prev_vad_active=True,
            eou_prob=0.82,
        )
        self.assertTrue(held["vad_active"])
        self.assertTrue(held["dispatch_command"])
        self.assertEqual(held["reason"], "SPATIAL_VOICE_DISPATCH_READY")

        released = evaluate_spatial_voice_command_and_vram_budget(
            profile="quest3_arm64_90hz",
            scene_vram_mib=2000,
            asr_gpu_vram_mib=0,
            asr_ram_mib=88,
            vad_prob=0.34,
            prev_vad_active=True,
            eou_prob=0.5,
        )
        self.assertFalse(released["vad_active"])
        self.assertFalse(released["dispatch_command"])
        self.assertEqual(released["reason"], "OPEN_TURN_HOLD")

    def test_fails_closed_on_invalid_profile_and_nonfinite_negative_bool_telemetry(self) -> None:
        bad_prof = evaluate_spatial_voice_command_and_vram_budget(
            profile="unknown_hmd",
            scene_vram_mib=1000,
            asr_gpu_vram_mib=0,
            asr_ram_mib=50,
            vad_prob=0.8,
            prev_vad_active=False,
            eou_prob=0.8,
        )
        self.assertFalse(bad_prof["allowed"])
        self.assertEqual(bad_prof["reason"], "UNSUPPORTED_VR_PROFILE")

        none_prof = evaluate_spatial_voice_command_and_vram_budget(
            profile=None,  # type: ignore[arg-type]
            scene_vram_mib=1000,
            asr_gpu_vram_mib=0,
            asr_ram_mib=50,
            vad_prob=0.8,
            prev_vad_active=False,
            eou_prob=0.8,
        )
        self.assertFalse(none_prof["allowed"])
        self.assertEqual(none_prof["reason"], "UNSUPPORTED_VR_PROFILE")

        bad_cases = [
            dict(scene_vram_mib=-1, asr_gpu_vram_mib=0, asr_ram_mib=50, vad_prob=0.7, eou_prob=0.7),
            dict(scene_vram_mib=1000, asr_gpu_vram_mib=-4, asr_ram_mib=50, vad_prob=0.7, eou_prob=0.7),
            dict(scene_vram_mib=1000, asr_gpu_vram_mib=0, asr_ram_mib=-10, vad_prob=0.7, eou_prob=0.7),
            dict(scene_vram_mib=True, asr_gpu_vram_mib=0, asr_ram_mib=50, vad_prob=0.7, eou_prob=0.7),
            dict(scene_vram_mib=1000, asr_gpu_vram_mib=0, asr_ram_mib=50, vad_prob=float("nan"), eou_prob=0.7),
            dict(scene_vram_mib=1000, asr_gpu_vram_mib=0, asr_ram_mib=50, vad_prob=float("inf"), eou_prob=0.7),
            dict(scene_vram_mib=1000, asr_gpu_vram_mib=0, asr_ram_mib=50, vad_prob=1.2, eou_prob=0.7),
            dict(scene_vram_mib=1000, asr_gpu_vram_mib=0, asr_ram_mib=50, vad_prob=0.7, eou_prob=float("nan")),
            dict(scene_vram_mib=1000, asr_gpu_vram_mib=0, asr_ram_mib=50, vad_prob=0.7, eou_prob=float("inf")),
            dict(scene_vram_mib=1000, asr_gpu_vram_mib=0, asr_ram_mib=50, vad_prob=0.7, eou_prob=-0.1),
            dict(scene_vram_mib=1000, asr_gpu_vram_mib=0, asr_ram_mib=50, vad_prob=0.7, eou_prob=True),
        ]
        for kwargs in bad_cases:
            res = evaluate_spatial_voice_command_and_vram_budget(
                profile="quest3_arm64_90hz",
                prev_vad_active=False,
                **kwargs,  # type: ignore[arg-type]
            )
            self.assertFalse(res["allowed"], kwargs)
            self.assertEqual(res["reason"], "INVALID_TELEMETRY_INPUT", kwargs)
            self.assertFalse(res["dispatch_command"], kwargs)

    def test_subtitle_billboard_comfort_compliant_and_violations(self) -> None:
        ok = audit_diegetic_subtitle_billboard_comfort(1.2, 0.9, 1.5, VOXEL_EMERALD_ACCENT)
        self.assertTrue(ok["compliant"])
        self.assertEqual(ok["violations"], [])

        edges_ok = audit_diegetic_subtitle_billboard_comfort(0.65, 1.5, 3.0, VOXEL_EMERALD_PRIMARY)
        self.assertTrue(edges_ok["compliant"])
        edges_hi = audit_diegetic_subtitle_billboard_comfort(2.20, 0.0, 0.0, VOXEL_EMERALD_PRIMARY)
        self.assertTrue(edges_hi["compliant"])

        bad = audit_diegetic_subtitle_billboard_comfort(0.4, 1.8, 3.5, VOXEL_EMERALD_PRIMARY)
        self.assertFalse(bad["compliant"])
        self.assertIn("VERGENCE_DISTANCE_OUT_OF_COMFORT_ZONE", bad["violations"])
        self.assertIn("ADR_018_STEREO_DISPARITY_EXCEEDED", bad["violations"])
        self.assertIn("WCAG_2_3_1_PSE_FLASH_LIMIT_EXCEEDED", bad["violations"])

        nonfinite = audit_diegetic_subtitle_billboard_comfort(
            float("nan"), float("nan"), -2.0, ""
        )
        self.assertFalse(nonfinite["compliant"])
        self.assertIn("VERGENCE_DISTANCE_OUT_OF_COMFORT_ZONE", nonfinite["violations"])
        self.assertIn("ADR_018_STEREO_DISPARITY_EXCEEDED", nonfinite["violations"])
        self.assertIn("WCAG_2_3_1_PSE_FLASH_LIMIT_EXCEEDED", nonfinite["violations"])
        self.assertIn("INVALID_ACCENT_HEX_COLOR", nonfinite["violations"])

        inf_neg = audit_diegetic_subtitle_billboard_comfort(
            2.21, float("-inf"), float("inf"), None  # type: ignore[arg-type]
        )
        self.assertFalse(inf_neg["compliant"])
        self.assertEqual(len(inf_neg["violations"]), 4)

    def test_rejects_forbidden_legacy_blue_and_legacy_caliber_palettes(self) -> None:
        forbidden = "#" + bytes((0x00, 0x55, 0x96)).hex().upper()
        res = audit_diegetic_subtitle_billboard_comfort(1.4, 0.5, 0.5, forbidden)
        self.assertFalse(res["compliant"])
        self.assertIn("FORBIDDEN_LEGACY_BLUE_PALETTE_BLOCKED", res["violations"])

        lower_no_hash = bytes((0x00, 0x55, 0x96)).hex().lower()
        res_lower = audit_diegetic_subtitle_billboard_comfort(1.4, 0.5, 0.5, lower_no_hash)
        self.assertFalse(res_lower["compliant"])
        self.assertIn("FORBIDDEN_LEGACY_BLUE_PALETTE_BLOCKED", res_lower["violations"])

        legacy_blue_2 = "#" + bytes((0x2F, 0x7D, 0xFF)).hex().upper()
        res_legacy = audit_diegetic_subtitle_billboard_comfort(1.4, 0.5, 0.5, legacy_blue_2)
        self.assertFalse(res_legacy["compliant"])
        self.assertIn("FORBIDDEN_LEGACY_BLUE_PALETTE_BLOCKED", res_legacy["violations"])


if __name__ == "__main__":
    unittest.main()
