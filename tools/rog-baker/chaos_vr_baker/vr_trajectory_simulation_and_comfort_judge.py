# SPDX-License-Identifier: MIT
"""90Hz PCVR comfort & locomotion multi-persona trajectory simulator
and frame-jitter judge (clean-room, +0 deps).
"""
from __future__ import annotations

import math
from dataclasses import dataclass
from typing import Dict, List, Sequence

FRAME_BUDGET_90HZ_MS = 11.11
JITTER_WARN_MS = 9.50
ROG_VRAM_CAP_MIB = 4740


@dataclass(frozen=True)
class VrFrameSpan:
    persona: str
    frame_time_ms: float
    locomotion_mode: str  # "teleport" | "snap_turn" | "smooth"
    vram_mib: int
    nausea_spike: bool = False


def judge_vr_comfort_trajectory(frames: Sequence[VrFrameSpan]) -> Dict[str, object]:
    if not frames:
        return {"verdict": "FAIL", "reasons": ["empty_frames"]}
    reasons: List[str] = []
    jitter_count = 0
    consecutive_nausea = 0
    max_consecutive_nausea = 0
    for f in frames:
        if not math.isfinite(f.frame_time_ms) or f.frame_time_ms < 0.0:
            reasons.append(f"invalid_frame_time:{f.persona}:{f.frame_time_ms}")
        else:
            if f.frame_time_ms > FRAME_BUDGET_90HZ_MS:
                reasons.append(f"frame_drop:{f.persona}:{f.frame_time_ms:.2f}>{FRAME_BUDGET_90HZ_MS}")
            if f.frame_time_ms > JITTER_WARN_MS:
                jitter_count += 1
        if f.vram_mib < 0:
            reasons.append(f"invalid_vram:{f.vram_mib}")
        elif f.vram_mib > ROG_VRAM_CAP_MIB:
            reasons.append(f"vram_exceeded:{f.vram_mib}>{ROG_VRAM_CAP_MIB}")
        if f.nausea_spike:
            consecutive_nausea += 1
            max_consecutive_nausea = max(max_consecutive_nausea, consecutive_nausea)
        else:
            consecutive_nausea = 0
    if max_consecutive_nausea >= 2:
        reasons.append(f"atql_motion_sickness_loop:len={max_consecutive_nausea}")
    return {
        "verdict": "PASS" if not reasons else "FAIL",
        "frame_count": len(frames),
        "jitter_count": jitter_count,
        "peak_vram_mib": max(f.vram_mib for f in frames),
        "max_consecutive_nausea": max_consecutive_nausea,
        "reasons": reasons,
    }
