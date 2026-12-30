#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Caliber Design System v2.1 + Voxel Emerald & caliber-v1 icon gate for Chaos VR.

Checks:
1. 0% #005596 (Krypton Sapphire) and 0% of the 32 legacy Caliber hex codes across active files.
2. Required Voxel Emerald (#3C8527, #4ADE32) tokens present in colors.xml and adaptive icon.
3. Adaptive icon background (#FFFFFF Calm Canvas), foreground & monochrome pure M/L/H/V/Z vectors
   with every transformed vertex strictly within radius r <= 31.0dp from (54, 54).
4. Pure-vector caliber-v1 SVGs under docs/brand/ (no <text>, <script>, <foreignObject>, <image>,
   <style>, no external URIs, M/L/H/V/Z commands only).
5. WCAG 2.2 SC 1.4.11: files using #C4162A on dark UI must also carry #64748B or #FFFFFF framing.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import math
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
ANDROID_NS = "{http://schemas.android.com/apk/res/android}"

FORBIDDEN_SAPPHIRE = "#005596"
LEGACY_33_HEXES = frozenset({
    "#06080D", "#10141C", "#161C28", "#F2F7FF", "#F2F7FC", "#FF3B4D", "#2F7DFF", "#61D4FF",
    "#1B5FD6", "#0A6FBF", "#0060A8", "#006EC0", "#0162AB", "#00E5FF", "#474747", "#484848",
    "#083344", "#06B6D4", "#0B1220", "#07111F", "#102A31", "#00263F", "#AF0505", "#FFB547",
    "#FFC46B", "#7FD8C4", "#4CC2FF", "#8CC8FF", "#7CC4FA", "#F5FDFF", "#DFF5F4", "#0EA5E9",
    "#14B8A6",
})
LEGACY_32_HEXES = LEGACY_33_HEXES - {"#F2F7FC"}
FORBIDDEN_HEXES = LEGACY_33_HEXES | {FORBIDDEN_SAPPHIRE}
MAX_ADAPTIVE_VERTEX_RADIUS_DP = 31.0
MIN_RAIL_TO_RING_MOAT_DP = 3.9375

SCAN_EXTS = frozenset({
    ".kt", ".java", ".swift", ".xml", ".svg", ".glsl", ".vert", ".frag", ".comp",
    ".h", ".hpp", ".cpp", ".c", ".kts", ".py", ".sh", ".json", ".properties",
})
ALWAYS_SKIP_DIRS = frozenset({".git", ".gradle", ".cxx", "__pycache__"})
ROOT_BUILD_SKIP_DIRS = frozenset({
    "build", "build-host", "build-codeql-cpp", "dist", "target",
    "allure-report", "allure-results", "execution-summary", "performanceReport",
})
MODULE_BUILD_SKIP_DIRS = frozenset({
    "build", "target", "allure-report", "allure-results", "execution-summary", "performanceReport",
})
SKIP_DIRS = ALWAYS_SKIP_DIRS | ROOT_BUILD_SKIP_DIRS
BAN_DOC_FILES = frozenset({
    "README.md",
    "NOTICE.md",
    "scripts/ci/check_brand_palette.py",
    "scripts/ci/check_ios_xtool_package.py",
    "tests/test_ci_gates.py",
    "tests/test_cvr_green_lantern_icon_and_caliber_v21.py",
    "tests/test_xtool_ios_and_setup_113.py",
    "app/src/test/java/org/automatest/chaosvr/ui/caliber/CaliberVrMotionAndComponentsTest.kt",
    "app/src/test/java/org/automatest/chaosvr/ui/caliber/CaliberV21ParityAndManifestTest.kt",
})

HEX_RE = re.compile(r"(?:#(?:[0-9A-Fa-f]{2})?|\b0[xX](?:[0-9A-Fa-f]{2})?)([0-9A-Fa-f]{6})(?![0-9A-Fa-f])")
PATH_TOKEN_RE = re.compile(r"[A-Za-z]|[-+]?(?:\d*\.\d+|\d+)(?:[eE][-+]?\d+)?")
ALLOWED_CMDS = frozenset("MLHVZ")
FORBIDDEN_SVG_TAGS = frozenset({"text", "script", "foreignObject", "image", "style", "use", "animate", "feImage"})
FORBIDDEN_URI_RE = re.compile(r"(?:https?://|url\s*\(|javascript:|data:)", re.IGNORECASE)
SVG_NS_RE = re.compile(r'xmlns="http://www\.w3\.org/2000/svg"')


def _extract_rgb_hexes(text: str) -> set[str]:
    return {f"#{m.group(1).upper()}" for m in HEX_RE.finditer(text)}


def _should_skip(rel_parts: tuple[str, ...]) -> bool:
    dirs = rel_parts[:-1]
    if not dirs:
        return False
    if any(part in ALWAYS_SKIP_DIRS for part in dirs):
        return True
    if dirs[0] in ROOT_BUILD_SKIP_DIRS:
        return True
    if len(dirs) >= 2 and dirs[1] in MODULE_BUILD_SKIP_DIRS and dirs[0] not in ("scripts", "docs", "tests"):
        return True
    return False


def _is_ban_doc(rel: str) -> bool:
    return rel in BAN_DOC_FILES or rel.startswith("docs/adr/")


def _parse_subpath_polygons(d_attr: str) -> tuple[list[list[tuple[float, float]]], set[str]]:
    tokens = PATH_TOKEN_RE.findall(d_attr)
    bad_cmds: set[str] = set()
    subpaths: list[list[tuple[float, float]]] = []
    cur_poly: list[tuple[float, float]] = []
    i = 0
    cmd = ""
    cx, cy = 0.0, 0.0
    sx, sy = 0.0, 0.0
    while i < len(tokens):
        tok = tokens[i]
        if tok.isalpha():
            cmd = tok
            i += 1
            if cmd == "Z":
                cx, cy = sx, sy
                if cur_poly:
                    subpaths.append(cur_poly)
                    cur_poly = []
            elif cmd not in ALLOWED_CMDS:
                bad_cmds.add(cmd)
            elif cmd in ("M", "L") and (i + 1 >= len(tokens) or tokens[i].isalpha() or tokens[i + 1].isalpha()):
                bad_cmds.add(f"{cmd}:truncated")
            elif cmd in ("H", "V") and (i >= len(tokens) or tokens[i].isalpha()):
                bad_cmds.add(f"{cmd}:truncated")
            continue
        if cmd in ("M", "L"):
            if i + 1 >= len(tokens) or tokens[i].isalpha() or tokens[i + 1].isalpha():
                bad_cmds.add(f"{cmd}:truncated")
                break
            x, y = float(tokens[i]), float(tokens[i + 1])
            i += 2
            cx, cy = x, y
            if cmd == "M":
                if cur_poly:
                    subpaths.append(cur_poly)
                    cur_poly = []
                sx, sy = x, y
                cmd = "L"
            cur_poly.append((cx, cy))
        elif cmd == "H":
            if i >= len(tokens) or tokens[i].isalpha():
                bad_cmds.add("H:truncated")
                break
            x = float(tokens[i])
            i += 1
            cx = x
            cur_poly.append((cx, cy))
        elif cmd == "V":
            if i >= len(tokens) or tokens[i].isalpha():
                bad_cmds.add("V:truncated")
                break
            y = float(tokens[i])
            i += 1
            cy = y
            cur_poly.append((cx, cy))
        else:
            bad_cmds.add(cmd or "?")
            i += 1
    if cur_poly:
        subpaths.append(cur_poly)
    return subpaths, bad_cmds


def _segment_y_extrema_in_x_band(
    poly: list[tuple[float, float]],
    x_min: float,
    x_max: float,
) -> tuple[float | None, float | None]:
    """Return (min_y, max_y) of polygon edges clipped to [x_min, x_max]."""
    ys: list[float] = []
    n = len(poly)
    for idx in range(n):
        x1, y1 = poly[idx]
        x2, y2 = poly[(idx + 1) % n]
        if abs(x2 - x1) < 1e-9:
            if x_min - 1e-6 <= x1 <= x_max + 1e-6:
                ys.extend((y1, y2))
            continue
        if x1 > x2:
            x1, y1, x2, y2 = x2, y2, x1, y1
        lo = max(x1, x_min)
        hi = min(x2, x_max)
        if lo <= hi + 1e-9:
            t_lo = (lo - x1) / (x2 - x1)
            t_hi = (hi - x1) / (x2 - x1)
            ys.append(y1 + t_lo * (y2 - y1))
            ys.append(y1 + t_hi * (y2 - y1))
    if not ys:
        return None, None
    return min(ys), max(ys)


def _compute_rail_to_ring_moat_dp(
    tree: ET.Element,
    parent_map: dict[ET.Element, ET.Element],
    scale_x: float,
    scale_y: float,
) -> tuple[float | None, str | None]:
    """Compute minimum vertical rail-to-ring moat (dp) between top/bottom rails and emerald ring."""
    top_rails: list[list[tuple[float, float]]] = []
    bottom_rails: list[list[tuple[float, float]]] = []
    emerald_polys: list[list[tuple[float, float]]] = []

    for elem in tree.iter():
        if elem.tag.rsplit("}", 1)[-1] != "path":
            continue
        fill = elem.attrib.get(f"{ANDROID_NS}fillColor", "").strip().upper()
        d_attr = elem.attrib.get(f"{ANDROID_NS}pathData", "")
        subpaths, _ = _parse_subpath_polygons(d_attr)
        transformed = [
            [
                (
                    _apply_group_chain(elem, parent_map, px, py)[0] * scale_x,
                    _apply_group_chain(elem, parent_map, px, py)[1] * scale_y,
                )
                for px, py in poly
            ]
            for poly in subpaths
            if len(poly) >= 3
        ]
        if fill == "#526378":
            top_rails.extend(transformed)
        elif fill == "#00335C":
            bottom_rails.extend(transformed)
        elif fill == "#3C8527":
            emerald_polys.extend(transformed)

    if not top_rails or not bottom_rails or not emerald_polys:
        return None, "missing required Green Lantern rails (#526378/#00335C) or emerald ring (#3C8527)"

    def _bbox_area(poly: list[tuple[float, float]]) -> float:
        xs = [p[0] for p in poly]
        ys = [p[1] for p in poly]
        return (max(xs) - min(xs)) * (max(ys) - min(ys))

    ring = max(emerald_polys, key=_bbox_area)
    ring_top_y = min(p[1] for p in ring)
    ring_bot_y = max(p[1] for p in ring)
    top_xs = [p[0] for p in ring if abs(p[1] - ring_top_y) <= 1e-4]
    bot_xs = [p[0] for p in ring if abs(p[1] - ring_bot_y) <= 1e-4]
    top_x_min, top_x_max = min(top_xs), max(top_xs)
    bot_x_min, bot_x_max = min(bot_xs), max(bot_xs)
    if top_x_max - top_x_min <= 1e-4 or bot_x_max - bot_x_min <= 1e-4:
        return None, "degenerate ring flat edge width for rail-to-ring moat calculation"

    top_rail_max_ys: list[float] = []
    for rail in top_rails:
        _, max_y = _segment_y_extrema_in_x_band(rail, top_x_min, top_x_max)
        if max_y is not None:
            top_rail_max_ys.append(max_y)
    bot_rail_min_ys: list[float] = []
    for rail in bottom_rails:
        min_y, _ = _segment_y_extrema_in_x_band(rail, bot_x_min, bot_x_max)
        if min_y is not None:
            bot_rail_min_ys.append(min_y)

    if not top_rail_max_ys or not bot_rail_min_ys:
        return None, "rail geometry does not span emerald ring corridor"

    top_moat = ring_top_y - max(top_rail_max_ys)
    bot_moat = min(bot_rail_min_ys) - ring_bot_y
    return min(top_moat, bot_moat), None


def _parse_path_vertices(d_attr: str) -> tuple[list[tuple[float, float]], set[str]]:
    subpaths, bad_cmds = _parse_subpath_polygons(d_attr)
    pts = [pt for poly in subpaths for pt in poly]
    return pts, bad_cmds


def _apply_group_chain(
    elem: ET.Element,
    parent_map: dict[ET.Element, ET.Element],
    x: float,
    y: float,
) -> tuple[float, float]:
    chain: list[ET.Element] = []
    cur: ET.Element | None = elem
    while cur is not None:
        cur = parent_map.get(cur)
        if cur is not None and cur.tag.rsplit("}", 1)[-1] == "group":
            chain.append(cur)
    for grp in chain:
        px = float(grp.attrib.get(f"{ANDROID_NS}pivotX", "0"))
        py = float(grp.attrib.get(f"{ANDROID_NS}pivotY", "0"))
        sx = float(grp.attrib.get(f"{ANDROID_NS}scaleX", "1"))
        sy = float(grp.attrib.get(f"{ANDROID_NS}scaleY", "1"))
        tx = float(grp.attrib.get(f"{ANDROID_NS}translateX", "0"))
        ty = float(grp.attrib.get(f"{ANDROID_NS}translateY", "0"))
        rot_deg = float(grp.attrib.get(f"{ANDROID_NS}rotation", "0"))
        rx, ry = (x - px) * sx, (y - py) * sy
        if rot_deg != 0.0:
            rad = math.radians(rot_deg)
            ca, sa = math.cos(rad), math.sin(rad)
            rx, ry = rx * ca - ry * sa, rx * sa + ry * ca
        x, y = rx + px + tx, ry + py + ty
    return x, y


def audit_repo(root: Path) -> list[str]:
    findings: list[str] = []

    # 1. Scan active files for forbidden hexes and WCAG 2.2 SC 1.4.11 framing on #C4162A
    root_resolved = root.resolve()
    for path in sorted(root.rglob("*")):
        if not path.is_file():
            continue
        rel_parts = path.relative_to(root).parts
        if _should_skip(rel_parts):
            continue
        if path.suffix.lower() not in SCAN_EXTS:
            continue
        rel = path.relative_to(root).as_posix()
        if path.is_symlink():
            findings.append(f"{rel}: symlink rejected in brand palette scan")
            continue
        if _is_ban_doc(rel):
            continue
        try:
            text = path.read_text(encoding="utf-8")
        except (OSError, UnicodeDecodeError):
            continue
        colors = _extract_rgb_hexes(text)
        bad = sorted(colors & FORBIDDEN_HEXES)
        if bad:
            findings.append(f"{rel}: forbidden palette hex(es) found: {', '.join(bad)}")
        if (
            "#C4162A" in colors
            and "#0F172A" in colors
            and not ({"#64748B", "#FFFFFF"} & colors)
        ):
            findings.append(
                f"{rel}: #C4162A on dark #0F172A surface missing WCAG 2.2 SC 1.4.11 framing (#64748B/#FFFFFF)"
            )

    # 2. Check Voxel Emerald palette tokens in colors.xml
    colors_xml = root / "app/src/main/res/values/colors.xml"
    if not colors_xml.is_file():
        findings.append("missing app/src/main/res/values/colors.xml")
    else:
        ctext = colors_xml.read_text(encoding="utf-8").upper()
        for req in ("#3C8527", "#4ADE32", "#0F172A", "#64748B", "#FFFFFF"):
            if req not in ctext:
                findings.append(f"colors.xml: missing required token {req}")

    # 3. Adaptive icon background must be #FFFFFF Calm Canvas
    bg_xml = root / "app/src/main/res/drawable/ic_launcher_background.xml"
    if not bg_xml.is_file():
        findings.append("missing app/src/main/res/drawable/ic_launcher_background.xml")
    else:
        bg_colors = _extract_rgb_hexes(bg_xml.read_text(encoding="utf-8"))
        if bg_colors != {"#FFFFFF"}:
            findings.append(f"ic_launcher_background.xml: expected only #FFFFFF, got {sorted(bg_colors)}")

    # 4. Foreground & monochrome adaptive icon geometry (caliber-v1: M/L/H/V/Z, r <= 31.0dp)
    for icon_name, require_emerald in (
        ("ic_launcher_foreground.xml", True),
        ("ic_launcher_monochrome.xml", False),
    ):
        icon_path = root / "app/src/main/res/drawable" / icon_name
        if not icon_path.is_file():
            findings.append(f"missing app/src/main/res/drawable/{icon_name}")
            continue
        raw = icon_path.read_text(encoding="utf-8")
        ic_colors = {m.group(0).upper() for m in HEX_RE.finditer(raw)}
        if require_emerald:
            for req in ("#3C8527", "#4ADE32"):
                if req not in ic_colors:
                    findings.append(f"{icon_name}: missing Voxel Emerald token {req}")
        elif len(ic_colors) > 1:
            findings.append(
                f"{icon_name}: monochrome layer must use a single alpha-mask fill color (negative-space cutouts only), got {sorted(ic_colors)}"
            )
        try:
            tree = ET.fromstring(raw)
        except ET.ParseError as exc:
            findings.append(f"{icon_name}: invalid XML ({exc})")
            continue
        parent_map = {child: parent for parent in tree.iter() for child in parent}
        vw = float(tree.attrib.get(f"{ANDROID_NS}viewportWidth", "108"))
        vh = float(tree.attrib.get(f"{ANDROID_NS}viewportHeight", "108"))
        if vw <= 0.0 or vh <= 0.0:
            findings.append(f"{icon_name}: viewportWidth/viewportHeight must be > 0 (got {vw}x{vh})")
            continue
        cx0, cy0 = vw / 2.0, vh / 2.0
        scale_x = 108.0 / vw
        scale_y = 108.0 / vh
        max_r = 0.0
        for elem in tree.iter():
            if elem.tag.rsplit("}", 1)[-1] != "path":
                continue
            d_attr = elem.attrib.get(f"{ANDROID_NS}pathData", "")
            pts, bad_cmds = _parse_path_vertices(d_attr)
            if bad_cmds:
                findings.append(f"{icon_name}: non-MLHVZ path command(s): {sorted(bad_cmds)}")
            for px, py in pts:
                tx, ty = _apply_group_chain(elem, parent_map, px, py)
                r_dp = math.hypot((tx - cx0) * scale_x, (ty - cy0) * scale_y)
                if r_dp > max_r:
                    max_r = r_dp
        if max_r == 0.0:
            findings.append(f"{icon_name}: no path vertices found")
        elif max_r > MAX_ADAPTIVE_VERTEX_RADIUS_DP + 1e-6:
            findings.append(
                f"{icon_name}: vertex radius {max_r:.2f}dp exceeds caliber-v1 cap {MAX_ADAPTIVE_VERTEX_RADIUS_DP:.2f}dp"
            )
        if require_emerald:
            moat_dp, moat_err = _compute_rail_to_ring_moat_dp(tree, parent_map, scale_x, scale_y)
            if moat_err is not None:
                findings.append(f"{icon_name}: {moat_err}")
            elif moat_dp is not None and moat_dp < MIN_RAIL_TO_RING_MOAT_DP - 1e-6:
                findings.append(
                    f"{icon_name}: rail_to_ring_moat_dp {moat_dp:.4f}dp below minimum {MIN_RAIL_TO_RING_MOAT_DP:.4f}dp"
                )

    # 5. Pure-vector caliber-v1 SVGs under docs/brand/ (Zero-CLS explicit width/height/viewBox)
    brand_dir = root / "docs/brand"
    svgs = sorted(brand_dir.glob("*.svg")) if brand_dir.is_dir() else []
    if not svgs:
        findings.append("docs/brand/: expected at least one caliber-v1 SVG")
    for svg in svgs:
        rel = svg.relative_to(root).as_posix()
        text = svg.read_text(encoding="utf-8")
        if FORBIDDEN_URI_RE.search(SVG_NS_RE.sub("", text)):
            findings.append(f"{rel}: forbidden external/active URI reference")
        try:
            tree = ET.fromstring(text)
        except ET.ParseError as exc:
            findings.append(f"{rel}: invalid XML ({exc})")
            continue
        if tree.attrib.get("data-geometry") != "caliber-v1":
            findings.append(f'{rel}: missing root attribute data-geometry="caliber-v1"')
        for attr in ("width", "height", "viewBox"):
            if not tree.attrib.get(attr, "").strip():
                findings.append(f"{rel}: missing Zero-CLS attribute {attr!r}")
        for elem in tree.iter():
            tag = elem.tag.rsplit("}", 1)[-1]
            if tag in FORBIDDEN_SVG_TAGS:
                findings.append(f"{rel}: forbidden SVG element <{tag}>")
            if tag == "path":
                _, bad_cmds = _parse_path_vertices(elem.attrib.get("d", ""))
                if bad_cmds:
                    findings.append(f"{rel}: non-MLHVZ path command(s): {sorted(bad_cmds)}")

    # 6. Validate brand-manifest.json metrics & file SHA-256 parity when present
    manifest_path = brand_dir / "brand-manifest.json"
    if manifest_path.is_file():
        try:
            manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
        except (OSError, json.JSONDecodeError) as exc:
            findings.append(f"docs/brand/brand-manifest.json: invalid JSON ({exc})")
        else:
            if manifest.get("canonicalName") != "Chaos VR":
                findings.append("docs/brand/brand-manifest.json: canonicalName must be 'Chaos VR'")
            metrics = manifest.get("adaptiveIconMetrics") or {}
            if float(metrics.get("safeZoneLimitDp", 999)) > MAX_ADAPTIVE_VERTEX_RADIUS_DP:
                findings.append("docs/brand/brand-manifest.json: safeZoneLimitDp exceeds 31.0dp")
            if float(metrics.get("maxVertexRadiusDp", 999)) > MAX_ADAPTIVE_VERTEX_RADIUS_DP:
                findings.append("docs/brand/brand-manifest.json: maxVertexRadiusDp exceeds 31.0dp")
            if float(metrics.get("railToRingMoatDp", 0.0)) < MIN_RAIL_TO_RING_MOAT_DP - 1e-6:
                findings.append(
                    f"docs/brand/brand-manifest.json: railToRingMoatDp below {MIN_RAIL_TO_RING_MOAT_DP:.4f}dp"
                )
            for rel_file, meta in (manifest.get("files") or {}).items():
                rel_p = Path(rel_file)
                if rel_p.is_absolute() or ".." in rel_p.parts:
                    findings.append(f"docs/brand/brand-manifest.json: path traversal rejected for {rel_file}")
                    continue
                target = root / rel_p
                if target.is_symlink():
                    findings.append(f"docs/brand/brand-manifest.json: symlink asset rejected for {rel_file}")
                    continue
                try:
                    resolved = target.resolve(strict=True)
                except OSError:
                    findings.append(f"docs/brand/brand-manifest.json: missing listed asset {rel_file}")
                    continue
                if not resolved.is_relative_to(root_resolved):
                    findings.append(f"docs/brand/brand-manifest.json: escaped root rejected for {rel_file}")
                    continue
                if not resolved.is_file():
                    findings.append(f"docs/brand/brand-manifest.json: missing listed asset {rel_file}")
                    continue
                actual_sha = hashlib.sha256(resolved.read_bytes()).hexdigest()
                if meta.get("sha256") != actual_sha:
                    findings.append(f"docs/brand/brand-manifest.json: sha256 mismatch for {rel_file}")

    return findings


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--root", type=Path, default=ROOT)
    args = parser.parse_args(argv)
    findings = audit_repo(args.root.resolve())
    if findings:
        for item in findings:
            print(f"[BRAND-FAIL] {item}", file=sys.stderr)
        return 1
    print(
        "PASS: Caliber v2.1 + Voxel Emerald & caliber-v1 icon gate passed "
        "(0% #005596, 0% 33 legacy hexes, r <= 31.0dp, moat >= 3.9375dp)."
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
