# SPDX-License-Identifier: MIT
"""Meta Quest 3 spatial spring-panel and 3D chart comfort governor (Wave FBM-CVR-E1)."""

from __future__ import annotations

from dataclasses import dataclass, field
import math
import re

try:
    from .vr_spatial_design_md_compiler import _FORBIDDEN_RGB_TUPLES
except ImportError:
    from vr_spatial_design_md_compiler import _FORBIDDEN_RGB_TUPLES  # type: ignore[no-redef]

LEGACY_BLUE_HEX = "#" + "00" + "5596"
CHAOS_VR_PRIMARY_HEX = "#3C8527"
CHAOS_VR_ACCENT_HEX = "#4ADE32"

SUPPORTED_REFRESH_HZ = frozenset({72, 90, 120})
MIN_DAMPING_RATIO = 0.85
MAX_ANGULAR_SWEEP_DEG_S = 30.0
MIN_TARGET_SUBTENSE_DEG = 2.0
MAX_QUEST3_VRAM_MIB = 4740.0

_HEX_6_STRICT_RE = re.compile(r"\A#[0-9A-Fa-f]{6}\Z")
_LEGACY_BLUE_RGB = (0x00, 0x55, 0x96)


def _is_strict_int(value: object) -> bool:
    return isinstance(value, int) and not isinstance(value, bool)


def _is_finite_real(value: object) -> bool:
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        return False
    try:
        return math.isfinite(float(value))
    except OverflowError:
        return False


def _parse_strict_hex_rgb(hex_val: object) -> tuple[int, int, int] | None:
    if not isinstance(hex_val, str):
        return None
    if not _HEX_6_STRICT_RE.fullmatch(hex_val):
        return None
    return (int(hex_val[1:3], 16), int(hex_val[3:5], 16), int(hex_val[5:7], 16))


@dataclass(frozen=True)
class SpatialPanelConfig:
    refresh_hz: int
    damping_ratio_zeta: float
    world_locked: bool
    angular_sweep_deg_s: float
    comfort_vignette_active: bool
    has_ray_pinch: bool
    has_thumbstick_fallback: bool
    target_subtense_deg: float
    vram_mib: float
    primary_hex: str = CHAOS_VR_PRIMARY_HEX
    accent_hex: str = CHAOS_VR_ACCENT_HEX


@dataclass(frozen=True)
class ComfortDecision:
    ok: bool
    errors: tuple[str, ...] = field(default_factory=tuple)


