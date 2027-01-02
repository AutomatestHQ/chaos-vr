# SPDX-License-Identifier: MIT
"""Quest 3 (72/90/120 Hz) & ROG (<= 4,740 MiB VRAM) frame-coupled elastic loop governor for Chaos VR (DRY-CVR-E1)."""
from __future__ import annotations

import math
from typing import Any, Mapping

VALID_REFRESH_HZ = frozenset({72, 90, 120})
MAX_ROG_VRAM_MIB = 4740
VOXEL_EMERALD = "#3C8527"
VOXEL_LIME = "#4ADE32"
_LEGACY_BLUE = "#" + bytes((0x00, 0x55, 0x96)).hex()


def _is_strict_int(value: object) -> bool:
    return isinstance(value, int) and not isinstance(value, bool)


def _is_finite_real(value: object) -> bool:
    return isinstance(value, (int, float)) and not isinstance(value, bool) and math.isfinite(float(value))


def schedule_vr_companion_loops(
    *,
    refresh_hz: int,
    render_time_ms: float,
    loop_step_ms: Mapping[int, float],
    rog_vram_mib: int,
    vergence_m: float = 1.25,
    disparity_deg: float = 0.85,
    pulse_hz: float = 1.0,
    audio_dba: float = 72.0,
    audio_dbtp: float = -1.5,
    palette_hex: str = VOXEL_EMERALD,
    coppa_egress_bytes: int = 0,
) -> dict[str, Any]:
    """Monotonically clamp companion loop depth K in {4..1} to Quest 3 frame budget and comfort firewall."""
    if not _is_strict_int(refresh_hz) or refresh_hz not in VALID_REFRESH_HZ:
        raise ValueError(f"Unsupported Quest 3 refresh_hz: {refresh_hz}")
    if not _is_strict_int(rog_vram_mib) or rog_vram_mib > MAX_ROG_VRAM_MIB or rog_vram_mib <= 0:
        raise ValueError(f"ROG VRAM out of bounds: {rog_vram_mib}")
    if (
        not _is_finite_real(vergence_m)
        or not _is_finite_real(disparity_deg)
        or not _is_finite_real(pulse_hz)
        or not (0.45 <= float(vergence_m) <= 2.50)
        or not (0.0 <= float(disparity_deg) <= 1.50)
        or not (0.0 <= float(pulse_hz) <= 3.0)
    ):
        raise ValueError("VR vergence, disparity, or WCAG 2.3.1 3 Hz flash comfort violation")
    if (
        not _is_finite_real(audio_dba)
        or not _is_finite_real(audio_dbtp)
        or float(audio_dba) < 0.0
        or float(audio_dba) > 82.0
        or float(audio_dbtp) > -1.0
    ):
        raise ValueError("VR spatial audio comfort ceiling exceeded")
    if (
        not _is_strict_int(coppa_egress_bytes)
        or coppa_egress_bytes != 0
        or not isinstance(palette_hex, str)
        or palette_hex != palette_hex.strip()
        or palette_hex.lower() == _LEGACY_BLUE
    ):
        raise ValueError("COPPA zero-egress or Caliber palette violation")
    if not _is_finite_real(render_time_ms) or float(render_time_ms) < 0.0:
        raise ValueError(f"Invalid render_time_ms: {render_time_ms}")
    if not isinstance(loop_step_ms, Mapping):
        raise ValueError("loop_step_ms must be a mapping for K in {1, 2, 3, 4}")
    if any(isinstance(key, bool) for key in loop_step_ms.keys()):
        raise ValueError("loop_step_ms keys must be strict integers (bool keys forbidden)")

    validated_steps: dict[int, float] = {}
    for k in (1, 2, 3, 4):
        if k not in loop_step_ms or not _is_finite_real(loop_step_ms[k]) or float(loop_step_ms[k]) <= 0.0:
            raise ValueError(f"loop_step_ms[{k}] must be a positive finite real number")
        validated_steps[k] = float(loop_step_ms[k])
    if not (validated_steps[1] <= validated_steps[2] <= validated_steps[3] <= validated_steps[4]):
        raise ValueError("loop_step_ms must be monotonically non-decreasing across K in {1, 2, 3, 4}")

    frame_budget_ms = 1000.0 / float(refresh_hz)
    headroom_ms = frame_budget_ms - float(render_time_ms)
    if headroom_ms <= 0.0:
        raise ValueError("Zero frame headroom remaining after render pass")

    chosen_k: int | None = None
    for k in (4, 3, 2, 1):
        if validated_steps[k] <= headroom_ms:
            chosen_k = k
            break
    if chosen_k is None:
        raise ValueError("Minimum loop step K=1 exceeds remaining frame headroom")

    # Disable self-speculative loop_draft for K <= 2 (Section 4.3 crossover proof: 1.056x < 1.10x)
    draft_width = 3 if chosen_k >= 3 and validated_steps[1] * 2.0 <= headroom_ms else 0
    return {
        "loops": chosen_k,
        "conditioning_max_loops": 4,
        "kv_mode": "last_loop",
        "draft_width": draft_width,
        "frame_budget_ms": round(frame_budget_ms, 3),
        "headroom_ms": round(headroom_ms, 3),
        "palette": {"emerald": VOXEL_EMERALD, "lime": VOXEL_LIME},
        "coppa_egress_bytes": 0,
    }
