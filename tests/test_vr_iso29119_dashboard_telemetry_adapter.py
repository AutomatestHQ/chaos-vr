# SPDX-License-Identifier: MIT
"""Unit tests for vr_iso29119_dashboard_telemetry_adapter (#140 / SDB-CVR-E1)."""

from __future__ import annotations

import json
import math
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "tools" / "rog-baker"))

from chaos_vr_baker.vr_iso29119_dashboard_telemetry_adapter import (  # noqa: E402
    GARNET_ERROR_BG,
    GARNET_ERROR_BORDER,
    PYRAMID_LAYERS,
    QUEST3_FRAME_BUDGETS_MS,
    ROG_VRAM_CEILING_MIB,
    VOXEL_EMERALD_DARK,
    VOXEL_EMERALD_LIGHT,
    VrFrameBudgetVerdict,
    adapt_vr_pyramid_run_to_dashboard,
    build_vr_dashboard_telemetry,
    evaluate_quest3_frame_budget,
    map_application_exit_info,
    map_exit_info_to_error_fp,
)


class TestVrIso29119DashboardTelemetryAdapter(unittest.TestCase):
    def test_quest3_frame_budgets(self) -> None:
        self.assertEqual(QUEST3_FRAME_BUDGETS_MS[72], 13.89)
        self.assertEqual(QUEST3_FRAME_BUDGETS_MS[90], 11.11)
        self.assertEqual(QUEST3_FRAME_BUDGETS_MS[120], 8.33)
        self.assertTrue(evaluate_quest3_frame_budget(90, 10.8)["withinBudget"])
        self.assertFalse(evaluate_quest3_frame_budget(120, 9.1)["withinBudget"])
        verdict = VrFrameBudgetVerdict(refresh_hz=90, budget_ms=11.11, p99_frame_ms=10.8, within_budget=True)
        self.assertEqual(verdict.to_dict(), evaluate_quest3_frame_budget(90, 10.8))

    def test_invalid_refresh_rate_and_non_finite_budget_fail_closed(self) -> None:
        for bad_hz in (144, 60, True, False):
            with self.assertRaises(ValueError):
                evaluate_quest3_frame_budget(bad_hz, 6.0)  # type: ignore[arg-type]
        for bad_ms in (-1.0, math.nan, math.inf, -math.inf, True):
            with self.assertRaises(ValueError):
                evaluate_quest3_frame_budget(90, bad_ms)  # type: ignore[arg-type]

    def test_exit_info_scrubs_pii_and_emits_deterministic_error_fp(self) -> None:
        rec = {
            "reason": "REASON_LOW_MEMORY",
            "status": 0,
            "pssKb": 512000,
            "rssKb": 614400,
            "description": (
                "crash user tester@example.com from 10.0.0.42 token=secret999 "
                "Bearer jwt_tok_123 at /home/alice/vr/scene.vk"
            ),
        }
        mapped = map_application_exit_info(rec)
        self.assertTrue(mapped["piiScrubbed"])
        self.assertNotIn("tester@example.com", str(mapped["description"]))
        self.assertNotIn("10.0.0.42", str(mapped["description"]))
        self.assertNotIn("secret999", str(mapped["description"]))
        self.assertNotIn("jwt_tok_123", str(mapped["description"]))
        self.assertNotIn("alice", str(mapped["description"]))
        fp = map_exit_info_to_error_fp(rec)
        self.assertEqual(len(fp), 16)
        self.assertEqual(mapped["errorFp"], fp)

    def test_passing_vr_telemetry_emits_voxel_emerald_badges(self) -> None:
        out = adapt_vr_pyramid_run_to_dashboard(
            build_id="vr-build-77",
            layer_results={layer: True for layer in PYRAMID_LAYERS},
            refresh_hz=90,
            p99_frame_ms=10.5,
            rog_vram_used_mib=4100,
        )
        qg = out["qualityGateJson"]
        self.assertEqual(qg["verdict"], "PASS")
        self.assertEqual(qg["badges"]["passLight"], VOXEL_EMERALD_LIGHT)
        self.assertEqual(qg["badges"]["passDark"], VOXEL_EMERALD_DARK)
        self.assertEqual(qg["badges"]["failBg"], GARNET_ERROR_BG)
        self.assertEqual(qg["badges"]["failBorder"], GARNET_ERROR_BORDER)
        first = json.loads(out["eventsNdjsonLines"][0])
        self.assertEqual(first["badgeColor"], VOXEL_EMERALD_DARK)

    def test_vram_ceiling_violation_and_negative_vram_guards(self) -> None:
        out = build_vr_dashboard_telemetry(
            build_id="vr-build-78",
            layer_results={layer: True for layer in PYRAMID_LAYERS},
            refresh_hz=90,
            p99_frame_ms=10.2,
            rog_vram_used_mib=ROG_VRAM_CEILING_MIB + 200,
        )
        self.assertEqual(out["qualityGateJson"]["verdict"], "FAIL")
        self.assertFalse(out["qualityGateJson"]["rogVramOk"])

        for bad_vram in (-1, True, False):
            with self.assertRaises(ValueError):
                build_vr_dashboard_telemetry(
                    build_id="vr-build-bad",
                    layer_results={layer: True for layer in PYRAMID_LAYERS},
                    refresh_hz=90,
                    p99_frame_ms=10.0,
                    rog_vram_used_mib=bad_vram,  # type: ignore[arg-type]
                )

    def test_missing_layer_and_exit_info_included(self) -> None:
        out = build_vr_dashboard_telemetry(
            build_id="vr-build-79",
            layer_results={"L1_MATH": True, "L2_SHADER": True},
            refresh_hz=72,
            p99_frame_ms=12.0,
            rog_vram_used_mib=3000,
            exit_info_records=[{"reason": "REASON_ANR", "status": 1, "description": "ui thread"}],
        )
        qg = out["qualityGateJson"]
        self.assertEqual(qg["verdict"], "FAIL")
        self.assertIn("L3_SCENE_90HZ", qg["missingLayers"])
        self.assertEqual(len(out["eventsNdjsonLines"]), 3)
        first = json.loads(out["eventsNdjsonLines"][0])
        self.assertEqual(first["badgeColor"], GARNET_ERROR_BG)
        self.assertEqual(first["badgeBorder"], GARNET_ERROR_BORDER)


if __name__ == "__main__":
    unittest.main()
