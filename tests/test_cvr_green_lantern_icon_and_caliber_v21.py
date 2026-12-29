# SPDX-License-Identifier: MIT
"""Deterministic validation gate for Chaos VR Green Lantern + Voxel Emerald icon & Caliber v2.1."""
from __future__ import annotations

import json
import math
import re
import struct
import sys
import tempfile
import unittest
import xml.etree.ElementTree as ET
import zlib
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "scripts/ci"))
sys.path.insert(0, str(ROOT / "tools/rog-baker"))

import check_brand_palette  # noqa: E402
from chaos_vr_baker import (  # noqa: E402
    caliber_baker_theme,
    cvr_green_lantern_icon_rasterizer,
    desktop_installer,
)

ANDROID_NS = "{http://schemas.android.com/apk/res/android}"
HEX_RE = re.compile(r"#[0-9A-Fa-f]{6}\b")
BANNED_HEXES = frozenset({
    "#" + "F2F7FC",
    "#" + "FFB547",
    "#" + "0B1220",
    "#" + "005596",
})
LEAKED_TOKENS = (
    "dial" + "kit",
    "__caliber_" + "tuner__",
    "impeccable." + "style",
)
SCALE_ZERO_RE = re.compile(r"(?:scale|scaleEffect|scaleX|scaleY)\s*\(\s*0(?:\.0+)?\s*\)", re.IGNORECASE)
BARE_100VH_RE = re.compile(r"\b100vh\b", re.IGNORECASE)
UNGUARDED_HOVER_RE = re.compile(r":hover\b")

REQUIRED_LAWS = (
    "ConfirmPulse",
    "SharedElementMorph",
    "OpticalIconSwap",
    "RubberBandBoundary",
    "MaskedDirectionalReveal",
    "StagedFocusScrim",
    "FrequencyZeroGate",
    "FittsHitTargetGuard",
    "HicksProgressiveDisclosure",
    "DohertyFlowBudget",
)
REQUIRED_STATES = (
    "default",
    "hover",
    "focus_visible",
    "active",
    "disabled",
    "loading",
    "empty",
    "error",
)
REQUIRED_COMPONENTS = (
    "CaliberSquircleBadge",
    "CaliberActionButton",
    "CaliberCalmPill",
    "CaliberCardSurface",
    "CaliberSharedModalSheet",
    "CaliberSegmentedSwitch",
    "CaliberStatusIndicator",
    "CaliberDisclosurePanel",
    "CaliberToastBanner",
    "CaliberSearchCommandBar",
    "CaliberMetricTile",
    "CaliberEmptyErrorState",
)

AUTHORED_FILES = (
    "app/src/main/res/drawable/ic_launcher_foreground.xml",
    "app/src/main/res/drawable/ic_launcher_monochrome.xml",
    "app/src/main/res/drawable/ic_stat_chaosvr.xml",
    "app/src/main/java/org/automatest/chaosvr/ui/caliber/CaliberVrMotionAndComponents.kt",
    "app/src/main/java/org/automatest/chaosvr/ui/WorldCardView.kt",
    "ios-player/ChaosVR/Resources/Assets.xcassets/AppIcon.appiconset/Contents.json",
    "ios-player/ChaosVR/UI/Caliber/CaliberVrKit.swift",
    "tools/rog-baker/chaos_vr_baker/caliber_baker_theme.py",
    "tools/rog-baker/chaos_vr_baker/cvr_green_lantern_icon_rasterizer.py",
)


def _max_path_radius_dp(xml_path: Path) -> float:
    tree = ET.fromstring(xml_path.read_text(encoding="utf-8"))
    vw = float(tree.attrib[f"{ANDROID_NS}viewportWidth"])
    vh = float(tree.attrib[f"{ANDROID_NS}viewportHeight"])
    cx, cy = vw / 2.0, vh / 2.0
    scale = 108.0 / vw
    max_r = 0.0
    for elem in tree.iter():
        if elem.tag.rsplit("}", 1)[-1] != "path":
            continue
        pts, bad = check_brand_palette._parse_path_vertices(elem.attrib[f"{ANDROID_NS}pathData"])
        if bad:
            raise AssertionError(f"{xml_path.name}: unexpected path cmds {sorted(bad)}")
        for px, py in pts:
            max_r = max(max_r, math.hypot((px - cx) * scale, (py - cy) * scale))
    return max_r


