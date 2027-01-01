# SPDX-License-Identifier: MIT
"""Clean-room spatial DT01-DT20 typography and morph governor for Quest 3 / ROG (<= 4,740 MiB) (#159 / CDT-CVR-E1).

Enforces:
- DT07: Exact angular x-height legibility (>= 20.0 arcmin) and physical meter solver.
- DT05/DT09: Arabic cursive 0.0em tracking lock with >= 1.50 leading headroom.
- DT06: Optimistic-mutation lease firewall (fail-closed on leased approval gates).
- DT13: Stereo comfort frustum safe-area margins (10.0 deg H / 8.0 deg V inside 110x96 deg FoV).
- DT14: Spatial menu stagger cascade cap (<= 180.0 ms, 0.0 ms under prefers-reduced-motion).
- DT18: Unconditionally stable analytical 90 Hz C1 velocity-continuous 3D panel spring retargeting
  (instant snap under prefers-reduced-motion).
- DT20: Shared-element z-depth morph velocity clamp (<= 0.35 m/s) within <= 4,740 MiB ROG VRAM ceiling.
"""

from __future__ import annotations

import math
from types import MappingProxyType
from typing import Any, Mapping

MAX_VRAM_MIB = 4740
MIN_X_HEIGHT_ARCMIN = 20.0
SAFE_HFOV_MARGIN_DEG = 10.0
SAFE_VFOV_MARGIN_DEG = 8.0
MAX_STAGGER_CASCADE_MS = 180.0
MAX_MORPH_DEPTH_SPEED_MPS = 0.35
ARABIC_MIN_LINE_HEIGHT = 1.50

VOXEL_EMERALD_TOKENS: Mapping[str, str] = MappingProxyType(
    {
        "cta_bg": "#3C8527",
        "cta_on_text": "#FFFFFF",
        "beacon": "#4ADE32",
        "dark_canvas": "#0F172A",
    }
)


def _require_finite_float(value: object, name: str) -> float:
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        raise ValueError(f"{name} must be a finite number, got {value!r}")
    fval = float(value)
    if not math.isfinite(fval):
        raise ValueError(f"{name} must be a finite number, got {value!r}")
    return fval


def _require_int(value: object, name: str) -> int:
    if isinstance(value, bool) or not isinstance(value, int):
        raise ValueError(f"{name} must be an integer, got {value!r}")
    return value


def _require_vec3(value: tuple[float, float, float], name: str) -> tuple[float, float, float]:
    if not isinstance(value, (tuple, list)) or len(value) != 3:
        raise ValueError(f"{name} must be a 3-element numeric vector")
    return (
        _require_finite_float(value[0], f"{name}[0]"),
        _require_finite_float(value[1], f"{name}[1]"),
        _require_finite_float(value[2], f"{name}[2]"),
    )


def _raw_angular_x_height_arcmin(x_height_m: float, distance_m: float) -> float:
    xh = _require_finite_float(x_height_m, "x_height_m")
    dist = _require_finite_float(distance_m, "distance_m")
    if xh < 0.0:
        raise ValueError("x_height_m must be >= 0")
    if dist <= 0.0:
        raise ValueError("distance_m must be > 0")
    angle_rad = 2.0 * math.atan((xh * 0.5) / dist)
    return math.degrees(angle_rad) * 60.0


def solve_angular_x_height_arcmin(x_height_m: float, distance_m: float) -> float:
    """Solve exact angular x-height in arc-minutes: 2 * atan((x_height_m / 2) / d_m)."""
    return round(_raw_angular_x_height_arcmin(x_height_m, distance_m), 3)


