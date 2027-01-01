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
    DARK_CANVAS,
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
            "reason": "REASON_LOW_MEMORY owner@example.com /home/bob/app",
            "status": -9,
            "pssKb": 512000,
            "rssKb": 614400,
            "description": (
                'crash user tester@example.com from 10.0.0.42 and [fe80::1]:8443 '
                'Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.payload.sig '
                'Authorization: Basic dXNlcjpwYXNz '
                '{"access_token": "accSecret1", "password": "pwSecret2"} '
                "C:/Users/alice/vr/scene.vk at /home/alice/vr/scene.vk"
            ),
        }
        mapped = map_application_exit_info(rec)
        self.assertTrue(mapped["piiScrubbed"])
        self.assertEqual(mapped["status"], -9)
        for leaked in (
            "owner@example.com",
            "bob",
            "tester@example.com",
            "10.0.0.42",
            "fe80::1",
            "eyJhbGciOiJIUzI1NiJ9",
            "dXNlcjpwYXNz",
            "accSecret1",
            "pwSecret2",
            "alice",
        ):
            self.assertNotIn(leaked, str(mapped["description"]))
            self.assertNotIn(leaked, str(mapped["reason"]))
        fp = map_exit_info_to_error_fp(rec)
        self.assertEqual(len(fp), 16)
        self.assertEqual(mapped["errorFp"], fp)

        # Standalone JWT and reason-only PII also scrubbed and flagged.
        reason_only = map_application_exit_info({"reason": "fail user@example.com", "description": "eyJhbGciOiJIUzI1NiJ9.abc.def"})
        self.assertTrue(reason_only["piiScrubbed"])
        self.assertNotIn("user@example.com", str(reason_only["reason"]))
        self.assertNotIn("eyJhbGciOiJIUzI1NiJ9", str(reason_only["description"]))

        # R2 regressions: unbracketed compressed IPv6, underscore-prefixed secret keys, and timestamp preservation.
        r2_rec = map_application_exit_info(
            {
                "reason": "peer fe80::1 and 2001:db8:85a3::8a2e:370:7334",
                "description": (
                    "crash at 12:34:56 in std::vector peer 2001:db8::1 "
                    "TUNNEL_TOKEN=tokVal123 auth_token=authVal456 user_password=pwVal789 "
                    "session_id=sessVal111 x_api_key=keyVal222"
                ),
            }
        )
        self.assertTrue(r2_rec["piiScrubbed"])
        for leaked in (
            "fe80::1",
            "2001:db8:85a3::8a2e:370:7334",
            "2001:db8::1",
            "tokVal123",
            "authVal456",
            "pwVal789",
            "sessVal111",
            "keyVal222",
        ):
            self.assertNotIn(leaked, str(r2_rec["description"]))
            self.assertNotIn(leaked, str(r2_rec["reason"]))
        self.assertIn("12:34:56", str(r2_rec["description"]))
        self.assertIn("std::vector", str(r2_rec["description"]))

    def test_unknown_layer_and_non_mapping_exit_records_fail_closed(self) -> None:
        with self.assertRaises(ValueError):
            build_vr_dashboard_telemetry(
                build_id="vr-build-unknown",
                layer_results={**{layer: True for layer in PYRAMID_LAYERS}, "L5_SECURITY": False},
                refresh_hz=90,
                p99_frame_ms=9.5,
                rog_vram_used_mib=2500,
            )
        for bad_exits in ("bad-string", ["not-a-mapping"]):
            with self.assertRaises(ValueError):
                build_vr_dashboard_telemetry(
                    build_id="vr-build-bad-exit",
                    layer_results={layer: True for layer in PYRAMID_LAYERS},
                    refresh_hz=90,
                    p99_frame_ms=9.5,
                    rog_vram_used_mib=2500,
                    exit_info_records=bad_exits,  # type: ignore[arg-type]
                )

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
        self.assertEqual(qg["badges"]["passDarkSurface"], DARK_CANVAS)
        self.assertEqual(qg["badges"]["failBg"], GARNET_ERROR_BG)
        self.assertEqual(qg["badges"]["failBorder"], GARNET_ERROR_BORDER)
        first = json.loads(out["eventsNdjsonLines"][0])
        self.assertEqual(first["badgeColor"], VOXEL_EMERALD_DARK)
        self.assertEqual(first["badgeBorder"], DARK_CANVAS)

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
