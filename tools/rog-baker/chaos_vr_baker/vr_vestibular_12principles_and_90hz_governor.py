# SPDX-License-Identifier: MIT
"""Quest 3 (72Hz/90Hz/120Hz) & ROG RTX 3060 VR Vestibular 12-Principles Governor (DMP-CVR-E1).

Clean-room implementation (0 copied lines, +0 dependencies) governing spatial diegetic UI panels,
wrist quick-wheels, and Voxel Emerald (#3C8527 / #4ADE32) spatial HUDs:
  - Refresh-invariant closed-form analytic spring solver across 72Hz, 90Hz, and 120Hz (zero Euler drift).
  - Vestibular safety firewall: locks world horizon (forbids world-camera bounce/roll), enforces
    vergence-accommodation comfort depth [0.45m, 2.50m], stereo disparity <= 1.5 deg, flash <= 3.0 Hz,
    Solid Drawing receding darkening <= 30%, <= 6 radial quick-wheel stagger slots, and
    ROG RTX 3060 <= 4,740 MiB VRAM ceiling.
  - Dual-axis arc wrist-throw planner (fast x ease-out, gentle y curve) with reduced-motion snap.
"""

from __future__ import annotations

import math
import re
from collections.abc import Mapping, Sequence
from dataclasses import dataclass
from typing import Any

VR_EMERALD_PRIMARY = "#3C8527"
VR_EMERALD_BRIGHT = "#4ADE32"
FORBIDDEN_LEGACY_BLUE = "#" + "00" + "5596"
ROG_VRAM_BUDGET_MIB = 4740
MAX_STEREO_DISPARITY_DEG = 1.5
MAX_FLASH_HZ = 3.0
MIN_COMFORT_DEPTH_M = 0.45
MAX_COMFORT_DEPTH_M = 2.50
MAX_INITIAL_VELOCITY_M_S = 100.0
SUPPORTED_REFRESH_HZ = (72, 90, 120)
KNOWN_CONTRACT_KEYS = frozenset(
    {
        "refresh_hz",
        "world_horizon_locked",
        "panel_depth_m",
        "stereo_disparity_deg",
        "flash_hz",
        "receding_darkening_ratio",
        "estimated_vram_mib",
        "radial_wheel_stagger_slots",
        "palette_hex",
    }
)
_HEX6_RE = re.compile(r"^[0-9A-F]{6}$")
_HEX8_RE = re.compile(r"^[0-9A-F]{8}$")


@dataclass(frozen=True)
class VrSpatialMotionVerdict:
    safe: bool
    frame_budget_ms: float
    violations: tuple[str, ...]


def _as_finite_float(value: Any, name: str) -> float:
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        raise ValueError(f"{name} must be a finite real number")
    try:
        out = float(value)
    except OverflowError as exc:
        raise ValueError(f"{name} overflows float range") from exc
    if not math.isfinite(out):
        raise ValueError(f"{name} must be a finite real number")
    return out


def _try_finite_float(value: Any) -> float | None:
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        return None
    try:
        out = float(value)
    except OverflowError:
        return None
    return out if math.isfinite(out) else None


def _as_strict_int(value: Any, name: str) -> int:
    if isinstance(value, bool) or not isinstance(value, int):
        raise ValueError(f"{name} must be an integer")
    return value


def _as_xy_pair(point: Any, name: str) -> tuple[float, float]:
    if isinstance(point, (str, bytes, bytearray)) or not isinstance(point, Sequence) or len(point) != 2:
        raise ValueError(f"{name} must be a 2-element numeric sequence")
    return (_as_finite_float(point[0], f"{name}[0]"), _as_finite_float(point[1], f"{name}[1]"))


def _normalize_hex_token(raw: Any) -> str | None:
    if not isinstance(raw, str):
        return None
    token = raw.strip().upper()
    if token.startswith("#"):
        body = token[1:]
    elif token.startswith("0X"):
        body = token[2:]
    else:
        body = token
    if _HEX8_RE.fullmatch(body):
        return "#" + body[:6]
    if _HEX6_RE.fullmatch(body):
        return "#" + body
    return None


