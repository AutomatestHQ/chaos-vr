#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Universal Chaos VR release contract CLI (D25-A: preflight, build-sealed, verify, publish-drive, upgrade-local)."""
from __future__ import annotations

import argparse
import contextlib
import errno
import hashlib
import http.client
import json
import os
import pwd
import re
import secrets
import shutil
import ssl
import stat
import subprocess
import sys
import tempfile
import urllib.error
import urllib.parse
import urllib.request
import zipfile
from pathlib import Path
from typing import Any

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tools" / "rog-baker"))
sys.path.insert(0, str(ROOT / "scripts" / "release"))

import build_v1_release  # noqa: E402
import verify_release_artifacts  # noqa: E402
from chaos_vr_baker import version_resolver  # noqa: E402

DEFAULT_DRIVE_REMOTE = "gdrive:chaos-vr"
DEFAULT_ARCHIVE_SUBDIR = "archived-superseded"
DEFAULT_OPT_DIR = Path.home() / ".local" / "opt"
DEFAULT_SERVICE_NAME = "chaos-vr-companion.service"

_O_NOFOLLOW = getattr(os, "O_NOFOLLOW", 0)
_O_DIRECTORY = getattr(os, "O_DIRECTORY", 0)
_MAX_TLS_TEXT_BYTES = 64 * 1024
_VERSION_IN_NAME_RE = re.compile(r"-v(\d+\.\d{8}\.\d+)(?:-[^.]+)?\.(?:apk|zip)$", re.IGNORECASE)
_LEGACY_VERSION_DIR_RE = re.compile(r"^v\d+\.\d{8}\.\d+$")
_FLAT_REMOTE_VERSION_TAIL_RE = re.compile(r"/v\d+\.\d{8}\.\d+/?$")
_SAFE_SUBDIR_RE = re.compile(r"^[A-Za-z0-9._-]+$")
_SERVICE_NAME_RE = re.compile(r"^[A-Za-z0-9@._:-]+$")
_MANAGED_DRIVE_ASSET_RE = re.compile(r"^chaos-vr(?:-rog-baker)?-v\d+\.\d{8}\.\d+[^/\\]*\.(?:apk|zip)$")


def _emit(payload: dict[str, Any], *, as_json: bool, summary: str) -> None:
    if as_json:
        print(json.dumps(payload, indent=2, sort_keys=True))
    else:
        print(summary)


def _read_json_nofollow(path: Path) -> dict[str, Any]:
    fd = os.open(str(path), os.O_RDONLY | _O_NOFOLLOW)
    try:
        st = os.fstat(fd)
        if not stat.S_ISREG(st.st_mode):
            raise ValueError(f"Refusing non-regular JSON file: {path}")
        with os.fdopen(fd, "r", encoding="utf-8") as fh:
            fd = -1
            data = json.load(fh)
    finally:
        if fd >= 0:
            os.close(fd)
    if not isinstance(data, dict):
        raise ValueError(f"Expected JSON object in {path}")
    return data


def _is_git_shallow(repo_root: Path) -> bool:
    proc = subprocess.run(
        ["git", "-C", str(repo_root), "rev-parse", "--is-shallow-repository"],
        capture_output=True,
        text=True,
        check=False,
        timeout=15,
    )
    if proc.returncode != 0:
        raise RuntimeError(f"git rev-parse failed in {repo_root}: {(proc.stderr or proc.stdout).strip()}")
    return proc.stdout.strip().lower() == "true"


def _signing_paths() -> tuple[Path, Path, Path]:
    secrets_dir = Path.home() / ".config" / "chaos-vr" / ".secrets"
    return (
        Path(os.environ.get("SIGNING_P12_PATH", str(secrets_dir / "chaos-vr-release.p12"))),
        Path(os.environ.get("SIGNING_PASS_FILE", str(secrets_dir / "chaos-vr-release.pass"))),
        Path(os.environ.get("SIGNING_FP_FILE", str(secrets_dir / "chaos-vr-release.sha256"))),
    )


def _check_signing_files_readable() -> list[str]:
    missing: list[str] = []
    for req in _signing_paths():
        if req.is_symlink() or not req.is_file() or not os.access(req, os.R_OK):
            missing.append(str(req))
    return missing


def _check_signing_files_mode() -> list[str]:
    """Verify owner signing files have strict 0600/0400 permissions on POSIX (no group/other/exec bits)."""
    if os.name != "posix":
        return []
    insecure: list[str] = []
    uid = os.getuid()
    for req in _signing_paths():
        try:
            st = os.lstat(req)
        except OSError:
            continue
        if not stat.S_ISREG(st.st_mode):
            continue
        mode = stat.S_IMODE(st.st_mode)
        if st.st_uid != uid or mode not in (0o600, 0o400):
            insecure.append(f"{req} (mode={oct(mode)}, uid={st.st_uid})")
    return insecure


