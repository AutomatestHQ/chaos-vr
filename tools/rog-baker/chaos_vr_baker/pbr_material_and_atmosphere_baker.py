# SPDX-License-Identifier: MIT
"""Deterministic pure-stdlib procedural PBR ORM/normal/caustics & GLES 3.2 preset baker."""
from __future__ import annotations

import hashlib
import math
import re
import unicodedata
from collections.abc import Mapping
from typing import Any

PBR_PRIMITIVES: tuple[str, ...] = (
    "procedural_noise",
    "normal_mapping",
    "roughness_mapping",
    "ambient_occlusion",
    "soft_directional_shadows",
    "subsurface_scattering",
    "planar_reflections",
    "water_caustics",
    "fresnel_effect",
    "volumetric_fog",
    "emissive_bloom",
    "aces_and_agx_tone_mapping",
)

BLOCKED_SPDX_PREFIXES: tuple[str, ...] = (
    "GPL",
    "AGPL",
    "LGPL",
    "CC-BY-SA",
    "CC-BY-NC",
    "CC-BY-ND",
    "SSPL",
    "MPL",
    "EPL",
    "CDDL",
    "EUPL",
    "BUSL",
    "PROPRIETARY",
    "NOASSERTION",
    "NONE",
    "UNKNOWN",
    "BLENDER-DERIVATIVE-PROVENANCE-TAINT",
    "BLENDER-TAINT",
    "UE-CUSTOM-EULA",
)

_BLOCKED_SPDX_SUBSTRINGS: tuple[str, ...] = (
    "GPL",
    "AGPL",
    "LGPL",
    "CC-BY-SA",
    "CC-BY-NC",
    "CC-BY-ND",
    "SSPL",
    "BUSL",
    "PROPRIETARY",
    "NOASSERTION",
    "BLENDER-DERIVATIVE-PROVENANCE-TAINT",
    "BLENDER-TAINT",
    "UE-CUSTOM-EULA",
)

_MULTI_WORD_BLOCKED_SPDX: tuple[str, ...] = tuple(
    sub for sub in _BLOCKED_SPDX_SUBSTRINGS if "-" in sub
)

_SPDX_KEYWORDS: frozenset[str] = frozenset({"AND", "OR", "WITH"})
_SPDX_SPLIT_RE = re.compile(r"""[()\[\]{}\s,;/+:|&="\\']+""")
_COLLAPSE_SEP_RE = re.compile(r"[\s_-]+")
_UNICODE_DASH_RE = re.compile(r"[\u2010-\u2015\u2212]")
SUPPORTED_TONE_MAPPERS: tuple[str, ...] = ("AgX", "ACES_Hill")

MEDIUMP_FLT_MAX = 65504.0
MIN_PERCEPTUAL_ROUGHNESS = 0.045
SMITH_GUARD = 0.0000077
MAX_WCAG_BLOOM_HZ = 3.0
MIN_TILE_SIZE = 4
MAX_TILE_SIZE = 128
MAX_OCTAVES = 8
MAX_CFG_KEYS = 64
MAX_STR_LEN = 512


def _clean_text(value: str, sep: str = "") -> str:
    norm = unicodedata.normalize("NFKC", value)
    cleaned = "".join(
        sep if (unicodedata.category(ch) in ("Cf", "Cc") or ch == "\u180e") else ch
        for ch in norm
    )
    return _UNICODE_DASH_RE.sub("-", cleaned)


def _as_finite_float(value: Any) -> float | None:
    if isinstance(value, bool) or type(value) not in (int, float):
        return None
    try:
        num = float(value)
    except (OverflowError, ValueError):
        return None
    return num if math.isfinite(num) else None


def _as_exact_int(value: Any) -> int | None:
    if type(value) is not int:
        return None
    return value


def _short_repr(value: Any, limit: int = 32) -> str:
    if type(value) is int:
        text = f"<int:{value.bit_length()}bits>" if value.bit_length() > 14_000 else str(value)
    elif isinstance(value, (float, bool, str)) or value is None:
        text = repr(value[:limit]) if isinstance(value, str) else str(value)
    else:
        text = type(value).__name__
    return text if len(text) <= limit else f"{text[:limit]}..."


def _is_blocked_spdx_token(tok: str) -> bool:
    folded = tok.replace("_", "-")
    parts = [p for p in folded.split("-") if p]
    if any(p.rstrip("0123456789.") in BLOCKED_SPDX_PREFIXES for p in parts):
        return True
    return any(sub in folded for sub in _BLOCKED_SPDX_SUBSTRINGS)


