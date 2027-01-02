# SPDX-License-Identifier: MIT
"""VR duplex voice, gaze-frustum hotword, HRTF diarization, and safety governor (QA4-CVR-E1)."""

from __future__ import annotations

from collections.abc import Iterable, Mapping, Sequence

try:
    from ._cvr4_hardening import (
        QUEST3_REFRESH_BUDGET_MS,
        ROG_MAX_VRAM_MIB,
        VOXEL_EMERALD_BRIGHT,
        VOXEL_EMERALD_PRIMARY,
        find_forbidden_legacy_hexes,
        require_bool,
        require_bounded_int,
        require_clean_str,
        require_finite_real,
        require_string_iterable,
    )
except ImportError:
    from _cvr4_hardening import (  # type: ignore[no-redef]
        QUEST3_REFRESH_BUDGET_MS,
        ROG_MAX_VRAM_MIB,
        VOXEL_EMERALD_BRIGHT,
        VOXEL_EMERALD_PRIMARY,
        find_forbidden_legacy_hexes,
        require_bool,
        require_bounded_int,
        require_clean_str,
        require_finite_real,
        require_string_iterable,
    )

VR_EMERALD_CORE = VOXEL_EMERALD_PRIMARY
VR_EMERALD_BRIGHT = VOXEL_EMERALD_BRIGHT
ROG_VRAM_CAP_MIB = ROG_MAX_VRAM_MIB
MAX_SAFE_SPL_DBA = 82.0
MAX_SAFE_TRUE_PEAK_DBTP = -1.0
QUEST3_BUDGET_MS: dict[int, float] = dict(QUEST3_REFRESH_BUDGET_MS)

_MAX_HOTWORDS = 50
_HOTWORD_WEIGHT = 50
_MIN_PILL_DEPTH_M = 0.45
_MAX_PILL_DEPTH_M = 2.50
_MAX_STEREO_DISPARITY_DEG = 1.5
_MAX_FLASH_HZ = 3.0


def _norm_zero(value: float) -> float:
    return 0.0 if value == 0.0 else value


def extract_gaze_frustum_hotwords(
    panel_terms: Sequence[tuple[str, float]],
    *,
    max_angle_deg: float = 18.0,
) -> list[dict[str, object]]:
    """Select up to 50 deduplicated terms within the viewer gaze frustum cone."""
    if isinstance(panel_terms, (str, bytes, bytearray, Mapping)) or not isinstance(
        panel_terms, Iterable
    ):
        raise ValueError("panel_terms must be a non-mapping iterable of (term, angle_deg) pairs")
    max_angle_f = require_finite_real(max_angle_deg, "max_angle_deg", lo=0.0, hi=90.0)

    seen_lower: set[str] = set()
    hotwords: list[dict[str, object]] = []

    for idx, entry in enumerate(panel_terms):
        if (
            isinstance(entry, (str, bytes, bytearray, Mapping))
            or not isinstance(entry, Sequence)
            or len(entry) != 2
        ):
            raise ValueError(f"panel_terms[{idx}] must be a 2-element (term, angle_deg) sequence")
        clean = require_clean_str(entry[0], f"panel_terms[{idx}][0]", allow_empty=True).strip()
        angle_f = require_finite_real(entry[1], f"panel_terms[{idx}][1]")

        if not clean or abs(angle_f) > max_angle_f:
            continue
        key = clean.casefold()
        if key in seen_lower or len(hotwords) >= _MAX_HOTWORDS:
            continue
        seen_lower.add(key)
        hotwords.append(
            {
                "text": clean,
                "weight": _HOTWORD_WEIGHT,
                "gaze_angle_deg": _norm_zero(round(angle_f, 2)),
            }
        )

    return hotwords