def run_preflight(
    repo_root: Path = ROOT,
    *,
    version: str | None = None,
    baseline_version_code: int = build_v1_release.DEFAULT_MIN_VERSION_CODE,
    skip_signing_check: bool = False,
) -> dict[str, Any]:
    """Validate JDK (javac), Android build-tools, non-shallow git, CalVer, and signing readability."""
    if version is not None:
        clean_ver = version.strip().removeprefix("v")
        if not build_v1_release._BARE_CALVER_RE.fullmatch(clean_ver):
            raise ValueError(f"Invalid CalVer --version: {version!r}")
        version_resolver.parse_commit_version(clean_ver)
        version_code = version_resolver.version_to_android_code(clean_ver)
        commit_sha = ""
        shallow = False
    else:
        shallow = _is_git_shallow(repo_root)
        if shallow:
            raise RuntimeError("Shallow git clone rejected for CalVer derivation; fetch full history or pass --version")
        meta = version_resolver.derive_from_git(repo_root, major=version_resolver.MAJOR)
        clean_ver = str(meta["version"])
        version_code = int(meta["android_version_code"])
        commit_sha = str(meta.get("commit_sha", ""))

    if isinstance(baseline_version_code, bool) or baseline_version_code < 0:
        raise ValueError(f"Invalid baseline_version_code: {baseline_version_code!r}")
    if version_code <= baseline_version_code:
        raise RuntimeError(
            f"Derived versionCode {version_code} must be strictly greater than baseline {baseline_version_code}"
        )

    jdk_home = build_v1_release.find_valid_jdk()
    aapt2 = build_v1_release._find_build_tool("aapt2")
    zipalign = build_v1_release._find_build_tool("zipalign")
    apksigner = build_v1_release._find_build_tool("apksigner")

    missing_signing = _check_signing_files_readable()
    insecure_signing = _check_signing_files_mode()
    if missing_signing and not skip_signing_check:
        raise FileNotFoundError(f"Missing or unreadable owner signing file(s): {', '.join(missing_signing)}")
    if insecure_signing and not skip_signing_check:
        raise PermissionError(
            f"Owner signing file(s) must be mode 0600/0400 owned by current uid: {', '.join(insecure_signing)}"
        )

    return {
        "ok": True,
        "action": "preflight",
        "version": clean_ver,
        "version_code": version_code,
        "commit_sha": commit_sha,
        "git_shallow": shallow,
        "jdk_home": str(jdk_home),
        "javac": str(build_v1_release._javac_binary_for_home(jdk_home)),
        "aapt2": str(aapt2),
        "zipalign": str(zipalign),
        "apksigner": str(apksigner),
        "signing_configured": len(missing_signing) == 0 and len(insecure_signing) == 0,
        "signing_permissions_ok": len(missing_signing) == 0 and len(insecure_signing) == 0,
    }


def verify_baker_zip(zip_path: Path, expected_version: str) -> dict[str, Any]:
    """Verify baker zip has zero traversal/symlinks, zero __pycache__, and dual RELEASE_META.json."""
    if zip_path.is_symlink() or not zip_path.is_file():
        raise ValueError(f"Invalid or symlink baker zip: {zip_path}")
    with verify_release_artifacts._open_regular_nofollow(zip_path) as fh, zipfile.ZipFile(fh, "r") as zf:
        names = zf.namelist()
        for info in zf.infolist():
            member = info.filename
            if member.startswith("/") or member.startswith("\\") or ".." in Path(member).parts:
                raise RuntimeError(f"Unsafe path in baker zip {zip_path.name}: {member!r}")
            mode = (info.external_attr >> 16) & 0o170000
            if stat.S_ISLNK(mode):
                raise RuntimeError(f"Symlink entry forbidden in baker zip {zip_path.name}: {member!r}")
            if "__pycache__" in Path(member).parts or member.lower().endswith((".pyc", ".pyo")):
                raise RuntimeError(f"Bytecode cache forbidden in baker zip {zip_path.name}: {member!r}")
        for required_meta in ("RELEASE_META.json", "chaos_vr_baker/RELEASE_META.json"):
            if required_meta not in names:
                raise RuntimeError(f"Baker zip {zip_path.name} missing required {required_meta}")
        root_meta_bytes = zf.read("RELEASE_META.json")
        pkg_meta_bytes = zf.read("chaos_vr_baker/RELEASE_META.json")
        if root_meta_bytes != pkg_meta_bytes:
            raise RuntimeError(f"Baker zip {zip_path.name} has drifted root vs chaos_vr_baker/RELEASE_META.json")
        meta = json.loads(root_meta_bytes.decode("utf-8"))
        if not isinstance(meta, dict):
            raise ValueError(f"Baker zip {zip_path.name} RELEASE_META.json must be a JSON object")
        if str(meta.get("version", "")) != expected_version:
            raise RuntimeError(
                f"Baker zip RELEASE_META.json version {meta.get('version')!r} != expected {expected_version!r}"
            )
    return {
        "ok": True,
        "artifact": zip_path.name,
        "sha256": verify_release_artifacts.sha256_file(zip_path),
        "version": expected_version,
        "dual_release_meta": True,
    }


def _find_single_artifact(dist_dir: Path, pattern: str, label: str) -> Path:
    matches = sorted(p for p in dist_dir.glob(pattern) if p.is_file() and not p.is_symlink())
    if len(matches) != 1:
        raise FileNotFoundError(
            f"Expected exactly 1 {label} matching {pattern!r} in {dist_dir}, found {[m.name for m in matches]}"
        )
    return matches[0]


