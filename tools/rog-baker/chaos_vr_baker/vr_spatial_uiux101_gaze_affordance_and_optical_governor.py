# SPDX-License-Identifier: MIT
"""Quest 3 & ROG Spatial 3D UI/UX 101 Gaze-Cueing, Stereo Optical-Center, Tactile Affordance & Skybox BlurHash Governor (#156 / UXD-CVR-E1).

Enforces UI/UX 101 primitives in 3D Quest 3 spatial HUDs:
- Diegetic gaze-to-CTA cone <= 15.0 deg, stereo vergence [0.45 m, 2.50 m], disparity <= 1.50 deg.
- Angular play-glyph optical center nudge [0.15, 1.25] deg + millimeter offset at depth & +D/12 shoelace proof.
- <= 3.0 Hz WCAG 2.3.1 tactile affordance pulse (and 0.0 Hz under prefers_reduced_motion).
- >= 4 mipmap levels on HiDPI spatial UI atlases and 28-char base83 skybox BlurHash prewarm with sizeFlag check.
- Zero raw hex shader UI leaks, <= 4,740 MiB ROG shared VRAM ceiling, Voxel Emerald palette lock
  (#3C8527 CTA / #FFFFFF on-text + #4ADE32 beacon on #0F172A, never #4ADE32 text on #3C8527), and
  CaliberAsyncAction zero-deformation invariants.
"""

from __future__ import annotations

import math
import re
from typing import Any

try:
    from .vr_spatial_design_md_compiler import _FORBIDDEN_RGB_TUPLES
except ImportError:
    from vr_spatial_design_md_compiler import _FORBIDDEN_RGB_TUPLES  # type: ignore[no-redef]

MAX_ROG_VRAM_MIB = 4740
VOXEL_EMERALD = "#3C8527"
LUMINOUS_VOXEL = "#4ADE32"
CTA_ON_TEXT = "#FFFFFF"
DARK_CANVAS = "#0F172A"

MIN_VERGENCE_M = 0.45
MAX_VERGENCE_M = 2.50
MAX_STEREO_DISPARITY_DEG = 1.50
MAX_GAZE_CTA_CONE_DEG = 15.0
MAX_PULSE_HZ = 3.00
MIN_MIPMAP_LEVELS = 4
MIN_PLAY_GLYPH_NUDGE_DEG = 0.15
MAX_PLAY_GLYPH_NUDGE_DEG = 1.25
REQUIRED_BLURHASH_LEN = 28

_BLURHASH_CHARS = (
    "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz#$%*+,-.:;=?@[]^_{|}~"
)
_BLURHASH_INDEX: dict[str, int] = {ch: idx for idx, ch in enumerate(_BLURHASH_CHARS)}
_HEX_6_RE = re.compile(r"\A#([0-9A-Fa-f]{6})\Z")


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


def _hex_to_rgb(hex_color: str) -> tuple[int, int, int] | None:
    if not isinstance(hex_color, str):
        return None
    if any(ord(ch) < 32 or ord(ch) == 127 for ch in hex_color):
        return None
    match = _HEX_6_RE.fullmatch(hex_color.strip(" "))
    if not match:
        return None
    raw = match.group(1)
    return (int(raw[0:2], 16), int(raw[2:4], 16), int(raw[4:6], 16))


def shoelace_play_triangle_offset_px(control_diameter_px: float) -> float:
    """Return the exact +D/12 (+8.3333%) rightward optical centering nudge for a right-pointing play glyph."""
    diameter = _require_finite_float(control_diameter_px, "control_diameter_px")
    if diameter <= 0.0:
        raise ValueError("control_diameter_px must be > 0")
    return round(diameter / 12.0, 4)


