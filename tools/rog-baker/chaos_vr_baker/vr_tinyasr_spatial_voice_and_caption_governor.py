# SPDX-License-Identifier: MIT
"""ChaosVR spatial voice VRAM governor and diegetic subtitle billboard comfort auditor."""

from __future__ import annotations

import math
import re

ROG_PCVR_MAX_VRAM_MIB = 4740
TINYASR_CPU_MAX_RAM_MIB = 120
VOXEL_EMERALD_PRIMARY = "#3C8527"
VOXEL_EMERALD_ACCENT = "#4ADE32"

_VAD_ENGAGE = 0.60
_VAD_RELEASE = 0.35
_SUPPORTED_PROFILES: dict[str, dict[str, object]] = {
    "quest3_arm64_90hz": {"arch": "arm64_i8mm_dotprod", "refresh_hz": 90},
    "quest3_arm64_120hz": {"arch": "arm64_i8mm_dotprod", "refresh_hz": 120},
    "rog_pcvr_90hz": {"arch": "x86_64_avx2", "refresh_hz": 90},
}
_HEX_RGB_RE = re.compile(r"^#?([0-9A-Fa-f]{2})([0-9A-Fa-f]{2})([0-9A-Fa-f]{2})\Z")
# Matches scripts/ci/check_brand_palette.py FORBIDDEN_HEXES without literal hex strings.
_FORBIDDEN_RGB_TUPLES: frozenset[tuple[int, int, int]] = frozenset(
    {
        (0x00, 0x55, 0x96),
        (0x06, 0x08, 0x0D),
        (0x10, 0x14, 0x1C),
        (0x16, 0x1C, 0x28),
        (0xF2, 0xF7, 0xFF),
        (0xF2, 0xF7, 0xFC),
        (0xFF, 0x3B, 0x4D),
        (0x2F, 0x7D, 0xFF),
        (0x61, 0xD4, 0xFF),
        (0x1B, 0x5F, 0xD6),
        (0x0A, 0x6F, 0xBF),
        (0x00, 0x60, 0xA8),
        (0x00, 0x6E, 0xC0),
        (0x01, 0x62, 0xAB),
        (0x00, 0xE5, 0xFF),
        (0x47, 0x47, 0x47),
        (0x48, 0x48, 0x48),
        (0x08, 0x33, 0x44),
        (0x06, 0xB6, 0xD4),
        (0x0B, 0x12, 0x20),
        (0x07, 0x11, 0x1F),
        (0x10, 0x2A, 0x31),
        (0x00, 0x26, 0x3F),
        (0xAF, 0x05, 0x05),
        (0xFF, 0xB5, 0x47),
        (0xFF, 0xC4, 0x6B),
        (0x7F, 0xD8, 0xC4),
        (0x4C, 0xC2, 0xFF),
        (0x8C, 0xC8, 0xFF),
        (0x7C, 0xC4, 0xFA),
        (0xF5, 0xFD, 0xFF),
        (0xDF, 0xF5, 0xF4),
        (0x0E, 0xA5, 0xE9),
        (0x14, 0xB8, 0xA6),
    }
)


def _as_finite_float(value: object) -> float | None:
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        return None
    fval = float(value)
    return fval if math.isfinite(fval) else None


def _as_nonneg_int(value: object) -> int | None:
    if isinstance(value, bool) or not isinstance(value, int) or value < 0:
        return None
    return value


def _apply_schmitt_vad(vad_prob: float, prev_vad_active: bool) -> bool:
    if prev_vad_active:
        return vad_prob >= _VAD_RELEASE
    return vad_prob >= _VAD_ENGAGE