def verify_dist_dir(
    dist_dir: Path,
    *,
    version: str | None = None,
    sealed: bool = False,
    allow_unsigned_apk: bool = False,
    aapt2_bin: Path | None = None,
    apksigner_bin: Path | None = None,
) -> dict[str, Any]:
    """Verify staged release directory: APK, baker zip, SHA256SUMS.txt, zero .idsig & secret scan."""
    d = dist_dir.resolve()
    meta_path = d / "RELEASE_META.json"
    meta = _read_json_nofollow(meta_path)
    eff_ver = (version or str(meta.get("version", ""))).strip().removeprefix("v")
    if not build_v1_release._BARE_CALVER_RE.fullmatch(eff_ver):
        raise ValueError(f"Invalid CalVer in RELEASE_META.json / --version: {eff_ver!r}")
    version_code = version_resolver.version_to_android_code(eff_ver)
    if "android_version_code" in meta and int(meta["android_version_code"]) != version_code:
        raise RuntimeError(
            f"RELEASE_META.json android_version_code={meta['android_version_code']} != derived {version_code}"
        )

    apk_path = _find_single_artifact(d, f"chaos-vr-v{eff_ver}*.apk", "APK")
    zip_path = _find_single_artifact(d, f"chaos-vr-rog-baker-v{eff_ver}*.zip", "baker zip")
    sums_path = d / "SHA256SUMS.txt"

    apk_res = verify_release_artifacts.verify_android_apk(
        apk_path,
        eff_ver,
        version_code,
        require_signature=not allow_unsigned_apk,
        allow_owner_companion=sealed,
        aapt2_bin=aapt2_bin,
        apksigner_bin=apksigner_bin,
    )
    zip_res = verify_baker_zip(zip_path, eff_ver)
    sums_res = verify_release_artifacts.verify_sha256sums(
        sums_path,
        expected_files=[apk_path.name, zip_path.name, "RELEASE_META.json"],
        reject_unlisted=True,
    )

    stage_files = [p for p in d.iterdir()]
    leaks = verify_release_artifacts.scan_for_secret_leaks(stage_files)
    if sealed:
        expected_owner_entry = f"{apk_path.name}: forbidden archive entry 'assets/owner-companion.uri'"
        leaks = [item for item in leaks if item != expected_owner_entry]
    if leaks:
        raise RuntimeError("Secret/policy leak detected in release dir: " + "; ".join(leaks))

    return {
        "ok": True,
        "action": "verify",
        "version": eff_ver,
        "version_code": version_code,
        "sealed": sealed,
        "apk": apk_res,
        "baker_zip": zip_res,
        "sha256sums": sums_res,
    }


def _infer_calver_from_filename(name: str) -> str:
    m = _VERSION_IN_NAME_RE.search(name)
    return m.group(1) if m else "unknown"


def _validate_flat_remote(remote: str, archive_subdir: str) -> tuple[str, str]:
    clean_remote = remote.strip().rstrip("/")
    if not clean_remote or clean_remote.startswith("-") or ":" not in clean_remote:
        raise ValueError(f"Invalid rclone remote: {remote!r}")
    if _FLAT_REMOTE_VERSION_TAIL_RE.search(clean_remote):
        raise ValueError(
            f"D25-A requires flat-latest remote (e.g. 'gdrive:chaos-vr'), refusing versioned path: {remote!r}"
        )
    clean_sub = archive_subdir.strip().strip("/")
    if not clean_sub or clean_sub.startswith("-") or not _SAFE_SUBDIR_RE.fullmatch(clean_sub) or clean_sub in (".", ".."):
        raise ValueError(f"Invalid archive_subdir: {archive_subdir!r}")
    return clean_remote, clean_sub


def _rclone_lsjson(remote: str, *, flag: str) -> list[dict[str, Any]]:
    proc = subprocess.run(
        ["rclone", "lsjson", flag, remote],
        capture_output=True,
        text=True,
        check=False,
        timeout=60,
    )
    if proc.returncode != 0:
        err = (proc.stderr or proc.stdout or "").strip()
        raise RuntimeError(f"rclone lsjson {flag} {remote} failed (rc={proc.returncode}): {err}")
    data = json.loads(proc.stdout or "[]")
    if not isinstance(data, list):
        raise RuntimeError(f"Unexpected rclone lsjson output for {remote}")
    return [item for item in data if isinstance(item, dict)]


