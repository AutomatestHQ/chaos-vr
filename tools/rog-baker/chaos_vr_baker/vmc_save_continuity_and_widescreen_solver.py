# SPDX-License-Identifier: MIT
"""Read-only PS2 Memory Card superblock / .psu inspector, safe 3-way sync & aspect solver (CSK-CVR-S2)."""
from __future__ import annotations

import math
import os
import stat
import struct
from dataclasses import dataclass
from pathlib import Path
from typing import Any, Mapping

PS2_MC_MAGIC = b"Sony PS2 Memory Card Format"
MAX_PSU_BYTES = 16 * 1024 * 1024
_HEADER_READ_BYTES = 64


def _is_strict_int(value: object) -> bool:
    return isinstance(value, int) and not isinstance(value, bool)


def _is_finite_real(value: object) -> bool:
    return isinstance(value, (int, float)) and not isinstance(value, bool) and math.isfinite(float(value))


@dataclass(frozen=True)
class McSuperblockInfo:
    valid: bool
    page_len: int
    spare_len: int
    raw_page_bytes: int
    ecc_page_bytes: int
    is_ecc_size: bool
    reason: str = "OK"


def compute_spare_len(page_len: int) -> int:
    """Compute PS2 Memory Card ECC spare bytes per page: ceil(page_len / 128) * 4."""
    if not _is_strict_int(page_len) or page_len <= 0:
        raise ValueError(f"page_len must be a positive integer, got {page_len!r}")
    return math.ceil(page_len / 128) * 4


def inspect_ps2_mc_superblock(data: bytes, total_file_size: int | None = None) -> McSuperblockInfo:
    """Read-only validation of Sony PS2 Memory Card superblock magic & raw vs ECC page sizes."""
    if not isinstance(data, (bytes, bytearray, memoryview)):
        return McSuperblockInfo(False, 0, 0, 0, 0, False, "invalid superblock buffer type")
    raw = bytes(data)
    if not raw.startswith(PS2_MC_MAGIC) or len(raw) < 42:
        return McSuperblockInfo(False, 0, 0, 0, 0, False, "invalid PS2 MC superblock magic")
    if total_file_size is not None and (not _is_strict_int(total_file_size) or total_file_size < 0):
        return McSuperblockInfo(False, 0, 0, 0, 0, False, "invalid total_file_size")

    (page_len,) = struct.unpack_from("<H", raw, 0x28)
    if page_len <= 0 or page_len > 4096:
        return McSuperblockInfo(False, page_len, 0, 0, 0, False, "invalid page_len")

    spare = compute_spare_len(page_len)
    ecc_page = page_len + spare
    is_ecc = False
    if total_file_size is not None and total_file_size > 0:
        is_ecc = (total_file_size % ecc_page == 0) and (total_file_size % page_len != 0 or ecc_page != page_len)
    return McSuperblockInfo(True, page_len, spare, page_len, ecc_page, is_ecc, "OK")


def _extract_relative_parts_under_root(path: str, allowed_root: str, root_real: str) -> list[str]:
    if not isinstance(path, str) or not isinstance(allowed_root, str):
        raise ValueError("path and allowed_root must be strings")
    if not path or not allowed_root or "\x00" in path or "\x00" in allowed_root:
        raise ValueError("empty path or NUL byte forbidden")
    if ".." in Path(path).parts:
        raise ValueError("path escapes allowed root directory")

    raw_root = os.path.normpath(os.path.abspath(allowed_root))
    raw_target = os.path.normpath(os.path.abspath(path)) if os.path.isabs(path) else os.path.normpath(
        os.path.join(raw_root, path)
    )

    rel: str | None = None
    for prefix in (root_real, raw_root):
        try:
            if os.path.commonpath([prefix, raw_target]) == prefix:
                rel = os.path.relpath(raw_target, prefix)
                break
        except ValueError:
            continue
    if rel is None or rel in ("", ".") or rel.startswith(".."):
        raise ValueError("path escapes allowed root directory")

    parts = [p for p in Path(rel).parts if p not in ("", ".")]
    if not parts or any(p == ".." for p in parts):
        raise ValueError("path escapes allowed root directory")
    return parts


