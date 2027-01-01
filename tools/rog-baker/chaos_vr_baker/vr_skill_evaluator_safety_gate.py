# SPDX-License-Identifier: MIT
"""ChaosVR 4-layer ISO 29119 safety gate for SkillEvaluator (#146 / SKE-CVR-E1).

Validates the 4-layer ISO 29119 VR test pyramid, Quest 3 72/90/120 Hz ATW frame
budgets, [0.45 m, 2.50 m] vergence comfort bounds, <= 3.0 Hz WCAG 2.3.1 flash and
prefers-reduced-motion locks, COPPA zero-egress/zero-PII/zero-hw-permission rules,
ROG <= 4,740 MiB VRAM ceiling, skill floor >= 85.0, and Voxel Emerald palette
(#3C8527 CTA / #FFFFFF on-text + #4ADE32 beacon on #0F172A, 0% legacy hexes).
"""

from __future__ import annotations

from dataclasses import dataclass
import math
import re
from types import MappingProxyType
from typing import Any, Mapping

try:
    from .vr_spatial_design_md_compiler import _FORBIDDEN_RGB_TUPLES
except ImportError:
    from vr_spatial_design_md_compiler import _FORBIDDEN_RGB_TUPLES  # type: ignore[no-redef]

LAYERS: tuple[str, ...] = ("L1_MATH", "L2_HEADLESS", "L3_ENGINE", "L4_DEVICE_ATW")
ISO29119_PYRAMID_LAYERS: tuple[str, ...] = (
    "L1_MATH",
    "L2_SHADER",
    "L3_SCENE_90HZ",
    "L4_DEVICE_ATW",
)
_VALID_LAYER_SEQUENCES: frozenset[tuple[str, ...]] = frozenset({LAYERS, ISO29119_PYRAMID_LAYERS})

# Safe floor-truncated 2-decimal display budgets (never round UP past physical VSync 1000/hz).
FRAME_BUDGET_MS: Mapping[int, float] = MappingProxyType(
    {
        72: math.floor((1000.0 / 72) * 100.0) / 100.0,
        90: math.floor((1000.0 / 90) * 100.0) / 100.0,
        120: math.floor((1000.0 / 120) * 100.0) / 100.0,
    }
)
VERGENCE_MIN_M = 0.45
VERGENCE_MAX_M = 2.50
MAX_DISPARITY_DEG = 1.50
MAX_FLASH_HZ = 3.0
ROG_VRAM_CEILING_MIB = 4740
SKILL_QUALITY_FLOOR = 85.0

VOXEL_EMERALD_CTA_BG = "#3C8527"
VOXEL_EMERALD_CTA_TEXT = "#FFFFFF"
VOXEL_EMERALD_BEACON = "#4ADE32"
VOXEL_EMERALD_DARK_CANVAS = "#0F172A"
VOXEL_EMERALD = frozenset({VOXEL_EMERALD_CTA_BG, VOXEL_EMERALD_BEACON})
_DEFAULT_PALETTE_TOKENS: Mapping[str, str] = MappingProxyType(
    {
        "cta_bg": VOXEL_EMERALD_CTA_BG,
        "cta_on_text": VOXEL_EMERALD_CTA_TEXT,
        "beacon": VOXEL_EMERALD_BEACON,
        "dark_canvas": VOXEL_EMERALD_DARK_CANVAS,
    }
)

_HEX_6_RE = re.compile(r"\A#([0-9A-Fa-f]{6})\Z")
_LEGACY_BLUE_RGB = (0x00, 0x55, 0x96)


def _as_finite_float(value: object) -> float | None:
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        return None
    fval = float(value)
    return fval if math.isfinite(fval) else None


def _as_strict_int(value: object) -> int | None:
    if isinstance(value, bool) or not isinstance(value, int):
        return None
    return value


def _hex_to_rgb(value: object) -> tuple[int, int, int] | None:
    if not isinstance(value, str):
        return None
    if any(ord(ch) < 32 or ord(ch) == 127 for ch in value):
        return None
    match = _HEX_6_RE.fullmatch(value.strip(" "))
    if not match:
        return None
    raw = match.group(1)
    return (int(raw[0:2], 16), int(raw[2:4], 16), int(raw[4:6], 16))


def _format_rgb_hex(rgb: tuple[int, int, int]) -> str:
    return f"#{rgb[0]:02X}{rgb[1]:02X}{rgb[2]:02X}"


