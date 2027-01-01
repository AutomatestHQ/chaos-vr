#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Reproducible sealed release builder for Chaos VR APK + ROG Companion Baker zip (apk-delivery)."""
from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
import zipfile
from pathlib import Path
from typing import Iterable

ROOT = Path(__file__).resolve().parents[2]
OWNER_COMPANION_ASSET_REL = Path("app/src/main/assets/owner-companion.uri")
DEFAULT_COMPANION_TLS_DIR = Path.home() / ".config/chaos-vr/companion-tls"
DEFAULT_MIN_VERSION_CODE = 4
EXPECTED_PACKAGE_NAME = "org.automatest.chaosvr"
FIXED_ZIP_DATE = (2026, 1, 1, 0, 0, 0)
SKIP_PARTS = frozenset({"__pycache__", ".pytest_cache", ".mypy_cache", "dist", "build"})
_BADGING_PKG_RE = re.compile(r"\bname='([^']+)'")
_BADGING_VC_RE = re.compile(r"\bversionCode='(\d+)'")
_BADGING_VN_RE = re.compile(r"\bversionName='([^']+)'")
_SHA256_RE = re.compile(r"^[0-9a-f]{64}$")
_BARE_CALVER_RE = re.compile(r"^\d+\.\d{8}\.\d+$")
_UPLOAD_VER_RE = re.compile(r"^[0-9][0-9A-Za-z._-]*$")


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as fh:
        for chunk in iter(lambda: fh.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


def build_deterministic_baker_zip(
    baker_dir: Path,
    out_zip: Path,
    *,
    version: str | None = None,
    release_meta: dict[str, object] | None = None,
) -> Path:
    """Packs tools/rog-baker deterministically (sorted paths, fixed mtime, zero __pycache__/.pyc)."""
    import json

    out_zip.parent.mkdir(parents=True, exist_ok=True)
    files = sorted(
        p for p in baker_dir.rglob("*")
        if p.is_file()
        and not any(part in SKIP_PARTS or part.endswith(".egg-info") for part in p.relative_to(baker_dir).parts)
        and p.suffix.lower() not in (".pyc", ".pyo")
        and p.name != "RELEASE_META.json"
    )
    with zipfile.ZipFile(out_zip, "w", compression=zipfile.ZIP_DEFLATED) as zf:
        for f in files:
            rel = f.relative_to(baker_dir).as_posix()
            zi = zipfile.ZipInfo(rel, date_time=FIXED_ZIP_DATE)
            zi.compress_type = zipfile.ZIP_DEFLATED
            zi.external_attr = 0o644 << 16
            zf.writestr(zi, f.read_bytes())
        if release_meta or version:
            payload = dict(release_meta) if release_meta else {
                "schema_version": 1,
                "version": version,
                "built_utc": "2026-01-01T00:00:00Z",
            }
            meta_bytes = (json.dumps(payload, indent=2, sort_keys=True) + "\n").encode("utf-8")
            for meta_rel in ("RELEASE_META.json", "chaos_vr_baker/RELEASE_META.json"):
                zi = zipfile.ZipInfo(meta_rel, date_time=FIXED_ZIP_DATE)
                zi.compress_type = zipfile.ZIP_DEFLATED
                zi.external_attr = 0o644 << 16
                zf.writestr(zi, meta_bytes)
    return out_zip


def strip_idsig_files(dist_dir: Path) -> list[Path]:
    """Removes any apksigner *.idsig sidecars so rclone check --one-way passes cleanly."""
    removed: list[Path] = []
    for p in sorted(dist_dir.glob("*.idsig")):
        p.unlink()
        removed.append(p)
    return removed


def write_and_verify_sha256sums(dist_dir: Path, artifact_names: list[str]) -> Path:
    sums_path = dist_dir / "SHA256SUMS.txt"
    lines: list[str] = []
    expected: dict[str, str] = {}
    for name in sorted(artifact_names):
        fp = dist_dir / name
        if not fp.is_file():
            raise FileNotFoundError(f"missing release artifact: {fp}")
        digest = sha256_file(fp)
        expected[name] = digest
        lines.append(f"{digest}  {name}")
    sums_path.write_text("\n".join(lines) + "\n", encoding="utf-8")

    # Verify round-trip readback immediately.
    for line in sums_path.read_text(encoding="utf-8").splitlines():
        if not line.strip():
            continue
        recorded_sha, recorded_name = line.split("  ", 1)
        actual = sha256_file(dist_dir / recorded_name)
        if actual != recorded_sha:
            raise RuntimeError(f"SHA-256 mismatch for {recorded_name}: {actual} != {recorded_sha}")
    leftover = list(dist_dir.glob("*.idsig"))
    if leftover:
        raise RuntimeError(f"unexpected .idsig sidecar(s) remain in {dist_dir}: {leftover}")
    return sums_path


def verify_apk_contents(apk_path: Path, *, require_owner_companion: bool = False) -> None:
    with zipfile.ZipFile(apk_path, "r") as zf:
        names = set(zf.namelist())
    required = {"lib/arm64-v8a/libchaosvr.so", "assets/cas/cas_manifest.json"}
    if require_owner_companion:
        required.add("assets/owner-companion.uri")
    missing = sorted(required - names)
    if missing:
        raise RuntimeError(f"APK missing required entries: {missing}")
    if not require_owner_companion and "assets/owner-companion.uri" in names:
        raise RuntimeError("public APK must not contain assets/owner-companion.uri")


def _build_tools_sort_key(dirname: str) -> tuple[tuple[int, ...], int, str, tuple[int, ...], str]:
    base, sep, suffix = dirname.partition("-")
    raw_parts = base.split(".")
    if not base or not all(p.isdigit() for p in raw_parts):
        return ((), 0, "", (), dirname)
    parts = tuple(int(p) for p in raw_parts)
    is_stable = 1 if not sep else 0
    label = "".join(ch for ch in suffix.lower() if ch.isalpha())
    digits = "".join(ch if ch.isdigit() else " " for ch in suffix).split()
    suffix_nums = tuple(int(d) for d in digits)
    return (parts, is_stable, label, suffix_nums, dirname)


def _is_executable_tool(path: Path) -> bool:
    return path.is_file() and os.access(path, os.X_OK)


def _javac_binary_for_home(jdk_home: Path) -> Path:
    name = "javac.exe" if os.name == "nt" else "javac"
    return jdk_home / "bin" / name


def _is_valid_jdk_home(jdk_home: Path) -> bool:
    return jdk_home.is_dir() and _is_executable_tool(_javac_binary_for_home(jdk_home))


def find_valid_jdk() -> Path:
    """Locate a full JDK containing executable bin/javac (rejects JRE-only JAVA_HOME)."""
    rejected_env: str | None = None
    env_java_home = (os.environ.get("JAVA_HOME") or "").strip()
    if env_java_home:
        env_path = Path(env_java_home).expanduser()
        if _is_valid_jdk_home(env_path):
            return env_path
        rejected_env = env_java_home

    home = Path.home()
    candidates: list[Path] = [
        home / ".jdks" / "temurin-21",
        home / ".jdks" / "temurin-17",
        Path("/usr/lib/jvm/temurin-21-jdk-amd64"),
        Path("/usr/lib/jvm/java-21-openjdk-amd64"),
        Path("/usr/lib/jvm/java-17-openjdk-amd64"),
    ]
    jdks_dir = home / ".jdks"
    if jdks_dir.is_dir():
        for entry in sorted(jdks_dir.iterdir(), reverse=True):
            if entry.is_dir() and entry not in candidates:
                candidates.append(entry)

    seen: set[Path] = set()
    for cand in candidates:
        if cand in seen:
            continue
        seen.add(cand)
        if _is_valid_jdk_home(cand):
            return cand

    which_javac = shutil.which("javac")
    if which_javac:
        resolved_home = Path(which_javac).resolve().parent.parent
        if _is_valid_jdk_home(resolved_home):
            return resolved_home

    detail = f" (JAVA_HOME={rejected_env!r} lacks executable bin/javac)" if rejected_env else ""
    raise FileNotFoundError(
        f"cannot locate full JDK with executable bin/javac{detail}; "
        "install JDK 21 (e.g. ~/.jdks/temurin-21) or set JAVA_HOME to a JDK"
    )


def build_gradle_env(jdk_home: Path) -> dict[str, str]:
    """Return environment dict with JAVA_HOME, JDK bin on PATH, and ANDROID_HOME fallback."""
    env = dict(os.environ)
    env["JAVA_HOME"] = str(jdk_home)
    jdk_bin = str(jdk_home / "bin")
    existing_path = env.get("PATH", "")
    env["PATH"] = f"{jdk_bin}{os.pathsep}{existing_path}" if existing_path else jdk_bin
    if not env.get("ANDROID_HOME") and not env.get("ANDROID_SDK_ROOT"):
        default_sdk = Path.home() / "Android" / "Sdk"
        if default_sdk.is_dir():
            env["ANDROID_HOME"] = str(default_sdk)
    return env


def _sdk_root_candidates() -> list[Path]:
    env_roots = [
        raw.strip()
        for raw in (os.environ.get("ANDROID_HOME"), os.environ.get("ANDROID_SDK_ROOT"))
        if raw and raw.strip()
    ]
    raw_roots = env_roots if env_roots else [str(Path.home() / "Android/Sdk")]
    roots: list[Path] = []
    seen: set[Path] = set()
    for raw in raw_roots:
        p = Path(raw)
        if p not in seen:
            seen.add(p)
            roots.append(p)
    return roots


def _find_build_tool(name: str) -> Path:
    for sdk_root in _sdk_root_candidates():
        preferred = sdk_root / "build-tools" / "35.0.0" / name
        if _is_executable_tool(preferred):
            return preferred
        build_tools_root = sdk_root / "build-tools"
        if build_tools_root.is_dir():
            candidates = sorted(
                (d for d in build_tools_root.iterdir() if d.is_dir()),
                key=lambda d: _build_tools_sort_key(d.name),
                reverse=True,
            )
            for ver_dir in candidates:
                tool = ver_dir / name
                if _is_executable_tool(tool):
                    return tool
    found = shutil.which(name)
    if found:
        return Path(found)
    raise FileNotFoundError(f"cannot locate Android build tool: {name}")


def _parse_apksigner_sha256(output: str) -> str:
    for line in output.splitlines():
        if "certificate SHA-256 digest:" in line:
            return line.split(":", 1)[1].strip().lower()
    raise RuntimeError("could not parse certificate SHA-256 digest from apksigner output")


def parse_aapt2_badging(output: str) -> tuple[str, int]:
    """Extract (versionName, versionCode) from `aapt2 dump badging <apk>` output."""
    _, version_name, version_code = _parse_aapt2_badging_full(output)
    return version_name, version_code


def _parse_aapt2_badging_full(output: str) -> tuple[str, str, int]:
    for line in output.splitlines():
        if not line.startswith("package:"):
            continue
        m_pkg = _BADGING_PKG_RE.search(line)
        m_vc = _BADGING_VC_RE.search(line)
        m_vn = _BADGING_VN_RE.search(line)
        if not m_pkg or not m_vc or not m_vn:
            raise RuntimeError("aapt2 badging package line missing name, versionCode, or versionName")
        return m_pkg.group(1), m_vn.group(1), int(m_vc.group(1))
    raise RuntimeError("could not find package line in aapt2 dump badging output")


def verify_apk_badging(
    apk_path: Path,
    expected_version_name: str,
    expected_version_code: int,
    *,
    baseline_version_code: int = DEFAULT_MIN_VERSION_CODE,
    expected_package_name: str = EXPECTED_PACKAGE_NAME,
    aapt2_bin: Path | None = None,
) -> tuple[str, int]:
    """Assert sealed APK reports expected CalVer versionName and strictly increasing versionCode."""
    sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "tools" / "rog-baker"))
    from chaos_vr_baker.version_resolver import parse_commit_version, version_to_android_code

    if isinstance(baseline_version_code, bool) or baseline_version_code < 0:
        raise ValueError(f"invalid baseline_version_code: {baseline_version_code!r}")
    if not _BARE_CALVER_RE.fullmatch(expected_version_name):
        raise ValueError(f"expected_version_name must be bare CalVer <MAJOR>.<YYYYMMDD>.<INDEX>: {expected_version_name!r}")
    parse_commit_version(expected_version_name)
    derived_code = version_to_android_code(expected_version_name)
    if isinstance(expected_version_code, bool) or expected_version_code != derived_code:
        raise RuntimeError(
            f"expected versionCode {expected_version_code} does not match CalVer {expected_version_name} -> {derived_code}"
        )
    if expected_version_code <= baseline_version_code:
        raise RuntimeError(
            f"APK versionCode downgrade/stagnation blocked: "
            f"expected={expected_version_code} must be > baseline={baseline_version_code}"
        )
    tool = aapt2_bin if aapt2_bin is not None else _find_build_tool("aapt2")
    proc = subprocess.run(
        [str(tool), "dump", "badging", str(apk_path)],
        capture_output=True,
        text=True,
        check=False,
        timeout=30,
    )
    if proc.returncode != 0:
        err_tail = (proc.stderr or proc.stdout or "").strip().replace("\n", " ")[:240]
        raise RuntimeError(f"aapt2 dump badging failed (rc={proc.returncode}): {err_tail}")
    actual_pkg, actual_name, actual_code = _parse_aapt2_badging_full(proc.stdout)
    if actual_pkg != expected_package_name:
        raise RuntimeError(
            f"APK package name mismatch: aapt2={actual_pkg!r} != expected={expected_package_name!r}"
        )
    if not _BARE_CALVER_RE.fullmatch(actual_name):
        raise RuntimeError(
            f"APK versionName must be bare CalVer <MAJOR>.<YYYYMMDD>.<INDEX>: aapt2={actual_name!r}"
        )
    parse_commit_version(actual_name)
    if actual_name != expected_version_name:
        raise RuntimeError(
            f"APK versionName mismatch: aapt2={actual_name!r} != expected={expected_version_name!r}"
        )
    if actual_code != expected_version_code or actual_code != version_to_android_code(actual_name):
        raise RuntimeError(
            f"APK versionCode mismatch: aapt2={actual_code} != expected={expected_version_code}"
        )
    if actual_code <= baseline_version_code:
        raise RuntimeError(
            f"APK versionCode downgrade/stagnation blocked: aapt2={actual_code} <= baseline={baseline_version_code}"
        )
    return actual_name, actual_code


