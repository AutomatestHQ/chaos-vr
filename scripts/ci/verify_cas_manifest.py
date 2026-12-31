#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Fail-closed Content-Addressable Store (CAS) manifest verifier for Chaos VR."""
from __future__ import annotations

import argparse
import hashlib
import json
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
MAX_OFFLINE_BYTES = 150 * 1024 * 1024  # 150 MiB ceiling (ADR-006)
SHA256_RE = re.compile(r"^[0-9a-f]{64}$")
REQUIRED_WORLD_IDS: frozenset[str] = frozenset({
    "01-caliber-obsidian-cinema",
    "02-starlight-observatory",
    "03-coral-reef-sanctuary",
    "04-emerald-treehouse-canopy",
    "05-alpine-aurora-cabin",
    "06-dino-valley-overlook",
    "07-orbital-station-cupola",
    "08-clockwork-toy-workshop",
    "09-zen-lantern-courtyard",
    "voxel-bastion",
})


def verify_manifest(manifest_path: Path, *, require_all_worlds: bool = False) -> list[str]:
    findings: list[str] = []
    if not manifest_path.is_file():
        return [f"missing CAS manifest: {manifest_path}"]

    cas_root = manifest_path.parent.resolve()
    try:
        data = json.loads(manifest_path.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as exc:
        return [f"invalid JSON in {manifest_path}: {exc}"]

    if data.get("version") != 1:
        findings.append(f"unsupported manifest version: {data.get('version')!r}")
    max_bytes = data.get("max_bytes", MAX_OFFLINE_BYTES)
    if isinstance(max_bytes, bool) or not isinstance(max_bytes, int) or max_bytes <= 0 or max_bytes > MAX_OFFLINE_BYTES:
        findings.append(f"max_bytes out of range (1..{MAX_OFFLINE_BYTES}): {max_bytes!r}")
        max_bytes = MAX_OFFLINE_BYTES

    objects = data.get("objects")
    if not isinstance(objects, list) or not objects:
        findings.append("manifest must contain non-empty 'objects' list")
        return findings

    total_bytes = 0
    seen_ids: set[str] = set()
    for idx, entry in enumerate(objects):
        if not isinstance(entry, dict):
            findings.append(f"objects[{idx}]: expected object dict")
            continue
        obj_id = entry.get("id", "")
        rel_path = entry.get("path", "")
        sha = entry.get("sha256", "")
        size_b = entry.get("bytes")
        lic = entry.get("license", "")

        if not isinstance(obj_id, str) or not obj_id:
            findings.append(f"objects[{idx}]: missing id")
        elif obj_id in seen_ids:
            findings.append(f"objects[{idx}]: duplicate id {obj_id!r}")
        seen_ids.add(obj_id)

        if lic not in ("CC0-1.0", "MIT"):
            findings.append(f"objects[{idx}] ({obj_id}): disallowed license {lic!r}")

        if not isinstance(sha, str) or not SHA256_RE.match(sha):
            findings.append(f"objects[{idx}] ({obj_id}): invalid sha256 digest {sha!r}")

        if not isinstance(rel_path, str) or not rel_path or rel_path.startswith("/") or "\\" in rel_path:
            findings.append(f"objects[{idx}] ({obj_id}): unsafe path {rel_path!r}")
            continue
        if ".." in Path(rel_path).parts:
            findings.append(f"objects[{idx}] ({obj_id}): path traversal rejected: {rel_path!r}")
            continue

        target = cas_root / rel_path
        cur = cas_root
        has_symlink_component = False
        for part in Path(rel_path).parts:
            cur = cur / part
            if cur.is_symlink():
                has_symlink_component = True
                break
        if has_symlink_component or target.is_symlink():
            findings.append(f"objects[{idx}] ({obj_id}): symlink rejected: {rel_path!r}")
            continue
        resolved = target.resolve()
        if not resolved.is_relative_to(cas_root):
            findings.append(f"objects[{idx}] ({obj_id}): resolved path escapes CAS root: {rel_path!r}")
            continue
        if not resolved.is_file():
            findings.append(f"objects[{idx}] ({obj_id}): missing CAS object {rel_path!r}")
            continue

        raw = resolved.read_bytes()
        actual_sha = hashlib.sha256(raw).hexdigest()
        actual_size = len(raw)
        if isinstance(size_b, bool) or not isinstance(size_b, int) or actual_size != size_b:
            findings.append(f"objects[{idx}] ({obj_id}): byte mismatch ({actual_size} != {size_b!r})")
        if actual_sha != sha:
            findings.append(f"objects[{idx}] ({obj_id}): sha256 mismatch ({actual_sha} != {sha!r})")
        total_bytes += actual_size

    if total_bytes > max_bytes or total_bytes > MAX_OFFLINE_BYTES:
        findings.append(
            f"total CAS size {total_bytes} bytes exceeds offline limit {min(max_bytes, MAX_OFFLINE_BYTES)} bytes"
        )
    if require_all_worlds:
        missing_worlds = sorted(REQUIRED_WORLD_IDS - seen_ids)
        if missing_worlds:
            findings.append(f"manifest missing required offline world(s): {', '.join(missing_worlds)}")
    return findings


def verify_repo_cas_manifests(repo_root: Path = ROOT) -> list[str]:
    """Verify both root and Android app CAS manifests cover all 9 worlds + Voxel Bastion identically."""
    root_manifest = repo_root / "assets/cas/cas_manifest.json"
    app_manifest = repo_root / "app/src/main/assets/cas/cas_manifest.json"
    findings = verify_manifest(root_manifest, require_all_worlds=True)
    findings.extend(verify_manifest(app_manifest, require_all_worlds=True))
    if root_manifest.is_file() and app_manifest.is_file():
        if root_manifest.read_bytes() != app_manifest.read_bytes():
            findings.append("app/src/main/assets/cas/cas_manifest.json drifted from assets/cas/cas_manifest.json")
    return findings


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument(
        "--manifest",
        type=Path,
        default=None,
    )
    parser.add_argument(
        "--require-all-worlds",
        action="store_true",
        help="Require all 9 offline CAS worlds + voxel-bastion to be present.",
    )
    args = parser.parse_args(argv)
    if args.manifest is None:
        findings = verify_repo_cas_manifests(ROOT)
        target_label = f"{ROOT / 'assets/cas/cas_manifest.json'} + app/src/main/assets/cas/cas_manifest.json"
    else:
        findings = verify_manifest(args.manifest, require_all_worlds=args.require_all_worlds)
        target_label = str(args.manifest)
    if findings:
        for item in findings:
            print(f"[CAS-FAIL] {item}", file=sys.stderr)
        return 1
    print(f"PASS: CAS manifest verified ({target_label}).")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
