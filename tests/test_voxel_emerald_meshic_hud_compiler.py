# SPDX-License-Identifier: MIT
"""Unit tests for the Chaos VR Voxel Emerald HUD & 5-tier spatial CLI splash compiler."""

from __future__ import annotations

import math
from pathlib import Path
import struct
import sys
import unittest
import xml.etree.ElementTree as ET
import zlib

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "tools/rog-baker"))
from chaos_vr_baker import voxel_emerald_meshic_hud_compiler as cvr  # noqa: E402

FORBIDDEN_BLUE = "#" + "005596"


class TestVoxelEmeraldMeshicHudCompiler(unittest.TestCase):
    def test_contrast_and_gating_structural_emerald(self) -> None:
        # Structural emerald #3C8527 must be blocked for small text (<18px)
        with self.assertRaises(ValueError):
            cvr.check_text_ink_allowed(cvr.VOXEL_STRUCTURAL_HEX, font_size_px=12.0)
        # Allowed on large display text (>=18px)
        self.assertTrue(cvr.check_text_ink_allowed(cvr.VOXEL_STRUCTURAL_HEX, font_size_px=24.0))

    def test_luminous_voxel_aaa_small_text_allowed(self) -> None:
        ratio = cvr.contrast_ratio(cvr.LUMINOUS_VOXEL_HEX, cvr.HUD_DARK_BG)
        self.assertGreaterEqual(ratio, 10.0)
        self.assertTrue(cvr.check_text_ink_allowed(cvr.LUMINOUS_VOXEL_HEX, font_size_px=11.0))

    def test_zero_005596_enforced(self) -> None:
        with self.assertRaises(ValueError):
            cvr.check_text_ink_allowed(FORBIDDEN_BLUE, font_size_px=24.0)
        with self.assertRaises(ValueError):
            cvr.check_text_ink_allowed("005596", font_size_px=24.0)
        with self.assertRaises(ValueError):
            cvr.check_text_ink_allowed(cvr.LUMINOUS_VOXEL_HEX, font_size_px=14.0, bg_hex=FORBIDDEN_BLUE)

    def test_adr018_stereo_disparity_clamped(self) -> None:
        bad = cvr.SpatialHudSpec(title="HUD", profile="rog_pcvr_90hz", stereo_disparity_deg=1.8)
        with self.assertRaises(ValueError):
            bad.validate()
        bad_mobile = cvr.SpatialHudSpec(title="HUD", profile="mobile_cardoo_60hz", stereo_disparity_deg=1.35)
        with self.assertRaises(ValueError):
            bad_mobile.validate()

    def test_wcag_pse_flash_clamp(self) -> None:
        bad = cvr.SpatialHudSpec(title="HUD", flash_hz=3.5)
        with self.assertRaises(ValueError):
            bad.validate()

    def test_rog_vram_ceiling_enforced(self) -> None:
        bad = cvr.SpatialHudSpec(title="HUD", profile="rog_pcvr_90hz", estimated_vram_mib=4800)
        with self.assertRaises(ValueError):
            bad.validate()
        ok = cvr.SpatialHudSpec(title="HUD", profile="rog_pcvr_90hz", estimated_vram_mib=4740)
        ok.validate()

    def test_svg_and_png_compile(self) -> None:
        spec = cvr.SpatialHudSpec(title="Voxel Sector")
        svg = cvr.compile_voxel_hud_svg(spec)
        root = ET.fromstring(svg)
        self.assertEqual(root.attrib["width"], "240")
        self.assertEqual(root.attrib["height"], "120")
        self.assertIn(cvr.TOP_RAIL_HEX, svg)
        self.assertIn(cvr.BOTTOM_RAIL_HEX, svg)
        self.assertNotIn(FORBIDDEN_BLUE, svg.upper())
        png = cvr.compile_voxel_hud_png(spec)
        self.assertTrue(png.startswith(b"\x89PNG\r\n\x1a\n"))
        ihdr_len = struct.unpack(">I", png[8:12])[0]
        self.assertEqual(png[12:16], b"IHDR")
        self.assertEqual(ihdr_len, 13)
        w, h, bit_depth, color_type = struct.unpack(">IIBB", png[16:26])
        self.assertEqual((w, h, bit_depth, color_type), (240, 120, 8, 6))
        idat_len = struct.unpack(">I", png[33:37])[0]
        self.assertEqual(png[37:41], b"IDAT")
        idat_data = png[41 : 41 + idat_len]
        self.assertEqual(zlib.crc32(b"IDAT" + idat_data) & 0xFFFFFFFF, struct.unpack(">I", png[41 + idat_len : 45 + idat_len])[0])
        raw = zlib.decompress(idat_data)
        self.assertEqual(len(raw), 120 * (1 + 240 * 4))
        self.assertEqual(png[-8:-4], b"IEND")

    def test_spatial_cli_splash_tiers_and_manifest(self) -> None:
        self.assertEqual(cvr.render_spatial_cli_splash("Chaos VR", tier="screen_reader"), "CHAOS VR")
        self.assertNotIn("\x1b[", cvr.render_spatial_cli_splash("Chaos VR", tier="plain"))
        self.assertIn("\x1b[92m", cvr.render_spatial_cli_splash("Chaos VR", tier="ansi16"))
        self.assertIn("\x1b[38;5;77m", cvr.render_spatial_cli_splash("Chaos VR", tier="ansi256"))
        self.assertIn("\x1b[38;2;74;222;50m", cvr.render_spatial_cli_splash("Chaos VR", tier="truecolor"))
        m = cvr.build_hud_manifest(cvr.SpatialHudSpec(title="Emerald Core"))
        self.assertTrue(m["zero_005596"])
        self.assertEqual(m["vram_ceiling_mib"], 4740)

    def test_rejects_nan_inf_bool_and_negative_inputs(self) -> None:
        for bad_num in (math.nan, math.inf, -math.inf, -0.1, True, False):
            with self.assertRaises(ValueError):
                cvr.SpatialHudSpec(title="HUD", stereo_disparity_deg=bad_num).validate()  # type: ignore[arg-type]
            with self.assertRaises(ValueError):
                cvr.SpatialHudSpec(title="HUD", flash_hz=bad_num).validate()  # type: ignore[arg-type]
        for bad_font in (math.nan, math.inf, -math.inf, 0.0, -1.0, True, False):
            with self.assertRaises(ValueError):
                cvr.check_text_ink_allowed(cvr.LUMINOUS_VOXEL_HEX, font_size_px=bad_font)  # type: ignore[arg-type]
        for bad_int in (-1, True, False, 12.5):
            with self.assertRaises(ValueError):
                cvr.SpatialHudSpec(title="HUD", estimated_vram_mib=bad_int).validate()  # type: ignore[arg-type]
            with self.assertRaises(ValueError):
                cvr.SpatialHudSpec(title="HUD", width=bad_int).validate()  # type: ignore[arg-type]
            with self.assertRaises(ValueError):
                cvr.SpatialHudSpec(title="HUD", height=bad_int).validate()  # type: ignore[arg-type]
            with self.assertRaises(ValueError):
                cvr.SpatialHudSpec(title="HUD", stud_size=bad_int).validate()  # type: ignore[arg-type]

    def test_rejects_invalid_hex(self) -> None:
        for bad_hex in ("##4ADE32", "#12345", "#1234567", "+12345", "GGGGGG", "", 123456):
            with self.assertRaises(ValueError):
                cvr.relative_luminance(bad_hex)  # type: ignore[arg-type]

    def test_rejects_control_chars_ansi_oversize_and_unknown_options(self) -> None:
        for bad_title in ("", "   ", "\x1b[31mHUD\x1b[0m", "HUD\nLINE", "HUD\x00", "HUD\x85", "A" * 129):
            with self.assertRaises(ValueError):
                cvr.SpatialHudSpec(title=bad_title).validate()
            with self.assertRaises(ValueError):
                cvr.render_spatial_cli_splash(bad_title)
        with self.assertRaises(ValueError):
            cvr.SpatialHudSpec(title="HUD", profile="unknown").validate()
        with self.assertRaises(ValueError):
            cvr.SpatialHudSpec(title="HUD", width=4097).validate()
        with self.assertRaises(ValueError):
            cvr.SpatialHudSpec(title="HUD", width=47).validate()
        with self.assertRaises(ValueError):
            cvr.SpatialHudSpec(title="HUD", stud_size=5).validate()
        with self.assertRaises(ValueError):
            cvr.SpatialHudSpec(title="HUD", width=64, height=64, stud_size=65).validate()
        with self.assertRaises(ValueError):
            cvr.render_spatial_cli_splash("Chaos VR", tier="ansi8")

    def test_svg_escapes_xml_title(self) -> None:
        spec = cvr.SpatialHudSpec(title='<script>"x&y"</script>')
        svg = cvr.compile_voxel_hud_svg(spec)
        root = ET.fromstring(svg)
        self.assertEqual(root.attrib["aria-label"], '<script>"x&y"</script>')
        self.assertIsNone(root.find("{http://www.w3.org/2000/svg}script"))
        self.assertIn("&lt;script&gt;", svg)


if __name__ == "__main__":
    unittest.main()