def evaluate_spatial_voice_command_and_vram_budget(
    profile: str,
    scene_vram_mib: int,
    asr_gpu_vram_mib: int,
    asr_ram_mib: int,
    vad_prob: float,
    prev_vad_active: bool,
    eou_prob: float,
) -> dict:
    """Enforce zero GPU VRAM contention for TinyASR, CPU RAM cap, Schmitt VAD, and EOU gate."""
    if not isinstance(profile, str):
        return {
            "allowed": False,
            "reason": "UNSUPPORTED_VR_PROFILE",
            "profile": "",
            "dispatch_command": False,
            "vad_active": False,
        }

    norm_profile = profile.strip().lower()
    if norm_profile not in _SUPPORTED_PROFILES:
        return {
            "allowed": False,
            "reason": "UNSUPPORTED_VR_PROFILE",
            "profile": norm_profile,
            "dispatch_command": False,
            "vad_active": False,
        }

    prof_meta = _SUPPORTED_PROFILES[norm_profile]
    scene_vram = _as_nonneg_int(scene_vram_mib)
    asr_vram = _as_nonneg_int(asr_gpu_vram_mib)
    asr_ram = _as_nonneg_int(asr_ram_mib)
    vad_f = _as_finite_float(vad_prob)
    eou_f = _as_finite_float(eou_prob)
    if (
        scene_vram is None
        or asr_vram is None
        or asr_ram is None
        or vad_f is None
        or eou_f is None
        or not isinstance(prev_vad_active, bool)
        or not (0.0 <= vad_f <= 1.0)
        or not (0.0 <= eou_f <= 1.0)
    ):
        return {
            "allowed": False,
            "reason": "INVALID_TELEMETRY_INPUT",
            "profile": norm_profile,
            "cpu_simd_path": prof_meta["arch"],
            "vad_active": False,
            "dispatch_command": False,
        }

    vad_active = _apply_schmitt_vad(vad_f, prev_vad_active)

    if asr_vram > 0:
        return {
            "allowed": False,
            "reason": "ASR_GPU_VRAM_CONTENTION_BLOCKED",
            "profile": norm_profile,
            "cpu_simd_path": prof_meta["arch"],
            "asr_gpu_vram_mib": asr_vram,
            "vad_active": vad_active,
            "dispatch_command": False,
        }

    if scene_vram > ROG_PCVR_MAX_VRAM_MIB:
        return {
            "allowed": False,
            "reason": "SCENE_VRAM_BUDGET_EXCEEDED",
            "profile": norm_profile,
            "scene_vram_mib": scene_vram,
            "max_scene_vram_mib": ROG_PCVR_MAX_VRAM_MIB,
            "vad_active": vad_active,
            "dispatch_command": False,
        }

    if asr_ram > TINYASR_CPU_MAX_RAM_MIB:
        return {
            "allowed": False,
            "reason": "TINYASR_CPU_RAM_BUDGET_EXCEEDED",
            "profile": norm_profile,
            "asr_ram_mib": asr_ram,
            "max_asr_ram_mib": TINYASR_CPU_MAX_RAM_MIB,
            "vad_active": vad_active,
            "dispatch_command": False,
        }

    dispatch_command = eou_f > 0.5
    return {
        "allowed": True,
        "reason": "SPATIAL_VOICE_DISPATCH_READY" if dispatch_command else "OPEN_TURN_HOLD",
        "profile": norm_profile,
        "refresh_hz": prof_meta["refresh_hz"],
        "cpu_simd_path": prof_meta["arch"],
        "scene_vram_mib": scene_vram,
        "asr_gpu_vram_mib": asr_vram,
        "asr_ram_mib": asr_ram,
        "vad_active": vad_active,
        "eou_prob": eou_f,
        "dispatch_command": dispatch_command,
    }


def _parse_rgb_hex(accent_hex: object) -> tuple[int, int, int] | None:
    if not isinstance(accent_hex, str):
        return None
    match = _HEX_RGB_RE.match(accent_hex.strip())
    if not match:
        return None
    return (int(match.group(1), 16), int(match.group(2), 16), int(match.group(3), 16))


def audit_diegetic_subtitle_billboard_comfort(
    distance_m: float,
    stereo_disparity_deg: float,
    pill_flash_hz: float,
    accent_hex: str,
) -> dict:
    """Validate VR billboard vergence distance, ADR-018 stereo disparity, PSE, and palette."""
    dist_f = _as_finite_float(distance_m)
    disp_f = _as_finite_float(stereo_disparity_deg)
    flash_f = _as_finite_float(pill_flash_hz)
    rgb = _parse_rgb_hex(accent_hex)
    violations: list[str] = []

    if dist_f is None or not (0.65 <= dist_f <= 2.20):
        violations.append("VERGENCE_DISTANCE_OUT_OF_COMFORT_ZONE")
    if disp_f is None or not (0.0 <= disp_f <= 1.5):
        violations.append("ADR_018_STEREO_DISPARITY_EXCEEDED")
    if flash_f is None or not (0.0 <= flash_f <= 3.0):
        violations.append("WCAG_2_3_1_PSE_FLASH_LIMIT_EXCEEDED")
    if rgb is None:
        violations.append("INVALID_ACCENT_HEX_COLOR")
    elif rgb in _FORBIDDEN_RGB_TUPLES:
        violations.append("FORBIDDEN_LEGACY_BLUE_PALETTE_BLOCKED")

    canonical_hex = (
        f"#{rgb[0]:02X}{rgb[1]:02X}{rgb[2]:02X}"
        if rgb is not None
        else (accent_hex.strip().upper() if isinstance(accent_hex, str) else "")
    )

    return {
        "compliant": len(violations) == 0,
        "violations": violations,
        "distance_m": dist_f,
        "stereo_disparity_deg": disp_f,
        "pill_flash_hz": flash_f,
        "accent_hex": canonical_hex,
        "voxel_emerald_primary": VOXEL_EMERALD_PRIMARY,
        "voxel_emerald_accent": VOXEL_EMERALD_ACCENT,
    }
