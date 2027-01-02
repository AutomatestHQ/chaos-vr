# SPDX-License-Identifier: MIT
"""Clean-room 3DGS VR avatar VOR, stereo comfort, VRAM, and SPDX gate (Issue #187 FGS-CVR-E1)."""

from __future__ import annotations

from dataclasses import dataclass
from pathlib import Path
import re
import sys
from typing import Any

_BAKER_DIR = Path(__file__).resolve().parent / "rog-baker"
if str(_BAKER_DIR) not in sys.path:
    sys.path.insert(0, str(_BAKER_DIR))

from chaos_vr_baker._cvr4_hardening import (  # noqa: E402
    QUEST3_REFRESH_BUDGET_MS,
    ROG_MAX_VRAM_MIB,
    assert_spdx_permissive,
    deaccent_lower,
    decode_escapes_fixed_point,
    fold_alnum,
    has_control_chars,
    is_finite_real,
    is_strict_int,
    parse_glb_json_chunk,
    require_bool,
    require_bounded_int,
    require_clean_str,
    require_finite_real,
)

MIN_DEPTH_M: float = 0.85
MAX_DEPTH_M: float = 2.50
MAX_DISPARITY_DEG: float = 1.50
MAX_SKULL_WIDTH_DRIFT_PCT: float = 0.25
MAX_VOR_GAZE_ERROR_DEG: float = 0.50
REQUIRED_CFR_FPS: float = 60.0
TARGET_LUFS: float = -14.0
LUFS_TOLERANCE: float = 0.2
MAX_SPL_DBA: float = 82.0
MAX_TRUE_PEAK_DBTP: float = -1.0
MAX_TORCH_VRAM_MIB: int = 491
REQUIRED_A2F_VRAM_MIB: int = 0
EYEGLASSES_IOR_TARGET: float = 1.52
EYEGLASSES_IOR_TOLERANCE: float = 1e-3
MIN_ORAL_SOCKET_DEPTH_MM: float = 24.0
MAX_ORAL_SOCKET_DEPTH_MM: float = 28.0
_ALLOWED_REFRESH_HZ: frozenset[int] = frozenset(QUEST3_REFRESH_BUDGET_MS.keys())

# 23-target SPDX & non-commercial avatar firewall (ADR-FGS-001..006).
FGS_BLOCKED_COMPONENTS: tuple[str, ...] = (
    "LAM",
    "Classic FLAME",
    "INRIA diff-gaussian-rasterization",
    "GaussianAvatars",
    "SplattingAvatar",
    "Audio2Emotion-v2.2",
    "NGC NIM",
    "VOCASET",
    "BIWI",
    "InsightFace",
    "LivePortrait",
    "Ditto",
    "MuseTalk",
    "FLAME-2020",
    "SMPL-X",
    "Wav2Lip",
    "SadTalker",
    "EMOCA",
    "MICA",
    "DECA",
    "Basel-Face-Model",
    "FaceWarehouse",
    "Audio2Face-v3.0-GPU",
)

def _sep_word_re(word: str) -> re.Pattern[str]:
    letters = r"[\s._-]*".join(re.escape(ch) for ch in word)
    return re.compile(rf"(?<![a-z0-9]){letters}(?![a-z0-9])")


_SHORT_BOUNDARY_PATTERNS: tuple[tuple[str, re.Pattern[str]], ...] = tuple(
    (name, _sep_word_re(fold_alnum(name)))
    for name in FGS_BLOCKED_COMPONENTS
    if len(fold_alnum(name)) <= 4
)
_FOLDED_BLOCKED_COMPONENTS: tuple[tuple[str, str], ...] = tuple(
    (name, fold_alnum(name))
    for name in FGS_BLOCKED_COMPONENTS
    if len(fold_alnum(name)) > 4
    and name not in ("Classic FLAME", "FLAME-2020", "Ditto", "Audio2Face-v3.0-GPU")
)
_DITTO_RE = re.compile(r"(?<![a-z0-9])d[\s._-]*i[\s._-]*t[\s._-]*t[\s._-]*o(?=$|[^a-z]|v[0-9])")
_FLAME_ANY_RE = re.compile(r"(?<![a-z0-9])f[\s._-]*l[\s._-]*a[\s._-]*m[\s._-]*e(?![a-z])")
_A2F_V3_RE = re.compile(r"(?:audio2face(?:3d)?|a2f)v?30")


