# SPDX-License-Identifier: MIT
"""Quest 3 (90 Hz) spatial panel unslop and stereo shimmer governor."""

from __future__ import annotations

from dataclasses import dataclass
import math

MAX_NESTING = 2
MAX_GRAIN_CPD = 0.42
MAX_DISPARITY_DEG = 1.45
MAX_FLASH_HZ = 3.0
MAX_REVEAL_MS = 240.0
QUEST3_HZ = 90


def _is_strict_int(value: object) -> bool:
    return isinstance(value, int) and not isinstance(value, bool)


def _is_finite_real(value: object) -> bool:
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        return False
    try:
        return math.isfinite(float(value))
    except OverflowError:
        return False


@dataclass(frozen=True)
class VrPanelCheck:
    passed: bool
    violations: tuple[str, ...]
    effective_reveal_ms: float
    ungrounded_floating: bool


def govern_vr_panel(
    nesting_depth: int,
    tether_mode: str,
    grain_cpd: float,
    disparity_deg: float,
    flash_hz: float,
    reveal_ms: float,
    reduced_motion: bool = False,
) -> VrPanelCheck:
    """Audit a Quest 3 diegetic spatial panel for nesting, tether, and shimmer."""
    violations: list[str] = []

    if not _is_strict_int(nesting_depth) or not (0 <= nesting_depth <= MAX_NESTING):
        violations.append("nesting_depth_gt_2")

    ungrounded = not isinstance(tether_mode, str) or tether_mode not in (
        "z0_hud",
        "surface_normal",
    )
    if ungrounded:
        violations.append("ungrounded_floating")

    if not _is_finite_real(grain_cpd) or not (0.0 <= float(grain_cpd) <= MAX_GRAIN_CPD):
        violations.append("grain_moire_shimmer")

    if not _is_finite_real(disparity_deg) or not (
        0.0 <= float(disparity_deg) <= MAX_DISPARITY_DEG
    ):
        violations.append("stereo_disparity_gt_1_45")

    if not _is_finite_real(flash_hz) or not (0.0 <= float(flash_hz) <= MAX_FLASH_HZ):
        violations.append("wcag_flash_gt_3hz")

    valid_reveal = _is_finite_real(reveal_ms) and float(reveal_ms) >= 0.0
    if not isinstance(reduced_motion, bool):
        eff = float(reveal_ms) if valid_reveal else -1.0
        violations.append("reveal_ms_gt_240")
    elif not valid_reveal:
        eff = -1.0
        violations.append("reveal_ms_gt_240")
    elif reduced_motion:
        eff = 0.0
    else:
        eff = float(reveal_ms)
        if eff > MAX_REVEAL_MS:
            violations.append("reveal_ms_gt_240")

    return VrPanelCheck(not violations, tuple(violations), eff, ungrounded)