def _is_strict_false_bool(cfg: Mapping[str, Any], key: str, *, required: bool) -> bool:
    if key not in cfg:
        return not required
    val = cfg[key]
    return isinstance(val, bool) and val is False


@dataclass(frozen=True)
class VrSkillSafetyVerdict:
    """Immutable 4-layer ISO 29119 VR skill safety verdict."""

    passed: bool
    issues: tuple[str, ...]
    refresh_hz: int | None
    frame_budget_ms: float | None
    vram_mib: int | None
    prefers_reduced_motion: bool
    palette_tokens: Mapping[str, str]

    def __post_init__(self) -> None:
        if not isinstance(self.palette_tokens, MappingProxyType):
            object.__setattr__(self, "palette_tokens", MappingProxyType(dict(self.palette_tokens)))

    def to_dict(self) -> dict[str, Any]:
        return {
            "passed": self.passed,
            "issues": list(self.issues),
            "refresh_hz": self.refresh_hz,
            "frame_budget_ms": self.frame_budget_ms,
            "vram_mib": self.vram_mib,
            "prefers_reduced_motion": self.prefers_reduced_motion,
            "palette_tokens": dict(self.palette_tokens),
        }


def evaluate_vr_skill_safety(cfg: Mapping[str, Any]) -> list[str]:
    """Validate 4-layer VR pyramid, Quest 3 frame budget, vergence, COPPA, VRAM, skill ratchet, and palette."""
    if not isinstance(cfg, Mapping):
        raise ValueError("cfg must be a mapping")
    issues: list[str] = []

    raw_layers = cfg.get("layers", ())
    if (
        isinstance(raw_layers, (str, bytes))
        or not isinstance(raw_layers, (list, tuple))
        or not all(isinstance(item, str) for item in raw_layers)
    ):
        issues.append("INVALID_VR_LAYERS")
    else:
        layer_tuple = tuple(raw_layers)
        if layer_tuple not in _VALID_LAYER_SEQUENCES:
            issues.append("INVALID_VR_LAYERS")

    hz = _as_strict_int(cfg.get("refresh_hz"))
    frame_ms = _as_finite_float(cfg.get("frame_ms"))
    if hz is None or frame_ms is None or hz not in FRAME_BUDGET_MS:
        issues.append("FRAME_BUDGET_EXCEEDED:INVALID")
    elif frame_ms < 0.0 or frame_ms > FRAME_BUDGET_MS[hz]:
        issues.append(f"FRAME_BUDGET_EXCEEDED:{hz}Hz:{frame_ms:.3f}ms")

    vergence = _as_finite_float(cfg.get("vergence_m"))
    if vergence is None:
        issues.append("VERGENCE_OUT_OF_COMFORT:INVALID")
    elif not (VERGENCE_MIN_M <= vergence <= VERGENCE_MAX_M):
        issues.append(f"VERGENCE_OUT_OF_COMFORT:{vergence:.3f}m")

    if "disparity_deg" in cfg:
        disparity = _as_finite_float(cfg["disparity_deg"])
        if disparity is None or disparity < 0.0 or disparity > MAX_DISPARITY_DEG:
            issues.append("STEREO_DISPARITY_EXCEEDED")

    if "prefers_reduced_motion" in cfg:
        raw_rm = cfg["prefers_reduced_motion"]
        if isinstance(raw_rm, bool):
            prefers_reduced_motion = raw_rm
        else:
            issues.append("INVALID_REDUCED_MOTION_FLAG")
            prefers_reduced_motion = True
    else:
        prefers_reduced_motion = False

    if "flash_hz" in cfg:
        flash_hz = _as_finite_float(cfg["flash_hz"])
        if flash_hz is None or flash_hz < 0.0 or flash_hz > MAX_FLASH_HZ:
            issues.append("WCAG_231_FLASH_VIOLATION")
        if flash_hz is not None and prefers_reduced_motion and flash_hz > 0.0:
            issues.append("REDUCED_MOTION_FLASH_VIOLATION")

    # Strict COPPA checks: cloud_egress & pii_collected must be explicit bool False (fail closed on None/str).
    if not (
        _is_strict_false_bool(cfg, "cloud_egress", required=True)
        and _is_strict_false_bool(cfg, "pii_collected", required=True)
        and _is_strict_false_bool(cfg, "camera_permission", required=False)
        and _is_strict_false_bool(cfg, "mic_permission", required=False)
    ):
        issues.append("COPPA_ZERO_EGRESS_VIOLATION")

    vram_mib = _as_strict_int(cfg.get("vram_mib"))
    if vram_mib is None or vram_mib < 0 or vram_mib > ROG_VRAM_CEILING_MIB:
        issues.append("VRAM_CEILING_EXCEEDED")

    if "skill_score" in cfg:
        score = _as_finite_float(cfg["skill_score"])
        if score is None or score < SKILL_QUALITY_FLOOR:
            issues.append("SKILL_SCORE_BELOW_FLOOR")

    if "duplicate_yaml_keys" in cfg:
        dup_keys = _as_strict_int(cfg["duplicate_yaml_keys"])
        if dup_keys is None or dup_keys != 0:
            issues.append("DUPLICATE_YAML_KEYS_DETECTED")

    if "host_load_count" in cfg or "host_load_total" in cfg:
        loaded = _as_strict_int(cfg.get("host_load_count"))
        total = _as_strict_int(cfg.get("host_load_total", 15))
        if loaded is None or total is None or total <= 0 or loaded != total:
            issues.append("HOST_LOAD_INCOMPLETE")

    raw_palette = cfg.get("palette_hex", ())
    saw_legacy_blue = False
    saw_other_legacy = False
    if isinstance(raw_palette, (str, bytes)) or not isinstance(raw_palette, (list, tuple, set, frozenset)):
        issues.append("VOXEL_EMERALD_REQUIRED")
    else:
        normalized_palette: set[str] = set()
        saw_malformed_hex = False
        for item in raw_palette:
            rgb = _hex_to_rgb(item)
            if rgb is None:
                saw_malformed_hex = True
                continue
            normalized_palette.add(_format_rgb_hex(rgb))
            if rgb == _LEGACY_BLUE_RGB:
                saw_legacy_blue = True
            elif rgb in _FORBIDDEN_RGB_TUPLES:
                saw_other_legacy = True
        if not VOXEL_EMERALD.issubset(normalized_palette):
            issues.append("VOXEL_EMERALD_REQUIRED")
        if saw_malformed_hex:
            issues.append("MALFORMED_PALETTE_HEX")

    if "cta_fg_hex" in cfg or "cta_bg_hex" in cfg:
        fg_rgb = _hex_to_rgb(cfg.get("cta_fg_hex"))
        bg_rgb = _hex_to_rgb(cfg.get("cta_bg_hex"))
        for rgb in (fg_rgb, bg_rgb):
            if rgb is None:
                continue
            if rgb == _LEGACY_BLUE_RGB:
                saw_legacy_blue = True
            elif rgb in _FORBIDDEN_RGB_TUPLES:
                saw_other_legacy = True
        if fg_rgb is None or bg_rgb is None:
            issues.append("INVALID_CTA_PAIR_HEX")
        else:
            fg_hex = _format_rgb_hex(fg_rgb)
            bg_hex = _format_rgb_hex(bg_rgb)
            if fg_hex == VOXEL_EMERALD_BEACON and bg_hex == VOXEL_EMERALD_CTA_BG:
                issues.append("FORBIDDEN_LIME_ON_EMERALD_TEXT")
            elif (fg_hex, bg_hex) != (VOXEL_EMERALD_CTA_TEXT, VOXEL_EMERALD_CTA_BG):
                issues.append("VOXEL_EMERALD_CTA_MISMATCH")

    if saw_legacy_blue:
        issues.append("LEGACY_BLUE_FORBIDDEN")
    if saw_other_legacy:
        issues.append("LEGACY_PALETTE_FORBIDDEN")

    return issues


def validate_quest3_comfort_and_coppa(cfg: Mapping[str, Any]) -> VrSkillSafetyVerdict:
    """Evaluate cfg and return an immutable VrSkillSafetyVerdict with Voxel Emerald metadata."""
    issues = tuple(evaluate_vr_skill_safety(cfg))
    hz = _as_strict_int(cfg.get("refresh_hz"))
    vram = _as_strict_int(cfg.get("vram_mib"))
    raw_rm = cfg.get("prefers_reduced_motion", False)
    prefers_reduced_motion = raw_rm if isinstance(raw_rm, bool) else True
    return VrSkillSafetyVerdict(
        passed=len(issues) == 0,
        issues=issues,
        refresh_hz=hz,
        frame_budget_ms=FRAME_BUDGET_MS.get(hz) if hz is not None else None,
        vram_mib=vram,
        prefers_reduced_motion=prefers_reduced_motion,
        palette_tokens=_DEFAULT_PALETTE_TOKENS,
    )