@dataclass(frozen=True)
class FgsAvatarTelemetry:
    """Immutable 3DGS VR avatar comfort, biomechanics, audio, and VRAM telemetry."""

    hz: int = 90
    depth_m: float = 1.40
    stereo_disparity_deg: float = 0.80
    coppa_egress_bytes: int = 0
    looped_video_frames: int = 0
    skull_width_drift_pct: float = 0.10
    eye_wide: float = 0.0
    vor_gaze_error_deg: float = 0.15
    cfr_fps: float = REQUIRED_CFR_FPS
    lufs: float = TARGET_LUFS
    spl_dba: float = 78.0
    true_peak_dbtp: float = -1.2
    torch_vram_mib: int = 400
    a2f_vram_mib: int = REQUIRED_A2F_VRAM_MIB
    a2f_cpu_onnx_only: bool = True
    total_scene_vram_mib: int = 4200
    glasses_ior: float = EYEGLASSES_IOR_TARGET
    oral_socket_depth_mm: float = 26.0
    glb_bytes: bytes | None = None
    component_name: str | None = None
    spdx_license: str | None = None


def check(hz: int, d: float, disp: float, eg: int = 0) -> bool:
    """Backwards-compatible fail-closed Quest 3 stereo and COPPA zero-egress check."""
    if not is_strict_int(hz) or hz not in _ALLOWED_REFRESH_HZ:
        return False
    if not is_finite_real(d):
        return False
    d_val = float(d)
    if not (MIN_DEPTH_M <= d_val <= MAX_DEPTH_M):
        return False
    if not is_finite_real(disp):
        return False
    disp_val = float(disp)
    if not (0.0 <= disp_val <= MAX_DISPARITY_DEG):
        return False
    if not is_strict_int(eg) or eg != 0:
        return False
    return True


def _match_blocked_component(component_name: str) -> str | None:
    decoded = decode_escapes_fixed_point(component_name, strip_cf=False)
    if has_control_chars(decoded):
        return "control_or_escape_obfuscation"
    deacc = deaccent_lower(decoded)
    folded = fold_alnum(decoded)

    for canonical, pat in _SHORT_BOUNDARY_PATTERNS:
        if pat.search(deacc) is not None:
            return canonical
    if _DITTO_RE.search(deacc) is not None:
        return "Ditto"
    if _A2F_V3_RE.search(folded) is not None:
        return "Audio2Face-v3.0-GPU"
    if _FLAME_ANY_RE.search(deacc) is not None or "flame" in folded:
        if "flame2023open" not in folded or any(
            bad in folded for bad in ("classic", "legacy", "2017", "2019", "2020", "noncommercial")
        ):
            return "Classic FLAME"
    for canonical, ftok in _FOLDED_BLOCKED_COMPONENTS:
        if ftok in folded:
            return canonical
    return None


def validate_fgs_spdx_component(component_name: str, spdx_license: str) -> dict[str, Any]:
    """Validate an avatar component against the 23-target firewall and SPDX rules."""
    issues: list[str] = []
    clean_name = ""
    clean_spdx = ""

    try:
        clean_name = require_clean_str(component_name, "component_name", max_len=256)
    except ValueError as exc:
        issues.append(f"invalid_component_name:{exc}")

    try:
        clean_spdx = require_clean_str(spdx_license, "spdx_license", max_len=256)
    except ValueError as exc:
        issues.append(f"invalid_spdx_license:{exc}")

    if clean_name:
        try:
            hit = _match_blocked_component(clean_name)
        except ValueError as exc:
            issues.append(f"invalid_component_name:{exc}")
        else:
            if hit is not None:
                issues.append(f"blocked_component:{hit}")

    if clean_spdx:
        try:
            clean_spdx = assert_spdx_permissive(clean_spdx, allow_cc_by_4_notice=True)
        except ValueError as exc:
            issues.append(str(exc))

    return {
        "ok": len(issues) == 0,
        "component": clean_name,
        "spdx": clean_spdx,
        "issues": issues,
    }


def _check_int(issues: list[str], value: object, name: str, *, lo: int, hi: int) -> int | None:
    try:
        return require_bounded_int(value, name, lo=lo, hi=hi)
    except ValueError:
        issues.append(f"invalid_{name}")
        return None


def _check_real(
    issues: list[str],
    value: object,
    name: str,
    *,
    lo: float | None = None,
    hi: float | None = None,
) -> float | None:
    try:
        return require_finite_real(value, name, lo=lo, hi=hi)
    except ValueError:
        issues.append(f"invalid_{name}")
        return None


