# SPDX-License-Identifier: MIT
"""Unit tests for vr_spatial_uiux101_gaze_affordance_and_optical_governor (#156 / UXD-CVR-E1)."""

from __future__ import annotations

import math
import pathlib
import sys
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parents[1] / "tools" / "rog-baker"))
from chaos_vr_baker import (  # noqa: E402
    vr_spatial_uiux101_gaze_affordance_and_optical_governor as v,
)


class TestChaosVrSpatialUiUx101(unittest.TestCase):
    def test_quest3_and_rog_comfort_and_optical_vergence(self) -> None:
        ok = v.evaluate_spatial_uiux101_hud(
            vergence_depth_m=1.2,
            stereo_disparity_deg=0.8,
            gaze_to_cta_angle_deg=8.5,
            pulse_hz=1.5,
            mipmap_levels=6,
            play_glyph_angular_nudge_deg=0.45,
            skybox_blurhash_len=28,
            vram_mib=3200,
        )
        self.assertTrue(ok["ok"])
        self.assertEqual(ok["violations"], [])
        self.assertGreater(ok["optical_nudge_mm_at_depth"], 0.0)
        self.assertEqual(ok["brand_emblem_tokens"], ("#3C8527", "#4ADE32"))
        self.assertEqual(ok["caliber_async_action"]["press_scale"], 0.97)

        bad = v.evaluate_spatial_uiux101_hud(
            vergence_depth_m=0.2,
            stereo_disparity_deg=2.4,
            gaze_to_cta_angle_deg=32.0,
            pulse_hz=5.0,
            mipmap_levels=1,
            play_glyph_angular_nudge_deg=0.0,
            skybox_blurhash_len=0,
            vram_mib=5200,
            uses_raw_hex_in_shader_ui=True,
        )
        self.assertFalse(bad["ok"])
        self.assertEqual(len(bad["violations"]), 9)

    def test_shoelace_offset_blurhash_sizeflag_and_reduced_motion(self) -> None:
        self.assertAlmostEqual(v.shoelace_play_triangle_offset_px(48.0), 4.0, places=4)
        valid_bh = "LEHV6nWB2yk8pyo0adR*.7kCMdnj"
        self.assertEqual(len(valid_bh), 28)
        self.assertTrue(v.is_valid_skybox_blurhash(valid_bh))
        self.assertFalse(v.is_valid_skybox_blurhash("too-short"))
        self.assertFalse(v.is_valid_skybox_blurhash(" " * 28))
        # sizeFlag='0' encodes 1x1 (expected length 6, not 28) -> must be rejected
        self.assertFalse(v.is_valid_skybox_blurhash("0" * 28))

        rm_bad = v.evaluate_spatial_uiux101_hud(
            vergence_depth_m=1.2,
            stereo_disparity_deg=0.8,
            gaze_to_cta_angle_deg=5.0,
            pulse_hz=4.0,
            mipmap_levels=4,
            play_glyph_angular_nudge_deg=0.45,
            skybox_blurhash_len=28,
            skybox_blurhash="0" * 28,
            vram_mib=4000,
            prefers_reduced_motion=True,
        )
        self.assertFalse(rm_bad["ok"])
        self.assertIn("WCAG_2_3_1_FLASH_RATE_VIOLATION", rm_bad["violations"])
        self.assertIn("REDUCED_MOTION_PULSE_VIOLATION", rm_bad["violations"])
        self.assertIn("SKYBOX_LQIP_PREWARM_MISSING", rm_bad["violations"])
        self.assertEqual(rm_bad["caliber_async_action"]["press_scale"], 1.0)
        self.assertEqual(rm_bad["caliber_async_action"]["optical_swap_ms"], 0)

    def test_palette_guard_reports_all_violations_and_rejects_non_finite(self) -> None:
        legacy_blue = "#" + bytes((0x00, 0x55, 0x96)).hex().upper()
        combined = v.evaluate_spatial_uiux101_hud(
            vergence_depth_m=1.2,
            stereo_disparity_deg=0.8,
            gaze_to_cta_angle_deg=5.0,
            pulse_hz=0.0,
            mipmap_levels=4,
            play_glyph_angular_nudge_deg=0.45,
            skybox_blurhash_len=28,
            vram_mib=3000,
            cta_bg_hex="#3C8527",
            cta_text_hex="#4ADE32",
            canvas_hex=legacy_blue,
        )
        self.assertFalse(combined["ok"])
        self.assertIn("FORBIDDEN_PALETTE_TOKEN", combined["violations"])
        self.assertIn("FORBIDDEN_LIME_ON_EMERALD_TEXT", combined["violations"])
        self.assertIn("VOXEL_EMERALD_PALETTE_MISMATCH", combined["violations"])

        # Malformed sibling token must NOT mask FORBIDDEN_LIME_ON_EMERALD_TEXT, CRLF rejected, extreme depth stays finite
        masked = v.evaluate_spatial_uiux101_hud(
            vergence_depth_m=1e308,
            stereo_disparity_deg=0.8,
            gaze_to_cta_angle_deg=5.0,
            pulse_hz=0.0,
            mipmap_levels=4,
            play_glyph_angular_nudge_deg=0.0,
            skybox_blurhash_len=28,
            vram_mib=3000,
            cta_bg_hex="#3C8527",
            cta_text_hex="#4ADE32",
            beacon_hex="#4ADE32\n",
        )
        self.assertFalse(masked["ok"])
        self.assertTrue(math.isfinite(masked["optical_nudge_mm_at_depth"]))
        self.assertIn("FORBIDDEN_PALETTE_TOKEN", masked["violations"])
        self.assertIn("FORBIDDEN_LIME_ON_EMERALD_TEXT", masked["violations"])
        self.assertIn("VOXEL_EMERALD_PALETTE_MISMATCH", masked["violations"])

        with self.assertRaises(ValueError):
            v.evaluate_spatial_uiux101_hud(
                vergence_depth_m=math.inf,
                stereo_disparity_deg=0.8,
                gaze_to_cta_angle_deg=5.0,
                pulse_hz=0.0,
                mipmap_levels=4,
                play_glyph_angular_nudge_deg=0.45,
                skybox_blurhash_len=28,
                vram_mib=3000,
            )


if __name__ == "__main__":
    unittest.main()
