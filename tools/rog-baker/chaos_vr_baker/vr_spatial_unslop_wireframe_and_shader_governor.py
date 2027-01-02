# SPDX-License-Identifier: MIT
"""Quest 3 spatial vr_spatial anti-slop wireframe and shader governor."""

from __future__ import annotations

from collections.abc import Mapping, Sequence
from dataclasses import dataclass
import hashlib
import json
import math
import re
import unicodedata

try:
    from .vr_spatial_design_md_compiler import _FORBIDDEN_RGB_TUPLES
except ImportError:
    from vr_spatial_design_md_compiler import _FORBIDDEN_RGB_TUPLES  # type: ignore[no-redef]

ALLOWED_REFRESH_HZ = (72, 90, 120)
VERGENCE_MIN_M = 0.45
VERGENCE_MAX_M = 2.50
MAX_DISPARITY_DEG = 1.5
MAX_STAGE1_CHROMA = 0.008
MAX_EMISSIVE_PULSE_HZ = 3.0
MAX_ROG_VRAM_MIB = 4740
VOXEL_EMERALD_ALLOWLIST = ("#3c8527", "#4ade32")
BANNED_SHADERS = ("glassmorphism_2d", "backdrop_blur", "purple_glow_billboard")
BANNED_HEXES = ("#7c3aed", "#9333ea", "#6d28d9")
LEGACY_HEX = bytes((0x00, 0x55, 0x96)).hex()
TRAIT_AXES = ("depth", "material", "affordance", "motion")

_STRICT_HEX6_RE = re.compile(r"\A#[0-9A-Fa-f]{6}\Z")
_NON_ALNUM_RE = re.compile(r"[^a-z0-9]+")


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


def _fold_alnum(text: str) -> str:
    nfkd = unicodedata.normalize("NFKD", text)
    ascii_ish = "".join(ch for ch in nfkd if not unicodedata.combining(ch))
    return _NON_ALNUM_RE.sub("", ascii_ish.lower())


_BANNED_SHADERS_FOLDED: dict[str, str] = {
    _fold_alnum(shader): shader for shader in BANNED_SHADERS
}


@dataclass(frozen=True)
class VrSpatialSceneSpec:
    refresh_hz: int
    panel_distance_m: float
    binocular_disparity_deg: float
    stage1_oklch_chroma: float
    shader_tags: Sequence[str]
    colors_used: Sequence[str]
    emissive_pulse_hz: float
    rog_vram_mib: int
    coppa_egress_bytes: int = 0


def evaluate_vr_spatial_scene(spec: VrSpatialSceneSpec) -> tuple[bool, list[str]]:
    """Validate Quest 3 spatial scene against comfort, shader, and palette rules."""
    if not isinstance(spec, VrSpatialSceneSpec):
        raise ValueError(f"spec must be a VrSpatialSceneSpec, got {type(spec).__name__}")
    errors: list[str] = []

    if not _is_strict_int(spec.refresh_hz) or spec.refresh_hz not in ALLOWED_REFRESH_HZ:
        errors.append(f"invalid_refresh_hz:{spec.refresh_hz}")

    if not _is_finite_real(spec.panel_distance_m):
        errors.append(f"vergence_out_of_comfort_zone:{spec.panel_distance_m!r}")
    else:
        dist = float(spec.panel_distance_m)
        if not (VERGENCE_MIN_M <= dist <= VERGENCE_MAX_M):
            errors.append(f"vergence_out_of_comfort_zone:{dist:.2f}")

    if (
        not _is_finite_real(spec.binocular_disparity_deg)
        or float(spec.binocular_disparity_deg) < 0.0
        or float(spec.binocular_disparity_deg) > MAX_DISPARITY_DEG
    ):
        errors.append(f"disparity_exceeds_{MAX_DISPARITY_DEG}")

    if (
        not _is_finite_real(spec.stage1_oklch_chroma)
        or float(spec.stage1_oklch_chroma) < 0.0
        or float(spec.stage1_oklch_chroma) > MAX_STAGE1_CHROMA
    ):
        errors.append("stage1_chroma_exceeded")

    if isinstance(spec.shader_tags, (str, bytes, bytearray)) or not isinstance(
        spec.shader_tags, Sequence
    ):
        errors.append("invalid_shader_tags")
    else:
        for tag in spec.shader_tags:
            if not isinstance(tag, str) or not tag.strip() or _has_control_chars(tag):
                errors.append("invalid_shader_tag")
                continue
            low = tag.lower()
            if low in BANNED_SHADERS:
                errors.append(f"banned_shader:{low}")
            else:
                folded = _fold_alnum(tag)
                canonical = _BANNED_SHADERS_FOLDED.get(folded)
                if canonical is not None:
                    errors.append(f"banned_shader:{canonical}")

    if isinstance(spec.colors_used, (str, bytes, bytearray)) or not isinstance(
        spec.colors_used, Sequence
    ):
        errors.append("invalid_colors_used")
    else:
        for color in spec.colors_used:
            if (
                not isinstance(color, str)
                or _has_control_chars(color)
                or not _STRICT_HEX6_RE.match(color)
            ):
                errors.append("invalid_hex_color")
                continue
            low = color.lower()
            if low in BANNED_HEXES:
                errors.append(f"purple_billboard_slop:{low}")
            if low[1:] == LEGACY_HEX:
                errors.append("banned_legacy_blue_hex")
            else:
                rgb = (int(low[1:3], 16), int(low[3:5], 16), int(low[5:7], 16))
                if rgb in _FORBIDDEN_RGB_TUPLES:
                    errors.append("banned_legacy_palette_hex")

    if not _is_finite_real(spec.emissive_pulse_hz):
        errors.append(f"wcag_231_pulse_exceeded:{spec.emissive_pulse_hz!r}")
    else:
        pulse = float(spec.emissive_pulse_hz)
        if pulse < 0.0 or pulse > MAX_EMISSIVE_PULSE_HZ:
            errors.append(f"wcag_231_pulse_exceeded:{pulse:.2f}")

    if (
        not _is_strict_int(spec.rog_vram_mib)
        or spec.rog_vram_mib < 0
        or spec.rog_vram_mib > MAX_ROG_VRAM_MIB
    ):
        errors.append(f"vram_budget_exceeded:{spec.rog_vram_mib}")

    if not _is_strict_int(spec.coppa_egress_bytes) or spec.coppa_egress_bytes != 0:
        errors.append(f"coppa_egress_nonzero:{spec.coppa_egress_bytes}")

    return (not errors, errors)


