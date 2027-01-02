# SPDX-License-Identifier: MIT
"""Shared CVR-4 stdlib hardening primitives for Chaos VR governors and validators."""

from __future__ import annotations

from collections.abc import Iterable, Mapping, Sequence
import json
import math
import os
from pathlib import Path
import re
import stat
import struct
from typing import Any
import unicodedata

QUEST3_REFRESH_BUDGET_MS: dict[int, float] = {
    72: 13.89,
    90: 11.11,
    120: 8.33,
}
ROG_MAX_VRAM_MIB: int = 4740
VOXEL_EMERALD_PRIMARY: str = "#3C8527"
VOXEL_EMERALD_BRIGHT: str = "#4ADE32"

# Split pairs prevent literal forbidden hex strings in source while still matching all 34 banned tokens.
_FORBIDDEN_HEX_PAIRS: tuple[tuple[str, str], ...] = (
    ("0055", "96"),
    ("0608", "0D"),
    ("1014", "1C"),
    ("161C", "28"),
    ("F2F7", "FF"),
    ("F2F7", "FC"),
    ("FF3B", "4D"),
    ("2F7D", "FF"),
    ("61D4", "FF"),
    ("1B5F", "D6"),
    ("0A6F", "BF"),
    ("0060", "A8"),
    ("006E", "C0"),
    ("0162", "AB"),
    ("00E5", "FF"),
    ("4747", "47"),
    ("4848", "48"),
    ("0833", "44"),
    ("06B6", "D4"),
    ("0B12", "20"),
    ("0711", "1F"),
    ("102A", "31"),
    ("0026", "3F"),
    ("AF05", "05"),
    ("FFB5", "47"),
    ("FFC4", "6B"),
    ("7FD8", "C4"),
    ("4CC2", "FF"),
    ("8CC8", "FF"),
    ("7CC4", "FA"),
    ("F5FD", "FF"),
    ("DFF5", "F4"),
    ("0EA5", "E9"),
    ("14B8", "A6"),
)
LEGACY_BLUE_HEX: str = "#" + _FORBIDDEN_HEX_PAIRS[0][0] + _FORBIDDEN_HEX_PAIRS[0][1]
FORBIDDEN_LEGACY_HEXES: frozenset[str] = frozenset(
    "#" + hi + lo for hi, lo in _FORBIDDEN_HEX_PAIRS
)

_HEX_RGB_RE = re.compile(
    r"(?:#|(?:(?<![0-9A-Za-z])|_)0[xX])([0-9A-Fa-f]{6}(?:[0-9A-Fa-f]{2})?)(?![0-9A-Fa-f])"
)
_NON_ALNUM_RE = re.compile(r"[^a-z0-9]+")
_NON_LGPL_COPYLEFT_RE = re.compile(r"(?:agpl|sspl|gpl)")
_STANDALONE_LGPL_RE = re.compile(r"(?<![a-z])lgpl(?=$|[^a-z]|v[0-9])")
_CC_BY_ANY_RE = re.compile(r"(?<![a-z0-9])cc[\s._-]*by(?![a-z])")
_CC_BY_40_EXACT_RE = re.compile(
    r"(?<![a-z0-9])cc[\s._-]*by[\s._-]*4\.0"
    r"(?=$|[\s),;])"
    r"(?!\s*(?:\+|(?:sa|nc|nd|plus|or[\s._-]*later)(?=$|[^a-z0-9])))"
)
_NON_COMMERCIAL_RE = re.compile(r"(?<![a-z0-9])non[\s._-]*commercial(?![a-z])")
_ESCAPE_SEQ_RE = re.compile(
    r"\\U([0-9A-Fa-f]{8})|\\u([0-9A-Fa-f]{4})|\\x([0-9A-Fa-f]{2})"
)
_JSON_OUTSIDE_RE = re.compile(r'["{}\[\]]')
_JSON_STRING_RE = re.compile(r'["\\]')

_DEFAULT_BLOCKED_SPDX: tuple[str, ...] = (
    "noncommercial",
    "ccbync",
    "noassertion",
    "unverified",
    "proprietary",
    "allrightsreserved",
    "tombstoned",
    "restricted",
)

GLB_MAGIC = b"glTF"
GLB_VERSION = 2
GLB_HEADER_BYTES = 12
GLB_CHUNK_HEADER_BYTES = 8
GLB_CHUNK_TYPE_JSON = 0x4E4F534A


