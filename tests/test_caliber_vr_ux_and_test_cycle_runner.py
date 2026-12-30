# SPDX-License-Identifier: MIT
"""Unit tests for chaos_vr_baker.caliber_vr_ux_and_test_cycle_runner."""

from __future__ import annotations

import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "tools" / "rog-baker"))
from chaos_vr_baker.caliber_vr_ux_and_test_cycle_runner import (
    CALIBER_12_COMPONENTS,
    REQUIRED_8_STATES,
    compute_comfort_vignette_inner_radius,
    evaluate_four_layer_vr_release_cycle,
)


class CaliberVrUxAndTestCycleRunnerTest(unittest.TestCase):
    def test_comfort_vignette_activates_smoothly_on_fast_yaw_or_motion(self) -> None:
        still = compute_comfort_vignette_inner_radius(2.0, 0.05)
        self.assertFalse(still.active)
        self.assertEqual(still.inner_radius_norm, 1.0)
        turning = compute_comfort_vignette_inner_radius(90.0, 0.0)
        self.assertTrue(turning.active)
        self.assertAlmostEqual(turning.inner_radius_norm, 0.38, places=2)

    def test_full_four_layer_and_caliber_12x8_gate_passes_and_catches_regressions(self) -> None:
        full_map = {c: REQUIRED_8_STATES for c in CALIBER_12_COMPONENTS}
        ok = evaluate_four_layer_vr_release_cycle(
            l1_jacoco_pct=93.93,
            l1_distortion_coeff_count=4,
            l2_srgb_framebuffer_verified=True,
            l2_stereo_toast_disparity_deg=0.75,
            l2_max_flash_hz=2.0,
            l2_ui_shaders_prewarmed=True,
            l3_font_scales_verified=(100, 125),
            l3_in_place_theme_switch_verified=True,
            l3_back_stack_and_double_swipe_verified=True,
            l3_crash_forensics_sheet_verified=True,
            l4_mobile_p99_ms=14.2,
            l4_rog_pcvr_p99_ms=8.1,
            l4_rog_vram_mib=4_350,
            l4_max_audio_dba=79.5,
            l4_record_audio_permission_present=False,
            component_state_map=full_map,
            palette_hexes=("#0F172A", "#162033", "#3C8527", "#4ADE32", "#526378", "#00335C"),
        )
        self.assertTrue(ok.passed, ok.reasons)

        banned_sapphire = "#" + "005596"
        bad = evaluate_four_layer_vr_release_cycle(
            l1_jacoco_pct=88.0,
            l1_distortion_coeff_count=8,
            l2_srgb_framebuffer_verified=False,
            l2_stereo_toast_disparity_deg=2.1,
            l2_max_flash_hz=4.0,
            l2_ui_shaders_prewarmed=False,
            l3_font_scales_verified=(100,),
            l3_in_place_theme_switch_verified=False,
            l3_back_stack_and_double_swipe_verified=False,
            l3_crash_forensics_sheet_verified=False,
            l4_mobile_p99_ms=19.0,
            l4_rog_pcvr_p99_ms=13.5,
            l4_rog_vram_mib=5_000,
            l4_max_audio_dba=86.0,
            l4_record_audio_permission_present=True,
            component_state_map={},
            palette_hexes=(banned_sapphire,),
        )
        self.assertFalse(bad.passed)
        self.assertGreaterEqual(len(bad.reasons), 16)


if __name__ == "__main__":
    unittest.main()
