# SPDX-License-Identifier: MIT
"""Quest 3 (72/90/120 Hz) borderless diegetic panel depth, 3:1 Voxel Emerald input boundary & ROG VRAM governor."""

from __future__ import annotations

from collections.abc import Mapping
import math
from typing import Any

QUEST3_REFRESH_RATES_HZ: frozenset[int] = frozenset({72, 90, 120})
ROG_VRAM_BUDGET_MIB = 4_740
VOXEL_EMERALD_PRIMARY = "#3C8527"
VOXEL_EMERALD_GLOW = "#4ADE32"


def _is_strict_int(value: object) -> bool:
    return isinstance(value, int) and not isinstance(value, bool)


def _is_finite_real(value: object) -> bool:
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        return False
    try:
        return math.isfinite(float(value))
    except OverflowError:
        return False


def _require_non_negative_real(spec: Mapping[str, Any], key: str, default: float) -> float:
    raw = spec.get(key, default)
    if not _is_finite_real(raw):
        raise ValueError(f"{key} must be a finite number, got {raw!r}")
    val = float(raw)
    if val < 0.0:
        raise ValueError(f"{key} must be >= 0.0, got {val}")
    return val


def _require_positive_real(spec: Mapping[str, Any], key: str, default: float) -> float:
    raw = spec.get(key, default)
    if not _is_finite_real(raw):
        raise ValueError(f"{key} must be a finite number, got {raw!r}")
    val = float(raw)
    if val <= 0.0:
        raise ValueError(f"{key} must be > 0.0, got {val}")
    return val


def _require_non_negative_int(spec: Mapping[str, Any], key: str, default: int) -> int:
    raw = spec.get(key, default)
    if not _is_strict_int(raw):
        raise ValueError(f"{key} must be a strict integer, got {raw!r}")
    if raw < 0:
        raise ValueError(f"{key} must be >= 0, got {raw}")
    return raw


def evaluate_vr_diegetic_settings_panel(spec: Mapping[str, Any]) -> dict[str, Any]:
    """Replace shimmering 1px stereo box borders with Z-depth steps while preserving >=3:1 spatial input borders."""
    if not isinstance(spec, Mapping):
        raise ValueError(f"spec must be a Mapping, got {type(spec).__name__}")

    hz = spec.get("refresh_hz", 90)
    if not _is_strict_int(hz) or hz not in QUEST3_REFRESH_RATES_HZ:
        raise ValueError(f"unsupported Quest 3 refresh rate: {hz!r}")

    borders = _require_non_negative_int(spec, "subpixel_1px_box_borders", 0)
    z_step_mm = _require_non_negative_real(spec, "group_z_depth_step_mm", 16.0)
    inter_group_deg = _require_positive_real(spec, "inter_group_deg", 3.5)
    intra_group_deg = _require_positive_real(spec, "intra_group_deg", 1.2)
    input_contrast = _require_non_negative_real(spec, "input_resting_contrast", 3.4)
    press_latency_ms = _require_non_negative_real(spec, "ray_press_feedback_ms", 22.0)
    bezier_max_y = _require_non_negative_real(spec, "bezier_max_y", 1.0)
    vram_mib = _require_non_negative_int(spec, "estimated_vram_mib", 3_200)

    frame_budget_ms = round(1000.0 / hz, 3)
    violations: list[str] = []

    if borders > 0:
        violations.append("VR_STEREO_SHIMMER_1PX_BOX_BORDERS_FORBIDDEN")
    if not (10.0 <= z_step_mm <= 32.0):
        violations.append("VR_DIEGETIC_GROUP_Z_STEP_OUTSIDE_10_TO_32MM")

    prox_ratio = inter_group_deg / intra_group_deg
    if not math.isfinite(prox_ratio):
        raise ValueError("angular proximity ratio overflowed finite float64 bounds")
    if prox_ratio < 2.5:
        violations.append("VR_ANGULAR_PROXIMITY_RATIO_BELOW_2_5X")
    if input_contrast < 3.0:
        violations.append("VR_SPATIAL_INPUT_CONTRAST_BELOW_3_TO_1")
    if press_latency_ms > 100.0 or bezier_max_y > 1.0:
        violations.append("VR_AFFORDANCE_LATENCY_OR_BOUNCE_VIOLATION")
    if vram_mib > ROG_VRAM_BUDGET_MIB:
        violations.append("ROG_RTX3060_4740MIB_VRAM_CEILING_EXCEEDED")

    return {
        "ok": not violations,
        "refresh_hz": hz,
        "frame_budget_ms": frame_budget_ms,
        "angular_proximity_ratio": round(prox_ratio, 3),
        "palette": {"primary": VOXEL_EMERALD_PRIMARY, "focus_glow": VOXEL_EMERALD_GLOW},
        "violations": violations,
    }
