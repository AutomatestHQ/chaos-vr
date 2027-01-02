# SPDX-License-Identifier: MIT
"""Quest 3 (72/90/120 Hz) spatial globe and glass-stack comfort governor (Issue #188 / UDB-CVR-E1)."""

from __future__ import annotations

from collections.abc import Mapping, Sequence
from dataclasses import dataclass
import math
from typing import Any

try:
    from ._cvr4_hardening import (
        VOXEL_EMERALD_BRIGHT,
        VOXEL_EMERALD_PRIMARY,
        deaccent_lower,
        decode_escapes_fixed_point,
        fold_alnum,
        has_control_chars,
        require_bool,
        require_bounded_int,
        require_finite_real,
        require_real_sequence,
        safe_json_loads,
    )
except ImportError:
    from _cvr4_hardening import (  # type: ignore[no-redef]
        VOXEL_EMERALD_BRIGHT,
        VOXEL_EMERALD_PRIMARY,
        deaccent_lower,
        decode_escapes_fixed_point,
        fold_alnum,
        has_control_chars,
        require_bool,
        require_bounded_int,
        require_finite_real,
        require_real_sequence,
        safe_json_loads,
    )

MIN_COMFORT_DEPTH_M = 1.20
MAX_COMFORT_DEPTH_M = 2.50
NEAR_PLANE_DIPLOPIA_M = 0.85
MAX_STEREO_DISPARITY_DEG = 1.45
MAX_GLASS_OVERDRAW_LAYERS = 3
MAX_YAW_AUTO_ROT_DEG_S = 0.8
MAX_SHARED_ROG_VRAM_MIB = 4_740
SUPPORTED_REFRESH_HZ: dict[int, float] = {72: 13.89, 90: 11.11, 120: 8.33}
VALID_SHADER_MODES = frozenset({"multipass_backdrop_blur", "single_pass_tinted_msaa"})

_FIREWALLED_MARKER = "uberdesigner"
_REQUIRED_PAYLOAD_FIELDS = (
    "bar_apex_depths_m",
    "stereo_disparity_deg",
    "stack_glass_layers",
    "shader_mode",
    "target_refresh_hz",
    "estimated_frame_ms",
    "yaw_auto_rotate_deg_s",
)


@dataclass(frozen=True)
class SpatialGlobeSceneSpec:
    """Validated specification for a VR spatial globe and stacked glass overlay scene."""

    bar_apex_depths_m: Sequence[float]
    stereo_disparity_deg: float
    stack_glass_layers: int
    shader_mode: str
    target_refresh_hz: int
    estimated_frame_ms: float
    yaw_auto_rotate_deg_s: float
    comfort_mode: bool = False
    prefers_reduced_motion: bool = False
    is_mobile_tile_gpu: bool = True
    raster_blue_marble_count: int = 0
    rog_shared_vram_mib: int = 3_200
    webgl_context_restore_hook: bool = True
    per_frame_head_css_restyle: bool = False
    watermark_text: str = ""


def clamp_vergence_depth_m(depth_m: float) -> float:
    """Validate finite real depth and clamp to [MIN_COMFORT_DEPTH_M, MAX_COMFORT_DEPTH_M]."""
    val = require_finite_real(depth_m, "depth_m")
    if val < MIN_COMFORT_DEPTH_M:
        return MIN_COMFORT_DEPTH_M
    if val > MAX_COMFORT_DEPTH_M:
        return MAX_COMFORT_DEPTH_M
    return val


def _has_watermark_or_firewalled_source(watermark_text: str) -> bool:
    if has_control_chars(watermark_text):
        return True
    try:
        decoded_raw = decode_escapes_fixed_point(watermark_text, strip_cf=False)
    except ValueError:
        return True
    if has_control_chars(decoded_raw):
        return True
    if _FIREWALLED_MARKER in deaccent_lower(decoded_raw):
        return True
    return _FIREWALLED_MARKER in fold_alnum(decoded_raw)


