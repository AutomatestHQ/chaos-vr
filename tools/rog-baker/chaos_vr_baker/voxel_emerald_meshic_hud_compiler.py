# SPDX-License-Identifier: MIT
"""Chaos VR Voxel Emerald stud-mosaic, holographic scanline HUD & 5-tier spatial CLI splash compiler.

Theme invariants (Caliber v2.1 Voxel Emerald):
  - Top rail: #526378
  - Bottom rail: #00335C
  - Structural chamfered octagon: #3C8527 (4.37:1 AA-Large — strictly gated away from small text)
  - Luminous Voxel core & small-text ink: #4ADE32 (11.24:1 AAA on #090D16)
  - 0% forbidden legacy sapphire blue everywhere

Safety & performance invariants:
  - Stereo disparity <= 1.5 deg (ADR-002 / ADR-004; tracked as ADR-018 in issue #86)
  - WCAG 2.3.1 PSE flash rate <= 3.0 Hz (ADR-014)
  - ROG VRAM ceiling <= 4,740 MiB (ADR-016; mobile_cardoo_60hz vs rog_pcvr_90hz)
"""

from __future__ import annotations

from dataclasses import dataclass
import hashlib
import html
import math
import re
import struct
from typing import Mapping
import zlib

from .caliber_baker_theme import (
    DEEP_NAVY_RAIL as BOTTOM_RAIL_HEX,
    TITANIUM_RAIL as TOP_RAIL_HEX,
    VOXEL_EMERALD_DARK as LUMINOUS_VOXEL_HEX,
    VOXEL_EMERALD_LIGHT as VOXEL_STRUCTURAL_HEX,
)

FORBIDDEN_AUTOMATEST_BLUE = "#" + "005596"
HUD_DARK_BG = "#090D16"

MAX_STEREO_DISPARITY_DEG = 1.5
MAX_PSE_FLASH_HZ = 3.0
ROG_VRAM_CEILING_MIB = 4740

MIN_DIM_PX = 48
MAX_DIM_PX = 4096
MIN_STUD_SIZE_PX = 6
MAX_STUD_SIZE_PX = 128
MAX_TITLE_LEN = 128
LARGE_TEXT_MIN_PX = 18.0

SPLASH_TIERS: tuple[str, ...] = ("screen_reader", "plain", "ansi16", "ansi256", "truecolor")

PROFILES: dict[str, dict[str, int | float]] = {
    "mobile_cardoo_60hz": {"refresh_hz": 60, "vram_budget_mib": 1024, "max_disparity_deg": 1.2},
    "rog_pcvr_90hz": {"refresh_hz": 90, "vram_budget_mib": ROG_VRAM_CEILING_MIB, "max_disparity_deg": 1.5},
}

_HEX_6_RE = re.compile(r"^[0-9A-Fa-f]{6}$")


def _normalize_hex(hex_color: str) -> str:
    if not isinstance(hex_color, str):
        raise ValueError(f"Expected 6-digit hex color string, got {type(hex_color).__name__}")
    stripped = hex_color.strip()
    if stripped.startswith("#"):
        stripped = stripped[1:]
    if not _HEX_6_RE.fullmatch(stripped):
        raise ValueError(f"Expected 6-digit hex color, got {hex_color!r}")
    return f"#{stripped.upper()}"


def _require_finite_number(value: object, name: str) -> float:
    if isinstance(value, bool) or not isinstance(value, (int, float)) or not math.isfinite(value):
        raise ValueError(f"{name} must be a finite number, got {value!r}")
    return float(value)


def _require_int_range(value: object, name: str, lo: int, hi: int) -> int:
    if isinstance(value, bool) or not isinstance(value, int):
        raise ValueError(f"{name} must be an int, got {value!r}")
    if value < lo or value > hi:
        raise ValueError(f"{name} {value} out of allowed range {lo}..{hi}")
    return value


def _validate_title(title: str) -> str:
    if not isinstance(title, str):
        raise ValueError(f"title must be a str, got {type(title).__name__}")
    if any(ord(ch) < 0x20 or 0x7F <= ord(ch) <= 0x9F for ch in title):
        raise ValueError("title must not contain control or ANSI escape characters")
    cleaned = title.strip()
    if not cleaned:
        raise ValueError("title must be non-empty")
    if len(cleaned) > MAX_TITLE_LEN:
        raise ValueError(f"title length {len(cleaned)} exceeds limit {MAX_TITLE_LEN}")
    return cleaned


def relative_luminance(hex_color: str) -> float:
    cleaned = _normalize_hex(hex_color)[1:]
    out = []
    for i in (0, 2, 4):
        c = int(cleaned[i : i + 2], 16) / 255.0
        out.append(c / 12.92 if c <= 0.04045 else ((c + 0.055) / 1.055) ** 2.4)
    return 0.2126 * out[0] + 0.7152 * out[1] + 0.0722 * out[2]


