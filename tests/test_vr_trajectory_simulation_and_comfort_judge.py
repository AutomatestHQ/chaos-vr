# SPDX-License-Identifier: MIT
"""Unit tests for vr_trajectory_simulation_and_comfort_judge."""
from __future__ import annotations

import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "tools" / "rog-baker"))
from chaos_vr_baker import vr_trajectory_simulation_and_comfort_judge as mod


class TestVrComfortJudge(unittest.TestCase):
    def test_comfort_pass_within_90hz_and_vram(self) -> None:
        frames = [
            mod.VrFrameSpan("newcomer", 8.2, "teleport", 3800, False),
            mod.VrFrameSpan("veteran", 9.1, "snap_turn", 4100, False),
        ]
        res = mod.judge_vr_comfort_trajectory(frames)
        self.assertEqual(res["verdict"], "PASS")
        self.assertLessEqual(res["peak_vram_mib"], 4740)

    def test_detects_motion_sickness_loop_and_frame_drop(self) -> None:
        frames = [
            mod.VrFrameSpan("newcomer", 12.4, "smooth", 4800, True),
            mod.VrFrameSpan("newcomer", 10.2, "smooth", 4600, True),
        ]
        res = mod.judge_vr_comfort_trajectory(frames)
        self.assertEqual(res["verdict"], "FAIL")
        self.assertTrue(any("frame_drop" in r for r in res["reasons"]))
        self.assertTrue(any("vram_exceeded" in r for r in res["reasons"]))
        self.assertTrue(any("atql_motion_sickness_loop" in r for r in res["reasons"]))


if __name__ == "__main__":
    unittest.main()