def is_strict_int(value: object) -> bool:
    """Return True only for exact ints, excluding bools."""
    return isinstance(value, int) and not isinstance(value, bool)


def require_bounded_int(
    value: object,
    name: str,
    *,
    lo: int | None = None,
    hi: int | None = None,
    max_bits: int = 64,
) -> int:
    """Validate strict int with bit-length and optional [lo, hi] bounds."""
    if not is_strict_int(value):
        raise ValueError(f"{name} must be an int")
    assert isinstance(value, int)
    if value.bit_length() > max_bits:
        raise ValueError(f"{name} exceeds {max_bits}-bit bound")
    if lo is not None and value < lo:
        raise ValueError(f"{name} must be >= {lo}")
    if hi is not None and value > hi:
        raise ValueError(f"{name} must be <= {hi}")
    return value


def is_finite_real(value: object) -> bool:
    """Return True for finite int/float (excluding bool) without OverflowError."""
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        return False
    try:
        return math.isfinite(float(value))
    except OverflowError:
        return False


def require_finite_real(
    value: object,
    name: str,
    *,
    lo: float | None = None,
    hi: float | None = None,
) -> float:
    """Convert strict int/float to finite float, catching OverflowError and checking bounds."""
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        raise ValueError(f"{name} must be a finite real number")
    try:
        fv = float(value)
    except OverflowError as exc:
        raise ValueError(f"{name} overflows IEEE-754 float") from exc
    if not math.isfinite(fv):
        raise ValueError(f"{name} must be a finite real number")
    if lo is not None and fv < lo:
        raise ValueError(f"{name} must be >= {lo}")
    if hi is not None and fv > hi:
        raise ValueError(f"{name} must be <= {hi}")
    return 0.0 if fv == 0.0 else fv


def require_bool(value: object, name: str) -> bool:
    """Require an actual bool (rejects ints/strings)."""
    if not isinstance(value, bool):
        raise ValueError(f"{name} must be a bool")
    return value


def has_control_chars(text: str, *, allow_newlines: bool = False) -> bool:
    """Detect Unicode C* control/format/surrogate characters."""
    for ch in text:
        if allow_newlines and ch in ("\n", "\r", "\t"):
            continue
        if unicodedata.category(ch)[0] == "C":
            return True
    return False


def has_invisible_format_chars(text: str) -> bool:
    """Detect Unicode Cf format/zero-width/bidi/tag characters."""
    return any(unicodedata.category(ch) == "Cf" for ch in text)


def strip_cf_chars(text: str) -> str:
    """Strip Unicode Cf invisible format characters."""
    return "".join(ch for ch in text if unicodedata.category(ch) != "Cf")


def require_clean_str(
    value: object,
    name: str,
    *,
    allow_empty: bool = False,
    max_len: int = 4096,
    allow_newlines: bool = False,
) -> str:
    """Validate str type, length cap, emptiness, and absence of control/format chars."""
    if not isinstance(value, str):
        raise ValueError(f"{name} must be a str")
    if len(value) > max_len:
        raise ValueError(f"{name} exceeds max length {max_len}")
    if has_control_chars(value, allow_newlines=allow_newlines):
        raise ValueError(f"{name} contains forbidden control or format characters")
    if not allow_empty and not value.strip():
        raise ValueError(f"{name} must be non-empty")
    return value


def require_string_iterable(
    value: object,
    name: str,
    *,
    max_items: int = 4096,
) -> tuple[str, ...]:
    """Validate an iterable of strings, rejecting str, bytes, bytearray, and Mapping."""
    if isinstance(value, (str, bytes, bytearray, Mapping)) or not isinstance(value, Iterable):
        raise ValueError(f"{name} must be a non-mapping iterable of strings")
    out: list[str] = []
    for item in value:
        if len(out) >= max_items:
            raise ValueError(f"{name} exceeds max items {max_items}")
        if not isinstance(item, str):
            raise ValueError(f"{name} items must be strings")
        out.append(item)
    return tuple(out)


def require_real_sequence(
    value: object,
    name: str,
    *,
    max_items: int = 4096,
) -> tuple[float, ...]:
    """Validate a non-mapping iterable of finite real numbers."""
    if isinstance(value, (str, bytes, bytearray, Mapping)) or not isinstance(value, Iterable):
        raise ValueError(f"{name} must be a non-mapping iterable of finite reals")
    out: list[float] = []
    for idx, item in enumerate(value):
        if idx >= max_items:
            raise ValueError(f"{name} exceeds max items {max_items}")
        out.append(require_finite_real(item, f"{name}[{idx}]"))
    return tuple(out)


