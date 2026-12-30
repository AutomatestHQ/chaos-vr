# SPDX-License-Identifier: MIT
"""Unit tests for strata_pcvr_vram_co_residency_planner."""
from __future__ import annotations

import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "tools" / "rog-baker"))
from chaos_vr_baker.strata_pcvr_vram_co_residency_planner import (
    PCVR_RESERVE_MIB,
    plan_pcvr_strata_co_residency,
)


class TestPcvrCoResidencyPlanner(unittest.TestCase):
    def test_co_resident_90hz_bounds_strata_to_4240_mib(self) -> None:
        p = plan_pcvr_strata_co_residency(pcvr_active=True, vr_frame_time_ms=8.2)
        self.assertEqual(p.mode, "CO_RESIDENT_THROTTLED")
        self.assertEqual(p.pcvr_vram_reserve_mib, PCVR_RESERVE_MIB)
        self.assertEqual(p.strata_vram_budget_mib, 4240)
        self.assertEqual(p.adapt_swaps, 32)
        self.assertTrue(p.within_cap)

    def test_jitter_over_9_5ms_offloads_to_op13(self) -> None:
        p = plan_pcvr_strata_co_residency(pcvr_active=True, vr_frame_time_ms=10.1)
        self.assertEqual(p.mode, "OFFLOAD_OP13_ZERO_VRAM")
        self.assertEqual(p.strata_vram_budget_mib, 0)
        self.assertEqual(p.active_endpoint, "http://127.0.0.1:18083")

    def test_llm_only_uses_default_rog_budget(self) -> None:
        p = plan_pcvr_strata_co_residency(pcvr_active=False, vr_frame_time_ms=0.0)
        self.assertEqual(p.mode, "LLM_ONLY")
        self.assertEqual(p.strata_vram_budget_mib, 4367)
        self.assertEqual(p.pcvr_vram_reserve_mib, 0)


if __name__ == "__main__":
    unittest.main()
