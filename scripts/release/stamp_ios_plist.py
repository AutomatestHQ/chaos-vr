#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Stamp commit-derived CalVer (1.<YYYYMMDD>.<INDEX>) into ios-player/Support/Info.xtool.plist."""
from __future__ import annotations

import argparse
import json
import os
import plistlib
import re
import secrets
import stat
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tools" / "rog-baker"))

from chaos_vr_baker import version_resolver  # noqa: E402

_XCODE_MACRO_RE = re.compile(r"\$\([^)]+\)")
_O_NOFOLLOW = getattr(os, "O_NOFOLLOW", 0)
MAX_PLIST_BYTES = 256 * 1024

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
            key_str = str(k)
            out.append((f"{prefix}.<key>" if prefix else "<key>", key_str))
            out.extend(_walk_plist_strings(v, f"{prefix}.{key_str}" if prefix else key_str))
    elif isinstance(obj, list):
        for i, item in enumerate(obj):
            out.extend(_walk_plist_strings(item, f"{prefix}[{i}]"))
    return out


def _atomic_write_nofollow(target: Path, payload: bytes) -> None:
    if target.is_symlink() or target.parent.is_symlink():
        raise ValueError(f"Refusing symlink target path: {target}")
    target.parent.mkdir(parents=True, exist_ok=True)
    tmp_path = target.parent / f".{target.name}.{secrets.token_hex(8)}.tmp"
    fd = os.open(str(tmp_path), os.O_WRONLY | os.O_CREAT | os.O_EXCL | _O_NOFOLLOW, 0o644)
    try:
        with os.fdopen(fd, "wb") as fh:
            fh.write(payload)
            fh.flush()
            os.fsync(fh.fileno())
        if target.is_symlink():
            raise ValueError(f"Refusing to overwrite symlink destination: {target}")
        os.replace(tmp_path, target)
    except BaseException:
        tmp_path.unlink(missing_ok=True)
        raise


def stamp_ios_plist(
    plist_path: Path,
    *,
    repo_root: Path = ROOT,
    version_override: str | None = None,
) -> dict[str, object]:
    """Resolve CalVer, validate invariants, and atomically stamp Info.xtool.plist."""
    if plist_path.is_symlink() or plist_path.parent.is_symlink():
        raise ValueError(f"Refusing symlink plist path: {plist_path}")
    if not plist_path.is_file():
        raise FileNotFoundError(f"Missing plist file: {plist_path}")

    if version_override is not None:
        clean_ver = version_override.strip().removeprefix("v")
        major, _, _ = version_resolver.parse_commit_version(clean_ver)
        if major != version_resolver.MAJOR:
            raise ValueError(f"Expected Chaos VR major {version_resolver.MAJOR}, got {major}")
        cf_ver = str(version_resolver.version_to_android_code(clean_ver))
        meta: dict[str, object] = {
            "schema_version": 1,
            "version": clean_ver,
            "release_tag": f"v{clean_ver}",
            "android_version_code": int(cf_ver),
            "cf_bundle_version": cf_ver,
            "derived_from": "override",
        }
    else:
        derived = version_resolver.derive_from_git(repo_root, major=version_resolver.MAJOR)
        clean_ver = str(derived["version"])
        cf_ver = str(derived["android_version_code"])
        meta = dict(derived)
        meta["cf_bundle_version"] = cf_ver

    fd = os.open(str(plist_path), os.O_RDONLY | _O_NOFOLLOW)
    try:
        st = os.fstat(fd)
        if not stat.S_ISREG(st.st_mode):
            raise ValueError(f"Refusing non-regular plist path: {plist_path}")
        if st.st_size > MAX_PLIST_BYTES:
            raise ValueError(f"Plist exceeds {MAX_PLIST_BYTES} byte limit: {plist_path}")
        with os.fdopen(fd, "rb") as fh:
            fd = -1
            raw = fh.read(MAX_PLIST_BYTES + 1)
    finally:
        if fd >= 0:
            os.close(fd)
    if len(raw) > MAX_PLIST_BYTES:
        raise ValueError(f"Plist exceeds {MAX_PLIST_BYTES} byte limit: {plist_path}")
    plist_data = plistlib.loads(raw)
    if not isinstance(plist_data, dict):
        raise ValueError("Plist root must be a dictionary")

    if "CFBundleExecutable" in plist_data:
        raise ValueError("Info.xtool.plist must omit CFBundleExecutable (auto-populated by xtool)")
    if plist_data.get("DTPlatformName") != "iphoneos":
        raise ValueError(f"Info.xtool.plist must set DTPlatformName=iphoneos, got {plist_data.get('DTPlatformName')!r}")
    for banned in sorted(BANNED_IOS_COPPA_KEYS & set(plist_data.keys())):
        raise ValueError(f"COPPA violation: banned key {banned!r} in Info.xtool.plist")
    ats = plist_data.get("NSAppTransportSecurity")
    if not isinstance(ats, dict) or ats.get("NSAllowsArbitraryLoads") is not False:
        raise ValueError("Info.xtool.plist must set NSAppTransportSecurity.NSAllowsArbitraryLoads=false")
    for bypass_key in ("NSAllowsArbitraryLoadsInWebContent", "NSAllowsArbitraryLoadsForMedia"):
        if ats.get(bypass_key) is True:
            raise ValueError(f"Info.xtool.plist must not enable NSAppTransportSecurity.{bypass_key}")
    exc_domains = ats.get("NSExceptionDomains")
    if isinstance(exc_domains, dict):
        for domain, cfg in exc_domains.items():
            if isinstance(cfg, dict) and (
                cfg.get("NSExceptionAllowsInsecureHTTPLoads") is True
                or cfg.get("NSTemporaryExceptionAllowsInsecureHTTPLoads") is True
            ):
                raise ValueError(f"Info.xtool.plist ATS exception allows insecure HTTP for {domain!r}")

    plist_data["CFBundleShortVersionString"] = clean_ver
    plist_data["CFBundleVersion"] = cf_ver

    for key_path, val in _walk_plist_strings(plist_data):
        if _XCODE_MACRO_RE.search(val):
            raise ValueError(f"Unexpanded Xcode macro in {key_path}: {val!r}")

    serialized = plistlib.dumps(plist_data, fmt=plistlib.FMT_XML, sort_keys=True)
    _atomic_write_nofollow(plist_path, serialized)
    return meta


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(description="Stamp Chaos VR CalVer into ios-player/Support/Info.xtool.plist")
    ap.add_argument("--repo-root", type=Path, default=ROOT)
    ap.add_argument("--plist", type=Path, default=None)
    ap.add_argument("--version", default=None, help="Explicit CalVer override 1.<YYYYMMDD>.<INDEX>")
    ap.add_argument("--write-release-meta", type=Path, default=None, help="Optional path to write RELEASE_META.json")
    args = ap.parse_args(argv)

    repo_root = args.repo_root.resolve()
    plist_path = (
        Path(os.path.abspath(str(args.plist)))
        if args.plist is not None
        else (repo_root / "ios-player" / "Support" / "Info.xtool.plist")
    )
    meta = stamp_ios_plist(plist_path, repo_root=repo_root, version_override=args.version)

    if args.write_release_meta is not None:
        meta_path = Path(os.path.abspath(str(args.write_release_meta)))
        meta_payload = (json.dumps(meta, indent=2, sort_keys=True) + "\n").encode("utf-8")
        _atomic_write_nofollow(meta_path, meta_payload)

    print(json.dumps(meta, indent=2, sort_keys=True))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
