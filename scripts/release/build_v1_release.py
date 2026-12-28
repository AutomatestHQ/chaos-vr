#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Reproducible sealed release builder for Chaos VR APK + ROG Companion Baker zip (apk-delivery)."""
from __future__ import annotations

import argparse
import hashlib
import os
import shutil
import subprocess
import sys
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
OWNER_COMPANION_ASSET_REL = Path("app/src/main/assets/owner-companion.uri")
DEFAULT_COMPANION_TLS_DIR = Path.home() / ".config/chaos-vr/companion-tls"
FIXED_ZIP_DATE = (2026, 1, 1, 0, 0, 0)
SKIP_PARTS = frozenset({"__pycache__", ".pytest_cache", ".mypy_cache", "dist", "build"})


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


def stage_owner_companion_asset(
    repo_root: Path,
    tls_dir: Path,
    *,
    host: str | None = None,
    port: int = 8765,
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
        validate_tunnel_url,
    )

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

    uri = build_pairing_uri(eff_host, int(port), pin_hex, token, tunnel_url=tunnel_url)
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
    args = parser.parse_args(argv)

    sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "tools" / "rog-baker"))
    from chaos_vr_baker.version_resolver import derive_from_git, version_to_android_code
    if args.version:
        version_str = args.version.lstrip("v")
        version_code = version_to_android_code(version_str) if version_str.count(".") == 2 and len(version_str.split(".")[1]) == 8 else 4
        release_meta = {"schema_version": 1, "version": version_str, "android_version_code": version_code}
    else:
        release_meta = derive_from_git(ROOT, major=1)
        version_str = str(release_meta["version"])
        version_code = int(release_meta["android_version_code"])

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

    for req in (p12_path, pass_file, fp_file):
        if not req.is_file():
            print(f"[RELEASE-FAIL] missing external signing file: {req}", file=sys.stderr)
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
            )
        if not args.skip_gradle:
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
        [str(apksigner), "verify", "--print-certs", str(signed_apk)],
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
    subprocess.run(
        [sys.executable, str(ROOT / "scripts/ci/check_lgpl_ffmpeg_audit.py"), "--apk", str(signed_apk)],
        check=True,
    )

    build_deterministic_baker_zip(ROOT / "tools/rog-baker", dist_dir / zip_name, version=version_str, release_meta=release_meta)
    import json
    (dist_dir / "RELEASE_META.json").write_text(json.dumps(release_meta, indent=2, sort_keys=True) + "\n", encoding="utf-8")
    sums_path = write_and_verify_sha256sums(dist_dir, [apk_name, zip_name, "RELEASE_META.json"])
    print(f"PASS: Sealed release v{version_str} (versionCode={version_code}) ready in {dist_dir}")
    print(f"CERT_SHA256={actual_fp}")
    print(sums_path.read_text(encoding="utf-8").strip())
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