def publish_flat_drive(
    dist_dir: Path,
    *,
    remote: str = DEFAULT_DRIVE_REMOTE,
    archive_subdir: str = DEFAULT_ARCHIVE_SUBDIR,
    migrate_legacy: bool = False,
    dry_run: bool = False,
) -> dict[str, Any]:
    """Upload fresh digest-suffixed release to flat-latest Drive, check --one-way, then archive prior."""
    clean_remote, clean_archive = _validate_flat_remote(remote, archive_subdir)
    d = dist_dir.resolve()
    meta = _read_json_nofollow(d / "RELEASE_META.json")
    ver = str(meta.get("version", "")).strip().removeprefix("v")
    if not build_v1_release._BARE_CALVER_RE.fullmatch(ver):
        raise ValueError(f"Invalid version in RELEASE_META.json: {ver!r}")

    apk_src = _find_single_artifact(d, f"chaos-vr-v{ver}*.apk", "APK")
    zip_src = _find_single_artifact(d, f"chaos-vr-rog-baker-v{ver}*.zip", "baker zip")
    verify_baker_zip(zip_src, ver)
    verify_release_artifacts.verify_sha256sums(
        d / "SHA256SUMS.txt",
        expected_files=[apk_src.name, zip_src.name, "RELEASE_META.json"],
        reject_unlisted=True,
    )
    leaks = verify_release_artifacts.scan_for_secret_leaks([p for p in d.iterdir()])
    expected_owner_entry = f"{apk_src.name}: forbidden archive entry 'assets/owner-companion.uri'"
    leaks = [item for item in leaks if item != expected_owner_entry]
    if leaks:
        raise RuntimeError("Secret/policy leak detected before Drive upload: " + "; ".join(leaks))

    apk_sha = verify_release_artifacts.sha256_file(apk_src)
    zip_sha = verify_release_artifacts.sha256_file(zip_src)
    fresh = build_v1_release.compute_fresh_upload_names(ver, apk_sha, zip_sha)
    fresh_apk_name = fresh["fresh_upload_apk_name"]
    fresh_zip_name = fresh["fresh_upload_zip_name"]

    existing_entries = _rclone_lsjson(clean_remote, flag="--files-only")
    existing_names = [str(item.get("Name", "")).strip() for item in existing_entries if item.get("Name")]

    build_v1_release.verify_drive_upload_collision(fresh_apk_name, existing_names)
    build_v1_release.verify_drive_upload_collision(fresh_zip_name, existing_names)

    active_names = {fresh_apk_name, fresh_zip_name, "RELEASE_META.json", "SHA256SUMS.txt"}
    superseded_files = sorted(
        name for name in existing_names
        if name not in active_names and ".." not in name and _MANAGED_DRIVE_ASSET_RE.fullmatch(name)
    )
    archive_moves: list[dict[str, str]] = []
    for old_name in superseded_files:
        old_ver = _infer_calver_from_filename(old_name)
        archive_moves.append({
            "src": f"{clean_remote}/{old_name}",
            "dst": f"{clean_remote}/{clean_archive}/v{old_ver}/{old_name}",
        })

    legacy_dir_moves: list[dict[str, str]] = []
    if migrate_legacy:
        existing_dirs = _rclone_lsjson(clean_remote, flag="--dirs-only")
        for item in sorted(existing_dirs, key=lambda x: str(x.get("Name", ""))):
            dname = str(item.get("Name", "")).strip()
            if _LEGACY_VERSION_DIR_RE.fullmatch(dname):
                legacy_dir_moves.append({
                    "src": f"{clean_remote}/{dname}",
                    "dst": f"{clean_remote}/{clean_archive}/{dname}",
                })

    if dry_run:
        return {
            "ok": True,
            "action": "publish-drive",
            "dry_run": True,
            "remote": clean_remote,
            "version": ver,
            "upload_files": sorted(active_names),
            "archive_moves": archive_moves,
            "legacy_dir_moves": legacy_dir_moves,
        }

    with tempfile.TemporaryDirectory(prefix="chaos-vr-drive-stage-") as td:
        stage = Path(td)
        shutil.copy2(apk_src, stage / fresh_apk_name)
        shutil.copy2(zip_src, stage / fresh_zip_name)
        out_meta = dict(meta)
        out_meta.update(fresh)
        out_meta["drive_layout"] = "flat-latest"
        (stage / "RELEASE_META.json").write_text(
            json.dumps(out_meta, indent=2, sort_keys=True) + "\n",
            encoding="utf-8",
        )
        build_v1_release.write_and_verify_sha256sums(
            stage,
            [fresh_apk_name, fresh_zip_name, "RELEASE_META.json"],
        )

        copy_proc = subprocess.run(
            ["rclone", "copy", str(stage), clean_remote],
            capture_output=True,
            text=True,
            check=False,
            timeout=600,
        )
        if copy_proc.returncode != 0:
            raise RuntimeError(
                f"rclone copy to {clean_remote} failed (rc={copy_proc.returncode}): "
                f"{(copy_proc.stderr or copy_proc.stdout).strip()}"
            )

        check_proc = subprocess.run(
            ["rclone", "check", "--one-way", str(stage), clean_remote],
            capture_output=True,
            text=True,
            check=False,
            timeout=300,
        )
        if check_proc.returncode != 0:
            raise RuntimeError(
                f"rclone check --one-way failed (rc={check_proc.returncode}); refusing to archive prior release: "
                f"{(check_proc.stderr or check_proc.stdout).strip()}"
            )

    # Archive superseded assets strictly AFTER rclone check --one-way passes.
    for mv in archive_moves:
        mv_proc = subprocess.run(
            ["rclone", "moveto", mv["src"], mv["dst"]],
            capture_output=True,
            text=True,
            check=False,
            timeout=120,
        )
        if mv_proc.returncode != 0:
            raise RuntimeError(
                f"rclone moveto {mv['src']} -> {mv['dst']} failed (rc={mv_proc.returncode}): "
                f"{(mv_proc.stderr or mv_proc.stdout).strip()}"
            )
    for mv in legacy_dir_moves:
        mv_proc = subprocess.run(
            ["rclone", "move", "--delete-empty-src-dirs", mv["src"], mv["dst"]],
            capture_output=True,
            text=True,
            check=False,
            timeout=120,
        )
        if mv_proc.returncode != 0:
            raise RuntimeError(
                f"rclone move {mv['src']} -> {mv['dst']} failed (rc={mv_proc.returncode}): "
                f"{(mv_proc.stderr or mv_proc.stdout).strip()}"
            )

    return {
        "ok": True,
        "action": "publish-drive",
        "dry_run": False,
        "remote": clean_remote,
        "version": ver,
        "upload_files": sorted(active_names),
        "rclone_check_one_way": "0 differences found",
        "archived_files": archive_moves,
        "archived_legacy_dirs": legacy_dir_moves,
    }


def _resolve_shared_venv(opt_dir: Path, explicit_venv: Path | None) -> Path | None:
    if explicit_venv is not None:
        cand = explicit_venv.expanduser().resolve()
        if not cand.is_dir():
            raise FileNotFoundError(f"Explicit --venv-path not found: {cand}")
        return cand
    for probe in (
        opt_dir / "chaos-vr-baker-current" / ".venv",
        opt_dir / "chaos-vr-baker-v1.1.0" / ".venv",
    ):
        if probe.exists():
            resolved = probe.resolve()
            if resolved.is_dir():
                return resolved
    return None