def _hash_u32(x: int, y: int, seed: int) -> int:
    xm = x & 0xFFFFFFFF
    ym = y & 0xFFFFFFFF
    sm = seed & 0xFFFFFFFF
    h = (xm * 374761393 + ym * 668265263 + sm * 1442695041) & 0xFFFFFFFF
    h = ((h ^ (h >> 13)) * 1274126177) & 0xFFFFFFFF
    return (h ^ (h >> 16)) & 0xFFFFFFFF


def value_noise_2d(x: float, y: float, seed: int) -> float:
    fx_in = _as_finite_float(x)
    fy_in = _as_finite_float(y)
    seed_in = _as_exact_int(seed)
    if fx_in is None or fy_in is None:
        raise ValueError("NON_FINITE_NOISE_COORD")
    if seed_in is None:
        raise ValueError("INVALID_SEED")
    ix = math.floor(fx_in)
    iy = math.floor(fy_in)
    fx = fx_in - ix
    fy = fy_in - iy
    ux = fx * fx * (3.0 - 2.0 * fx)
    uy = fy * fy * (3.0 - 2.0 * fy)
    n00 = _hash_u32(ix, iy, seed_in) / 0xFFFFFFFF
    n10 = _hash_u32(ix + 1, iy, seed_in) / 0xFFFFFFFF
    n01 = _hash_u32(ix, iy + 1, seed_in) / 0xFFFFFFFF
    n11 = _hash_u32(ix + 1, iy + 1, seed_in) / 0xFFFFFFFF
    nx0 = n00 + (n10 - n00) * ux
    nx1 = n01 + (n11 - n01) * ux
    return max(0.0, min(1.0, nx0 + (nx1 - nx0) * uy))


def fbm_2d(x: float, y: float, seed: int, octaves: int = 4) -> float:
    fx_in = _as_finite_float(x)
    fy_in = _as_finite_float(y)
    seed_in = _as_exact_int(seed)
    oct_in = _as_exact_int(octaves)
    if fx_in is None or fy_in is None:
        raise ValueError("NON_FINITE_NOISE_COORD")
    if seed_in is None:
        raise ValueError("INVALID_SEED")
    if oct_in is None or oct_in < 1:
        raise ValueError("INVALID_OCTAVES")
    amp = 0.5
    freq = 1.0
    acc = 0.0
    norm = 0.0
    for i in range(min(oct_in, MAX_OCTAVES)):
        sx = fx_in * freq
        sy = fy_in * freq
        if not (math.isfinite(sx) and math.isfinite(sy)):
            raise ValueError("NON_FINITE_NOISE_COORD")
        acc += value_noise_2d(sx, sy, seed_in + i * 31) * amp
        norm += amp
        amp *= 0.5
        freq *= 2.0
    return max(0.0, min(1.0, acc / norm)) if norm > 0.0 else 0.0


def assert_permissive_spdx(spdx: str) -> str:
    if not isinstance(spdx, str):
        raise ValueError("SPDX_REQUIRED")
    if len(spdx) > MAX_STR_LEN:
        raise ValueError(f"SPDX_TOO_LONG:{len(spdx)}>{MAX_STR_LEN}")
    stripped = _clean_text(spdx, "").strip()
    if not stripped:
        raise ValueError("SPDX_REQUIRED")
    stripped_tokens = [
        t for t in _SPDX_SPLIT_RE.split(stripped.upper()) if t and t not in _SPDX_KEYWORDS
    ]
    if not stripped_tokens:
        raise ValueError("SPDX_REQUIRED")
    spaced = _clean_text(spdx, " ").strip()
    spaced_tokens = [
        t for t in _SPDX_SPLIT_RE.split(spaced.upper()) if t and t not in _SPDX_KEYWORDS
    ]
    for tok in stripped_tokens + spaced_tokens:
        if _is_blocked_spdx_token(tok):
            raise ValueError(f"SPDX_BLOCKED:{tok[:64]}")
    for variant in (stripped, spaced):
        collapsed = _COLLAPSE_SEP_RE.sub("-", variant.upper())
        for phrase in _MULTI_WORD_BLOCKED_SPDX:
            if phrase in collapsed:
                raise ValueError(f"SPDX_BLOCKED:{phrase}")
    return stripped


