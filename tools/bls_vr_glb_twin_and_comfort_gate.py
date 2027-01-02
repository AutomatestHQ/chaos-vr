# SPDX-License-Identifier: MIT
"""VR glTF/GLB digital-twin placement, comfort, and bilingual viseme gate (Issue #186 BLS-CVR-E1).

Pure-stdlib, non-recursive validator covering:
- Binary glTF 2.0 (.glb) header and chunk validation.
- Iterative JSON nesting-depth measurement (immune to RecursionError depth bombs).
- VR comfort, refresh, audio, COPPA zero-egress, VRAM, and zero synthetic-yaw gates.
- Bilingual EN + Egyptian Arabic bilabial viseme compilation (ADR-BLS-003 / ADR-BLS-007).
- 15-viseme rig completeness, open-vowel zero-blink enforcement, and dielectric IOR check.
"""

from __future__ import annotations

import json
import math
import re
import struct
import unicodedata
from typing import Any

MAX_GLTF_JSON_DEPTH = 32
MAX_GLTF_JSON_BYTES = 16 * 1024 * 1024
REQUIRED_VISEME_TARGETS = (
    "Rest",
    "Mm",
    "Fv",
    "Th",
    "L",
    "R",
    "S",
    "Sh",
    "K",
    "Ee",
    "Eh",
    "Ah",
    "Oh",
    "Ooh",
    "BrowUp",
)
OPEN_VOWEL_VISEMES = frozenset({"Ee", "Eh", "Ah", "Oh", "Ooh"})
EYEGLASSES_DIELECTRIC_IOR = 1.52
ALLOWED_REFRESH_HZ = frozenset({72, 90, 120})
MAX_ROG_VRAM_MIB = 4740

GLB_MAGIC = b"glTF"
GLB_VERSION = 2
GLB_HEADER_BYTES = 12
GLB_CHUNK_HEADER_BYTES = 8
GLB_CHUNK_TYPE_JSON = 0x4E4F534A  # b"JSON"
GLB_CHUNK_TYPE_BIN = 0x004E4942   # b"BIN\x00"

_JSON_OUTSIDE_RE = re.compile(r'["{}\[\]]')
_JSON_STRING_RE = re.compile(r'["\\]')

_SINGLE_CHAR_VISEME_MAP: dict[str, str] = {
    "m": "Mm",
    "b": "Mm",
    "p": "Mm",
    "\u0645": "Mm",  # م
    "\u0628": "Mm",  # ب
    "\u067e": "Mm",  # پ
    "f": "Fv",
    "v": "Fv",
    "\u0641": "Fv",  # ف
    "w": "Ooh",
    "u": "Ooh",
    "\u0648": "Ooh",  # و
    "\u0624": "Ooh",  # ؤ
    "\u062b": "Th",  # ث
    "\u0630": "Th",  # ذ
    "\u0638": "Th",  # ظ
    "\u0634": "Sh",  # ش
    "s": "S",
    "z": "S",
    "c": "S",
    "\u0633": "S",  # س
    "\u0635": "S",  # ص
    "\u0632": "S",  # ز
    "l": "L",
    "\u0644": "L",  # ل
    "r": "R",
    "\u0631": "R",  # ر
    "k": "K",
    "g": "K",
    "q": "K",
    "t": "K",
    "d": "K",
    "n": "K",
    "h": "K",
    "j": "Sh",
    "x": "S",
    "\u0643": "K",  # ك
    "\u0642": "K",  # ق
    "\u062e": "K",  # خ
    "\u063a": "K",  # غ
    "\u062a": "K",  # ت
    "\u062f": "K",  # د
    "\u0637": "K",  # ط
    "\u0636": "K",  # ض
    "\u0646": "K",  # ن
    "\u0647": "K",  # ه
    "\u062d": "K",  # ح
    "\u062c": "Sh",  # ج
    "a": "Ah",
    "\u0627": "Ah",  # ا
    "\u0623": "Ah",  # أ
    "\u0625": "Ah",  # إ
    "\u0622": "Ah",  # آ
    "\u0639": "Ah",  # ع
    "\u0649": "Ah",  # ى
    "\u064e": "Ah",  # fatha
    "\u064b": "Ah",  # fathatan
    "\u0670": "Ah",  # dagger alif
    "e": "Eh",
    "\u0629": "Eh",  # ة
    "i": "Ee",
    "y": "Ee",
    "\u064a": "Ee",  # ي
    "\u0626": "Ee",  # ئ
    "\u0650": "Ee",  # kasra
    "\u064d": "Ee",  # kasratan
    "o": "Oh",
    "\u064f": "Oh",  # damma
    "\u064c": "Oh",  # dammatan
}


