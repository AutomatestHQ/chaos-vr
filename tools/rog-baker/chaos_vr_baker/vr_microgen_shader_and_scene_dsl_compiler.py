# SPDX-License-Identifier: MIT
"""Diegetic HUD manifest and shader preset DSL compiler for Chaos VR (Issue #144 / CMG-CVR-E1)."""

from __future__ import annotations

import json
import re

try:
    from ._cvr4_hardening import (
        assert_spdx_permissive,
        decode_escapes_fixed_point,
        fold_alnum,
        require_bounded_int,
        require_clean_str,
        require_finite_real,
    )
except ImportError:
    from _cvr4_hardening import (  # type: ignore[no-redef]
        assert_spdx_permissive,
        decode_escapes_fixed_point,
        fold_alnum,
        require_bounded_int,
        require_clean_str,
        require_finite_real,
    )

MIN_DEPTH_M = 0.45
MAX_DEPTH_M = 2.50
MAX_DISPARITY_DEG = 1.50
MAX_FLASH_HZ = 3.0
MAX_AUDIO_DBA = 82.0
MAX_AUDIO_DBTP = -1.0
VOXEL_EMERALD_DARK = "#3C8527"
VOXEL_EMERALD_BRIGHT = "#4ADE32"
ROG_VRAM_CAP_MIB = 4740

_PANEL_ID_RE = re.compile(r"\A[A-Za-z_][A-Za-z0-9_.-]{0,63}\Z")
_PRESET_NAME_RE = re.compile(r"\A[A-Za-z_][A-Za-z0-9_]{0,63}\Z")
_FIREWALLED_TRADEMARKS = ("scify", "daynamic")


def clamp_comfort(value: float, lo: float, hi: float) -> float:
    """Validate finite reals and clamp value to [lo, hi] with lo <= hi."""
    v = require_finite_real(value, "value")
    lo_f = require_finite_real(lo, "lo")
    hi_f = require_finite_real(hi, "hi")
    if lo_f > hi_f:
        raise ValueError(f"lo ({lo_f}) must be <= hi ({hi_f})")
    if v < lo_f:
        return lo_f
    if v > hi_f:
        return hi_f
    return v


def _assert_no_firewalled_trademarks(text: str, field_name: str) -> None:
    folded = fold_alnum(decode_escapes_fixed_point(text))
    for tok in _FIREWALLED_TRADEMARKS:
        if tok in folded:
            raise ValueError(f"firewalled_trademark_in_{field_name}:{tok}")


def compile_diegetic_hud_manifest(
    panel_id: str,
    depth_m: float,
    disparity_deg: float,
    flash_hz: float,
    audio_dba: float,
    audio_dbtp: float,
    vram_mib: int = 0,
) -> str:
    """Compile a comfort-clamped, zero-VRAM diegetic HUD JSON manifest."""
    clean_id = require_clean_str(panel_id, "panel_id", max_len=64)
    if not _PANEL_ID_RE.fullmatch(clean_id):
        raise ValueError(f"invalid panel_id: {clean_id!r}")
    _assert_no_firewalled_trademarks(clean_id, "panel_id")

    vram = require_bounded_int(vram_mib, "vram_mib")
    if vram != 0:
        raise ValueError(f"vram_mib must be 0, got {vram}")

    doc = {
        "schema": "chaos-vr-hud/v1",
        "panelId": clean_id,
        "depthM": clamp_comfort(depth_m, MIN_DEPTH_M, MAX_DEPTH_M),
        "disparityDeg": clamp_comfort(disparity_deg, 0.0, MAX_DISPARITY_DEG),
        "flashHz": clamp_comfort(flash_hz, 0.0, MAX_FLASH_HZ),
        "audioDba": clamp_comfort(audio_dba, 0.0, MAX_AUDIO_DBA),
        "audioDbtp": clamp_comfort(audio_dbtp, -60.0, MAX_AUDIO_DBTP),
        "palette": {
            "emeraldDark": VOXEL_EMERALD_DARK,
            "emeraldBright": VOXEL_EMERALD_BRIGHT,
        },
        "vramMib": 0,
    }
    return json.dumps(doc, indent=2, allow_nan=False)


def compile_shader_preset_dsl(preset_name: str, flash_hz: float) -> str:
    """Compile an injection-safe shader preset DSL block clamped to WCAG 2.3.1 limits."""
    clean_name = require_clean_str(preset_name, "preset_name", max_len=64)
    if not _PRESET_NAME_RE.fullmatch(clean_name):
        raise ValueError(f"invalid preset_name: {clean_name!r}")
    _assert_no_firewalled_trademarks(clean_name, "preset_name")

    safe_hz = clamp_comfort(flash_hz, 0.0, MAX_FLASH_HZ)
    return (
        f"preset {clean_name} {{\n"
        f"  accent_dark = {VOXEL_EMERALD_DARK};\n"
        f"  accent_bright = {VOXEL_EMERALD_BRIGHT};\n"
        f"  max_pulse_hz = {safe_hz:.2f};\n"
        f"  wcag_231_clamped = true;\n"
        f"}}\n"
    )


def verify_cmg_cartridge_spdx(spdx_license: str) -> str:
    """Validate cartridge SPDX identifier via shared CVR-4 fail-closed permissive check."""
    return assert_spdx_permissive(spdx_license)
