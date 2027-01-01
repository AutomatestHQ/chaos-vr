#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Unified CalVer Android APK + iOS xtool IPA verification, CycloneDX 1.5 SBOM & secret-leak gate (#119).

Pure Python 3 standard library (+0 third-party dependencies).
Verifies:
1. Android APK: ZIP structure (lib/arm64-v8a/libchaosvr.so, assets/cas/cas_manifest.json,
   zero owner-companion.uri in public builds), LGPL/zero-ML-weight audit, aapt2 badging
   (package org.automatest.chaosvr, CalVer versionName, invertible versionCode,
   application-label 'Chaos VR'), and apksigner verify.
2. iOS IPA: Mach-O binary magic, DTPlatformName=iphoneos, CFBundleIdentifier=org.automatest.chaosvr,
   CFBundleDisplayName='Chaos VR', CalVer CFBundleShortVersionString + invertible CFBundleVersion,
   CADisableMinimumFrameDurationOnPhone=true, strict ATS, zero COPPA banned keys, zero Xcode macros.
3. Deterministic CycloneDX 1.5 JSON SBOM covering release artifacts and declared repo dependencies.
4. SHA256SUMS.txt constant-time verification and zero secret / Xcode.xip leak scanning.
"""
from __future__ import annotations

import argparse
import hashlib
import hmac
import json
import os
import plistlib
import re
import secrets
import stat
import struct
import subprocess
import sys
import xml.etree.ElementTree as ET
import zipfile
from pathlib import Path
from typing import Any, Iterable

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tools" / "rog-baker"))
sys.path.insert(0, str(ROOT / "scripts" / "ci"))
sys.path.insert(0, str(ROOT / "scripts" / "release"))

import build_v1_release  # noqa: E402
import check_lgpl_ffmpeg_audit  # noqa: E402
from chaos_vr_baker import version_resolver  # noqa: E402

EXPECTED_APP_LABEL = "Chaos VR"
EXPECTED_PACKAGE_ID = "org.automatest.chaosvr"
EXPECTED_IOS_EXECUTABLE = "ChaosVRApp"
_O_NOFOLLOW = getattr(os, "O_NOFOLLOW", 0)
_MAX_MANIFEST_BYTES = 1024 * 1024
_MAX_SCAN_BYTES = 2 * 1024 * 1024
_SHA256_LINE_RE = re.compile(r"^([0-9a-fA-F]{64})\s+\*?([^\r\n]+)$")
_APP_LABEL_RE = re.compile(r"^application-label(?::'([^']*)'|-[^:]+:'([^']*)')$", re.MULTILINE)
_XCODE_MACRO_RE = re.compile(r"\$\([^)]+\)")
_TOML_VERSION_RE = re.compile(r'^\s*([A-Za-z0-9_.-]+)\s*=\s*"([^"]+)"\s*$')
_TOML_LIB_RE = re.compile(
    r'^\s*([A-Za-z0-9_.-]+)\s*=\s*\{\s*group\s*=\s*"([^"]+)"\s*,\s*name\s*=\s*"([^"]+)"\s*,\s*version\.ref\s*=\s*"([^"]+)"\s*\}',
)
_PIP_DEP_RE = re.compile(r'"([A-Za-z0-9_.-]+)\s*([><=~!][^"]*)?"')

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

_SECRET_LEAK_PATTERNS: tuple[tuple[str, re.Pattern[str]], ...] = (
    ("PEM private key", re.compile(r"-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----")),
    ("Owner pairing URI", re.compile(r"chaosvr://pair\?")),
    ("Signing password assignment", re.compile(r"(?i)\bSIGNING_PASS(?:WORD)?\s*[:=]\s*\S+")),
    ("Keystore password flag", re.compile(r"(?i)--ks-pass\s+pass:\S+")),
    ("Xcode.xip archive reference", re.compile(r"(?i)\bXcode\.xip\b")),
    ("GitHub personal access token", re.compile(r"\b(?:ghp|gho|ghu|ghs|github_pat)_[A-Za-z0-9_]{20,}\b")),
)


def _open_regular_nofollow(path: Path) -> Any:
    """Open regular file with O_NOFOLLOW (TOCTOU-safe against symlink races)."""
    fd = os.open(str(path), os.O_RDONLY | _O_NOFOLLOW)
    try:
        st = os.fstat(fd)
        if not stat.S_ISREG(st.st_mode):
            raise ValueError(f"Refusing non-regular file: {path}")
        fh = os.fdopen(fd, "rb")
        fd = -1
        return fh
    finally:
        if fd >= 0:
            os.close(fd)


def sha256_file(path: Path) -> str:
    with _open_regular_nofollow(path) as fh:
        h = hashlib.sha256()
        for chunk in iter(lambda: fh.read(65536), b""):
            h.update(chunk)
        return h.hexdigest().lower()


def _atomic_write_nofollow(target: Path, payload: bytes) -> None:
    if target.is_symlink() or target.parent.is_symlink():
        raise ValueError(f"Refusing symlink target path: {target}")
    target.parent.mkdir(parents=True, exist_ok=True)
    tmp_path = target.parent / f".{target.name}.{secrets.token_hex(8)}.tmp"
    fd = os.open(str(tmp_path), os.O_WRONLY | os.O_CREAT | os.O_EXCL | _O_NOFOLLOW, 0o600)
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


def parse_aapt2_application_label(badging_output: str) -> str | None:
    for line in badging_output.splitlines():
        if line.startswith("application-label:'") and line.endswith("'"):
            return line[len("application-label:'") : -1]
    m = _APP_LABEL_RE.search(badging_output)
    if m:
        return m.group(1) if m.group(1) is not None else m.group(2)
    return None


def verify_android_apk(
    apk_path: Path,
    expected_version_name: str,
    expected_version_code: int,
    *,
    expected_app_label: str = EXPECTED_APP_LABEL,
    expected_package_name: str = EXPECTED_PACKAGE_ID,
    require_signature: bool = True,
    allow_owner_companion: bool = False,
    baseline_version_code: int = build_v1_release.DEFAULT_MIN_VERSION_CODE,
    aapt2_bin: Path | None = None,
    apksigner_bin: Path | None = None,
) -> dict[str, Any]:
    """Verify signed CalVer Android APK structure, ABI, label, LGPL cleanliness & signature."""
    if apk_path.is_symlink() or not apk_path.is_file():
        raise ValueError(f"Invalid or symlink APK path: {apk_path}")

    build_v1_release.verify_apk_contents(apk_path, require_owner_companion=allow_owner_companion)
    lgpl_findings = check_lgpl_ffmpeg_audit.audit_apk(apk_path)
    if lgpl_findings:
        raise RuntimeError("LGPL/ML-weight APK audit failed: " + "; ".join(lgpl_findings))

    with _open_regular_nofollow(apk_path) as apk_fh, zipfile.ZipFile(apk_fh, "r") as zf:
        names = set(zf.namelist())
        if any("xcode.xip" in n.lower() for n in names):
            raise RuntimeError("APK contains forbidden Xcode.xip entry")
        abis = sorted({
            parts[1]
            for n in names
            for parts in (n.split("/"),)
            if len(parts) >= 3 and parts[0] == "lib" and parts[2].endswith(".so")
        })
    if "arm64-v8a" not in abis:
        raise RuntimeError(f"APK missing required arm64-v8a native ABI (found: {abis})")

    tool_aapt2 = aapt2_bin if aapt2_bin is not None else build_v1_release._find_build_tool("aapt2")
    if isinstance(baseline_version_code, bool) or baseline_version_code < 0:
        raise ValueError(f"invalid baseline_version_code: {baseline_version_code!r}")
    if not build_v1_release._BARE_CALVER_RE.fullmatch(expected_version_name):
        raise ValueError(
            f"expected_version_name must be bare CalVer <MAJOR>.<YYYYMMDD>.<INDEX>: {expected_version_name!r}"
        )
    version_resolver.parse_commit_version(expected_version_name)
    derived_code = version_resolver.version_to_android_code(expected_version_name)
    if isinstance(expected_version_code, bool) or expected_version_code != derived_code:
        raise RuntimeError(
            f"expected versionCode {expected_version_code} does not match CalVer {expected_version_name} -> {derived_code}"
        )
    if expected_version_code <= baseline_version_code:
        raise RuntimeError(
            f"APK versionCode downgrade/stagnation blocked: expected={expected_version_code} <= baseline={baseline_version_code}"
        )

    badge_proc = subprocess.run(
        [str(tool_aapt2), "dump", "badging", str(apk_path)],
        capture_output=True,
        text=True,
        check=False,
        timeout=30,
    )
    if badge_proc.returncode != 0:
        err_tail = (badge_proc.stderr or badge_proc.stdout or "").strip().replace("\n", " ")[:240]
        raise RuntimeError(f"aapt2 dump badging failed (rc={badge_proc.returncode}): {err_tail}")
    actual_pkg, ver_name, ver_code = build_v1_release._parse_aapt2_badging_full(badge_proc.stdout)
    if actual_pkg != expected_package_name:
        raise RuntimeError(f"APK package name mismatch: aapt2={actual_pkg!r} != expected={expected_package_name!r}")
    if ver_name != expected_version_name:
        raise RuntimeError(f"APK versionName mismatch: aapt2={ver_name!r} != expected={expected_version_name!r}")
    if ver_code != expected_version_code or ver_code <= baseline_version_code:
        raise RuntimeError(f"APK versionCode mismatch: aapt2={ver_code} != expected={expected_version_code}")
    app_label = parse_aapt2_application_label(badge_proc.stdout)
    if app_label != expected_app_label:
        raise RuntimeError(f"APK application-label mismatch: got {app_label!r}, expected {expected_app_label!r}")

    cert_sha256: str | None = None
    if require_signature:
        tool_signer = apksigner_bin if apksigner_bin is not None else build_v1_release._find_build_tool("apksigner")
        sign_proc = subprocess.run(
            [str(tool_signer), "verify", "--min-sdk-version", "24", "--verbose", "--print-certs", str(apk_path)],
            capture_output=True,
            text=True,
            check=False,
            timeout=60,
        )
        if sign_proc.returncode != 0:
            err = (sign_proc.stderr or sign_proc.stdout or "").strip().replace("\n", " ")[:240]
            raise RuntimeError(f"apksigner verify failed (rc={sign_proc.returncode}): {err}")
        cert_sha256 = build_v1_release._parse_apksigner_sha256(sign_proc.stdout)

    return {
        "ok": True,
        "artifact": apk_path.name,
        "sha256": sha256_file(apk_path),
        "bytes": apk_path.stat().st_size,
        "package_name": expected_package_name,
        "application_label": app_label,
        "version_name": ver_name,
        "version_code": ver_code,
        "abis": abis,
        "signature_verified": require_signature,
        "cert_sha256": cert_sha256,
    }


_CPU_TYPE_ARM64 = 0x0100000C


def _verify_arm64_macho_header(raw_header: bytes, member_name: str) -> None:
    """Validate 64-bit ARM64 Mach-O or Fat Mach-O containing an ARM64 slice (rejects x86_64 & Java .class)."""
    if len(raw_header) < 8:
        raise RuntimeError(f"Mach-O executable {member_name} too short ({len(raw_header)} bytes)")
    magic = raw_header[:4]
    if magic == b"\xcf\xfa\xed\xfe":  # MH_MAGIC_64 (little-endian)
        (cputype,) = struct.unpack("<I", raw_header[4:8])
        if cputype != _CPU_TYPE_ARM64:
            raise RuntimeError(f"Mach-O executable {member_name} is not ARM64 (cputype=0x{cputype:08x})")
        return
    if magic == b"\xca\xfe\xba\xbe":  # FAT_MAGIC (big-endian; Java .class has major>=45 in bytes 6..8)
        (nfat_arch,) = struct.unpack(">I", raw_header[4:8])
        if not (1 <= nfat_arch <= 16) or len(raw_header) < 8 + nfat_arch * 20:
            raise RuntimeError(f"Invalid fat Mach-O / non-Mach-O magic in {member_name} (nfat_arch={nfat_arch})")
        cputypes = [
            struct.unpack(">I", raw_header[8 + i * 20 : 12 + i * 20])[0]
            for i in range(nfat_arch)
        ]
        if _CPU_TYPE_ARM64 not in cputypes:
            raise RuntimeError(f"Fat Mach-O {member_name} missing ARM64 slice (cputypes={cputypes})")
        return
    raise RuntimeError(f"Unexpected Mach-O magic in {member_name}: {magic!r}")


def verify_ios_ipa(
    ipa_path: Path,
    expected_version_name: str,
    expected_cf_bundle_version: str,
    *,
    expected_app_label: str = EXPECTED_APP_LABEL,
    expected_bundle_id: str = EXPECTED_PACKAGE_ID,
) -> dict[str, Any]:
    """Verify xtool-built arm64-apple-ios .ipa bundle, DTPlatformName=iphoneos, CalVer & COPPA."""
    if ipa_path.is_symlink() or not ipa_path.is_file():
        raise ValueError(f"Invalid or symlink IPA path: {ipa_path}")

    major, _, _ = version_resolver.parse_commit_version(expected_version_name)
    if major != version_resolver.MAJOR:
        raise ValueError(f"Expected Chaos VR major {version_resolver.MAJOR}, got {major}")
    derived_code = str(version_resolver.version_to_android_code(expected_version_name))
    if str(expected_cf_bundle_version) != derived_code:
        raise ValueError(
            f"expected_cf_bundle_version {expected_cf_bundle_version!r} != derived {derived_code!r}"
        )

    with _open_regular_nofollow(ipa_path) as ipa_fh, zipfile.ZipFile(ipa_fh, "r") as zf:
        names = set(zf.namelist())
        if any("xcode.xip" in n.lower() for n in names):
            raise RuntimeError("IPA contains forbidden Xcode.xip entry")
        if any(Path(n).name.lower() == "owner-companion.uri" for n in names):
            raise RuntimeError("IPA contains forbidden owner-companion.uri secret asset")
        plist_member = "Payload/ChaosVRApp.app/Info.plist"
        bin_member = f"Payload/ChaosVRApp.app/{EXPECTED_IOS_EXECUTABLE}"
        if plist_member not in names:
            raise RuntimeError(f"Missing {plist_member} in IPA")
        if bin_member not in names:
            raise RuntimeError(f"Missing Mach-O executable {bin_member} in IPA")
        with zf.open(bin_member, "r") as bf:
            header = bf.read(512)
        _verify_arm64_macho_header(header, bin_member)
        with zf.open(plist_member, "r") as pf:
            plist_raw = pf.read(_MAX_MANIFEST_BYTES + 1)
        if len(plist_raw) > _MAX_MANIFEST_BYTES:
            raise RuntimeError(f"IPA Info.plist exceeds {_MAX_MANIFEST_BYTES} byte limit")
        info = plistlib.loads(plist_raw)

    if not isinstance(info, dict):
        raise RuntimeError("IPA Info.plist root must be a dictionary")
    if info.get("DTPlatformName") != "iphoneos":
        raise RuntimeError(f"Expected DTPlatformName='iphoneos', got {info.get('DTPlatformName')!r}")
    if info.get("CFBundleIdentifier") != expected_bundle_id:
        raise RuntimeError(f"CFBundleIdentifier mismatch: {info.get('CFBundleIdentifier')!r}")
    if info.get("CFBundleDisplayName") != expected_app_label:
        raise RuntimeError(f"CFBundleDisplayName mismatch: {info.get('CFBundleDisplayName')!r}")
    if info.get("CFBundleName") != expected_app_label:
        raise RuntimeError(f"CFBundleName mismatch: {info.get('CFBundleName')!r}")
    if info.get("CFBundleExecutable") != EXPECTED_IOS_EXECUTABLE:
        raise RuntimeError(f"CFBundleExecutable mismatch: {info.get('CFBundleExecutable')!r}")
    if info.get("CFBundleShortVersionString") != expected_version_name:
        raise RuntimeError(
            f"CFBundleShortVersionString mismatch: {info.get('CFBundleShortVersionString')!r} != {expected_version_name!r}"
        )
    if str(info.get("CFBundleVersion")) != str(expected_cf_bundle_version):
        raise RuntimeError(
            f"CFBundleVersion mismatch: {info.get('CFBundleVersion')!r} != {expected_cf_bundle_version!r}"
        )
    if info.get("CADisableMinimumFrameDurationOnPhone") is not True:
        raise RuntimeError("CADisableMinimumFrameDurationOnPhone must be True")

    ats = info.get("NSAppTransportSecurity")
    if not isinstance(ats, dict) or ats.get("NSAllowsArbitraryLoads") is not False:
        raise RuntimeError("NSAppTransportSecurity.NSAllowsArbitraryLoads must be False")
    for bypass_key in ("NSAllowsArbitraryLoadsInWebContent", "NSAllowsArbitraryLoadsForMedia"):
        if ats.get(bypass_key) is True:
            raise RuntimeError(f"NSAppTransportSecurity.{bypass_key} must not be True")
    exc_domains = ats.get("NSExceptionDomains")
    if isinstance(exc_domains, dict):
        for dom, cfg in exc_domains.items():
            if isinstance(cfg, dict) and (
                cfg.get("NSExceptionAllowsInsecureHTTPLoads") is True
                or cfg.get("NSTemporaryExceptionAllowsInsecureHTTPLoads") is True
            ):
                raise RuntimeError(f"NSExceptionDomains[{dom!r}] allows insecure HTTP")

    found_banned = sorted(BANNED_IOS_COPPA_KEYS & set(info.keys()))
    if found_banned:
        raise RuntimeError(f"COPPA forbidden plist keys present: {found_banned}")

    for key_path, val in _walk_plist_strings(info):
        if _XCODE_MACRO_RE.search(val):
            raise RuntimeError(f"Unexpanded Xcode macro in {key_path}: {val!r}")

    return {
        "ok": True,
        "artifact": ipa_path.name,
        "sha256": sha256_file(ipa_path),
        "bytes": ipa_path.stat().st_size,
        "bundle_id": expected_bundle_id,
        "display_name": info.get("CFBundleDisplayName"),
        "platform": info.get("DTPlatformName"),
        "version_name": expected_version_name,
        "cf_bundle_version": str(expected_cf_bundle_version),
    }


def _collect_repo_dependencies(repo_root: Path) -> list[dict[str, Any]]:
    deps: list[dict[str, Any]] = []
    seen: set[tuple[str, str, str]] = set()

    def _add(name: str, version: str, ecosystem: str, group: str = "") -> None:
        key = (ecosystem, group, name)
        if key in seen:
            return
        seen.add(key)
        purl = (
            f"pkg:{ecosystem}/{group}/{name}@{version}"
            if group
            else f"pkg:{ecosystem}/{name}@{version}"
        )
        comp: dict[str, Any] = {
            "type": "library",
            "name": name,
            "version": version,
            "purl": purl,
        }
        if group:
            comp["group"] = group
        deps.append(comp)

    toml_path = repo_root / "gradle" / "libs.versions.toml"
    if toml_path.is_file() and not toml_path.is_symlink():
        versions: dict[str, str] = {}
        section = ""
        for raw_line in toml_path.read_text(encoding="utf-8").splitlines():
            line = raw_line.split("#", 1)[0].strip()
            if not line:
                continue
            if line.startswith("[") and line.endswith("]"):
                section = line[1:-1].strip()
                continue
            if section == "versions":
                m = _TOML_VERSION_RE.match(line)
                if m:
                    versions[m.group(1)] = m.group(2)
            elif section == "libraries":
                m = _TOML_LIB_RE.match(line)
                if m:
                    grp, name, vref = m.group(2), m.group(3), m.group(4)
                    _add(name, versions.get(vref, vref), "maven", grp)

    pom_path = repo_root / "e2e-shaft" / "pom.xml"
    if pom_path.is_file() and not pom_path.is_symlink():
        try:
            tree = ET.fromstring(pom_path.read_text(encoding="utf-8"))
            ns = ""
            if tree.tag.startswith("{"):
                ns = tree.tag.split("}", 1)[0] + "}"
            props: dict[str, str] = {}
            props_el = tree.find(f"{ns}properties")
            if props_el is not None:
                for ch in props_el:
                    tag_name = ch.tag[len(ns) :] if ch.tag.startswith(ns) else ch.tag
                    if ch.text:
                        props[tag_name] = ch.text.strip()
            for dep_el in tree.findall(f".//{ns}dependency"):
                gid = (dep_el.findtext(f"{ns}groupId") or "").strip()
                aid = (dep_el.findtext(f"{ns}artifactId") or "").strip()
                ver = (dep_el.findtext(f"{ns}version") or "managed").strip()
                if ver.startswith("${") and ver.endswith("}"):
                    ver = props.get(ver[2:-1], ver)
                if gid and aid:
                    _add(aid, ver, "maven", gid)
        except ET.ParseError as exc:
            raise RuntimeError(f"Malformed Maven POM while generating SBOM ({pom_path}): {exc}") from exc

    pyproj = repo_root / "tools" / "rog-baker" / "pyproject.toml"
    if pyproj.is_file() and not pyproj.is_symlink():
        txt = pyproj.read_text(encoding="utf-8")
        in_deps = False
        for line in txt.splitlines():
            s = line.strip()
            if s.startswith("dependencies") and "[" in s:
                in_deps = True
                if "]" in s:
                    for m in _PIP_DEP_RE.finditer(s.split("[", 1)[1].split("]", 1)[0]):
                        _add(m.group(1), (m.group(2) or "unpinned").strip(), "pypi")
                    in_deps = False
                continue
            if in_deps:
                if "]" in s:
                    s = s.split("]", 1)[0]
                    in_deps = False
                for m in _PIP_DEP_RE.finditer(s):
                    _add(m.group(1), (m.group(2) or "unpinned").strip(), "pypi")

    deps.sort(key=lambda c: (c.get("purl", ""), c.get("name", "")))
    return deps


def generate_cyclonedx_sbom(
    repo_root: Path,
    version_name: str,
    version_code: int,
    artifact_paths: Iterable[Path],
    out_path: Path,
    *,
    commit_sha: str | None = None,
    built_utc: str = "2026-01-01T00:00:00Z",
) -> dict[str, Any]:
    """Generate a deterministic CycloneDX 1.5 JSON SBOM for Chaos VR release artifacts."""
    version_resolver.parse_commit_version(version_name)
    expected_code = version_resolver.version_to_android_code(version_name)
    if isinstance(version_code, bool) or int(version_code) != expected_code:
        raise ValueError(f"version_code {version_code} does not match CalVer {version_name} -> {expected_code}")

    artifact_components: list[dict[str, Any]] = []
    for p in sorted((Path(x) for x in artifact_paths), key=lambda x: x.name):
        if p.is_symlink() or not p.is_file():
            raise ValueError(f"Invalid or symlink release artifact for SBOM: {p}")
        suffix = p.suffix.lower()
        mime = (
            "application/vnd.android.package-archive"
            if suffix == ".apk"
            else "application/octet-stream"
            if suffix == ".ipa"
            else "application/zip"
            if suffix == ".zip"
            else "application/json"
        )
        artifact_components.append({
            "type": "file",
            "name": p.name,
            "version": version_name,
            "mime-type": mime,
            "hashes": [{"alg": "SHA-256", "content": sha256_file(p)}],
            "properties": [{"name": "chaosvr:bytes", "value": str(p.stat().st_size)}],
        })

    deps = _collect_repo_dependencies(repo_root)
    seed_hex = hashlib.sha256(f"{EXPECTED_PACKAGE_ID}:{version_name}:{version_code}".encode("utf-8")).hexdigest()
    serial = (
        f"urn:uuid:{seed_hex[0:8]}-{seed_hex[8:12]}-5{seed_hex[13:16]}-"
        f"a{seed_hex[17:20]}-{seed_hex[20:32]}"
    )

    meta_props = [
        {"name": "chaosvr:calver", "value": version_name},
        {"name": "chaosvr:versionCode", "value": str(version_code)},
        {"name": "chaosvr:displayName", "value": EXPECTED_APP_LABEL},
    ]
    if commit_sha:
        meta_props.append({"name": "chaosvr:commitSha", "value": commit_sha})

    sbom: dict[str, Any] = {
        "bomFormat": "CycloneDX",
        "specVersion": "1.5",
        "serialNumber": serial,
        "version": 1,
        "metadata": {
            "timestamp": built_utc,
            "component": {
                "type": "application",
                "group": "org.automatest",
                "name": EXPECTED_APP_LABEL,
                "version": version_name,
                "licenses": [{"license": {"id": "MIT"}}],
                "purl": f"pkg:generic/org.automatest/chaos-vr@{version_name}",
                "properties": meta_props,
            },
        },
        "components": artifact_components + deps,
    }
    payload = (json.dumps(sbom, indent=2, sort_keys=True) + "\n").encode("utf-8")
    _atomic_write_nofollow(out_path, payload)
    return sbom


def verify_sha256sums(
    sums_path: Path,
    *,
    expected_files: Iterable[str] | None = None,
    reject_unlisted: bool = True,
) -> dict[str, str]:
    """Verify SHA256SUMS.txt using constant-time digest comparison and fail closed on anomalies."""
    if sums_path.is_symlink() or not sums_path.is_file():
        raise ValueError(f"Invalid or symlink SHA256SUMS path: {sums_path}")
    base_dir = sums_path.parent.resolve()
    leftover_idsig = sorted(p.name for p in base_dir.glob("*.idsig"))
    if leftover_idsig:
        raise RuntimeError(f"Unexpected .idsig sidecar(s) in {base_dir}: {leftover_idsig}")

    fd = os.open(str(sums_path), os.O_RDONLY | _O_NOFOLLOW)
    try:
        st = os.fstat(fd)
        if not stat.S_ISREG(st.st_mode) or st.st_size > _MAX_MANIFEST_BYTES:
            raise ValueError(f"Unsafe or oversized SHA256SUMS file: {sums_path}")
        with os.fdopen(fd, "r", encoding="utf-8") as fh:
            fd = -1
            text = fh.read()
    finally:
        if fd >= 0:
            os.close(fd)

    verified: dict[str, str] = {}
    for raw_line in text.splitlines():
        line = raw_line.strip()
        if not line:
            continue
        m = _SHA256_LINE_RE.fullmatch(line)
        if not m:
            raise RuntimeError(f"Malformed SHA256SUMS line: {line!r}")
        expected_hex = m.group(1).lower()
        fname = m.group(2).strip()
        if fname.startswith("./"):
            fname = fname[2:]
        if not fname or "/" in fname or "\\" in fname or fname in (".", ".."):
            raise RuntimeError(f"Unsafe filename in SHA256SUMS.txt: {fname!r}")
        if fname in verified:
            raise RuntimeError(f"Duplicate SHA256SUMS.txt entry: {fname!r}")
        target = base_dir / fname
        if target.is_symlink() or not target.is_file():
            raise RuntimeError(f"Missing or symlink artifact listed in SHA256SUMS.txt: {fname!r}")
        actual_hex = sha256_file(target)
        if not hmac.compare_digest(actual_hex, expected_hex):
            raise RuntimeError(f"SHA-256 mismatch for {fname}: expected {expected_hex}, got {actual_hex}")
        verified[fname] = actual_hex

    if not verified:
        raise RuntimeError("SHA256SUMS.txt contains no entries")
    if expected_files is not None:
        missing = sorted(set(expected_files) - set(verified.keys()))
        if missing:
            raise RuntimeError(f"SHA256SUMS.txt missing expected artifact(s): {missing}")
    if reject_unlisted:
        present = {p.name for p in base_dir.iterdir()}
        unlisted = sorted(present - set(verified.keys()) - {sums_path.name})
        if unlisted:
            raise RuntimeError(f"Unlisted extra file(s) in release staging dir {base_dir}: {unlisted}")
    return verified


_FORBIDDEN_ARCHIVE_EXTS = frozenset({".p12", ".jks", ".keystore", ".pem", ".key", ".pass", ".xip"})


def scan_for_secret_leaks(paths: Iterable[Path]) -> list[str]:
    """Fail-closed scanner ensuring zero secrets or Xcode.xip leak into staged release artifacts."""
    findings: list[str] = []
    for raw_p in sorted(Path(p) for p in paths):
        if raw_p.is_symlink():
            findings.append(f"{raw_p.name}: symlink rejected in release staging")
            continue
        if not raw_p.exists() or raw_p.is_dir():
            continue
        suffix = raw_p.suffix.lower()
        if suffix in _FORBIDDEN_ARCHIVE_EXTS:
            findings.append(f"{raw_p.name}: forbidden key/secret/Xcode archive in release staging")
            continue
        if suffix in (".zip", ".ipa", ".apk"):
            try:
                fd = os.open(str(raw_p), os.O_RDONLY | _O_NOFOLLOW)
            except OSError:
                findings.append(f"{raw_p.name}: symlink or unreadable archive rejected")
                continue
            try:
                st = os.fstat(fd)
                if not stat.S_ISREG(st.st_mode):
                    findings.append(f"{raw_p.name}: non-regular archive rejected")
                    continue
                with os.fdopen(fd, "rb") as fh:
                    fd = -1
                    with zipfile.ZipFile(fh, "r") as zf:
                        for member in zf.namelist():
                            low = member.lower()
                            base = Path(member).name.lower()
                            if base == "owner-companion.uri" or "xcode.xip" in low or Path(member).suffix.lower() in _FORBIDDEN_ARCHIVE_EXTS:
                                findings.append(f"{raw_p.name}: forbidden archive entry {member!r}")
            except zipfile.BadZipFile:
                findings.append(f"{raw_p.name}: corrupt zip/archive rejected")
            finally:
                if fd >= 0:
                    os.close(fd)
            continue
        if suffix in (".json", ".txt", ".plist", ".xml", ".yml", ".yaml", ".md"):
            try:
                fd = os.open(str(raw_p), os.O_RDONLY | _O_NOFOLLOW)
            except OSError:
                findings.append(f"{raw_p.name}: symlink or unreadable file rejected")
                continue
            try:
                st = os.fstat(fd)
                if not stat.S_ISREG(st.st_mode):
                    findings.append(f"{raw_p.name}: non-regular file rejected")
                    continue
                if st.st_size > _MAX_SCAN_BYTES:
                    findings.append(f"{raw_p.name}: text metadata exceeds {_MAX_SCAN_BYTES} byte scan cap")
                    continue
                with os.fdopen(fd, "rb") as fh:
                    fd = -1
                    text = fh.read(_MAX_SCAN_BYTES + 1).decode("utf-8", errors="ignore")
            finally:
                if fd >= 0:
                    os.close(fd)
            for label, pat in _SECRET_LEAK_PATTERNS:
                if pat.search(text):
                    findings.append(f"{raw_p.name}: leaked {label}")
    return findings


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(description="Chaos VR unified CalVer release verifier & CycloneDX SBOM generator")
    ap.add_argument("--repo-root", type=Path, default=ROOT)
    ap.add_argument("--version", default=None, help="CalVer 1.<YYYYMMDD>.<INDEX>")
    ap.add_argument("--version-code", type=int, default=None, help="Invertible CalVer Android/CFBundleVersion code")
    ap.add_argument("--commit-sha", default=None, help="Release commit SHA for SBOM metadata")
    ap.add_argument("--built-utc", default="2026-01-01T00:00:00Z", help="Deterministic UTC timestamp for SBOM")
    ap.add_argument("--verify-apk", type=Path, default=None)
    ap.add_argument("--allow-unsigned-apk", action="store_true")
    ap.add_argument("--verify-ipa", type=Path, default=None)
    ap.add_argument("--generate-sbom", type=Path, default=None)
    ap.add_argument("--sbom-artifact", type=Path, action="append", default=[])
    ap.add_argument("--verify-sums", type=Path, default=None)
    ap.add_argument("--expect-sum-file", action="append", default=[])
    ap.add_argument("--scan-dir", type=Path, default=None)
    ap.add_argument("--json", action="store_true")
    args = ap.parse_args(argv)

    repo_root = args.repo_root.resolve()
    version_name = args.version
    version_code = args.version_code
    commit_sha = args.commit_sha
    report: dict[str, Any] = {"ok": True}
    try:
        if (args.verify_apk or args.verify_ipa or args.generate_sbom) and not version_name:
            meta = version_resolver.derive_from_git(repo_root, major=version_resolver.MAJOR)
            version_name = str(meta["version"])
            version_code = int(meta["android_version_code"])
            commit_sha = commit_sha or str(meta.get("commit_sha", ""))
        elif version_name and version_code is None:
            version_code = version_resolver.version_to_android_code(version_name)

        if args.verify_apk is not None:
            assert version_name is not None and version_code is not None
            report["apk"] = verify_android_apk(
                args.verify_apk,
                version_name,
                version_code,
                require_signature=not args.allow_unsigned_apk,
            )
        if args.verify_ipa is not None:
            assert version_name is not None and version_code is not None
            report["ipa"] = verify_ios_ipa(args.verify_ipa, version_name, str(version_code))
        if args.generate_sbom is not None:
            assert version_name is not None and version_code is not None
            sbom = generate_cyclonedx_sbom(
                repo_root,
                version_name,
                version_code,
                args.sbom_artifact,
                args.generate_sbom,
                commit_sha=commit_sha,
                built_utc=args.built_utc,
            )
            report["sbom"] = {
                "path": str(args.generate_sbom),
                "sha256": sha256_file(args.generate_sbom),
                "component_count": len(sbom["components"]),
            }
        if args.verify_sums is not None:
            expected = args.expect_sum_file if args.expect_sum_file else None
            report["sha256sums"] = verify_sha256sums(args.verify_sums, expected_files=expected)
        if args.scan_dir is not None:
            stage_files = [p for p in args.scan_dir.iterdir()] if args.scan_dir.is_dir() else []
            leaks = scan_for_secret_leaks(stage_files)
            if leaks:
                raise RuntimeError("Secret/policy leak detected in release staging: " + "; ".join(leaks))
            report["secret_scan"] = {"ok": True, "scanned_files": len(stage_files)}
    except (OSError, RuntimeError, ValueError) as exc:
        if args.json:
            print(json.dumps({"ok": False, "error": str(exc)}, indent=2, sort_keys=True))
        else:
            print(f"[RELEASE-VERIFY-FAIL] {exc}", file=sys.stderr)
        return 1

    if args.json:
        print(json.dumps(report, indent=2, sort_keys=True))
    else:
        print("PASS: Chaos VR release artifacts verified.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