def evaluate_spatial_comfort(cfg: SpatialPanelConfig) -> ComfortDecision:
    """Validate Quest 3 (72/90/120 Hz) spatial spring-draggable HUD and 3D chart comfort."""
    if not isinstance(cfg, SpatialPanelConfig):
        raise ValueError(f"cfg must be a SpatialPanelConfig instance, got {type(cfg).__name__}")

    errors: list[str] = []

    if not _is_strict_int(cfg.refresh_hz) or cfg.refresh_hz not in SUPPORTED_REFRESH_HZ:
        errors.append(
            f"unsupported refresh_hz {cfg.refresh_hz!r}; expected strict int in 72, 90, 120"
        )

    world_locked_valid = isinstance(cfg.world_locked, bool)
    if not world_locked_valid:
        errors.append(f"world_locked must be a bool, got {cfg.world_locked!r}")

    if not _is_finite_real(cfg.damping_ratio_zeta):
        errors.append(f"damping_ratio_zeta must be a finite number, got {cfg.damping_ratio_zeta!r}")
    else:
        zeta = float(cfg.damping_ratio_zeta)
        if zeta < 0.0:
            errors.append(f"damping_ratio_zeta must be >= 0.0, got {zeta:.2f}")
        elif world_locked_valid and cfg.world_locked and zeta < MIN_DAMPING_RATIO:
            errors.append(
                f"world-locked panel damping ratio {zeta:.2f} < {MIN_DAMPING_RATIO:.2f} (bounce vection risk)"
            )

    vignette_valid = isinstance(cfg.comfort_vignette_active, bool)
    if not vignette_valid:
        errors.append(
            f"comfort_vignette_active must be a bool, got {cfg.comfort_vignette_active!r}"
        )

    if not _is_finite_real(cfg.angular_sweep_deg_s):
        errors.append(f"angular_sweep_deg_s must be a finite number, got {cfg.angular_sweep_deg_s!r}")
    else:
        sweep = float(cfg.angular_sweep_deg_s)
        if sweep < 0.0:
            errors.append(f"angular_sweep_deg_s must be >= 0.0, got {sweep:.1f}")
        elif sweep > MAX_ANGULAR_SWEEP_DEG_S and not (vignette_valid and cfg.comfort_vignette_active):
            errors.append(
                f"angular sweep {sweep:.1f} deg/s > {MAX_ANGULAR_SWEEP_DEG_S:.1f} deg/s without comfort vignette"
            )

    ray_valid = isinstance(cfg.has_ray_pinch, bool)
    stick_valid = isinstance(cfg.has_thumbstick_fallback, bool)
    if not ray_valid:
        errors.append(f"has_ray_pinch must be a bool, got {cfg.has_ray_pinch!r}")
    if not stick_valid:
        errors.append(f"has_thumbstick_fallback must be a bool, got {cfg.has_thumbstick_fallback!r}")
    if ray_valid and stick_valid and not (cfg.has_ray_pinch and cfg.has_thumbstick_fallback):
        errors.append("spatial SC 2.5.7 requires both ray-pinch and thumbstick fallback")

    if not _is_finite_real(cfg.target_subtense_deg):
        errors.append(f"target_subtense_deg must be a finite number, got {cfg.target_subtense_deg!r}")
    else:
        subtense = float(cfg.target_subtense_deg)
        if subtense < 0.0:
            errors.append(f"target_subtense_deg must be >= 0.0, got {subtense:.2f}")
        elif subtense < MIN_TARGET_SUBTENSE_DEG:
            errors.append(
                f"target angular subtense {subtense:.2f} deg < {MIN_TARGET_SUBTENSE_DEG:.2f} deg"
            )

    if not _is_finite_real(cfg.vram_mib):
        errors.append(f"vram_mib must be a finite number, got {cfg.vram_mib!r}")
    else:
        vram = float(cfg.vram_mib)
        if vram < 0.0:
            errors.append(f"vram_mib must be >= 0.0, got {vram:.1f}")
        elif vram > MAX_QUEST3_VRAM_MIB:
            errors.append(
                f"VRAM {vram:.1f} MiB exceeds Quest 3 budget {MAX_QUEST3_VRAM_MIB:.1f} MiB"
            )

    for label, hex_val in (("primary_hex", cfg.primary_hex), ("accent_hex", cfg.accent_hex)):
        rgb = _parse_strict_hex_rgb(hex_val)
        if rgb is None:
            errors.append(f"{label} must be a strict #RRGGBB hex string, got {hex_val!r}")
        elif rgb == _LEGACY_BLUE_RGB:
            errors.append("legacy blue hex is banned in Chaos VR")
        elif rgb in _FORBIDDEN_RGB_TUPLES:
            errors.append(f"{label} uses forbidden legacy palette hex")

    return ComfortDecision(ok=not errors, errors=tuple(errors))


def is_critically_settled(
    damping_ratio_zeta: float,
    angular_freq_rad_s: float,
    elapsed_s: float,
) -> bool:
    """Return True when a damped spring envelope decays below 2% overshoot threshold."""
    if not (
        _is_finite_real(damping_ratio_zeta)
        and _is_finite_real(angular_freq_rad_s)
        and _is_finite_real(elapsed_s)
    ):
        return False
    zeta = float(damping_ratio_zeta)
    omega = float(angular_freq_rad_s)
    elapsed = float(elapsed_s)
    if elapsed < 0.0 or zeta < MIN_DAMPING_RATIO or omega <= 0.0:
        return False
    return math.exp(-zeta * omega * elapsed) <= 0.02
