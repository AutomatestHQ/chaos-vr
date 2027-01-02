# SPDX-License-Identifier: MIT
"""Clean-room spatial tutor diagnostic and voice comfort governor for Chaos VR (ADR-CFC-CVR-009)."""

from __future__ import annotations

import math
from dataclasses import dataclass
from collections.abc import Sequence

ALLOWED_REFRESH_HZ = frozenset({72, 90, 120})
MAX_SATURATION_PCT = 5.0
SATURATION_ABS_THRESHOLD = 0.97
LOG10_UD_MIN = -3.5
LOG10_UD_MAX = -2.5
MAX_ABS_PITCH_DEG = 15.0
MAX_ABS_YAW_DEG = 15.0
VIGNETTE_ONSET_DEG_S = 30.0
HARD_MAX_TURN_DEG_S = 60.0
MIN_VERGENCE_M = 0.55
MAX_VERGENCE_M = 2.40
MIN_SPRING_DAMPING = 0.85
SILENCE_GATE_MS = 50.0
MAX_AUDIO_DBA = 82.0
MAX_AUDIO_DBTP = -1.0
MAX_ROG_VRAM_MIB = 4740


def _is_strict_int(value: object) -> bool:
    return isinstance(value, int) and not isinstance(value, bool)


def _is_finite_real(value: object) -> bool:
    return isinstance(value, (int, float)) and not isinstance(value, bool) and math.isfinite(value)


@dataclass(frozen=True)
class NeuralDiagnosticSnapshot:
    activations: Sequence[float]
    lr: float
    grad_std: float
    param_std: float


@dataclass(frozen=True)
class SpatialComfortPose:
    refresh_hz: int
    roll_deg: float
    pitch_deg: float
    yaw_deg: float
    turn_rate_deg_s: float
    vignette_enabled: bool
    vergence_m: float
    spring_damping_ratio: float


@dataclass(frozen=True)
class AudioAndBakerTelemetry:
    silence_gate_ms: float
    duplex_dba: float
    duplex_dbtp: float
    rtx3060_vram_mib: int
    coppa_egress_bytes: int = 0


@dataclass(frozen=True)
class GovernorReport:
    passed: bool
    saturation_pct: float
    log10_ud_ratio: float
    vignette_required: bool
    violations: tuple[str, ...] = ()


def evaluate_neural_diagnostics(
    snapshot: NeuralDiagnosticSnapshot,
) -> tuple[float, float, list[str]]:
    """Evaluate activation saturation and log10 update-to-parameter ratio."""
    if not isinstance(snapshot.activations, Sequence) or isinstance(
        snapshot.activations, (str, bytes, bytearray)
    ):
        raise ValueError("activations must be a non-string sequence")
    if not snapshot.activations:
        raise ValueError("activations must be non-empty")
    for idx, value in enumerate(snapshot.activations):
        if not _is_finite_real(value):
            raise ValueError(f"activation[{idx}] must be a finite real number (not bool)")

    if not _is_finite_real(snapshot.lr) or float(snapshot.lr) <= 0.0:
        raise ValueError("lr must be a positive finite real number (not bool)")
    if not _is_finite_real(snapshot.grad_std) or float(snapshot.grad_std) <= 0.0:
        raise ValueError("grad_std must be a positive finite real number (not bool)")
    if not _is_finite_real(snapshot.param_std) or float(snapshot.param_std) <= 0.0:
        raise ValueError("param_std must be a positive finite real number (not bool)")

    saturated = sum(1 for x in snapshot.activations if abs(float(x)) > SATURATION_ABS_THRESHOLD)
    raw_sat_pct = (saturated / len(snapshot.activations)) * 100.0
    raw_log10_ud = (
        math.log10(float(snapshot.lr))
        + math.log10(float(snapshot.grad_std))
        - math.log10(float(snapshot.param_std))
    )

    violations: list[str] = []
    if raw_sat_pct > MAX_SATURATION_PCT:
        violations.append(f"activation_saturation_exceeded:{raw_sat_pct:.4f}pct")
    if raw_log10_ud < LOG10_UD_MIN or raw_log10_ud > LOG10_UD_MAX:
        violations.append(f"log10_ud_out_of_band:{raw_log10_ud:.5f}")
    return round(raw_sat_pct, 2), round(raw_log10_ud, 4), violations


