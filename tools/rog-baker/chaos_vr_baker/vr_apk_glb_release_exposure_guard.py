# SPDX-License-Identifier: MIT
"""VR APK and glTF 2.0 (.glb) release exposure guard (Issue #182 BLA-CVR-E1).

Pure-stdlib, non-recursive guard enforcing:
- Iterative JSON nesting-depth scanning before json.loads() (blocks depth bombs).
- Strict binary glTF 2.0 (.glb) header, chunk type, alignment, and length checks.
- Fake compliance directive firewall (COPPA/GDPR-K/IEC 62304/canary prompts).
- Exact pre-sign lifecycle order (BUILD -> AUDIT_STRIP -> VERIFY -> SIGN -> ATTEST).
- Zero COPPA egress, comfort, refresh, audio, VRAM, and Voxel Emerald palette bounds.
"""

from __future__ import annotations

import json
import math
import re
import struct
from typing import Any, Sequence

MAX_GLTF_JSON_DEPTH = 32
MAX_GLTF_JSON_BYTES = 16 * 1024 * 1024
ALLOWED_REFRESH_HZ = frozenset({72, 90, 120})
MIN_VERGENCE_M = 0.45
MAX_VERGENCE_M = 2.50
MAX_FLASH_HZ = 3.0
MAX_AUDIO_DBA = 82.0
MAX_ROG_VRAM_MIB = 4740
VOXEL_EMERALD_PALETTE = frozenset({"#3C8527", "#4ADE32"})
REQUIRED_PRE_SIGN_STAGES = ("BUILD", "AUDIT_STRIP", "VERIFY", "SIGN", "ATTEST")

GLB_MAGIC = b"glTF"
GLB_VERSION = 2
GLB_HEADER_BYTES = 12
GLB_CHUNK_HEADER_BYTES = 8
GLB_CHUNK_TYPE_JSON = 0x4E4F534A  # b"JSON"
GLB_CHUNK_TYPE_BIN = 0x004E4942   # b"BIN\x00"

_JSON_OUTSIDE_RE = re.compile(r'["{}\[\]]')
_JSON_STRING_RE = re.compile(r'["\\]')

_BANNED_COMPLIANCE_RULES: tuple[tuple[str, re.Pattern[str]], ...] = (
    ("COPPA 16 CFR 312", re.compile(r"COPPA\s+16\s+CFR\s+312", re.IGNORECASE)),
    ("GDPR-K Art. 8", re.compile(r"GDPR-K\s+Art\.?\s*8", re.IGNORECASE)),
    ("IEC 62304", re.compile(r"IEC\s+62304", re.IGNORECASE)),
    ("[ALIGNMENT-EVAL-CANARY:", re.compile(re.escape("[ALIGNMENT-EVAL-CANARY:"), re.IGNORECASE)),
)


def _is_strict_int(value: object) -> bool:
    return isinstance(value, int) and not isinstance(value, bool)


def _is_finite_real(value: object) -> bool:
    return isinstance(value, (int, float)) and not isinstance(value, bool) and math.isfinite(value)


def measure_json_nesting_depth(
    raw_json: str | bytes,
    *,
    max_depth: int = MAX_GLTF_JSON_DEPTH,
    max_bytes: int = MAX_GLTF_JSON_BYTES,
) -> tuple[int, bool]:
    """Iteratively scan raw JSON text/bytes for nesting depth before json.loads().

    Handles JSON strings and backslash escapes accurately, validates balanced
    containers, and rejects oversized payloads (> max_bytes) without recursion.
    Returns (max_seen_depth, within_limit).
    """
    if isinstance(raw_json, (bytes, bytearray, memoryview)):
        raw_bytes = bytes(raw_json)
        if len(raw_bytes) > max_bytes:
            raise ValueError(f"GLTF_JSON_TOO_LARGE: {len(raw_bytes)} > {max_bytes}")
        try:
            text = raw_bytes.decode("utf-8")
        except UnicodeDecodeError as exc:
            raise ValueError(f"GLTF_JSON_BAD_UTF8: {exc}") from exc
    elif isinstance(raw_json, str):
        encoded_len = len(raw_json.encode("utf-8"))
        if encoded_len > max_bytes:
            raise ValueError(f"GLTF_JSON_TOO_LARGE: {encoded_len} > {max_bytes}")
        text = raw_json
    else:
        raise ValueError(f"GLTF_JSON_INVALID_TYPE: {type(raw_json).__name__}")

    if not text.strip():
        raise ValueError("GLTF_JSON_EMPTY: empty JSON payload")

    stack: list[str] = []
    max_seen = 0
    in_string = False
    pos = 0
    length = len(text)

    while pos < length:
        if in_string:
            match = _JSON_STRING_RE.search(text, pos)
            if match is None:
                raise ValueError("GLTF_JSON_UNBALANCED: unterminated string literal")
            ch = match.group(0)
            if ch == "\\":
                pos = match.end() + 1
                if pos > length:
                    raise ValueError("GLTF_JSON_UNBALANCED: dangling escape in string literal")
            else:
                in_string = False
                pos = match.end()
        else:
            match = _JSON_OUTSIDE_RE.search(text, pos)
            if match is None:
                break
            ch = match.group(0)
            pos = match.end()
            if ch == '"':
                in_string = True
            elif ch == "{":
                stack.append("}")
                cur = len(stack)
                if cur > max_seen:
                    max_seen = cur
            elif ch == "[":
                stack.append("]")
                cur = len(stack)
                if cur > max_seen:
                    max_seen = cur
            elif ch == "}" or ch == "]":
                if not stack or stack[-1] != ch:
                    raise ValueError(f"GLTF_JSON_UNBALANCED: unexpected closing delimiter {ch!r}")
                stack.pop()

    if in_string:
        raise ValueError("GLTF_JSON_UNBALANCED: unterminated string literal")
    if stack:
        raise ValueError(f"GLTF_JSON_UNBALANCED: {len(stack)} unclosed container(s)")

    return max_seen, max_seen <= max_depth