def compute_fresh_upload_names(
    version_str: str,
    apk_sha256: str,
    zip_sha256: str | None = None,
    *,
    short_len: int = 8,
) -> dict[str, str]:
    """Build digest-suffixed Drive-cache-safe release upload filenames."""
    clean_ver = version_str.strip().removeprefix("v")
    if not _UPLOAD_VER_RE.fullmatch(clean_ver) or ".." in clean_ver:
        raise ValueError(f"invalid version for upload naming: {version_str!r}")
    clean_apk_sha = apk_sha256.strip().lower()
    if not _SHA256_RE.fullmatch(clean_apk_sha):
        raise ValueError("apk_sha256 must be 64 lowercase hex characters")
    if short_len < 6 or short_len > 64:
        raise ValueError("short_len must be in 6..64")
    names = {
        "fresh_upload_apk_name": f"chaos-vr-v{clean_ver}-{clean_apk_sha[:short_len]}.apk",
    }
    if zip_sha256 is not None:
        clean_zip_sha = zip_sha256.strip().lower()
        if not _SHA256_RE.fullmatch(clean_zip_sha):
            raise ValueError("zip_sha256 must be 64 lowercase hex characters")
        names["fresh_upload_zip_name"] = f"chaos-vr-rog-baker-v{clean_ver}-{clean_zip_sha[:short_len]}.zip"
    return names


