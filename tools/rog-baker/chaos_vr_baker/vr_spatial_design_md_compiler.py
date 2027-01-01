# SPDX-License-Identifier: MIT
"""Clean-room Quest 3 & ROG Spatial & Diegetic Comfort DESIGN.md/DTCG compiler (#151 / DMD-CVR-E1).

Enforces Spatial DESIGN.md Section-10 comfort clamps, Voxel-Emerald HUD contrast
rules (#3C8527 CTA / #FFFFFF on-text, #4ADE32 beacon on #0F172A, never #4ADE32
text on #3C8527), CaliberAsyncAction zero-deformation invariants, and
prefers-reduced-motion compliance.
"""

from __future__ import annotations

import math
import re
from typing import Any, Mapping

VALID_REFRESH_HZ = frozenset({72, 90, 120})
FRAME_BUDGET_MS: dict[int, float] = {
    72: round(1000.0 / 72, 3),
    90: round(1000.0 / 90, 3),
    120: round(1000.0 / 120, 3),
}

VOXEL_EMERALD: dict[str, str] = {
    "cta_bg": "#3C8527",
    "cta_on_text": "#FFFFFF",
    "beacon": "#4ADE32",
    "dark_canvas": "#0F172A",
}

MAX_ROG_VRAM_MIB = 4740
MAX_AUDIO_DBA = 82.0
MAX_AUDIO_DBTP = -1.0
MAX_PULSE_HZ = 3.0
MIN_VERGENCE_M = 0.45
MAX_VERGENCE_M = 2.50
MAX_DISPARITY_DEG = 1.50
MIN_TEXT_CONTRAST_RATIO = 4.5

CALIBER_ASYNC_ACTION_PHASES: tuple[str, ...] = ("idle", "loading", "success", "error")
CALIBER_PRESS_SCALE = 0.97
CALIBER_MIN_ENTER_SCALE = 0.92
CALIBER_OPTICAL_SWAP_MS = 180
CALIBER_CONFIRM_PULSE_MS = 220
CALIBER_SETTLED_SUCCESS_RESET_MS = 1200

_HEX_8_SCAN_RE = re.compile(r"(?:#|\b0[xX])([0-9A-Fa-f]{8})(?![0-9A-Fa-f])")
_HEX_6_SCAN_RE = re.compile(r"(?:#|\b0[xX])([0-9A-Fa-f]{6})(?![0-9A-Fa-f])")
_RGB_FUNC_RE = re.compile(
    r"(?i)\brgba?\(\s*(\d{1,3})(?:\s*,\s*|\s+)(\d{1,3})(?:\s*,\s*|\s+)(\d{1,3})(?:\s*[,/]\s*[^)]+)?\s*\)"
)
_HEX_6_RE = re.compile(r"\A#?([0-9A-Fa-f]{6})\Z")

# Full 34-color forbidden palette (legacy sapphire + 33 legacy Caliber hexes) encoded as RGB tuples
# so scripts/ci/check_brand_palette.py stays strictly 0% legacy hex literals.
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


def _normalize_hex(hex_color: str, name: str) -> str:
    if not isinstance(hex_color, str):
        raise ValueError(f"{name} must be a 6-digit hex color string, got {type(hex_color).__name__}")
    m = _HEX_6_RE.fullmatch(hex_color.strip())
    if not m:
        raise ValueError(f"{name} must be a 6-digit hex color, got {hex_color!r}")
    return f"#{m.group(1).upper()}"


def _hex_to_rgb(hex_color: str) -> tuple[int, int, int]:
    norm = _normalize_hex(hex_color, "color")[1:]
    return int(norm[0:2], 16), int(norm[2:4], 16), int(norm[4:6], 16)


def _relative_luminance(hex_color: str) -> float:
    r, g, b = _hex_to_rgb(hex_color)
    channels = []
    for ch in (r, g, b):
        c = ch / 255.0
        channels.append(c / 12.92 if c <= 0.04045 else ((c + 0.055) / 1.055) ** 2.4)
    return 0.2126 * channels[0] + 0.7152 * channels[1] + 0.0722 * channels[2]