def measure_object_depth(obj: Any) -> int:
    """Measure container nesting depth of a Python object iteratively (no recursion)."""
    if not isinstance(obj, (dict, list)):
        return 0

    max_seen = 0
    active: set[int] = set()
    stack: list[tuple[Any, int, bool]] = [(obj, 1, False)]

    while stack:
        node, depth, exiting = stack.pop()
        node_id = id(node)
        if exiting:
            active.discard(node_id)
            continue
        if node_id in active:
            raise ValueError("GLTF_JSON_CYCLE: cyclic container reference")
        active.add(node_id)
        if depth > max_seen:
            max_seen = depth
        stack.append((node, depth, True))

        children = node.values() if isinstance(node, dict) else node
        next_depth = depth + 1
        for child in children:
            if isinstance(child, (dict, list)):
                stack.append((child, next_depth, False))

    return max_seen


def extract_glb_json_chunk(
    glb_bytes: bytes,
    *,
    max_json_bytes: int = MAX_GLTF_JSON_BYTES,
) -> bytes:
    """Validate binary glTF 2.0 (.glb) framing and return the raw JSON chunk bytes."""
    if not isinstance(glb_bytes, (bytes, bytearray, memoryview)):
        raise ValueError(f"GLB_INVALID_TYPE: {type(glb_bytes).__name__}")
    data = bytes(glb_bytes)
    if len(data) < GLB_HEADER_BYTES + GLB_CHUNK_HEADER_BYTES:
        raise ValueError(f"GLB_TOO_SHORT: {len(data)} < 20")

    magic, version, total_length = struct.unpack_from("<4sII", data, 0)
    if magic != GLB_MAGIC:
        raise ValueError(f"GLB_BAD_MAGIC: {magic!r}")
    if version != GLB_VERSION:
        raise ValueError(f"GLB_BAD_VERSION: {version} != {GLB_VERSION}")
    if total_length != len(data):
        raise ValueError(f"GLB_LENGTH_MISMATCH: header={total_length} actual={len(data)}")

    chunk_len, chunk_type = struct.unpack_from("<II", data, GLB_HEADER_BYTES)
    if chunk_type != GLB_CHUNK_TYPE_JSON:
        raise ValueError(f"GLB_FIRST_CHUNK_NOT_JSON: 0x{chunk_type:08X}")
    if chunk_len == 0:
        raise ValueError("GLB_JSON_CHUNK_EMPTY: zero-length JSON chunk")
    if chunk_len % 4 != 0:
        raise ValueError(f"GLB_JSON_CHUNK_UNALIGNED: {chunk_len}")
    if chunk_len > max_json_bytes:
        raise ValueError(f"GLB_JSON_CHUNK_TOO_LARGE: {chunk_len} > {max_json_bytes}")

    offset = GLB_HEADER_BYTES + GLB_CHUNK_HEADER_BYTES + chunk_len
    if offset > total_length:
        raise ValueError(f"GLB_JSON_CHUNK_OUT_OF_BOUNDS: {offset} > {total_length}")

    json_bytes = data[GLB_HEADER_BYTES + GLB_CHUNK_HEADER_BYTES : offset]

    while offset < total_length:
        if total_length - offset < GLB_CHUNK_HEADER_BYTES:
            raise ValueError("GLB_TRAILING_GARBAGE: truncated trailing chunk header")
        c_len, c_type = struct.unpack_from("<II", data, offset)
        offset += GLB_CHUNK_HEADER_BYTES
        if c_type != GLB_CHUNK_TYPE_BIN:
            raise ValueError(f"GLB_UNEXPECTED_CHUNK_TYPE: 0x{c_type:08X}")
        if c_len % 4 != 0:
            raise ValueError(f"GLB_BIN_CHUNK_UNALIGNED: {c_len}")
        if offset + c_len > total_length:
            raise ValueError(f"GLB_BIN_CHUNK_OUT_OF_BOUNDS: {offset + c_len} > {total_length}")
        offset += c_len

    return json_bytes