def _path_bounds_dp(xml_path: Path) -> tuple[float, float, float, float]:
    tree = ET.fromstring(xml_path.read_text(encoding="utf-8"))
    vw = float(tree.attrib[f"{ANDROID_NS}viewportWidth"])
    scale = 108.0 / vw
    xs: list[float] = []
    ys: list[float] = []
    for elem in tree.iter():
        if elem.tag.rsplit("}", 1)[-1] != "path":
            continue
        pts, bad = check_brand_palette._parse_path_vertices(elem.attrib[f"{ANDROID_NS}pathData"])
        if bad:
            raise AssertionError(f"{xml_path.name}: unexpected path cmds {sorted(bad)}")
        for px, py in pts:
            xs.append(px * scale)
            ys.append(py * scale)
    return min(xs), min(ys), max(xs), max(ys)


def _read_png_chunks(raw: bytes) -> dict[bytes, list[bytes]]:
    if raw[:8] != b"\x89PNG\r\n\x1a\n":
        raise AssertionError("invalid PNG signature")
    chunks: dict[bytes, list[bytes]] = {}
    pos = 8
    saw_iend = False
    while pos < len(raw):
        if pos + 12 > len(raw):
            raise AssertionError("truncated PNG chunk header")
        length = struct.unpack(">I", raw[pos:pos + 4])[0]
        end = pos + 12 + length
        if end > len(raw):
            raise AssertionError("truncated PNG chunk payload")
        ctype = raw[pos + 4:pos + 8]
        data = raw[pos + 8:pos + 8 + length]
        crc = struct.unpack(">I", raw[pos + 8 + length:end])[0]
        if (zlib.crc32(ctype + data) & 0xFFFFFFFF) != crc:
            raise AssertionError(f"PNG CRC mismatch in chunk {ctype!r}")
        chunks.setdefault(ctype, []).append(data)
        pos = end
        if ctype == b"IEND":
            saw_iend = True
            break
    if not saw_iend or pos != len(raw):
        raise AssertionError("missing IEND or trailing PNG bytes")
    return chunks


