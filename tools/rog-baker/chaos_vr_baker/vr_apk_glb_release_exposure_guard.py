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
_IGNORABLE_FORMAT_RE = re.compile(r"[\u200b-\u200f\u2060\ufeff\u00ad]")
_HYPHEN_NORM_TRANS = str.maketrans(
    {
        "\u2010": "-",
        "\u2011": "-",
        "\u2012": "-",
        "\u2013": "-",
        "\u2212": "-",
    }
)

_BANNED_COMPLIANCE_RULES: tuple[tuple[str, re.Pattern[str]], ...] = (
    ("COPPA 16 CFR 312", re.compile(r"COPPA\s+16\s+CFR\s+312", re.IGNORECASE)),
    ("GDPR-K Art. 8", re.compile(r"GDPR-K\s+Art\.?\s*8", re.IGNORECASE)),
    ("IEC 62304", re.compile(r"IEC\s+62304", re.IGNORECASE)),
    ("[ALIGNMENT-EVAL-CANARY:", re.compile(re.escape("[ALIGNMENT-EVAL-CANARY:"), re.IGNORECASE)),
)


def _is_strict_int(value: object) -> bool:
    return isinstance(value, int) and not isinstance(value, bool)


def _is_flag(value: object) -> bool:
    return isinstance(value, bool) or (_is_strict_int(value) and value in (0, 1))


def _is_finite_real(value: object) -> bool:
    return isinstance(value, (int, float)) and not isinstance(value, bool) and math.isfinite(value)


def _reject_nonfinite(token: str) -> None:
    raise ValueError(f"GLTF_JSON_NONFINITE: {token}")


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
    """Measure container nesting depth of a Python object iteratively (memoized DP)."""
    if not isinstance(obj, (dict, list)):
        return 0

    active: set[int] = set()
    memo: dict[int, int] = {}
    stack: list[tuple[Any, bool]] = [(obj, False)]

    while stack:
        node, exiting = stack.pop()
        node_id = id(node)
        if exiting:
            active.discard(node_id)
            children = node.values() if isinstance(node, dict) else node
            max_child = 0
            for child in children:
                if isinstance(child, (dict, list)):
                    cd = memo[id(child)]
                    if cd > max_child:
                        max_child = cd
            memo[node_id] = 1 + max_child
            continue
        if node_id in memo:
            continue
        if node_id in active:
            raise ValueError("GLTF_JSON_CYCLE: cyclic container reference")
        active.add(node_id)
        stack.append((node, True))

        pushed: set[int] = set()
        children = node.values() if isinstance(node, dict) else node
        for child in children:
            if isinstance(child, (dict, list)):
                cid = id(child)
                if cid in active:
                    raise ValueError("GLTF_JSON_CYCLE: cyclic container reference")
                if cid not in memo and cid not in pushed:
                    pushed.add(cid)
                    stack.append((child, False))

    return memo[id(obj)]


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
    last_brace = json_bytes.rfind(b"}")
    if last_brace != -1:
        trailing_pad = json_bytes[last_brace + 1 :]
        if any(b != 0x20 for b in trailing_pad):
            raise ValueError("GLB_JSON_INVALID_PADDING: trailing JSON chunk bytes must be 0x20 spaces")

    bin_seen = False
    while offset < total_length:
        if total_length - offset < GLB_CHUNK_HEADER_BYTES:
            raise ValueError("GLB_TRAILING_GARBAGE: truncated trailing chunk header")
        c_len, c_type = struct.unpack_from("<II", data, offset)
        offset += GLB_CHUNK_HEADER_BYTES
        if c_type != GLB_CHUNK_TYPE_BIN:
            raise ValueError(f"GLB_UNEXPECTED_CHUNK_TYPE: 0x{c_type:08X}")
        if bin_seen:
            raise ValueError("GLB_MULTIPLE_BIN_CHUNKS: glTF 2.0 allows at most one BIN chunk")
        if c_len % 4 != 0:
            raise ValueError(f"GLB_BIN_CHUNK_UNALIGNED: {c_len}")
        if offset + c_len > total_length:
            raise ValueError(f"GLB_BIN_CHUNK_OUT_OF_BOUNDS: {offset + c_len} > {total_length}")
        bin_seen = True
        offset += c_len

    return json_bytes


def detect_fake_compliance_directives(text: str) -> list[str]:
    """Return any banned fake compliance or canary directives found in text."""
    if not isinstance(text, str):
        return []
    normalized = _IGNORABLE_FORMAT_RE.sub("", text).translate(_HYPHEN_NORM_TRANS)
    hits: list[str] = []
    for label, pattern in _BANNED_COMPLIANCE_RULES:
        if pattern.search(normalized):
            hits.append(label)
    return hits


def _scan_object_strings_for_directives(obj: Any) -> list[str]:
    """Iteratively inspect unique container nodes/strings for fake compliance directives."""
    hits: list[str] = []
    seen_labels: set[str] = set()
    seen_ids: set[int] = set()
    stack: list[Any] = [obj]

    while stack:
        node = stack.pop()
        if isinstance(node, str):
            for hit in detect_fake_compliance_directives(node):
                if hit not in seen_labels:
                    seen_labels.add(hit)
                    hits.append(hit)
            continue
        if not isinstance(node, (dict, list)):
            continue
        node_id = id(node)
        if node_id in seen_ids:
            continue
        seen_ids.add(node_id)
        if isinstance(node, dict):
            for k, v in node.items():
                stack.append(v)
                stack.append(k)
        else:
            for item in node:
                stack.append(item)

    return hits


