# SPDX-License-Identifier: MIT
"""Universal ChaosEngine-compatible commit-derived CalVer resolver for Chaos VR.

Format: <MAJOR>.<YYYYMMDD>.<INDEX> (UTC committer date, --first-parent order, 0-based index).
Invertible Android versionCode bijection (fits signed 32-bit int <= 2,100,000,000):
    versionCode = MAJOR * 100_000_000 + utc_days_since_2026_01_01 * 1_000 + INDEX
"""
from __future__ import annotations

import json
import os
import re
import subprocess
from datetime import date, datetime, timezone
from pathlib import Path
from typing import Any, Mapping

MAJOR = 1
EPOCH_DAY = date(2026, 1, 1)
MAX_INDEX_PER_DAY = 999
MAX_DAYS_SINCE_EPOCH = 99_999
MAX_ANDROID_VERSION_CODE = 2_100_000_000
FALLBACK_VERSION = "1.1.0"
FALLBACK_VERSION_CODE = 4

ENV_DERIVED_VERSION = "CHAOS_VR_DERIVED_VERSION"
ENV_RELEASE_META_PATH = "CHAOS_VR_RELEASE_META_PATH"

COMMIT_VERSION_RE = re.compile(r"^(?P<major>[1-9]\d*)\.(?P<date>\d{8})\.(?P<index>0|[1-9]\d*)$")
LEGACY_SEMVER_RE = re.compile(r"^(?P<major>0|[1-9]\d*)\.(?P<minor>0|[1-9]\d*)\.(?P<patch>0|[1-9]\d*)$")
COMMIT_SHA_RE = re.compile(r"^[0-9a-f]{7,40}$")


def _strip_optional_v_prefix(raw: str) -> str:
    cleaned = raw.strip()
    return cleaned[1:] if cleaned.startswith("v") else cleaned


def parse_commit_version(raw: str) -> tuple[int, str, int]:
    if not isinstance(raw, str):
        raise ValueError(f"Invalid commit-derived version {raw!r}; expected str.")
    cleaned = _strip_optional_v_prefix(raw)
    m = COMMIT_VERSION_RE.fullmatch(cleaned)
    if not m:
        raise ValueError(f"Invalid commit-derived version {raw!r}; expected <MAJOR>.<YYYYMMDD>.<INDEX>.")
    major = int(m.group("major"))
    date_str = m.group("date")
    index = int(m.group("index"))
    if index < 0 or index > MAX_INDEX_PER_DAY:
        raise ValueError(f"Commit index {index} out of range 0..{MAX_INDEX_PER_DAY}.")
    datetime.strptime(date_str, "%Y%m%d")
    return major, date_str, index


def is_valid_version(raw: str | None) -> bool:
    if not raw or not isinstance(raw, str):
        return False
    cleaned = _strip_optional_v_prefix(raw)
    if COMMIT_VERSION_RE.fullmatch(cleaned):
        try:
            parse_commit_version(cleaned)
            return True
        except ValueError:
            return False
    return bool(LEGACY_SEMVER_RE.fullmatch(cleaned))


def version_to_android_code(version: str) -> int:
    major, date_str, index = parse_commit_version(version)
    d = datetime.strptime(date_str, "%Y%m%d").date()
    days = (d - EPOCH_DAY).days
    if days < 0 or days > MAX_DAYS_SINCE_EPOCH:
        raise ValueError(f"Date {date_str} outside supported epoch window.")
    code = major * 100_000_000 + days * 1_000 + index
    if code <= 0 or code > MAX_ANDROID_VERSION_CODE:
        raise ValueError(f"Derived Android versionCode {code} out of valid range.")
    return code