def verify_drive_upload_collision(candidate_name: str, existing_names: Iterable[str]) -> None:
    """Fail closed if a fresh-upload filename collides with any previously uploaded Drive filename."""
    norm_cand = candidate_name.strip().lower()
    if not norm_cand:
        raise ValueError("candidate_name must be non-empty")
    existing_lower = {name.strip().lower() for name in existing_names if name and name.strip()}
    if norm_cand in existing_lower:
        raise RuntimeError(
            f"Drive-cache filename collision detected for {candidate_name!r}; rebuild or bump version"
        )


def _load_known_drive_names(path: Path) -> list[str]:
    flags = os.O_RDONLY | getattr(os, "O_NOFOLLOW", 0)
    try:
        fd = os.open(str(path), flags)
    except OSError as exc:
        if path.is_symlink():
            raise ValueError(f"known-drive-names symlink rejected: {path}") from exc
        raise FileNotFoundError(f"known-drive-names file not found: {path}") from exc
    with os.fdopen(fd, "r", encoding="utf-8") as fh:
        text = fh.read()
    stripped = text.strip()
    if not stripped:
        return []
    if stripped.startswith("["):
        data = json.loads(stripped)
        if not isinstance(data, list):
            raise ValueError("known-drive-names JSON must be a list")
        out_list: list[str] = []
        for entry in data:
            if isinstance(entry, str):
                out_list.append(entry)
            elif isinstance(entry, dict):
                raw_name = entry.get("Name")
                raw_path = entry.get("Path")
                if isinstance(raw_name, str) and raw_name.strip():
                    out_list.append(raw_name.strip())
                elif isinstance(raw_path, str) and raw_path.strip():
                    out_list.append(Path(raw_path.strip()).name)
                else:
                    raise ValueError("known-drive-names JSON list items must be strings or rclone lsjson objects")
            else:
                raise ValueError("known-drive-names JSON list items must be strings or rclone lsjson objects")
        return out_list
    if stripped.startswith("{"):
        data = json.loads(stripped)
        if not isinstance(data, dict):
            raise ValueError("known-drive-names JSON must be an object or list")
        recognized_keys = ("fresh_upload_apk_name", "fresh_upload_zip_name", "names", "files")
        matched = [k for k in recognized_keys if k in data]
        if not matched:
            raise ValueError("known-drive-names JSON object has no recognized filename keys")
        out: list[str] = []
        for k in matched:
            v = data[k]
            if isinstance(v, str):
                out.append(v)
            elif isinstance(v, list):
                if not all(isinstance(item, str) for item in v):
                    raise ValueError(f"known-drive-names field {k!r} must contain only strings")
                out.extend(v)
            else:
                raise ValueError(f"known-drive-names field {k!r} must be a string or list of strings")
        return out
    return [line.strip() for line in text.splitlines() if line.strip() and not line.strip().startswith("#")]


