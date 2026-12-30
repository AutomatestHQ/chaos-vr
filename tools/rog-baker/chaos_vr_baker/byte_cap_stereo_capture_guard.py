# SPDX-License-Identifier: MIT
"""Clean-room Wave VSK stereo SBS/OU VR capture & replay byte-cap guard.

Provenance:
- Clean-room implementation (0 copied lines, +0 third-party dependencies).
- Inspired by Video Shrink v1.1 (MIT, KingMrock/video-shrink,
  commit bcdc27b291690ace5270cbf6fd3e10a4c6a51823) and ByteCapBench.
- AGPL-3.0 compressO (commit 541e4ae02284de37f1cd74308040e4e3dadcb294) is hard-firewalled.
"""

from __future__ import annotations

import math
from dataclasses import dataclass

MAX_STEREO_DISPARITY_DEG = 1.5
MAX_WCAG_FLASH_HZ = 3.0
MAX_PCVR_VRAM_MIB = 4_740


@dataclass(frozen=True)
class StereoCaptureVerdict:
    passed: bool
    profile: str
    reasons: tuple[str, ...]


def validate_stereo_byte_cap_capture(
    layout: str,
    width: int,
    height: int,
    size_bytes: int,
    cap_bytes: int,
    disparity_deg: float,
    flash_hz: float,
    profile: str,
    projected_vram_mib: int = 0,
) -> StereoCaptureVerdict:
    """Validates SBS/OU chroma alignment, stereo disparity, WCAG flash & VRAM budgets."""
    reasons: list[str] = []

    if layout not in ("sbs", "ou"):
        reasons.append("unsupported_stereo_layout")
    if width <= 0 or height <= 0:
        reasons.append("invalid_dimensions")
    else:
        if layout == "sbs" and width % 4 != 0:
            reasons.append("sbs_width_not_divisible_by_4_yuv420p")
        if layout == "ou" and height % 4 != 0:
            reasons.append("ou_height_not_divisible_by_4_yuv420p")
        if height % 2 != 0 or width % 2 != 0:
            reasons.append("odd_chroma_dimension")

    if size_bytes <= 0 or cap_bytes <= 0 or size_bytes > cap_bytes:
        reasons.append("exceeds_byte_cap")

    if not math.isfinite(disparity_deg) or abs(disparity_deg) > MAX_STEREO_DISPARITY_DEG:
        reasons.append("stereo_disparity_exceeds_1_5_deg")

    if not math.isfinite(flash_hz) or flash_hz < 0.0 or flash_hz > MAX_WCAG_FLASH_HZ:
        reasons.append("wcag_231_flash_rate_exceeded")

    if projected_vram_mib < 0:
        reasons.append("invalid_negative_vram")

    if profile == "mobile_cardoo_60hz":
        pass
    elif profile == "rog_pcvr_90hz":
        if projected_vram_mib > MAX_PCVR_VRAM_MIB:
            reasons.append("exceeds_pcvr_vram_ceiling_4740mib")
    else:
        reasons.append("unsupported_vr_profile")

    return StereoCaptureVerdict(len(reasons) == 0, profile, tuple(reasons))
