#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Meta Quest 3 (72/90/120 Hz) spatial duet rig upsampler & comfort governor (ADR-CVS-CVR-009)."""
from __future__ import annotations

import math
from typing import Any, Sequence

VOXEL_EMERALD = ("#3C8527", "#4ADE32")
ALLOWED_QUEST3_HZ = frozenset({72, 90, 120})
MAX_TELEMETRY_SAMPLES = 1_000_000
MAX_ROG_VRAM_MIB = 4740


def _is_strict_int(value: object) -> bool:
    return isinstance(value, int) and not isinstance(value, bool)


def _is_finite_real(value: object) -> bool:
    return isinstance(value, (int, float)) and not isinstance(value, bool) and math.isfinite(float(value))


def upsample_articulatory_telemetry(
    samples_60hz: Sequence[float],
    target_hz: int,
) -> list[float]:
    """Deterministically upsample 60 Hz articulatory telemetry to Quest 3 72/90/120 Hz."""
    if not _is_strict_int(target_hz) or target_hz not in ALLOWED_QUEST3_HZ:
        raise ValueError("Quest 3 target_hz must be 72, 90, or 120")
    if isinstance(samples_60hz, (str, bytes, bytearray)) or not isinstance(samples_60hz, Sequence):
        raise ValueError("samples_60hz must be a sequence of finite real numbers")
    if len(samples_60hz) > MAX_TELEMETRY_SAMPLES:
        raise ValueError(f"samples_60hz length exceeds cap {MAX_TELEMETRY_SAMPLES}")

    validated: list[float] = []
    for sample in samples_60hz:
        if not _is_finite_real(sample):
            raise ValueError("samples_60hz must contain only finite real numbers")
        validated.append(float(sample))

    if len(validated) < 2:
        return validated

    out_len = max(2, int(round((len(validated) - 1) * (target_hz / 60.0))) + 1)
    out: list[float] = []
    for i in range(out_len):
        pos = i * (len(validated) - 1) / (out_len - 1)
        lo = int(pos)
        hi = min(len(validated) - 1, lo + 1)
        t = pos - lo
        out.append(round(validated[lo] * (1.0 - t) + validated[hi] * t, 5))
    return out


def validate_spatial_duet_envelope(
    *,
    azimuth_deg: float,
    spl_dba: float,
    true_peak_dbtp: float,
    vergence_m: float,
    disparity_deg: float,
    glow_pulse_hz: float,
    coppa_egress: bool = False,
    vram_mib: int = 3900,
) -> dict[str, Any]:
    """Validate Meta Quest 3 spatial duet HRTF, vergence, disparity, WCAG 2.3.1, COPPA, and VRAM bounds."""
    errors: list[str] = []
    if not _is_finite_real(azimuth_deg) or not (-60.0 <= float(azimuth_deg) <= 60.0):
        errors.append("azimuth_out_of_bounds")
    if (
        not _is_finite_real(spl_dba)
        or not _is_finite_real(true_peak_dbtp)
        or float(spl_dba) < 0.0
        or float(spl_dba) > 82.0
        or float(true_peak_dbtp) > -1.0
    ):
        errors.append("audio_loudness_limit_exceeded")
    if not _is_finite_real(vergence_m) or not (0.45 <= float(vergence_m) <= 2.50):
        errors.append("vergence_out_of_bounds")
    if not _is_finite_real(disparity_deg) or float(disparity_deg) < 0.0 or float(disparity_deg) > 1.5:
        errors.append("disparity_exceeds_1_5_deg")
    if not _is_finite_real(glow_pulse_hz) or float(glow_pulse_hz) < 0.0 or float(glow_pulse_hz) > 3.0:
        errors.append("wcag_231_pulse_exceeds_3hz")
    if not isinstance(coppa_egress, bool) or coppa_egress:
        errors.append("coppa_egress_forbidden")
    if not _is_strict_int(vram_mib) or vram_mib < 0 or vram_mib > MAX_ROG_VRAM_MIB:
        errors.append("vram_ceiling_exceeded")
    return {"ok": not errors, "errors": errors, "palette": list(VOXEL_EMERALD)}