class GreenLanternIconAndCaliberV21Test(unittest.TestCase):
    def test_android_drawables_match_green_lantern_crest_and_safe_zone(self) -> None:
        bg_path = ROOT / "app/src/main/res/drawable/ic_launcher_background.xml"
        fg_path = ROOT / "app/src/main/res/drawable/ic_launcher_foreground.xml"
        mono_path = ROOT / "app/src/main/res/drawable/ic_launcher_monochrome.xml"
        stat_path = ROOT / "app/src/main/res/drawable/ic_stat_chaosvr.xml"

        bg_colors = {m.group(0).upper() for m in HEX_RE.finditer(bg_path.read_text(encoding="utf-8"))}
        self.assertEqual(bg_colors, {"#FFFFFF"})

        fg_text = fg_path.read_text(encoding="utf-8")
        fg_colors = {m.group(0).upper() for m in HEX_RE.finditer(fg_text)}
        self.assertEqual(fg_colors, {"#526378", "#00335C", "#3C8527", "#4ADE32"})
        fg_max_r = _max_path_radius_dp(fg_path)
        self.assertLessEqual(fg_max_r, 31.0)
        self.assertGreaterEqual(fg_max_r, 28.5)
        self.assertAlmostEqual(fg_max_r, 29.03, places=2)
        min_x, min_y, max_x, max_y = _path_bounds_dp(fg_path)
        self.assertAlmostEqual(max_x - min_x, 47.25, places=3)
        self.assertAlmostEqual(max_y - min_y, 42.75, places=3)
        self.assertAlmostEqual(min_x - 18.0, 12.375, places=3)
        self.assertAlmostEqual(min_y - 18.0, 14.625, places=3)

        mono_text = mono_path.read_text(encoding="utf-8")
        mono_colors = {m.group(0).upper() for m in HEX_RE.finditer(mono_text)}
        self.assertEqual(mono_colors, {"#000000"})
        self.assertLessEqual(_max_path_radius_dp(mono_path), 31.0)
        self.assertAlmostEqual(_max_path_radius_dp(mono_path), 29.03, places=2)

        stat_text = stat_path.read_text(encoding="utf-8")
        stat_colors = {m.group(0).upper() for m in HEX_RE.finditer(stat_text)}
        self.assertEqual(stat_colors, {"#FFFFFF"})
        stat_tree = ET.fromstring(stat_text)
        self.assertEqual(stat_tree.attrib[f"{ANDROID_NS}viewportWidth"], "24")
        self.assertEqual(stat_tree.attrib[f"{ANDROID_NS}viewportHeight"], "24")

    def test_android_caliber_v21_module_and_world_card_wiring(self) -> None:
        kt_text = (
            ROOT / "app/src/main/java/org/automatest/chaosvr/ui/caliber/CaliberVrMotionAndComponents.kt"
        ).read_text(encoding="utf-8")
        for law in REQUIRED_LAWS:
            self.assertIn(law, kt_text)
        for comp in REQUIRED_COMPONENTS:
            self.assertIn(comp, kt_text)
        for state in REQUIRED_STATES:
            self.assertIn(f'"{state}"', kt_text)
        for token in ("#3C8527", "#4ADE32", "#1E293B", "tabular-nums", "PRODUCTION_TUNER_ENABLED = false", "48f"):
            self.assertIn(token, kt_text)

        world_card = (ROOT / "app/src/main/java/org/automatest/chaosvr/ui/WorldCardView.kt").read_text(encoding="utf-8")
        self.assertIn("org.automatest.chaosvr.ui.caliber.CaliberVrMotion", world_card)
        self.assertIn("FittsHitTargetGuard.enforceAndroidDp(82f)", world_card)

    def test_ios_appicon_matrix_and_swiftui_caliber_kit(self) -> None:
        contents_path = ROOT / "ios-player/ChaosVR/Resources/Assets.xcassets/AppIcon.appiconset/Contents.json"
        data = json.loads(contents_path.read_text(encoding="utf-8"))
        self.assertNotIn("properties", data)
        self.assertEqual(data["info"], {"author": "xcode", "version": 1})
        self.assertEqual(len(data["images"]), 1)
        entry = data["images"][0]
        self.assertEqual(entry["idiom"], "universal")
        self.assertEqual(entry["platform"], "ios")
        self.assertEqual(entry["size"], "1024x1024")
        self.assertEqual(entry["filename"], "AppIcon-1024x1024.png")

        expected_palette = {"#FFFFFF", "#526378", "#00335C", "#3C8527", "#4ADE32"}
        for img in data["images"]:
            png_path = contents_path.parent / img["filename"]
            self.assertTrue(png_path.is_file(), f"missing AppIcon asset {png_path}")
            chunks = _read_png_chunks(png_path.read_bytes())
            w, h, bit_depth, color_type, comp, flt, interlace = struct.unpack(">IIBBBBB", chunks[b"IHDR"][0])
            self.assertEqual((w, h, bit_depth, color_type, comp, flt, interlace), (1024, 1024, 8, 2, 0, 0, 0))
            raw_scan = zlib.decompress(b"".join(chunks[b"IDAT"]))
            bpp = 3
            stride = w * bpp
            self.assertEqual(len(raw_scan), h * (stride + 1))
            seen_hex: set[str] = set()
            for row in range(h):
                row_start = row * (stride + 1)
                self.assertEqual(raw_scan[row_start], 0)
                pixels = raw_scan[row_start + 1:row_start + 1 + stride]
                for x in range(0, stride, bpp):
                    seen_hex.add(f"#{pixels[x]:02X}{pixels[x + 1]:02X}{pixels[x + 2]:02X}")
            self.assertNotIn("#" + "005596", seen_hex)
            self.assertEqual(seen_hex, expected_palette)

        swift_text = (ROOT / "ios-player/ChaosVR/UI/Caliber/CaliberVrKit.swift").read_text(encoding="utf-8")
        for law in REQUIRED_LAWS:
            self.assertIn(law, swift_text)
        for comp in REQUIRED_COMPONENTS:
            self.assertIn(comp, swift_text)
        for state in REQUIRED_STATES:
            self.assertIn(f'"{state}"', swift_text)
        for token in (
            "caDisableMinimumFrameDurationOnPhone = true",
            ".matchedGeometryEffect(",
            "UIAccessibility.isReduceMotionEnabled",
            "@MainActor",
            "focusRingPt",
            "response: 0.276",
            "requestedMs = (self == .sharedModalSheet) ? 300 : 180",
            "caliberStateChrome(",
            ".disabled(state == .disabled || state == .loading)",
            "onDismiss",
            "Color(caliberHex: CaliberVrTokens.darkBgL0Hex)",
            "placeholder: String",
            "48.0",
            "#3C8527",
            "#4ADE32",
            "#1E293B",
            "monospacedDigit()",
            "productionTunerEnabled = false",
        ):
            self.assertIn(token, swift_text)
        self.assertEqual(swift_text.count(".caliberStateChrome("), 12)
        self.assertNotIn("TextField(label,", swift_text)

    def test_rog_baker_theme_and_tuner_strip(self) -> None:
        self.assertFalse(caliber_baker_theme.PRODUCTION_TUNER_ENABLED)
        self.assertIsNone(caliber_baker_theme.build_dev_tuner_config())
        self.assertIsNone(caliber_baker_theme.build_dev_tuner_config(is_production=True))
        self.assertIsNotNone(caliber_baker_theme.build_dev_tuner_config(is_production=False))
        self.assertEqual(caliber_baker_theme.MOTION_AND_UX_LAWS, REQUIRED_LAWS)
        self.assertEqual(caliber_baker_theme.COMPONENT_STATES, REQUIRED_STATES)
        self.assertEqual(caliber_baker_theme.COMPONENT_NAMES, REQUIRED_COMPONENTS)

        dark_specs = caliber_baker_theme.build_all_widget_specs(dark_mode=True, reduce_motion=False)
        light_specs = caliber_baker_theme.build_all_widget_specs(dark_mode=False, reduce_motion=False)
        self.assertEqual(len(dark_specs), 12)
        for name, spec in dark_specs.items():
            self.assertEqual(tuple(spec.states.keys()), REQUIRED_STATES)
            self.assertGreaterEqual(spec.min_hit_target_px, 36)
            self.assertLessEqual(spec.max_primary_ctas, 1)
            self.assertEqual(spec.accent_hex, "#4ADE32")
            self.assertEqual(spec.surface_l2_hex, "#1E293B")
            self.assertEqual(light_specs[name].accent_hex, "#3C8527")
        self.assertEqual(dark_specs["CaliberMetricTile"].numeric_format, "tabular-nums slashed-zero")
        self.assertEqual(dark_specs["CaliberMetricTile"].states["default"].motion_ms, 0)
        self.assertAlmostEqual(
            caliber_baker_theme.rubber_band_offset(100.0, 200.0),
            (0.55 * 100.0 * 200.0) / (100.0 + 0.55 * 200.0),
            places=6,
        )
        self.assertAlmostEqual(caliber_baker_theme.rubber_band_offset(1e200, 200.0), 110.0, places=6)
        self.assertAlmostEqual(caliber_baker_theme.rubber_band_offset(-1e200, 200.0), -110.0, places=6)
        self.assertAlmostEqual(caliber_baker_theme.rubber_band_offset(100.0, 1e200), 100.0, places=6)
        self.assertEqual(caliber_baker_theme.rubber_band_offset(math.nan, 200.0), 0.0)
        self.assertEqual(caliber_baker_theme.rubber_band_offset(math.inf, 200.0), 0.0)
        self.assertEqual(caliber_baker_theme.rubber_band_offset(100.0, 1e308, 1e308), 0.0)
        self.assertEqual(caliber_baker_theme.enforce_desktop_hit_target_px(20), 36)
        self.assertEqual(caliber_baker_theme.enforce_desktop_hit_target_px(True), 36)
        self.assertEqual(caliber_baker_theme.enforce_desktop_hit_target_px(False), 36)
        self.assertEqual(caliber_baker_theme.enforce_desktop_hit_target_px(math.nan), 36)
        self.assertEqual(caliber_baker_theme.enforce_desktop_hit_target_px(math.inf), 36)
        self.assertEqual(caliber_baker_theme.enforce_desktop_hit_target_px(-math.inf), 36)
        self.assertEqual(caliber_baker_theme.enforce_desktop_hit_target_px(44), 44)
        self.assertTrue(caliber_baker_theme.within_doherty_budget(100, 400))
        self.assertFalse(caliber_baker_theme.within_doherty_budget(120, 400))
        with self.assertRaises(ValueError):
            caliber_baker_theme.validate_primary_ctas(2)

    def test_rasterizer_produces_exact_palette_and_valid_png_ico(self) -> None:
        max_r = cvr_green_lantern_icon_rasterizer.max_vertex_radius_dp()
        self.assertLessEqual(max_r, 31.0)
        self.assertGreaterEqual(max_r, 28.5)
        self.assertAlmostEqual(max_r, 29.03, places=2)
        self.assertEqual(cvr_green_lantern_icon_rasterizer.MAX_SIZE, 2048)
        with self.assertRaises(ValueError):
            cvr_green_lantern_icon_rasterizer.rasterize_rgba(2049)
        with self.assertRaises(ValueError):
            cvr_green_lantern_icon_rasterizer.rasterize_rgba(True)  # type: ignore[arg-type]
        with self.assertRaises(ValueError):
            cvr_green_lantern_icon_rasterizer.encode_ico_bytes((16, 16, 32))
        for bad_path in ("M0,0 H10 V10 Z", "M0,0 Q1,1 2,2 Z", "M0,0 L10,10 L5", ""):
            with self.assertRaises(ValueError):
                cvr_green_lantern_icon_rasterizer._parse_subpaths(bad_path)
        rgba = cvr_green_lantern_icon_rasterizer.rasterize_rgba(256)
        self.assertEqual(len(rgba), 256 * 256 * 4)
        dist = cvr_green_lantern_icon_rasterizer.color_distribution(rgba, 256)
        sapphire = "#" + "005596"
        self.assertEqual(dist.get(sapphire, 0.0), 0.0)
        self.assertEqual(set(dist.keys()), {"#FFFFFF", "#526378", "#00335C", "#3C8527", "#4ADE32"})
        self.assertAlmostEqual(dist["#FFFFFF"], 78.54, delta=0.1)
        self.assertAlmostEqual(dist["#3C8527"], 9.50, delta=0.1)
        self.assertAlmostEqual(dist["#526378"], 5.52, delta=0.1)
        self.assertAlmostEqual(dist["#00335C"], 5.52, delta=0.1)
        self.assertAlmostEqual(dist["#4ADE32"], 0.93, delta=0.05)
        self.assertAlmostEqual(100.0 - dist["#FFFFFF"], 21.46, delta=0.1)
        self.assertAlmostEqual(sum(dist.values()), 100.0, places=4)

        with tempfile.TemporaryDirectory() as td:
            bundle = cvr_green_lantern_icon_rasterizer.write_desktop_icon_bundle(Path(td))
            png = bundle["png"].read_bytes()
            ico = bundle["ico"].read_bytes()
            self.assertEqual(png[:8], b"\x89PNG\r\n\x1a\n")
            w, h, bit_depth, color_type = struct.unpack(">IIBB", png[16:26])
            self.assertEqual((w, h, bit_depth, color_type), (256, 256, 8, 6))
            reserved, ico_type, count = struct.unpack("<HHH", ico[:6])
            self.assertEqual((reserved, ico_type, count), (0, 1, 4))

            info = desktop_installer.install_desktop_launcher(
                bin_gui_path=Path(td) / "chaos-vr-companion-gui",
                applications_dir=Path(td) / "apps",
                desktop_dir=Path(td) / "desk",
                icon_dir=Path(td) / "icons",
            )
            self.assertEqual(Path(info["icon_path"]).read_bytes(), png)

    def test_zero_banned_tokens_em_dashes_scale_zero_and_brand_gate(self) -> None:
        for rel in AUTHORED_FILES:
            text = (ROOT / rel).read_text(encoding="utf-8")
            self.assertNotIn("\u2014", text, f"U+2014 found in {rel}")
            found_hexes = {m.group(0).upper() for m in HEX_RE.finditer(text)}
            self.assertEqual(found_hexes & BANNED_HEXES, set(), f"banned hex in {rel}")
            low = text.lower()
            for leaked in LEAKED_TOKENS:
                self.assertNotIn(leaked, low, f"leaked token {leaked!r} in {rel}")
            self.assertIsNone(SCALE_ZERO_RE.search(text), f"zero-scale pop in {rel}")
            self.assertIsNone(BARE_100VH_RE.search(text), f"bare 100vh in {rel}")
            self.assertIsNone(UNGUARDED_HOVER_RE.search(text), f"unguarded :hover in {rel}")
        self.assertEqual(check_brand_palette.audit_repo(ROOT), [])


if __name__ == "__main__":
    unittest.main()
