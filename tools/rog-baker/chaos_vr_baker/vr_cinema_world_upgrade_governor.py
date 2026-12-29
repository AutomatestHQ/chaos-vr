# SPDX-License-Identifier: MIT
"""10-Stage Progressive Cinema-Grade VR World Upgrade Compiler & Frame-Budget Governor.

Aligns with ADR-002 & ADR-004 (stereo disparity <= 1.5 deg), ADR-012 (CardoO 40 mm CA
pre-warp), and ADR-014 (WCAG 2.3.1 flash clamp; ADR-014 specifies < 3 flashes per rolling
1.0 s window, enforced here at <= 3.0 Hz).
"""
from __future__ import annotations

import hashlib
import json
import math
import re
import unicodedata
from dataclasses import dataclass
from typing import Any

PIPELINE_STAGES: tuple[str, ...] = (
    "01_noise_displacement",
    "02_procedural_modeling",
    "03_instanced_foliage",
    "04_pbr_materials",
    "05_shadow_mapping",
    "06_water_shader",
    "07_volumetric_lighting",
    "08_atmospheric_particles",
    "09_post_processing_bloom",
    "10_aces_filmic_grade",
)

OPTIONAL_CLAMPABLE_STAGES: frozenset[str] = frozenset({
    "07_volumetric_lighting",
    "08_atmospheric_particles",
    "09_post_processing_bloom",
})

BANNED_EYE_DIVERGENT_FX: tuple[str, ...] = (
    "independent_eye_auto_exposure",
    "monocular_ssr_water_uv",
    "uncoupled_eye_bloom",
)

_INT_STAGE_COUNTERS: tuple[str, ...] = (
    "tris_per_eye",
    "draw_calls_per_eye",
    "alive_particles",
    "shader_instructions",
    "vram_mib",
)

_BLOCKED_SPDX_PREFIXES: tuple[str, ...] = (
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
)
_SPDX_KEYWORDS: frozenset[str] = frozenset({"AND", "OR", "WITH"})
_SPDX_SPLIT_RE = re.compile(r"""[()\[\]{}\s,;/+:|&="\\']+""")
_UNICODE_DASH_RE = re.compile(r"[\u2010-\u2015\u2212]")

MAX_STEREO_DISPARITY_DEG = 1.5
# ADR-014 specifies < 3 flashes per rolling 1.0 s window; governor enforces <= 3.0 Hz.
MAX_WCAG_FLASH_HZ = 3.0
MAX_SIMPLIFY_ERROR = 0.001
MAX_DISPLACEMENT_M = 250.0
MAX_ASSETS = 256
MAX_STAGES = 64
MAX_SCENE_KEYS = 64
MAX_ASSET_KEYS = 64
MAX_STAGE_KEYS = 64
MAX_STR_LEN = 512


@dataclass(frozen=True)
class DeviceBudgetProfile:
    name: str
    max_frame_ms: float
    max_tris_per_eye: int
    max_draw_calls_per_eye: int
    max_alive_particles: int
    max_shader_instructions: int
    max_vram_mib: int
    cardoo_ca_prewarp_mm: int
    graceful_stage_clamp: bool


DEVICE_PROFILES: dict[str, DeviceBudgetProfile] = {
    "mobile_cardoo_60hz": DeviceBudgetProfile(
        name="mobile_cardoo_60hz",
        max_frame_ms=16.67,
        max_tris_per_eye=45_000,
        max_draw_calls_per_eye=60,
        max_alive_particles=512,
        max_shader_instructions=192,
        max_vram_mib=1_024,
        cardoo_ca_prewarp_mm=40,
        graceful_stage_clamp=True,
    ),
    "rog_pcvr_90hz": DeviceBudgetProfile(
        name="rog_pcvr_90hz",
        max_frame_ms=11.11,
        max_tris_per_eye=250_000,
        max_draw_calls_per_eye=240,
        max_alive_particles=2_048,
        max_shader_instructions=512,
        max_vram_mib=4_740,
        cardoo_ca_prewarp_mm=0,
        graceful_stage_clamp=False,
    ),
}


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


def _as_nonneg_int(value: Any) -> int | None:
    if type(value) is not int or value < 0:
        return None
    return value


