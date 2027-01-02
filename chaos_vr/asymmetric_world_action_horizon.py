# SPDX-License-Identifier: MIT
"""Asymmetric world-before-action causal mask, S=12 scheduler, and halo blender (LLV-CVR-E1)."""
from __future__ import annotations

import math
from typing import Sequence

MAX_HORIZON_TOKENS = 4096


def _is_strict_int(value: object) -> bool:
    return isinstance(value, int) and not isinstance(value, bool)


def _is_finite_real(value: object) -> bool:
    return isinstance(value, (int, float)) and not isinstance(value, bool) and math.isfinite(float(value))


def build_asymmetric_world_action_mask(num_world: int, num_action: int) -> list[list[bool]]:
    """Build causal mask where world queries never attend to future action tokens."""
    if not _is_strict_int(num_world) or not _is_strict_int(num_action) or num_world < 1 or num_action < 1:
        raise ValueError("num_world and num_action must be integers >= 1")
    total = num_world + num_action
    if total > MAX_HORIZON_TOKENS:
        raise ValueError(f"total horizon tokens {total} exceeds cap {MAX_HORIZON_TOKENS}")
    mask: list[list[bool]] = []
    for q in range(total):
        row: list[bool] = []
        for k in range(total):
            if q < num_world:
                row.append(k <= q)
            else:
                row.append(k < num_world or k <= q)
        mask.append(row)
    return mask


def schedule_rolling_lookahead(
    frame_budget_ms: float = 11.1,
    lookahead_steps: int = 12,
    per_step_ms: float = 0.75,
) -> dict[str, object]:
    """Validate S=12 rolling lookahead and compare unrounded step total against 90 Hz budget."""
    if not _is_strict_int(lookahead_steps) or lookahead_steps != 12:
        raise ValueError("lookahead_steps must be S=12")
    if not _is_finite_real(frame_budget_ms) or float(frame_budget_ms) <= 0.0:
        raise ValueError("frame_budget_ms must be a positive finite real number")
    if not _is_finite_real(per_step_ms) or float(per_step_ms) < 0.0:
        raise ValueError("per_step_ms must be a non-negative finite real number")

    budget = float(frame_budget_ms)
    total_ms = lookahead_steps * float(per_step_ms)
    return {
        "lookahead_steps": lookahead_steps,
        "total_ms": round(total_ms, 3),
        "frame_budget_ms": budget,
        "within_90hz_budget": total_ms <= budget,
    }


def blend_boundary_halo(
    prev_tail: Sequence[float],
    next_head: Sequence[float],
    halo_frames: int = 2,
) -> list[float]:
    """Smooth chunk boundaries over >= 2 halo frames via monotonic linear-alpha weights."""
    if not _is_strict_int(halo_frames) or halo_frames < 2:
        raise ValueError("halo_frames must be an integer >= 2")
    if (
        isinstance(prev_tail, (str, bytes, bytearray))
        or isinstance(next_head, (str, bytes, bytearray))
        or not isinstance(prev_tail, Sequence)
        or not isinstance(next_head, Sequence)
    ):
        raise ValueError("prev_tail and next_head must be sequences of finite real numbers")
    if len(prev_tail) < halo_frames or len(next_head) < halo_frames:
        raise ValueError("input slices shorter than halo_frames")

    blended: list[float] = []
    for i in range(halo_frames):
        p_val = prev_tail[i]
        n_val = next_head[i]
        if not _is_finite_real(p_val) or not _is_finite_real(n_val):
            raise ValueError("halo slice values must be finite real numbers")
        alpha = (i + 1) / float(halo_frames + 1)
        blended.append(round((1.0 - alpha) * float(p_val) + alpha * float(n_val), 6))
    return blended
