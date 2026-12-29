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
import math
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
ANDROID_NS = "{http://schemas.android.com/apk/res/android}"

FORBIDDEN_SAPPHIRE = "#005596"
LEGACY_32_HEXES = frozenset({
    "#06080D", "#10141C", "#161C28", "#F2F7FF", "#FF3B4D", "#2F7DFF", "#61D4FF", "#1B5FD6",
    "#0A6FBF", "#0060A8", "#006EC0", "#0162AB", "#00E5FF", "#474747", "#484848", "#083344",
    "#06B6D4", "#0B1220", "#07111F", "#102A31", "#00263F", "#AF0505", "#FFB547", "#FFC46B",
    "#7FD8C4", "#4CC2FF", "#8CC8FF", "#7CC4FA", "#F5FDFF", "#DFF5F4", "#0EA5E9", "#14B8A6",
})
FORBIDDEN_HEXES = LEGACY_32_HEXES | {FORBIDDEN_SAPPHIRE}

SCAN_EXTS = frozenset({
    ".kt", ".java", ".xml", ".svg", ".glsl", ".vert", ".frag", ".comp",
    ".h", ".hpp", ".cpp", ".c", ".kts", ".py", ".sh", ".json", ".properties",
})
SKIP_DIRS = frozenset({
    ".git", ".gradle", "build", "build-host", "dist", ".cxx", "__pycache__",
    "target", "allure-report", "allure-results", "execution-summary", "performanceReport",
})
BAN_DOC_FILES = frozenset({
    "README.md",
    "NOTICE.md",
    "scripts/ci/check_brand_palette.py",
    "tests/test_ci_gates.py",
})

HEX_RE = re.compile(r"#[0-9A-Fa-f]{6}\b")
PATH_TOKEN_RE = re.compile(r"[A-Za-z]|[-+]?(?:\d*\.\d+|\d+)(?:[eE][-+]?\d+)?")
ALLOWED_CMDS = frozenset("MLHVZ")
FORBIDDEN_SVG_TAGS = frozenset({"text", "script", "foreignObject", "image", "style"})
FORBIDDEN_URI_RE = re.compile(r"(?:https?://|url\s*\(|javascript:)", re.IGNORECASE)
SVG_NS_RE = re.compile(r'xmlns="http://www\.w3\.org/2000/svg"')


def _is_ban_doc(rel: str) -> bool:
    return rel in BAN_DOC_FILES or rel.startswith("docs/adr/")


def _parse_path_vertices(d_attr: str) -> tuple[list[tuple[float, float]], set[str]]:
    tokens = PATH_TOKEN_RE.findall(d_attr)
    bad_cmds: set[str] = set()
    pts: list[tuple[float, float]] = []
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
            elif cmd not in ALLOWED_CMDS:
                bad_cmds.add(cmd)
            continue
        if cmd in ("M", "L"):
            if i + 1 >= len(tokens):
                bad_cmds.add(f"{cmd}:truncated")
                break
            x, y = float(tokens[i]), float(tokens[i + 1])
            i += 2
            cx, cy = x, y
            if cmd == "M":
                sx, sy = x, y
                cmd = "L"
            pts.append((cx, cy))
        elif cmd == "H":
            x = float(tokens[i])
            i += 1
            cx = x
            pts.append((cx, cy))
        elif cmd == "V":
            y = float(tokens[i])
            i += 1
            cy = y
            pts.append((cx, cy))
        else:
            bad_cmds.add(cmd or "?")
            i += 1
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
    for path in sorted(root.rglob("*")):
        if not path.is_file():
            continue
        if any(part in SKIP_DIRS for part in path.relative_to(root).parts):
            continue
        if path.suffix.lower() not in SCAN_EXTS:
            continue
        rel = path.relative_to(root).as_posix()
        if _is_ban_doc(rel):
            continue
        try:
            text = path.read_text(encoding="utf-8")
        except (OSError, UnicodeDecodeError):
            continue
        colors = {m.group(0).upper() for m in HEX_RE.finditer(text)}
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
        bg_colors = {m.group(0).upper() for m in HEX_RE.finditer(bg_xml.read_text(encoding="utf-8"))}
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
        cx0, cy0 = vw / 2.0, vh / 2.0
        scale_to_dp = 108.0 / vw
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
                r_dp = math.hypot((tx - cx0) * scale_to_dp, (ty - cy0) * scale_to_dp)
                if r_dp > max_r:
                    max_r = r_dp
        if max_r == 0.0:
            findings.append(f"{icon_name}: no path vertices found")
        elif max_r > 31.0 + 1e-6:
            findings.append(f"{icon_name}: vertex radius {max_r:.2f}dp exceeds caliber-v1 cap 31.00dp")

    # 5. Pure-vector caliber-v1 SVGs under docs/brand/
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
        for elem in tree.iter():
            tag = elem.tag.rsplit("}", 1)[-1]
            if tag in FORBIDDEN_SVG_TAGS:
                findings.append(f"{rel}: forbidden SVG element <{tag}>")
            if tag == "path":
                _, bad_cmds = _parse_path_vertices(elem.attrib.get("d", ""))
                if bad_cmds:
                    findings.append(f"{rel}: non-MLHVZ path command(s): {sorted(bad_cmds)}")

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
    print("PASS: Caliber v2.1 + Voxel Emerald & caliber-v1 icon gate passed (0% #005596, r <= 31dp).")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