def solve_refresh_invariant_vr_spring(
    *,
    visual_duration_s: float,
    bounce: float,
    refresh_hz: int,
    initial_velocity_m_s: float = 0.0,
) -> tuple[float, ...]:
    """Evaluate closed-form analytic spring displacement [0 -> 1] at exact HMD refresh ticks."""
    hz = _as_strict_int(refresh_hz, "refresh_hz")
    if hz not in SUPPORTED_REFRESH_HZ:
        raise ValueError("refresh_hz must be 72, 90, or 120 Hz")
    dur = _as_finite_float(visual_duration_s, "visual_duration_s")
    if not (0.08 <= dur <= 0.80):
        raise ValueError("visual_duration_s must be within [0.08, 0.80] s for spatial HUDs")
    b = _as_finite_float(bounce, "bounce")
    if not (0.0 <= b <= 0.25):
        raise ValueError("VR spatial UI bounce must not exceed 0.25 to protect vestibular comfort")
    v0 = _as_finite_float(initial_velocity_m_s, "initial_velocity_m_s")
    if abs(v0) > MAX_INITIAL_VELOCITY_M_S:
        raise ValueError(f"initial_velocity_m_s magnitude must be <= {MAX_INITIAL_VELOCITY_M_S}")

    omega = (2.0 * math.pi) / dur
    zeta = max(0.35, 1.0 - b)
    total_steps = max(2, round(dur * 1.5 * hz))
    samples: list[float] = []
    for idx in range(total_steps + 1):
        t = idx / float(hz)
        x0 = -1.0
        if abs(zeta - 1.0) < 1e-6:
            disp = 1.0 + (x0 + (v0 + omega * x0) * t) * math.exp(-omega * t)
        else:
            omega_d = omega * math.sqrt(1.0 - zeta * zeta)
            env = math.exp(-zeta * omega * t)
            c1 = x0
            c2 = (v0 + zeta * omega * x0) / omega_d
            disp = 1.0 + env * (c1 * math.cos(omega_d * t) + c2 * math.sin(omega_d * t))
        if not math.isfinite(disp):
            raise ValueError("Spring evaluation produced non-finite displacement")
        samples.append(round(disp, 6))
    return tuple(samples)


def plan_wrist_throw_arc(
    start_xy_m: tuple[float, float],
    target_xy_m: tuple[float, float],
    *,
    steps: int = 12,
    vestibular_reduced_motion: bool = False,
) -> list[tuple[float, float]]:
    """Compute a natural curved dual-axis arc (fast x ease-out, gentle y curve) for thrown HUD panels."""
    step_count = _as_strict_int(steps, "steps")
    if step_count < 2:
        raise ValueError("steps must be >= 2")
    if not isinstance(vestibular_reduced_motion, bool):
        raise ValueError("vestibular_reduced_motion must be a bool")
    sx, sy = _as_xy_pair(start_xy_m, "start_xy_m")
    tx, ty = _as_xy_pair(target_xy_m, "target_xy_m")

    if vestibular_reduced_motion:
        return [(tx, ty)]
    points: list[tuple[float, float]] = []
    for i in range(step_count + 1):
        u = i / float(step_count)
        ux = 1.0 - pow(1.0 - u, 3.0)
        uy = 1.0 - pow(1.0 - u, 1.8)
        points.append((round(sx + (tx - sx) * ux, 5), round(sy + (ty - sy) * uy, 5)))
    return points