def _extract_baker_zip_safe(zip_path: Path, dest_dir: Path) -> dict[str, Any]:
    """Safely extract baker zip (no traversal, no symlinks) and return RELEASE_META.json."""
    dest_resolved = dest_dir.resolve()
    with verify_release_artifacts._open_regular_nofollow(zip_path) as fh, zipfile.ZipFile(fh, "r") as zf:
        for info in zf.infolist():
            member = info.filename
            if member.startswith("/") or member.startswith("\\") or ".." in Path(member).parts:
                raise RuntimeError(f"ZipSlip traversal rejected in {zip_path.name}: {member!r}")
            mode = (info.external_attr >> 16) & 0o170000
            if stat.S_ISLNK(mode):
                raise RuntimeError(f"Symlink entry rejected in {zip_path.name}: {member!r}")
            target = (dest_resolved / member).resolve()
            if dest_resolved != target and dest_resolved not in target.parents:
                raise RuntimeError(f"Extraction escape rejected in {zip_path.name}: {member!r}")
            if info.is_dir():
                target.mkdir(parents=True, exist_ok=True)
            else:
                target.parent.mkdir(parents=True, exist_ok=True)
                target.write_bytes(zf.read(info))
                target.chmod(0o644)
        if "RELEASE_META.json" not in zf.namelist():
            raise RuntimeError(f"Baker zip {zip_path.name} missing RELEASE_META.json")
        meta = json.loads(zf.read("RELEASE_META.json").decode("utf-8"))
        if not isinstance(meta, dict):
            raise RuntimeError("Invalid RELEASE_META.json inside baker zip")
        return meta


def _atomic_symlink_swap(link_path: Path, target_dir: Path) -> None:
    tmp_link = link_path.parent / f".{link_path.name}.{os.getpid()}.{secrets.token_hex(4)}.tmp"
    if os.path.lexists(tmp_link):
        tmp_link.unlink()
    os.symlink(str(target_dir), str(tmp_link))
    try:
        os.replace(str(tmp_link), str(link_path))
    except BaseException:
        if os.path.lexists(tmp_link):
            tmp_link.unlink()
        raise


def _read_text_nofollow_in_dir(dir_fd: int | None, dir_path: Path, filename: str) -> str:
    full_path = dir_path / filename
    open_flags = os.O_RDONLY | _O_NOFOLLOW | getattr(os, "O_NONBLOCK", 0)
    try:
        if dir_fd is not None:
            fd = os.open(filename, open_flags, dir_fd=dir_fd)
        else:
            fd = os.open(str(full_path), open_flags)
    except OSError as exc:
        if exc.errno == errno.ELOOP:
            raise ValueError(f"Refusing symlink file: {full_path}") from exc
        raise
    try:
        st = os.fstat(fd)
        if not stat.S_ISREG(st.st_mode):
            raise ValueError(f"Refusing non-regular file: {full_path}")
        if st.st_size > _MAX_TLS_TEXT_BYTES:
            raise ValueError(f"Refusing oversized TLS/token file: {full_path}")
        with os.fdopen(fd, "rb") as fh:
            fd = -1
            raw = fh.read(_MAX_TLS_TEXT_BYTES + 1)
        if len(raw) > _MAX_TLS_TEXT_BYTES:
            raise ValueError(f"Refusing oversized TLS/token file: {full_path}")
        return raw.decode("utf-8")
    finally:
        if fd >= 0:
            os.close(fd)


class _NoRedirectHandler(urllib.request.HTTPRedirectHandler):
    """Fail-closed redirect handler so bearer tokens are never forwarded across origins."""

    def redirect_request(  # type: ignore[override]
        self,
        req: urllib.request.Request,
        fp: Any,
        code: int,
        msg: str,
        headers: Any,
        newurl: str,
    ) -> None:
        raise urllib.error.HTTPError(
            req.full_url,
            code,
            f"Refusing HTTP redirect ({code})",
            headers,
            fp,
        )


def _open_health_request(
    req: urllib.request.Request,
    *,
    ssl_ctx: ssl.SSLContext | None,
    timeout: float = 5.0,
) -> Any:
    handlers: list[urllib.request.BaseHandler] = [_NoRedirectHandler()]
    if ssl_ctx is not None:
        handlers.append(urllib.request.HTTPSHandler(context=ssl_ctx))
    opener = urllib.request.build_opener(*handlers)
    return opener.open(req, timeout=timeout)


