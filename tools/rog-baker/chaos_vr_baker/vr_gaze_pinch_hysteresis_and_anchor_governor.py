# SPDX-License-Identifier: MIT
"""Spatial XR gaze-pinch hysteresis, world-horizon anchor invariance, and comfort governor.

Extends Open-UI Trigger -> Anchor -> Settle laws to Quest 3 (72/90/120 Hz) and PCVR:
eliminates pinch-release ray cursor jump via dual-threshold hysteresis + position freeze,
locks world-horizon HUD anchors inside [0.45m, 2.50m] vergence comfort, enforces Voxel
Emerald (#3C8527 / #4ADE32) palette hygiene, and caps shared ROG GPU VRAM <= 4,740 MiB.
"""

from __future__ import annotations

import math
import re
from typing import Any

MIN_VERGENCE_M = 0.45
MAX_VERGENCE_M = 2.50
ROG_SHARED_VRAM_CAP_MIB = 4740
VOXEL_EMERALD_RING = "#3C8527"
VOXEL_EMERALD_CORE = "#4ADE32"
LEGACY_FORBIDDEN_HEX_BODY = "005596"
_HEX_RE = re.compile(r"^(?:#|0X)?([0-9A-F]{6})([0-9A-F]{2})?$")


def _is_real_finite(val: Any) -> bool:
    return isinstance(val, (int, float)) and not isinstance(val, bool) and math.isfinite(val)


def evaluate_gaze_pinch_hysteresis(
    pinch_strength: float,
    was_engaged: bool,
    gaze_ray_deg_delta_on_release: float,
    *,
    engage_threshold: float = 0.78,
    release_threshold: float = 0.42,
    freeze_ray_window_deg: float = 2.5,
) -> dict[str, Any]:
    """Prevent pinch-release cursor jump using dual-threshold Schmitt hysteresis + ray freeze."""
    if not isinstance(was_engaged, bool):
        raise ValueError("was_engaged must be a bool")
    if not (
        _is_real_finite(release_threshold)
        and _is_real_finite(engage_threshold)
        and _is_real_finite(freeze_ray_window_deg)
        and freeze_ray_window_deg >= 0.0
        and 0.0 <= release_threshold < engage_threshold <= 1.0
    ):
        raise ValueError("Invalid Schmitt hysteresis thresholds")
    if not (_is_real_finite(pinch_strength) and _is_real_finite(gaze_ray_deg_delta_on_release)):
        raise ValueError("Non-finite pinch or gaze delta input")
    raw_strength = float(pinch_strength)
    raw_delta = float(gaze_ray_deg_delta_on_release)
    s = max(0.0, min(1.0, raw_strength))
    engaged = (s >= release_threshold) if was_engaged else (s >= engage_threshold)
    released_this_frame = bool(was_engaged and not engaged)
    freeze_cursor = bool(released_this_frame and abs(raw_delta) <= freeze_ray_window_deg)
    return {
        "engaged": engaged,
        "released_this_frame": released_this_frame,
        "freeze_target_anchor": freeze_cursor,
    }


def audit_spatial_hud_anchor_and_comfort(
    *,
    depth_m: float,
    world_horizon_pitch_drift_deg: float,
    refresh_hz: int,
    settle_ms: float,
    rog_vram_mib: int,
    accent_hex: str = VOXEL_EMERALD_RING,
    reduced_motion: bool = False,
) -> dict[str, Any]:
    """Validate Quest 3 spatial anchor lock, vergence band, refresh cadence, and ROG VRAM cap."""
    violations: list[str] = []
    if not (_is_real_finite(depth_m) and MIN_VERGENCE_M <= depth_m <= MAX_VERGENCE_M):
        violations.append("VERGENCE_DEPTH_OUTSIDE_COMFORT_BAND")
    if not _is_real_finite(world_horizon_pitch_drift_deg) or abs(world_horizon_pitch_drift_deg) > 0.5:
        violations.append("WORLD_HORIZON_ANCHOR_DRIFT_EXCEEDED")
    valid_hz = isinstance(refresh_hz, int) and not isinstance(refresh_hz, bool) and refresh_hz in {72, 90, 120}
    if not valid_hz:
        violations.append("UNSUPPORTED_QUEST_REFRESH_RATE")
    if not (_is_real_finite(rog_vram_mib) and 0 <= rog_vram_mib <= ROG_SHARED_VRAM_CAP_MIB):
        violations.append("ROG_SHARED_VRAM_4740MIB_CAP_EXCEEDED")

    is_reduced = bool(reduced_motion) if isinstance(reduced_motion, bool) else False
    if not isinstance(reduced_motion, bool):
        violations.append("INVALID_REDUCED_MOTION_FLAG")

    valid_settle = _is_real_finite(settle_ms) and settle_ms >= 0.0
    if is_reduced:
        if not valid_settle or settle_ms > 120.0:
            violations.append("VR_REDUCED_MOTION_DISSOLVE_EXCEEDED")
    elif not valid_settle or settle_ms > 360.0:
        violations.append("VR_SETTLE_BUDGET_EXCEEDED")

    if not isinstance(accent_hex, str):
        violations.append("INVALID_ACCENT_HEX")
    else:
        match = _HEX_RE.match(accent_hex.strip().upper())
        if not match:
            violations.append("INVALID_ACCENT_HEX")
        elif match.group(1) == LEGACY_FORBIDDEN_HEX_BODY:
            violations.append("LEGACY_FORBIDDEN_BLUE_HEX")

    settle_frames = int(math.ceil((settle_ms * refresh_hz) / 1000.0)) if (valid_hz and valid_settle and settle_ms > 0) else 0
    return {
        "ok": len(violations) == 0,
        "settle_frames": settle_frames,
        "voxel_emerald_palette": (VOXEL_EMERALD_RING, VOXEL_EMERALD_CORE),
        "violations": violations,
    }