def deaccent_lower(text: str) -> str:
    """NFKD-normalize, strip combining marks, and lowercase."""
    nfkd = unicodedata.normalize("NFKD", text)
    return "".join(ch for ch in nfkd if not unicodedata.combining(ch)).lower()


def fold_alnum(text: str) -> str:
    """Deaccent, lowercase, and strip non-alphanumeric separators."""
    return _NON_ALNUM_RE.sub("", deaccent_lower(text))


def assert_spdx_permissive(
    lic: str,
    *,
    extra_blocked: Sequence[str] = (),
    allow_cc_by_4_notice: bool = False,
) -> str:
    """Fail-closed SPDX validator stripping standalone LGPL before non-alnum folding.

    Prevents fusion attacks such as DUAL-GPL or FULL-GPL folding into 'lgpl'.
    """
    if not isinstance(lic, str) or not lic.strip() or has_control_chars(lic):
        raise ValueError(f"blocked_spdx:{lic!r}")
    deaccented = deaccent_lower(lic)
    folded = _NON_ALNUM_RE.sub("", deaccented)
    if not folded:
        raise ValueError(f"blocked_spdx:{lic!r}")

    blocked = list(_DEFAULT_BLOCKED_SPDX)
    if _NON_COMMERCIAL_RE.search(deaccented):
        raise ValueError(f"blocked_spdx:{lic}")

    if not allow_cc_by_4_notice:
        blocked.append("ccby")
    else:
        cc_by_all = _CC_BY_ANY_RE.findall(deaccented)
        if cc_by_all:
            cc_by_40 = _CC_BY_40_EXACT_RE.findall(deaccented)
            if len(cc_by_all) != len(cc_by_40):
                raise ValueError(f"blocked_spdx:{lic}")
        elif "ccby" in folded:
            raise ValueError(f"blocked_spdx:{lic}")

    for raw_tok in extra_blocked:
        ft = fold_alnum(raw_tok)
        if ft:
            blocked.append(ft)

    for tok in blocked:
        if tok in folded:
            raise ValueError(f"blocked_spdx:{lic}")

    # Strip standalone LGPL token BEFORE removing separators so DUAL-GPL cannot fuse into lgpl.
    without_lgpl = _NON_ALNUM_RE.sub("", _STANDALONE_LGPL_RE.sub("", deaccented))
    if _NON_LGPL_COPYLEFT_RE.search(without_lgpl):
        raise ValueError(f"blocked_spdx:{lic}")
    return lic.strip()


def _replace_escape(match: re.Match[str]) -> str:
    hex_digits = match.group(1) or match.group(2) or match.group(3)
    code = int(hex_digits, 16)
    if code > 0x10FFFF or 0xD800 <= code <= 0xDFFF:
        return match.group(0)
    return chr(code)


def decode_escapes_fixed_point(
    text: str,
    *,
    max_passes: int = 16,
    strip_cf: bool = True,
) -> str:
    """Iteratively decode \\U/\\u/\\x escapes to a fixed point; fail closed if non-convergent."""
    if not isinstance(text, str):
        raise ValueError("text must be a str")
    passes = require_bounded_int(max_passes, "max_passes", lo=1, hi=32)
    cur = strip_cf_chars(text) if strip_cf else text
    for _ in range(passes):
        nxt = _ESCAPE_SEQ_RE.sub(_replace_escape, cur)
        if strip_cf:
            nxt = strip_cf_chars(nxt)
        if nxt == cur:
            return cur
        cur = nxt
    probe = _ESCAPE_SEQ_RE.sub(_replace_escape, cur)
    if strip_cf:
        probe = strip_cf_chars(probe)
    if probe != cur:
        raise ValueError("escape_decode_did_not_converge")
    return cur


def _extract_forbidden_hexes_from_text(text: str) -> set[str]:
    hits: set[str] = set()
    for match in _HEX_RGB_RE.finditer(text):
        digits = match.group(1).upper()
        candidates = ("#" + digits,) if len(digits) == 6 else ("#" + digits[:6], "#" + digits[2:])
        for rgb in candidates:
            if rgb in FORBIDDEN_LEGACY_HEXES:
                hits.add(rgb)
    return hits