def _fmt_int(value: int) -> str:
    if value.bit_length() > 14_000:
        return f"<int:{value.bit_length()}bits>"
    return str(value)


def _short_repr(value: Any, limit: int = 32) -> str:
    if type(value) is int:
        text = _fmt_int(value)
    elif isinstance(value, (float, bool, str)) or value is None:
        text = repr(value) if isinstance(value, str) else str(value)
    else:
        text = type(value).__name__
    return text if len(text) <= limit else f"{text[:limit]}..."


def _is_blocked_spdx_token(tok: str) -> bool:
    if any(tok.startswith(prefix) for prefix in _BLOCKED_SPDX_PREFIXES):
        return True
    parts = [p for p in tok.split("-") if p]
    return any(sub in parts for sub in _BLOCKED_SPDX_SUBSTRINGS) or any(
        sub in tok for sub in _BLOCKED_SPDX_SUBSTRINGS
    )


def validate_stereo_and_comfort_invariants(scene: dict[str, Any]) -> dict[str, Any]:
    """Validate stereo-locked post-FX, ADR-002/ADR-004 disparity, horizon roll, and ADR-014 WCAG 2.3.1 (< 3/s) flash invariants."""
    if not isinstance(scene, dict):
        return {
            "ok": False,
            "errors": ["invalid_scene_config"],
            "beam_flash_hz": None,
            "stereo_disparity_deg": None,
            "horizon_roll_deg": None,
        }
    if len(scene) > MAX_SCENE_KEYS:
        return {
            "ok": False,
            "errors": [f"scene_config_too_large:{len(scene)}>{MAX_SCENE_KEYS}"],
            "beam_flash_hz": None,
            "stereo_disparity_deg": None,
            "horizon_roll_deg": None,
        }

    errors: list[str] = []

    for flag in BANNED_EYE_DIVERGENT_FX:
        raw_flag = scene.get(flag, False)
        if not isinstance(raw_flag, bool):
            errors.append(f"invalid_stereo_flag:{flag}")
        elif raw_flag:
            errors.append(f"eye_divergent_fx:{flag}")

    disparity = _as_finite_float(scene.get("stereo_disparity_deg", 0.0))
    if disparity is None or disparity < 0.0 or disparity > MAX_STEREO_DISPARITY_DEG:
        errors.append(f"stereo_disparity_exceeded:{disparity}")

    if scene.get("world_space_shoreline_foam_sdf") is not True:
        errors.append("missing_world_space_shoreline_foam_sdf")

    if scene.get("shared_stereo_exposure_buffer") is not True:
        errors.append("missing_shared_stereo_exposure_buffer")

    horizon_roll = _as_finite_float(scene.get("horizon_roll_deg", 0.0))
    if horizon_roll is None or horizon_roll != 0.0:
        errors.append(f"horizon_roll_nonzero:{horizon_roll}")

    beam_rpm = _as_finite_float(scene.get("beam_rpm", 0.0))
    raw_beams = scene.get("beams_per_rev", 1)
    beams_per_rev = raw_beams if type(raw_beams) is int else None
    beam_flash_hz: float | None = None
    if beam_rpm is None or beam_rpm < 0.0 or beams_per_rev is None or beams_per_rev < 1:
        errors.append("invalid_beam_sweep_params")
    else:
        try:
            calc_hz = (beam_rpm / 60.0) * beams_per_rev
        except OverflowError:
            calc_hz = float("inf")
        if not math.isfinite(calc_hz):
            errors.append("invalid_beam_sweep_params")
        else:
            beam_flash_hz = calc_hz
            if beam_flash_hz > MAX_WCAG_FLASH_HZ:
                errors.append(f"wcag_beam_flash_exceeded:{beam_flash_hz:.3f}hz")

    specular_flash_hz = _as_finite_float(scene.get("specular_flash_hz", 0.0))
    if (
        specular_flash_hz is None
        or specular_flash_hz < 0.0
        or specular_flash_hz > MAX_WCAG_FLASH_HZ
    ):
        errors.append(f"wcag_specular_flash_exceeded:{specular_flash_hz}")

    return {
        "ok": not errors,
        "errors": errors,
        "beam_flash_hz": round(beam_flash_hz, 4) if beam_flash_hz is not None else None,
        "stereo_disparity_deg": disparity,
        "horizon_roll_deg": horizon_roll,
    }


