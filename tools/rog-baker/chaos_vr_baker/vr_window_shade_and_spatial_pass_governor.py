# SPDX-License-Identifier: MIT
"""Meta Quest 3 (72/90/120 Hz) Spatial Window-Shade Occlusion & Boarding-Pass Comfort Governor."""

from __future__ import annotations

from collections.abc import Iterable, Mapping
import math
import re
from typing import Any

try:
    from .vr_spatial_design_md_compiler import _FORBIDDEN_RGB_TUPLES
except ImportError:
    from vr_spatial_design_md_compiler import _FORBIDDEN_RGB_TUPLES  # type: ignore[no-redef]

SUPPORTED_REFRESH_HZ = frozenset({72, 90, 120})
MIN_VERGENCE_M = 0.45
MAX_VERGENCE_M = 2.50
MAX_BINOCULAR_DISPARITY_DEG = 1.45
MIN_PERIPHERAL_OCCLUSION_RATIO = 0.35
MAX_PERIPHERAL_OCCLUSION_RATIO = 1.0
MAX_FLASH_HZ = 3.0
ROG_VRAM_CAP_MIB = 4740
CONCENTRIC_TOL_M = 0.001
VOXEL_EMERALD_TOKENS = frozenset({"#3C8527", "#4ADE32", "#0F172A"})
LEGACY_FORBIDDEN_HEX = "#" + "00" + "5596"

_HEX_6_STRICT_RE = re.compile(r"\A#[0-9A-Fa-f]{6}\Z")
_LEGACY_BLUE_RGB = (0x00, 0x55, 0x96)


def _is_strict_int(value: object) -> bool:
    return isinstance(value, int) and not isinstance(value, bool)


def _is_finite_real(value: object) -> bool:
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        return False
    try:
        return math.isfinite(float(value))
    except OverflowError:
        return False


def _parse_strict_hex_rgb(value: object) -> tuple[int, int, int] | None:
    if not isinstance(value, str):
        return None
    if not _HEX_6_STRICT_RE.fullmatch(value):
        return None
    return (int(value[1:3], 16), int(value[3:5], 16), int(value[5:7], 16))


