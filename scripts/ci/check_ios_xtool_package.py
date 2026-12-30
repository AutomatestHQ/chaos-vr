#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Fast Linux structural, COPPA, and Caliber v2.1 + Voxel Emerald CI gate for ios-player/ xtool package (#113)."""
from __future__ import annotations

import argparse
import plistlib
import re
import struct
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tools" / "rog-baker"))
sys.path.insert(0, str(ROOT / "scripts" / "ci"))

import check_brand_palette  # noqa: E402
from chaos_vr_baker import version_resolver  # noqa: E402

_XCODE_MACRO_RE = re.compile(r"\$\([^)]+\)")
_HEX_RE = re.compile(r"#[0-9A-Fa-f]{6}\b")
_FORBIDDEN_LEGACY_HEXES = check_brand_palette.FORBIDDEN_HEXES | {"#" + "F2F7FC"}
_FORBIDDEN_PROD_STRINGS = (
    "dial" + "kit",
    "__caliber_" + "tuner__",
    "impeccable." + "style",
)
BANNED_IOS_COPPA_KEYS = frozenset({
    "NSMicrophoneUsageDescription",
    "NSCameraUsageDescription",
    "NSUserTrackingUsageDescription",
    "NSLocationWhenInUseUsageDescription",
    "NSLocationAlwaysUsageDescription",
    "NSLocationAlwaysAndWhenInUseUsageDescription",
    "NSContactsUsageDescription",
    "NSPhotoLibraryUsageDescription",
    "NSPhotoLibraryAddUsageDescription",
    "NSBluetoothAlwaysUsageDescription",
    "NSCalendarsUsageDescription",
})


def _walk_plist_strings(obj: object, prefix: str = "") -> list[tuple[str, str]]:
    out: list[tuple[str, str]] = []
    if isinstance(obj, str):
        out.append((prefix or "<root>", obj))
    elif isinstance(obj, dict):
        for k, v in obj.items():
            out.extend(_walk_plist_strings(v, f"{prefix}.{k}" if prefix else str(k)))
    elif isinstance(obj, list):
        for i, item in enumerate(obj):
            out.extend(_walk_plist_strings(item, f"{prefix}[{i}]"))
    return out


def _parse_simple_yaml_kv(text: str) -> dict[str, str]:
    parsed: dict[str, str] = {}
    for raw_line in text.splitlines():
        line = raw_line.split("#", 1)[0].strip()
        if not line or ":" not in line:
            continue
        key, val = line.split(":", 1)
        parsed[key.strip()] = val.strip().strip('"').strip("'")
    return parsed