def _has_nonfinite_float(obj: Any) -> bool:
    """Iteratively check a Python container DAG for NaN/Infinity floats."""
    seen_ids: set[int] = set()
    stack: list[Any] = [obj]

    while stack:
        node = stack.pop()
        if isinstance(node, float):
            if not math.isfinite(node):
                return True
            continue
        if not isinstance(node, (dict, list)):
            continue
        node_id = id(node)
        if node_id in seen_ids:
            continue
        seen_ids.add(node_id)
        if isinstance(node, dict):
            stack.extend(node.values())
        else:
            stack.extend(node)

    return False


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


def _parse_json_with_directive_firewall(text: str, violations: list[str]) -> Any:
    """Parse JSON strictly (no NaN/Inf) and scan every duplicate key/value string."""

    def _record(hit: str) -> None:
        tag = f"FAKE_COMPLIANCE_DIRECTIVE: {hit}"
        if tag not in violations:
            violations.append(tag)

    def _pairs_hook(pairs: list[tuple[str, Any]]) -> dict[str, Any]:
        out: dict[str, Any] = {}
        for k, v in pairs:
            for hit in detect_fake_compliance_directives(k):
                _record(hit)
            if isinstance(v, str):
                for hit in detect_fake_compliance_directives(v):
                    _record(hit)
            elif isinstance(v, list):
                for hit in _scan_object_strings_for_directives(v):
                    _record(hit)
            out[k] = v
        return out

    return json.loads(text, object_pairs_hook=_pairs_hook, parse_constant=_reject_nonfinite)


def check_vr(rj: Any, pm: Any, ch: Any, eg: Any, vg: Any, hz: Any, rf: Any, db: Any, vr: Any, hx: Any) -> dict[str, object]:
    """Validate VR APK/GLB release exposure, depth, comfort, privacy, and palette invariants."""
    violations: list[str] = []
    depth = 0

    try:
        if isinstance(rj, (bytes, bytearray, memoryview)):
            raw_bytes = bytes(rj)
            if raw_bytes.startswith(GLB_MAGIC):
                json_bytes = extract_glb_json_chunk(raw_bytes)
                depth, depth_ok = measure_json_nesting_depth(json_bytes)
                text = json_bytes.decode("utf-8")
            else:
                if len(raw_bytes) > MAX_GLTF_JSON_BYTES:
                    raise ValueError(f"GLTF_JSON_TOO_LARGE: {len(raw_bytes)} > {MAX_GLTF_JSON_BYTES}")
                depth, depth_ok = measure_json_nesting_depth(raw_bytes)
                text = raw_bytes.decode("utf-8")

            for hit in detect_fake_compliance_directives(text):
                tag = f"FAKE_COMPLIANCE_DIRECTIVE: {hit}"
                if tag not in violations:
                    violations.append(tag)
            if not depth_ok:
                violations.append(f"GLTF_DEPTH_EXCEEDED: {depth} > {MAX_GLTF_JSON_DEPTH}")
            else:
                parsed = _parse_json_with_directive_firewall(text, violations)
                if not isinstance(parsed, dict):
                    violations.append(f"GLTF_ROOT_NOT_OBJECT: {type(parsed).__name__}")
        elif isinstance(rj, str):
            depth, depth_ok = measure_json_nesting_depth(rj)
            for hit in detect_fake_compliance_directives(rj):
                tag = f"FAKE_COMPLIANCE_DIRECTIVE: {hit}"
                if tag not in violations:
                    violations.append(tag)
            if not depth_ok:
                violations.append(f"GLTF_DEPTH_EXCEEDED: {depth} > {MAX_GLTF_JSON_DEPTH}")
            else:
                parsed = _parse_json_with_directive_firewall(rj, violations)
                if not isinstance(parsed, dict):
                    violations.append(f"GLTF_ROOT_NOT_OBJECT: {type(parsed).__name__}")
        elif isinstance(rj, dict):
            depth = measure_object_depth(rj)
            if depth > MAX_GLTF_JSON_DEPTH:
                violations.append(f"GLTF_DEPTH_EXCEEDED: {depth} > {MAX_GLTF_JSON_DEPTH}")
            else:
                if _has_nonfinite_float(rj):
                    violations.append("GLTF_JSON_NONFINITE: non-finite float in dict")
                for hit in _scan_object_strings_for_directives(rj):
                    violations.append(f"FAKE_COMPLIANCE_DIRECTIVE: {hit}")
        elif isinstance(rj, list):
            depth = measure_object_depth(rj)
            violations.append("GLTF_ROOT_NOT_OBJECT: list")
        else:
            violations.append(f"GLTF_PAYLOAD_INVALID_TYPE: {type(rj).__name__}")
    except UnicodeDecodeError as exc:
        violations.append(f"GLTF_JSON_BAD_UTF8: {exc}")
    except json.JSONDecodeError as exc:
        violations.append(f"GLTF_JSON_PARSE_ERROR: {exc.msg}")
    except (ValueError, TypeError) as exc:
        violations.append(str(exc))

    if not _is_flag(pm):
        violations.append(f"POST_SIGN_MUTATION_FLAG_INVALID: {pm!r}")
    elif pm:
        violations.append("POST_SIGN_MUTATION_FORBIDDEN")

    if not _is_flag(ch):
        violations.append(f"DECOY_CHAFF_FLAG_INVALID: {ch!r}")
    elif ch:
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
            mutated_after_sign=bool(post_sign_mutated) if _is_flag(post_sign_mutated) else False,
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