def stage_owner_companion_asset(
    repo_root: Path,
    tls_dir: Path,
    *,
    host: str | None = None,
    port: int = 8765,
    relay_url: str | None = None,
) -> tuple[Path, list[Path]]:
    """Write a temporary 0600 owner-companion.uri asset for local sealed APK builds."""
    if isinstance(port, bool) or not (1 <= int(port) <= 65535):
        raise ValueError(f"invalid --companion-port: {port}")
    cdir = tls_dir.expanduser().resolve()
    pin_path = cdir / "spki.sha256"
    token_path = cdir / "token.hex"
    if not pin_path.is_file() or not token_path.is_file():
        raise FileNotFoundError(f"missing companion TLS pairing files in {cdir}")
    pin_hex = pin_path.read_text(encoding="utf-8").strip().lower()
    if len(pin_hex) != 64 or not all(ch in "0123456789abcdef" for ch in pin_hex):
        raise ValueError("companion spki.sha256 must contain 64 lowercase hex characters")
    token = token_path.read_text(encoding="utf-8").strip()
    if len(token) < 16:
        raise ValueError("companion token.hex must be at least 16 characters")

    sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "tools" / "rog-baker"))
    from chaos_vr_baker.companion_server import (
        build_pairing_uri,
        detect_local_lan_ips,
        read_tunnel_state,
        validate_relay_url,
        validate_tunnel_url,
    )

    clean_relay = ""
    if relay_url is not None:
        clean_relay = validate_relay_url(relay_url)

    eff_host = (host or "").strip()
    if not eff_host:
        lan_ips = detect_local_lan_ips()
        eff_host = lan_ips[0] if lan_ips else "127.0.0.1"
    saved = read_tunnel_state(cdir)
    raw_tunnel = str(saved.get("tunnel_url", "")).strip()
    tunnel_url = ""
    if raw_tunnel:
        try:
            tunnel_url = validate_tunnel_url(raw_tunnel)
        except ValueError:
            tunnel_url = ""

    uri = build_pairing_uri(
        eff_host,
        int(port),
        pin_hex,
        token,
        tunnel_url=tunnel_url,
        relay_url=clean_relay,
    )
    asset_path = repo_root / OWNER_COMPANION_ASSET_REL
    created_dirs: list[Path] = []
    cur = asset_path.parent
    while not cur.exists() and cur != repo_root:
        created_dirs.append(cur)
        cur = cur.parent
    asset_path.parent.mkdir(parents=True, exist_ok=True)
    if os.path.lexists(asset_path):
        if asset_path.is_dir() and not asset_path.is_symlink():
            raise IsADirectoryError(f"unexpected directory at {asset_path}")
        asset_path.unlink()
    flags = os.O_WRONLY | os.O_CREAT | os.O_EXCL | getattr(os, "O_NOFOLLOW", 0)
    fd: int | None = None
    fd_owned = False
    try:
        fd = os.open(str(asset_path), flags, 0o600)
        os.fchmod(fd, 0o600)
        with os.fdopen(fd, "wb") as fh:
            fd_owned = True
            fh.write((uri + "\n").encode("utf-8"))
            fh.flush()
            os.fsync(fh.fileno())
    except BaseException:
        if fd is not None and not fd_owned:
            try:
                os.close(fd)
            except OSError:
                pass
        asset_path.unlink(missing_ok=True)
        for d in created_dirs:
            try:
                d.rmdir()
            except OSError:
                break
        raise
    return asset_path, created_dirs