def check_spatial_legibility(
    x_height_m: float,
    distance_m: float,
    min_arcmin: float = MIN_X_HEIGHT_ARCMIN,
) -> dict[str, Any]:
    """Verify angular x-height >= min_arcmin and return ceil-rounded recommended physical x-height meters (DT07)."""
    xh = _require_finite_float(x_height_m, "x_height_m")
    dist = _require_finite_float(distance_m, "distance_m")
    req_arcmin = _require_finite_float(min_arcmin, "min_arcmin")
    if req_arcmin <= 0.0 or req_arcmin >= 10800.0:
        raise ValueError("min_arcmin must be strictly within (0, 10800)")
    raw_arcmin = _raw_angular_x_height_arcmin(xh, dist)
    min_x_height_m = 2.0 * dist * math.tan(math.radians(req_arcmin / 60.0) * 0.5)
    scaled_m = min_x_height_m * 1e5
    if not math.isfinite(scaled_m):
        raise ValueError("recommended_x_height_m exceeds finite float range")
    recommended_m = math.ceil(scaled_m) / 1e5
    return {
        "angular_x_height_arcmin": round(raw_arcmin, 3),
        "min_required_arcmin": req_arcmin,
        "recommended_x_height_m": recommended_m,
        "legible": raw_arcmin >= req_arcmin,
    }


def solve_arabic_tracking_lock(
    font_size_px: float,
    *,
    is_arabic: bool = False,
    line_height: float = 1.5,
) -> dict[str, Any]:
    """Enforce 0.0em tracking and >= 1.50 leading on Arabic cursive runs; adaptive tracking on Latin (DT05/DT09)."""
    size = _require_finite_float(font_size_px, "font_size_px")
    lh = _require_finite_float(line_height, "line_height")
    if size <= 0.0:
        raise ValueError("font_size_px must be > 0")
    if lh <= 0.0:
        raise ValueError("line_height must be > 0")
    if not isinstance(is_arabic, bool):
        raise ValueError("is_arabic must be a boolean")
    if is_arabic:
        return {
            "letter_spacing_em": 0.0,
            "effective_line_height": round(max(lh, ARABIC_MIN_LINE_HEIGHT), 3),
            "arabic_cursive_locked": True,
        }
    raw_tracking = 0.015 - 0.011 * (math.log(size) - math.log(16.0))
    clamped = max(-0.035, min(0.08, raw_tracking))
    return {
        "letter_spacing_em": round(clamped, 5),
        "effective_line_height": round(max(lh, 1.2), 3),
        "arabic_cursive_locked": False,
    }


def check_optimistic_mutation_lease(
    *,
    is_leased_approval_gate: bool,
    has_idempotency_key: bool,
    has_rollback_snapshot: bool,
) -> dict[str, Any]:
    """Fail closed on optimistic UI projection for leased approval/auth/destructive gates (DT06)."""
    if not isinstance(is_leased_approval_gate, bool):
        raise ValueError("is_leased_approval_gate must be a boolean")
    if not isinstance(has_idempotency_key, bool):
        raise ValueError("has_idempotency_key must be a boolean")
    if not isinstance(has_rollback_snapshot, bool):
        raise ValueError("has_rollback_snapshot must be a boolean")
    if is_leased_approval_gate:
        return {
            "allowed": False,
            "reason": "OPTIMISTIC_MUTATION_FORBIDDEN_ON_LEASED_GATE",
        }
    if not (has_idempotency_key and has_rollback_snapshot):
        return {
            "allowed": False,
            "reason": "IDEMPOTENCY_OR_ROLLBACK_SNAPSHOT_MISSING",
        }
    return {"allowed": True, "reason": "OK"}


def check_stereo_frustum_safe_area(
    panel_az_deg: float,
    panel_el_deg: float,
    hfov_deg: float = 110.0,
    vfov_deg: float = 96.0,
) -> dict[str, Any]:
    """Enforce Quest 3 stereo comfort frustum safe-area margins (10 deg H / 8 deg V, DT13)."""
    az = _require_finite_float(panel_az_deg, "panel_az_deg")
    el = _require_finite_float(panel_el_deg, "panel_el_deg")
    hfov = _require_finite_float(hfov_deg, "hfov_deg")
    vfov = _require_finite_float(vfov_deg, "vfov_deg")
    if hfov <= 0.0 or hfov > 360.0:
        raise ValueError("hfov_deg must be within (0, 360]")
    if vfov <= 0.0 or vfov > 180.0:
        raise ValueError("vfov_deg must be within (0, 180]")
    raw_max_az = hfov * 0.5 - SAFE_HFOV_MARGIN_DEG
    raw_max_el = vfov * 0.5 - SAFE_VFOV_MARGIN_DEG
    in_safe_zone = (
        raw_max_az > 0.0
        and raw_max_el > 0.0
        and abs(az) <= raw_max_az
        and abs(el) <= raw_max_el
    )
    return {
        "in_safe_zone": in_safe_zone,
        "max_safe_az_deg": round(max(0.0, raw_max_az), 2),
        "max_safe_el_deg": round(max(0.0, raw_max_el), 2),
    }


