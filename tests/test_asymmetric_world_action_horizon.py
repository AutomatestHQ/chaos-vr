# SPDX-License-Identifier: MIT
"""Unit tests for chaos_vr.asymmetric_world_action_horizon (LLV-CVR-E1)."""
from __future__ import annotations

import math
import pathlib
import sys
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[1]
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))

from chaos_vr.asymmetric_world_action_horizon import (
    blend_boundary_halo,
    build_asymmetric_world_action_mask,
    schedule_rolling_lookahead,
)


class TestAsymmetricWorldActionHorizon(unittest.TestCase):
    def test_world_never_reads_action_tokens(self) -> None:
        m = build_asymmetric_world_action_mask(3, 2)
        for q in range(3):
            self.assertFalse(any(m[q][3:]))

    def test_action_reads_all_world_and_causal_actions(self) -> None:
        m = build_asymmetric_world_action_mask(3, 2)
        self.assertEqual(m[3], [True, True, True, True, False])
        self.assertEqual(m[4], [True, True, True, True, True])

    def test_mask_rejects_invalid_and_oversized_dimensions(self) -> None:
        with self.assertRaises(ValueError):
            build_asymmetric_world_action_mask(0, 2)
        with self.assertRaises(ValueError):
            build_asymmetric_world_action_mask(True, 2)  # type: ignore[arg-type]
        with self.assertRaises(ValueError):
            build_asymmetric_world_action_mask(4000, 200)

    def test_lookahead_within_90hz_budget(self) -> None:
        res = schedule_rolling_lookahead(frame_budget_ms=11.1, lookahead_steps=12, per_step_ms=0.8)
        self.assertTrue(res["within_90hz_budget"])
        over = schedule_rolling_lookahead(frame_budget_ms=11.1, lookahead_steps=12, per_step_ms=0.9251)
        self.assertFalse(over["within_90hz_budget"])

    def test_lookahead_rejects_wrong_s_and_non_finite_timings(self) -> None:
        with self.assertRaises(ValueError):
            schedule_rolling_lookahead(lookahead_steps=8)
        with self.assertRaises(ValueError):
            schedule_rolling_lookahead(frame_budget_ms=math.nan)
        with self.assertRaises(ValueError):
            schedule_rolling_lookahead(per_step_ms=-0.1)

    def test_boundary_halo_blend_requires_2_frames_and_finite_values(self) -> None:
        with self.assertRaises(ValueError):
            blend_boundary_halo([0.0], [1.0], halo_frames=1)
        with self.assertRaises(ValueError):
            blend_boundary_halo([0.0, math.nan], [1.0, 1.0], halo_frames=2)
        b = blend_boundary_halo([0.0, 0.0], [1.0, 1.0], halo_frames=2)
        self.assertEqual(len(b), 2)
        self.assertLess(b[0], b[1])


if __name__ == "__main__":
    unittest.main()
