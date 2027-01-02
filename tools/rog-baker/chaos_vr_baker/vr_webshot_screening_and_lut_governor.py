# SPDX-License-Identifier: MIT
"""Clean-room VR WebShot screening and VRAM-safe .cube LUT budget governor (OPF-CVR-E1)."""
from __future__ import annotations

from typing import Any

MAX_VR_WEBGL_CONTEXTS = 8
MAX_ROG_VRAM_MIB = 4740
MAX_SUPPORTED_LUT_DIM = 33


def _is_strict_int(value: object) -> bool:
    return isinstance(value, int) and not isinstance(value, bool)


def evaluate_vr_lut_job(lut_dim: int, active_webgl: int, reserved_vram_mib: int) -> dict[str, Any]:
    """Validate that a VR WebShot LUT bake fits within ROG shared-GPU and WebGL #1002 budgets."""
    if not _is_strict_int(lut_dim) or lut_dim < 2 or lut_dim > MAX_SUPPORTED_LUT_DIM:
        return {"ok": False, "reason": "lut_dim_out_of_bounds"}
    if not _is_strict_int(active_webgl) or active_webgl < 0 or active_webgl > MAX_VR_WEBGL_CONTEXTS:
        return {"ok": False, "reason": "webgl_context_cap_exceeded"}
    if not _is_strict_int(reserved_vram_mib) or reserved_vram_mib < 0 or reserved_vram_mib > MAX_ROG_VRAM_MIB:
        return {"ok": False, "reason": "vram_budget_exceeded"}
    return {
        "ok": True,
        "lut_entries": lut_dim ** 3,
        "active_webgl": active_webgl,
        "reserved_vram_mib": reserved_vram_mib,
    }


def check_frame_lock_for_stereo_pair(left_frame: int, right_frame: int) -> bool:
    """Ensure left/right stereo eyes never drift out of integer frame lock."""
    if not _is_strict_int(left_frame) or not _is_strict_int(right_frame):
        return False
    return left_frame >= 0 and left_frame == right_frame
