#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Cross-platform interactive ROG Companion Baker + Android APK / iOS IPA setup for Chaos VR.

Pure Python 3 standard library (+0 third-party dependencies) supporting Linux, macOS, and Windows/WSL2.
Modes:
  [1] ROG Companion Baker (install tools/rog-baker + desktop launcher icon + readiness check)
  [2] Signed Android APK (download/verify or build/sign Chaos VR APK + optional adb install)
  [3] Signed iOS IPA (download & SHA-256 verify CalVer unsigned .ipa + sideload via xtool; zero Xcode.xip!)
  [4] Companion Baker + Android APK
  [5] All (Companion Baker + Android APK + iOS IPA)

Zero committed secrets: pass signing keystore passwords and companion secrets via local env/files only.
"""
from __future__ import annotations

import argparse
import hashlib
import hmac
import json
import os
import re
import secrets
import shutil
import subprocess
import sys
import tempfile
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path
from typing import Any, Callable

REPO_ROOT = Path(__file__).resolve().parents[1]
DEFAULT_GITHUB_REPO = "AutomatestHQ/chaos-vr"
MAX_DOWNLOAD_BYTES = 256 * 1024 * 1024
MAX_CHECKSUM_BYTES = 512 * 1024
_O_NOFOLLOW = getattr(os, "O_NOFOLLOW", 0)
_ALLOWED_DOWNLOAD_HOSTS: frozenset[str] = frozenset({
    "api.github.com",
    "github.com",
    "objects.githubusercontent.com",
    "release-assets.githubusercontent.com",
})

MENU_TO_MODE: dict[str, str] = {
    "1": "baker",
    "2": "apk",
    "3": "ipa",
    "4": "baker-apk",
    "5": "all",
    "baker": "baker",
    "companion": "baker",
    "apk": "apk",
    "ipa": "ipa",
    "baker-apk": "baker-apk",
    "companion-apk": "baker-apk",
    "all": "all",
}

MODE_LABELS: dict[str, str] = {
    "baker": "ROG Companion Baker",
    "apk": "Signed Android APK",
    "ipa": "Signed iOS IPA",
    "baker-apk": "ROG Companion Baker + Android APK",
    "all": "All (ROG Companion Baker + Android APK + iOS IPA)",
}

_SHA256_LINE_RE = re.compile(r"^([0-9a-fA-F]{64})\s+\*?([^\r\n]+)$")
_JAVA_VER_RE = re.compile(r'version\s+"(\d+)(?:\.(\d+))?')
_TAG_RE = re.compile(r"^(?:latest|v[0-9][0-9A-Za-z._-]{0,63})$")
_GITHUB_REPO_RE = re.compile(r"^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$")
_ASSET_FILENAME_RE = re.compile(r"^[A-Za-z0-9][A-Za-z0-9._-]*\.(?:ipa|apk)$")
_EMAIL_RE = re.compile(r"[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}")
_UDID_RE = re.compile(r"\b(?:[0-9a-fA-F]{8}-[0-9a-fA-F]{16}|[0-9a-fA-F]{40})\b")
_SECRET_KV_RE = re.compile(
    r'(?i)\b(token|password|passwd|secret|bearer|session|cookie|apple[_-]?id|x-apple-id-session-id)\s*[:=]\s*(?:"[^"]*"|\'[^\']*\'|[^\s,;]+)'
)
_BEARER_HEADER_RE = re.compile(r"(?i)\b(bearer)\s+([A-Za-z0-9._~+/=-]{6,})")


def redact_auth_pii(text: str) -> str:
    """Redact Apple ID emails, tokens, passwords, and raw iOS UDIDs from CLI output."""
    if not text:
        return ""
    cleaned = _EMAIL_RE.sub("<REDACTED_EMAIL>", text)
    cleaned = _SECRET_KV_RE.sub(r"\1=<REDACTED>", cleaned)
    cleaned = _BEARER_HEADER_RE.sub(r"\1 <REDACTED>", cleaned)
    cleaned = _UDID_RE.sub("<REDACTED_UDID>", cleaned)
    return cleaned


def detect_platform(override: str = "auto") -> tuple[str, bool]:
    """Return normalized platform ('linux'|'macos'|'windows') and is_wsl flag."""
    norm = (override or "auto").strip().lower()
    if norm in ("linux", "macos", "windows"):
        return norm, False
    if norm == "darwin":
        return "macos", False
    if sys.platform.startswith("win"):
        return "windows", False
    if sys.platform == "darwin":
        return "macos", False
    is_wsl = False
    try:
        proc_ver = Path("/proc/version").read_text(encoding="utf-8", errors="ignore").lower()
        is_wsl = "microsoft" in proc_ver or "wsl" in proc_ver
    except OSError:
        is_wsl = False
    return "linux", is_wsl


def _detect_java_major(
    java_bin: str | None,
    *,
    run_fn: Callable[..., Any] = subprocess.run,
) -> int | None:
    if not java_bin:
        return None
    try:
        proc = run_fn(
            [java_bin, "-version"],
            shell=False,
            stdin=subprocess.DEVNULL,
            capture_output=True,
            text=True,
            timeout=10,
            check=False,
        )
    except (OSError, subprocess.SubprocessError):
        return None
    combined = f"{proc.stdout or ''}\n{proc.stderr or ''}"
    m = _JAVA_VER_RE.search(combined)
    if not m:
        return None
    major = int(m.group(1))
    if major == 1 and m.group(2):
        return int(m.group(2))
    return major


def _resolve_android_sdk_root(env: dict[str, str] | None = None) -> Path | None:
    eff_env = env if env is not None else dict(os.environ)
    for key in ("ANDROID_SDK_ROOT", "ANDROID_HOME"):
        raw = eff_env.get(key, "").strip()
        if raw:
            cand = Path(raw).expanduser()
            if cand.is_dir():
                return cand
    home = Path.home()
    candidates = [
        home / "Android" / "Sdk",
        home / "Library" / "Android" / "sdk",
        Path("/opt/android-sdk"),
        Path("/usr/local/lib/android/sdk"),
    ]
    local_app_data = eff_env.get("LOCALAPPDATA", "").strip()
    if local_app_data:
        candidates.insert(0, Path(local_app_data) / "Android" / "Sdk")
    for cand in candidates:
        if (cand / "build-tools").is_dir() and (cand / "platforms").is_dir():
            return cand
    return None


def probe_xtool_devices(
    xtool_bin: str | None,
    *,
    run_fn: Callable[..., Any] = subprocess.run,
) -> dict[str, Any]:
    """Run non-blocking `xtool devices --no-wait` and redact any auth/device PII."""
    if not xtool_bin:
        return {"available": False, "device_count": 0, "summary": "xtool not installed"}
    try:
        proc = run_fn(
            [xtool_bin, "devices", "--no-wait"],
            shell=False,
            stdin=subprocess.DEVNULL,
            capture_output=True,
            text=True,
            timeout=15,
            check=False,
        )
    except (OSError, subprocess.SubprocessError) as exc:
        return {"available": True, "ok": False, "device_count": 0, "summary": redact_auth_pii(str(exc))}

    raw_out = (proc.stdout or "").strip()
    raw_err = (proc.stderr or "").strip()
    redacted_lines = [
        redact_auth_pii(line.strip())
        for line in raw_out.splitlines()
        if line.strip() and not line.strip().lower().startswith(("udid", "name", "---"))
    ]
    return {
        "available": True,
        "ok": proc.returncode == 0,
        "returncode": int(proc.returncode),
        "device_count": len(redacted_lines) if proc.returncode == 0 else 0,
        "summary": "; ".join(redacted_lines[:4]) if redacted_lines else redact_auth_pii(raw_err or "no connected iOS devices"),
    }


def detect_prerequisites(
    target_platform: str,
    *,
    is_wsl: bool = False,
    keystore_path: Path | None = None,
    which_fn: Callable[[str], str | None] = shutil.which,
    run_fn: Callable[..., Any] = subprocess.run,
    env: dict[str, str] | None = None,
) -> dict[str, Any]:
    """Check host prerequisites cleanly and return actionable OS-specific guidance."""
    eff_env = env if env is not None else dict(os.environ)
    java_bin = which_fn("java")
    keytool_bin = which_fn("keytool")
    adb_bin = which_fn("adb")
    ffmpeg_bin = which_fn("ffmpeg")
    xtool_bin = which_fn("xtool")
    usbmuxd_bin = which_fn("usbmuxd")
    zip_bin = which_fn("zip")
    unzip_bin = which_fn("unzip")
    xcode_select_bin = which_fn("xcode-select") if target_platform == "macos" else None
    xcode_clt_installed = False
    if xcode_select_bin:
        try:
            xproc = run_fn(
                [xcode_select_bin, "-p"],
                shell=False,
                stdin=subprocess.DEVNULL,
                capture_output=True,
                text=True,
                timeout=10,
                check=False,
            )
            xcode_clt_installed = xproc.returncode == 0
        except (OSError, subprocess.SubprocessError):
            xcode_clt_installed = False
    usbipd_bin = which_fn("usbipd") if (target_platform == "windows" or is_wsl) else None
    java_major = _detect_java_major(java_bin, run_fn=run_fn)
    sdk_root = _resolve_android_sdk_root(eff_env)

    default_ks = keystore_path or (Path.home() / ".config" / "chaos-vr" / ".secrets" / "chaos-vr-release.p12")
    ks_exists = default_ks.is_file() and not default_ks.is_symlink()
    xtool_probe = probe_xtool_devices(xtool_bin, run_fn=run_fn)

    checks = {
        "python_ok": sys.version_info >= (3, 10),
        "python_version": f"{sys.version_info.major}.{sys.version_info.minor}.{sys.version_info.micro}",
        "ffmpeg_bin": ffmpeg_bin,
        "java_bin": java_bin,
        "java_major": java_major,
        "java_ok": bool(java_major is not None and java_major >= 17),
        "java_recommended_21": bool(java_major is not None and java_major >= 21),
        "keytool_bin": keytool_bin,
        "android_sdk_root": str(sdk_root) if sdk_root else None,
        "keystore_path": str(default_ks),
        "keystore_exists": ks_exists,
        "adb_bin": adb_bin,
        "xtool_bin": xtool_bin,
        "xtool_devices": xtool_probe,
        "usbmuxd_bin": usbmuxd_bin,
        "zip_bin": zip_bin,
        "unzip_bin": unzip_bin,
        "xcode_select_bin": xcode_select_bin,
        "xcode_clt_installed": xcode_clt_installed,
        "usbipd_bin": usbipd_bin,
    }

    guidance: dict[str, list[str]] = {"baker": [], "apk": [], "ipa": []}
    if not checks["python_ok"]:
        guidance["baker"].append("Install Python 3.10+ (https://www.python.org/downloads/).")
    if not ffmpeg_bin:
        if target_platform == "macos":
            guidance["baker"].append("Optional for 3D video baking: `brew install ffmpeg`.")
        elif target_platform == "windows":
            guidance["baker"].append("Optional for 3D video baking: `winget install Gyan.FFmpeg`.")
        else:
            guidance["baker"].append("Optional for 3D video baking: `sudo apt install -y ffmpeg`.")

    if not checks["java_ok"] or not keytool_bin:
        if target_platform == "macos":
            guidance["apk"].append("Install Temurin JDK 21 (for local APK builds): `brew install --cask temurin@21`.")
        elif target_platform == "windows":
            guidance["apk"].append("Install Temurin JDK 21 (for local APK builds): `winget install EclipseAdoptium.Temurin.21.JDK`.")
        else:
            guidance["apk"].append("Install Temurin JDK 21 (for local APK builds): `sudo apt install -y temurin-21-jdk`.")
    elif not checks["java_recommended_21"]:
        guidance["apk"].append(f"JDK 21 is recommended for Android API 35 Gradle builds (detected JDK {java_major}).")

    if sdk_root is None:
        guidance["apk"].append(
            "For local APK builds install Android SDK 35 + NDK 27.2.12479018 + CMake 3.22.1, or install a prebuilt release APK via `adb install -r`."
        )
    if not adb_bin:
        guidance["apk"].append("Install Android Platform Tools (`adb`) to push the APK over USB.")

    if not xtool_bin:
        if target_platform == "macos":
            guidance["ipa"].append(
                "Install xtool on macOS: `brew install xtool-org/tap/xtool` (or download xtool.app from https://github.com/xtool-org/xtool/releases/latest)."
            )
            if not xcode_clt_installed:
                guidance["ipa"].append("Install Xcode Command Line Tools: `xcode-select --install`.")
        elif target_platform == "windows":
            guidance["ipa"].append(
                "Install xtool inside WSL2 (`xtool-x86_64.AppImage` from https://github.com/xtool-org/xtool/releases/latest) — NO Apple Xcode.xip needed for prebuilt release .ipa install!"
            )
        else:
            guidance["ipa"].append(
                "Install xtool on Linux: download `xtool-x86_64.AppImage` (or `xtool-aarch64.AppImage`) from "
                "https://github.com/xtool-org/xtool/releases/latest and place it on PATH — NO Xcode.xip needed to install release .ipa!"
            )

    if target_platform == "linux" or is_wsl:
        if not usbmuxd_bin or not zip_bin or not unzip_bin:
            guidance["ipa"].append(
                "Install Linux/WSL2 iOS USB transport & zip tools: `sudo apt install -y usbmuxd zip unzip && sudo systemctl enable --now usbmuxd`."
            )
    if target_platform == "windows" or is_wsl:
        guidance["ipa"].append(
            "Windows/WSL2 USB passthrough for iPhone: install `usbipd-win` (`winget install dorssel.usbipd-win`), "
            "attach your iPhone to WSL2 (`usbipd list`, `usbipd bind --busid <ID>`, `usbipd attach --wsl --busid <ID>`), "
            "or set `USBMUXD_SOCKET_ADDRESS` if forwarding host usbmuxd."
        )
    elif target_platform == "macos" and not xcode_clt_installed:
        guidance["ipa"].append("Install Xcode / Command Line Tools (`xcode-select --install`) for macOS iOS tooling.")

    return {
        "platform": target_platform,
        "is_wsl": is_wsl,
        "checks": checks,
        "guidance": guidance,
    }


def _sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as fh:
        while True:
            chunk = fh.read(65536)
            if not chunk:
                break
            h.update(chunk)
    return h.hexdigest().lower()


def verify_file_sha256_against_manifest(file_path: Path, checksums_text: str) -> tuple[bool, str]:
    """Verify file_path SHA-256 against a SHA256SUMS.txt manifest using constant-time compare."""
    target_name = file_path.name
    matches: list[str] = []
    for raw_line in (checksums_text or "").splitlines():
        line = raw_line.strip()
        if not line:
            continue
        m = _SHA256_LINE_RE.fullmatch(line)
        if not m:
            continue
        digest = m.group(1).lower()
        raw_fname = m.group(2).strip()
        if raw_fname.startswith("./"):
            raw_fname = raw_fname[2:]
        if "/" in raw_fname or "\\" in raw_fname:
            continue
        if raw_fname == target_name:
            matches.append(digest)
    if not matches:
        return False, f"{target_name} not listed in SHA256SUMS.txt"
    if len(matches) > 1:
        return False, f"Duplicate SHA256SUMS.txt entries found for {target_name}"
    expected = matches[0]
    actual = _sha256_file(file_path)
    if not hmac.compare_digest(actual, expected):
        return False, f"SHA-256 mismatch for {target_name}: expected {expected}, got {actual}"
    return True, actual


def _validate_github_repo(github_repo: str) -> str:
    clean = (github_repo or "").strip()
    if not _GITHUB_REPO_RE.fullmatch(clean):
        raise ValueError(f"Invalid GitHub repo slug (expected owner/repo): {github_repo!r}")
    owner, repo = clean.split("/", 1)
    if owner in (".", "..") or repo in (".", ".."):
        raise ValueError(f"Invalid GitHub repo slug traversal segment: {github_repo!r}")
    return clean


def _validate_https_allowed_url(url: str) -> str:
    parsed = urllib.parse.urlsplit(url)
    host = (parsed.hostname or "").lower()
    if parsed.scheme.lower() != "https" or not host:
        raise ValueError(f"Refusing non-HTTPS URL: {url!r}")
    if parsed.username is not None or parsed.password is not None:
        raise ValueError(f"Refusing URL with credentials: {url!r}")
    if parsed.port is not None and parsed.port != 443:
        raise ValueError(f"Refusing non-443 HTTPS port {parsed.port} in URL: {url!r}")
    if host not in _ALLOWED_DOWNLOAD_HOSTS:
        raise ValueError(f"Refusing download from non-allowlisted host {host!r}")
    return url


class _HttpsAllowlistedRedirectHandler(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        resolved = urllib.parse.urljoin(req.full_url, newurl)
        _validate_https_allowed_url(resolved)
        return super().redirect_request(req, fp, code, msg, headers, resolved)


def _https_opener() -> urllib.request.OpenerDirector:
    return urllib.request.build_opener(_HttpsAllowlistedRedirectHandler())


def _download_https_file(url: str, dest: Path, *, max_bytes: int = MAX_DOWNLOAD_BYTES) -> Path:
    _validate_https_allowed_url(url)
    if dest.is_symlink() or dest.parent.is_symlink():
        raise ValueError(f"Refusing symlink destination path: {dest}")
    req = urllib.request.Request(url, headers={"User-Agent": "ChaosVR-Setup/1"})
    opener = _https_opener()
    with opener.open(req, timeout=60) as resp:  # noqa: S310
        _validate_https_allowed_url(resp.geturl())
        total = 0
        tmp_path = dest.parent / f".{dest.name}.{secrets.token_hex(8)}.part"
        fd = os.open(
            str(tmp_path),
            os.O_WRONLY | os.O_CREAT | os.O_EXCL | _O_NOFOLLOW,
            0o600,
        )
        try:
            with os.fdopen(fd, "wb") as out_fh:
                while True:
                    chunk = resp.read(65536)
                    if not chunk:
                        break
                    total += len(chunk)
                    if total > max_bytes:
                        raise ValueError(f"Download exceeded {max_bytes} byte limit: {url}")
                    out_fh.write(chunk)
            if dest.is_symlink():
                raise ValueError(f"Refusing to overwrite symlink destination: {dest}")
            os.replace(tmp_path, dest)
        except BaseException:
            tmp_path.unlink(missing_ok=True)
            raise
    return dest


def fetch_verified_release_asset(
    github_repo: str,
    release_tag: str,
    dest_dir: Path,
    *,
    extension: str = ".ipa",
) -> dict[str, Any]:
    """Download a release .ipa or .apk + SHA256SUMS.txt from GitHub Releases and verify SHA-256."""
    if extension not in (".ipa", ".apk"):
        raise ValueError(f"Unsupported asset extension: {extension!r}")
    clean_repo = _validate_github_repo(github_repo)
    if not _TAG_RE.fullmatch(release_tag):
        raise ValueError(f"Invalid release tag: {release_tag!r}")
    if dest_dir.is_symlink():
        raise ValueError(f"Refusing symlink destination directory: {dest_dir}")
    api_url = (
        f"https://api.github.com/repos/{clean_repo}/releases/latest"
        if release_tag == "latest"
        else f"https://api.github.com/repos/{clean_repo}/releases/tags/{release_tag}"
    )
    _validate_https_allowed_url(api_url)
    req = urllib.request.Request(
        api_url,
        headers={
            "Accept": "application/vnd.github+json",
            "User-Agent": "ChaosVR-Setup/1",
        },
    )
    opener = _https_opener()
    with opener.open(req, timeout=30) as resp:  # noqa: S310
        _validate_https_allowed_url(resp.geturl())
        raw_api = resp.read(MAX_CHECKSUM_BYTES + 1)
        if len(raw_api) > MAX_CHECKSUM_BYTES:
            raise ValueError(f"GitHub release metadata exceeded {MAX_CHECKSUM_BYTES} bytes")
        release = json.loads(raw_api.decode("utf-8"))
    if not isinstance(release, dict):
        raise ValueError("Unexpected GitHub release JSON payload (expected object)")
    assets = release.get("assets") or []
    matching_assets = [a for a in assets if str(a.get("name", "")).endswith(extension)]
    if len(matching_assets) > 1:
        names = [str(a.get("name", "")) for a in matching_assets]
        raise RuntimeError(
            f"Release {release.get('tag_name')!r} has multiple ambiguous {extension} assets: {names}"
        )
    target_asset = matching_assets[0] if matching_assets else None
    sums_asset = next((a for a in assets if str(a.get("name", "")) == "SHA256SUMS.txt"), None)
    if not target_asset or not sums_asset:
        raise RuntimeError(f"Release {release.get('tag_name')!r} is missing {extension} or SHA256SUMS.txt assets.")

    dest_dir.mkdir(parents=True, exist_ok=True)
    raw_name = str(target_asset["name"]).strip()
    if not _ASSET_FILENAME_RE.fullmatch(raw_name):
        raise ValueError(f"Refusing unsafe asset filename: {raw_name!r}")
    asset_path = dest_dir / raw_name
    sums_path = dest_dir / "SHA256SUMS.txt"
    try:
        _download_https_file(str(target_asset["browser_download_url"]), asset_path, max_bytes=MAX_DOWNLOAD_BYTES)
        _download_https_file(str(sums_asset["browser_download_url"]), sums_path, max_bytes=MAX_CHECKSUM_BYTES)
        ok, detail = verify_file_sha256_against_manifest(asset_path, sums_path.read_text(encoding="utf-8"))
        if not ok:
            raise RuntimeError(detail)
    except BaseException:
        asset_path.unlink(missing_ok=True)
        sums_path.unlink(missing_ok=True)
        raise
    return {
        "ok": True,
        "tag": str(release.get("tag_name") or release_tag),
        "asset_path": str(asset_path),
        "sha256": detail,
    }


def build_execution_plan(
    mode: str,
    *,
    target_platform: str,
    is_wsl: bool,
    repo_root: Path,
    apk_path: Path | None = None,
    ipa_path: Path | None = None,
    build_apk_local: bool = False,
    seal_owner_companion: bool = False,
    dist_dir: Path | None = None,
    release_tag: str = "latest",
    github_repo: str = DEFAULT_GITHUB_REPO,
) -> list[dict[str, Any]]:
    """Construct the deterministic list of actions for the chosen mode (zero secrets embedded)."""
    clean_repo = _validate_github_repo(github_repo)
    if not _TAG_RE.fullmatch(release_tag):
        raise ValueError(f"Invalid release tag: {release_tag!r}")
    steps: list[dict[str, Any]] = []
    py_exe = sys.executable or "python3"
    baker_pkg = str((repo_root / "tools" / "rog-baker").resolve())
    release_py = str((repo_root / "scripts" / "release" / "build_v1_release.py").resolve())
    release_url = (
        f"https://github.com/{clean_repo}/releases/latest"
        if release_tag == "latest"
        else f"https://github.com/{clean_repo}/releases/tag/{release_tag}"
    )

    if mode in ("baker", "baker-apk", "all"):
        baker_cmds: list[list[str]] = [
            [py_exe, "-m", "pip", "install", "--user", "-e", baker_pkg],
            [py_exe, "-m", "chaos_vr_baker.cli", "--doctor", "--allow-cpu-test"],
        ]
        if target_platform == "linux":
            baker_cmds.append([py_exe, "-m", "chaos_vr_baker.cli", "--install-desktop-icon"])
        steps.append(
            {
                "component": "baker",
                "title": "Install ROG Companion Baker (tools/rog-baker), run readiness check & desktop icon",
                "commands": baker_cmds,
                "notes": (
                    "Start the paired companion TLSv1.3 media server anytime via "
                    "`python3 -m chaos_vr_baker.cli --serve --internet-tunnel`."
                ),
            }
        )

    if mode in ("apk", "baker-apk", "all"):
        if build_apk_local:
            apk_cmd = [py_exe, release_py, "--dist-dir", str(dist_dir or (repo_root / "dist"))]
            if seal_owner_companion:
                apk_cmd.append("--seal-owner-companion")
            steps.append(
                {
                    "component": "apk",
                    "title": "Build & sign Chaos VR Android APK locally (requires personal keystore env/files)",
                    "command": apk_cmd,
                    "optional_install": ["adb", "install", "-r", str((dist_dir or (repo_root / "dist")) / "chaos-vr.apk")],
                }
            )
        else:
            resolved_apk = str(apk_path) if apk_path is not None else f"<downloaded-verified-{release_tag}-android-generic.apk>"
            steps.append(
                {
                    "component": "apk",
                    "title": "Download SHA-256-verified Chaos VR Android APK & install via adb",
                    "release_source": release_url,
                    "commands": [
                        ["adb", "install", "-r", resolved_apk],
                    ],
                }
            )

    if mode in ("ipa", "all"):
        resolved_ipa = str(ipa_path) if ipa_path is not None else f"<downloaded-verified-{release_tag}-ios-unsigned.ipa>"
        steps.append(
            {
                "component": "ipa",
                "title": "Authenticate Apple account & sideload verified Chaos VR .ipa via xtool (zero Xcode.xip!)",
                "release_source": release_url,
                "commands": [
                    ["xtool", "devices", "--no-wait"],
                    ["xtool", "auth"],
                    ["xtool", "install", resolved_ipa],
                ],
                "usb_note": (
                    "WSL2/Windows: attach iPhone with `usbipd attach --wsl --busid <ID>` or set `USBMUXD_SOCKET_ADDRESS`."
                    if (target_platform == "windows" or is_wsl)
                    else (
                        "Linux: ensure `usbmuxd` service is running and unlock/trust iPhone."
                        if target_platform == "linux"
                        else "macOS: connect & trust iPhone over USB or local network."
                    )
                ),
            }
        )

    return steps


def _prompt_menu_choice(input_fn: Callable[[str], str] = input, *, json_mode: bool = False) -> str:
    stream = sys.stderr if json_mode else sys.stdout
    print("\nChaos VR — Interactive Setup & Signing", file=stream)
    print("  [1] ROG Companion Baker", file=stream)
    print("  [2] Signed Android APK", file=stream)
    print("  [3] Signed iOS IPA (xtool — zero Xcode.xip)", file=stream)
    print("  [4] Companion Baker + Android APK", file=stream)
    print("  [5] All", file=stream)
    while True:
        raw = input_fn("\nSelect an option [1-5]: ").strip().lower()
        if raw in MENU_TO_MODE:
            return MENU_TO_MODE[raw]
        print("Invalid selection. Enter 1, 2, 3, 4, or 5.", file=stream)


def _execute_plan(
    steps: list[dict[str, Any]],
    *,
    target_platform: str,
    apk_path: Path | None,
    ipa_path: Path | None,
    release_tag: str,
    github_repo: str,
    which_fn: Callable[[str], str | None] = shutil.which,
    run_fn: Callable[..., Any] = subprocess.run,
) -> list[dict[str, Any]]:
    results: list[dict[str, Any]] = []
    for step in steps:
        comp = step["component"]
        if comp == "baker":
            for cmd in step.get("commands", []):
                proc = run_fn(cmd, shell=False, check=False)
                results.append({"component": comp, "command": cmd, "returncode": int(proc.returncode)})
                if proc.returncode != 0:
                    return results
        elif comp == "apk":
            if "command" in step:
                proc = run_fn(step["command"], shell=False, check=False)
                results.append({"component": comp, "returncode": int(proc.returncode)})
                if proc.returncode != 0:
                    return results
            else:
                adb_bin = which_fn("adb")
                if not adb_bin:
                    results.append({"component": comp, "returncode": 127, "error": "adb not found on PATH."})
                    return results
                with tempfile.TemporaryDirectory(prefix="chaos-vr-apk-") as tmp_dir:
                    actual_apk = apk_path
                    if actual_apk is not None:
                        if actual_apk.is_symlink() or not actual_apk.is_file():
                            results.append({"component": comp, "returncode": 2, "error": f"Invalid or symlink --apk-path: {actual_apk}"})
                            return results
                    else:
                        try:
                            dl = fetch_verified_release_asset(github_repo, release_tag, Path(tmp_dir), extension=".apk")
                        except (OSError, RuntimeError, ValueError, urllib.error.URLError) as exc:
                            results.append({"component": comp, "returncode": 1, "error": redact_auth_pii(str(exc))})
                            return results
                        actual_apk = Path(dl["asset_path"])
                    cmd = [adb_bin, "install", "-r", str(actual_apk)]
                    proc = run_fn(cmd, shell=False, check=False)
                    results.append({"component": comp, "command": cmd, "returncode": int(proc.returncode)})
                    if proc.returncode != 0:
                        return results
        elif comp == "ipa":
            xtool_bin = which_fn("xtool")
            if not xtool_bin:
                hint = (
                    "Run inside WSL2 with xtool installed (`usbipd attach --wsl`) on Windows."
                    if target_platform == "windows"
                    else "Install xtool from https://github.com/xtool-org/xtool/releases/latest first."
                )
                results.append({"component": comp, "returncode": 127, "error": f"xtool not found on PATH. {hint}"})
                return results
            with tempfile.TemporaryDirectory(prefix="chaos-vr-ipa-") as tmp_dir:
                actual_ipa = ipa_path
                if actual_ipa is not None:
                    if actual_ipa.is_symlink() or not actual_ipa.is_file():
                        results.append({"component": comp, "returncode": 2, "error": f"Invalid or symlink --ipa-path: {actual_ipa}"})
                        return results
                else:
                    try:
                        dl = fetch_verified_release_asset(github_repo, release_tag, Path(tmp_dir), extension=".ipa")
                    except (OSError, RuntimeError, ValueError, urllib.error.URLError) as exc:
                        results.append({"component": comp, "returncode": 1, "error": redact_auth_pii(str(exc))})
                        return results
                    actual_ipa = Path(dl["asset_path"])
                for raw_cmd in step["commands"]:
                    cmd = [
                        xtool_bin if idx == 0 and tok == "xtool" else (str(actual_ipa) if tok.startswith("<downloaded-") else tok)
                        for idx, tok in enumerate(raw_cmd)
                    ]
                    if len(cmd) >= 2 and cmd[1] == "devices":
                        try:
                            proc = run_fn(
                                cmd,
                                shell=False,
                                stdin=subprocess.DEVNULL,
                                capture_output=True,
                                text=True,
                                timeout=15,
                                check=False,
                            )
                            results.append({
                                "component": comp,
                                "command": cmd,
                                "returncode": int(proc.returncode),
                                "output": redact_auth_pii((proc.stdout or proc.stderr or "").strip()),
                            })
                        except (OSError, subprocess.SubprocessError) as exc:
                            results.append({
                                "component": comp,
                                "command": cmd,
                                "returncode": 1,
                                "output": redact_auth_pii(str(exc)),
                            })
                        continue
                    proc = run_fn(cmd, shell=False, check=False)
                    results.append({"component": comp, "command": cmd, "returncode": int(proc.returncode)})
                    if proc.returncode != 0:
                        return results
    return results


def parse_args(argv: list[str] | None = None) -> argparse.Namespace:
    ap = argparse.ArgumentParser(
        description="Cross-platform interactive Chaos VR Companion Baker + Android APK + iOS IPA setup."
    )
    ap.add_argument(
        "--mode",
        choices=("baker", "companion", "apk", "ipa", "baker-apk", "companion-apk", "all"),
        default=None,
        help="Target component(s) to set up.",
    )
    ap.add_argument(
        "--non-interactive",
        action="store_true",
        help="Never prompt on stdin (requires --mode unless --dry-run is set).",
    )
    ap.add_argument(
        "--dry-run",
        action="store_true",
        help="Inspect prerequisites and print exact commands without executing changes.",
    )
    ap.add_argument("--json", action="store_true", help="Emit JSON output.")
    ap.add_argument(
        "--platform",
        choices=("auto", "linux", "macos", "windows"),
        default="auto",
        help="Override detected OS platform (for diagnostics/testing).",
    )
    ap.add_argument("--repo-root", type=Path, default=REPO_ROOT)
    ap.add_argument("--build-apk-local", action="store_true", help="Build & sign APK locally instead of downloading release APK.")
    ap.add_argument("--seal-owner-companion", action="store_true", help="Pass --seal-owner-companion when --build-apk-local is set.")
    ap.add_argument("--dist-dir", type=Path, default=None)
    ap.add_argument("--apk-path", type=Path, default=None)
    ap.add_argument("--ipa-path", type=Path, default=None)
    ap.add_argument("--release-tag", default="latest")
    ap.add_argument("--github-repo", default=DEFAULT_GITHUB_REPO)
    return ap.parse_args(argv)


def main(
    argv: list[str] | None = None,
    *,
    input_fn: Callable[[str], str] = input,
    which_fn: Callable[[str], str | None] = shutil.which,
    run_fn: Callable[..., Any] = subprocess.run,
) -> int:
    args = parse_args(argv)
    target_platform, is_wsl = detect_platform(args.platform)

    mode = MENU_TO_MODE.get(args.mode, args.mode) if args.mode else None
    if mode is None:
        if args.non_interactive or not sys.stdin.isatty():
            if args.dry_run:
                mode = "all"
            else:
                print("[ERROR] --non-interactive requires --mode {baker,apk,ipa,baker-apk,all}", file=sys.stderr)
                return 2
        else:
            mode = _prompt_menu_choice(input_fn=input_fn, json_mode=bool(args.json))

    prereqs = detect_prerequisites(
        target_platform,
        is_wsl=is_wsl,
        which_fn=which_fn,
        run_fn=run_fn,
    )
    plan = build_execution_plan(
        mode,
        target_platform=target_platform,
        is_wsl=is_wsl,
        repo_root=args.repo_root.resolve(),
        apk_path=args.apk_path,
        ipa_path=args.ipa_path,
        build_apk_local=bool(args.build_apk_local),
        seal_owner_companion=bool(args.seal_owner_companion),
        dist_dir=args.dist_dir,
        release_tag=args.release_tag,
        github_repo=args.github_repo,
    )

    needed_buckets = (
        ["baker"]
        if mode == "baker"
        else ["apk"]
        if mode == "apk"
        else ["ipa"]
        if mode == "ipa"
        else ["baker", "apk"]
        if mode == "baker-apk"
        else ["baker", "apk", "ipa"]
    )
    active_guidance = {b: prereqs["guidance"][b] for b in needed_buckets if prereqs["guidance"][b]}

    report: dict[str, Any] = {
        "ok": True,
        "app_display_name": "Chaos VR",
        "mode": mode,
        "mode_label": MODE_LABELS[mode],
        "dry_run": bool(args.dry_run),
        "non_interactive": bool(args.non_interactive),
        "platform": target_platform,
        "is_wsl": is_wsl,
        "prerequisites": prereqs["checks"],
        "missing_guidance": active_guidance,
        "plan": plan,
    }

    if not args.dry_run:
        exec_results = _execute_plan(
            plan,
            target_platform=target_platform,
            apk_path=args.apk_path,
            ipa_path=args.ipa_path,
            release_tag=args.release_tag,
            github_repo=args.github_repo,
            which_fn=which_fn,
            run_fn=run_fn,
        )
        report["execution"] = exec_results
        report["ok"] = all(
            r.get("returncode", 1) == 0 or (len(r.get("command", [])) >= 2 and r["command"][1] == "devices")
            for r in exec_results
        )

    if args.json:
        print(json.dumps(report, indent=2, sort_keys=True))
    else:
        print(f"[Chaos VR] Mode: {report['mode_label']} | Platform: {target_platform}{' (WSL2)' if is_wsl else ''}")
        if active_guidance:
            print("\nMissing / Recommended Prerequisites:")
            for bucket, items in active_guidance.items():
                for item in items:
                    print(f"  - [{bucket}] {item}")
        print("\nExecution Plan:" if args.dry_run else "\nExecuted Steps:")
        for idx, step in enumerate(plan, start=1):
            print(f"  {idx}. {step['title']}")
            if "command" in step:
                print(f"     $ {' '.join(step['command'])}")
            for subcmd in step.get("commands", []):
                print(f"     $ {' '.join(subcmd)}")
            if "usb_note" in step:
                print(f"     Note: {step['usb_note']}")
        for res in report.get("execution", []):
            if res.get("returncode", 0) != 0 and not (len(res.get("command", [])) >= 2 and res["command"][1] == "devices"):
                err_msg = res.get("error") or f"exit code {res.get('returncode')}"
                print(f"[ERROR] [{res.get('component', 'setup')}] {err_msg}", file=sys.stderr)

    return 0 if report["ok"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
