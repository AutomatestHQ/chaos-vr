# SPDX-License-Identifier: MIT
"""Meta Quest 3 (72/90/120 Hz) MSDF spatial typography & vestibular vection firewall."""

from __future__ import annotations

from dataclasses import dataclass
import math
import re

VR_DOWNGRADED_EFFECTS = frozenset(
    {"TX08", "TX11", "TX13", "TX18", "TX24", "TX26", "TX31", "TX33", "TX36"}
)
VR_APPROVED_SPATIAL = frozenset({"TX02", "TX09", "TX16", "TX23", "TX30"})
VOXEL_EMERALD_TOKENS = {"ring": "#3C8527", "core": "#4ADE32", "canvas": "#0F172A"}
ROG_VRAM_CAP_MIB = 4740

_SUPPORTED_REFRESH_HZ = frozenset({72, 90, 120})
_EFFECT_ID_RE = re.compile(r"\A(?:TX(?:0[1-9]|[12][0-9]|3[0-6]))\Z")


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
class SpatialTypographyPlan:
    requested_id: str
    effective_id: str
    downgraded: bool
    depth_m: float
    velocity_mps: float
    renderer: str


def audit_vr_kinetic_typography(
    effect_id: str,
    *,
    depth_m: float = 1.8,
    velocity_mps: float = 0.20,
    refresh_hz: int = 90,
    vram_mib: int = 2048,
) -> SpatialTypographyPlan:
    """Audit a TX01..TX36 kinetic text effect for Quest 3 stereo comfort and vection safety."""
    if not isinstance(effect_id, str) or not _EFFECT_ID_RE.fullmatch(effect_id):
        raise ValueError("UNKNOWN_KINETIC_TEXT_EFFECT")
    if not _is_strict_int(refresh_hz) or refresh_hz not in _SUPPORTED_REFRESH_HZ:
        raise ValueError(f"UNSUPPORTED_QUEST3_HZ:{refresh_hz!r}")
    if not _is_strict_int(vram_mib) or vram_mib < 0:
        raise ValueError("INVALID_VRAM_MIB")
    if vram_mib > ROG_VRAM_CAP_MIB:
        raise ValueError("ROG_VRAM_CEILING_EXCEEDED")
    if not _is_finite_real(depth_m):
        raise ValueError("VERGENCE_ACCOMMODATION_ZONE_VIOLATION")
    depth_val = float(depth_m)
    if not (1.2 <= depth_val <= 2.5):
        raise ValueError("VERGENCE_ACCOMMODATION_ZONE_VIOLATION")
    if not _is_finite_real(velocity_mps):
        raise ValueError("VR_TYPOGRAPHY_VELOCITY_EXCEEDED")
    vel_val = float(velocity_mps)
    if vel_val < 0.0 or vel_val > 0.35:
        raise ValueError("VR_TYPOGRAPHY_VELOCITY_EXCEEDED")
    if effect_id in VR_DOWNGRADED_EFFECTS:
        return SpatialTypographyPlan(effect_id, "TX09", True, depth_val, 0.0, "msdf_static_reveal")
    return SpatialTypographyPlan(effect_id, effect_id, False, depth_val, vel_val, "msdf_spatial")