def evaluate_spatial_comfort(pose: SpatialComfortPose) -> tuple[bool, list[str]]:
    """Evaluate OpenXR comfort pose bounds, vignette onset, vergence, and spring damping."""
    violations: list[str] = []
    vignette_required = False

    if not _is_strict_int(pose.refresh_hz) or pose.refresh_hz not in ALLOWED_REFRESH_HZ:
        violations.append(f"unsupported_refresh_hz:{pose.refresh_hz}")

    if not _is_finite_real(pose.roll_deg):
        violations.append("nonzero_roll_forbidden:nonfinite")
    elif float(pose.roll_deg) != 0.0:
        violations.append(f"nonzero_roll_forbidden:{float(pose.roll_deg):.2f}")

    if not _is_finite_real(pose.pitch_deg):
        violations.append("pitch_exceeds_limit:nonfinite")
    elif abs(float(pose.pitch_deg)) > MAX_ABS_PITCH_DEG:
        violations.append(f"pitch_exceeds_limit:{abs(float(pose.pitch_deg)):.2f}")

    if not _is_finite_real(pose.yaw_deg):
        violations.append("yaw_exceeds_limit:nonfinite")
    elif abs(float(pose.yaw_deg)) > MAX_ABS_YAW_DEG:
        violations.append(f"yaw_exceeds_limit:{abs(float(pose.yaw_deg)):.2f}")

    vignette_flag_valid = isinstance(pose.vignette_enabled, bool)
    if not vignette_flag_valid:
        violations.append("vignette_flag_invalid_type")

    if not _is_finite_real(pose.turn_rate_deg_s):
        violations.append("turn_rate_hard_reject:nonfinite")
    else:
        turn_rate = float(pose.turn_rate_deg_s)
        if turn_rate < 0.0:
            violations.append(f"turn_rate_hard_reject:negative:{turn_rate:.3f}")
        else:
            vignette_required = turn_rate >= VIGNETTE_ONSET_DEG_S
            if turn_rate > HARD_MAX_TURN_DEG_S:
                violations.append(f"turn_rate_hard_reject:{turn_rate:.3f}")
            elif vignette_required and not (vignette_flag_valid and pose.vignette_enabled):
                violations.append(f"comfort_vignette_required_at_deg_s:{turn_rate:.2f}")

    if not _is_finite_real(pose.vergence_m):
        violations.append("vergence_out_of_range:nonfinite")
    elif float(pose.vergence_m) < MIN_VERGENCE_M or float(pose.vergence_m) > MAX_VERGENCE_M:
        violations.append(f"vergence_out_of_range:{float(pose.vergence_m):.2f}")

    if not _is_finite_real(pose.spring_damping_ratio):
        violations.append("spring_underdamped:nonfinite")
    elif float(pose.spring_damping_ratio) < MIN_SPRING_DAMPING:
        violations.append(f"spring_underdamped:{float(pose.spring_damping_ratio):.2f}")

    return vignette_required, violations


def evaluate_audio_and_baker_fence(telemetry: AudioAndBakerTelemetry) -> list[str]:
    """Evaluate silence gate, duplex SPL/true-peak safety, VRAM fence, and COPPA zero-egress."""
    violations: list[str] = []

    if not _is_finite_real(telemetry.silence_gate_ms) or float(telemetry.silence_gate_ms) != SILENCE_GATE_MS:
        violations.append(f"silence_gate_ms_invalid:{telemetry.silence_gate_ms}")

    if not _is_finite_real(telemetry.duplex_dba):
        violations.append("audio_dba_exceeded:nonfinite")
    elif float(telemetry.duplex_dba) < 0.0:
        violations.append(f"audio_dba_exceeded:negative:{float(telemetry.duplex_dba):.2f}")
    elif float(telemetry.duplex_dba) > MAX_AUDIO_DBA:
        violations.append(f"audio_dba_exceeded:{float(telemetry.duplex_dba):.2f}")

    if not _is_finite_real(telemetry.duplex_dbtp):
        violations.append("audio_dbtp_exceeded:nonfinite")
    elif float(telemetry.duplex_dbtp) > MAX_AUDIO_DBTP:
        violations.append(f"audio_dbtp_exceeded:{float(telemetry.duplex_dbtp):.2f}")

    if not _is_strict_int(telemetry.rtx3060_vram_mib):
        violations.append(f"rtx3060_vram_fence_exceeded:invalid_type:{telemetry.rtx3060_vram_mib}")
    elif telemetry.rtx3060_vram_mib < 0:
        violations.append(f"rtx3060_vram_fence_exceeded:negative:{telemetry.rtx3060_vram_mib}")
    elif telemetry.rtx3060_vram_mib > MAX_ROG_VRAM_MIB:
        violations.append(f"rtx3060_vram_fence_exceeded:{telemetry.rtx3060_vram_mib}")

    if not _is_strict_int(telemetry.coppa_egress_bytes):
        violations.append(f"coppa_egress_nonzero:invalid_type:{telemetry.coppa_egress_bytes}")
    elif telemetry.coppa_egress_bytes != 0:
        violations.append(f"coppa_egress_nonzero:{telemetry.coppa_egress_bytes}")

    return violations


def govern_vr_tutor_frame(
    snapshot: NeuralDiagnosticSnapshot,
    pose: SpatialComfortPose,
    telemetry: AudioAndBakerTelemetry,
) -> GovernorReport:
    """Run all ADR-CFC-CVR-009 checks for a single VR tutor frame."""
    saturation_pct, log10_ud, neural_violations = evaluate_neural_diagnostics(snapshot)
    vignette_required, comfort_violations = evaluate_spatial_comfort(pose)
    audio_violations = evaluate_audio_and_baker_fence(telemetry)
    all_violations = tuple(neural_violations + comfort_violations + audio_violations)
    return GovernorReport(
        passed=not all_violations,
        saturation_pct=saturation_pct,
        log10_ud_ratio=log10_ud,
        vignette_required=vignette_required,
        violations=all_violations,
    )


def clamp_duplex_true_peak_dbtp(dbtp: float) -> float:
    """Hard-clamp any finite audio true-peak spike above -1.0 dBTP."""
    if not _is_finite_real(dbtp):
        raise ValueError("dbtp must be a finite real number (not bool)")
    return min(float(dbtp), MAX_AUDIO_DBTP)
