# SPDX-License-Identifier: MIT
"""ADR-VSC-CVR-009: Meta Quest 3 (72/90/120 Hz) 2.5D PageCam spatial comfort
governor, stereo vergence clamp, spring damping check, and ROG RTX 3060
4,740 MiB VRAM baker fence.
"""
from __future__ import annotations

import math
from typing import Any, Mapping

ALLOWED_REFRESH_HZ: frozenset[int] = frozenset({72, 90, 120})
MAX_TILT_DEG = 15.0
VIGNETTE_TRIGGER_DEG_S = 30.0
HARD_REJECT_DEG_S = 60.0
MIN_VERGENCE_M = 0.55
MAX_VERGENCE_M = 2.40
MIN_DAMPING_RATIO = 0.85
MAX_BAKER_VRAM_MIB = 4740
FORBIDDEN_HEX = "#" + "005596"


def _is_strict_int(value: object) -> bool:
    return isinstance(value, int) and not isinstance(value, bool)


def _is_finite_real(value: object) -> bool:
    return isinstance(value, (int, float)) and not isinstance(value, bool) and math.isfinite(float(value))


def evaluate_vr_pagecam_comfort(pose: Mapping[str, Any]) -> dict[str, Any]:
    """Validate 2.5D PageCam spatial comfort, vergence, damping, palette, and VRAM bounds."""
    if not isinstance(pose, Mapping):
        raise TypeError("pose must be a mapping")

    issues: list[str] = []

    raw_hz = pose.get("refresh_hz", 90)
    if not _is_strict_int(raw_hz):
        hz = -1
        issues.append(f"unsupported_quest3_hz:{raw_hz}")
    else:
        hz = raw_hz
        if hz not in ALLOWED_REFRESH_HZ:
            issues.append(f"unsupported_quest3_hz:{hz}")

    raw_hex = pose.get("accent_hex", "#3C8527")
    if not isinstance(raw_hex, str):
        issues.append("invalid_accent_hex")
    else:
        norm_hex = raw_hex.strip().upper()
        if norm_hex == FORBIDDEN_HEX:
            issues.append("forbidden_legacy_sapphire")
        elif raw_hex != raw_hex.strip():
            issues.append("accent_hex_whitespace_padding_forbidden")

    raw_roll = pose.get("roll_deg", 0.0)
    if not _is_finite_real(raw_roll):
        issues.append("non_finite_roll_deg")
    elif abs(float(raw_roll)) > 0.001:
        issues.append("forced_camera_roll_forbidden")

    raw_pitch = pose.get("pitch_deg", 0.0)
    if not _is_finite_real(raw_pitch):
        issues.append("non_finite_pitch_deg")
    elif abs(float(raw_pitch)) > MAX_TILT_DEG:
        issues.append("pitch_exceeds_15deg")

    raw_yaw = pose.get("yaw_deg", 0.0)
    if not _is_finite_real(raw_yaw):
        issues.append("non_finite_yaw_deg")
    elif abs(float(raw_yaw)) > MAX_TILT_DEG:
        issues.append("yaw_exceeds_15deg")

    raw_ang_vel = pose.get("angular_velocity_deg_s", 0.0)
    engage_vignette = False
    if not _is_finite_real(raw_ang_vel):
        issues.append("non_finite_angular_velocity_deg_s")
    else:
        ang_vel = abs(float(raw_ang_vel))
        engage_vignette = ang_vel > VIGNETTE_TRIGGER_DEG_S
        if ang_vel > HARD_REJECT_DEG_S:
            issues.append("angular_velocity_exceeds_60_deg_s")

    raw_vergence = pose.get("vergence_m", 1.2)
    if not _is_finite_real(raw_vergence):
        issues.append(f"vergence_out_of_clamp:{raw_vergence}")
    else:
        vergence_m = float(raw_vergence)
        if not (MIN_VERGENCE_M <= vergence_m <= MAX_VERGENCE_M):
            issues.append(f"vergence_out_of_clamp:{vergence_m}")

    raw_zeta = pose.get("damping_ratio", 1.0)
    if not _is_finite_real(raw_zeta):
        issues.append(f"underdamped_spring_zeta:{raw_zeta}")
    else:
        zeta = float(raw_zeta)
        if zeta < MIN_DAMPING_RATIO:
            issues.append(f"underdamped_spring_zeta:{zeta}")

    raw_vram = pose.get("baker_vram_mib", 0)
    if not _is_strict_int(raw_vram) or raw_vram < 0:
        issues.append(f"invalid_baker_vram_mib:{raw_vram}")
    elif raw_vram > MAX_BAKER_VRAM_MIB:
        issues.append(f"baker_vram_exceeds_4740_mib:{raw_vram}")

    raw_coppa = pose.get("coppa_egress_bytes", 0)
    if not _is_strict_int(raw_coppa) or raw_coppa != 0:
        issues.append(f"coppa_egress_forbidden:{raw_coppa}")

    return {
        "safe": len(issues) == 0,
        "engage_comfort_vignette": engage_vignette,
        "refresh_hz": hz,
        "issues": issues,
    }