def is_valid_skybox_blurhash(blurhash: str) -> bool:
    """Verify a 28-character base83 skybox BlurHash string including header sizeFlag geometry (4 + 2*numX*numY)."""
    if not isinstance(blurhash, str) or len(blurhash) != REQUIRED_BLURHASH_LEN:
        return False
    if any(ch not in _BLURHASH_INDEX for ch in blurhash):
        return False
    size_flag = _BLURHASH_INDEX[blurhash[0]]
    if size_flag > 80:
        return False
    num_y = (size_flag // 9) + 1
    num_x = (size_flag % 9) + 1
    return (4 + 2 * num_x * num_y) == len(blurhash)


def evaluate_spatial_uiux101_hud(
    *,
    vergence_depth_m: float,
    stereo_disparity_deg: float,
    gaze_to_cta_angle_deg: float,
    pulse_hz: float,
    mipmap_levels: int,
    play_glyph_angular_nudge_deg: float,
    skybox_blurhash_len: int,
    vram_mib: int,
    uses_raw_hex_in_shader_ui: bool = False,
    prefers_reduced_motion: bool = False,
    skybox_blurhash: str | None = None,
    cta_bg_hex: str = VOXEL_EMERALD,
    cta_text_hex: str = CTA_ON_TEXT,
    beacon_hex: str = LUMINOUS_VOXEL,
    canvas_hex: str = DARK_CANVAS,
) -> dict[str, Any]:
    """Validate 3D Quest 3 spatial HUD comfort, optical centering, affordance pulse, BlurHash, VRAM & tokens."""
    vergence = _require_finite_float(vergence_depth_m, "vergence_depth_m")
    disparity = _require_finite_float(stereo_disparity_deg, "stereo_disparity_deg")
    gaze_angle = _require_finite_float(gaze_to_cta_angle_deg, "gaze_to_cta_angle_deg")
    pulse = _require_finite_float(pulse_hz, "pulse_hz")
    mips = _require_int(mipmap_levels, "mipmap_levels")
    nudge_deg = _require_finite_float(play_glyph_angular_nudge_deg, "play_glyph_angular_nudge_deg")
    bh_len = _require_int(skybox_blurhash_len, "skybox_blurhash_len")
    vram = _require_int(vram_mib, "vram_mib")
    if not isinstance(uses_raw_hex_in_shader_ui, bool):
        raise ValueError("uses_raw_hex_in_shader_ui must be a boolean")
    if not isinstance(prefers_reduced_motion, bool):
        raise ValueError("prefers_reduced_motion must be a boolean")

    violations: list[str] = []
    if not (MIN_VERGENCE_M <= vergence <= MAX_VERGENCE_M):
        violations.append("VERGENCE_OUT_OF_COMFORT_ZONE")
    if disparity < 0.0 or disparity > MAX_STEREO_DISPARITY_DEG:
        violations.append("STEREO_DISPARITY_EXCEEDS_1_5_DEG")
    if gaze_angle < 0.0 or gaze_angle > MAX_GAZE_CTA_CONE_DEG:
        violations.append("SPATIAL_GAZE_CUE_MISSES_CTA_CONE")
    if pulse < 0.0 or pulse > MAX_PULSE_HZ:
        violations.append("WCAG_2_3_1_FLASH_RATE_VIOLATION")
    if prefers_reduced_motion and pulse > 0.0:
        violations.append("REDUCED_MOTION_PULSE_VIOLATION")
    if mips < MIN_MIPMAP_LEVELS:
        violations.append("HIDPI_MIPMAP_SHIMMER_RISK")
    if not (MIN_PLAY_GLYPH_NUDGE_DEG <= nudge_deg <= MAX_PLAY_GLYPH_NUDGE_DEG):
        violations.append("SPATIAL_OPTICAL_CENTER_UNCOMPENSATED")
    if bh_len != REQUIRED_BLURHASH_LEN or (
        skybox_blurhash is not None
        and (
            not isinstance(skybox_blurhash, str)
            or len(skybox_blurhash) != bh_len
            or not is_valid_skybox_blurhash(skybox_blurhash)
        )
    ):
        violations.append("SKYBOX_LQIP_PREWARM_MISSING")
    if vram < 0 or vram > MAX_ROG_VRAM_MIB:
        violations.append("ROG_SHARED_VRAM_BUDGET_EXCEEDED")
    if uses_raw_hex_in_shader_ui:
        violations.append("SEMANTIC_TOKEN_LEAK_IN_DIEGETIC_HUD")

    # Voxel Emerald palette & anti-slop contrast guard (evaluate independently so no violation is masked)
    palette_values = (cta_bg_hex, cta_text_hex, beacon_hex, canvas_hex)
    rgbs = [_hex_to_rgb(c) for c in palette_values]
    if any(rgb is None for rgb in rgbs) or any(rgb in _FORBIDDEN_RGB_TUPLES for rgb in rgbs if rgb is not None):
        violations.append("FORBIDDEN_PALETTE_TOKEN")
    bg_u = cta_bg_hex.strip(" ").upper() if rgbs[0] is not None else None
    txt_u = cta_text_hex.strip(" ").upper() if rgbs[1] is not None else None
    bcn_u = beacon_hex.strip(" ").upper() if rgbs[2] is not None else None
    cnv_u = canvas_hex.strip(" ").upper() if rgbs[3] is not None else None
    if txt_u == LUMINOUS_VOXEL and bg_u == VOXEL_EMERALD:
        violations.append("FORBIDDEN_LIME_ON_EMERALD_TEXT")
    if (bg_u, txt_u, bcn_u, cnv_u) != (VOXEL_EMERALD, CTA_ON_TEXT, LUMINOUS_VOXEL, DARK_CANVAS):
        violations.append("VOXEL_EMERALD_PALETTE_MISMATCH")

    safe_depth_m = min(max(0.0, vergence), MAX_VERGENCE_M)
    safe_nudge_deg = max(0.0, min(nudge_deg, 89.0))
    linear_offset_mm = round(
        2.0 * safe_depth_m * 1000.0 * math.tan(math.radians(safe_nudge_deg * 0.5)), 3
    )

    return {
        "ok": not violations,
        "violations": violations,
        "optical_nudge_mm_at_depth": linear_offset_mm,
        "brand_emblem_tokens": (VOXEL_EMERALD, LUMINOUS_VOXEL),
        "voxel_emerald_palette": {
            "cta_bg": VOXEL_EMERALD,
            "cta_on_text": CTA_ON_TEXT,
            "beacon": LUMINOUS_VOXEL,
            "dark_canvas": DARK_CANVAS,
        },
        "prefers_reduced_motion": prefers_reduced_motion,
        "caliber_async_action": {
            "phases": ("idle", "loading", "success", "error"),
            "no_parent_container_scale": True,
            "pre_reserved_max_phase_sizer": True,
            "press_scale": 1.0 if prefers_reduced_motion else 0.97,
            "min_enter_scale": 1.0 if prefers_reduced_motion else 0.92,
            "optical_swap_ms": 0 if prefers_reduced_motion else 180,
            "confirm_pulse_ms": 0 if prefers_reduced_motion else 220,
        },
    }