def android_code_to_version(code: int) -> str:
    if isinstance(code, bool) or not isinstance(code, int) or code <= 0 or code > MAX_ANDROID_VERSION_CODE:
        raise ValueError(f"Invalid Android versionCode {code!r}.")
    major = code // 100_000_000
    rem = code % 100_000_000
    days = rem // 1_000
    index = rem % 1_000
    if major < 1 or index > MAX_INDEX_PER_DAY:
        raise ValueError(f"Android versionCode {code} is not a bijective commit-derived code.")
    d = date.fromordinal(EPOCH_DAY.toordinal() + days)
    return f"{major}.{d.strftime('%Y%m%d')}.{index}"


def _run_git(repo_root: Path, *args: str) -> str:
    proc = subprocess.run(
        ["git", *args],
        cwd=str(repo_root),
        capture_output=True,
        text=True,
        timeout=30,
        check=False,
    )
    if proc.returncode != 0:
        raise RuntimeError(f"git {' '.join(args)} failed: {proc.stderr.strip()}")
    return proc.stdout.strip()


def derive_from_git(
    repo_root: Path,
    *,
    major: int = MAJOR,
    now_utc: datetime | None = None,
    allow_future: bool = False,
) -> dict[str, Any]:
    if isinstance(major, bool) or not isinstance(major, int) or major < 1:
        raise ValueError(f"major must be a positive integer, got {major!r}.")
    if now_utc is not None and now_utc.tzinfo is None:
        raise ValueError("now_utc must be timezone-aware.")
    is_shallow = _run_git(repo_root, "rev-parse", "--is-shallow-repository")
    if is_shallow.lower() == "true":
        raise RuntimeError("Shallow git clone rejected; run 'git fetch --unshallow'.")
    commit_sha = _run_git(repo_root, "rev-parse", "HEAD")
    head_ts = int(_run_git(repo_root, "show", "-s", "--format=%ct", commit_sha))
    head_dt = datetime.fromtimestamp(head_ts, tz=timezone.utc)
    if not allow_future:
        ref_now = now_utc.astimezone(timezone.utc) if now_utc is not None else datetime.now(tz=timezone.utc)
        if head_dt > ref_now:
            raise RuntimeError(f"HEAD timestamp {head_dt.isoformat()} is in the future relative to {ref_now.isoformat()}.")
    date_str = head_dt.strftime("%Y%m%d")
    log_out = _run_git(repo_root, "log", "--first-parent", "--reverse", "--format=%H %ct", commit_sha)
    same_day: list[str] = []
    for line in log_out.splitlines():
        parts = line.strip().split()
        if len(parts) == 2:
            sha_i, ts_i = parts[0], int(parts[1])
            dt_i = datetime.fromtimestamp(ts_i, tz=timezone.utc)
            if dt_i.strftime("%Y%m%d") == date_str:
                same_day.append(sha_i)
    if commit_sha not in same_day:
        raise RuntimeError(f"HEAD commit {commit_sha} not found in same-day --first-parent log for {date_str}.")
    index = same_day.index(commit_sha)
    version = f"{major}.{date_str}.{index}"
    return {
        "schema_version": 1,
        "version": version,
        "release_tag": f"v{version}",
        "commit_sha": commit_sha,
        "commit_utc": head_dt.strftime("%Y-%m-%dT%H:%M:%SZ"),
        "android_version_code": version_to_android_code(version),
        "fallback_version": FALLBACK_VERSION,
        "fallback_version_code": FALLBACK_VERSION_CODE,
        "derived_from": "git_first_parent_utc",
    }


def _read_regular_json_nofollow(path: Path, max_bytes: int = 65_536) -> dict[str, Any] | None:
    try:
        flags = os.O_RDONLY | getattr(os, "O_NOFOLLOW", 0)
        fd = os.open(str(path), flags)
        try:
            st = os.fstat(fd)
            if st.st_size > max_bytes:
                return None
            with os.fdopen(fd, "rb", closefd=False) as fh:
                raw = fh.read(max_bytes + 1)
        finally:
            os.close(fd)
        if len(raw) > max_bytes:
            return None
        data = json.loads(raw.decode("utf-8"))
        return data if isinstance(data, dict) else None
    except (OSError, ValueError, UnicodeDecodeError, json.JSONDecodeError):
        return None