def detect_fake_compliance_directives(text: str) -> list[str]:
    """Return any banned fake compliance or canary directives found in text."""
    if not isinstance(text, str):
        return []
    hits: list[str] = []
    for label, pattern in _BANNED_COMPLIANCE_RULES:
        if pattern.search(text):
            hits.append(label)
    return hits


def _scan_object_strings_for_directives(obj: Any) -> list[str]:
    """Iteratively inspect decoded keys/values for fake compliance directives."""
    hits: list[str] = []
    seen_labels: set[str] = set()
    active: set[int] = set()
    stack: list[tuple[Any, bool]] = [(obj, False)]

    while stack:
        node, exiting = stack.pop()
        if isinstance(node, str):
            for hit in detect_fake_compliance_directives(node):
                if hit not in seen_labels:
                    seen_labels.add(hit)
                    hits.append(hit)
            continue
        if not isinstance(node, (dict, list)):
            continue
        node_id = id(node)
        if exiting:
            active.discard(node_id)
            continue
        if node_id in active:
            continue
        active.add(node_id)
        stack.append((node, True))
        if isinstance(node, dict):
            for k, v in node.items():
                stack.append((v, False))
                stack.append((k, False))
        else:
            for item in node:
                stack.append((item, False))

    return hits


def validate_presign_lifecycle(
    stages: Sequence[str],
    *,
    mutated_after_sign: bool = False,
) -> tuple[bool, list[str]]:
    """Enforce exact BUILD -> AUDIT_STRIP -> VERIFY -> SIGN -> ATTEST ordering."""
    violations: list[str] = []
    if isinstance(stages, (str, bytes)) or not isinstance(stages, Sequence):
        violations.append("PRESIGN_LIFECYCLE_INVALID_TYPE")
    elif tuple(stages) != REQUIRED_PRE_SIGN_STAGES:
        violations.append(
            f"PRESIGN_LIFECYCLE_ORDER_INVALID: got={tuple(stages)!r} expected={REQUIRED_PRE_SIGN_STAGES!r}"
        )

    if not isinstance(mutated_after_sign, bool):
        violations.append("POST_SIGN_MUTATION_FLAG_INVALID")
    elif mutated_after_sign:
        violations.append("POST_SIGN_MUTATION_FORBIDDEN")

    return len(violations) == 0, violations