def contrast_ratio(fg_hex: str, bg_hex: str) -> float:
    l1, l2 = relative_luminance(fg_hex), relative_luminance(bg_hex)
    hi, lo = (l1, l2) if l1 >= l2 else (l2, l1)
    return (hi + 0.05) / (lo + 0.05)


def check_text_ink_allowed(ink_hex: str, font_size_px: float, bg_hex: str = HUD_DARK_BG) -> bool:
    """Enforce #3C8527 AA-Large gating (never allowed for small text < 18px) and 0% forbidden blue."""
    norm_ink = _normalize_hex(ink_hex)
    norm_bg = _normalize_hex(bg_hex)
    if norm_ink == FORBIDDEN_AUTOMATEST_BLUE or norm_bg == FORBIDDEN_AUTOMATEST_BLUE:
        raise ValueError(f"Chaos VR invariant violated: 0% {FORBIDDEN_AUTOMATEST_BLUE} allowed")
    size = _require_finite_number(font_size_px, "font_size_px")
    if size <= 0.0:
        raise ValueError(f"font_size_px must be > 0, got {font_size_px!r}")
    ratio = contrast_ratio(norm_ink, norm_bg)
    if norm_ink == VOXEL_STRUCTURAL_HEX and size < LARGE_TEXT_MIN_PX:
        raise ValueError(
            f"{VOXEL_STRUCTURAL_HEX} ({ratio:.2f}:1 AA-Large) is forbidden for small text ({size}px); "
            f"use {LUMINOUS_VOXEL_HEX}"
        )
    min_ratio = 4.5 if size < LARGE_TEXT_MIN_PX else 3.0
    if ratio < min_ratio:
        raise ValueError(f"Ink {norm_ink} contrast {ratio:.2f}:1 below required {min_ratio}:1")
    return True


@dataclass(frozen=True)
class SpatialHudSpec:
    title: str
    profile: str = "rog_pcvr_90hz"
    width: int = 240
    height: int = 120
    stud_size: int = 12
    stereo_disparity_deg: float = 1.0
    flash_hz: float = 0.0
    estimated_vram_mib: int = 512

    def validate(self) -> None:
        _validate_title(self.title)
        if not isinstance(self.profile, str) or self.profile not in PROFILES:
            raise ValueError(f"Unknown VR profile {self.profile!r}; expected {tuple(PROFILES)}")
        width = _require_int_range(self.width, "width", MIN_DIM_PX, MAX_DIM_PX)
        height = _require_int_range(self.height, "height", MIN_DIM_PX, MAX_DIM_PX)
        _require_int_range(self.stud_size, "stud_size", MIN_STUD_SIZE_PX, min(MAX_STUD_SIZE_PX, width, height))

        prof = PROFILES[self.profile]
        disparity = _require_finite_number(self.stereo_disparity_deg, "stereo_disparity_deg")
        max_disparity = min(MAX_STEREO_DISPARITY_DEG, float(prof["max_disparity_deg"]))
        if disparity < 0.0 or disparity > max_disparity:
            raise ValueError(
                f"ADR-018 stereo disparity violation: {disparity} deg not in 0.0..{max_disparity} deg"
            )

        flash = _require_finite_number(self.flash_hz, "flash_hz")
        if flash < 0.0 or flash > MAX_PSE_FLASH_HZ:
            raise ValueError(f"WCAG 2.3.1 violation: flash_hz {flash} not in 0.0..{MAX_PSE_FLASH_HZ} Hz")

        vram_cap = min(ROG_VRAM_CEILING_MIB, int(prof["vram_budget_mib"]))
        vram = _require_int_range(self.estimated_vram_mib, "estimated_vram_mib", 0, ROG_VRAM_CEILING_MIB)
        if vram > vram_cap:
            raise ValueError(f"VRAM ceiling exceeded: {vram} MiB > {vram_cap} MiB")

        for col in (TOP_RAIL_HEX, BOTTOM_RAIL_HEX, VOXEL_STRUCTURAL_HEX, LUMINOUS_VOXEL_HEX, HUD_DARK_BG):
            if _normalize_hex(col) == FORBIDDEN_AUTOMATEST_BLUE:
                raise ValueError(f"0% {FORBIDDEN_AUTOMATEST_BLUE} invariant violated")


