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
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "scripts/ci"))
sys.path.insert(0, str(ROOT / "tools/rog-baker"))

import check_brand_palette  # noqa: E402
from chaos_vr_baker import caliber_baker_theme, cvr_green_lantern_icon_rasterizer  # noqa: E402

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
        self.assertLessEqual(_max_path_radius_dp(fg_path), 25.0)
        self.assertGreater(_max_path_radius_dp(fg_path), 24.0)

        mono_text = mono_path.read_text(encoding="utf-8")
        mono_colors = {m.group(0).upper() for m in HEX_RE.finditer(mono_text)}
        self.assertEqual(mono_colors, {"#000000"})
        self.assertLessEqual(_max_path_radius_dp(mono_path), 25.0)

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
        self.assertEqual(data["properties"]["backgroundColor"], "#FFFFFF")
        self.assertTrue(data["properties"]["opaque"])
        sizes = {img["size"] for img in data["images"]}
        for req in ("20x20", "29x29", "40x40", "60x60", "76x76", "83.5x83.5", "1024x1024"):
            self.assertIn(req, sizes)
        self.assertEqual(
            set(data["properties"]["emblemPalette"]),
            {"#FFFFFF", "#526378", "#00335C", "#3C8527", "#4ADE32"},
        )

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
            "44.0",
            "#3C8527",
            "#4ADE32",
            "#1E293B",
            "monospacedDigit()",
            "productionTunerEnabled = false",
        ):
            self.assertIn(token, swift_text)

    def test_rog_baker_theme_and_tuner_strip(self) -> None:
        self.assertFalse(caliber_baker_theme.PRODUCTION_TUNER_ENABLED)
        self.assertIsNone(caliber_baker_theme.build_dev_tuner_config())
        self.assertIsNotNone(caliber_baker_theme.build_dev_tuner_config(production_enabled=True))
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
        self.assertEqual(caliber_baker_theme.enforce_desktop_hit_target_px(20), 36)
        self.assertTrue(caliber_baker_theme.within_doherty_budget(100, 400))
        self.assertFalse(caliber_baker_theme.within_doherty_budget(120, 400))
        with self.assertRaises(ValueError):
            caliber_baker_theme.validate_primary_ctas(2)

    def test_rasterizer_produces_exact_palette_and_valid_png_ico(self) -> None:
        self.assertLessEqual(cvr_green_lantern_icon_rasterizer.max_vertex_radius_dp(), 25.0)
        rgba = cvr_green_lantern_icon_rasterizer.rasterize_rgba(256)
        self.assertEqual(len(rgba), 256 * 256 * 4)
        dist = cvr_green_lantern_icon_rasterizer.color_distribution(rgba, 256)
        sapphire = "#" + "005596"
        self.assertEqual(dist.get(sapphire, 0.0), 0.0)
        self.assertEqual(set(dist.keys()), {"#FFFFFF", "#526378", "#00335C", "#3C8527", "#4ADE32"})
        self.assertAlmostEqual(dist["#FFFFFF"], 86.15, delta=0.5)
        self.assertAlmostEqual(dist["#526378"], 3.63, delta=0.25)
        self.assertAlmostEqual(dist["#00335C"], 3.63, delta=0.25)
        self.assertAlmostEqual(dist["#3C8527"], 6.20, delta=0.35)
        self.assertAlmostEqual(dist["#4ADE32"], 0.39, delta=0.15)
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
