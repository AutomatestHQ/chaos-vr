# SPDX-License-Identifier: MIT
"""Unit tests for vr_dory2_frame_coupled_loop_governor (DRY-CVR-E1)."""
from __future__ import annotations

import math
import pathlib
import sys
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[1]
BAKER_ROOT = ROOT / "tools" / "rog-baker"
if str(BAKER_ROOT) not in sys.path:
    sys.path.insert(0, str(BAKER_ROOT))

from chaos_vr_baker import vr_dory2_frame_coupled_loop_governor as vr


class TestVrDory2LoopGovernor(unittest.TestCase):
    def test_monotonic_loop_shedding_across_refresh_rates(self) -> None:
        steps = {1: 1.2, 2: 2.1, 3: 3.0, 4: 3.8}
        hi = vr.schedule_vr_companion_loops(refresh_hz=72, render_time_ms=9.5, loop_step_ms=steps, rog_vram_mib=3418)
        self.assertEqual((hi["loops"], hi["kv_mode"], hi["draft_width"]), (4, "last_loop", 3))
        mid = vr.schedule_vr_companion_loops(refresh_hz=90, render_time_ms=8.5, loop_step_ms=steps, rog_vram_mib=3418)
        self.assertEqual((mid["loops"], mid["draft_width"]), (2, 0))
        tight = vr.schedule_vr_companion_loops(refresh_hz=120, render_time_ms=6.9, loop_step_ms=steps, rog_vram_mib=3418)
        self.assertEqual((tight["loops"], tight["draft_width"]), (1, 0))

    def test_enforces_comfort_vram_coppa_legacy_blue_and_nan(self) -> None:
        steps = {1: 1.0, 2: 1.8, 3: 2.5, 4: 3.2}
        for bad in (
            {"refresh_hz": 60},
            {"refresh_hz": True},
            {"rog_vram_mib": 4900},
            {"vergence_m": 0.25},
            {"vergence_m": math.nan},
            {"pulse_hz": 4.0},
            {"pulse_hz": math.nan},
            {"audio_dba": math.nan},
            {"coppa_egress_bytes": 1},
            {"palette_hex": "#" + bytes((0x00, 0x55, 0x96)).hex()},
            {"palette_hex": " #3C8527 "},
            {"render_time_ms": 10.5},  # K=1 (1.0 ms) exceeds remaining 0.611 ms headroom at 90 Hz
            {"loop_step_ms": {1: 5.0, 2: 3.0, 3: 2.0, 4: 1.0}},
            {"loop_step_ms": {True: 1.0, 2: 2.0, 3: 3.0, 4: 4.0}},
        ):
            kw = {"refresh_hz": 90, "render_time_ms": 6.0, "loop_step_ms": steps, "rog_vram_mib": 3418}
            kw.update(bad)
            with self.assertRaises(ValueError):
                vr.schedule_vr_companion_loops(**kw)  # type: ignore[arg-type]


if __name__ == "__main__":
    unittest.main()