def is_voxel_emerald_affordance(hex_color: str) -> bool:
    """Return True iff hex_color is a strict Voxel Emerald affordance hex."""
    if (
        not isinstance(hex_color, str)
        or _has_control_chars(hex_color)
        or not _STRICT_HEX6_RE.match(hex_color)
    ):
        return False
    return hex_color.lower() in VOXEL_EMERALD_ALLOWLIST


def run_spatial_tray_tournament(
    candidates: Sequence[Mapping[str, object]],
) -> dict[str, object]:
    """Score and recombine N=10 spatial tray candidates deterministically."""
    if isinstance(candidates, (str, bytes, bytearray)) or not isinstance(
        candidates, Sequence
    ):
        raise ValueError("candidates must be a sequence of 10 mappings")
    if len(candidates) != 10:
        raise ValueError(f"Expected 10 spatial tray candidates, got {len(candidates)}")

    validated: list[Mapping[str, object]] = []
    for idx, cand in enumerate(candidates):
        if not isinstance(cand, Mapping):
            raise ValueError(f"candidate[{idx}] must be a mapping")
        cid = cand.get("id")
        if not isinstance(cid, str) or not cid.strip() or _has_control_chars(cid):
            raise ValueError(f"candidate[{idx}].id must be a non-empty string")
        score = cand.get("score")
        if not _is_finite_real(score):
            raise ValueError(f"candidate[{idx}].score must be a finite real number")
        raw_traits = cand.get("traits", {})
        if not isinstance(raw_traits, Mapping):
            raise ValueError(f"candidate[{idx}].traits must be a mapping")
        validated.append(cand)

    ranked = sorted(
        validated,
        key=lambda c: (-float(c["score"]), str(c["id"])),  # type: ignore[arg-type]
    )
    traits: dict[str, object] = {}
    for idx, axis in enumerate(TRAIT_AXES):
        src = ranked[idx % len(ranked)].get("traits", {})
        traits[axis] = (
            src.get(axis, f"default_{axis}")
            if isinstance(src, Mapping)
            else f"default_{axis}"
        )

    try:
        canonical = json.dumps(
            {axis: traits[axis] for axis in TRAIT_AXES},
            sort_keys=True,
            separators=(",", ":"),
            ensure_ascii=True,
            allow_nan=False,
        )
    except (TypeError, ValueError) as exc:
        raise ValueError("candidate traits must contain finite JSON-serializable values") from exc
    digest = hashlib.sha256(canonical.encode("utf-8")).hexdigest()
    return {
        "n": 10,
        "winner_id": ranked[0]["id"],
        "traits": traits,
        "receipt_sha256": digest,
    }
