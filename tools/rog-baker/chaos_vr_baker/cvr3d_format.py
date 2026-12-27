# SPDX-License-Identifier: MIT
"""Canonical .cvr3d sidecar container format with SHA-256 manifest and HMAC-SHA256 signature."""
from __future__ import annotations

import hashlib
import hmac
import json
import zipfile
from pathlib import Path

MAX_PARALLAX_DEG = 1.5
SCHEMA_VERSION = "cvr3d/v1"
DEFAULT_MODEL_ID = "depth-anything-v2-small"
ALLOWED_MODEL_IDS = frozenset({DEFAULT_MODEL_ID})


def _canonical_json(obj: dict) -> bytes:
    return json.dumps(obj, sort_keys=True, separators=(",", ":")).encode("utf-8")


def write_cvr3d_sidecar(
    out_path: Path,
    source_path: Path,
    depth_payload: bytes,
    signing_key: bytes,
    parallax_deg: float = 1.0,
    model_id: str = DEFAULT_MODEL_ID,
    codec: str = "hevc",
) -> dict:
    if not (0.0 <= parallax_deg <= MAX_PARALLAX_DEG):
        raise ValueError(f"parallax_deg {parallax_deg} outside safe range [0.0, {MAX_PARALLAX_DEG}]")
    if model_id not in ALLOWED_MODEL_IDS:
        raise ValueError(f"disallowed model_id {model_id!r}; only Apache-2.0 {sorted(ALLOWED_MODEL_IDS)} allowed")
    if len(signing_key) < 16:
        raise ValueError("signing_key must be at least 16 bytes")

    source_sha = hashlib.sha256(source_path.read_bytes()).hexdigest()
    payload_sha = hashlib.sha256(depth_payload).hexdigest()
    manifest = {
        "schema": SCHEMA_VERSION,
        "source_name": source_path.name,
        "source_sha256": source_sha,
        "model_id": model_id,
        "codec": codec,
        "parallax_deg": round(float(parallax_deg), 3),
        "payload_path": "depth_stream.bin",
        "payload_bytes": len(depth_payload),
        "payload_sha256": payload_sha,
    }
    sig_hex = hmac.new(signing_key, _canonical_json(manifest), hashlib.sha256).hexdigest()

    out_path.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(out_path, "w", compression=zipfile.ZIP_DEFLATED) as zf:
        for name, data in (
            ("manifest.json", _canonical_json(manifest)),
            ("signature.hmac", sig_hex.encode("ascii")),
            ("depth_stream.bin", depth_payload),
        ):
            zi = zipfile.ZipInfo(name, date_time=(2026, 1, 1, 0, 0, 0))
            zi.compress_type = zipfile.ZIP_DEFLATED
            zf.writestr(zi, data)
    return manifest


def verify_cvr3d_sidecar(sidecar_path: Path, signing_key: bytes) -> tuple[bool, str]:
    if not sidecar_path.is_file():
        return False, f"missing sidecar: {sidecar_path}"
    if len(signing_key) < 16:
        return False, "signing_key must be at least 16 bytes"
    try:
        with zipfile.ZipFile(sidecar_path, "r") as zf:
            names = set(zf.namelist())
            required = {"manifest.json", "signature.hmac", "depth_stream.bin"}
            if not required.issubset(names):
                return False, f"missing archive entries: {sorted(required - names)}"
            manifest_bytes = zf.read("manifest.json")
            sig_hex = zf.read("signature.hmac").decode("ascii").strip()
            payload = zf.read("depth_stream.bin")
    except (OSError, zipfile.BadZipFile, UnicodeDecodeError) as exc:
        return False, f"corrupt archive: {exc}"

    try:
        manifest = json.loads(manifest_bytes.decode("utf-8"))
    except (UnicodeDecodeError, json.JSONDecodeError) as exc:
        return False, f"invalid manifest JSON: {exc}"

    if manifest.get("schema") != SCHEMA_VERSION:
        return False, f"unsupported schema: {manifest.get('schema')!r}"
    model_id = manifest.get("model_id")
    if model_id not in ALLOWED_MODEL_IDS:
        return False, f"disallowed model_id: {model_id!r} (only Apache-2.0 {sorted(ALLOWED_MODEL_IDS)} allowed)"
    px = manifest.get("parallax_deg")
    if not isinstance(px, (int, float)) or not (0.0 <= px <= MAX_PARALLAX_DEG):
        return False, f"unsafe parallax_deg: {px!r}"

    expected_sig = hmac.new(signing_key, _canonical_json(manifest), hashlib.sha256).hexdigest()
    if not hmac.compare_digest(sig_hex, expected_sig):
        return False, "signature verification failed"

    if len(payload) != manifest.get("payload_bytes"):
        return False, "payload byte-length mismatch"
    if hashlib.sha256(payload).hexdigest() != manifest.get("payload_sha256"):
        return False, "payload SHA-256 mismatch"
    return True, "OK"