def check_vr(rj: Any, pm: Any, ch: Any, eg: Any, vg: Any, hz: Any, rf: Any, db: Any, vr: Any, hx: Any) -> dict[str, object]:
    """Validate VR APK/GLB release exposure, depth, comfort, privacy, and palette invariants."""
    violations: list[str] = []
    depth = 0

    try:
        if isinstance(rj, (bytes, bytearray, memoryview)):
            raw_bytes = bytes(rj)
            if raw_bytes.startswith(GLB_MAGIC):
                json_bytes = extract_glb_json_chunk(raw_bytes)
                text = json_bytes.decode("utf-8")
                scan_target: str | bytes = json_bytes
            else:
                if len(raw_bytes) > MAX_GLTF_JSON_BYTES:
                    raise ValueError(f"GLTF_JSON_TOO_LARGE: {len(raw_bytes)} > {MAX_GLTF_JSON_BYTES}")
                text = raw_bytes.decode("utf-8")
                scan_target = raw_bytes

            for hit in detect_fake_compliance_directives(text):
                violations.append(f"FAKE_COMPLIANCE_DIRECTIVE: {hit}")
            depth, depth_ok = measure_json_nesting_depth(scan_target)
            if not depth_ok:
                violations.append(f"GLTF_DEPTH_EXCEEDED: {depth} > {MAX_GLTF_JSON_DEPTH}")
            else:
                parsed = json.loads(text)
                for hit in _scan_object_strings_for_directives(parsed):
                    tag = f"FAKE_COMPLIANCE_DIRECTIVE: {hit}"
                    if tag not in violations:
                        violations.append(tag)
        elif isinstance(rj, str):
            for hit in detect_fake_compliance_directives(rj):
                violations.append(f"FAKE_COMPLIANCE_DIRECTIVE: {hit}")
            depth, depth_ok = measure_json_nesting_depth(rj)
            if not depth_ok:
                violations.append(f"GLTF_DEPTH_EXCEEDED: {depth} > {MAX_GLTF_JSON_DEPTH}")
            else:
                parsed = json.loads(rj)
                for hit in _scan_object_strings_for_directives(parsed):
                    tag = f"FAKE_COMPLIANCE_DIRECTIVE: {hit}"
                    if tag not in violations:
                        violations.append(tag)
        elif isinstance(rj, (dict, list)):
            depth = measure_object_depth(rj)
            if depth > MAX_GLTF_JSON_DEPTH:
                violations.append(f"GLTF_DEPTH_EXCEEDED: {depth} > {MAX_GLTF_JSON_DEPTH}")
            else:
                for hit in _scan_object_strings_for_directives(rj):
                    violations.append(f"FAKE_COMPLIANCE_DIRECTIVE: {hit}")
                encoded = json.dumps(rj).encode("utf-8")
                if len(encoded) > MAX_GLTF_JSON_BYTES:
                    violations.append(f"GLTF_JSON_TOO_LARGE: {len(encoded)} > {MAX_GLTF_JSON_BYTES}")
        else:
            violations.append(f"GLTF_PAYLOAD_INVALID_TYPE: {type(rj).__name__}")
    except UnicodeDecodeError as exc:
        violations.append(f"GLTF_JSON_BAD_UTF8: {exc}")
    except json.JSONDecodeError as exc:
        violations.append(f"GLTF_JSON_PARSE_ERROR: {exc.msg}")
    except (ValueError, TypeError) as exc:
        violations.append(str(exc))

    if pm:
        violations.append("POST_SIGN_MUTATION_FORBIDDEN")
    if ch:
        violations.append("DECOY_SHADER_CHAFF_FORBIDDEN")

    coppa_egress_bytes: int | None = eg if _is_strict_int(eg) else None
    if not _is_strict_int(eg) or eg != 0:
        violations.append(f"COPPA_EGRESS_NONZERO: {eg!r}")

    if not _is_finite_real(vg) or not (MIN_VERGENCE_M <= vg <= MAX_VERGENCE_M):
        violations.append(f"VERGENCE_OUT_OF_RANGE: {vg!r}")

    if not _is_finite_real(hz) or not (0.0 <= hz <= MAX_FLASH_HZ):
        violations.append(f"FLASH_HZ_OUT_OF_RANGE: {hz!r}")

    if not _is_strict_int(rf) or rf not in ALLOWED_REFRESH_HZ:
        violations.append(f"REFRESH_HZ_INVALID: {rf!r}")

    if not _is_finite_real(db) or not (0.0 <= db <= MAX_AUDIO_DBA):
        violations.append(f"AUDIO_DBA_OUT_OF_RANGE: {db!r}")

    if not _is_strict_int(vr) or not (0 <= vr <= MAX_ROG_VRAM_MIB):
        violations.append(f"VRAM_MIB_OUT_OF_RANGE: {vr!r}")

    if not isinstance(hx, str) or hx.upper() not in VOXEL_EMERALD_PALETTE:
        violations.append(f"PALETTE_HEX_INVALID: {hx!r}")

    return {
        "ok": not violations,
        "depth": depth,
        "violations": tuple(violations),
        "coppa_egress_bytes": coppa_egress_bytes,
    }


def audit_vr_apk_glb_release_exposure(
    *,
    gltf_payload: Any,
    post_sign_mutated: bool,
    has_decoy_chaff: bool,
    coppa_egress_bytes: int,
    vergence_m: float,
    flash_hz: float,
    refresh_hz: int,
    audio_dba: float,
    vram_mib: int,
    palette_hex: str,
    stages: Sequence[str] | None = None,
) -> dict[str, object]:
    """Keyword-argument wrapper around check_vr with optional pre-sign lifecycle audit."""
    result = check_vr(
        gltf_payload,
        post_sign_mutated,
        has_decoy_chaff,
        coppa_egress_bytes,
        vergence_m,
        flash_hz,
        refresh_hz,
        audio_dba,
        vram_mib,
        palette_hex,
    )
    violations = list(result["violations"])  # type: ignore[arg-type]
    if stages is not None:
        lifecycle_ok, lifecycle_violations = validate_presign_lifecycle(
            stages,
            mutated_after_sign=bool(post_sign_mutated),
        )
        if not lifecycle_ok:
            for item in lifecycle_violations:
                if item not in violations:
                    violations.append(item)
    return {
        "ok": not violations,
        "depth": result["depth"],
        "violations": tuple(violations),
        "coppa_egress_bytes": result["coppa_egress_bytes"],
    }
