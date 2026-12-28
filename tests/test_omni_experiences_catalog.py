# SPDX-License-Identifier: MIT
from __future__ import annotations

import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "tools" / "rog-baker"))

from chaos_vr_baker.omni_experiences_catalog import (
    ALL_15_VR_MODALITIES,
    FORBIDDEN_ANDROID_PERMISSIONS,
    MAX_KID_PARALLAX_DEG,
    MAX_WCAG_FLASHES_PER_SEC,
    VERIFIED_TOP_10_SHOWCASE,
    build_preconform_ffmpeg_argv,
    classify_stream_projection,
    compute_spectator_mirror_budget,
)


class OmniExperiencesCatalogTests(unittest.TestCase):
    def test_all_15_modalities_are_unique(self) -> None:
        self.assertEqual(len(ALL_15_VR_MODALITIES), 15)
        self.assertEqual(len(set(ALL_15_VR_MODALITIES)), 15)

    def test_top_10_showcase_ranks_and_licenses(self) -> None:
        self.assertEqual(len(VERIFIED_TOP_10_SHOWCASE), 10)
        self.assertEqual([e.rank for e in VERIFIED_TOP_10_SHOWCASE], list(range(1, 11)))
        for entry in VERIFIED_TOP_10_SHOWCASE:
            self.assertIn(entry.modality, ALL_15_VR_MODALITIES)
            self.assertNotIn("NC", entry.spdx_license)
            self.assertTrue(entry.source_url.startswith(("https://", "chaosvr://builtin/")))

    def test_bennu_entry_enforces_licensed_music_strip(self) -> None:
        bennu = VERIFIED_TOP_10_SHOWCASE[3]
        self.assertIn("bennu", bennu.slug)
        self.assertTrue(bennu.strip_licensed_music)
        argv = build_preconform_ffmpeg_argv("bennu.mp4", "bennu.clean.mp4", "VR360_MONO", strip_audio=bennu.strip_licensed_music)
        self.assertIn("-an", argv)

    def test_detects_youtube_eac_mono_and_stereo(self) -> None:
        self.assertEqual(classify_stream_projection({"spherical_projection": "eac"}), "VR360_EAC")
        self.assertEqual(classify_stream_projection({"spherical_projection": "Equi-Angular Cubemap"}), "VR360_EAC")
        self.assertEqual(classify_stream_projection({"youtube_eac": True, "stereo_mode": "TB"}), "VR360_EAC_OU")
        self.assertEqual(classify_stream_projection({"youtube_eac": "false", "stereo_mode": "OUTDOOR"}), "FLAT_2D")
        self.assertEqual(classify_stream_projection({"view_count": "N/A"}), "FLAT_2D")
        self.assertEqual(classify_stream_projection({"view_count": float("inf"), "spherical_projection": "peace_360"}), "FLAT_2D")

    def test_detects_vr180_fisheye_and_mv_hevc(self) -> None:
        self.assertEqual(classify_stream_projection({"spherical_projection": "equidistant_fisheye"}), "VR180_FISHEYE_SBS")
        self.assertEqual(classify_stream_projection({"view_count": 2, "has_vexu_box": True}), "MV_HEVC_SPATIAL")

    def test_eac_preconform_uses_v360_lanczos(self) -> None:
        argv = build_preconform_ffmpeg_argv("in_eac.webm", "out_eq.mp4", "VR360_EAC")
        vf_idx = argv.index("-vf")
        self.assertIn("v360=eac:equirect:interp=lanczos", argv[vf_idx + 1])
        vaapi = build_preconform_ffmpeg_argv("in_eac.webm", "out_eq.mp4", "VR360_EAC", use_nvenc=False)
        self.assertIn("hevc_vaapi", vaapi)
        with self.assertRaises(ValueError):
            build_preconform_ffmpeg_argv("-bad.mp4", "out.mp4", "VR360_EAC")
        with self.assertRaises(ValueError):
            build_preconform_ffmpeg_argv("concat:a.mp4|b.mp4", "out.mp4", "VR360_EAC")

    def test_vr180_fisheye_preconform_filter(self) -> None:
        argv = build_preconform_ffmpeg_argv("raw_rf52.mp4", "vr180_sbs.mp4", "VR180_FISHEYE_SBS")
        vf_idx = argv.index("-vf")
        self.assertIn("v360=dfisheye:equirect:ih_fov=180:iv_fov=180:h_fov=180", argv[vf_idx + 1])

    def test_mv_hevc_multiview_hstack_filter_complex(self) -> None:
        argv = build_preconform_ffmpeg_argv("spatial_iphone.mov", "spatial_sbs.mp4", "MV_HEVC_SPATIAL")
        fc_idx = argv.index("-filter_complex")
        self.assertIn("[0:v:view:0][0:v:view:1]hstack=inputs=2[vout]", argv[fc_idx + 1])

    def test_spectator_mirror_throttles_on_thermal_tiers(self) -> None:
        self.assertEqual(compute_spectator_mirror_budget("NOMINAL")["fps"], 15)
        self.assertEqual(compute_spectator_mirror_budget("MODERATE")["fps"], 5)
        self.assertFalse(compute_spectator_mirror_budget("SEVERE")["enabled"])
        self.assertFalse(compute_spectator_mirror_budget("")["enabled"])

    def test_kid_safety_constants_locked(self) -> None:
        self.assertLessEqual(MAX_KID_PARALLAX_DEG, 1.5)
        self.assertEqual(MAX_WCAG_FLASHES_PER_SEC, 3)
        self.assertIn("android.permission.CAMERA", FORBIDDEN_ANDROID_PERMISSIONS)
        self.assertIn("android.permission.RECORD_AUDIO", FORBIDDEN_ANDROID_PERMISSIONS)


if __name__ == "__main__":
    unittest.main()