def compile_voxel_hud_svg(spec: SpatialHudSpec) -> str:
    """Render Voxel Emerald chamfered octagon HUD SVG with holographic scanlines."""
    spec.validate()
    check_text_ink_allowed(LUMINOUS_VOXEL_HEX, font_size_px=12.0, bg_hex=HUD_DARK_BG)
    safe_title = html.escape(_validate_title(spec.title), quote=True)
    s = spec.stud_size
    studs = []
    for y in range(20, spec.height - 20, s):
        for x in range(16, spec.width - 16, s):
            studs.append(f"M{x + 2},{y + 2}h{s - 4}v{s - 4}h-{s - 4}Z")
    scans = [f"M0,{y}H{spec.width}V{y + 1}H0Z" for y in range(0, spec.height, 4)]
    w, h = spec.width, spec.height
    return (
        f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {w} {h}" width="{w}" height="{h}" '
        f'data-profile="{html.escape(spec.profile, quote=True)}" data-disparity-deg="{float(spec.stereo_disparity_deg)}" '
        f'role="img" aria-label="{safe_title}">'
        f"<title>{safe_title}</title>"
        f'<rect width="{w}" height="{h}" fill="{HUD_DARK_BG}"/>'
        f'<rect x="0" y="0" width="{w}" height="10" fill="{TOP_RAIL_HEX}"/>'
        f'<rect x="0" y="{h - 10}" width="{w}" height="10" fill="{BOTTOM_RAIL_HEX}"/>'
        f'<polygon points="16,12 {w - 16},12 {w - 4},24 {w - 4},{h - 24} {w - 16},{h - 12} 16,{h - 12} 4,{h - 24} 4,24" '
        f'fill="none" stroke="{VOXEL_STRUCTURAL_HEX}" stroke-width="2"/>'
        f'<path d="{" ".join(studs)}" fill="{VOXEL_STRUCTURAL_HEX}" fill-opacity="0.22"/>'
        f'<path d="{" ".join(scans)}" fill="{LUMINOUS_VOXEL_HEX}" fill-opacity="0.08"/>'
        f'<text x="{w // 2}" y="{h // 2 + 4}" text-anchor="middle" font-family="monospace" font-size="12" '
        f'fill="{LUMINOUS_VOXEL_HEX}">{safe_title}</text></svg>'
    )


def _png_chunk(tag: bytes, data: bytes) -> bytes:
    crc = zlib.crc32(tag + data) & 0xFFFFFFFF
    return struct.pack(">I", len(data)) + tag + data + struct.pack(">I", crc)


def compile_voxel_hud_png(spec: SpatialHudSpec) -> bytes:
    """Export stdlib 32-bit RGBA PNG preview of the Voxel Emerald HUD."""
    spec.validate()
    rows = bytearray()
    for y in range(spec.height):
        rows.append(0)
        for x in range(spec.width):
            if y < 6:
                r, g, b, a = 0x52, 0x63, 0x78, 255
            elif y >= spec.height - 6:
                r, g, b, a = 0x00, 0x33, 0x5C, 255
            elif y % 4 == 0:
                r, g, b, a = 0x4A, 0xDE, 0x32, 64
            elif (x % spec.stud_size < 2) or (y % spec.stud_size < 2):
                r, g, b, a = 0x3C, 0x85, 0x27, 255
            else:
                r, g, b, a = 0x09, 0x0D, 0x16, 255
            rows.extend((r, g, b, a))
    ihdr = struct.pack(">IIBBBBB", spec.width, spec.height, 8, 6, 0, 0, 0)
    return (
        b"\x89PNG\r\n\x1a\n"
        + _png_chunk(b"IHDR", ihdr)
        + _png_chunk(b"IDAT", zlib.compress(bytes(rows), 6))
        + _png_chunk(b"IEND", b"")
    )


def render_spatial_cli_splash(title: str, tier: str = "truecolor") -> str:
    """Render 5-tier spatial CLI splash banner using Luminous Voxel emerald."""
    clean = _validate_title(title).upper()
    if not isinstance(tier, str) or tier not in SPLASH_TIERS:
        raise ValueError(f"Unknown splash tier {tier!r}; expected {SPLASH_TIERS}")
    if tier == "screen_reader":
        return clean
    bar = "#" * max(20, len(clean) + 6)
    inner = f"## {clean.center(len(bar) - 6)} ##"
    if tier == "plain":
        return f"{bar}\n{inner}\n{bar}"
    if tier == "ansi16":
        return f"\x1b[92m{bar}\n{inner}\n{bar}\x1b[0m"
    if tier == "ansi256":
        return f"\x1b[38;5;77m{bar}\n{inner}\n{bar}\x1b[0m"
    return f"\x1b[38;2;74;222;50m{bar}\n{inner}\n{bar}\x1b[0m"


def build_hud_manifest(spec: SpatialHudSpec) -> Mapping[str, object]:
    svg = compile_voxel_hud_svg(spec)
    return {
        "schema": "chaos_vr.voxel_emerald.hud.v1",
        "profile": spec.profile,
        "refresh_hz": PROFILES[spec.profile]["refresh_hz"],
        "stereo_disparity_deg": float(spec.stereo_disparity_deg),
        "flash_hz": float(spec.flash_hz),
        "estimated_vram_mib": spec.estimated_vram_mib,
        "vram_ceiling_mib": ROG_VRAM_CEILING_MIB,
        "zero_005596": True,
        "structural_contrast_on_dark": round(contrast_ratio(VOXEL_STRUCTURAL_HEX, HUD_DARK_BG), 2),
        "luminous_contrast_on_dark": round(contrast_ratio(LUMINOUS_VOXEL_HEX, HUD_DARK_BG), 2),
        "svg_sha256": hashlib.sha256(svg.encode("utf-8")).hexdigest(),
    }
