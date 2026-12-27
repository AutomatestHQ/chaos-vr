#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Deterministic generator for Chaos VR's clean-room CC0-1.0 offline CAS world pack."""
from __future__ import annotations

import hashlib
import json
import shutil
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
MAX_OFFLINE_BYTES = 150 * 1024 * 1024

WORLDS = [
    ("01-caliber-obsidian-cinema", 120000, "#0F172A", "#334155", "#3C8527", "#4ADE32", False),
    ("02-starlight-observatory", 180000, "#0F172A", "#526378", "#3C8527", "#4ADE32", False),
    ("03-coral-reef-sanctuary", 250000, "#0F172A", "#64748B", "#3C8527", "#4ADE32", False),
    ("04-emerald-treehouse-canopy", 260000, "#0F172A", "#334155", "#3C8527", "#4ADE32", False),
    ("05-alpine-aurora-cabin", 200000, "#0F172A", "#526378", "#3C8527", "#4ADE32", False),
    ("06-dino-valley-overlook", 300000, "#0F172A", "#334155", "#3C8527", "#4ADE32", False),
    ("07-orbital-station-cupola", 220000, "#0F172A", "#64748B", "#3C8527", "#4ADE32", False),
    ("08-clockwork-toy-workshop", 280000, "#0F172A", "#526378", "#3C8527", "#4ADE32", False),
    ("09-zen-lantern-courtyard", 160000, "#0F172A", "#334155", "#3C8527", "#4ADE32", True),
]


def main() -> int:
    cas_dir = ROOT / "assets/cas"
    obj_dir = cas_dir / "objects"
    obj_dir.mkdir(parents=True, exist_ok=True)
    entries = []

    for slug, max_tris, bg, mid, emerald, glow, sanctuary in WORLDS:
        payload = {
            "schema": "chaos-vr-world/v1",
            "slug": slug,
            "license": "CC0-1.0",
            "max_triangles_per_eye": max_tris,
            "is_rest_sanctuary": sanctuary,
            "palette": {
                "background": bg,
                "structure": mid,
                "accent_primary": emerald,
                "accent_luminous": glow,
            },
            "comfort_distance_m": 3.5,
            "network_required": False,
        }
        raw = (json.dumps(payload, indent=2, sort_keys=True) + "\n").encode("utf-8")
        out = obj_dir / f"{slug}.json"
        out.write_bytes(raw)
        entries.append({
            "id": slug,
            "path": f"objects/{slug}.json",
            "sha256": hashlib.sha256(raw).hexdigest(),
            "bytes": len(raw),
            "license": "CC0-1.0",
        })

    bastion = {
        "schema": "chaos-vr-game/v1",
        "slug": "voxel-bastion",
        "license": "CC0-1.0",
        "chunk_size": 16,
        "max_triangles_per_eye": 400000,
        "night_duration_s": 240,
        "hotbar": ["Wall", "Emerald Beacon", "Pick"],
        "palette": {
            "sky": "#0F172A",
            "wall": "#526378",
            "beacon_primary": "#3C8527",
            "beacon_luminous": "#4ADE32",
        },
        "network_required": False,
    }
    b_raw = (json.dumps(bastion, indent=2, sort_keys=True) + "\n").encode("utf-8")
    b_out = obj_dir / "voxel-bastion.json"
    b_out.write_bytes(b_raw)
    entries.append({
        "id": "voxel-bastion",
        "path": "objects/voxel-bastion.json",
        "sha256": hashlib.sha256(b_raw).hexdigest(),
        "bytes": len(b_raw),
        "license": "CC0-1.0",
    })

    manifest = {
        "version": 1,
        "max_bytes": MAX_OFFLINE_BYTES,
        "objects": entries,
    }
    (cas_dir / "cas_manifest.json").write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")

    # Mirror into Android app assets so offline worlds ship inside APK.
    app_cas = ROOT / "app/src/main/assets/cas"
    if app_cas.exists():
        shutil.rmtree(app_cas)
    shutil.copytree(cas_dir, app_cas)
    print(f"Generated {len(entries)} CC0 CAS objects ({sum(e['bytes'] for e in entries)} bytes).")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
