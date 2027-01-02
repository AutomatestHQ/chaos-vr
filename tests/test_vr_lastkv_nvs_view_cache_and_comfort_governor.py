# SPDX-License-Identifier: MIT
"""Unit tests for Chaos VR 1-layer NVS view-cache & Quest 3 comfort governor (LKV-CVR-E1)."""
from __future__ import annotations

import math
import pathlib
import sys
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[1]
BAKER_ROOT = ROOT / "tools" / "rog-baker"
if str(BAKER_ROOT) not in sys.path:
    sys.path.insert(0, str(BAKER_ROOT))

from chaos_vr_baker import vr_lastkv_nvs_view_cache_and_comfort_governor as cvr


class TestVrLastKvNvsGovernor(unittest.TestCase):
    def test_clean_first_party_nvs_bake_fits_rog_4740_mib(self) -> None:
        res = cvr.plan_vr_nvs_view_cache(context_views=32, target_preview_views=8)
        self.assertTrue(res["ok"])
        self.assertLessEqual(res["total_rog_vram_mib"], 4740)
        self.assertEqual(res["committed_context_views_after_preview"], 32)
        self.assertGreaterEqual(res["compression_ratio"], 20.0)

    def test_blocks_dl3dv_objaverse_and_imagenet_vgg19(self) -> None:
        res = cvr.plan_vr_nvs_view_cache(
            context_views=16,
            target_preview_views=4,
            supervision_loss="imagenet_vgg19",
            dataset_source="dl3dv_10k",
        )
        self.assertFalse(res["ok"])
        self.assertEqual(len(res["reasons"]), 2)

        for evasive_ds in (
            "LastKV-NVS-Obja\u200bverse",
            "\uff24\uff2c\uff13\uff24\uff36-10K",
            "d\u0301l3dv_10k",
            "\u00f3bjaverse",
            "obja\u00adverse",
            "dl3\u2060dv",
            "dl/3dv",
            "obja/verse",
        ):
            evasion = cvr.plan_vr_nvs_view_cache(
                context_views=16,
                target_preview_views=4,
                supervision_loss="vgg-19",
                dataset_source=evasive_ds,
            )
            self.assertFalse(evasion["ok"], msg=evasive_ds)
            self.assertEqual(len(evasion["reasons"]), 2, msg=evasive_ds)

    def test_zero_preview_views_does_not_overallocate_transient_slot(self) -> None:
        res0 = cvr.plan_vr_nvs_view_cache(context_views=16, target_preview_views=0)
        res1 = cvr.plan_vr_nvs_view_cache(context_views=16, target_preview_views=1)
        self.assertTrue(res0["ok"])
        self.assertEqual(res0["shared_1l_kv_mib"], 192.0)
        self.assertEqual(res1["shared_1l_kv_mib"], 204.0)

    def test_blocks_comfort_and_coppa_violations(self) -> None:
        res = cvr.plan_vr_nvs_view_cache(
            context_views=16,
            target_preview_views=2,
            vergence_m=0.25,
            disparity_deg=2.1,
            pulse_hz=4.5,
            coppa_egress_bytes=12,
        )
        self.assertFalse(res["ok"])
        self.assertIn("VERGENCE_OUTSIDE_COMFORT_ZONE", res["reasons"])
        self.assertIn("COPPA_ZERO_EGRESS_VIOLATION", res["reasons"])

    def test_blocks_vram_overflow_sync_nvs_and_nan(self) -> None:
        res = cvr.plan_vr_nvs_view_cache(context_views=600, target_preview_views=1, resolution_px=1024)
        self.assertFalse(res["ok"])
        self.assertTrue(any("ROG_VRAM_EXCEEDED" in r for r in res["reasons"]))

        bad = cvr.plan_vr_nvs_view_cache(
            context_views=8,
            target_preview_views=1,
            vergence_m=math.nan,
            disparity_deg=math.nan,
            pulse_hz=-1.0,
            synchronous_headset_nvs=True,
        )
        self.assertFalse(bad["ok"])
        self.assertIn("SYNCHRONOUS_HEADSET_NVS_FORBIDDEN", bad["reasons"])
        self.assertIn("VERGENCE_OUTSIDE_COMFORT_ZONE", bad["reasons"])
        self.assertIn("BINOCULAR_DISPARITY_EXCEEDED", bad["reasons"])
        self.assertIn("WCAG_231_PULSE_HZ_EXCEEDED", bad["reasons"])

        with self.assertRaises(ValueError):
            cvr.plan_vr_nvs_view_cache(context_views=8, target_preview_views=1, resolution_px=4, patch_size=8)


if __name__ == "__main__":
    unittest.main()