def _is_strict_int(value: object) -> bool:
    return isinstance(value, int) and not isinstance(value, bool)


def _is_finite_real(value: object) -> bool:
    return isinstance(value, (int, float)) and not isinstance(value, bool) and math.isfinite(value)


def _reject_nonfinite(token: str) -> None:
    raise ValueError(f"GLTF_JSON_NONFINITE: {token}")


def _has_nonfinite_float(obj: Any) -> bool:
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
        nid = id(node)
        if nid in seen_ids:
            continue
        seen_ids.add(nid)
        if isinstance(node, dict):
            stack.extend(node.values())
        else:
            stack.extend(node)
    return False


def _json_depth(obj: Any) -> int:
    """Iteratively compute nesting depth matching Issue #186 semantics (memoized DP).

    {} -> 0, [] -> 0, {"asset": {"version": "2.0"}} -> 2, 36 nested dicts -> 36.
    """
    if not isinstance(obj, (dict, list)) or len(obj) == 0:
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
                if isinstance(child, (dict, list)) and len(child) > 0:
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
            if isinstance(child, (dict, list)) and len(child) > 0:
                cid = id(child)
                if cid in active:
                    raise ValueError("GLTF_JSON_CYCLE: cyclic container reference")
                if cid not in memo and cid not in pushed:
                    pushed.add(cid)
                    stack.append((child, False))

    return memo[id(obj)]


def _extract_glb_json_chunk(glb_bytes: bytes, *, max_json_bytes: int = MAX_GLTF_JSON_BYTES) -> bytes:
    """Validate binary glTF 2.0 (.glb) container header/chunks and return JSON bytes."""
    if len(glb_bytes) < GLB_HEADER_BYTES + GLB_CHUNK_HEADER_BYTES:
        raise ValueError(f"GLB_TOO_SHORT: {len(glb_bytes)} < 20")

    magic, version, total_length = struct.unpack_from("<4sII", glb_bytes, 0)
    if magic != GLB_MAGIC:
        raise ValueError(f"GLB_BAD_MAGIC: {magic!r}")
    if version != GLB_VERSION:
        raise ValueError(f"GLB_BAD_VERSION: {version} != {GLB_VERSION}")
    if total_length != len(glb_bytes):
        raise ValueError(f"GLB_LENGTH_MISMATCH: header={total_length} actual={len(glb_bytes)}")

    chunk_len, chunk_type = struct.unpack_from("<II", glb_bytes, GLB_HEADER_BYTES)
    if chunk_type != GLB_CHUNK_TYPE_JSON:
        raise ValueError(f"GLB_FIRST_CHUNK_NOT_JSON: 0x{chunk_type:08X}")
    if chunk_len == 0 or chunk_len % 4 != 0:
        raise ValueError(f"GLB_JSON_CHUNK_INVALID_LEN: {chunk_len}")
    if chunk_len > max_json_bytes:
        raise ValueError(f"GLB_JSON_CHUNK_TOO_LARGE: {chunk_len} > {max_json_bytes}")

    offset = GLB_HEADER_BYTES + GLB_CHUNK_HEADER_BYTES + chunk_len
    if offset > total_length:
        raise ValueError(f"GLB_JSON_CHUNK_OUT_OF_BOUNDS: {offset} > {total_length}")

    json_bytes = glb_bytes[GLB_HEADER_BYTES + GLB_CHUNK_HEADER_BYTES : offset]
    last_brace = json_bytes.rfind(b"}")
    if last_brace != -1:
        trailing_pad = json_bytes[last_brace + 1 :]
        if any(b != 0x20 for b in trailing_pad):
            raise ValueError("GLB_JSON_INVALID_PADDING: trailing JSON chunk bytes must be 0x20 spaces")

    bin_seen = False
    while offset < total_length:
        if total_length - offset < GLB_CHUNK_HEADER_BYTES:
            raise ValueError("GLB_TRAILING_GARBAGE: truncated trailing chunk header")
        c_len, c_type = struct.unpack_from("<II", glb_bytes, offset)
        offset += GLB_CHUNK_HEADER_BYTES
        if c_type != GLB_CHUNK_TYPE_BIN:
            raise ValueError(f"GLB_UNEXPECTED_CHUNK_TYPE: 0x{c_type:08X}")
        if bin_seen:
            raise ValueError("GLB_MULTIPLE_BIN_CHUNKS: glTF 2.0 allows at most one BIN chunk")
        if c_len % 4 != 0 or offset + c_len > total_length:
            raise ValueError(f"GLB_BIN_CHUNK_OUT_OF_BOUNDS: offset={offset} len={c_len}")
        bin_seen = True
        offset += c_len

    return json_bytes