def _probe_companion_health(health_url: str, *, companion_tls_dir: Path | None = None) -> int:
    """Probe companion /api/v1/health using pinned leaf-cert.pem (or legacy cert.pem) over TLSv1.3 without redirects."""
    clean_url = health_url.strip()
    parsed = urllib.parse.urlsplit(clean_url)
    is_https = parsed.scheme.lower() == "https"
    headers: dict[str, str] = {}
    ssl_ctx: ssl.SSLContext | None = None

    if is_https and companion_tls_dir is not None:
        tls_raw = companion_tls_dir.expanduser()
        dir_fd: int | None = None
        try:
            if _O_DIRECTORY:
                try:
                    dir_fd = os.open(str(tls_raw), os.O_RDONLY | _O_DIRECTORY | _O_NOFOLLOW)
                except FileNotFoundError:
                    raise FileNotFoundError(
                        f"Missing companion_tls_dir for pinned HTTPS health probe: {tls_raw}"
                    ) from None
                except OSError as exc:
                    if exc.errno in (errno.ELOOP, errno.ENOTDIR):
                        raise ValueError(f"Refusing symlink or non-directory companion_tls_dir: {tls_raw}") from exc
                    raise
            else:
                if tls_raw.is_symlink():
                    raise ValueError(f"Refusing symlink companion_tls_dir: {tls_raw}")
                if not tls_raw.is_dir():
                    raise FileNotFoundError(
                        f"Missing companion_tls_dir for pinned HTTPS health probe: {tls_raw}"
                    )

            cert_text: str | None = None
            try:
                cert_text = _read_text_nofollow_in_dir(dir_fd, tls_raw, "leaf-cert.pem")
            except FileNotFoundError:
                try:
                    cert_text = _read_text_nofollow_in_dir(dir_fd, tls_raw, "cert.pem")
                except FileNotFoundError:
                    cert_text = None
            if not cert_text or not cert_text.strip():
                raise FileNotFoundError(
                    f"Missing pinned leaf-cert.pem (or legacy cert.pem) in {tls_raw}"
                )
            ssl_ctx = ssl.create_default_context(cadata=cert_text)
            ssl_ctx.minimum_version = ssl.TLSVersion.TLSv1_3

            try:
                token = _read_text_nofollow_in_dir(dir_fd, tls_raw, "token.hex").strip()
            except FileNotFoundError:
                token = ""
            if token:
                headers["X-ChaosVR-Token"] = token
        finally:
            if dir_fd is not None:
                os.close(dir_fd)

    req = urllib.request.Request(clean_url, headers=headers)
    with _open_health_request(req, ssl_ctx=ssl_ctx, timeout=5) as resp:
        return int(getattr(resp, "status", 200))


