# SPDX-License-Identifier: MIT
"""Unit tests for vr_spatial_design_md_compiler (#151 / DMD-CVR-E1)."""

from __future__ import annotations

import math
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "tools" / "rog-baker"))

from chaos_vr_baker import vr_spatial_design_md_compiler as vr  # noqa: E402


class TestVrSpatialCompiler(unittest.TestCase):
    def test_valid_manifest_pulse_clamp_and_voxel_emerald_tokens(self) -> None:
        m = vr.compile_vr_spatial_hud_manifest(
            {"color": {"emerald": {"$value": "#3C8527"}}},
            pulse_hz=5.0,
            refresh_hz=90,
        )
        self.assertEqual(m["pulse_hz"], 3.0)
        self.assertAlmostEqual(m["frame_budget_ms"], 11.111, places=2)
        self.assertEqual(m["palette"]["emerald"], "#3C8527")
        self.assertEqual(m["palette"]["lime"], "#4ADE32")
        self.assertEqual(m["palette"]["cta_bg"], "#3C8527")
        self.assertEqual(m["palette"]["cta_on_text"], "#FFFFFF")
        self.assertEqual(m["palette"]["beacon"], "#4ADE32")
        self.assertEqual(m["palette"]["dark_canvas"], "#0F172A")
        self.assertGreaterEqual(m["palette"]["cta_contrast_ratio"], 4.5)
        self.assertGreaterEqual(m["palette"]["beacon_contrast_ratio"], 7.0)
        # CaliberAsyncAction zero-deformation invariants (standard motion)
        act = m["caliber_async_action"]
        self.assertTrue(act["no_parent_container_scale"])
        self.assertTrue(act["pre_reserved_max_phase_sizer"])
        self.assertTrue(act["pointer_down_to_up_or_cancel"])
        self.assertEqual(act["press_scale"], 0.97)
        self.assertGreaterEqual(act["min_enter_scale"], 0.92)
        self.assertEqual(act["optical_swap_ms"], 180)
        self.assertEqual(act["confirm_pulse_ms"], 220)
        self.assertFalse(m["prefers_reduced_motion"])
        # Alias symbol parity
        self.assertEqual(
            vr.compile_spatial_design_md_hud({"color": {"emerald": {"$value": "#3C8527"}}}, pulse_hz=5.0, refresh_hz=90),
            m,
        )

    def test_prefers_reduced_motion_collapses_pulse_and_async_action_motion(self) -> None:
        m = vr.compile_vr_spatial_hud_manifest({}, pulse_hz=2.5, prefers_reduced_motion=True)
        self.assertTrue(m["prefers_reduced_motion"])
        self.assertEqual(m["pulse_hz"], 0.0)
        act = m["caliber_async_action"]
        self.assertTrue(act["prefers_reduced_motion"])
        self.assertEqual(act["press_scale"], 1.0)
        self.assertEqual(act["min_enter_scale"], 1.0)
        self.assertEqual(act["optical_swap_ms"], 0)
        self.assertEqual(act["confirm_pulse_ms"], 0)

    def test_rejects_forbidden_lime_on_emerald_pairing(self) -> None:
        with self.assertRaises(ValueError):
            vr.validate_voxel_emerald_pair("#4ADE32", "#3C8527", role="cta")
        with self.assertRaises(ValueError):
            vr.compile_vr_spatial_hud_manifest({}, cta_bg="#3C8527", cta_on_text="#4ADE32")
        with self.assertRaises(ValueError):
            vr.compile_vr_spatial_hud_manifest(
                {"pairs": {"bad_cta": {"fg": "#4ADE32", "bg": "#3C8527"}}},
            )
        # Nested pairs, DTCG $value wrapped pairs, and non-Mapping pairs MUST be checked fail-closed.
        with self.assertRaises(ValueError):
            vr.compile_vr_spatial_hud_manifest(
                {"hud": {"pairs": {"nested": {"fg": {"$value": "#4ADE32"}, "bg": {"$value": "#3C8527"}}}}},
            )
        for bad_pairs in ([{"fg": "#4ADE32", "bg": "#3C8527"}], "bad-pairs"):
            with self.assertRaises(ValueError):
                vr.compile_vr_spatial_hud_manifest({"pairs": bad_pairs})  # type: ignore[dict-item]
        # Valid DTCG $value wrapped pair passes cleanly.
        ok = vr.compile_vr_spatial_hud_manifest(
            {"pairs": {"cta": {"fg": {"$value": "#FFFFFF"}, "bg": {"$value": "#3C8527"}}}},
            refresh_hz=90,
        )
        self.assertEqual(ok["frame_budget_ms"], vr.FRAME_BUDGET_MS[90])

        # R2 regressions: sibling nested states under a valid fg/bg pair MUST still be audited, and empty pairs fail.
        with self.assertRaises(ValueError):
            vr.compile_vr_spatial_hud_manifest(
                {
                    "pairs": {
                        "cta": {
                            "fg": "#FFFFFF",
                            "bg": "#3C8527",
                            "hover": {"fg": "#4ADE32", "bg": "#3C8527"},
                        }
                    }
                }
            )
        with self.assertRaises(ValueError):
            vr.compile_vr_spatial_hud_manifest({"pairs": {}})

        # R2 regression: linear-time _RGB_FUNC_RE against pathological whitespace input (zero ReDoS).
        import time
        t0 = time.monotonic()
        vr.compile_vr_spatial_hud_manifest({"note": "rgb(0" + " " * 5000 + "1" + " " * 5000 + "X"})
        self.assertLess(time.monotonic() - t0, 0.5)

    def test_vergence_and_disparity_guards(self) -> None:
        for bad_verg in (0.30, 2.60, math.nan, math.inf, True):
            with self.assertRaises(ValueError):
                vr.compile_vr_spatial_hud_manifest({}, vergence_m=bad_verg)  # type: ignore[arg-type]
        for bad_disp in (2.0, -0.1, math.nan, math.inf, False):
            with self.assertRaises(ValueError):
                vr.compile_vr_spatial_hud_manifest({}, disparity_deg=bad_disp)  # type: ignore[arg-type]

    def test_refresh_hz_pulse_and_audio_guards(self) -> None:
        for bad_hz in (60, 144, True):
            with self.assertRaises(ValueError):
                vr.compile_vr_spatial_hud_manifest({}, refresh_hz=bad_hz)  # type: ignore[arg-type]
        for bad_pulse in (-0.5, math.nan, math.inf, True):
            with self.assertRaises(ValueError):
                vr.compile_vr_spatial_hud_manifest({}, pulse_hz=bad_pulse)  # type: ignore[arg-type]
        for bad_dba in (85.0, -1.0, math.nan, math.inf, True):
            with self.assertRaises(ValueError):
                vr.compile_vr_spatial_hud_manifest({}, audio_dba=bad_dba)  # type: ignore[arg-type]
        for bad_dbtp in (-0.5, math.nan, math.inf, False):
            with self.assertRaises(ValueError):
                vr.compile_vr_spatial_hud_manifest({}, audio_dbtp=bad_dbtp)  # type: ignore[arg-type]

    def test_vram_and_coppa_guards(self) -> None:
        for bad_vram in (4800, -10, True):
            with self.assertRaises(ValueError):
                vr.compile_vr_spatial_hud_manifest({}, rog_vram_mib=bad_vram)  # type: ignore[arg-type]
        for bad_egress in (12, -1, True):
            with self.assertRaises(ValueError):
                vr.compile_vr_spatial_hud_manifest({}, coppa_egress_bytes=bad_egress)  # type: ignore[arg-type]

    def test_reject_legacy_blue_and_legacy_33_palette(self) -> None:
        # All 34 forbidden RGB tuples rejected in 6-hex, 8-hex CSS RRGGBBAA, Android AARRGGBB, and rgb()/rgba().
        for r, g, b in vr._FORBIDDEN_RGB_TUPLES:
            hx6 = "#" + bytes((r, g, b)).hex()
            with self.assertRaises(ValueError, msg=f"6-hex {hx6} must fail"):
                vr.compile_vr_spatial_hud_manifest({"color": {"bad": {"$value": hx6}}})
        sapphire_hex = bytes((0x00, 0x55, 0x96)).hex()
        cyan_hex = bytes((0x06, 0xB6, 0xD4)).hex()
        for variant in (
            f"#{sapphire_hex}FF",
            f"#FF{sapphire_hex}",
            f"0x{sapphire_hex}80",
            f"#{cyan_hex}80",
            "rgb(0, 85, 150)",
            "rgba(6, 182, 212, 0.5)",
        ):
            with self.assertRaises(ValueError, msg=f"variant {variant} must fail"):
                vr.compile_vr_spatial_hud_manifest({"color": {"nested": [{"$value": variant}]}})


if __name__ == "__main__":
    unittest.main()
