# SPDX-License-Identifier: MIT
"""Unit tests for chaos_vr_baker.vr_spatial_tutor_diagnostic_and_voice_comfort_governor (ADR-CFC-CVR-009)."""

from __future__ import annotations

import math
import pathlib
import sys
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[1]
BAKER_ROOT = ROOT / "tools" / "rog-baker"
if str(BAKER_ROOT) not in sys.path:
    sys.path.insert(0, str(BAKER_ROOT))

from chaos_vr_baker.vr_spatial_tutor_diagnostic_and_voice_comfort_governor import (
    ALLOWED_REFRESH_HZ,
    HARD_MAX_TURN_DEG_S,
    LOG10_UD_MAX,
    LOG10_UD_MIN,
    MAX_ABS_PITCH_DEG,
    MAX_ABS_YAW_DEG,
    MAX_AUDIO_DBA,
    MAX_AUDIO_DBTP,
    MAX_ROG_VRAM_MIB,
    MAX_SATURATION_PCT,
    MAX_VERGENCE_M,
    MIN_SPRING_DAMPING,
    MIN_VERGENCE_M,
    SATURATION_ABS_THRESHOLD,
    SILENCE_GATE_MS,
    VIGNETTE_ONSET_DEG_S,
    AudioAndBakerTelemetry,
    GovernorReport,
    NeuralDiagnosticSnapshot,
    SpatialComfortPose,
    clamp_duplex_true_peak_dbtp,
    evaluate_audio_and_baker_fence,
    evaluate_neural_diagnostics,
    evaluate_spatial_comfort,
    govern_vr_tutor_frame,
)


def _valid_snapshot() -> NeuralDiagnosticSnapshot:
    # 20 values, 1 strictly above 0.97 -> 5.0% exactly; 0.97 itself is NOT saturated;
    # lr*grad/param = 1e-3 -> log10 = -3.0
    return NeuralDiagnosticSnapshot(
        activations=[0.1] * 18 + [0.97, 0.98],
        lr=1e-2,
        grad_std=0.1,
        param_std=1.0,
    )


def _valid_pose() -> SpatialComfortPose:
    return SpatialComfortPose(
        refresh_hz=90,
        roll_deg=0.0,
        pitch_deg=5.0,
        yaw_deg=-10.0,
        turn_rate_deg_s=20.0,
        vignette_enabled=False,
        vergence_m=1.2,
        spring_damping_ratio=0.9,
    )


def _valid_telemetry() -> AudioAndBakerTelemetry:
    return AudioAndBakerTelemetry(
        silence_gate_ms=50.0,
        duplex_dba=70.0,
        duplex_dbtp=-1.0,
        rtx3060_vram_mib=4740,
    )


