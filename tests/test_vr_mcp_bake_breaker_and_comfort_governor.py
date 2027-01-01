# SPDX-License-Identifier: MIT
"""Unit tests for vr_mcp_bake_breaker_and_comfort_governor (#145 / AMX-CVR-E1)."""

from __future__ import annotations

import json
import math
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "tools" / "rog-baker"))
from chaos_vr_baker import vr_mcp_bake_breaker_and_comfort_governor as cvr  # noqa: E402


class TestVrMcpBakeBreakerAndComfortGovernor(unittest.TestCase):
    def test_idempotent_spatial_bake_checkpoint_and_json_roundtrip(self) -> None:
        cp = cvr.SpatialBakeCheckpoint()
        self.assertTrue(cp.should_bake("chunk-01", "sha-a"))
        cp.mark_baked("chunk-01", "sha-a")
        self.assertFalse(cp.should_bake("chunk-01", "sha-a"))
        self.assertTrue(cp.should_bake("chunk-01", "sha-b"))

        raw = cp.to_json()
        restored = cvr.SpatialBakeCheckpoint.from_json(raw)
        self.assertFalse(restored.should_bake("chunk-01", "sha-a"))
        self.assertTrue(restored.should_bake("chunk-02", "sha-a"))

    def test_checkpoint_rejects_traversal_revival_duplicates_and_extra_keys(self) -> None:
        cp = cvr.SpatialBakeCheckpoint()
        for bad_id in (
            "",
            " chunk",
            ".",
            "../escape",
            "dir/chunk",
            "a\\b",
            "bad\nid",
            "bidi\u202eid",
            "c1\x85id",
            "__class__",
            "__proto__",
            "py/reduce",
        ):
            with self.assertRaises(ValueError):
                cp.should_bake(bad_id, "sha-a")
            with self.assertRaises(ValueError):
                cp.mark_baked(bad_id, "sha-a")

        with self.assertRaises(ValueError):
            cvr.SpatialBakeCheckpoint(completed_chunks={"../escape": "sha-a"})
        with self.assertRaises(ValueError):
            cvr.SpatialBakeCheckpoint(completed_chunks={"__class__": "sha-a"})

        nested_revival = json.dumps(
            {
                "schema": "chaosvr.spatial_bake_checkpoint.v1",
                "completed_chunks": {},
                "meta": {"__class__": "os.system"},
            }
        )
        with self.assertRaises(ValueError):
            cvr.SpatialBakeCheckpoint.from_json(nested_revival)

        extra_top_key = json.dumps(
            {
                "schema": "chaosvr.spatial_bake_checkpoint.v1",
                "completed_chunks": {},
                "extra": "untrusted",
            }
        )
        with self.assertRaises(ValueError):
            cvr.SpatialBakeCheckpoint.from_json(extra_top_key)

        duplicate_keys = (
            '{"schema":"chaosvr.spatial_bake_checkpoint.v1",'
            '"completed_chunks":{"chunk-01":"sha-a","chunk-01":"sha-b"}}'
        )
        with self.assertRaises(ValueError):
            cvr.SpatialBakeCheckpoint.from_json(duplicate_keys)

        nan_payload = '{"schema":"chaosvr.spatial_bake_checkpoint.v1","completed_chunks":{"a":NaN}}'
        with self.assertRaises(ValueError):
            cvr.SpatialBakeCheckpoint.from_json(nan_payload)

    def test_circuit_breaker_lifecycle_and_probe_timeout(self) -> None:
        cb = cvr.SpatialBakeCircuitBreaker(failure_threshold=2, cooldown_s=30.0, probe_timeout_s=20.0)
        self.assertEqual(cb.state(0.0), "closed")
        self.assertTrue(cb.allow_request(0.0))

        self.assertEqual(cb.record_failure(1.0), "closed")
        self.assertEqual(cb.record_failure(2.0), "open")
        self.assertEqual(cb.state(10.0), "open")
        self.assertFalse(cb.allow_request(10.0))

        # Late success from pre-trip request must NOT close an open breaker
        self.assertFalse(cb.record_success())
        self.assertEqual(cb.state(10.0), "open")

        # Stale failure while open must NOT extend or shorten cooldown
        self.assertEqual(cb.record_failure(15.0), "open")
        self.assertEqual(cb.state(32.0), "half_open")

        # Half-open grants single probe; if wedged past probe_timeout_s, allows replacement probe
        self.assertTrue(cb.allow_request(32.0))
        tok1 = cb.active_probe_token
        self.assertIsNotNone(tok1)
        self.assertFalse(cb.allow_request(40.0))
        # Expired/timed-out probe1 cannot close breaker via now_s or after replacement probe2
        self.assertFalse(cb.record_success(now_s=52.0, probe_token=tok1))
        self.assertTrue(cb.allow_request(52.0))
        tok2 = cb.active_probe_token
        self.assertNotEqual(tok1, tok2)
        self.assertFalse(cb.record_success(now_s=53.0, probe_token=tok1))

        # Clock-skewed failure (now_s < probe_started) must NOT zero cooldown
        self.assertEqual(cb.record_failure(10.0, probe_token=tok2), "open")
        self.assertEqual(cb.state(52.0), "open")
        self.assertFalse(cb.allow_request(60.0))

        # Successful probe after cooldown closes breaker
        self.assertTrue(cb.allow_request(82.0))
        tok3 = cb.active_probe_token
        self.assertTrue(cb.record_success(now_s=83.0, probe_token=tok3))
        self.assertEqual(cb.state(84.0), "closed")
        self.assertTrue(cb.allow_request(84.0))

    def test_quest3_comfort_pass_all_refresh_rates_and_exact_72hz_boundary(self) -> None:
        for hz, ms in ((72, 13.88), (90, 10.5), (120, 8.0)):
            errs = cvr.evaluate_quest3_comfort(
                refresh_hz=hz,
                frame_time_ms=ms,
                vergence_m=1.2,
                disparity_deg=1.0,
                flash_hz=0.5,
                world_horizon_locked=True,
                rog_vram_mib=4600,
                chunk_deadline_s=45.0,
            )
            self.assertEqual(errs, [])

        over_72 = cvr.evaluate_quest3_comfort(
            refresh_hz=72,
            frame_time_ms=13.89,
            vergence_m=1.2,
            disparity_deg=1.0,
            flash_hz=0.5,
            world_horizon_locked=True,
            rog_vram_mib=4600,
            chunk_deadline_s=45.0,
        )
        self.assertEqual(over_72, ["FRAME_BUDGET_EXCEEDED"])

    def test_quest3_comfort_violations_and_reduced_motion(self) -> None:
        errs = cvr.evaluate_quest3_comfort(
            refresh_hz=120,
            frame_time_ms=12.0,
            vergence_m=0.2,
            disparity_deg=2.2,
            flash_hz=4.5,
            world_horizon_locked=False,
            rog_vram_mib=5000,
            chunk_deadline_s=90.0,
        )
        self.assertEqual(len(errs), 7)

        rm_both = cvr.evaluate_quest3_comfort(
            refresh_hz=90,
            frame_time_ms=9.0,
            vergence_m=1.2,
            disparity_deg=0.8,
            flash_hz=4.5,
            world_horizon_locked=True,
            rog_vram_mib=4000,
            chunk_deadline_s=30.0,
            prefers_reduced_motion=True,
        )
        self.assertIn("WCAG_231_FLASH_VIOLATION", rm_both)
        self.assertIn("REDUCED_MOTION_FLASH_VIOLATION", rm_both)

    def test_quest3_comfort_rejects_nan_bool_and_negatives(self) -> None:
        with self.assertRaises(ValueError):
            cvr.evaluate_quest3_comfort(
                refresh_hz=90,
                frame_time_ms=math.nan,
                vergence_m=1.2,
                disparity_deg=0.5,
                flash_hz=0.0,
                world_horizon_locked=True,
                rog_vram_mib=4000,
                chunk_deadline_s=10.0,
            )
        with self.assertRaises(ValueError):
            cvr.evaluate_quest3_comfort(
                refresh_hz=True,  # type: ignore[arg-type]
                frame_time_ms=5.0,
                vergence_m=1.2,
                disparity_deg=0.5,
                flash_hz=0.0,
                world_horizon_locked=True,
                rog_vram_mib=4000,
                chunk_deadline_s=10.0,
            )
        neg_errs = cvr.evaluate_quest3_comfort(
            refresh_hz=60,
            frame_time_ms=-1.0,
            vergence_m=1.2,
            disparity_deg=-0.5,
            flash_hz=-0.1,
            world_horizon_locked=True,
            rog_vram_mib=-10,
            chunk_deadline_s=-5.0,
        )
        self.assertIn("UNSUPPORTED_REFRESH_HZ", neg_errs)
        self.assertIn("FRAME_BUDGET_EXCEEDED", neg_errs)
        self.assertEqual(len(neg_errs), 6)

    def test_voxel_emerald_palette_and_caliber_async_action(self) -> None:
        self.assertTrue(cvr.validate_voxel_emerald_palette("#3C8527", "#4ADE32"))
        self.assertFalse(cvr.validate_voxel_emerald_palette("#3C8527\n", "#4ADE32\r\n"))
        self.assertFalse(cvr.validate_voxel_emerald_palette("#000000", "#4ADE32"))
        self.assertFalse(
            cvr.validate_voxel_emerald_palette("#3C8527", "#4ADE32", cta_text_hex="#4ADE32")
        )
        legacy_blue = "#" + bytes((0x00, 0x55, 0x96)).hex().upper()
        self.assertFalse(cvr.validate_voxel_emerald_palette(legacy_blue, "#4ADE32"))

        std = cvr.build_caliber_async_action_contract(prefers_reduced_motion=False)
        self.assertTrue(std["no_parent_container_scale"])
        self.assertEqual(std["press_scale"], 0.97)
        self.assertEqual(std["optical_swap_ms"], 180)

        rm = cvr.build_caliber_async_action_contract(prefers_reduced_motion=True)
        self.assertEqual(rm["press_scale"], 1.0)
        self.assertEqual(rm["optical_swap_ms"], 0)
        self.assertEqual(rm["confirm_pulse_ms"], 0)


if __name__ == "__main__":
    unittest.main()