def _analytical_spring_step(
    x0: float,
    v0: float,
    target: float,
    k: float,
    c: float,
    dt: float,
) -> tuple[float, float]:
    """Exact closed-form damped harmonic oscillator step scaled via (omega0, zeta) for numerical stability."""
    u0 = x0 - target
    if not math.isfinite(u0):
        raise ValueError("pos_m and target_m displacement exceeds finite float range")
    omega0 = math.sqrt(k)
    zeta = c / (2.0 * omega0)
    if zeta > 1.0 + 1e-9:
        if zeta < 1e150:
            s = math.sqrt(zeta * zeta - 1.0)
        else:
            s = zeta
        denom = zeta + s
        r2 = -omega0 * denom
        r1 = -omega0 / denom
        if not math.isfinite(r2) or r1 == r2:
            e1 = math.exp(r1 * dt)
            u_next = u0 * e1
            v_next = u0 * r1 * e1
        else:
            e1 = math.exp(r1 * dt)
            e2 = math.exp(r2 * dt)
            if e2 == 0.0:
                a_coef = (v0 / (r1 - r2)) - (r2 / (r1 - r2)) * u0
                u_next = a_coef * e1
                v_next = a_coef * r1 * e1
            else:
                a_coef = (v0 - r2 * u0) / (r1 - r2)
                b_coef = u0 - a_coef
                u_next = a_coef * e1 + b_coef * e2
                v_next = a_coef * r1 * e1 + b_coef * r2 * e2
    elif abs(zeta - 1.0) <= 1e-9:
        r = -omega0
        e = math.exp(r * dt)
        b_coef = v0 - r * u0
        u_next = (u0 + b_coef * dt) * e
        v_next = (v0 + r * b_coef * dt) * e
    else:
        alpha = zeta * omega0
        omega_d = omega0 * math.sqrt(max(0.0, 1.0 - zeta * zeta))
        phase = omega_d * dt
        if not math.isfinite(phase):
            raise ValueError("spring parameters (k, dt) exceed finite phase range")
        decay = math.exp(-alpha * dt)
        cos_w = math.cos(phase)
        sin_w = math.sin(phase)
        c1 = u0
        c2 = (v0 + alpha * u0) / omega_d
        u_next = decay * (c1 * cos_w + c2 * sin_w)
        v_next = decay * ((-alpha * c1 + omega_d * c2) * cos_w - (alpha * c2 + omega_d * c1) * sin_w)
    nx = target + u_next
    if not (math.isfinite(nx) and math.isfinite(v_next)):
        raise ValueError("spring step overflowed finite float range")
    return (nx, v_next)


def retarget_spatial_panel_spring_c1(
    pos_m: tuple[float, float, float],
    vel_mps: tuple[float, float, float],
    target_m: tuple[float, float, float],
    k: float = 160.0,
    c: float = 25.0,
    dt: float = 1.0 / 90.0,
    *,
    prefers_reduced_motion: bool = False,
) -> dict[str, Any]:
    """Advance unconditionally stable 90 Hz C1 3D panel spring retargeting, or snap on reduced motion (DT18)."""
    p = _require_vec3(pos_m, "pos_m")
    v = _require_vec3(vel_mps, "vel_mps")
    t = _require_vec3(target_m, "target_m")
    stiffness = _require_finite_float(k, "k")
    damping = _require_finite_float(c, "c")
    step = _require_finite_float(dt, "dt")
    if stiffness <= 0.0:
        raise ValueError("k must be > 0")
    if damping < 0.0:
        raise ValueError("c must be >= 0")
    if step <= 0.0 or step > 0.1:
        raise ValueError("dt must be within (0.0, 0.1]")
    if not isinstance(prefers_reduced_motion, bool):
        raise ValueError("prefers_reduced_motion must be a boolean")

    if prefers_reduced_motion:
        return {
            "c1_continuous": False,
            "reduced_motion_snapped": True,
            "preserved_t0_vel_mps": (0.0, 0.0, 0.0),
            "next_pos_m": tuple(round(coord, 6) for coord in t),
            "next_vel_mps": (0.0, 0.0, 0.0),
        }

    next_pos = []
    next_vel = []
    for x, vx, tx in zip(p, v, t):
        nx, nv = _analytical_spring_step(x, vx, tx, stiffness, damping, step)
        next_pos.append(round(nx, 6))
        next_vel.append(round(nv, 6))
    return {
        "c1_continuous": True,
        "reduced_motion_snapped": False,
        "preserved_t0_vel_mps": tuple(round(vx, 6) for vx in v),
        "next_pos_m": tuple(next_pos),
        "next_vel_mps": tuple(next_vel),
    }


