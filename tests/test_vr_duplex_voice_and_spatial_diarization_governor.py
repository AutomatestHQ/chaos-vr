# SPDX-License-Identifier: MIT
"""Unit tests for VR duplex voice and spatial diarization governor (QA4-CVR-E1)."""

from __future__ import annotations

import math
import pathlib
import sys
import unittest

_BAKER_ROOT = str(pathlib.Path(__file__).resolve().parents[1] / "tools" / "rog-baker")
if _BAKER_ROOT not in sys.path:
    sys.path.insert(0, _BAKER_ROOT)

from chaos_vr_baker import vr_duplex_voice_and_spatial_diarization_governor as mod  # noqa: E402


class TestVrDuplexVoiceAndSpatialDiarizationGovernor(unittest.TestCase):
    def _base_audit_kwargs(self) -> dict:
        return {
            "refresh_hz": 90,
            "frame_time_ms": 9.8,
            "world_horizon_locked": True,
            "pill_depth_m": 1.2,
            "stereo_disparity_deg": 0.6,
            "flash_hz": 1.0,
            "spl_dba": 74.0,
            "true_peak_dbtp": -2.5,
            "rog_vram_mib": 4100,
        }

    def test_constants(self) -> None:
        self.assertEqual(mod.VR_EMERALD_CORE, "#3C8527")
        self.assertEqual(mod.VR_EMERALD_BRIGHT, "#4ADE32")
        self.assertEqual(mod.ROG_VRAM_CAP_MIB, 4740)
        self.assertEqual(mod.MAX_SAFE_SPL_DBA, 82.0)
        self.assertEqual(mod.MAX_SAFE_TRUE_PEAK_DBTP, -1.0)
        self.assertEqual(mod.QUEST3_BUDGET_MS, {72: 13.89, 90: 11.11, 120: 8.33})

    def test_extract_gaze_frustum_hotwords_filters_dedups_and_caps(self) -> None:
        terms = [
            (" Emerald ", 5.0),
            ("emerald", 10.0),
            ("Outside", 25.0),
            ("   ", 0.0),
            ("EdgeNeg", -18.0),
            ("EdgeZero", -0.0),
        ]
        res = mod.extract_gaze_frustum_hotwords(terms)
        self.assertEqual(
            res,
            [
                {"text": "Emerald", "weight": 50, "gaze_angle_deg": 5.0},
                {"text": "EdgeNeg", "weight": 50, "gaze_angle_deg": -18.0},
                {"text": "EdgeZero", "weight": 50, "gaze_angle_deg": 0.0},
            ],
        )

        many = [(f"term_{i}", 1.0) for i in range(60)]
        capped = mod.extract_gaze_frustum_hotwords(many)
        self.assertEqual(len(capped), 50)
        self.assertEqual(capped[0]["text"], "term_0")
        self.assertEqual(capped[-1]["text"], "term_49")

    def test_extract_gaze_frustum_hotwords_rejects_adversarial_inputs(self) -> None:
        for bad_terms in ("abc", b"abc", bytearray(b"abc"), {"a": 1.0}):
            with self.assertRaises(ValueError):
                mod.extract_gaze_frustum_hotwords(bad_terms)  # type: ignore[arg-type]

        for bad_angle in (math.nan, math.inf, -math.inf, 10**400, True, 91.0, -1.0):
            with self.assertRaises(ValueError):
                mod.extract_gaze_frustum_hotwords([("ok", 1.0)], max_angle_deg=bad_angle)  # type: ignore[arg-type]

        for bad_entry in (
            "ab",
            b"ab",
            {"text": "a", "angle": 0.0},
            ("only_one",),
            ("a", 1.0, 2.0),
            ("bad\x00", 1.0),
            ("ok", math.nan),
            ("ok", math.inf),
            ("ok", 10**400),
            ("ok", True),
        ):
            with self.assertRaises(ValueError, msg=f"expected ValueError for {bad_entry!r}"):
                mod.extract_gaze_frustum_hotwords([bad_entry])  # type: ignore[arg-type]

    def test_map_diarized_speakers_to_hrtf_azimuth(self) -> None:
        self.assertEqual(mod.map_diarized_speakers_to_hrtf_azimuth([]), {})
        self.assertEqual(mod.map_diarized_speakers_to_hrtf_azimuth(["  ", ""]), {})
        self.assertEqual(mod.map_diarized_speakers_to_hrtf_azimuth(["alice"]), {"alice": 0.0})
        self.assertEqual(
            mod.map_diarized_speakers_to_hrtf_azimuth(["alice", "bob", "alice", "carol"]),
            {"alice": -60.0, "bob": 0.0, "carol": 60.0},
        )
        self.assertEqual(
            mod.map_diarized_speakers_to_hrtf_azimuth(["s1", "s2"]),
            {"s1": -60.0, "s2": 60.0},
        )

        for bad in ("abc", b"abc", bytearray(b"abc"), {"alice": 0.0}, ["ok\x00"]):
            with self.assertRaises(ValueError):
                mod.map_diarized_speakers_to_hrtf_azimuth(bad)  # type: ignore[arg-type]

    def test_audit_passes_nominal_and_boundaries(self) -> None:
        res = mod.audit_vr_duplex_voice_comfort_and_safety(**self._base_audit_kwargs())
        self.assertEqual(res, {"safe": True, "budget_ms": 11.11, "violations": []})

        kw = self._base_audit_kwargs()
        kw.update(
            refresh_hz=120,
            frame_time_ms=8.33,
            pill_depth_m=0.45,
            stereo_disparity_deg=1.5,
            flash_hz=3.0,
            spl_dba=82.0,
            true_peak_dbtp=-1.0,
            rog_vram_mib=4740,
            coppa_egress_bytes=0,
        )
        res_hi = mod.audit_vr_duplex_voice_comfort_and_safety(**kw)
        self.assertTrue(res_hi["safe"])
        self.assertEqual(res_hi["budget_ms"], 8.33)

    def test_audit_triggers_all_eight_violations_plus_coppa(self) -> None:
        legacy_blue = "#" + "0055" + "96"
        res = mod.audit_vr_duplex_voice_comfort_and_safety(
            refresh_hz=72,
            frame_time_ms=14.0,
            world_horizon_locked=False,
            pill_depth_m=3.0,
            stereo_disparity_deg=2.0,
            flash_hz=4.0,
            spl_dba=85.0,
            true_peak_dbtp=-0.5,
            rog_vram_mib=4900,
            pill_palette_hex=(legacy_blue,),
            coppa_egress_bytes=128,
        )
        self.assertFalse(res["safe"])
        self.assertEqual(res["budget_ms"], 13.89)
        violations = res["violations"]
        assert isinstance(violations, list)
        self.assertEqual(len(violations), 9)
        self.assertIn("world_horizon_must_remain_locked", violations)
        self.assertIn("acoustic_safety_limit_exceeded", violations)
        self.assertIn("forbidden_legacy_blue_palette", violations)
        self.assertIn("coppa_egress_must_be_zero", violations)

    def test_audit_catches_obfuscated_legacy_hexes(self) -> None:
        escaped_legacy = "#" + r"\u0030\u0030" + r"\x35\x35" + "96"
        zw_legacy = "#" + "2F\u200b7D" + "FF"
        css_alpha_legacy = "#" + "0055" + "96FF"
        prefixed_legacy = "color_0x" + "0055" + "96"
        for bad_hex in (escaped_legacy, zw_legacy, css_alpha_legacy, prefixed_legacy):
            kw = self._base_audit_kwargs()
            kw["pill_palette_hex"] = (bad_hex,)
            res = mod.audit_vr_duplex_voice_comfort_and_safety(**kw)
            self.assertFalse(res["safe"], f"expected failure for {bad_hex!r}")
            self.assertIn("forbidden_legacy_blue_palette", res["violations"])

    def test_audit_adversarial_type_and_overflow_rejection(self) -> None:
        bad_patches = [
            {"refresh_hz": 60},
            {"refresh_hz": True},
            {"frame_time_ms": math.nan},
            {"frame_time_ms": -0.1},
            {"frame_time_ms": 10**400},
            {"world_horizon_locked": 1},
            {"pill_depth_m": math.inf},
            {"pill_depth_m": 10**400},
            {"stereo_disparity_deg": -0.1},
            {"stereo_disparity_deg": True},
            {"flash_hz": math.nan},
            {"flash_hz": -1.0},
            {"spl_dba": math.inf},
            {"spl_dba": -1.0},
            {"true_peak_dbtp": math.nan},
            {"true_peak_dbtp": 10**400},
            {"rog_vram_mib": -1},
            {"rog_vram_mib": True},
            {"rog_vram_mib": 10**400},
            {"coppa_egress_bytes": -1},
            {"coppa_egress_bytes": True},
            {"pill_palette_hex": "#3C8527"},
            {"pill_palette_hex": b"#3C8527"},
            {"pill_palette_hex": {"primary": "#3C8527"}},
        ]
        for patch in bad_patches:
            kw = self._base_audit_kwargs()
            kw.update(patch)
            with self.assertRaises(ValueError, msg=f"expected ValueError for {patch!r}"):
                mod.audit_vr_duplex_voice_comfort_and_safety(**kw)


if __name__ == "__main__":
    unittest.main()