def govern_spatial_globe_and_glass_stack(spec: SpatialGlobeSceneSpec) -> dict[str, Any]:
    """Evaluate a SpatialGlobeSceneSpec fail-closed for Quest 3 comfort, shaders, and VRAM."""
    if not isinstance(spec, SpatialGlobeSceneSpec):
        raise ValueError(
            f"spec must be a SpatialGlobeSceneSpec instance, got {type(spec).__name__}"
        )

    depths = require_real_sequence(spec.bar_apex_depths_m, "bar_apex_depths_m")
    disparity = require_finite_real(spec.stereo_disparity_deg, "stereo_disparity_deg", lo=0.0)
    frame_ms = require_finite_real(spec.estimated_frame_ms, "estimated_frame_ms", lo=0.0)
    yaw = require_finite_real(spec.yaw_auto_rotate_deg_s, "yaw_auto_rotate_deg_s")
    refresh_hz = require_bounded_int(spec.target_refresh_hz, "target_refresh_hz", lo=1)
    glass_layers = require_bounded_int(spec.stack_glass_layers, "stack_glass_layers", lo=0)
    blue_marble_count = require_bounded_int(
        spec.raster_blue_marble_count, "raster_blue_marble_count", lo=0
    )
    vram_mib = require_bounded_int(spec.rog_shared_vram_mib, "rog_shared_vram_mib", lo=0)
    comfort_mode = require_bool(spec.comfort_mode, "comfort_mode")
    prefers_reduced_motion = require_bool(
        spec.prefers_reduced_motion, "prefers_reduced_motion"
    )
    is_mobile_tile_gpu = require_bool(spec.is_mobile_tile_gpu, "is_mobile_tile_gpu")
    webgl_restore = require_bool(
        spec.webgl_context_restore_hook, "webgl_context_restore_hook"
    )
    head_restyle = require_bool(
        spec.per_frame_head_css_restyle, "per_frame_head_css_restyle"
    )
    if not isinstance(spec.shader_mode, str):
        raise ValueError("shader_mode must be a str")
    if not isinstance(spec.watermark_text, str):
        raise ValueError("watermark_text must be a str")

    reasons: list[str] = []
    actions: list[str] = []
    clamped_depths = [round(clamp_vergence_depth_m(d), 3) for d in depths]

    for idx, d in enumerate(depths):
        if d < NEAR_PLANE_DIPLOPIA_M:
            actions.append(f"clamped_diplopia_bar[{idx}]:{d:.2f}m->{MIN_COMFORT_DEPTH_M:.2f}m")
        elif d < MIN_COMFORT_DEPTH_M or d > MAX_COMFORT_DEPTH_M:
            actions.append(f"clamped_vergence_bar[{idx}]:{d:.2f}m->{clamped_depths[idx]:.2f}m")

    if any(d < NEAR_PLANE_DIPLOPIA_M for d in depths):
        reasons.append("near_plane_diplopia_poke_detected")

    if disparity > MAX_STEREO_DISPARITY_DEG:
        reasons.append(f"stereo_disparity_exceeds_{MAX_STEREO_DISPARITY_DEG:.2f}:{disparity:.2f}")

    effective_glass_layers = min(MAX_GLASS_OVERDRAW_LAYERS, glass_layers)
    if glass_layers > MAX_GLASS_OVERDRAW_LAYERS:
        reasons.append(f"stack_glass_overdraw_exceeds_3:{glass_layers}")
        actions.append(f"capped_glass_overdraw:{glass_layers}->{MAX_GLASS_OVERDRAW_LAYERS}")

    shader_downgraded = False
    if spec.shader_mode not in VALID_SHADER_MODES:
        reasons.append(f"unsupported_shader_mode:{spec.shader_mode}")
        effective_shader_mode = "single_pass_tinted_msaa"
    elif is_mobile_tile_gpu and spec.shader_mode == "multipass_backdrop_blur":
        effective_shader_mode = "single_pass_tinted_msaa"
        shader_downgraded = True
        actions.append("downgraded_shader:multipass_backdrop_blur->single_pass_tinted_msaa")
    else:
        effective_shader_mode = spec.shader_mode

    budget_ms: float | None = SUPPORTED_REFRESH_HZ.get(refresh_hz)
    if budget_ms is None:
        reasons.append(f"unsupported_refresh_hz:{refresh_hz}")
    elif frame_ms > budget_ms:
        reasons.append(f"frame_time_exceeds_budget:{frame_ms:.2f}>{budget_ms:.2f}")

    if comfort_mode or prefers_reduced_motion:
        effective_yaw = 0.0
        if yaw != 0.0:
            actions.append("instant_freeze_yaw_rotation:0.0deg_s")
    elif abs(yaw) > MAX_YAW_AUTO_ROT_DEG_S:
        reasons.append(f"yaw_auto_rotate_exceeds_{MAX_YAW_AUTO_ROT_DEG_S:.1f}:{yaw:.2f}")
        effective_yaw = math.copysign(MAX_YAW_AUTO_ROT_DEG_S, yaw)
        actions.append(f"clamped_yaw_deg_s:{yaw:.2f}->{effective_yaw:.2f}")
    else:
        effective_yaw = yaw

    if blue_marble_count > 0:
        reasons.append(f"unlicensed_blue_marble_raster_three_globe_125:{blue_marble_count}")

    if vram_mib > MAX_SHARED_ROG_VRAM_MIB:
        reasons.append(f"rog_vram_exceeds_4740_mib:{vram_mib}")

    if not webgl_restore:
        reasons.append("missing_webgl_context_restore_hook")

    if head_restyle:
        reasons.append("forbidden_per_frame_head_css_restyle")

    if _has_watermark_or_firewalled_source(spec.watermark_text):
        reasons.append("prompt_watermark_or_firewalled_source_detected")

    passed = len(reasons) == 0
    return {
        "schema": "chaos-vr-spatial-globe-gov/v1",
        "ok": passed,
        "passed": passed,
        "reasons": reasons,
        "actions": actions,
        "target_refresh_hz": refresh_hz,
        "frame_budget_ms": budget_ms,
        "estimated_frame_ms": frame_ms,
        "clamped_bar_apex_depths_m": clamped_depths,
        "stereo_disparity_deg": disparity,
        "effective_stack_glass_layers": effective_glass_layers,
        "effective_shader_mode": effective_shader_mode,
        "shader_downgraded": shader_downgraded,
        "effective_yaw_auto_rotate_deg_s": effective_yaw,
        "texture_policy": "procedural_vector_land_dots_only",
        "stack_glass_layers": glass_layers,
        "rog_shared_vram_mib": vram_mib,
        "palette": {
            "primary": VOXEL_EMERALD_PRIMARY,
            "bright": VOXEL_EMERALD_BRIGHT,
        },
    }