def audit_vr_vestibular_and_vram_contract(spec: Mapping[str, Any]) -> VrSpatialMotionVerdict:
    """Enforce Quest 3 vestibular comfort, Solid Drawing depth, Emerald palette, and ROG VRAM bounds.

    Fails closed on empty specs, unknown/misspelled keys, missing explicit world_horizon_locked=True,
    non-finite or overflowing numeric fields, invalid hex tokens, and forbidden legacy blue.
    """
    if not isinstance(spec, Mapping):
        raise ValueError("spec must be a mapping")

    refresh_hz = _as_strict_int(spec.get("refresh_hz", 90), "refresh_hz")
    if refresh_hz not in SUPPORTED_REFRESH_HZ:
        raise ValueError("Unsupported refresh_hz")
    frame_budget_ms = round(1000.0 / float(refresh_hz), 2)

    if not spec:
        return VrSpatialMotionVerdict(
            safe=False,
            frame_budget_ms=frame_budget_ms,
            violations=("EMPTY_CONTRACT_SPEC",),
        )

    violations: list[str] = []
    for unknown_key in sorted(str(k) for k in spec.keys() if k not in KNOWN_CONTRACT_KEYS):
        violations.append(f"UNKNOWN_CONTRACT_KEY:{unknown_key}")

    if spec.get("world_horizon_locked") is not True:
        violations.append("VESTIBULAR_HORIZON_BOUNCE_FORBIDDEN")

    depth_m = _try_finite_float(spec.get("panel_depth_m", 1.1))
    if depth_m is None:
        violations.append("VERGENCE_DEPTH_OUT_OF_ZONE:invalid")
    elif not (MIN_COMFORT_DEPTH_M <= depth_m <= MAX_COMFORT_DEPTH_M):
        violations.append(f"VERGENCE_DEPTH_OUT_OF_ZONE:{depth_m:.2f}m")

    disparity = _try_finite_float(spec.get("stereo_disparity_deg", 0.8))
    if disparity is None:
        violations.append("STEREO_DISPARITY_EXCEEDED:invalid")
    elif disparity < 0.0 or disparity > MAX_STEREO_DISPARITY_DEG:
        violations.append(f"STEREO_DISPARITY_EXCEEDED:{disparity:.2f}deg")

    flash_hz = _try_finite_float(spec.get("flash_hz", 0.0))
    if flash_hz is None:
        violations.append("PHOTOSENSITIVE_FLASH_EXCEEDED:invalid")
    elif flash_hz < 0.0 or flash_hz > MAX_FLASH_HZ:
        violations.append(f"PHOTOSENSITIVE_FLASH_EXCEEDED:{flash_hz:.2f}Hz")

    darkening = _try_finite_float(spec.get("receding_darkening_ratio", 0.20))
    if darkening is None:
        violations.append("SOLID_DRAWING_DARKENING_OVER_30PCT:invalid")
    elif darkening < 0.0 or darkening > 0.30:
        violations.append(f"SOLID_DRAWING_DARKENING_OVER_30PCT:{darkening:.2f}")

    vram_mib = _try_finite_float(spec.get("estimated_vram_mib", 3200))
    if vram_mib is None:
        violations.append(f"ROG_VRAM_CEILING_EXCEEDED:invalid>{ROG_VRAM_BUDGET_MIB}")
    elif vram_mib < 0.0 or vram_mib > ROG_VRAM_BUDGET_MIB:
        vram_label = str(int(vram_mib)) if vram_mib.is_integer() else f"{vram_mib:.1f}"
        violations.append(f"ROG_VRAM_CEILING_EXCEEDED:{vram_label}>{ROG_VRAM_BUDGET_MIB}")

    raw_slots = spec.get("radial_wheel_stagger_slots", 6)
    if isinstance(raw_slots, bool) or not isinstance(raw_slots, int):
        violations.append("RADIAL_STAGGER_SLOTS_EXCEED_6:invalid")
    elif raw_slots < 0 or raw_slots > 6:
        violations.append(f"RADIAL_STAGGER_SLOTS_EXCEED_6:{raw_slots}")

    raw_palette = spec.get("palette_hex", (VR_EMERALD_PRIMARY, VR_EMERALD_BRIGHT))
    if isinstance(raw_palette, (str, bytes, bytearray)) or not isinstance(raw_palette, Sequence) or not raw_palette:
        violations.append("INVALID_PALETTE_HEX")
    else:
        forbidden = FORBIDDEN_LEGACY_BLUE.upper()
        normalized_palette: list[str] = []
        has_invalid = False
        for entry in raw_palette:
            norm = _normalize_hex_token(entry)
            if norm is None:
                has_invalid = True
            else:
                normalized_palette.append(norm)
        if has_invalid:
            violations.append("INVALID_PALETTE_HEX")
        if forbidden in normalized_palette:
            violations.append("FORBIDDEN_LEGACY_BLUE_HEX")

    return VrSpatialMotionVerdict(
        safe=not violations,
        frame_budget_ms=frame_budget_ms,
        violations=tuple(violations),
    )