def upgrade_local_baker(
    baker_zip: Path,
    *,
    opt_dir: Path = DEFAULT_OPT_DIR,
    venv_path: Path | None = None,
    force: bool = False,
    restart_service: bool = False,
    service_name: str = DEFAULT_SERVICE_NAME,
    health_url: str | None = None,
    companion_tls_dir: Path | None = build_v1_release.DEFAULT_COMPANION_TLS_DIR,
    dry_run: bool = False,
) -> dict[str, Any]:
    """Install baker zip into ~/.local/opt/chaos-vr-baker-v<calver> and atomically swap -current symlink."""
    raw_zip = baker_zip.expanduser()
    if raw_zip.is_symlink():
        raise ValueError(f"Refusing symlink baker zip: {baker_zip}")
    if not raw_zip.is_file():
        raise FileNotFoundError(f"Invalid or missing baker zip: {baker_zip}")
    zip_resolved = raw_zip.resolve()

    if not service_name or service_name.startswith("-") or not _SERVICE_NAME_RE.fullmatch(service_name):
        raise ValueError(f"Invalid --service-name: {service_name!r}")

    if health_url is not None:
        parsed_health = urllib.parse.urlsplit(health_url.strip())
        if parsed_health.scheme.lower() not in ("http", "https") or not parsed_health.hostname:
            raise ValueError(f"Invalid --health-url (expected http:// or https://): {health_url!r}")

    with verify_release_artifacts._open_regular_nofollow(zip_resolved) as fh, zipfile.ZipFile(fh, "r") as zf:
        if "RELEASE_META.json" not in zf.namelist():
            raise RuntimeError(f"Baker zip {zip_resolved.name} missing RELEASE_META.json")
        meta = json.loads(zf.read("RELEASE_META.json").decode("utf-8"))
    if not isinstance(meta, dict):
        raise ValueError(f"Baker zip {zip_resolved.name} RELEASE_META.json must be a JSON object")
    ver = str(meta.get("version", "")).strip().removeprefix("v")
    if not build_v1_release._BARE_CALVER_RE.fullmatch(ver):
        raise ValueError(f"Invalid CalVer in baker zip RELEASE_META.json: {ver!r}")
    version_resolver.parse_commit_version(ver)
    verify_baker_zip(zip_resolved, ver)

    opt_root = opt_dir.expanduser().resolve()
    target_dir = opt_root / f"chaos-vr-baker-v{ver}"
    current_link = opt_root / "chaos-vr-baker-current"
    if target_dir.is_symlink():
        raise ValueError(f"Refusing symlink target_dir: {target_dir}")
    if os.path.lexists(current_link) and not current_link.is_symlink():
        raise ValueError(f"Refusing to overwrite non-symlink {current_link}")
    shared_venv = _resolve_shared_venv(opt_root, venv_path)

    if dry_run:
        return {
            "ok": True,
            "action": "upgrade-local",
            "dry_run": True,
            "version": ver,
            "baker_zip": str(zip_resolved),
            "target_dir": str(target_dir),
            "current_link": str(current_link),
            "venv_target": str(shared_venv) if shared_venv else None,
            "restart_service": restart_service,
        }

    opt_root.mkdir(parents=True, exist_ok=True)
    if os.path.lexists(target_dir) and not force:
        raise FileExistsError(
            f"Versioned baker dir already exists: {target_dir} (pass --force to replace)"
        )

    staging = opt_root / f".chaos-vr-baker-v{ver}.{os.getpid()}.{secrets.token_hex(4)}.staging"
    staging.mkdir(mode=0o700)
    try:
        extracted_meta = _extract_baker_zip_safe(zip_resolved, staging)
        meta_bytes = (json.dumps(extracted_meta, indent=2, sort_keys=True) + "\n").encode("utf-8")
        (staging / "RELEASE_META.json").write_bytes(meta_bytes)
        (staging / "RELEASE_META.json").chmod(0o644)
        pkg_meta_dir = staging / "chaos_vr_baker"
        pkg_meta_dir.mkdir(parents=True, exist_ok=True)
        (pkg_meta_dir / "RELEASE_META.json").write_bytes(meta_bytes)
        (pkg_meta_dir / "RELEASE_META.json").chmod(0o644)

        if shared_venv is not None:
            os.symlink(str(shared_venv), str(staging / ".venv"))

        if os.path.lexists(target_dir) and force:
            backup = opt_root / f".chaos-vr-baker-v{ver}.{os.getpid()}.{secrets.token_hex(4)}.old"
            os.replace(str(target_dir), str(backup))
            try:
                os.replace(str(staging), str(target_dir))
            except BaseException:
                os.replace(str(backup), str(target_dir))
                raise
            shutil.rmtree(backup, ignore_errors=True)
        else:
            os.replace(str(staging), str(target_dir))
    except BaseException:
        shutil.rmtree(staging, ignore_errors=True)
        raise

    prev_link_target = os.readlink(current_link) if current_link.is_symlink() else None
    _atomic_symlink_swap(current_link, target_dir)

    service_status: dict[str, Any] = {"restarted": False}
    if restart_service:
        try:
            user = os.environ.get("USER") or pwd.getpwuid(os.getuid()).pw_name
            linger_proc = subprocess.run(
                ["loginctl", "show-user", user, "-p", "Linger"],
                capture_output=True,
                text=True,
                check=False,
                timeout=15,
            )
            linger_ok = "Linger=yes" in (linger_proc.stdout or "")
            subprocess.run(["systemctl", "--user", "enable", "--", service_name], check=True, timeout=30)
            subprocess.run(["systemctl", "--user", "restart", "--", service_name], check=True, timeout=30)
            service_status = {"restarted": True, "service": service_name, "linger_yes": linger_ok}
            if health_url:
                service_status["health_status"] = _probe_companion_health(
                    health_url,
                    companion_tls_dir=companion_tls_dir,
                )
        except (
            OSError,
            KeyError,
            ValueError,
            http.client.HTTPException,
            urllib.error.URLError,
            subprocess.CalledProcessError,
            subprocess.TimeoutExpired,
        ) as exc:
            if isinstance(exc, urllib.error.HTTPError):
                try:
                    exc.close()
                except OSError:
                    pass
            if prev_link_target is not None:
                _atomic_symlink_swap(current_link, Path(prev_link_target))
                try:
                    subprocess.run(["systemctl", "--user", "restart", "--", service_name], check=False, timeout=30)
                except (OSError, subprocess.TimeoutExpired):
                    pass
                rollback_note = "rolled back current symlink"
            else:
                rollback_note = "no previous current symlink to roll back"
            raise RuntimeError(
                f"Post-upgrade service/health step failed ({rollback_note}): {exc}"
            ) from exc

    return {
        "ok": True,
        "action": "upgrade-local",
        "dry_run": False,
        "version": ver,
        "target_dir": str(target_dir),
        "current_link": str(current_link),
        "current_target": str(os.readlink(current_link)),
        "dual_release_meta": True,
        "venv_target": str(shared_venv) if shared_venv else None,
        "service": service_status,
    }


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(description="Chaos VR universal release contract CLI (D25-A)")
    sub = ap.add_subparsers(dest="command", required=True)

    p_pre = sub.add_parser("preflight", help="Validate JDK (javac), build-tools, git history, CalVer & signing files")
    p_pre.add_argument("--version", default=None)
    p_pre.add_argument("--baseline-version-code", type=int, default=build_v1_release.DEFAULT_MIN_VERSION_CODE)
    p_pre.add_argument("--skip-signing-check", action="store_true")
    p_pre.add_argument("--json", action="store_true")

    p_build = sub.add_parser("build-sealed", help="Build owner-sealed APK + deterministic ROG baker zip")
    p_build.add_argument("--version", default=None)
    p_build.add_argument("--dist-dir", type=Path, default=ROOT / "dist")
    p_build.add_argument("--seal-owner-companion", action="store_true")
    p_build.add_argument("--companion-tls-dir", type=Path, default=build_v1_release.DEFAULT_COMPANION_TLS_DIR)
    p_build.add_argument("--companion-host", default=None)
    p_build.add_argument("--companion-port", type=int, default=8765)
    p_build.add_argument("--companion-relay-url", default=None)
    p_build.add_argument("--baseline-version-code", type=int, default=build_v1_release.DEFAULT_MIN_VERSION_CODE)
    p_build.add_argument("--known-drive-names", type=Path, default=None)
    p_build.add_argument("--skip-gradle", action="store_true")
    p_build.add_argument("--json", action="store_true")

    p_ver = sub.add_parser("verify", help="Verify APK, baker zip dual RELEASE_META, SHA256SUMS & zero-secret scan")
    p_ver.add_argument("--dist-dir", type=Path, default=ROOT / "dist")
    p_ver.add_argument("--version", default=None)
    p_ver.add_argument("--sealed", action="store_true")
    p_ver.add_argument("--allow-unsigned-apk", action="store_true")
    p_ver.add_argument("--json", action="store_true")

    p_pub = sub.add_parser("publish-drive", help="Publish flat-latest release to Drive, check --one-way, archive prior")
    p_pub.add_argument("--dist-dir", type=Path, default=ROOT / "dist")
    p_pub.add_argument("--remote", default=DEFAULT_DRIVE_REMOTE)
    p_pub.add_argument("--archive-subdir", default=DEFAULT_ARCHIVE_SUBDIR)
    p_pub.add_argument("--migrate-legacy", action="store_true")
    p_pub.add_argument("--dry-run", action="store_true")
    p_pub.add_argument("--json", action="store_true")

    p_upg = sub.add_parser("upgrade-local", help="Install versioned baker dir & atomically swap chaos-vr-baker-current")
    p_upg.add_argument("--baker-zip", type=Path, default=None)
    p_upg.add_argument("--dist-dir", type=Path, default=ROOT / "dist")
    p_upg.add_argument("--opt-dir", type=Path, default=DEFAULT_OPT_DIR)
    p_upg.add_argument("--venv-path", type=Path, default=None)
    p_upg.add_argument("--force", action="store_true")
    p_upg.add_argument("--restart-service", action="store_true")
    p_upg.add_argument("--service-name", default=DEFAULT_SERVICE_NAME)
    p_upg.add_argument("--health-url", default=None)
    p_upg.add_argument("--companion-tls-dir", type=Path, default=build_v1_release.DEFAULT_COMPANION_TLS_DIR)
    p_upg.add_argument("--dry-run", action="store_true")
    p_upg.add_argument("--json", action="store_true")

    args = ap.parse_args(argv)
    try:
        if args.command == "preflight":
            res = run_preflight(
                ROOT,
                version=args.version,
                baseline_version_code=args.baseline_version_code,
                skip_signing_check=args.skip_signing_check,
            )
            _emit(
                res,
                as_json=args.json,
                summary=f"PASS: preflight v{res['version']} (vc={res['version_code']}) JDK={res['jdk_home']}",
            )
            return 0

        if args.command == "build-sealed":
            insecure_signing = _check_signing_files_mode()
            if insecure_signing:
                raise PermissionError(
                    f"Owner signing file(s) must be mode 0600/0400 owned by current uid: {', '.join(insecure_signing)}"
                )
            build_argv: list[str] = ["--dist-dir", str(args.dist_dir)]
            if args.version is not None:
                build_argv += ["--version", args.version]
            if args.seal_owner_companion:
                build_argv.append("--seal-owner-companion")
                build_argv += ["--companion-tls-dir", str(args.companion_tls_dir)]
                build_argv += ["--companion-port", str(args.companion_port)]
                if args.companion_host:
                    build_argv += ["--companion-host", args.companion_host]
            if args.companion_relay_url is not None:
                build_argv += ["--companion-relay-url", args.companion_relay_url]
            build_argv += ["--baseline-version-code", str(args.baseline_version_code)]
            if args.known_drive_names is not None:
                build_argv += ["--known-drive-names", str(args.known_drive_names)]
            if args.skip_gradle:
                build_argv.append("--skip-gradle")
            if args.json:
                with contextlib.redirect_stdout(sys.stderr):
                    rc = build_v1_release.main(build_argv)
            else:
                rc = build_v1_release.main(build_argv)
            if rc != 0:
                if args.json:
                    print(json.dumps({"ok": False, "command": "build-sealed", "error": f"build_v1_release exited with code {rc}"}, indent=2, sort_keys=True))
                return rc
            meta = _read_json_nofollow(args.dist_dir.resolve() / "RELEASE_META.json")
            res = {"ok": True, "action": "build-sealed", "dist_dir": str(args.dist_dir.resolve()), "meta": meta}
            _emit(res, as_json=args.json, summary=f"PASS: build-sealed v{meta.get('version')}")
            return 0

        if args.command == "verify":
            res = verify_dist_dir(
                args.dist_dir,
                version=args.version,
                sealed=args.sealed,
                allow_unsigned_apk=args.allow_unsigned_apk,
            )
            _emit(res, as_json=args.json, summary=f"PASS: verify v{res['version']} (sealed={res['sealed']})")
            return 0

        if args.command == "publish-drive":
            res = publish_flat_drive(
                args.dist_dir,
                remote=args.remote,
                archive_subdir=args.archive_subdir,
                migrate_legacy=args.migrate_legacy,
                dry_run=args.dry_run,
            )
            _emit(
                res,
                as_json=args.json,
                summary=f"PASS: publish-drive v{res['version']} -> {res['remote']} (dry_run={res['dry_run']})",
            )
            return 0

        if args.command == "upgrade-local":
            bzip = args.baker_zip
            if bzip is None:
                bzip = _find_single_artifact(args.dist_dir.resolve(), "chaos-vr-rog-baker-v*.zip", "baker zip")
            res = upgrade_local_baker(
                bzip,
                opt_dir=args.opt_dir,
                venv_path=args.venv_path,
                force=args.force,
                restart_service=args.restart_service,
                service_name=args.service_name,
                health_url=args.health_url,
                companion_tls_dir=args.companion_tls_dir,
                dry_run=args.dry_run,
            )
            _emit(
                res,
                as_json=args.json,
                summary=f"PASS: upgrade-local v{res['version']} -> {res['current_link']} (dry_run={res['dry_run']})",
            )
            return 0
    except (
        OSError,
        RuntimeError,
        ValueError,
        http.client.HTTPException,
        subprocess.CalledProcessError,
        subprocess.TimeoutExpired,
        zipfile.BadZipFile,
    ) as exc:
        if getattr(args, "json", False):
            print(json.dumps({"ok": False, "command": args.command, "error": str(exc)}, indent=2, sort_keys=True))
        else:
            print(f"[RELEASE-CONTRACT-FAIL] {exc}", file=sys.stderr)
        return 1
    return 2


if __name__ == "__main__":
    raise SystemExit(main())