def evaluate_spatial_globe_payload(payload: Mapping[str, Any]) -> dict[str, Any]:
    """Strictly parse and govern an untrusted Mapping payload without permissive coercions."""
    if not isinstance(payload, Mapping):
        raise ValueError("payload must be a Mapping")

    for key in _REQUIRED_PAYLOAD_FIELDS:
        if key not in payload:
            raise ValueError(f"missing required field: {key}")

    shader_mode = payload["shader_mode"]
    if not isinstance(shader_mode, str):
        raise ValueError("shader_mode must be a str")

    watermark_raw = payload.get("watermark_text", "")
    if not isinstance(watermark_raw, str):
        raise ValueError("watermark_text must be a str")

    spec = SpatialGlobeSceneSpec(
        bar_apex_depths_m=require_real_sequence(
            payload["bar_apex_depths_m"], "bar_apex_depths_m"
        ),
        stereo_disparity_deg=require_finite_real(
            payload["stereo_disparity_deg"], "stereo_disparity_deg", lo=0.0
        ),
        stack_glass_layers=require_bounded_int(
            payload["stack_glass_layers"], "stack_glass_layers", lo=0
        ),
        shader_mode=shader_mode,
        target_refresh_hz=require_bounded_int(
            payload["target_refresh_hz"], "target_refresh_hz", lo=1
        ),
        estimated_frame_ms=require_finite_real(
            payload["estimated_frame_ms"], "estimated_frame_ms", lo=0.0
        ),
        yaw_auto_rotate_deg_s=require_finite_real(
            payload["yaw_auto_rotate_deg_s"], "yaw_auto_rotate_deg_s"
        ),
        comfort_mode=require_bool(payload.get("comfort_mode", False), "comfort_mode"),
        prefers_reduced_motion=require_bool(
            payload.get("prefers_reduced_motion", False), "prefers_reduced_motion"
        ),
        is_mobile_tile_gpu=require_bool(
            payload.get("is_mobile_tile_gpu", True), "is_mobile_tile_gpu"
        ),
        raster_blue_marble_count=require_bounded_int(
            payload.get("raster_blue_marble_count", 0), "raster_blue_marble_count", lo=0
        ),
        rog_shared_vram_mib=require_bounded_int(
            payload.get("rog_shared_vram_mib", 3_200), "rog_shared_vram_mib", lo=0
        ),
        webgl_context_restore_hook=require_bool(
            payload.get("webgl_context_restore_hook", True), "webgl_context_restore_hook"
        ),
        per_frame_head_css_restyle=require_bool(
            payload.get("per_frame_head_css_restyle", False), "per_frame_head_css_restyle"
        ),
        watermark_text=watermark_raw,
    )
    return govern_spatial_globe_and_glass_stack(spec)


def evaluate_spatial_globe_json(raw_json: str | bytes) -> dict[str, Any]:
    """Parse raw JSON with depth, duplicate-key, and non-finite guards, then govern."""
    parsed = safe_json_loads(raw_json)
    return evaluate_spatial_globe_payload(parsed)
