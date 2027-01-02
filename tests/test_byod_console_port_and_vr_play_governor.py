# SPDX-License-Identifier: MIT
"""Tests for Dual-Path PlayStation VR Mode governor & comfort invariants (CSK-CVR-E1)."""
from __future__ import annotations

import math
import pathlib
import sys
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[1]
BAKER_ROOT = ROOT / "tools" / "rog-baker"
if str(BAKER_ROOT) not in sys.path:
    sys.path.insert(0, str(BAKER_ROOT))

from chaos_vr_baker.byod_console_port_and_vr_play_governor import (
    VOXEL_EMERALD_PALETTE,
    check_process_isolation_firewall,
    evaluate_vr_play_governor,
    verify_byod_serial_and_dual_crc,
)

LEGACY_BLUE = "#" + "005596"


def _base_spec(**overrides):
    spec = {
        "mode": "BYOD_STATIC_RECOMP_ROG_RELAY",
        "serial": "SLUS-20312",
        "crc32_std": "A1B2C3D4",
        "crc_pnach": "0F1E2D3C",
        "assets": [{"path": "profiles/pad.json", "spdx": "MIT"}],
        "refresh_hz": 90,
        "guest_cpu_gs_fps": 60.0,
        "rog_vram_mib": 4200,
        "async_atw_frame_hold": True,
        "vergence_depth_m": 1.25,
        "hud_focal_m": 1.75,
        "binocular_disparity_deg": 1.10,
        "flash_hz": 1.5,
        "spl_dba": 76.0,
        "true_peak_dbtp": -1.4,
        "reduced_motion_snap_ms": 0.0,
        "palette": list(VOXEL_EMERALD_PALETTE.values()),
    }
    spec.update(overrides)
    return spec


class TestByodConsolePortGovernor(unittest.TestCase):
    def test_rog_relay_passes_within_vram_cap(self) -> None:
        res = evaluate_vr_play_governor(_base_spec(rog_vram_mib=4740))
        self.assertTrue(res.ok, msg=res.violations)

    def test_rog_relay_rejects_over_vram_cap(self) -> None:
        res = evaluate_vr_play_governor(_base_spec(rog_vram_mib=4800))
        self.assertFalse(res.ok)

    def test_android_vd_requires_async_atw_when_fps_below_refresh(self) -> None:
        bad = evaluate_vr_play_governor(
            _base_spec(
                mode="BYOD_STATIC_RECOMP_ANDROID_VD",
                guest_cpu_gs_fps=60.0,
                refresh_hz=90,
                async_atw_frame_hold=False,
            )
        )
        self.assertFalse(bad.ok)
        self.assertTrue(bad.atw_required)

        good = evaluate_vr_play_governor(
            _base_spec(
                mode="BYOD_STATIC_RECOMP_ANDROID_VD",
                guest_cpu_gs_fps=60.0,
                refresh_hz=90,
                async_atw_frame_hold=True,
            )
        )
        self.assertTrue(good.ok, msg=good.violations)
        self.assertTrue(good.atw_required)

    def test_serial_and_dual_crc_verification(self) -> None:
        for s in ("SLUS-20312", "SCUS-97102", "SLES-50358", "SCES-50878", "SLPS-25088", "SLUS_203.12"):
            ok, errs = verify_byod_serial_and_dual_crc(s, "DEADBEEF", "12345678")
            self.assertTrue(ok, msg=errs)
        ok, _ = verify_byod_serial_and_dual_crc("XXXX-00000", "BAD", "123")
        self.assertFalse(ok)
        ok_nl, _ = verify_byod_serial_and_dual_crc("SLUS-20312\nEVIL", "DEADBEEF", "12345678")
        self.assertFalse(ok_nl)

    def test_firewall_blocks_binary_extensions_and_copyleft(self) -> None:
        errs = check_process_isolation_firewall([
            {"path": "a.iso", "spdx": "MIT"},
            {"path": "b.chd", "spdx": "MIT"},
            {"path": "c.cso", "spdx": "MIT"},
            {"path": "d.elf", "spdx": "MIT"},
            {"path": "e.irx", "spdx": "MIT"},
            {"path": "f.bios", "spdx": "MIT"},
            {"path": "g.c", "spdx": "GPL-3.0-only"},
            {"path": "h.py", "spdx": "AGPL-3.0"},
        ])
        self.assertEqual(len(errs), 8)
        compound = check_process_isolation_firewall([
            {"path": "x.py", "spdx": "MIT OR GPL-3.0-or-later"},
            {"path": "y.tm2", "spdx": "MIT"},
            {"path": "z.iso\x00.txt", "spdx": "MIT"},
        ])
        self.assertEqual(len(compound), 3)

    def test_comfort_and_legacy_blue_violations(self) -> None:
        res = evaluate_vr_play_governor(_base_spec(
            refresh_hz=60,
            vergence_depth_m=3.1,
            hud_focal_m=2.0,
            binocular_disparity_deg=2.0,
            flash_hz=5.0,
            spl_dba=88.0,
            true_peak_dbtp=-0.2,
            reduced_motion_snap_ms=120.0,
            palette=[LEGACY_BLUE, "#FFFFFF"],
        ))
        self.assertFalse(res.ok)
        self.assertGreaterEqual(len(res.violations), 9)

    def test_rejects_nan_bool_and_coppa_egress(self) -> None:
        res = evaluate_vr_play_governor(_base_spec(
            binocular_disparity_deg=math.nan,
            flash_hz=math.nan,
            spl_dba=math.nan,
            true_peak_dbtp=math.nan,
            rog_vram_mib=True,
            coppa_egress_bytes=1,
        ))
        self.assertFalse(res.ok)
        self.assertGreaterEqual(len(res.violations), 6)


if __name__ == "__main__":
    unittest.main()