def map_diarized_speakers_to_hrtf_azimuth(speaker_ids: Sequence[str]) -> dict[str, float]:
    """Map deduplicated speaker IDs symmetrically across HRTF azimuth [-60.0, +60.0] deg."""
    raw_ids = require_string_iterable(speaker_ids, "speaker_ids")
    unique: list[str] = []
    seen: set[str] = set()

    for idx, raw_id in enumerate(raw_ids):
        cleaned = require_clean_str(raw_id, f"speaker_ids[{idx}]", allow_empty=True).strip()
        if cleaned and cleaned not in seen:
            seen.add(cleaned)
            unique.append(cleaned)

    if not unique:
        return {}
    if len(unique) == 1:
        return {unique[0]: 0.0}

    step = 120.0 / float(len(unique) - 1)
    return {
        spk: _norm_zero(round(-60.0 + idx * step, 2))
        for idx, spk in enumerate(unique)
    }


def audit_vr_duplex_voice_comfort_and_safety(
    *,
    refresh_hz: int,
    frame_time_ms: float,
    world_horizon_locked: bool,
    pill_depth_m: float,
    stereo_disparity_deg: float,
    flash_hz: float,
    spl_dba: float,
    true_peak_dbtp: float,
    rog_vram_mib: int,
    pill_palette_hex: Sequence[str] = (VR_EMERALD_CORE, VR_EMERALD_BRIGHT),
    coppa_egress_bytes: int = 0,
) -> dict[str, object]:
    """Audit Quest 3 duplex voice HUD comfort, acoustic safety, VRAM, palette, and COPPA egress."""
    hz = require_bounded_int(refresh_hz, "refresh_hz")
    if hz not in QUEST3_BUDGET_MS:
        raise ValueError(f"UNSUPPORTED_QUEST3_HZ:{hz}")
    budget_ms = QUEST3_BUDGET_MS[hz]

    ft_ms = require_finite_real(frame_time_ms, "frame_time_ms", lo=0.0)
    locked = require_bool(world_horizon_locked, "world_horizon_locked")
    depth_m = require_finite_real(pill_depth_m, "pill_depth_m")
    disparity_deg = require_finite_real(stereo_disparity_deg, "stereo_disparity_deg", lo=0.0)
    flash = require_finite_real(flash_hz, "flash_hz", lo=0.0)
    spl = require_finite_real(spl_dba, "spl_dba", lo=0.0)
    true_peak = require_finite_real(true_peak_dbtp, "true_peak_dbtp")
    vram = require_bounded_int(rog_vram_mib, "rog_vram_mib", lo=0)
    egress = require_bounded_int(coppa_egress_bytes, "coppa_egress_bytes", lo=0)
    palette = require_string_iterable(pill_palette_hex, "pill_palette_hex")

    violations: list[str] = []
    if ft_ms > budget_ms:
        violations.append(f"frame_time_exceeds_budget:{ft_ms:.2f}>{budget_ms:.2f}")
    if not locked:
        violations.append("world_horizon_must_remain_locked")
    if depth_m < _MIN_PILL_DEPTH_M or depth_m > _MAX_PILL_DEPTH_M:
        violations.append(f"vergence_depth_out_of_comfort_zone:{depth_m:.2f}")
    if disparity_deg > _MAX_STEREO_DISPARITY_DEG:
        violations.append(f"stereo_disparity_exceeds_limit:{disparity_deg:.2f}")
    if flash > _MAX_FLASH_HZ:
        violations.append(f"flash_rate_exceeds_limit:{flash:.2f}")
    if spl > MAX_SAFE_SPL_DBA or true_peak > MAX_SAFE_TRUE_PEAK_DBTP:
        violations.append("acoustic_safety_limit_exceeded")
    if vram > ROG_VRAM_CAP_MIB:
        violations.append(f"rog_vram_exceeds_cap:{vram}>{ROG_VRAM_CAP_MIB}")

    legacy_hits: set[str] = set()
    for color in palette:
        legacy_hits.update(find_forbidden_legacy_hexes(color))
    if legacy_hits:
        violations.append("forbidden_legacy_blue_palette")

    if egress > 0:
        violations.append("coppa_egress_must_be_zero")

    return {
        "safe": len(violations) == 0,
        "budget_ms": budget_ms,
        "violations": violations,
    }