def contrast_ratio(fg_hex: str, bg_hex: str) -> float:
    """Compute sRGB WCAG 2.2 relative-luminance contrast ratio."""
    l1 = _relative_luminance(fg_hex)
    l2 = _relative_luminance(bg_hex)
    hi, lo = (l1, l2) if l1 >= l2 else (l2, l1)
    return (hi + 0.05) / (lo + 0.05)


def _check_hex6_forbidden(hx: str) -> None:
    rgb = (int(hx[0:2], 16), int(hx[2:4], 16), int(hx[4:6], 16))
    if rgb in _FORBIDDEN_RGB_TUPLES:
        raise ValueError(f"Legacy or forbidden palette color #{hx.upper()} rejected in VR diegetic palette")


def _reject_forbidden_hex_in_obj(obj: object) -> None:
    if isinstance(obj, str):
        for m in _HEX_8_SCAN_RE.finditer(obj):
            hx8 = m.group(1)
            # Check both CSS #RRGGBBAA ([0:6]) and Android #AARRGGBB ([2:8]).
            _check_hex6_forbidden(hx8[0:6])
            _check_hex6_forbidden(hx8[2:8])
        for m in _HEX_6_SCAN_RE.finditer(obj):
            _check_hex6_forbidden(m.group(1))
        for m in _RGB_FUNC_RE.finditer(obj):
            r, g, b = int(m.group(1)), int(m.group(2)), int(m.group(3))
            if (r, g, b) in _FORBIDDEN_RGB_TUPLES:
                raise ValueError(
                    f"Legacy or forbidden rgb({r}, {g}, {b}) rejected in VR diegetic palette"
                )
        return
    if isinstance(obj, Mapping):
        for k, v in obj.items():
            _reject_forbidden_hex_in_obj(k)
            _reject_forbidden_hex_in_obj(v)
        return
    if isinstance(obj, (list, tuple, set, frozenset)):
        for item in obj:
            _reject_forbidden_hex_in_obj(item)


def _unwrap_dtcg_color(value: object, role: str) -> str:
    if isinstance(value, Mapping):
        if "$value" not in value:
            raise ValueError(f"{role} mapping must contain '$value'")
        value = value["$value"]
    if not isinstance(value, str):
        raise ValueError(f"{role} must be a 6-digit hex color string, got {type(value).__name__}")
    return value


def _validate_nested_pairs(obj: object, *, path: str = "dtcg", in_pairs: bool = False) -> None:
    if isinstance(obj, Mapping):
        if in_pairs and not obj:
            raise ValueError(f"{path} must not be an empty pair mapping")
        has_fg = "fg" in obj
        has_bg = "bg" in obj
        if has_fg and has_bg:
            fg_raw = _unwrap_dtcg_color(obj["fg"], f"{path}.fg")
            bg_raw = _unwrap_dtcg_color(obj["bg"], f"{path}.bg")
            validate_voxel_emerald_pair(fg_raw, bg_raw, role=path)
        elif has_fg ^ has_bg:
            raise ValueError(f"{path} declares only one of 'fg'/'bg'; both are required for contrast verification")
        for key, val in obj.items():
            key_str = str(key)
            if has_fg and has_bg and key_str in ("fg", "bg"):
                continue
            child_path = f"{path}.{key_str}"
            if key_str == "pairs":
                if not isinstance(val, Mapping):
                    raise ValueError(f"{child_path} must be a mapping of named fg/bg color pairs")
                _validate_nested_pairs(val, path=child_path, in_pairs=True)
            elif in_pairs and not (has_fg and has_bg) and not isinstance(val, Mapping):
                raise ValueError(f"{child_path} must be a mapping with 'fg' and 'bg' keys")
            else:
                _validate_nested_pairs(val, path=child_path, in_pairs=(in_pairs and not (has_fg and has_bg)))
        return
    if isinstance(obj, (list, tuple)):
        for idx, item in enumerate(obj):
            _validate_nested_pairs(item, path=f"{path}[{idx}]", in_pairs=in_pairs)