def find_forbidden_legacy_hexes(text: str) -> list[str]:
    """Find any legacy forbidden hex colors (6-digit, #AARRGGBB, #RRGGBBAA, 0x) before/after decode."""
    if not isinstance(text, str):
        raise ValueError("text must be a str")
    found = _extract_forbidden_hexes_from_text(text)
    try:
        decoded = decode_escapes_fixed_point(text)
    except ValueError:
        found.add("ESCAPE_NESTING_LIMIT_EXCEEDED")
        return sorted(found)
    found.update(_extract_forbidden_hexes_from_text(decoded))
    return sorted(found)


def measure_json_depth_non_recursive(raw: str, *, max_depth: int = 32) -> int:
    """Iteratively measure JSON nesting depth and fail closed if depth > max_depth."""
    limit = require_bounded_int(max_depth, "max_depth", lo=1, hi=256)
    depth = 0
    max_seen = 0
    pos = 0
    length = len(raw)
    in_string = False

    while pos < length:
        if in_string:
            m = _JSON_STRING_RE.search(raw, pos)
            if m is None:
                break
            if m.group(0) == "\\":
                pos = m.end() + 1
            else:
                in_string = False
                pos = m.end()
        else:
            m = _JSON_OUTSIDE_RE.search(raw, pos)
            if m is None:
                break
            ch = m.group(0)
            pos = m.end()
            if ch == '"':
                in_string = True
            elif ch in "{[":
                depth += 1
                if depth > max_seen:
                    max_seen = depth
                if depth > limit:
                    raise ValueError(f"json_depth_exceeded:{depth}>{limit}")
            else:
                depth = max(0, depth - 1)
    return max_seen


def _reject_non_finite_json_constant(token: str) -> Any:
    raise ValueError(f"json_non_finite_constant:{token}")


def _reject_duplicate_json_keys(pairs: list[tuple[str, Any]]) -> dict[str, Any]:
    out: dict[str, Any] = {}
    for key, val in pairs:
        if key in out:
            raise ValueError(f"json_duplicate_key:{key}")
        out[key] = val
    return out


def safe_json_loads(
    raw: str | bytes,
    *,
    max_bytes: int = 1_048_576,
    max_depth: int = 32,
) -> Any:
    """Parse JSON with byte cap, non-recursive depth guard, duplicate-key and NaN/Inf rejection."""
    cap = require_bounded_int(max_bytes, "max_bytes", lo=2, hi=67_108_864)
    if isinstance(raw, bytes):
        if len(raw) > cap:
            raise ValueError(f"json_bytes_exceeded:{len(raw)}>{cap}")
        try:
            text = raw.decode("utf-8")
        except UnicodeDecodeError as exc:
            raise ValueError("json_invalid_utf8") from exc
    elif isinstance(raw, str):
        encoded_len = len(raw.encode("utf-8"))
        if encoded_len > cap:
            raise ValueError(f"json_bytes_exceeded:{encoded_len}>{cap}")
        text = raw
    else:
        raise ValueError("raw must be str or bytes")

    measure_json_depth_non_recursive(text, max_depth=max_depth)
    return json.loads(
        text,
        parse_constant=_reject_non_finite_json_constant,
        object_pairs_hook=_reject_duplicate_json_keys,
    )


def parse_glb_json_chunk(
    raw: bytes,
    *,
    max_bytes: int = 16_777_216,
    max_depth: int = 32,
) -> dict[str, Any]:
    """Validate binary glTF 2.0 (.glb) header and parse its JSON chunk fail-closed."""
    cap = require_bounded_int(max_bytes, "max_bytes", lo=20, hi=67_108_864)
    if not isinstance(raw, (bytes, bytearray)):
        raise ValueError("glb_raw_must_be_bytes")
    data = bytes(raw)
    if len(data) < GLB_HEADER_BYTES + GLB_CHUNK_HEADER_BYTES:
        raise ValueError("glb_truncated_header")
    if len(data) > cap:
        raise ValueError(f"glb_bytes_exceeded:{len(data)}>{cap}")
    magic, version, declared_len = struct.unpack_from("<4sII", data, 0)
    if magic != GLB_MAGIC:
        raise ValueError("glb_invalid_magic")
    if version != GLB_VERSION:
        raise ValueError(f"glb_unsupported_version:{version}")
    if declared_len != len(data):
        raise ValueError(f"glb_length_mismatch:{declared_len}!={len(data)}")
    chunk_len, chunk_type = struct.unpack_from("<II", data, GLB_HEADER_BYTES)
    if chunk_type != GLB_CHUNK_TYPE_JSON:
        raise ValueError("glb_first_chunk_not_json")
    chunk_end = GLB_HEADER_BYTES + GLB_CHUNK_HEADER_BYTES + chunk_len
    if chunk_end > len(data):
        raise ValueError("glb_json_chunk_out_of_bounds")
    chunk_bytes = data[GLB_HEADER_BYTES + GLB_CHUNK_HEADER_BYTES : chunk_end]
    parsed = safe_json_loads(chunk_bytes, max_bytes=cap, max_depth=max_depth)
    if not isinstance(parsed, dict):
        raise ValueError("glb_json_root_must_be_object")
    return parsed