def inspect_psu_metadata(path: str, allowed_root: str, max_bytes: int = MAX_PSU_BYTES) -> dict[str, Any]:
    """Read-only .psu/.ps2 metadata reader with component-wise O_NOFOLLOW, realpath containment & byte cap."""
    if not _is_strict_int(max_bytes) or max_bytes <= 0 or max_bytes > MAX_PSU_BYTES:
        raise ValueError(f"max_bytes must be in 1..{MAX_PSU_BYTES}, got {max_bytes!r}")
    if not isinstance(allowed_root, str) or not allowed_root or "\x00" in allowed_root:
        raise ValueError("allowed_root must be a non-empty string without NUL bytes")
    if not isinstance(path, str) or not path or "\x00" in path:
        raise ValueError("path must be a non-empty string without NUL bytes")

    root_real = os.path.realpath(allowed_root)
    if not os.path.isdir(root_real):
        raise ValueError("allowed_root must be an existing directory")

    parts = _extract_relative_parts_under_root(path, allowed_root, root_real)

    nofollow = getattr(os, "O_NOFOLLOW", 0)
    nonblock = getattr(os, "O_NONBLOCK", 0)
    odir = getattr(os, "O_DIRECTORY", 0)

    cur_fd = os.open(root_real, os.O_RDONLY | odir)
    file_fd: int | None = None
    try:
        for segment in parts[:-1]:
            next_fd = os.open(segment, os.O_RDONLY | odir | nofollow, dir_fd=cur_fd)
            os.close(cur_fd)
            cur_fd = next_fd

        file_fd = os.open(parts[-1], os.O_RDONLY | nofollow | nonblock, dir_fd=cur_fd)
        st = os.fstat(file_fd)
        if not stat.S_ISREG(st.st_mode):
            raise OSError("target is not a regular file")
        if st.st_size > max_bytes:
            raise ValueError(f"psu file size {st.st_size} exceeds byte cap {max_bytes}")
        header = os.read(file_fd, min(_HEADER_READ_BYTES, max_bytes))
    finally:
        if file_fd is not None:
            os.close(file_fd)
        os.close(cur_fd)

    resolved_path = os.path.join(root_real, *parts)
    if os.path.commonpath([root_real, os.path.realpath(resolved_path)]) != root_real:
        raise ValueError("path escapes allowed root directory")

    return {
        "path": resolved_path,
        "size_bytes": st.st_size,
        "header_magic_hex": header[:4].hex(),
    }


def plan_three_way_save_sync(
    base_slots: Mapping[str, str],
    local_slots: Mapping[str, str],
    remote_slots: Mapping[str, str],
) -> dict[str, dict[str, Any]]:
    """Non-destructive 3-way conflict-preserving save-slot sync planner."""
    for name, mapping in (("base_slots", base_slots), ("local_slots", local_slots), ("remote_slots", remote_slots)):
        if not isinstance(mapping, Mapping):
            raise TypeError(f"{name} must be a mapping")
        for k, v in mapping.items():
            if (
                not isinstance(k, str)
                or not k.strip()
                or k == "."
                or "/" in k
                or "\\" in k
                or ".." in k
                or any(ord(ch) < 32 or ord(ch) == 127 for ch in k)
            ):
                raise ValueError(f"unsafe save slot key in {name}: {k!r}")
            if not isinstance(v, str):
                raise ValueError(f"save slot digest must be str in {name}[{k!r}]")

    plan: dict[str, dict[str, Any]] = {}
    all_keys = sorted(set(base_slots) | set(local_slots) | set(remote_slots))
    for key in all_keys:
        b = base_slots.get(key)
        loc = local_slots.get(key)
        rem = remote_slots.get(key)
        if loc == rem:
            plan[key] = {"action": "NO_OP", "winner": loc}
        elif loc == b and rem != b:
            plan[key] = {"action": "TAKE_REMOTE", "winner": rem}
        elif rem == b and loc != b:
            plan[key] = {"action": "KEEP_LOCAL", "winner": loc}
        else:
            plan[key] = {
                "action": "PRESERVE_BOTH_CONFLICT",
                "local": loc,
                "remote": rem,
                "conflict_suffix": f"{key}.conflict",
            }
    return plan


def solve_widescreen_aspect_and_hud_disparity(
    src_width: int,
    src_height: int,
    target_aspect: str,
    base_disparity_deg: float = 1.0,
) -> dict[str, float]:
    """Solve NTSC 640x448 / PAL 640x512 (4:3) -> 16:9 or 21:9 curved-IMAX aspect & HUD disparity."""
    if not _is_strict_int(src_width) or not _is_strict_int(src_height) or src_width <= 0 or src_height <= 0:
        raise ValueError("source dimensions must be positive integers")
    if not _is_finite_real(base_disparity_deg) or float(base_disparity_deg) < 0.0:
        raise ValueError("base_disparity_deg must be a non-negative finite real number")

    src_par_aspect = 4.0 / 3.0
    if target_aspect == "16:9":
        tgt = 16.0 / 9.0
    elif target_aspect == "21:9":
        tgt = 21.0 / 9.0
    else:
        raise ValueError(f"unsupported target_aspect: {target_aspect}")

    scale_x = tgt / src_par_aspect
    hud_safe_width_ratio = 1.0 / scale_x
    hud_disparity_weight = min(1.0, hud_safe_width_ratio)
    effective_disparity_deg = min(1.45, float(base_disparity_deg) * hud_disparity_weight)
    return {
        "src_aspect": round(src_par_aspect, 4),
        "target_aspect": round(tgt, 4),
        "horizontal_fov_scale": round(scale_x, 4),
        "hud_safe_width_ratio": round(hud_safe_width_ratio, 4),
        "hud_disparity_weight": round(hud_disparity_weight, 4),
        "effective_hud_disparity_deg": round(effective_disparity_deg, 4),
    }