def validate_voxel_emerald_pair(fg_hex: str, bg_hex: str, *, role: str = "text") -> float:
    """Enforce Voxel-Emerald HUD pairing rules and WCAG 2.2 AA (>= 4.5:1) contrast.

    Hard-blocks #4ADE32 text on #3C8527 background (~2.57:1) and any forbidden legacy hex.
    """
    fg = _normalize_hex(fg_hex, f"{role}.fg")
    bg = _normalize_hex(bg_hex, f"{role}.bg")
    if _hex_to_rgb(fg) in _FORBIDDEN_RGB_TUPLES or _hex_to_rgb(bg) in _FORBIDDEN_RGB_TUPLES:
        raise ValueError(f"Forbidden legacy hex in {role} pair ({fg} on {bg})")
    if fg == VOXEL_EMERALD["beacon"] and bg == VOXEL_EMERALD["cta_bg"]:
        raise ValueError(
            "Forbidden Voxel-Emerald pairing: #4ADE32 text on #3C8527 background is prohibited "
            "(use #FFFFFF on #3C8527 CTA or #4ADE32 beacon on #0F172A)"
        )
    ratio = contrast_ratio(fg, bg)
    if ratio < MIN_TEXT_CONTRAST_RATIO:
        raise ValueError(
            f"WCAG 2.2 AA contrast violation for {role}: {fg} on {bg} is {ratio:.2f}:1 (< {MIN_TEXT_CONTRAST_RATIO}:1)"
        )
    return round(ratio, 2)


def compile_caliber_async_action_spec(*, prefers_reduced_motion: bool = False) -> dict[str, Any]:
    """Compile CaliberAsyncAction zero-deformation invariants respecting prefers-reduced-motion."""
    if not isinstance(prefers_reduced_motion, bool):
        raise ValueError(f"prefers_reduced_motion must be a bool, got {prefers_reduced_motion!r}")
    return {
        "phases": list(CALIBER_ASYNC_ACTION_PHASES),
        "no_parent_container_scale": True,
        "pre_reserved_max_phase_sizer": True,
        "pointer_down_to_up_or_cancel": True,
        "press_scale": 1.0 if prefers_reduced_motion else CALIBER_PRESS_SCALE,
        "min_enter_scale": 1.0 if prefers_reduced_motion else CALIBER_MIN_ENTER_SCALE,
        "optical_swap_ms": 0 if prefers_reduced_motion else CALIBER_OPTICAL_SWAP_MS,
        "confirm_pulse_ms": 0 if prefers_reduced_motion else CALIBER_CONFIRM_PULSE_MS,
        "settled_success_reset_ms": CALIBER_SETTLED_SUCCESS_RESET_MS,
        "prefers_reduced_motion": prefers_reduced_motion,
    }