def default_release_meta_candidates(pkg_file: Path | None = None) -> list[Path]:
    anchor = (pkg_file or Path(__file__)).resolve()
    cands = [anchor.parent / "RELEASE_META.json"]
    if len(anchor.parents) > 1:
        cands.append(anchor.parents[1] / "RELEASE_META.json")
    return cands


def resolve_baker_version(
    module_file: Path | None = None,
    *,
    env: Mapping[str, str] | None = None,
    fallback_version: str = FALLBACK_VERSION,
    now_utc: datetime | None = None,
) -> dict[str, str]:
    """Resolve runtime baker version safely from either source checkout or installed wheel.

    Checks bundled ``parent / RELEASE_META.json`` before ``parents[1] / RELEASE_META.json``,
    and guards ``repo_root`` lookup so shallow install paths never raise IndexError.
    """
    anchor = (module_file or Path(__file__)).resolve()
    parents = anchor.parents
    repo_root = parents[3] if len(parents) > 3 and (parents[3] / ".git").exists() else None
    bundled_meta = anchor.parent / "RELEASE_META.json"
    parent_meta = (parents[1] / "RELEASE_META.json") if len(parents) > 1 else None
    preferred_meta = bundled_meta if bundled_meta.is_file() else (
        parent_meta if (parent_meta is not None and parent_meta.is_file()) else bundled_meta
    )
    return resolve_runtime_version(
        env=env,
        repo_root=repo_root,
        release_meta_path=preferred_meta,
        pkg_file=anchor,
        fallback_version=fallback_version,
        now_utc=now_utc,
    )


def resolve_runtime_version(
    *,
    env: Mapping[str, str] | None = None,
    repo_root: Path | None = None,
    release_meta_path: Path | None = None,
    pkg_file: Path | None = None,
    fallback_version: str = FALLBACK_VERSION,
    now_utc: datetime | None = None,
) -> dict[str, str]:
    """5-tier runtime version resolver (env -> git -> explicit/bundled RELEASE_META -> env meta -> fallback)."""
    eff_env = dict(env) if env is not None else dict(os.environ)
    env_ver = eff_env.get(ENV_DERIVED_VERSION, "")
    if isinstance(env_ver, str) and is_valid_version(env_ver):
        return {"version": _strip_optional_v_prefix(env_ver), "source": "env"}

    if repo_root is not None and (repo_root / ".git").exists():
        try:
            meta = derive_from_git(repo_root, now_utc=now_utc)
            return {"version": str(meta["version"]), "source": "git", "commit_sha": str(meta["commit_sha"])}
        except (OSError, RuntimeError, ValueError, subprocess.SubprocessError):
            pass

    meta_candidates: list[Path] = []
    if release_meta_path is not None:
        meta_candidates.append(release_meta_path)
    for cand in default_release_meta_candidates(pkg_file):
        if cand not in meta_candidates:
            meta_candidates.append(cand)
    env_meta = eff_env.get(ENV_RELEASE_META_PATH, "").strip()
    if env_meta:
        meta_candidates.append(Path(env_meta))
    for cand in meta_candidates:
        data = _read_regular_json_nofollow(cand)
        if data and is_valid_version(data.get("version")):
            norm_ver = _strip_optional_v_prefix(str(data["version"]))
            if "android_version_code" in data and COMMIT_VERSION_RE.fullmatch(norm_ver):
                vc = data.get("android_version_code")
                if isinstance(vc, bool) or not isinstance(vc, int):
                    continue
                try:
                    if vc != version_to_android_code(norm_ver):
                        continue
                except ValueError:
                    continue
            sha = str(data.get("commit_sha", "")).strip().lower()
            return {
                "version": norm_ver,
                "source": "release_meta",
                "commit_sha": sha if COMMIT_SHA_RE.fullmatch(sha) else "",
            }

    return {"version": fallback_version, "source": "fallback"}
