# SPDX-License-Identifier: MIT
"""PCVR 90Hz VRAM & PCIe co-residency planner for Depth-Anything-V2 + strata-poly."""
from __future__ import annotations

import math
from dataclasses import dataclass

ROG_VRAM_CAP_MIB = 4740
DEPTH_TRT_MIB = 310
OU3D_FSR1_MIB = 190
PCVR_RESERVE_MIB = DEPTH_TRT_MIB + OU3D_FSR1_MIB  # 500 MiB
VR_FRAME_JITTER_MS_CAP = 9.5


@dataclass(frozen=True)
class CoResidencyPlan:
    mode: str  # "CO_RESIDENT_THROTTLED", "OFFLOAD_OP13_ZERO_VRAM", "LLM_ONLY"
    strata_vram_budget_mib: int
    pcvr_vram_reserve_mib: int
    adapt_swaps: int
    active_endpoint: str
    within_cap: bool


def plan_pcvr_strata_co_residency(
    *,
    pcvr_active: bool,
    vr_frame_time_ms: float,
    vram_cap_mib: int = ROG_VRAM_CAP_MIB,
) -> CoResidencyPlan:
    if vram_cap_mib <= 0:
        raise ValueError("vram_cap_mib must be > 0")
    if not pcvr_active:
        return CoResidencyPlan(
            mode="LLM_ONLY",
            strata_vram_budget_mib=min(4367, vram_cap_mib),
            pcvr_vram_reserve_mib=0,
            adapt_swaps=64,
            active_endpoint="http://127.0.0.1:18080",
            within_cap=True,
        )

    # Fail closed to OP13 offload if frame time is non-finite, negative, or exceeds 9.5ms jitter cap.
    if not math.isfinite(vr_frame_time_ms) or vr_frame_time_ms < 0.0 or vr_frame_time_ms > VR_FRAME_JITTER_MS_CAP:
        return CoResidencyPlan(
            mode="OFFLOAD_OP13_ZERO_VRAM",
            strata_vram_budget_mib=0,
            pcvr_vram_reserve_mib=PCVR_RESERVE_MIB,
            adapt_swaps=0,
            active_endpoint="http://127.0.0.1:18083",
            within_cap=PCVR_RESERVE_MIB <= vram_cap_mib,
        )

    strata_budget = max(0, vram_cap_mib - PCVR_RESERVE_MIB)  # 4240 MiB at 4740 cap
    return CoResidencyPlan(
        mode="CO_RESIDENT_THROTTLED",
        strata_vram_budget_mib=strata_budget,
        pcvr_vram_reserve_mib=PCVR_RESERVE_MIB,
        adapt_swaps=32,
        active_endpoint="http://127.0.0.1:18080",
        within_cap=(strata_budget + PCVR_RESERVE_MIB) <= vram_cap_mib,
    )