class TestVrSpatialTutorDiagnosticAndVoiceComfortGovernor(unittest.TestCase):
    def test_constants_contract(self) -> None:
        self.assertEqual(ALLOWED_REFRESH_HZ, frozenset({72, 90, 120}))
        self.assertEqual(MAX_SATURATION_PCT, 5.0)
        self.assertEqual(SATURATION_ABS_THRESHOLD, 0.97)
        self.assertEqual(LOG10_UD_MIN, -3.5)
        self.assertEqual(LOG10_UD_MAX, -2.5)
        self.assertEqual(MAX_ABS_PITCH_DEG, 15.0)
        self.assertEqual(MAX_ABS_YAW_DEG, 15.0)
        self.assertEqual(VIGNETTE_ONSET_DEG_S, 30.0)
        self.assertEqual(HARD_MAX_TURN_DEG_S, 60.0)
        self.assertEqual(MIN_VERGENCE_M, 0.55)
        self.assertEqual(MAX_VERGENCE_M, 2.40)
        self.assertEqual(MIN_SPRING_DAMPING, 0.85)
        self.assertEqual(SILENCE_GATE_MS, 50.0)
        self.assertEqual(MAX_AUDIO_DBA, 82.0)
        self.assertEqual(MAX_AUDIO_DBTP, -1.0)
        self.assertEqual(MAX_ROG_VRAM_MIB, 4740)

    def test_govern_valid_frame_passes_and_4arg_telemetry_compatible(self) -> None:
        report = govern_vr_tutor_frame(_valid_snapshot(), _valid_pose(), _valid_telemetry())
        self.assertIsInstance(report, GovernorReport)
        self.assertTrue(report.passed)
        self.assertAlmostEqual(report.saturation_pct, 5.0)
        self.assertAlmostEqual(report.log10_ud_ratio, -3.0)
        self.assertFalse(report.vignette_required)
        self.assertEqual(report.violations, ())

    def test_neural_diagnostics_violations_and_invalid_inputs(self) -> None:
        snap = NeuralDiagnosticSnapshot(
            activations=[0.98, -0.99, 0.1, 0.2],
            lr=1.0,
            grad_std=1.0,
            param_std=1.0,
        )
        sat_pct, log10_ud, violations = evaluate_neural_diagnostics(snap)
        self.assertAlmostEqual(sat_pct, 50.0)
        self.assertAlmostEqual(log10_ud, 0.0)
        self.assertTrue(any(v.startswith("activation_saturation_exceeded") for v in violations))
        self.assertTrue(any(v.startswith("log10_ud_out_of_band") for v in violations))

        for bad_snap in (
            NeuralDiagnosticSnapshot([], 1e-2, 0.1, 1.0),
            NeuralDiagnosticSnapshot({}, 1e-2, 0.1, 1.0),  # type: ignore[arg-type]
            NeuralDiagnosticSnapshot("0.1", 1e-2, 0.1, 1.0),  # type: ignore[arg-type]
            NeuralDiagnosticSnapshot(b"123", 1e-2, 0.1, 1.0),  # type: ignore[arg-type]
            NeuralDiagnosticSnapshot(bytearray(b"123"), 1e-2, 0.1, 1.0),  # type: ignore[arg-type]
            NeuralDiagnosticSnapshot([math.nan], 1e-2, 0.1, 1.0),
            NeuralDiagnosticSnapshot([math.inf], 1e-2, 0.1, 1.0),
            NeuralDiagnosticSnapshot([True], 1e-2, 0.1, 1.0),  # type: ignore[list-item]
            NeuralDiagnosticSnapshot([0.1], 0.0, 0.1, 1.0),
            NeuralDiagnosticSnapshot([0.1], 1e-2, math.nan, 1.0),
            NeuralDiagnosticSnapshot([0.1], 1e-2, 0.1, False),  # type: ignore[arg-type]
        ):
            with self.assertRaises(ValueError):
                evaluate_neural_diagnostics(bad_snap)

    def test_log10_ud_extreme_magnitudes_do_not_overflow_or_underflow(self) -> None:
        _, lo, v_lo = evaluate_neural_diagnostics(NeuralDiagnosticSnapshot([0.1], 1e-200, 1e-200, 1.0))
        self.assertAlmostEqual(lo, -400.0, places=4)
        self.assertTrue(any(v.startswith("log10_ud_out_of_band") for v in v_lo))

        _, hi, v_hi = evaluate_neural_diagnostics(NeuralDiagnosticSnapshot([0.1], 1e200, 1e200, 1.0))
        self.assertAlmostEqual(hi, 400.0, places=4)
        self.assertTrue(any(v.startswith("log10_ud_out_of_band") for v in v_hi))

        _, mid, v_mid = evaluate_neural_diagnostics(NeuralDiagnosticSnapshot([0.1], 1e-200, 1e197, 1.0))
        self.assertAlmostEqual(mid, -3.0, places=4)
        self.assertEqual(v_mid, [])

    def test_unrounded_boundary_comparison_catches_tiny_overages(self) -> None:
        # 1001 / 20001 = 5.00474976...% -> rounds to 5.00 at 2 decimals, must STILL fail.
        acts = [0.98] * 1001 + [0.1] * (20001 - 1001)
        sat_pct, _, v_sat = evaluate_neural_diagnostics(NeuralDiagnosticSnapshot(acts, 1e-2, 0.1, 1.0))
        self.assertEqual(sat_pct, 5.0)
        self.assertTrue(any(v.startswith("activation_saturation_exceeded") for v in v_sat))

        # 10**(-3.50004) rounds to -3.5 at 4 decimals, must STILL fail.
        _, log10_ud, v_ud = evaluate_neural_diagnostics(
            NeuralDiagnosticSnapshot([0.1], 10.0 ** (-3.50004), 1.0, 1.0)
        )
        self.assertEqual(log10_ud, -3.5)
        self.assertTrue(any(v.startswith("log10_ud_out_of_band") for v in v_ud))

    def test_spatial_comfort_violations_and_vignette_onset(self) -> None:
        pose = SpatialComfortPose(
            refresh_hz=60,
            roll_deg=2.0,
            pitch_deg=16.0,
            yaw_deg=-16.0,
            turn_rate_deg_s=45.0,
            vignette_enabled=False,
            vergence_m=0.4,
            spring_damping_ratio=0.7,
        )
        vignette_req, violations = evaluate_spatial_comfort(pose)
        self.assertTrue(vignette_req)
        joined = "\n".join(violations)
        for prefix in (
            "unsupported_refresh_hz:60",
            "nonzero_roll_forbidden:2.00",
            "pitch_exceeds_limit",
            "yaw_exceeds_limit",
            "comfort_vignette_required_at_deg_s",
            "vergence_out_of_range",
            "spring_underdamped",
        ):
            self.assertIn(prefix, joined)

        vignette_ok = SpatialComfortPose(
            refresh_hz=120,
            roll_deg=0.0,
            pitch_deg=0.0,
            yaw_deg=0.0,
            turn_rate_deg_s=45.0,
            vignette_enabled=True,
            vergence_m=2.4,
            spring_damping_ratio=0.85,
        )
        vreq, vlist = evaluate_spatial_comfort(vignette_ok)
        self.assertTrue(vreq)
        self.assertEqual(vlist, [])

        too_fast = SpatialComfortPose(72, 0.0, 0.0, 0.0, 61.0, True, 1.0, 1.0)
        _, vfast = evaluate_spatial_comfort(too_fast)
        self.assertTrue(any(v.startswith("turn_rate_hard_reject") for v in vfast))

        barely_fast = SpatialComfortPose(72, 0.0, 0.0, 0.0, 60.001, True, 1.0, 1.0)
        _, vbarely = evaluate_spatial_comfort(barely_fast)
        self.assertIn("turn_rate_hard_reject:60.001", vbarely)

    def test_spatial_comfort_rejects_nan_inf_bool_and_negative_turn(self) -> None:
        pose = SpatialComfortPose(
            refresh_hz=True,  # type: ignore[arg-type]
            roll_deg=math.nan,
            pitch_deg=math.inf,
            yaw_deg=True,  # type: ignore[arg-type]
            turn_rate_deg_s=-5.0,
            vignette_enabled="yes",  # type: ignore[arg-type]
            vergence_m=math.nan,
            spring_damping_ratio=math.inf,
        )
        _, violations = evaluate_spatial_comfort(pose)
        joined = "\n".join(violations)
        for prefix in (
            "unsupported_refresh_hz",
            "nonzero_roll_forbidden:nonfinite",
            "pitch_exceeds_limit:nonfinite",
            "yaw_exceeds_limit:nonfinite",
            "turn_rate_hard_reject:negative",
            "vignette_flag_invalid_type",
            "vergence_out_of_range:nonfinite",
            "spring_underdamped:nonfinite",
        ):
            self.assertIn(prefix, joined)

    def test_audio_and_baker_fence_violations_and_fail_closed(self) -> None:
        bad = AudioAndBakerTelemetry(
            silence_gate_ms=49.0,
            duplex_dba=82.5,
            duplex_dbtp=-0.5,
            rtx3060_vram_mib=4741,
            coppa_egress_bytes=4,
        )
        joined = "\n".join(evaluate_audio_and_baker_fence(bad))
        for prefix in (
            "silence_gate_ms_invalid",
            "audio_dba_exceeded",
            "audio_dbtp_exceeded",
            "rtx3060_vram_fence_exceeded",
            "coppa_egress_nonzero",
        ):
            self.assertIn(prefix, joined)

        neg_nan = AudioAndBakerTelemetry(
            silence_gate_ms=math.nan,
            duplex_dba=-1.0,
            duplex_dbtp=math.nan,
            rtx3060_vram_mib=-10,
            coppa_egress_bytes=True,  # type: ignore[arg-type]
        )
        joined_neg = "\n".join(evaluate_audio_and_baker_fence(neg_nan))
        for prefix in (
            "silence_gate_ms_invalid",
            "audio_dba_exceeded:negative",
            "audio_dbtp_exceeded:nonfinite",
            "rtx3060_vram_fence_exceeded:negative",
            "coppa_egress_nonzero:invalid_type",
        ):
            self.assertIn(prefix, joined_neg)

        bool_vram = AudioAndBakerTelemetry(50.0, 70.0, -2.0, True, False)  # type: ignore[arg-type]
        joined_bool = "\n".join(evaluate_audio_and_baker_fence(bool_vram))
        self.assertIn("rtx3060_vram_fence_exceeded:invalid_type", joined_bool)
        self.assertIn("coppa_egress_nonzero:invalid_type", joined_bool)

        over_silence = AudioAndBakerTelemetry(75.0, 70.0, -2.0, 4000, 0)
        self.assertTrue(
            any(v.startswith("silence_gate_ms_invalid") for v in evaluate_audio_and_baker_fence(over_silence))
        )

    def test_clamp_duplex_true_peak_dbtp(self) -> None:
        self.assertEqual(clamp_duplex_true_peak_dbtp(0.5), -1.0)
        self.assertEqual(clamp_duplex_true_peak_dbtp(-1.0), -1.0)
        self.assertEqual(clamp_duplex_true_peak_dbtp(-6.5), -6.5)
        for bad in (math.nan, math.inf, -math.inf, True, False):
            with self.assertRaises(ValueError):
                clamp_duplex_true_peak_dbtp(bad)  # type: ignore[arg-type]


if __name__ == "__main__":
    unittest.main()