def bake_pbr_orm_tile(
    size: int = 16,
    seed: int = 1337,
    metallic: float = 0.0,
    spdx_license: str = "CC0-1.0",
) -> dict[str, Any]:
    """Bake a deterministic linear ORM (AO=R, Roughness=G, Metallic=B) tile and SHA-256 digest."""
    clean_spdx = assert_permissive_spdx(spdx_license)
    size_in = _as_exact_int(size)
    if size_in is None or size_in < 1:
        raise ValueError(f"INVALID_TILE_SIZE:{_short_repr(size)}")
    seed_in = _as_exact_int(seed)
    if seed_in is None:
        raise ValueError(f"INVALID_SEED:{_short_repr(seed)}")
    metallic_in = _as_finite_float(metallic)
    if metallic_in is None:
        raise ValueError(f"INVALID_METALLIC:{_short_repr(metallic)}")

    dim = max(MIN_TILE_SIZE, min(size_in, MAX_TILE_SIZE))
    m_byte = max(0, min(255, int(round(max(0.0, min(1.0, metallic_in)) * 255.0))))
    raw = bytearray()
    for y in range(dim):
        for x in range(dim):
            h = fbm_2d(x / dim * 4.0, y / dim * 4.0, seed_in, octaves=4)
            ao_byte = max(0, min(255, int(round((0.65 + 0.35 * h) * 255.0))))
            rough = max(MIN_PERCEPTUAL_ROUGHNESS, min(1.0, 0.25 + 0.70 * (1.0 - h)))
            r_byte = max(0, min(255, int(round(rough * 255.0))))
            raw.extend((ao_byte, r_byte, m_byte))
    digest = hashlib.sha256(bytes(raw)).hexdigest()
    return {
        "colorspace": "NoColorSpace",
        "size": dim,
        "seed": seed_in,
        "spdx_license": clean_spdx,
        "channel_layout": "ORM",
        "min_perceptual_roughness": MIN_PERCEPTUAL_ROUGHNESS,
        "byte_length": len(raw),
        "sha256": digest,
    }


def compile_gles32_uniform_preset(cfg: Mapping[str, Any]) -> dict[str, Any]:
    """Compile a GLES 3.2 FP16-safe uniform preset for the 12-primitive pipeline."""
    if not isinstance(cfg, Mapping):
        raise ValueError("INVALID_CONFIG")
    if len(cfg) > MAX_CFG_KEYS:
        raise ValueError(f"CONFIG_TOO_LARGE:{len(cfg)}>{MAX_CFG_KEYS}")

    raw_spdx = cfg["spdx_license"] if "spdx_license" in cfg else "MIT"
    assert_permissive_spdx(raw_spdx)

    raw_pulse = cfg.get("bloom_pulse_hz", 0.0)
    pulse_hz = _as_finite_float(raw_pulse)
    if pulse_hz is None or pulse_hz < 0.0:
        raise ValueError(f"INVALID_BLOOM_PULSE_HZ:{_short_repr(raw_pulse)}")
    if pulse_hz > MAX_WCAG_BLOOM_HZ:
        raise ValueError(f"WCAG_BLOOM_FLASH_EXCEEDED:{pulse_hz}")

    raw_tone_mapper = cfg["tone_mapper"] if "tone_mapper" in cfg else "AgX"
    if (
        not isinstance(raw_tone_mapper, str)
        or len(raw_tone_mapper) > MAX_STR_LEN
        or raw_tone_mapper not in SUPPORTED_TONE_MAPPERS
    ):
        raise ValueError(f"UNSUPPORTED_TONE_MAPPER:{_short_repr(raw_tone_mapper)}")

    return {
        "shader_version": "#version 320 es",
        "mediump_flt_max": MEDIUMP_FLT_MAX,
        "min_perceptual_roughness": MIN_PERCEPTUAL_ROUGHNESS,
        "smith_guard": SMITH_GUARD,
        "bloom_pulse_hz": 0.0 if pulse_hz == 0.0 else round(pulse_hz, 3),
        "planar_reflections_cap": 1,
        "planar_res_scale": 0.5,
        "fog_mode": "analytical_height_exp_fog",
        "tone_mapper": raw_tone_mapper,
        "agx_ev_range": [-12.47393, 4.026069] if raw_tone_mapper == "AgX" else None,
        "primitives_count": len(PBR_PRIMITIVES),
    }