def _scan_json_depth(raw_json: str, *, max_bytes: int = MAX_GLTF_JSON_BYTES) -> int:
    """Iteratively scan raw JSON string nesting depth and bracket balance."""
    encoded_len = len(raw_json.encode("utf-8"))
    if encoded_len > max_bytes:
        raise ValueError(f"GLTF_JSON_TOO_LARGE: {encoded_len} > {max_bytes}")
    if not raw_json.strip():
        raise ValueError("GLTF_JSON_EMPTY: empty JSON payload")

    stack: list[str] = []
    max_seen = 0
    in_string = False
    pos = 0
    length = len(raw_json)

    while pos < length:
        if in_string:
            match = _JSON_STRING_RE.search(raw_json, pos)
            if match is None:
                raise ValueError("GLTF_JSON_UNBALANCED: unterminated string literal")
            if match.group(0) == "\\":
                pos = match.end() + 1
                if pos > length:
                    raise ValueError("GLTF_JSON_UNBALANCED: dangling escape in string literal")
            else:
                in_string = False
                pos = match.end()
        else:
            match = _JSON_OUTSIDE_RE.search(raw_json, pos)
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
                    raise ValueError(f"GLTF_JSON_UNBALANCED: unexpected delimiter {ch!r}")
                stack.pop()

    if in_string:
        raise ValueError("GLTF_JSON_UNBALANCED: unterminated string literal")
    if stack:
        raise ValueError(f"GLTF_JSON_UNBALANCED: {len(stack)} unclosed container(s)")

    return max_seen