def compile_vr_spatial_hud_manifest(
    dtcg_tokens: Mapping[str, Any],
    *,
    vergence_m: float = 1.25,
    disparity_deg: float = 0.85,
    pulse_hz: float = 1.0,
    refresh_hz: int = 90,
    audio_dba: float = 70.0,
    audio_dbtp: float = -1.5,
    rog_vram_mib: int = 3200,
    coppa_egress_bytes: int = 0,
    prefers_reduced_motion: bool = False,
    cta_bg: str = VOXEL_EMERALD["cta_bg"],
    cta_on_text: str = VOXEL_EMERALD["cta_on_text"],
    beacon_fg: str = VOXEL_EMERALD["beacon"],
    dark_canvas: str = VOXEL_EMERALD["dark_canvas"],
) -> dict[str, Any]:
    """Compile Section-10 Spatial & Diegetic Comfort manifest with hard comfort/VRAM/COPPA/WCAG guards."""
    if not isinstance(dtcg_tokens, Mapping):
        raise ValueError("dtcg_tokens must be a mapping")
    if not isinstance(prefers_reduced_motion, bool):
        raise ValueError(f"prefers_reduced_motion must be a bool, got {prefers_reduced_motion!r}")

    verg = _require_finite_float(vergence_m, "vergence_m")
    if not (MIN_VERGENCE_M <= verg <= MAX_VERGENCE_M):
        raise ValueError(f"vergence_m {verg} outside [{MIN_VERGENCE_M}, {MAX_VERGENCE_M}] m")

    disp = _require_finite_float(disparity_deg, "disparity_deg")
    if disp > MAX_DISPARITY_DEG or disp < 0.0:
        raise ValueError(f"disparity_deg {disp} exceeds {MAX_DISPARITY_DEG:.2f} deg limit")

    pulse = _require_finite_float(pulse_hz, "pulse_hz")
    if pulse < 0.0:
        raise ValueError(f"pulse_hz {pulse} must be >= 0.0")

    hz = _require_int(refresh_hz, "refresh_hz")
    if hz not in VALID_REFRESH_HZ:
        raise ValueError(f"refresh_hz must be in {sorted(VALID_REFRESH_HZ)}, got {hz}")

    dba = _require_finite_float(audio_dba, "audio_dba")
    dbtp = _require_finite_float(audio_dbtp, "audio_dbtp")
    if dba < 0.0 or dba > MAX_AUDIO_DBA or dbtp > MAX_AUDIO_DBTP:
        raise ValueError(f"audio {dba} dBA / {dbtp} dBTP exceeds comfort limits")

    vram = _require_int(rog_vram_mib, "rog_vram_mib")
    if vram < 0 or vram > MAX_ROG_VRAM_MIB:
        raise ValueError(f"rog_vram_mib {vram} outside [0, {MAX_ROG_VRAM_MIB}] MiB ceiling")

    egress = _require_int(coppa_egress_bytes, "coppa_egress_bytes")
    if egress != 0:
        raise ValueError(f"COPPA zero-egress violated: {egress} bytes")

    _reject_forbidden_hex_in_obj(dtcg_tokens)

    # Validate explicit CTA and Beacon pairs (blocks #4ADE32 on #3C8527 and any sub-AA pair).
    norm_cta_bg = _normalize_hex(cta_bg, "cta_bg")
    norm_cta_on_text = _normalize_hex(cta_on_text, "cta_on_text")
    norm_beacon_fg = _normalize_hex(beacon_fg, "beacon_fg")
    norm_dark_canvas = _normalize_hex(dark_canvas, "dark_canvas")
    cta_contrast = validate_voxel_emerald_pair(norm_cta_on_text, norm_cta_bg, role="cta")
    beacon_contrast = validate_voxel_emerald_pair(norm_beacon_fg, norm_dark_canvas, role="beacon")

    # Recursively inspect all fg/bg pairs (including nested DTCG $value wrappers) and reject malformed pairs.
    _validate_nested_pairs(dtcg_tokens)

    clamped_pulse_hz = 0.0 if prefers_reduced_motion else min(pulse, MAX_PULSE_HZ)
    frame_budget_ms = FRAME_BUDGET_MS[hz]

    return {
        "section": "Spatial & Diegetic Comfort",
        "vergence_m": verg,
        "disparity_deg": disp,
        "pulse_hz": clamped_pulse_hz,
        "prefers_reduced_motion": prefers_reduced_motion,
        "refresh_hz": hz,
        "frame_budget_ms": frame_budget_ms,
        "audio_dba": dba,
        "audio_dbtp": dbtp,
        "rog_vram_mib": vram,
        "palette": {
            "emerald": norm_cta_bg,
            "lime": norm_beacon_fg,
            "cta_bg": norm_cta_bg,
            "cta_on_text": norm_cta_on_text,
            "beacon": norm_beacon_fg,
            "dark_canvas": norm_dark_canvas,
            "cta_contrast_ratio": cta_contrast,
            "beacon_contrast_ratio": beacon_contrast,
        },
        "caliber_async_action": compile_caliber_async_action_spec(
            prefers_reduced_motion=prefers_reduced_motion,
        ),
        "coppa_egress_bytes": 0,
    }


compile_spatial_design_md_hud = compile_vr_spatial_hud_manifest