def compute_spatial_menu_stagger_ms(
    item_count: int,
    step_ms: float = 30.0,
    *,
    prefers_reduced_motion: bool = False,
) -> float:
    """Solve per-item spatial menu stagger strictly capped so per_item * (count - 1) <= 180.0 ms (DT14)."""
    count = _require_int(item_count, "item_count")
    step = _require_finite_float(step_ms, "step_ms")
    if count < 0:
        raise ValueError("item_count must be >= 0")
    if step < 0.0:
        raise ValueError("step_ms must be >= 0")
    if not isinstance(prefers_reduced_motion, bool):
        raise ValueError("prefers_reduced_motion must be a boolean")
    if prefers_reduced_motion or count <= 1:
        return 0.0
    if (count - 1) > int(MAX_STAGGER_CASCADE_MS * 1000):
        return 0.0
    raw = min(step, MAX_STAGGER_CASCADE_MS / (count - 1))
    return math.floor(raw * 1000.0) / 1000.0


def clamp_shared_element_depth_morph(
    start_z_m: float,
    end_z_m: float,
    duration_sec: float,
    vram_budget_mib: int = MAX_VRAM_MIB,
    *,
    prefers_reduced_motion: bool = False,
) -> dict[str, Any]:
    """Clamp 3D shared-element z-depth morph velocity to <= 0.35 m/s within <= 4,740 MiB ROG VRAM ceiling (DT20)."""
    sz = _require_finite_float(start_z_m, "start_z_m")
    ez = _require_finite_float(end_z_m, "end_z_m")
    dur = _require_finite_float(duration_sec, "duration_sec")
    if dur <= 0.0:
        raise ValueError("duration_sec must be > 0")
    vram = _require_int(vram_budget_mib, "vram_budget_mib")
    if not isinstance(prefers_reduced_motion, bool):
        raise ValueError("prefers_reduced_motion must be a boolean")

    delta_z = abs(ez - sz)
    raw_speed = delta_z / dur
    if not (math.isfinite(delta_z) and math.isfinite(raw_speed)):
        raise ValueError("morph depth displacement or speed exceeds finite float range")
    vram_ok = 0 <= vram <= MAX_VRAM_MIB

    if prefers_reduced_motion:
        return {
            "vram_within_budget": vram_ok,
            "vram_budget_mib": vram,
            "raw_speed_mps": round(raw_speed, 4),
            "clamped_speed_mps": 0.0,
            "was_clamped": abs(ez - sz) > 0.0,
            "effective_end_z_m": round(sz, 4),
            "reduced_motion_crossfade": True,
            "voxel_emerald_tokens": dict(VOXEL_EMERALD_TOKENS),
        }

    clamped_speed = min(raw_speed, MAX_MORPH_DEPTH_SPEED_MPS)
    direction = 1.0 if ez >= sz else -1.0
    effective_end_z = sz + direction * clamped_speed * dur
    return {
        "vram_within_budget": vram_ok,
        "vram_budget_mib": vram,
        "raw_speed_mps": round(raw_speed, 4),
        "clamped_speed_mps": round(clamped_speed, 4),
        "was_clamped": raw_speed > MAX_MORPH_DEPTH_SPEED_MPS,
        "effective_end_z_m": round(effective_end_z, 4),
        "reduced_motion_crossfade": False,
        "voxel_emerald_tokens": dict(VOXEL_EMERALD_TOKENS),
    }