def _inspect_gltf_header(gltf_header: Any) -> tuple[int, bool, dict[str, Any] | None, str | None]:
    """Safely inspect glTF/GLB depth and root object across dict/str/bytes without recursion."""
    try:
        if isinstance(gltf_header, (bytes, bytearray, memoryview)):
            raw_bytes = bytes(gltf_header)
            if raw_bytes.startswith(GLB_MAGIC):
                json_bytes = _extract_glb_json_chunk(raw_bytes)
                text = json_bytes.decode("utf-8")
            else:
                if len(raw_bytes) > MAX_GLTF_JSON_BYTES:
                    return 0, False, None, f"GLTF_JSON_TOO_LARGE: {len(raw_bytes)} > {MAX_GLTF_JSON_BYTES}"
                text = raw_bytes.decode("utf-8")
            lexer_depth = _scan_json_depth(text)
            if lexer_depth > MAX_GLTF_JSON_DEPTH:
                return lexer_depth, False, None, f"GLTF_DEPTH_EXCEEDED: {lexer_depth} > {MAX_GLTF_JSON_DEPTH}"
            parsed = json.loads(text, parse_constant=_reject_nonfinite)
            depth = _json_depth(parsed)
        elif isinstance(gltf_header, str):
            lexer_depth = _scan_json_depth(gltf_header)
            if lexer_depth > MAX_GLTF_JSON_DEPTH:
                return lexer_depth, False, None, f"GLTF_DEPTH_EXCEEDED: {lexer_depth} > {MAX_GLTF_JSON_DEPTH}"
            parsed = json.loads(gltf_header, parse_constant=_reject_nonfinite)
            depth = _json_depth(parsed)
        elif isinstance(gltf_header, dict):
            depth = _json_depth(gltf_header)
            parsed = gltf_header
            if _has_nonfinite_float(parsed):
                return depth, False, None, "GLTF_JSON_NONFINITE: non-finite float in dict"
        elif isinstance(gltf_header, list):
            depth = _json_depth(gltf_header)
            return depth, False, None, "GLTF_ROOT_NOT_OBJECT: list"
        else:
            return 0, False, None, f"GLTF_INVALID_TYPE: {type(gltf_header).__name__}"
    except UnicodeDecodeError as exc:
        return 0, False, None, f"GLTF_JSON_BAD_UTF8: {exc}"
    except json.JSONDecodeError as exc:
        return 0, False, None, f"GLTF_JSON_PARSE_ERROR: {exc.msg}"
    except ValueError as exc:
        return 0, False, None, str(exc)

    if not isinstance(parsed, dict):
        return depth, False, None, f"GLTF_ROOT_NOT_OBJECT: {type(parsed).__name__}"
    if depth > MAX_GLTF_JSON_DEPTH:
        return depth, False, None, f"GLTF_DEPTH_EXCEEDED: {depth} > {MAX_GLTF_JSON_DEPTH}"
    return depth, True, parsed, None


def _inspect_gltf_depth(gltf_header: Any) -> tuple[int, bool, str | None]:
    """Safely measure glTF/GLB depth across dict/list/str/bytes inputs without recursion."""
    depth, depth_ok, _, err = _inspect_gltf_header(gltf_header)
    return depth, depth_ok, err


