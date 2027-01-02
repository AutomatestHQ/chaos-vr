# SPDX-License-Identifier: MIT
"""Unit tests for Issue #187 (FGS-CVR-E1) 3DGS VR avatar VOR, stereo, VRAM, and SPDX gate."""

from __future__ import annotations

import json
import math
from pathlib import Path
import struct
import sys
import unittest

REPO_ROOT = Path(__file__).resolve().parents[1]
TOOLS_DIR = REPO_ROOT / "tools"
if str(TOOLS_DIR) not in sys.path:
    sys.path.insert(0, str(TOOLS_DIR))

from fgs_vr_3dgs_vor_and_stereo_gate import (  # noqa: E402
    FGS_BLOCKED_COMPONENTS,
    FgsAvatarTelemetry,
    check,
    evaluate_3dgs_vr_avatar_gate,
    validate_fgs_spdx_component,
)


def _build_glb(json_bytes: bytes) -> bytes:
    pad = (4 - (len(json_bytes) % 4)) % 4
    padded = json_bytes + (b" " * pad)
    total_len = 12 + 8 + len(padded)
    return (
        struct.pack("<4sII", b"glTF", 2, total_len)
        + struct.pack("<II", len(padded), 0x4E4F534A)
        + padded
    )


class FgsVr3dgsVorAndStereoGateTests(unittest.TestCase):
    def test_backcompat_check_valid_and_boundary_cases(self) -> None:
        self.assertTrue(check(72, 0.85, 0.0, 0))
        self.assertTrue(check(90, 1.50, 1.50))
        self.assertTrue(check(120, 2.50, 0.75, 0))

    def test_backcompat_check_rejects_bool_nan_inf_overflow_negative(self) -> None:
        self.assertFalse(check(True, 1.5, 0.5, 0))  # type: ignore[arg-type]
        self.assertFalse(check(90, True, 0.5, 0))
        self.assertFalse(check(90, 1.5, False, 0))
        self.assertFalse(check(90, 1.5, 0.5, False))
        self.assertFalse(check(90, math.nan, 0.5, 0))
        self.assertFalse(check(90, math.inf, 0.5, 0))
        self.assertFalse(check(90, 1.5, math.nan, 0))
        self.assertFalse(check(90, 1.5, -0.01, 0))
        self.assertFalse(check(90, 10**400, 0.5, 0))
        self.assertFalse(check(90, 1.5, 10**400, 0))
        self.assertFalse(check(90, 0.84, 0.5, 0))
        self.assertFalse(check(90, 2.51, 0.5, 0))
        self.assertFalse(check(90, 1.5, 1.51, 0))
        self.assertFalse(check(90, 1.5, 0.5, 1))
        self.assertFalse(check(60, 1.5, 0.5, 0))

    def test_spdx_firewall_has_23_targets_and_blocks_all(self) -> None:
        self.assertEqual(len(FGS_BLOCKED_COMPONENTS), 23)
        for name in FGS_BLOCKED_COMPONENTS:
            res = validate_fgs_spdx_component(name, "MIT")
            self.assertFalse(res["ok"], f"Expected blocked: {name}")
            self.assertTrue(any(i.startswith("blocked_component:") for i in res["issues"]))

    def test_spdx_allows_permissive_and_cc_by_4_blocks_copyleft_and_nc(self) -> None:
        self.assertTrue(validate_fgs_spdx_component("open-3dgs-core", "MIT")["ok"])
        self.assertTrue(validate_fgs_spdx_component("audio2face-onnx-v231", "Apache-2.0")["ok"])
        self.assertTrue(validate_fgs_spdx_component("ku100-hrtf-dataset", "CC-BY-4.0")["ok"])
        self.assertTrue(
            validate_fgs_spdx_component(
                "FLAME 2023 Open", "CC-BY-4.0 (non-defamatory commercial clause)"
            )["ok"]
        )
        self.assertTrue(validate_fgs_spdx_component("FLAME 2023 Open", "CC-BY-4.0")["ok"])
        self.assertTrue(validate_fgs_spdx_component("Audio2Face-v2.3.1-James", "MIT")["ok"])
        for obfuscated_blocked in (
            "FLAME",
            "FLAME (legacy)",
            "flame-v2020",
            "FLAME 2017",
            "Audio2Face-3D-v3.0",
            "Audio2Face-v3.0",
            "A2F-v3.0",
            "L-A-M",
            "L.A.M.",
            "B-I-W-I",
            "D-E-C-A",
            "M-I-C-A",
            "d-i-t-t-o",
            "dittov2",
            r"\u004c\u0041\u004d",
            r"\u0044itto",
        ):
            with self.subTest(obfuscated_blocked=obfuscated_blocked):
                self.assertFalse(validate_fgs_spdx_component(obfuscated_blocked, "MIT")["ok"])
        # No false positive on benign word containing 'lam'
        self.assertTrue(validate_fgs_spdx_component("slam-anchor-mesh", "MIT")["ok"])

        self.assertFalse(validate_fgs_spdx_component("clean-mesh", "GPL-3.0")["ok"])
        self.assertFalse(validate_fgs_spdx_component("clean-mesh", "AGPL-3.0")["ok"])
        self.assertFalse(validate_fgs_spdx_component("clean-mesh", "CC-BY-NC-4.0")["ok"])
        self.assertFalse(validate_fgs_spdx_component("clean-mesh", "DUAL-GPL")["ok"])
        self.assertFalse(validate_fgs_spdx_component("clean-mesh", "FULL-GPL")["ok"])
        self.assertFalse(validate_fgs_spdx_component("clean-mesh", "GPL-3.0 OR LGPL-2.1")["ok"])
        self.assertTrue(validate_fgs_spdx_component("clean-mesh", "LGPL-2.1")["ok"])

    def test_evaluate_nominal_and_glb_valid(self) -> None:
        glb = _build_glb(json.dumps({"asset": {"version": "2.0"}}).encode("utf-8"))
        spec = FgsAvatarTelemetry(
            hz=90,
            depth_m=1.40,
            stereo_disparity_deg=0.80,
            glb_bytes=glb,
            component_name="open-3dgs-core",
            spdx_license="MIT",
        )
        res = evaluate_3dgs_vr_avatar_gate(spec)
        self.assertTrue(res["ok"], res["issues"])
        self.assertTrue(res["glb_parsed"])

    def test_evaluate_boundary_invariants(self) -> None:
        edge_ok = FgsAvatarTelemetry(
            hz=120,
            depth_m=0.85,
            stereo_disparity_deg=1.50,
            skull_width_drift_pct=0.249,
            vor_gaze_error_deg=0.499,
            lufs=-14.2,
            spl_dba=82.0,
            true_peak_dbtp=-1.0,
            torch_vram_mib=491,
            a2f_vram_mib=0,
            total_scene_vram_mib=4740,
            glasses_ior=1.521,
            oral_socket_depth_mm=24.0,
        )
        self.assertTrue(evaluate_3dgs_vr_avatar_gate(edge_ok)["ok"])

        bad = FgsAvatarTelemetry(
            hz=90,
            coppa_egress_bytes=1,
            looped_video_frames=2,
            skull_width_drift_pct=0.25,
            eye_wide=0.05,
            vor_gaze_error_deg=0.50,
            cfr_fps=30.0,
            lufs=-13.7,
            spl_dba=82.5,
            true_peak_dbtp=-0.9,
            torch_vram_mib=492,
            a2f_vram_mib=128,
            a2f_cpu_onnx_only=False,
            total_scene_vram_mib=4741,
            glasses_ior=1.522,
            oral_socket_depth_mm=28.1,
            component_name="Audio2Emotion-v2.2",
            spdx_license="MIT",
        )
        res = evaluate_3dgs_vr_avatar_gate(bad)
        self.assertFalse(res["ok"])
        for expected in (
            "invalid_coppa_egress_bytes",
            "invalid_looped_video_frames",
            "skull_width_drift_exceeded",
            "invalid_eye_wide",
            "vor_gaze_error_exceeded",
            "cfr_fps_must_be_60",
            "invalid_lufs",
            "invalid_spl_dba",
            "invalid_true_peak_dbtp",
            "invalid_torch_vram_mib",
            "invalid_a2f_vram_mib",
            "a2f_gpu_v3_blocked",
            "invalid_total_scene_vram_mib",
            "glasses_ior_out_of_tolerance",
            "invalid_oral_socket_depth_mm",
            "blocked_component:Audio2Emotion-v2.2",
        ):
            self.assertIn(expected, res["issues"])

    def test_evaluate_rejects_glb_depth_bomb_duplicate_keys_and_nan(self) -> None:
        bomb = _build_glb((b"[" * 40) + (b"]" * 40))
        res_bomb = evaluate_3dgs_vr_avatar_gate(FgsAvatarTelemetry(glb_bytes=bomb))
        self.assertFalse(res_bomb["ok"])
        self.assertTrue(any("json_depth_exceeded" in i for i in res_bomb["issues"]))

        dup = _build_glb(b'{"a":1,"a":2}')
        res_dup = evaluate_3dgs_vr_avatar_gate(FgsAvatarTelemetry(glb_bytes=dup))
        self.assertFalse(res_dup["ok"])
        self.assertTrue(any("json_duplicate_key" in i for i in res_dup["issues"]))

        nan_glb = _build_glb(b'{"x":NaN}')
        res_nan = evaluate_3dgs_vr_avatar_gate(FgsAvatarTelemetry(glb_bytes=nan_glb))
        self.assertFalse(res_nan["ok"])
        self.assertTrue(any("json_non_finite_constant" in i for i in res_nan["issues"]))

    def test_evaluate_rejects_non_dataclass_and_overflow(self) -> None:
        res_bad = evaluate_3dgs_vr_avatar_gate({})  # type: ignore[arg-type]
        self.assertFalse(res_bad["ok"])
        self.assertIn("invalid_spec_type", res_bad["issues"])

        res_ovf = evaluate_3dgs_vr_avatar_gate(FgsAvatarTelemetry(depth_m=10**400))  # type: ignore[arg-type]
        self.assertFalse(res_ovf["ok"])
        self.assertIn("invalid_depth_m", res_ovf["issues"])


if __name__ == "__main__":
    unittest.main()