def _cleanup_owner_companion_asset(asset_path: Path | None, created_dirs: list[Path]) -> None:
    if asset_path is not None:
        asset_path.unlink(missing_ok=True)
    for d in created_dirs:
        try:
            d.rmdir()
        except OSError:
            break


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Build & seal Chaos VR release APK + ROG Baker zip")
    parser.add_argument("--version", default=None, help="Override commit-derived CalVer 1.<YYYYMMDD>.<INDEX>")
    parser.add_argument("--dist-dir", type=Path, default=ROOT / "dist")
    parser.add_argument("--skip-gradle", action="store_true")
    parser.add_argument("--seal-owner-companion", action="store_true", help="Bundle temporary 0600 owner-companion.uri into the release APK")
    parser.add_argument("--companion-tls-dir", type=Path, default=DEFAULT_COMPANION_TLS_DIR, help="Directory containing spki.sha256 and token.hex")
    parser.add_argument("--companion-host", default=None, help="LAN host/IP for sealed owner pairing URI")
    parser.add_argument("--companion-port", type=int, default=8765, help="Companion TLS port for sealed owner pairing URI")
    parser.add_argument("--companion-relay-url", default=None, help="Custom HTTPS-only CVRB1 beacon relay origin to seal into owner-companion.uri")
    parser.add_argument(
        "--baseline-version-code",
        type=int,
        default=DEFAULT_MIN_VERSION_CODE,
        help=f"Strict lower bound for sealed APK versionCode (default: {DEFAULT_MIN_VERSION_CODE})",
    )
    parser.add_argument(
        "--known-drive-names",
        type=Path,
        default=None,
        help="Optional newline or JSON file listing previously uploaded Drive filenames to prevent cache collisions",
    )
    parser.add_argument(
        "--preflight-only",
        action="store_true",
        help="Validate CalVer, javac-capable JDK, Android build-tools, and signing files without building",
    )
    parser.add_argument(
        "--skip-signing-check",
        action="store_true",
        help="With --preflight-only, report signing presence without failing if owner keystore files are absent",
    )
    parser.add_argument(
        "--json",
        action="store_true",
        help="Emit machine-readable JSON output for --preflight-only",
    )
    args = parser.parse_args(argv)

    sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "tools" / "rog-baker"))
    from chaos_vr_baker.companion_server import validate_relay_url
    from chaos_vr_baker.version_resolver import derive_from_git, parse_commit_version, version_to_android_code
    clean_relay: str | None = None
    if args.companion_relay_url is not None:
        if not args.seal_owner_companion:
            print("[RELEASE-FAIL] --companion-relay-url requires --seal-owner-companion", file=sys.stderr)
            return 2
        try:
            clean_relay = validate_relay_url(args.companion_relay_url)
        except ValueError as exc:
            print(f"[RELEASE-FAIL] invalid --companion-relay-url: {exc}", file=sys.stderr)
            return 2

    if args.version is not None:
        version_str = args.version.strip().removeprefix("v")
        if not _BARE_CALVER_RE.fullmatch(version_str):
            print(
                f"[RELEASE-FAIL] invalid CalVer --version (expected [v]<MAJOR>.<YYYYMMDD>.<INDEX>): {args.version!r}",
                file=sys.stderr,
            )
            return 2
        try:
            parse_commit_version(version_str)
            version_code = version_to_android_code(version_str)
        except ValueError as exc:
            print(f"[RELEASE-FAIL] invalid CalVer --version: {exc}", file=sys.stderr)
            return 2
        release_meta = {"schema_version": 1, "version": version_str, "android_version_code": version_code}
    else:
        release_meta = derive_from_git(ROOT, major=1)
        version_str = str(release_meta["version"])
        version_code = int(release_meta["android_version_code"])

    if args.baseline_version_code < 0 or version_code <= args.baseline_version_code:
        print(
            f"[RELEASE-FAIL] versionCode {version_code} must be strictly greater than baseline {args.baseline_version_code}",
            file=sys.stderr,
        )
        return 2

    known_drive_names: list[str] | None = None
    if args.known_drive_names is not None:
        try:
            known_drive_names = _load_known_drive_names(args.known_drive_names)
        except (OSError, ValueError) as exc:
            print(f"[RELEASE-FAIL] invalid --known-drive-names: {exc}", file=sys.stderr)
            return 2

    if args.seal_owner_companion and args.skip_gradle:
        print("[RELEASE-FAIL] --seal-owner-companion cannot be combined with --skip-gradle", file=sys.stderr)
        return 2
    existing_asset = ROOT / OWNER_COMPANION_ASSET_REL
    if not args.seal_owner_companion and os.path.lexists(existing_asset):
        print(f"[RELEASE-FAIL] leftover owner pairing asset blocks public build: {existing_asset}", file=sys.stderr)
        return 2

    secrets_dir = Path.home() / ".config/chaos-vr/.secrets"
    p12_path = Path(os.environ.get("SIGNING_P12_PATH", str(secrets_dir / "chaos-vr-release.p12")))
    pass_file = Path(os.environ.get("SIGNING_PASS_FILE", str(secrets_dir / "chaos-vr-release.pass")))
    fp_file = Path(os.environ.get("SIGNING_FP_FILE", str(secrets_dir / "chaos-vr-release.sha256")))

    if args.preflight_only:
        try:
            jdk_home = find_valid_jdk()
            zipalign = _find_build_tool("zipalign")
            apksigner = _find_build_tool("apksigner")
            aapt2 = _find_build_tool("aapt2")
        except FileNotFoundError as exc:
            if args.json:
                print(json.dumps({"ok": False, "error": str(exc)}, indent=2, sort_keys=True))
            else:
                print(f"[RELEASE-FAIL] preflight failed: {exc}", file=sys.stderr)
            return 2
        missing_signing = [
            str(req)
            for req in (p12_path, pass_file, fp_file)
            if req.is_symlink() or not req.is_file() or not os.access(req, os.R_OK)
        ]
        if missing_signing and not args.skip_signing_check:
            msg = f"missing or unreadable external signing file(s): {', '.join(missing_signing)}"
            if args.json:
                print(json.dumps({"ok": False, "error": msg}, indent=2, sort_keys=True))
            else:
                print(f"[RELEASE-FAIL] {msg}", file=sys.stderr)
            return 2
        report = {
            "ok": True,
            "version": version_str,
            "version_code": version_code,
            "commit_sha": str(release_meta.get("commit_sha", "")),
            "jdk_home": str(jdk_home),
            "javac": str(_javac_binary_for_home(jdk_home)),
            "aapt2": str(aapt2),
            "zipalign": str(zipalign),
            "apksigner": str(apksigner),
            "signing_configured": len(missing_signing) == 0,
        }
        if args.json:
            print(json.dumps(report, indent=2, sort_keys=True))
        else:
            print(
                f"PASS: Release preflight v{version_str} (versionCode={version_code}) "
                f"JDK={jdk_home} signing_configured={report['signing_configured']}"
            )
        return 0

    for req in (p12_path, pass_file, fp_file):
        if req.is_symlink() or not req.is_file() or not os.access(req, os.R_OK):
            print(f"[RELEASE-FAIL] missing external signing file: {req}", file=sys.stderr)
            return 2

    jdk_home: Path | None = None
    if not args.skip_gradle:
        try:
            jdk_home = find_valid_jdk()
        except FileNotFoundError as exc:
            print(f"[RELEASE-FAIL] {exc}", file=sys.stderr)
            return 2

    dist_dir = args.dist_dir.resolve()
    if dist_dir.exists():
        for old in list(dist_dir.glob("*.apk")) + list(dist_dir.glob("*.zip")) + list(dist_dir.glob("*.idsig")):
            old.unlink()
    dist_dir.mkdir(parents=True, exist_ok=True)

    apk_name = f"chaos-vr-v{version_str}.apk"
    zip_name = f"chaos-vr-rog-baker-v{version_str}.zip"
    unsigned_apk = ROOT / "app/build/outputs/apk/release/app-release-unsigned.apk"
    aligned_apk = dist_dir / f".aligned-{apk_name}"
    signed_apk = dist_dir / apk_name

    sealed_asset: Path | None = None
    created_asset_dirs: list[Path] = []
    try:
        if args.seal_owner_companion:
            sealed_asset, created_asset_dirs = stage_owner_companion_asset(
                ROOT,
                args.companion_tls_dir,
                host=args.companion_host,
                port=args.companion_port,
                relay_url=clean_relay,
            )
        if not args.skip_gradle:
            assert jdk_home is not None
            subprocess.run(
                [
                    "./gradlew",
                    "--no-daemon",
                    "--max-workers=2",
                    f"-PchaosVrVersionName={version_str}",
                    f"-PchaosVrVersionCode={version_code}",
                    ":app:assembleRelease",
                ],
                cwd=ROOT,
                env=build_gradle_env(jdk_home),
                check=True,
            )
    finally:
        _cleanup_owner_companion_asset(sealed_asset, created_asset_dirs)
    if not unsigned_apk.is_file():
        print(f"[RELEASE-FAIL] missing unsigned APK: {unsigned_apk}", file=sys.stderr)
        return 2

    zipalign = _find_build_tool("zipalign")
    apksigner = _find_build_tool("apksigner")
    subprocess.run([str(zipalign), "-p", "-f", "-v", "4", str(unsigned_apk), str(aligned_apk)], check=True)
    subprocess.run(
        [
            str(apksigner), "sign",
            "--ks", str(p12_path),
            "--ks-type", "PKCS12",
            "--ks-pass", f"file:{pass_file}",
            "--v1-signing-enabled", "true",
            "--v2-signing-enabled", "true",
            "--v3-signing-enabled", "true",
            "--out", str(signed_apk),
            str(aligned_apk),
        ],
        check=True,
    )
    aligned_apk.unlink(missing_ok=True)
    strip_idsig_files(dist_dir)

    verify_proc = subprocess.run(
        [str(apksigner), "verify", "--min-sdk-version", "24", "--print-certs", str(signed_apk)],
        capture_output=True,
        text=True,
        check=True,
    )
    actual_fp = _parse_apksigner_sha256(verify_proc.stdout)
    expected_fp = fp_file.read_text(encoding="utf-8").strip().lower().split()[0]
    if actual_fp != expected_fp:
        print(f"[RELEASE-FAIL] cert SHA-256 mismatch: {actual_fp} != {expected_fp}", file=sys.stderr)
        return 3

    verify_apk_contents(signed_apk, require_owner_companion=args.seal_owner_companion)
    verify_apk_badging(
        signed_apk,
        version_str,
        version_code,
        baseline_version_code=args.baseline_version_code,
    )
    subprocess.run(
        [sys.executable, str(ROOT / "scripts/ci/check_lgpl_ffmpeg_audit.py"), "--apk", str(signed_apk)],
        check=True,
    )

    baker_zip = build_deterministic_baker_zip(
        ROOT / "tools/rog-baker",
        dist_dir / zip_name,
        version=version_str,
        release_meta=release_meta,
    )
    fresh_names = compute_fresh_upload_names(
        version_str,
        sha256_file(signed_apk),
        sha256_file(baker_zip),
    )
    if known_drive_names is not None:
        try:
            verify_drive_upload_collision(fresh_names["fresh_upload_apk_name"], known_drive_names)
            verify_drive_upload_collision(fresh_names["fresh_upload_zip_name"], known_drive_names)
        except (RuntimeError, ValueError) as exc:
            print(f"[RELEASE-FAIL] {exc}", file=sys.stderr)
            return 3
    out_meta = dict(release_meta)
    out_meta.update(fresh_names)
    (dist_dir / "RELEASE_META.json").write_text(json.dumps(out_meta, indent=2, sort_keys=True) + "\n", encoding="utf-8")
    sums_path = write_and_verify_sha256sums(dist_dir, [apk_name, zip_name, "RELEASE_META.json"])
    print(f"PASS: Sealed release v{version_str} (versionCode={version_code}) ready in {dist_dir}")
    print(f"CERT_SHA256={actual_fp}")
    print(f"FRESH_UPLOAD_APK={fresh_names['fresh_upload_apk_name']}")
    print(f"FRESH_UPLOAD_ZIP={fresh_names['fresh_upload_zip_name']}")
    print(sums_path.read_text(encoding="utf-8").strip())
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