def validate_asset_provenance_and_bounds(assets: list[dict[str, Any]]) -> dict[str, Any]:
    """Enforce EXT_meshopt v0, quadric error, FastNoise2 finite bounds, and license firewalls."""
    if not isinstance(assets, (list, tuple)):
        return {"ok": False, "checked": 0, "errors": ["invalid_assets_container"]}
    if len(assets) > MAX_ASSETS:
        return {
            "ok": False,
            "checked": 0,
            "errors": [f"too_many_assets:{len(assets)}>{MAX_ASSETS}"],
        }

    errors: list[str] = []

    for idx, asset in enumerate(assets):
        if not isinstance(asset, dict):
            errors.append(f"invalid_asset_entry:{idx}")
            continue
        if len(asset) > MAX_ASSET_KEYS:
            errors.append(f"asset_too_many_keys:{idx}")
            continue

        raw_aid = asset.get("id", "unknown")
        if not isinstance(raw_aid, str):
            aid = f"idx_{idx}"
            errors.append(f"invalid_asset_id:{aid}")
        elif len(raw_aid) > MAX_STR_LEN:
            aid = f"idx_{idx}"
            errors.append(f"asset_id_too_long:{aid}")
        else:
            aid = _clean_text(raw_aid).strip() or f"idx_{idx}"

        raw_repo = asset.get("source_repo", "")
        repo = ""
        if not isinstance(raw_repo, str):
            errors.append(f"invalid_source_repo:{aid}")
        elif len(raw_repo) > MAX_STR_LEN:
            errors.append(f"source_repo_too_long:{aid}")
        else:
            repo = _clean_text(raw_repo).strip().lower()

        raw_spdx = asset.get("spdx")
        if not isinstance(raw_spdx, str):
            errors.append(f"invalid_spdx:{aid}")
        elif len(raw_spdx) > MAX_STR_LEN:
            errors.append(f"spdx_too_long:{aid}")
        else:
            stripped_spdx = _clean_text(raw_spdx, "").strip().upper()
            stripped_tokens = [
                t for t in _SPDX_SPLIT_RE.split(stripped_spdx) if t and t not in _SPDX_KEYWORDS
            ]
            if not stripped_tokens:
                errors.append(f"invalid_spdx:{aid}")
            else:
                spaced_spdx = _clean_text(raw_spdx, " ").strip().upper()
                spaced_tokens = [
                    t for t in _SPDX_SPLIT_RE.split(spaced_spdx) if t and t not in _SPDX_KEYWORDS
                ]
                seen_blocked: set[str] = set()
                for tok in stripped_tokens + spaced_tokens:
                    if _is_blocked_spdx_token(tok) and tok not in seen_blocked:
                        seen_blocked.add(tok)
                        errors.append(f"blocked_license:{aid}:{tok[:64]}")

        if "mcp-for-blender" in repo or "blender-mcp" in repo:
            errors.append(f"firewalled_gpl_blender_mcp:{aid}")

        bad_mask = "license_mask" in asset and (
            type(asset["license_mask"]) is not int
            or asset["license_mask"] < 0
            or (asset["license_mask"] & 1) != 0
        )
        if "materialmaker.org" in repo or bad_mask:
            errors.append(f"firewalled_cc_by_sa_material:{aid}")

        if "ext_meshopt_compression_version" in asset:
            meshopt_ver = asset["ext_meshopt_compression_version"]
            if type(meshopt_ver) is not int or meshopt_ver != 0:
                errors.append(
                    f"ext_meshopt_version_must_be_0:{aid}:v{_short_repr(meshopt_ver)}"
                )

        if "quadric_error" in asset:
            qerr = _as_finite_float(asset["quadric_error"])
            if qerr is None or qerr < 0.0 or qerr > MAX_SIMPLIFY_ERROR:
                errors.append(f"quadric_error_exceeded:{aid}:{qerr}")

        if "displacement_bounds" in asset:
            bounds = asset["displacement_bounds"]
            if not isinstance(bounds, (list, tuple)) or len(bounds) != 2:
                errors.append(f"invalid_displacement_bounds:{aid}")
            else:
                lo = _as_finite_float(bounds[0])
                hi = _as_finite_float(bounds[1])
                if lo is None or hi is None:
                    errors.append(f"non_finite_noise_displacement:{aid}")
                elif lo > hi or abs(lo) > MAX_DISPLACEMENT_M or abs(hi) > MAX_DISPLACEMENT_M:
                    errors.append(f"displacement_out_of_range:{aid}:[{lo},{hi}]")

    return {"ok": not errors, "checked": len(assets), "errors": errors}