def evaluate_3dgs_vr_avatar_gate(spec: FgsAvatarTelemetry) -> dict[str, Any]:
    """Evaluate full clean-room 3DGS VR avatar comfort, biomechanical, VRAM, and SPDX gate."""
    if not isinstance(spec, FgsAvatarTelemetry):
        return {"ok": False, "issues": ["invalid_spec_type"], "hz": None, "glb_parsed": False}

    issues: list[str] = []

    hz = _check_int(issues, spec.hz, "hz", lo=72, hi=120)
    if hz is not None and hz not in _ALLOWED_REFRESH_HZ:
        issues.append(f"unsupported_refresh_hz:{hz}")

    _check_real(issues, spec.depth_m, "depth_m", lo=MIN_DEPTH_M, hi=MAX_DEPTH_M)
    _check_real(issues, spec.stereo_disparity_deg, "stereo_disparity_deg", lo=0.0, hi=MAX_DISPARITY_DEG)
    _check_int(issues, spec.coppa_egress_bytes, "coppa_egress_bytes", lo=0, hi=0)

    # 5 biomechanical invariants + audio loudness/peak caps
    _check_int(issues, spec.looped_video_frames, "looped_video_frames", lo=0, hi=0)

    drift = _check_real(issues, spec.skull_width_drift_pct, "skull_width_drift_pct", lo=0.0)
    if drift is not None and drift >= MAX_SKULL_WIDTH_DRIFT_PCT:
        issues.append("skull_width_drift_exceeded")

    _check_real(issues, spec.eye_wide, "eye_wide", lo=0.0, hi=0.0)

    vor_err = _check_real(issues, spec.vor_gaze_error_deg, "vor_gaze_error_deg", lo=0.0)
    if vor_err is not None and vor_err >= MAX_VOR_GAZE_ERROR_DEG:
        issues.append("vor_gaze_error_exceeded")

    cfr = _check_real(issues, spec.cfr_fps, "cfr_fps")
    if cfr is not None and cfr != REQUIRED_CFR_FPS:
        issues.append("cfr_fps_must_be_60")

    _check_real(
        issues,
        spec.lufs,
        "lufs",
        lo=TARGET_LUFS - LUFS_TOLERANCE,
        hi=TARGET_LUFS + LUFS_TOLERANCE,
    )
    _check_real(issues, spec.spl_dba, "spl_dba", lo=0.0, hi=MAX_SPL_DBA)
    _check_real(issues, spec.true_peak_dbtp, "true_peak_dbtp", hi=MAX_TRUE_PEAK_DBTP)

    # Shared ROG VRAM governor & optical/oral geometry
    _check_int(issues, spec.torch_vram_mib, "torch_vram_mib", lo=0, hi=MAX_TORCH_VRAM_MIB)
    _check_int(issues, spec.a2f_vram_mib, "a2f_vram_mib", lo=0, hi=REQUIRED_A2F_VRAM_MIB)
    try:
        cpu_only = require_bool(spec.a2f_cpu_onnx_only, "a2f_cpu_onnx_only")
    except ValueError:
        issues.append("invalid_a2f_cpu_onnx_only")
    else:
        if not cpu_only:
            issues.append("a2f_gpu_v3_blocked")

    _check_int(issues, spec.total_scene_vram_mib, "total_scene_vram_mib", lo=0, hi=ROG_MAX_VRAM_MIB)

    ior = _check_real(issues, spec.glasses_ior, "glasses_ior")
    if ior is not None and abs(ior - EYEGLASSES_IOR_TARGET) > EYEGLASSES_IOR_TOLERANCE + 1e-12:
        issues.append("glasses_ior_out_of_tolerance")

    _check_real(
        issues,
        spec.oral_socket_depth_mm,
        "oral_socket_depth_mm",
        lo=MIN_ORAL_SOCKET_DEPTH_MM,
        hi=MAX_ORAL_SOCKET_DEPTH_MM,
    )

    glb_parsed = False
    if spec.glb_bytes is not None:
        try:
            parse_glb_json_chunk(spec.glb_bytes)
        except ValueError as exc:
            issues.append(f"glb_invalid:{exc}")
        else:
            glb_parsed = True

    if spec.component_name is not None or spec.spdx_license is not None:
        spdx_res = validate_fgs_spdx_component(
            spec.component_name if spec.component_name is not None else "",
            spec.spdx_license if spec.spdx_license is not None else "",
        )
        if not spdx_res["ok"]:
            issues.extend(spdx_res["issues"])

    return {
        "ok": len(issues) == 0,
        "issues": issues,
        "hz": hz,
        "glb_parsed": glb_parsed,
    }
