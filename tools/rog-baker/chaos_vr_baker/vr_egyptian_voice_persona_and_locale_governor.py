# SPDX-License-Identifier: MIT
"""Clean-room Egyptian voice persona and locale governor for Chaos VR (ADR-VSR-CVR-009)."""

from __future__ import annotations

import math
import unicodedata

SUPPORTED_VR_LOCALES = frozenset({"arz", "avl", "ar-eg", "en-us"})
MAX_BAKE_VRAM_MIB = 4740
ALLOWED_SAMPLE_RATES_HZ = frozenset({24000, 48000})
ALLOWED_REFRESH_HZ = frozenset({72, 90, 120})
MAX_AUDIO_DBA = 82.0
MAX_AUDIO_DBTP = -1.5
MAX_WCAG_PULSE_HZ = 3.0
VOXEL_EMERALD_PALETTE = frozenset({"#3C8527", "#4ADE32"})

_MIN_CHUNK_DURATION_MS = 10.0
_MAX_CHUNK_DURATION_MS = 250.0


def _is_strict_int(value: object) -> bool:
    return isinstance(value, int) and not isinstance(value, bool)


def _is_finite_real(value: object) -> bool:
    return isinstance(value, (int, float)) and not isinstance(value, bool) and math.isfinite(value)


def _is_harakat_or_combining(ch: str) -> bool:
    code = ord(ch)
    return (
        (0x064B <= code <= 0x065F)
        or code in (0x0640, 0x0670, 0x200C, 0x200D)
        or unicodedata.combining(ch) != 0
    )


def normalize_vr_locale(locale: str) -> str:
    """Normalize a locale tag while preserving Egyptian arz and Bedawi avl."""
    if not isinstance(locale, str):
        raise ValueError("locale must be a string")
    cleaned = locale.strip().lower().replace("_", "-")
    if cleaned == "ar-eg":
        return "arz"
    return cleaned


def is_vr_locale_supported(locale: str) -> bool:
    """Return True if the normalized locale is supported by Chaos VR."""
    if not isinstance(locale, str):
        return False
    return normalize_vr_locale(locale) in SUPPORTED_VR_LOCALES


def validate_spatial_persona_budget(
    peak_vram_mib: int,
    sample_rate_hz: int,
    *,
    active_tts_instances: int = 1,
) -> bool:
    """Validate single-instance VRAM, sample rate, and active TTS instance fence."""
    if not (
        _is_strict_int(peak_vram_mib)
        and _is_strict_int(sample_rate_hz)
        and _is_strict_int(active_tts_instances)
    ):
        return False
    if peak_vram_mib < 0 or peak_vram_mib > MAX_BAKE_VRAM_MIB:
        return False
    if sample_rate_hz not in ALLOWED_SAMPLE_RATES_HZ:
        return False
    if active_tts_instances != 1:
        return False
    return True


def requires_harakat_safe_split(locale: str) -> bool:
    """Return True for Arabic locales requiring harakat-safe grapheme chunking."""
    return normalize_vr_locale(locale) in {"arz", "avl"}


def persona_tag(persona_id: str, locale: str) -> str:
    """Build a canonical persona:locale identifier."""
    if not isinstance(persona_id, str):
        raise ValueError("persona_id must be a string")
    clean_id = persona_id.strip()
    if not clean_id:
        raise ValueError("persona_id must not be empty")
    norm = normalize_vr_locale(locale)
    if norm not in SUPPORTED_VR_LOCALES:
        raise ValueError(f"unsupported or collapsed locale: {locale!r}")
    return f"{clean_id}:{norm}"


def split_harakat_safe(text: str, max_chars: int) -> list[str]:
    """Split text without ever separating a base character from following harakat/combining marks."""
    if not isinstance(text, str):
        raise ValueError("text must be a string")
    if not _is_strict_int(max_chars) or max_chars <= 0:
        raise ValueError("max_chars must be a positive integer (not bool)")
    if not text:
        return []

    clusters: list[str] = []
    for ch in text:
        if clusters and _is_harakat_or_combining(ch):
            clusters[-1] += ch
        else:
            clusters.append(ch)

    chunks: list[str] = []
    current = ""
    for cluster in clusters:
        if not current:
            current = cluster
        elif len(current) + len(cluster) <= max_chars:
            current += cluster
        else:
            chunks.append(current)
            current = cluster
    if current:
        chunks.append(current)
    return chunks


def evaluate_spatial_voice_persona_frame(
    *,
    locale: str,
    peak_vram_mib: int,
    sample_rate_hz: int,
    refresh_hz: int,
    chunk_duration_ms: float,
    audio_dba: float,
    audio_dbtp: float,
    pulse_hz: float,
    coppa_egress_bytes: int = 0,
    accent_hex: str = "#3C8527",
    active_tts_instances: int = 1,
) -> dict[str, object]:
    """Evaluate a spatial voice persona frame against ADR-VSR-CVR-009 invariants."""
    violations: list[str] = []
    normalized = ""

    if not isinstance(locale, str):
        violations.append("locale_invalid_type")
    else:
        normalized = normalize_vr_locale(locale)
        if normalized == "ar":
            violations.append("msa_locale_collapse_forbidden:ar")
        elif normalized not in SUPPORTED_VR_LOCALES:
            violations.append(f"unsupported_vr_locale:{normalized}")

    if not _is_strict_int(peak_vram_mib) or peak_vram_mib < 0 or peak_vram_mib > MAX_BAKE_VRAM_MIB:
        violations.append(f"peak_vram_mib_out_of_budget:{peak_vram_mib}")

    if not _is_strict_int(active_tts_instances) or active_tts_instances != 1:
        violations.append(f"active_tts_instances_invalid:{active_tts_instances}")

    if not _is_strict_int(sample_rate_hz) or sample_rate_hz not in ALLOWED_SAMPLE_RATES_HZ:
        violations.append(f"unsupported_sample_rate_hz:{sample_rate_hz}")

    if not _is_strict_int(refresh_hz) or refresh_hz not in ALLOWED_REFRESH_HZ:
        violations.append(f"unsupported_refresh_hz:{refresh_hz}")

    if (
        not _is_finite_real(chunk_duration_ms)
        or float(chunk_duration_ms) < _MIN_CHUNK_DURATION_MS
        or float(chunk_duration_ms) > _MAX_CHUNK_DURATION_MS
    ):
        violations.append(f"chunk_duration_ms_out_of_range:{chunk_duration_ms}")

    if not _is_finite_real(audio_dba) or float(audio_dba) < 0.0 or float(audio_dba) > MAX_AUDIO_DBA:
        violations.append(f"audio_dba_out_of_range:{audio_dba}")

    if not _is_finite_real(audio_dbtp) or float(audio_dbtp) > MAX_AUDIO_DBTP:
        violations.append(f"audio_dbtp_exceeded:{audio_dbtp}")

    if not _is_finite_real(pulse_hz) or float(pulse_hz) < 0.0 or float(pulse_hz) > MAX_WCAG_PULSE_HZ:
        violations.append(f"pulse_hz_out_of_range:{pulse_hz}")

    if not _is_strict_int(coppa_egress_bytes) or coppa_egress_bytes != 0:
        violations.append(f"coppa_egress_nonzero:{coppa_egress_bytes}")

    if not isinstance(accent_hex, str) or accent_hex.upper() not in VOXEL_EMERALD_PALETTE:
        violations.append(f"invalid_accent_hex:{accent_hex}")

    return {
        "ok": not violations,
        "normalized_locale": normalized,
        "violations": tuple(violations),
    }