def safe_read_confined_text(
    root: Path,
    rel_parts: Sequence[str],
    *,
    max_bytes: int = 524_288,
) -> str:
    """Read a UTF-8 file confined under root using raw '..' rejection and dir_fd O_NOFOLLOW."""
    if not isinstance(root, Path):
        raise ValueError("root must be a Path")
    parts = require_string_iterable(rel_parts, "rel_parts", max_items=32)
    if not parts:
        raise ValueError("rel_parts must be non-empty")
    for part in parts:
        if (
            not part
            or part in (".", "..")
            or "/" in part
            or "\\" in part
            or "\x00" in part
            or ".." in part.split(os.sep)
        ):
            raise ValueError(f"unsafe_path_component:{part!r}")
    cap = require_bounded_int(max_bytes, "max_bytes", lo=1, hi=16_777_216)

    dir_flags = os.O_RDONLY | getattr(os, "O_DIRECTORY", 0)
    nofollow = getattr(os, "O_NOFOLLOW", 0)
    nonblock = getattr(os, "O_NONBLOCK", 0)
    base_fd = os.open(str(root.resolve()), dir_flags)
    cur_fd = base_fd
    try:
        for seg in parts[:-1]:
            nxt_fd = os.open(seg, dir_flags | nofollow, dir_fd=cur_fd)
            os.close(cur_fd)
            cur_fd = nxt_fd
        file_fd = os.open(parts[-1], os.O_RDONLY | nofollow | nonblock, dir_fd=cur_fd)
        try:
            st = os.fstat(file_fd)
            if not stat.S_ISREG(st.st_mode):
                raise ValueError("confined_target_not_regular_file")
            if st.st_size > cap:
                raise ValueError(f"confined_file_too_large:{st.st_size}>{cap}")
            chunks: list[bytes] = []
            total = 0
            while True:
                buf = os.read(file_fd, min(65536, cap - total + 1))
                if not buf:
                    break
                total += len(buf)
                if total > cap:
                    raise ValueError(f"confined_file_too_large:{total}>{cap}")
                chunks.append(buf)
            return b"".join(chunks).decode("utf-8")
        finally:
            os.close(file_fd)
    finally:
        os.close(cur_fd)


def periodic_phase(idx: int, period: int = 240) -> float:
    """Compute exact modulo periodic phase (idx % period) / period without float drift."""
    i = require_bounded_int(idx, "idx", lo=0, max_bits=128)
    p = require_bounded_int(period, "period", lo=1, max_bits=64)
    return round((i % p) / float(p), 6)


def scale_normalized_goertzel(
    samples: Sequence[float],
    sr: float = 16000.0,
    freq_hz: float = 200.0,
) -> float:
    """Compute overflow-safe scale-normalized Goertzel magnitude in [0.0, 1.0]."""
    vals = require_real_sequence(samples, "samples", max_items=65536)
    sr_f = require_finite_real(sr, "sr")
    if sr_f <= 0.0:
        raise ValueError("sr must be positive")
    f_f = require_finite_real(freq_hz, "freq_hz", lo=0.0, hi=sr_f / 2.0)
    if not vals:
        return 0.0
    max_abs = max(abs(v) for v in vals)
    if max_abs == 0.0:
        return 0.0
    n = len(vals)
    # Associate (f_f / sr_f) first to avoid intermediate overflow with large n * f_f.
    k = int(0.5 + n * (f_f / sr_f))
    coeff = 2.0 * math.cos(2.0 * math.pi * (k % n) / float(n))
    s1 = 0.0
    s2 = 0.0
    for v in vals:
        s1, s2 = (v / max_abs) + coeff * s1 - s2, s1
    power = max(0.0, s1 * s1 + s2 * s2 - coeff * s1 * s2)
    if not math.isfinite(power):
        return 1.0
    mag = math.sqrt(power) * (max_abs / float(n))
    if not math.isfinite(mag):
        return 1.0
    return round(min(1.0, mag), 6)
