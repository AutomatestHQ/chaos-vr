# SPDX-License-Identifier: MIT
"""Unit tests for chaos_vr_baker.vr_egyptian_voice_persona_and_locale_governor (ADR-VSR-CVR-009)."""

from __future__ import annotations

import math
import pathlib
import sys
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[1]
BAKER_ROOT = ROOT / "tools" / "rog-baker"
if str(BAKER_ROOT) not in sys.path:
    sys.path.insert(0, str(BAKER_ROOT))

from chaos_vr_baker.vr_egyptian_voice_persona_and_locale_governor import (
    ALLOWED_REFRESH_HZ,
    ALLOWED_SAMPLE_RATES_HZ,
    MAX_AUDIO_DBA,
    MAX_AUDIO_DBTP,
    MAX_BAKE_VRAM_MIB,
    MAX_WCAG_PULSE_HZ,
    SUPPORTED_VR_LOCALES,
    VOXEL_EMERALD_PALETTE,
    evaluate_spatial_voice_persona_frame,
    is_vr_locale_supported,
    normalize_vr_locale,
    persona_tag,
    requires_harakat_safe_split,
    split_harakat_safe,
    validate_spatial_persona_budget,
)


class TestVrEgyptianVoicePersonaAndLocaleGovernor(unittest.TestCase):
    def test_constants_contract(self) -> None:
        self.assertEqual(SUPPORTED_VR_LOCALES, frozenset({"arz", "avl", "ar-eg", "en-us"}))
        self.assertEqual(MAX_BAKE_VRAM_MIB, 4740)
        self.assertEqual(ALLOWED_SAMPLE_RATES_HZ, frozenset({24000, 48000}))
        self.assertEqual(ALLOWED_REFRESH_HZ, frozenset({72, 90, 120}))
        self.assertEqual(MAX_AUDIO_DBA, 82.0)
        self.assertEqual(MAX_AUDIO_DBTP, -1.5)
        self.assertEqual(MAX_WCAG_PULSE_HZ, 3.0)
        self.assertEqual(VOXEL_EMERALD_PALETTE, frozenset({"#3C8527", "#4ADE32"}))

    def test_locale_normalization_preserves_arz_and_avl(self) -> None:
        self.assertEqual(normalize_vr_locale("  AR_EG "), "arz")
        self.assertEqual(normalize_vr_locale("ar-eg"), "arz")
        self.assertEqual(normalize_vr_locale("arz"), "arz")
        self.assertEqual(normalize_vr_locale("AVL"), "avl")
        self.assertEqual(normalize_vr_locale("EN_US"), "en-us")
        self.assertEqual(normalize_vr_locale("ar"), "ar")
        self.assertTrue(is_vr_locale_supported("ar_EG"))
        self.assertTrue(is_vr_locale_supported("arz"))
        self.assertTrue(is_vr_locale_supported("avl"))
        self.assertTrue(is_vr_locale_supported("en-us"))
        self.assertFalse(is_vr_locale_supported("ar"))
        self.assertFalse(is_vr_locale_supported("fr-fr"))
        self.assertFalse(is_vr_locale_supported(123))  # type: ignore[arg-type]

    def test_locale_invalid_type_raises(self) -> None:
        with self.assertRaises(ValueError):
            normalize_vr_locale(None)  # type: ignore[arg-type]

    def test_validate_spatial_persona_budget_and_bool_guards(self) -> None:
        self.assertTrue(validate_spatial_persona_budget(0, 24000))
        self.assertTrue(validate_spatial_persona_budget(4740, 48000, active_tts_instances=1))
        self.assertFalse(validate_spatial_persona_budget(4741, 48000))
        self.assertFalse(validate_spatial_persona_budget(-1, 24000))
        self.assertFalse(validate_spatial_persona_budget(1000, 16000))
        self.assertFalse(validate_spatial_persona_budget(1000, 24000, active_tts_instances=0))
        self.assertFalse(validate_spatial_persona_budget(1000, 24000, active_tts_instances=2))
        self.assertFalse(validate_spatial_persona_budget(True, 24000))  # type: ignore[arg-type]
        self.assertFalse(validate_spatial_persona_budget(1000, False))  # type: ignore[arg-type]
        self.assertFalse(validate_spatial_persona_budget(1000, 24000, active_tts_instances=True))  # type: ignore[arg-type]

    def test_requires_harakat_safe_split_and_persona_tag(self) -> None:
        self.assertTrue(requires_harakat_safe_split("arz"))
        self.assertTrue(requires_harakat_safe_split("ar_EG"))
        self.assertTrue(requires_harakat_safe_split("avl"))
        self.assertFalse(requires_harakat_safe_split("en-us"))
        self.assertEqual(persona_tag("  tutor_nile  ", "ar_EG"), "tutor_nile:arz")
        self.assertEqual(persona_tag("bedawi_guide", "avl"), "bedawi_guide:avl")
        with self.assertRaises(ValueError):
            persona_tag("   ", "arz")
        with self.assertRaises(ValueError):
            persona_tag(12, "arz")  # type: ignore[arg-type]
        for bad_locale in ("", "   ", "ar", "fr-fr"):
            with self.assertRaises(ValueError):
                persona_tag("tutor_nile", bad_locale)

    def test_split_harakat_safe_preserves_diacritics_and_dagger_alif(self) -> None:
        # Includes shadda+fatha (U+0651, U+064E), kasra (U+0650), sukun (U+0652), dagger alif (U+0670).
        sample = "\u0645\u064e\u0631\u0652\u062d\u064e\u0628\u064b\u0627 \u0647\u0670\u0630\u064e\u0627 \u0634\u064e\u0631\u0651\u064e\u062d"
        chunks = split_harakat_safe(sample, 4)
        self.assertEqual("".join(chunks), sample)
        for chunk in chunks:
            self.assertGreater(len(chunk), 0)
            first = ord(chunk[0])
            self.assertFalse(0x064B <= first <= 0x065F)
            self.assertNotEqual(first, 0x0670)

        # Single cluster larger than max_chars must stay intact rather than severing harakat.
        dense = "\u0628\u0651\u064e\u0670"
        self.assertEqual(split_harakat_safe(dense, 2), [dense])
        self.assertEqual(split_harakat_safe("", 5), [])

        # Arabic ligature/joiner preservation: ZWJ (U+200D), ZWNJ (U+200C), tatweel (U+0640).
        self.assertEqual(split_harakat_safe("\u0645\u200d\u0628", 1), ["\u0645\u200d", "\u0628"])
        self.assertEqual(split_harakat_safe("\u0645\u200c\u0628", 1), ["\u0645\u200c", "\u0628"])
        self.assertEqual(split_harakat_safe("\u0628\u0640\u064e", 1), ["\u0628\u0640\u064e"])

        with self.assertRaises(ValueError):
            split_harakat_safe("abc", 0)
        with self.assertRaises(ValueError):
            split_harakat_safe("abc", -3)
        with self.assertRaises(ValueError):
            split_harakat_safe("abc", True)  # type: ignore[arg-type]

    def test_evaluate_frame_passes_valid_arz_and_avl(self) -> None:
        for loc, accent in (("arz", "#3C8527"), ("avl", "#4ade32"), ("ar-eg", "#3C8527")):
            res = evaluate_spatial_voice_persona_frame(
                locale=loc,
                peak_vram_mib=4740,
                sample_rate_hz=48000,
                refresh_hz=90,
                chunk_duration_ms=40.0,
                audio_dba=74.0,
                audio_dbtp=-1.5,
                pulse_hz=2.0,
                coppa_egress_bytes=0,
                accent_hex=accent,
                active_tts_instances=1,
            )
            self.assertTrue(res["ok"], msg=str(res))
            self.assertEqual(res["violations"], ())

    def test_evaluate_frame_rejects_msa_collapse_and_legacy_hex_and_bad_numerics(self) -> None:
        legacy_blue = "#" + "005596"
        res = evaluate_spatial_voice_persona_frame(
            locale="ar",
            peak_vram_mib=4741,
            sample_rate_hz=16000,
            refresh_hz=60,
            chunk_duration_ms=math.nan,
            audio_dba=math.inf,
            audio_dbtp=-1.4,
            pulse_hz=3.5,
            coppa_egress_bytes=1,
            accent_hex=legacy_blue,
            active_tts_instances=2,
        )
        self.assertFalse(res["ok"])
        joined = "\n".join(res["violations"])  # type: ignore[arg-type]
        for expected in (
            "msa_locale_collapse_forbidden:ar",
            "peak_vram_mib_out_of_budget",
            "active_tts_instances_invalid",
            "unsupported_sample_rate_hz",
            "unsupported_refresh_hz",
            "chunk_duration_ms_out_of_range",
            "audio_dba_out_of_range",
            "audio_dbtp_exceeded",
            "pulse_hz_out_of_range",
            "coppa_egress_nonzero",
            "invalid_accent_hex",
        ):
            self.assertIn(expected, joined)

    def test_evaluate_frame_rejects_accent_hex_whitespace(self) -> None:
        res = evaluate_spatial_voice_persona_frame(
            locale="arz",
            peak_vram_mib=1024,
            sample_rate_hz=48000,
            refresh_hz=90,
            chunk_duration_ms=40.0,
            audio_dba=70.0,
            audio_dbtp=-2.0,
            pulse_hz=1.0,
            accent_hex=" #3C8527 \n",
        )
        self.assertFalse(res["ok"])
        self.assertTrue(any(v.startswith("invalid_accent_hex:") for v in res["violations"]))  # type: ignore[arg-type]

    def test_evaluate_frame_rejects_bool_fields(self) -> None:
        res = evaluate_spatial_voice_persona_frame(
            locale="arz",
            peak_vram_mib=True,  # type: ignore[arg-type]
            sample_rate_hz=True,  # type: ignore[arg-type]
            refresh_hz=True,  # type: ignore[arg-type]
            chunk_duration_ms=True,  # type: ignore[arg-type]
            audio_dba=False,  # type: ignore[arg-type]
            audio_dbtp=False,  # type: ignore[arg-type]
            pulse_hz=True,  # type: ignore[arg-type]
            coppa_egress_bytes=False,  # type: ignore[arg-type]
            active_tts_instances=True,  # type: ignore[arg-type]
        )
        self.assertFalse(res["ok"])
        self.assertGreaterEqual(len(res["violations"]), 8)  # type: ignore[arg-type]


if __name__ == "__main__":
    unittest.main()
