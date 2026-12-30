#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""COPPA & zero-egress privacy gate for Chaos VR.

Verifies:
1. All AndroidManifest.xml files request 0 camera/mic/location/contacts/phone/AD_ID permissions
   and set usesCleartextTraffic="false" and allowBackup="false" on the app manifest.
2. network_security_config.xml denies cleartext traffic and contains no public CA trust anchors.
3. Gradle files contain zero ad, analytics, crash-reporting, or tracking SDK dependencies.
"""
from __future__ import annotations

import argparse
import plistlib
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
ANDROID_NS = "{http://schemas.android.com/apk/res/android}"
SKIP_DIRS = frozenset({
    ".git", ".gradle", "build", "build-host", "dist", ".cxx", "__pycache__",
    "target", "allure-report", "allure-results", "execution-summary", "performanceReport",
})

BANNED_PERMISSIONS = frozenset({
    "android.permission.CAMERA",
    "android.permission.RECORD_AUDIO",
    "android.permission.ACCESS_FINE_LOCATION",
    "android.permission.ACCESS_COARSE_LOCATION",
    "android.permission.ACCESS_BACKGROUND_LOCATION",
    "android.permission.READ_CONTACTS",
    "android.permission.READ_PHONE_STATE",
    "android.permission.READ_CALL_LOG",
    "com.google.android.gms.permission.AD_ID",
    "android.permission.ACCESS_ADSERVICES_AD_ID",
})

BANNED_IOS_PLIST_KEYS = frozenset({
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

BANNED_DEP_RE = re.compile(
    r"\b(?:firebase|crashlytics|admob|play-services-ads|appsflyer|adjust-android|"
    r"mixpanel|amplitude|sentry|segment-analytics|io\.branch)\b",
    re.IGNORECASE,
)


def audit_repo(root: Path) -> list[str]:
    findings: list[str] = []

    manifests = sorted(
        p for p in root.rglob("AndroidManifest.xml")
        if not any(part in SKIP_DIRS for part in p.relative_to(root).parts)
    )
    if not manifests:
        findings.append("no AndroidManifest.xml files found")

    for manifest in manifests:
        rel = manifest.relative_to(root).as_posix()
        try:
            tree = ET.fromstring(manifest.read_text(encoding="utf-8"))
        except ET.ParseError as exc:
            findings.append(f"{rel}: invalid XML ({exc})")
            continue
        for perm in tree.findall("uses-permission"):
            name = perm.attrib.get(f"{ANDROID_NS}name", "")
            if name in BANNED_PERMISSIONS:
                findings.append(f"{rel}: banned COPPA permission requested: {name}")
        for perm in tree.findall("uses-permission-sdk-23"):
            name = perm.attrib.get(f"{ANDROID_NS}name", "")
            if name in BANNED_PERMISSIONS:
                findings.append(f"{rel}: banned COPPA sdk-23 permission requested: {name}")
        app = tree.find("application")
        if app is not None:
            if app.attrib.get(f"{ANDROID_NS}usesCleartextTraffic") != "false":
                findings.append(f'{rel}: <application> must set android:usesCleartextTraffic="false"')
            if app.attrib.get(f"{ANDROID_NS}allowBackup") != "false":
                findings.append(f'{rel}: <application> must set android:allowBackup="false"')
            if rel.startswith("app/") and not app.attrib.get(f"{ANDROID_NS}networkSecurityConfig"):
                findings.append(f"{rel}: <application> must reference android:networkSecurityConfig")

    nsc = root / "app/src/main/res/xml/network_security_config.xml"
    if not nsc.is_file():
        findings.append("missing app/src/main/res/xml/network_security_config.xml")
    else:
        try:
            tree = ET.fromstring(nsc.read_text(encoding="utf-8"))
        except ET.ParseError as exc:
            findings.append(f"network_security_config.xml: invalid XML ({exc})")
        else:
            base = tree.find("base-config")
            if base is None or base.attrib.get("cleartextTrafficPermitted") != "false":
                findings.append('network_security_config.xml: base-config must set cleartextTrafficPermitted="false"')
            for cert in tree.iter("certificates"):
                src = cert.attrib.get("src", "")
                if src in ("system", "user"):
                    findings.append(f"network_security_config.xml: unexpected CA trust anchor src={src!r}")

    for path in sorted(root.rglob("*")):
        if not path.is_file():
            continue
        if any(part in SKIP_DIRS for part in path.relative_to(root).parts):
            continue
        if path.name.endswith(".gradle.kts") or path.name == "libs.versions.toml":
            rel = path.relative_to(root).as_posix()
            text = path.read_text(encoding="utf-8")
            m = BANNED_DEP_RE.search(text)
            if m:
                findings.append(f"{rel}: banned telemetry/ad dependency token {m.group(0)!r}")

    # 4. iOS Info.plist / Info.xtool.plist COPPA zero-hardware-permission & ATS enforcement (ADR-019)
    ios_plists = sorted(
        p for p in root.rglob("*.plist")
        if not any(part in SKIP_DIRS for part in p.relative_to(root).parts)
    )
    ios_dir = root / "ios-player"
    if ios_dir.is_dir():
        xtool_plist = ios_dir / "Support" / "Info.xtool.plist"
        if not xtool_plist.is_file():
            findings.append("missing ios-player/Support/Info.xtool.plist")
    for plist_path in ios_plists:
        rel = plist_path.relative_to(root).as_posix()
        if plist_path.is_symlink():
            findings.append(f"{rel}: symlink plist rejected")
            continue
        try:
            data = plistlib.loads(plist_path.read_bytes())
        except Exception as exc:
            findings.append(f"{rel}: invalid plist ({exc})")
            continue
        if not isinstance(data, dict):
            findings.append(f"{rel}: plist root must be a dict")
            continue
        for banned_key in sorted(BANNED_IOS_PLIST_KEYS & set(data.keys())):
            findings.append(f"{rel}: banned iOS COPPA permission/tracking key declared: {banned_key}")
        ats = data.get("NSAppTransportSecurity")
        if plist_path.name.startswith("Info") and (not isinstance(ats, dict) or ats.get("NSAllowsArbitraryLoads") is not False):
            findings.append(f"{rel}: NSAppTransportSecurity.NSAllowsArbitraryLoads must be explicitly false")
        elif isinstance(ats, dict) and ats.get("NSAllowsArbitraryLoads") is True:
            findings.append(f"{rel}: NSAppTransportSecurity.NSAllowsArbitraryLoads must be false")
        if isinstance(ats, dict):
            for bypass_key in ("NSAllowsArbitraryLoadsInWebContent", "NSAllowsArbitraryLoadsForMedia"):
                if ats.get(bypass_key) is True:
                    findings.append(f"{rel}: NSAppTransportSecurity.{bypass_key} must not be true")
            exc_domains = ats.get("NSExceptionDomains")
            if isinstance(exc_domains, dict):
                for domain, cfg in exc_domains.items():
                    if isinstance(cfg, dict) and (
                        cfg.get("NSExceptionAllowsInsecureHTTPLoads") is True
                        or cfg.get("NSTemporaryExceptionAllowsInsecureHTTPLoads") is True
                    ):
                        findings.append(
                            f"{rel}: NSAppTransportSecurity.NSExceptionDomains[{domain!r}] allows insecure HTTP loads"
                        )

    return findings


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--root", type=Path, default=ROOT)
    args = parser.parse_args(argv)
    findings = audit_repo(args.root.resolve())
    if findings:
        for item in findings:
            print(f"[COPPA-FAIL] {item}", file=sys.stderr)
        return 1
    print("PASS: COPPA & zero-egress privacy gate passed (0 camera/mic/ad/cleartext).")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
