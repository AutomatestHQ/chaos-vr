# SPDX-License-Identifier: MIT
"""120 Hz ATW-safe spatial gaze BorderBeam baker (Voxel Emerald)."""

from __future__ import annotations

from collections.abc import Sequence
import math
import re
import unicodedata

HZ = 120.0
MAX_DEG = 0.8
MAX_VRAM = 4740
PALETTE: dict[str, str] = {
    "emerald_dark": "#3C8527",
    "emerald_bright": "#4ADE32",
}
BLOCKED: tuple[str, ...] = (
    "libraries.dev-model-1.8",
    "bencho-pro",
    "cuelume",
    "david feldman",
    "charles-unslop",
    "paper-shaders",
    "cc-by",
    "noassertion",
    "unverified",
    "proprietary",
    "fal.ai",
    "mfxl",
    "moodrecognition",
    "allrightsreserved",
)

_NON_ALNUM_RE = re.compile(r"[^a-z0-9]+")
_NON_LGPL_COPYLEFT_RE = re.compile(r"(?:agpl|sspl|gpl)")
_STANDALONE_LGPL_RE = re.compile(r"(?<![a-z])lgpl(?=$|[^a-z]|v[0-9])")


def _is_strict_int(value: object) -> bool:
    return isinstance(value, int) and not isinstance(value, bool)


def _is_finite_real(value: object) -> bool:
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        return False
    try:
        return math.isfinite(float(value))
    except OverflowError:
        return False


def _has_control_chars(text: str) -> bool:
    return any(unicodedata.category(ch)[0] == "C" for ch in text)


def _deaccent_lower(text: str) -> str:
    nfkd = unicodedata.normalize("NFKD", text)
    return "".join(ch for ch in nfkd if not unicodedata.combining(ch)).lower()


def _fold_token(text: str) -> str:
    return _NON_ALNUM_RE.sub("", _deaccent_lower(text))


_BLOCKED_FOLDED: tuple[str, ...] = tuple(_fold_token(token) for token in BLOCKED)


def assert_spdx(lic: str) -> None:
    """Validate SPDX license string against firewalled and copyleft tokens."""
    if not isinstance(lic, str) or not lic.strip() or _has_control_chars(lic):
        raise ValueError(f"blocked:{lic!r}")
    deaccented = _deaccent_lower(lic)
    folded = _NON_ALNUM_RE.sub("", deaccented)
    if not folded:
        raise ValueError(f"blocked:{lic!r}")
    for blocked in _BLOCKED_FOLDED:
        if blocked in folded:
            raise ValueError(f"blocked:{lic}")
    without_lgpl = _NON_ALNUM_RE.sub("", _STANDALONE_LGPL_RE.sub("", deaccented))
    if _NON_LGPL_COPYLEFT_RE.search(without_lgpl):
        raise ValueError(f"blocked:{lic}")


def clamp_deg(deg: float, reduced_motion: bool = False) -> float:
    """Clamp vestibular gaze displacement angle within [-MAX_DEG, MAX_DEG]."""
    if not isinstance(reduced_motion, bool):
        raise ValueError("reduced_motion must be a bool")
    if not _is_finite_real(deg):
        raise ValueError("deg must be a finite real number")
    if reduced_motion:
        return 0.0
    clamped = round(max(-MAX_DEG, min(MAX_DEG, float(deg))), 6)
    return 0.0 if clamped == 0.0 else clamped


def goertzel_ring(
    x: Sequence[float],
    sr: float = 16000.0,
    f: float = 200.0,
) -> float:
    """Compute normalized Goertzel magnitude at frequency f for VoiceRing."""
    if isinstance(x, (str, bytes, bytearray)) or not isinstance(x, Sequence):
        raise ValueError("x must be a sequence of finite numeric samples")
    if not _is_finite_real(sr) or float(sr) <= 0.0:
        raise ValueError("sr must be a positive finite real number")
    sr_f = float(sr)
    if not _is_finite_real(f) or float(f) < 0.0 or float(f) > (sr_f / 2.0):
        raise ValueError("f must be finite and within [0, sr/2]")
    f_f = float(f)
    if not x:
        return 0.0
    samples: list[float] = []
    max_abs = 0.0
    for v in x:
        if not _is_finite_real(v):
            raise ValueError("x samples must be finite real numbers")
        fv = float(v)
        samples.append(fv)
        av = abs(fv)
        if av > max_abs:
            max_abs = av
    if max_abs == 0.0:
        return 0.0
    n = len(samples)
    c = 2.0 * math.cos(2.0 * math.pi * int(0.5 + n * (f_f / sr_f)) / n)
    s1 = 0.0
    s2 = 0.0
    for fv in samples:
        s1, s2 = (fv / max_abs) + c * s1 - s2, s1
    power = max(0.0, s1 * s1 + s2 * s2 - c * s1 * s2)
    if not math.isfinite(power):
        return 1.0
    mag = math.sqrt(power) * (max_abs / n)
    if not math.isfinite(mag):
        return 1.0
    return round(min(1.0, mag), 6)


def bake_frame(
    idx: int,
    deg: float,
    x: Sequence[float],
    vram_mib: int = 4096,
    reduced_motion: bool = False,
    lic: str = "MIT",
) -> dict[str, object]:
    """Bake a single 120 Hz ATW-safe spatial gaze BorderBeam descriptor."""
    assert_spdx(lic)
    if not _is_strict_int(idx) or idx < 0:
        raise ValueError("idx must be a non-negative integer")
    if not _is_strict_int(vram_mib) or vram_mib < 0:
        raise ValueError("vram_mib must be a non-negative integer")
    if vram_mib > MAX_VRAM:
        raise ValueError(f"vram>{MAX_VRAM}")
    wave_deg = clamp_deg(deg, reduced_motion)
    voice = goertzel_ring(x)
    return {
        "hz": HZ,
        "atw_safe": True,
        "phase": round((idx % 240) / 240.0, 6),
        "wave_deg": wave_deg,
        "voice": voice,
        "vram_mib": vram_mib,
        "palette": dict(PALETTE),
    }
