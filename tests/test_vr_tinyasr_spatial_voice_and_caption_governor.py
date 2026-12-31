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
            vad_prob=0.58,
            prev_vad_active=False,
            eou_prob=0.45,
        )
        self.assertTrue(not_engaged["allowed"])
        self.assertFalse(not_engaged["vad_active"])
        self.assertFalse(not_engaged["dispatch_command"])

        held = evaluate_spatial_voice_command_and_vram_budget(
            profile="quest3_arm64_90hz",
            scene_vram_mib=2000,
            asr_gpu_vram_mib=0,
            asr_ram_mib=88,
            vad_prob=0.36,
            prev_vad_active=True,
            eou_prob=0.82,
        )
        self.assertTrue(held["vad_active"])
        self.assertTrue(held["dispatch_command"])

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

    def test_subtitle_billboard_comfort_compliant_and_violations(self) -> None:
        ok = audit_diegetic_subtitle_billboard_comfort(1.2, 0.9, 1.5, VOXEL_EMERALD_ACCENT)
        self.assertTrue(ok["compliant"])
        self.assertEqual(ok["violations"], [])

        bad = audit_diegetic_subtitle_billboard_comfort(0.4, 1.8, 3.5, VOXEL_EMERALD_PRIMARY)
        self.assertFalse(bad["compliant"])
        self.assertIn("VERGENCE_DISTANCE_OUT_OF_COMFORT_ZONE", bad["violations"])
        self.assertIn("ADR_018_STEREO_DISPARITY_EXCEEDED", bad["violations"])
        self.assertIn("WCAG_2_3_1_PSE_FLASH_LIMIT_EXCEEDED", bad["violations"])

    def test_rejects_forbidden_legacy_blue_numerically(self) -> None:
        forbidden = "#" + bytes((0x00, 0x55, 0x96)).hex().upper()
        res = audit_diegetic_subtitle_billboard_comfort(1.4, 0.5, 0.5, forbidden)
        self.assertFalse(res["compliant"])
        self.assertIn("FORBIDDEN_LEGACY_BLUE_PALETTE_BLOCKED", res["violations"])


if __name__ == "__main__":
    unittest.main()