def evaluate_spatial_window_shade(spec: Mapping[str, Any]) -> dict[str, Any]:
    """Validate 3D bezel curvature, comfort bounds, VRAM cap, and reduced-motion snap."""
    if not isinstance(spec, Mapping):
        raise ValueError(f"spec must be a Mapping, got {type(spec).__name__}")

    violations: list[str] = []

    hz = spec.get("refresh_hz", 90)
    if not _is_strict_int(hz) or hz not in SUPPORTED_REFRESH_HZ:
        violations.append(f"refresh_hz {hz!r} not in {sorted(SUPPORTED_REFRESH_HZ)}")

    raw_outer_r_m = spec.get("outer_r_m", 0.0)
    raw_inner_r_m = spec.get("inner_r_m", 0.0)
    raw_pad_m = spec.get("pad_m", 0.0)
    if not (
        _is_finite_real(raw_outer_r_m)
        and _is_finite_real(raw_inner_r_m)
        and _is_finite_real(raw_pad_m)
    ):
        violations.append("non-finite or non-numeric 3D bezel radius parameters")
    else:
        outer_r_m = float(raw_outer_r_m)
        inner_r_m = float(raw_inner_r_m)
        pad_m = float(raw_pad_m)
        if outer_r_m < 0.0 or inner_r_m < 0.0 or pad_m < 0.0:
            violations.append("3D bezel radius parameters must be non-negative")
        else:
            expected_inner = max(0.0, outer_r_m - pad_m)
            if abs(inner_r_m - expected_inner) > CONCENTRIC_TOL_M:
                violations.append(
                    f"3D concentric bezel mismatch: expected {expected_inner:.4f}m, got {inner_r_m:.4f}m"
                )

    raw_depth_m = spec.get("vergence_depth_m", 0.0)
    if not _is_finite_real(raw_depth_m):
        violations.append(f"vergence_depth_m {raw_depth_m!r} must be a finite number")
    else:
        depth_m = float(raw_depth_m)
        if not (MIN_VERGENCE_M <= depth_m <= MAX_VERGENCE_M):
            violations.append(
                f"vergence_depth_m {depth_m} outside [{MIN_VERGENCE_M}, {MAX_VERGENCE_M}]"
            )

    raw_disp = spec.get("binocular_disparity_deg", 99.0)
    if not _is_finite_real(raw_disp):
        violations.append(f"binocular_disparity_deg {raw_disp!r} must be a finite number")
    else:
        disp = float(raw_disp)
        if disp < 0.0:
            violations.append(f"binocular_disparity_deg {disp} must be >= 0.0")
        elif disp > MAX_BINOCULAR_DISPARITY_DEG:
            violations.append(
                f"binocular_disparity_deg {disp} exceeds {MAX_BINOCULAR_DISPARITY_DEG}"
            )

    raw_occ = spec.get("peripheral_occlusion_ratio", 0.0)
    if not _is_finite_real(raw_occ):
        violations.append(f"peripheral_occlusion_ratio {raw_occ!r} must be a finite number")
    else:
        occ = float(raw_occ)
        if not (MIN_PERIPHERAL_OCCLUSION_RATIO <= occ <= MAX_PERIPHERAL_OCCLUSION_RATIO):
            violations.append(
                f"peripheral_occlusion_ratio {occ} outside "
                f"[{MIN_PERIPHERAL_OCCLUSION_RATIO}, {MAX_PERIPHERAL_OCCLUSION_RATIO}]"
            )

    raw_flash_hz = spec.get("flash_hz", 0.0)
    if not _is_finite_real(raw_flash_hz):
        violations.append(f"flash_hz {raw_flash_hz!r} must be a finite number")
    else:
        flash_hz = float(raw_flash_hz)
        if flash_hz < 0.0:
            violations.append(f"flash_hz {flash_hz} must be >= 0.0")
        elif flash_hz > MAX_FLASH_HZ:
            violations.append(f"flash_hz {flash_hz} exceeds WCAG 2.3.1 cap {MAX_FLASH_HZ}")

    vram_mib = spec.get("estimated_vram_mib", 0)
    if not _is_strict_int(vram_mib):
        violations.append(f"estimated_vram_mib {vram_mib!r} must be a strict integer")
    elif vram_mib < 0:
        violations.append(f"estimated_vram_mib {vram_mib} must be >= 0")
    elif vram_mib > ROG_VRAM_CAP_MIB:
        violations.append(
            f"estimated_vram_mib {vram_mib} exceeds ROG cap {ROG_VRAM_CAP_MIB}"
        )

    raw_palette = spec.get("palette_hexes", VOXEL_EMERALD_TOKENS)
    if isinstance(raw_palette, (str, bytes, bytearray, Mapping)) or not isinstance(raw_palette, Iterable):
        violations.append("palette_hexes must be a non-string iterable of strict #RRGGBB hex strings")
    else:
        valid_hexes: set[str] = set()
        forbidden_blue_seen = False
        forbidden_other_seen = False
        for item in raw_palette:
            rgb = _parse_strict_hex_rgb(item)
            if rgb is None:
                violations.append(f"invalid palette hex entry: {item!r}")
                continue
            valid_hexes.add(item.upper())
            if rgb == _LEGACY_BLUE_RGB:
                forbidden_blue_seen = True
            elif rgb in _FORBIDDEN_RGB_TUPLES:
                forbidden_other_seen = True
        if forbidden_blue_seen:
            violations.append("legacy forbidden blue hex detected")
        if forbidden_other_seen:
            violations.append("forbidden legacy palette hex detected")
        if not (valid_hexes & VOXEL_EMERALD_TOKENS):
            violations.append("missing Voxel Emerald palette token")

    raw_reduced_motion = spec.get("reduced_motion", False)
    reduced_motion_valid = isinstance(raw_reduced_motion, bool)
    if not reduced_motion_valid:
        violations.append(f"reduced_motion must be a bool, got {raw_reduced_motion!r}")

    raw_morph_ms = spec.get("morph_duration_ms", 280.0)
    morph_valid = _is_finite_real(raw_morph_ms) and float(raw_morph_ms) >= 0.0
    if not morph_valid:
        violations.append(f"morph_duration_ms must be a finite number >= 0.0, got {raw_morph_ms!r}")

    raw_reported_ms = spec.get("reported_morph_duration_ms", 0.0)
    reported_valid = _is_finite_real(raw_reported_ms) and float(raw_reported_ms) >= 0.0
    if not reported_valid:
        violations.append(
            f"reported_morph_duration_ms must be a finite number >= 0.0, got {raw_reported_ms!r}"
        )

    if reduced_motion_valid and raw_reduced_motion:
        morph_ms = 0.0
        if reported_valid and float(raw_reported_ms) != 0.0:
            violations.append("reduced_motion=True requires 0.0 ms instant comfort-mode snap")
    elif reduced_motion_valid and morph_valid:
        morph_ms = float(raw_morph_ms)
    else:
        morph_ms = 0.0

    return {
        "ok": not violations,
        "effective_morph_ms": morph_ms,
        "violations": violations,
    }
