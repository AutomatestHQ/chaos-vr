# SPDX-License-Identifier: MIT
"""Quest 3 (72/90/120 Hz) diegetic spatial micro-interaction comfort governor."""

from __future__ import annotations

from collections.abc import Sequence
import math
import re
import unicodedata

VOXEL_EMERALD_DARK = "#3C8527"
VOXEL_EMERALD_LIGHT = "#4ADE32"
ALLOWED_HZ = frozenset({72, 90, 120})
MAX_ROG_VRAM_MIB = 4740
MAX_CARD_TILT_DEG = 6.0

_STRICT_HEX6_RE = re.compile(r"\A#[0-9A-Fa-f]{6}\Z")


def _is_strict_int(value: object) -> bool:
    return isinstance(value, int) and not isinstance(value, bool)


def _is_finite_real(value: object) -> bool:
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        return False
    try:
        return math.isfinite(float(value))
    except OverflowError:
        return False


def _is_valid_hex6(value: object) -> bool:
    if not isinstance(value, str):
        return False
    if any(unicodedata.category(ch)[0] == "C" for ch in value):
        return False
    return bool(_STRICT_HEX6_RE.match(value))


def _is_voxel_emerald_pair(palette_pair: object) -> bool:
    if isinstance(palette_pair, (str, bytes, bytearray)) or not isinstance(
        palette_pair, Sequence
    ):
        return False
    if len(palette_pair) != 2:
        return False
    first, second = palette_pair[0], palette_pair[1]
    if not (_is_valid_hex6(first) and _is_valid_hex6(second)):
        return False
    return (first.upper(), second.upper()) == (
        VOXEL_EMERALD_DARK,
        VOXEL_EMERALD_LIGHT,
    )


def audit_vr_diegetic_microinteraction(
    *,
    refresh_hz: int,
    frame_ms: float,
    pinch_slide_ratio: float,
    has_single_pinch_button: bool,
    long_press_dwell_ms: int,
    gaze_deadzone_deg: float,
    head_locked_toast: bool,
    vergence_m: float,
    flash_hz: float,
    rog_vram_mib: int,
    palette_pair: tuple[str, str],
    card_tilt_deg: float = 0.0,
) -> list[str]:
    """Audit Quest 3 diegetic micro-interaction parameters and return violation codes."""
    errors: list[str] = []

    if (
        not _is_strict_int(refresh_hz)
        or refresh_hz not in ALLOWED_HZ
        or not _is_finite_real(frame_ms)
        or float(frame_ms) <= 0.0
        or float(frame_ms) > (1000.0 / refresh_hz)
    ):
        errors.append("QUEST3_FRAME_BUDGET_EXCEEDED")

    valid_slide = _is_finite_real(pinch_slide_ratio) and (
        0.0 <= float(pinch_slide_ratio) <= 1.0
    )
    valid_pinch_btn = isinstance(has_single_pinch_button, bool)
    if not valid_slide or (
        float(pinch_slide_ratio) < 0.88
        and not (valid_pinch_btn and has_single_pinch_button)
    ):
        errors.append("SPATIAL_SLIDE_HYSTERESIS_OR_SINGLE_PINCH_REQUIRED")

    if not (valid_pinch_btn and has_single_pinch_button):
        errors.append("WCAG_251_SINGLE_PINCH_FALLBACK_MISSING")

    if (
        not _is_strict_int(long_press_dwell_ms)
        or long_press_dwell_ms < 450
        or not _is_finite_real(gaze_deadzone_deg)
        or float(gaze_deadzone_deg) < 0.0
        or float(gaze_deadzone_deg) > 1.5
    ):
        errors.append("RADIAL_PIE_DWELL_OR_DEADZONE_UNSAFE")

    if (
        not isinstance(head_locked_toast, bool)
        or head_locked_toast
        or not _is_finite_real(vergence_m)
        or not (0.45 <= float(vergence_m) <= 2.50)
    ):
        errors.append("TORSO_ANCHORED_VERGENCE_VIOLATION")

    if (
        not _is_finite_real(flash_hz)
        or float(flash_hz) < 0.0
        or float(flash_hz) > 3.0
    ):
        errors.append("WCAG_231_FLASH_EXCEEDED")

    if (
        not _is_strict_int(rog_vram_mib)
        or rog_vram_mib < 0
        or rog_vram_mib > MAX_ROG_VRAM_MIB
    ):
        errors.append("ROG_VRAM_CEILING_EXCEEDED")

    if not _is_voxel_emerald_pair(palette_pair):
        errors.append("VOXEL_EMERALD_PALETTE_MISMATCH")

    if (
        not _is_finite_real(card_tilt_deg)
        or abs(float(card_tilt_deg)) > MAX_CARD_TILT_DEG
    ):
        errors.append("DIEGETIC_CARD_TILT_EXCEEDED")

    return errors