def validate_vr_glb_twin_placement(
    gltf_header: dict[str, Any] | list[Any] | str | bytes | bytearray,
    *,
    distance_m: float,
    disparity_deg: float,
    flash_hz: float,
    refresh_hz: int,
    binaural_dba: float,
    true_peak_dbtp: float,
    coppa_egress_bytes: int = 0,
    vram_mib: int = 0,
    synthetic_yaw_deg: float = 0.0,
) -> dict[str, object]:
    """Validate VR digital-twin glTF/GLB placement, comfort, audio, privacy, and VRAM bounds."""
    violations: list[str] = []

    gltf_depth, depth_ok, depth_err = _inspect_gltf_depth(gltf_header)
    if depth_err is not None:
        violations.append(depth_err)

    dist_ok = _is_finite_real(distance_m) and 0.85 <= distance_m <= 2.50
    if not dist_ok:
        violations.append(f"DISTANCE_OUT_OF_RANGE: {distance_m!r}")

    disp_ok = _is_finite_real(disparity_deg) and 0.0 <= disparity_deg <= 1.5
    if not disp_ok:
        violations.append(f"DISPARITY_OUT_OF_RANGE: {disparity_deg!r}")

    flash_ok = _is_finite_real(flash_hz) and 0.0 <= flash_hz <= 3.0
    if not flash_ok:
        violations.append(f"FLASH_HZ_OUT_OF_RANGE: {flash_hz!r}")

    fps_ok = _is_strict_int(refresh_hz) and refresh_hz in ALLOWED_REFRESH_HZ
    if not fps_ok:
        violations.append(f"REFRESH_HZ_INVALID: {refresh_hz!r}")

    audio_ok = (
        _is_finite_real(binaural_dba)
        and 0.0 <= binaural_dba <= 82.0
        and _is_finite_real(true_peak_dbtp)
        and true_peak_dbtp <= -1.5
    )
    if not audio_ok:
        violations.append(f"AUDIO_OUT_OF_RANGE: dba={binaural_dba!r} dbtp={true_peak_dbtp!r}")

    privacy_ok = _is_strict_int(coppa_egress_bytes) and coppa_egress_bytes == 0
    if not privacy_ok:
        violations.append(f"COPPA_EGRESS_NONZERO: {coppa_egress_bytes!r}")

    vram_ok = _is_strict_int(vram_mib) and 0 <= vram_mib <= MAX_ROG_VRAM_MIB
    if not vram_ok:
        violations.append(f"VRAM_MIB_OUT_OF_RANGE: {vram_mib!r}")

    yaw_ok = _is_finite_real(synthetic_yaw_deg) and synthetic_yaw_deg == 0.0
    if not yaw_ok:
        violations.append(f"SYNTHETIC_YAW_FORBIDDEN: {synthetic_yaw_deg!r}")

    ok = all((depth_ok, dist_ok, disp_ok, flash_ok, fps_ok, audio_ok, privacy_ok, vram_ok, yaw_ok))
    return {
        "ok": ok,
        "gltf_depth": gltf_depth,
        "depth_ok": depth_ok,
        "dist_ok": dist_ok,
        "disp_ok": disp_ok,
        "flash_ok": flash_ok,
        "fps_ok": fps_ok,
        "audio_ok": audio_ok,
        "privacy_ok": privacy_ok,
        "vram_ok": vram_ok,
        "yaw_ok": yaw_ok,
        "violations": tuple(violations),
    }


def compile_bilingual_viseme_track(text: str) -> list[str]:
    """Compile EN + Egyptian Arabic text into a viseme sequence with bilabial closure."""
    if not isinstance(text, str):
        raise TypeError("text must be a str")

    lowered = text.lower()
    track: list[str] = []
    idx = 0
    length = len(lowered)

    while idx < length:
        pair = lowered[idx : idx + 2]
        if pair == "oo":
            track.append("Ooh")
            idx += 2
            continue
        if pair == "sh":
            track.append("Sh")
            idx += 2
            continue
        if pair == "th":
            track.append("Th")
            idx += 2
            continue

        ch = lowered[idx]
        idx += 1
        viseme = _SINGLE_CHAR_VISEME_MAP.get(ch)
        if viseme is not None:
            track.append(viseme)
        elif ch in ("\u0651", "\u0652") or unicodedata.combining(ch) != 0:
            continue
        elif not track or track[-1] != "Rest":
            track.append("Rest")

    if not track:
        return ["Rest"]
    return track


def _extract_target_names(gltf_header: dict[str, Any]) -> set[str]:
    found: set[str] = set()
    meshes = gltf_header.get("meshes")
    if not isinstance(meshes, list):
        return found
    for mesh in meshes:
        if not isinstance(mesh, dict):
            continue
        extras = mesh.get("extras")
        if isinstance(extras, dict):
            names = extras.get("targetNames")
            if isinstance(names, list):
                for item in names:
                    if isinstance(item, str):
                        found.add(item)
        primitives = mesh.get("primitives")
        if isinstance(primitives, list):
            for prim in primitives:
                if not isinstance(prim, dict):
                    continue
                p_extras = prim.get("extras")
                if isinstance(p_extras, dict):
                    p_names = p_extras.get("targetNames")
                    if isinstance(p_names, list):
                        for item in p_names:
                            if isinstance(item, str):
                                found.add(item)
    return found


