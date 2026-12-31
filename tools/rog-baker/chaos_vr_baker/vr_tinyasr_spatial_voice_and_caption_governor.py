# SPDX-License-Identifier: MIT
"""ChaosVR spatial voice VRAM governor and diegetic subtitle billboard comfort auditor."""

from __future__ import annotations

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
_HEX_RGB_RE = re.compile(r"^#?([0-9A-Fa-f]{2})([0-9A-Fa-f]{2})([0-9A-Fa-f]{2})$")
_FORBIDDEN_RGB_TUPLE = (0x00, 0x55, 0x96)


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
    norm_profile = profile.strip().lower()
    if norm_profile not in _SUPPORTED_PROFILES:
        return {
            "allowed": False,
            "reason": "UNSUPPORTED_VR_PROFILE",
            "profile": profile,
            "dispatch_command": False,
            "vad_active": False,
        }

    prof_meta = _SUPPORTED_PROFILES[norm_profile]
    vad_active = _apply_schmitt_vad(float(vad_prob), bool(prev_vad_active))

    if asr_gpu_vram_mib > 0:
        return {
            "allowed": False,
            "reason": "ASR_GPU_VRAM_CONTENTION_BLOCKED",
            "profile": norm_profile,
            "cpu_simd_path": prof_meta["arch"],
            "asr_gpu_vram_mib": asr_gpu_vram_mib,
            "vad_active": vad_active,
            "dispatch_command": False,
        }

    if scene_vram_mib > ROG_PCVR_MAX_VRAM_MIB:
        return {
            "allowed": False,
            "reason": "SCENE_VRAM_BUDGET_EXCEEDED",
            "profile": norm_profile,
            "scene_vram_mib": scene_vram_mib,
            "max_scene_vram_mib": ROG_PCVR_MAX_VRAM_MIB,
            "vad_active": vad_active,
            "dispatch_command": False,
        }

    if asr_ram_mib > TINYASR_CPU_MAX_RAM_MIB:
        return {
            "allowed": False,
            "reason": "TINYASR_CPU_RAM_BUDGET_EXCEEDED",
            "profile": norm_profile,
            "asr_ram_mib": asr_ram_mib,
            "max_asr_ram_mib": TINYASR_CPU_MAX_RAM_MIB,
            "vad_active": vad_active,
            "dispatch_command": False,
        }

    dispatch_command = float(eou_prob) > 0.5
    return {
        "allowed": True,
        "reason": "SPATIAL_VOICE_DISPATCH_READY" if dispatch_command else "OPEN_TURN_HOLD",
        "profile": norm_profile,
        "refresh_hz": prof_meta["refresh_hz"],
        "cpu_simd_path": prof_meta["arch"],
        "scene_vram_mib": scene_vram_mib,
        "asr_gpu_vram_mib": 0,
        "asr_ram_mib": asr_ram_mib,
        "vad_active": vad_active,
        "eou_prob": float(eou_prob),
        "dispatch_command": dispatch_command,
    }


def _parse_rgb_hex(accent_hex: str) -> tuple[int, int, int] | None:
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
    rgb = _parse_rgb_hex(accent_hex)
    violations: list[str] = []

    if not (0.65 <= float(distance_m) <= 2.20):
        violations.append("VERGENCE_DISTANCE_OUT_OF_COMFORT_ZONE")
    if float(stereo_disparity_deg) > 1.5:
        violations.append("ADR_018_STEREO_DISPARITY_EXCEEDED")
    if float(pill_flash_hz) > 3.0:
        violations.append("WCAG_2_3_1_PSE_FLASH_LIMIT_EXCEEDED")
    if rgb is None:
        violations.append("INVALID_ACCENT_HEX_COLOR")
    elif rgb == _FORBIDDEN_RGB_TUPLE:
        violations.append("FORBIDDEN_LEGACY_BLUE_PALETTE_BLOCKED")

    return {
        "compliant": len(violations) == 0,
        "violations": violations,
        "distance_m": float(distance_m),
        "stereo_disparity_deg": float(stereo_disparity_deg),
        "pill_flash_hz": float(pill_flash_hz),
        "accent_hex": accent_hex.strip().upper(),
        "voxel_emerald_primary": VOXEL_EMERALD_PRIMARY,
        "voxel_emerald_accent": VOXEL_EMERALD_ACCENT,
    }