def compile_progressive_vr_world(
    profile_name: str,
    stage_deltas: dict[str, dict[str, Any]],
    scene_config: dict[str, Any],
    assets: list[dict[str, Any]],
) -> dict[str, Any]:
    """Compile a greybox VR blockout through the 10-stage progressive cinema upgrade pipeline."""
    if (
        not isinstance(profile_name, str)
        or len(profile_name) > MAX_STR_LEN
        or profile_name not in DEVICE_PROFILES
    ):
        return {
            "ok": False,
            "profile": (
                profile_name
                if isinstance(profile_name, str) and len(profile_name) <= MAX_STR_LEN
                else None
            ),
            "errors": ["unknown_profile"],
            "compile_sha256": None,
        }
    profile = DEVICE_PROFILES[profile_name]

    if not isinstance(stage_deltas, dict):
        return {
            "ok": False,
            "profile": profile.name,
            "errors": ["invalid_stage_deltas_container"],
            "compile_sha256": None,
        }
    if len(stage_deltas) > MAX_STAGES:
        return {
            "ok": False,
            "profile": profile.name,
            "errors": [f"too_many_stages:{len(stage_deltas)}>{MAX_STAGES}"],
            "compile_sha256": None,
        }

    missing_stages = [s for s in PIPELINE_STAGES if s not in stage_deltas]
    extra_stages = [
        s for s in stage_deltas if not isinstance(s, str) or s not in PIPELINE_STAGES
    ]
    if missing_stages or extra_stages:
        return {
            "ok": False,
            "profile": profile.name,
            "errors": (
                [f"missing_stage:{s}" for s in missing_stages]
                + [f"unknown_stage:{_short_repr(s)}" for s in extra_stages]
            ),
            "compile_sha256": None,
        }

    stereo = validate_stereo_and_comfort_invariants(scene_config)
    prov = validate_asset_provenance_and_bounds(assets)

    totals: dict[str, int | float] = {
        "frame_ms": 0.0,
        "tris_per_eye": 0,
        "draw_calls_per_eye": 0,
        "alive_particles": 0,
        "shader_instructions": 0,
        "vram_mib": 0,
    }
    applied_stages: list[str] = []
    clamped_stages: list[str] = []
    delta_errors: list[str] = []
    budget_errors: list[str] = []

    for stage in PIPELINE_STAGES:
        delta = stage_deltas[stage]
        if not isinstance(delta, dict):
            delta_errors.append(f"invalid_stage_delta:{stage}")
            continue
        if len(delta) > MAX_STAGE_KEYS:
            delta_errors.append(f"stage_delta_too_large:{stage}")
            continue

        stage_ok = True
        frame_ms = _as_finite_float(delta.get("frame_ms", 0.0))
        if frame_ms is None or frame_ms < 0.0:
            delta_errors.append(f"invalid_stage_counter:{stage}:frame_ms")
            stage_ok = False

        parsed_ints: dict[str, int] = {}
        for key in _INT_STAGE_COUNTERS:
            val = _as_nonneg_int(delta.get(key, 0))
            if val is None:
                delta_errors.append(f"invalid_stage_counter:{stage}:{key}")
                stage_ok = False
            else:
                parsed_ints[key] = val

        if not stage_ok or frame_ms is None:
            continue

        cand_frame_ms = float(totals["frame_ms"]) + frame_ms
        if not math.isfinite(cand_frame_ms):
            delta_errors.append(f"invalid_stage_counter:{stage}:frame_ms")
            continue

        candidate: dict[str, int | float] = {
            "frame_ms": cand_frame_ms,
            "tris_per_eye": int(totals["tris_per_eye"]) + parsed_ints["tris_per_eye"],
            "draw_calls_per_eye": (
                int(totals["draw_calls_per_eye"]) + parsed_ints["draw_calls_per_eye"]
            ),
            "alive_particles": int(totals["alive_particles"]) + parsed_ints["alive_particles"],
            "shader_instructions": max(
                int(totals["shader_instructions"]), parsed_ints["shader_instructions"]
            ),
            "vram_mib": int(totals["vram_mib"]) + parsed_ints["vram_mib"],
        }

        over_budget = (
            candidate["frame_ms"] > profile.max_frame_ms
            or candidate["tris_per_eye"] > profile.max_tris_per_eye
            or candidate["draw_calls_per_eye"] > profile.max_draw_calls_per_eye
            or candidate["alive_particles"] > profile.max_alive_particles
            or candidate["shader_instructions"] > profile.max_shader_instructions
            or candidate["vram_mib"] > profile.max_vram_mib
        )

        if over_budget and profile.graceful_stage_clamp and stage in OPTIONAL_CLAMPABLE_STAGES:
            clamped_stages.append(stage)
            continue

        totals = candidate
        applied_stages.append(stage)

    if totals["frame_ms"] > profile.max_frame_ms:
        budget_errors.append(f"frame_ms_exceeded:{totals['frame_ms']:.2f}>{profile.max_frame_ms:.2f}")
    if totals["tris_per_eye"] > profile.max_tris_per_eye:
        budget_errors.append(
            f"tris_per_eye_exceeded:{_fmt_int(totals['tris_per_eye'])}>{profile.max_tris_per_eye}"
        )
    if totals["draw_calls_per_eye"] > profile.max_draw_calls_per_eye:
        budget_errors.append(
            f"draw_calls_exceeded:{_fmt_int(totals['draw_calls_per_eye'])}>{profile.max_draw_calls_per_eye}"
        )
    if totals["alive_particles"] > profile.max_alive_particles:
        budget_errors.append(
            f"particles_exceeded:{_fmt_int(totals['alive_particles'])}>{profile.max_alive_particles}"
        )
    if totals["shader_instructions"] > profile.max_shader_instructions:
        budget_errors.append(
            f"shader_instructions_exceeded:{_fmt_int(totals['shader_instructions'])}>{profile.max_shader_instructions}"
        )
    if totals["vram_mib"] > profile.max_vram_mib:
        budget_errors.append(f"vram_exceeded:{_fmt_int(totals['vram_mib'])}>{profile.max_vram_mib}")

    all_errors = stereo["errors"] + prov["errors"] + delta_errors + budget_errors
    ok = not all_errors
    compile_sha256: str | None = None
    if ok:
        try:
            digest_payload = json.dumps(
                {
                    "profile": profile.name,
                    "cardoo_ca_prewarp_mm": profile.cardoo_ca_prewarp_mm,
                    "applied_stages": applied_stages,
                    "clamped_stages": clamped_stages,
                    "totals": totals,
                    "scene": scene_config,
                    "assets": assets,
                    "stage_deltas": stage_deltas,
                },
                sort_keys=True,
                allow_nan=False,
                separators=(",", ":"),
            )
            compile_sha256 = hashlib.sha256(digest_payload.encode("utf-8")).hexdigest()
        except (TypeError, ValueError, OverflowError, RecursionError):
            all_errors.append("unserializable_compile_payload")
            ok = False
            compile_sha256 = None

    totals_out = {
        k: (round(v, 4) if math.isfinite(v) else None) if isinstance(v, float) else v
        for k, v in totals.items()
    }
    return {
        "ok": ok,
        "profile": profile.name,
        "cardoo_ca_prewarp_mm": profile.cardoo_ca_prewarp_mm,
        "applied_stages": applied_stages,
        "clamped_stages": clamped_stages,
        "totals": totals_out,
        "stereo": stereo,
        "provenance": prov,
        "errors": all_errors,
        "compile_sha256": compile_sha256,
    }
