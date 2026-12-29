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
from chaos_vr_baker import caliber_baker_theme, voxel_emerald_meshic_hud_compiler as cvr  # noqa: E402

FORBIDDEN_BLUE = "#" + "005596"


class TestVoxelEmeraldMeshicHudCompiler(unittest.TestCase):
    def test_contrast_and_gating_structural_emerald(self) -> None:
        # Structural emerald #3C8527 must be blocked for small text (<18px)
        with self.assertRaises(ValueError):
            cvr.check_text_ink_allowed(cvr.VOXEL_STRUCTURAL_HEX, font_size_px=12.0)
        with self.assertRaises(ValueError):
            cvr.check_text_ink_allowed(cvr.VOXEL_STRUCTURAL_HEX, font_size_px=17.99)
        # Allowed on large display text (>=18px)
        self.assertTrue(cvr.check_text_ink_allowed(cvr.VOXEL_STRUCTURAL_HEX, font_size_px=18.0))
        self.assertTrue(cvr.check_text_ink_allowed(cvr.VOXEL_STRUCTURAL_HEX, font_size_px=24.0))
        # Generic low-contrast ink rejected below AA
        with self.assertRaises(ValueError):
            cvr.check_text_ink_allowed("#1E293B", font_size_px=14.0)
        # Theme constant identity check (Obsidian-First #0F172A)
        self.assertEqual(cvr.HUD_DARK_BG, caliber_baker_theme.DARK_BG_L0)
        self.assertEqual(cvr.TOP_RAIL_HEX, caliber_baker_theme.TITANIUM_RAIL)
        self.assertEqual(cvr.BOTTOM_RAIL_HEX, caliber_baker_theme.DEEP_NAVY_RAIL)
        self.assertEqual(cvr.VOXEL_STRUCTURAL_HEX, caliber_baker_theme.VOXEL_EMERALD_LIGHT)
        self.assertEqual(cvr.LUMINOUS_VOXEL_HEX, caliber_baker_theme.VOXEL_EMERALD_DARK)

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

    def test_rog_and_mobile_vram_ceilings_enforced(self) -> None:
        bad = cvr.SpatialHudSpec(title="HUD", profile="rog_pcvr_90hz", estimated_vram_mib=4800)
        with self.assertRaises(ValueError):
            bad.validate()
        ok = cvr.SpatialHudSpec(title="HUD", profile="rog_pcvr_90hz", estimated_vram_mib=4740)
        ok.validate()
        bad_mobile = cvr.SpatialHudSpec(title="HUD", profile="mobile_cardoo_60hz", estimated_vram_mib=1025)
        with self.assertRaises(ValueError):
            bad_mobile.validate()
        ok_mobile = cvr.SpatialHudSpec(title="HUD", profile="mobile_cardoo_60hz", estimated_vram_mib=1024)
        ok_mobile.validate()

    def test_svg_and_png_compile(self) -> None:
        spec = cvr.SpatialHudSpec(title="Voxel Sector")
        svg = cvr.compile_voxel_hud_svg(spec)
        root = ET.fromstring(svg)
        self.assertEqual(root.attrib["width"], "240")
        self.assertEqual(root.attrib["height"], "120")
        self.assertEqual(root.attrib["data-profile"], "rog_pcvr_90hz")
        self.assertEqual(root.attrib["data-disparity-deg"], "1.0")
        self.assertIn(cvr.TOP_RAIL_HEX, svg)
        self.assertIn(cvr.BOTTOM_RAIL_HEX, svg)
        self.assertIn(caliber_baker_theme.DARK_BG_L0, svg)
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
        row_stride = 1 + 240 * 4
        # Top rail pixel (0,0), bottom rail pixel (0,119), and canvas bg pixel (5,15) match theme constants
        self.assertEqual(tuple(raw[1:5]), (0x52, 0x63, 0x78, 255))
        self.assertEqual(tuple(raw[119 * row_stride + 1 : 119 * row_stride + 5]), (0x00, 0x33, 0x5C, 255))
        self.assertEqual(tuple(raw[15 * row_stride + 1 + 5 * 4 : 15 * row_stride + 1 + 6 * 4]), (0x0F, 0x17, 0x2A, 255))
        self.assertEqual(png[-8:-4], b"IEND")

    def test_stud_clamp_and_dos_caps(self) -> None:
        small = cvr.SpatialHudSpec(title="S", width=48, height=48, stud_size=48)
        svg = cvr.compile_voxel_hud_svg(small)
        self.assertIn("M18,22h14v6h-14Z", svg)
        huge_svg = cvr.SpatialHudSpec(title="Huge", width=4096, height=4096, stud_size=6)
        with self.assertRaises(ValueError):
            cvr.compile_voxel_hud_svg(huge_svg)
        huge_png = cvr.SpatialHudSpec(title="Huge", width=1024, height=1024, stud_size=64)
        with self.assertRaises(ValueError):
            cvr.compile_voxel_hud_png(huge_png)

    def test_spatial_cli_splash_tiers_and_manifest(self) -> None:
        self.assertEqual(cvr.render_spatial_cli_splash("Chaos VR", tier="screen_reader"), "CHAOS VR")
        self.assertNotIn("\x1b[", cvr.render_spatial_cli_splash("Chaos VR", tier="plain"))
        self.assertTrue(cvr.render_spatial_cli_splash("Chaos VR", tier="ansi16").startswith("\x1b[92m"))
        self.assertTrue(cvr.render_spatial_cli_splash("Chaos VR", tier="ansi16").endswith("\x1b[0m"))
        self.assertTrue(cvr.render_spatial_cli_splash("Chaos VR", tier="ansi256").startswith("\x1b[38;5;77m"))
        self.assertTrue(cvr.render_spatial_cli_splash("Chaos VR", tier="ansi256").endswith("\x1b[0m"))
        self.assertTrue(cvr.render_spatial_cli_splash("Chaos VR", tier="truecolor").startswith("\x1b[38;2;74;222;50m"))
        self.assertTrue(cvr.render_spatial_cli_splash("Chaos VR", tier="truecolor").endswith("\x1b[0m"))
        m = cvr.build_hud_manifest(cvr.SpatialHudSpec(title="Emerald Core"))
        self.assertTrue(m["zero_005596"])
        self.assertEqual(m["refresh_hz"], 90)
        self.assertEqual(m["vram_ceiling_mib"], 4740)
        self.assertEqual(len(str(m["svg_sha256"])), 64)
        self.assertGreaterEqual(float(m["luminous_contrast_on_dark"]), 10.0)
        self.assertGreater(float(m["structural_contrast_on_dark"]), 3.0)
        mm = cvr.build_hud_manifest(cvr.SpatialHudSpec(title="Mobile", profile="mobile_cardoo_60hz"))
        self.assertEqual(mm["refresh_hz"], 60)
        self.assertEqual(mm["vram_ceiling_mib"], 1024)

    def test_rejects_nan_inf_bool_and_negative_inputs(self) -> None:
        for bad_num in (math.nan, math.inf, -math.inf, -0.1, True, False, 10**400):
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
        for bad_hex in ("##4ADE32", "#12345", "#1234567", "+12345", "GGGGGG", "", 123456, "#4ADE32\n", " #4ADE32 ", "4ADE32\r\n"):
            with self.assertRaises(ValueError):
                cvr.relative_luminance(bad_hex)  # type: ignore[arg-type]

    def test_rejects_control_chars_ansi_oversize_and_unknown_options(self) -> None:
        for bad_title in (
            "",
            "   ",
            "\x1b[31mHUD\x1b[0m",
            "HUD\nLINE",
            "HUD\x00",
            "HUD\x85",
            "A" * 129,
            "HUD\u202eRTL",
            "\u200b",
            "HUD\u2028SEP",
            "HUD\u2029PAR",
            "HUD\ufeffBOM",
            "HUD\ud800",
            "A" + "\u0300" * 5,
        ):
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