def _has_dielectric_ior(gltf_header: dict[str, Any], target_ior: float = EYEGLASSES_DIELECTRIC_IOR) -> bool:
    materials = gltf_header.get("materials")
    if not isinstance(materials, list):
        return False
    for mat in materials:
        if not isinstance(mat, dict):
            continue
        exts = mat.get("extensions")
        if not isinstance(exts, dict):
            continue
        ior_ext = exts.get("KHR_materials_ior")
        if not isinstance(ior_ext, dict):
            continue
        ior = ior_ext.get("ior")
        if _is_finite_real(ior) and abs(float(ior) - target_ior) <= 0.01:
            return True
    return False


def validate_twin_glb_rig_and_blinks(
    gltf_header: dict[str, Any] | str | bytes | bytearray,
    *,
    blink_weights_by_viseme: dict[str, float],
    synthetic_yaw_deg: float = 0.0,
    require_dielectric_ior: bool = False,
) -> dict[str, object]:
    """Validate 15-viseme rig completeness, open-vowel zero blinks, yaw, and eyeglasses IOR."""
    violations: list[str] = []

    depth, depth_ok, parsed_header, depth_err = _inspect_gltf_header(gltf_header)
    if depth_err is not None:
        violations.append(depth_err)

    target_names = _extract_target_names(parsed_header) if isinstance(parsed_header, dict) else set()
    missing_visemes = tuple(name for name in REQUIRED_VISEME_TARGETS if name not in target_names)
    visemes_ok = len(missing_visemes) == 0
    if not visemes_ok:
        violations.append(f"MISSING_VISEME_TARGETS: {missing_visemes!r}")

    bad_open_vowel_blinks: list[str] = []
    if not isinstance(blink_weights_by_viseme, dict):
        violations.append("BLINK_WEIGHTS_INVALID_TYPE")
        blinks_ok = False
    else:
        for viseme in sorted(OPEN_VOWEL_VISEMES):
            if viseme not in blink_weights_by_viseme:
                bad_open_vowel_blinks.append(viseme)
                violations.append(f"OPEN_VOWEL_BLINK_MISSING: {viseme}")
                continue
            weight = blink_weights_by_viseme[viseme]
            if not _is_finite_real(weight) or float(weight) != 0.0:
                bad_open_vowel_blinks.append(viseme)
                violations.append(f"OPEN_VOWEL_BLINK_NONZERO: {viseme}={weight!r}")
        for viseme, weight in blink_weights_by_viseme.items():
            if not _is_finite_real(weight) or not (0.0 <= float(weight) <= 1.0):
                violations.append(f"BLINK_WEIGHT_INVALID: {viseme}={weight!r}")
        blinks_ok = not bad_open_vowel_blinks and not any(
            v.startswith("BLINK_WEIGHT_INVALID") for v in violations
        )

    yaw_ok = _is_finite_real(synthetic_yaw_deg) and float(synthetic_yaw_deg) == 0.0
    if not yaw_ok:
        violations.append(f"SYNTHETIC_YAW_FORBIDDEN: {synthetic_yaw_deg!r}")

    if require_dielectric_ior:
        ior_ok = isinstance(parsed_header, dict) and _has_dielectric_ior(parsed_header)
        if not ior_ok:
            violations.append(f"EYEGLASSES_DIELECTRIC_IOR_MISSING: expected {EYEGLASSES_DIELECTRIC_IOR}")
    else:
        ior_ok = True

    ok = all((depth_ok, visemes_ok, blinks_ok, yaw_ok, ior_ok))
    return {
        "ok": ok,
        "gltf_depth": depth,
        "depth_ok": depth_ok,
        "visemes_ok": visemes_ok,
        "missing_visemes": missing_visemes,
        "blinks_ok": blinks_ok,
        "bad_open_vowel_blinks": tuple(bad_open_vowel_blinks),
        "yaw_ok": yaw_ok,
        "ior_ok": ior_ok,
        "violations": tuple(violations),
    }
