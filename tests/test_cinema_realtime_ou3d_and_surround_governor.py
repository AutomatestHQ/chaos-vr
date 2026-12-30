#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Verification suite for Chaos VR Wave CMC Real-Time Cinema Media Core."""

from __future__ import annotations

import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "tools" / "rog-baker"))
from chaos_vr_baker.cinema_realtime_ou3d_and_surround_governor import (  # noqa: E402
    clamp_divergence_for_w8_comfort,
    compute_max_angular_disparity_deg,
    push_pull_disocclusion_fill,
    simulate_cinema_upmix_71,
    validate_cinema_media_pipeline,
)


class TestCinemaRealtimeOu3dAndSurroundGovernor(unittest.TestCase):
    def test_multi_dot_9gb_mkv_51_direct_cinema_pipeline(self) -> None:
        res = validate_cinema_media_pipeline(
            uri_filename="Batman.V.Superman.Dawn.of.Justice.2016.1080p.AAC5.1-[YTS.MX].mkv",
            mime_type="application/octet-stream",
            width=1920,
            height=2160,
            audio_channels=6,
            requested_divergence_uv=0.025,
            hfov_deg=96.0,
        )
        self.assertTrue(res["ok"], res["errors"])
        self.assertLessEqual(res["max_disparity_deg"], 1.5)
        self.assertEqual(res["surround_engine"], "TRUE_HRTF_71")
        self.assertTrue(res["direct_cinema_inserted"])

    def test_stereo_2ch_engages_simulated_cinema_upmix_with_center_dialogue_lock(self) -> None:
        bed_speech = simulate_cinema_upmix_71(0.6, 0.6)
        self.assertGreater(bed_speech[2], 0.50)
        self.assertAlmostEqual(bed_speech[4], 0.0, places=6)
        bed_wide = simulate_cinema_upmix_71(0.7, -0.5)
        self.assertGreater(abs(bed_wide[4]), 0.15)
        self.assertGreater(abs(bed_wide[6]), 0.10)

    def test_disocclusion_fill_ignores_foreground_mask(self) -> None:
        filled = push_pull_disocclusion_fill(bg_left=0.90, bg_right=0.18, fg_mask=1.0)
        self.assertAlmostEqual(filled, 0.18, places=5)

    def test_w8_comfort_clamp_caps_excessive_divergence(self) -> None:
        clamped = clamp_divergence_for_w8_comfort(0.08, hfov_deg=100.0)
        self.assertAlmostEqual(compute_max_angular_disparity_deg(clamped, 100.0), 1.5, places=5)

    def test_mod4_ou_height_and_vram_ceiling_enforced(self) -> None:
        bad = validate_cinema_media_pipeline(
            uri_filename="clip.mp4",
            mime_type="video/mp4",
            width=1920,
            height=2162,
            audio_channels=2,
            requested_divergence_uv=0.01,
            vram_mib=4900,
        )
        self.assertFalse(bad["ok"])
        self.assertIn("ou_output_requires_mod2_width_mod4_height", bad["errors"])
        self.assertIn("pcvr_vram_exceeded", bad["errors"])


if __name__ == "__main__":
    unittest.main()