def audit_ios_xtool_package(repo_root: Path) -> list[str]:
    errors: list[str] = []
    ios_dir = repo_root / "ios-player"
    if not ios_dir.is_dir():
        return [f"Missing ios-player/ directory at {ios_dir}"]

    # 1. Validate xtool.yml
    xtool_yml = ios_dir / "xtool.yml"
    expected_icon_rel = "ChaosVR/Resources/Assets.xcassets/AppIcon.appiconset/AppIcon-1024x1024.png"
    if xtool_yml.is_symlink():
        errors.append("Refusing symlink ios-player/xtool.yml")
    elif not xtool_yml.is_file():
        errors.append("Missing ios-player/xtool.yml")
    else:
        kv = _parse_simple_yaml_kv(xtool_yml.read_text(encoding="utf-8"))
        if kv.get("version") != "1":
            errors.append(f"ios-player/xtool.yml must set version: 1 (got {kv.get('version')!r})")
        if kv.get("bundleID") != "org.automatest.chaosvr":
            errors.append(
                f"ios-player/xtool.yml must set bundleID: org.automatest.chaosvr (got {kv.get('bundleID')!r})"
            )
        if kv.get("product") != "ChaosVRApp":
            errors.append(f"ios-player/xtool.yml must set product: ChaosVRApp (got {kv.get('product')!r})")
        if kv.get("infoPath") != "Support/Info.xtool.plist":
            errors.append(
                f"ios-player/xtool.yml must set infoPath: Support/Info.xtool.plist (got {kv.get('infoPath')!r})"
            )
        icon_rel = kv.get("iconPath", "")
        if icon_rel != expected_icon_rel:
            errors.append(f"ios-player/xtool.yml must set iconPath: {expected_icon_rel} (got {icon_rel!r})")
        else:
            icon_path = ios_dir / icon_rel
            if icon_path.is_symlink():
                errors.append(f"Refusing symlink iconPath: {icon_path}")
            elif not icon_path.is_file():
                errors.append(f"Missing icon PNG referenced by xtool.yml: {icon_path}")
            else:
                raw_icon = icon_path.read_bytes()
                if len(raw_icon) < 24 or raw_icon[:8] != b"\x89PNG\r\n\x1a\n":
                    errors.append(f"{icon_path} is not a valid PNG image")
                else:
                    w, h = struct.unpack(">II", raw_icon[16:24])
                    if w < 1024 or h < 1024 or w != h:
                        errors.append(f"{icon_path} must be a square >=1024x1024 PNG (got {w}x{h})")

    # 2. Validate Package.swift
    pkg_swift = ios_dir / "Package.swift"
    if pkg_swift.is_symlink():
        errors.append("Refusing symlink ios-player/Package.swift")
    elif not pkg_swift.is_file():
        errors.append("Missing ios-player/Package.swift")
    else:
        pkg_text = pkg_swift.read_text(encoding="utf-8")
        if not pkg_text.lstrip().startswith("// swift-tools-version: 6.0"):
            errors.append("ios-player/Package.swift must declare `// swift-tools-version: 6.0`")
        if ".iOS(.v17)" not in pkg_text:
            errors.append("ios-player/Package.swift must target .iOS(.v17)")
        if ".macOS(.v14)" not in pkg_text:
            errors.append("ios-player/Package.swift must declare .macOS(.v14) for swift test on macOS CI")
        if ".executable(" in pkg_text:
            errors.append(
                "ios-player/Package.swift must NOT expose .executable(...) products (xtool requires automatic .library)"
            )
        app_lib_re = re.compile(
            r'\.library\s*\(\s*name\s*:\s*"ChaosVRApp"\s*,\s*targets\s*:\s*\[\s*"ChaosVRApp"\s*\]\s*\)',
            re.S,
        )
        if not app_lib_re.search(pkg_text):
            errors.append(
                'ios-player/Package.swift must expose automatic .library(name: "ChaosVRApp", targets: ["ChaosVRApp"])'
            )
        if 'name: "ChaosVRCore"' not in pkg_text:
            errors.append('ios-player/Package.swift must define ChaosVRCore library/target')
        if 'name: "ChaosVRCoreTests"' not in pkg_text or ".testTarget(" not in pkg_text:
            errors.append('ios-player/Package.swift must define .testTarget(name: "ChaosVRCoreTests", ...)')

    # 3. Validate Support/Info.xtool.plist (Zero-macro, DTPlatformName=iphoneos, CalVer, COPPA zero-hw-perms)
    plist_path = ios_dir / "Support" / "Info.xtool.plist"
    if plist_path.is_symlink():
        errors.append("Refusing symlink ios-player/Support/Info.xtool.plist")
    elif not plist_path.is_file():
        errors.append("Missing ios-player/Support/Info.xtool.plist")
    else:
        try:
            plist_data = plistlib.loads(plist_path.read_bytes())
        except Exception as exc:
            errors.append(f"Invalid XML plist {plist_path}: {exc}")
            plist_data = None
        if isinstance(plist_data, dict):
            for key_path, val in _walk_plist_strings(plist_data):
                if _XCODE_MACRO_RE.search(val):
                    errors.append(f"ios-player/Support/Info.xtool.plist {key_path} contains Xcode macro: {val!r}")
            if "CFBundleExecutable" in plist_data:
                errors.append("ios-player/Support/Info.xtool.plist must omit CFBundleExecutable (auto-populated by xtool)")
            if plist_data.get("DTPlatformName") != "iphoneos":
                errors.append(
                    f"ios-player/Support/Info.xtool.plist must set DTPlatformName=iphoneos (got {plist_data.get('DTPlatformName')!r})"
                )
            if plist_data.get("CFBundleDisplayName") != "Chaos VR":
                errors.append("ios-player/Support/Info.xtool.plist must set CFBundleDisplayName='Chaos VR'")
            if plist_data.get("CFBundleName") != "Chaos VR":
                errors.append("ios-player/Support/Info.xtool.plist must set CFBundleName='Chaos VR'")
            if plist_data.get("CFBundleIdentifier") != "org.automatest.chaosvr":
                errors.append("ios-player/Support/Info.xtool.plist must set CFBundleIdentifier='org.automatest.chaosvr'")
            if plist_data.get("CADisableMinimumFrameDurationOnPhone") is not True:
                errors.append("ios-player/Support/Info.xtool.plist must set CADisableMinimumFrameDurationOnPhone=true")
            ats = plist_data.get("NSAppTransportSecurity")
            if not isinstance(ats, dict) or ats.get("NSAllowsArbitraryLoads") is not False:
                errors.append("ios-player/Support/Info.xtool.plist must set NSAppTransportSecurity.NSAllowsArbitraryLoads=false")
            orientations = plist_data.get("UISupportedInterfaceOrientations")
            if not isinstance(orientations, list) or not {
                "UIInterfaceOrientationPortrait",
                "UIInterfaceOrientationLandscapeLeft",
                "UIInterfaceOrientationLandscapeRight",
            }.issubset(set(orientations)):
                errors.append(
                    "ios-player/Support/Info.xtool.plist must support Portrait + LandscapeLeft + LandscapeRight"
                )
            for banned_key in sorted(BANNED_IOS_COPPA_KEYS & set(plist_data.keys())):
                errors.append(f"COPPA violation: ios-player/Support/Info.xtool.plist declares banned key {banned_key!r}")

            short_ver = plist_data.get("CFBundleShortVersionString")
            bundle_ver = plist_data.get("CFBundleVersion")
            if not isinstance(short_ver, str) or not version_resolver.COMMIT_VERSION_RE.fullmatch(short_ver):
                errors.append(f"CFBundleShortVersionString must be concrete CalVer 1.<YYYYMMDD>.<INDEX>, got {short_ver!r}")
            else:
                try:
                    major, _, _ = version_resolver.parse_commit_version(short_ver)
                    if major != version_resolver.MAJOR:
                        errors.append(f"CFBundleShortVersionString must use Chaos VR major 1, got {short_ver!r}")
                    expected_vc = str(version_resolver.version_to_android_code(short_ver))
                    if str(bundle_ver) != expected_vc:
                        errors.append(
                            f"CFBundleVersion {bundle_ver!r} does not match invertible CalVer code {expected_vc!r} for {short_ver!r}"
                        )
                except ValueError as exc:
                    errors.append(f"Invalid CalVer in Info.xtool.plist: {exc}")

    # 4. Validate Swift sources, @main ChaosVRApp, safety/reconnect parity, and Caliber v2.1 + Voxel Emerald
    req_files = (
        ios_dir / "Sources" / "ChaosVRApp" / "ChaosVRApp.swift",
        ios_dir / "ChaosVR" / "Safety" / "IosSafetyParity.swift",
        ios_dir / "ChaosVR" / "Companion" / "CompanionPairingStore.swift",
        ios_dir / "ChaosVR" / "Companion" / "CompanionReconnectController.swift",
        ios_dir / "ChaosVR" / "UI" / "Caliber" / "CaliberVrKit.swift",
        ios_dir / "Tests" / "ChaosVRCoreTests" / "ChaosVRCoreTests.swift",
    )
    for req_file in req_files:
        if not req_file.is_file():
            errors.append(f"Missing required Swift file: {req_file.relative_to(repo_root)}")

    app_swift = ios_dir / "Sources" / "ChaosVRApp" / "ChaosVRApp.swift"
    if app_swift.is_file():
        app_txt = app_swift.read_text(encoding="utf-8")
        if "@main" not in app_txt or "struct ChaosVRApp: App" not in app_txt:
            errors.append("ChaosVRApp.swift must declare `@main ... struct ChaosVRApp: App`")
        for req_ref in (
            "RestSanctuaryOverlayView",
            "ChaosVrSafetyInvariants",
            "CompanionReconnectController",
            "CompanionPairingConfig",
            '"Chaos VR"',
        ):
            if req_ref not in app_txt:
                errors.append(f"ChaosVRApp.swift missing required integration: {req_ref}")

    for swift_file in sorted(ios_dir.rglob("*.swift")):
        rel = swift_file.relative_to(repo_root).as_posix()
        if swift_file.is_symlink():
            errors.append(f"Refusing symlink Swift source: {rel}")
            continue
        txt = swift_file.read_text(encoding="utf-8")
        found_hexes = {m.group(0).upper() for m in _HEX_RE.finditer(txt)}
        bad_hexes = sorted(found_hexes & _FORBIDDEN_LEGACY_HEXES)
        if bad_hexes:
            errors.append(f"Caliber v2.1 violation: forbidden hex(es) {', '.join(bad_hexes)} in {rel}")
        if "#C4162A" in found_hexes and "#0F172A" in found_hexes and not ({"#64748B", "#FFFFFF"} & found_hexes):
            errors.append(
                f"Caliber v2.1 violation: {rel} uses #C4162A on #0F172A without SC 1.4.11 framing (#64748B/#FFFFFF)"
            )
        if "\u2014" in txt:
            errors.append(f"Caliber v2.1 violation: em-dash (U+2014) found in {rel}")
        low = txt.lower()
        for bad_tok in _FORBIDDEN_PROD_STRINGS:
            if bad_tok in low:
                errors.append(f"Caliber v2.1 violation: forbidden prod string {bad_tok!r} in {rel}")

    return errors


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(description="Chaos VR ios-player/ xtool structural, COPPA & Caliber v2.1 gate")
    ap.add_argument("--root", type=Path, default=ROOT)
    args = ap.parse_args(argv)
    errs = audit_ios_xtool_package(args.root.resolve())
    if errs:
        for err in errs:
            print(f"[IOS-XTOOL-FAIL] {err}", file=sys.stderr)
        return 1
    print(
        "PASS: ios-player/ xtool SwiftPM structure, Info.xtool.plist "
        "(DTPlatformName=iphoneos, zero macros, CalVer, COPPA zero-hw-perms), and Caliber v2.1 + Voxel Emerald verified."
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
