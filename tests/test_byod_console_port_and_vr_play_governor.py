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
        for bad_serial, bad_c1, bad_c2 in (
            ("SLUS-20312\nEVIL", "DEADBEEF", "12345678"),
            ("SLUS-20312\n", "DEADBEEF", "12345678"),
            ("SLUS-20312", "DEADBEEF\r\n", "12345678"),
            ("SLUS-20312", "DEADBEEF", " 12345678\t"),
            ("SLUS-\u0662\u0660\u0663\u0661\u0662", "DEADBEEF", "12345678"),
            ("SLUS-\uff12\uff10\uff13\uff11\uff12", "DEADBEEF", "12345678"),
        ):
            ok_bad, _ = verify_byod_serial_and_dual_crc(bad_serial, bad_c1, bad_c2)
            self.assertFalse(ok_bad, msg=(bad_serial, bad_c1, bad_c2))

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
            {"path": "a.iso.gz", "spdx": "MIT"},
            {"path": "scph10000.bios.zip", "spdx": "MIT"},
            {"path": "dump.chd.bak", "spdx": "MIT"},
            {"path": "game.iso:Zone.Identifier", "spdx": "MIT"},
            {"path": "", "spdx": "MIT"},
            {"path": "c1.py", "spdx": "GPLv3"},
            {"path": "c2.py", "spdx": "AGPLv3"},
            {"path": "c3.py", "spdx": "GPL-2.0-or-later"},
            {"path": "c4.py", "spdx": "GPL_3.0"},
            {"path": "c5.py", "spdx": "GPL 3.0"},
            {"path": "c6.py", "spdx": ""},
            {"path": ".iso", "spdx": "MIT"},
        ])
        self.assertEqual(len(compound), 15)
        # LGPL-2.1+ remains permitted (distinct from GPL/AGPL)
        self.assertEqual(
            check_process_isolation_firewall([
                {"path": "ffmpeg_bridge.py", "spdx": "LGPL-2.1-only"},
                {"path": "ffmpeg_bridge_next.py", "spdx": "LGPL-2.1-or-later"},
            ]),
            (),
        )

    def test_firewall_blocks_issue_194_unicode_fusion_and_unverified_spdx(self) -> None:
        bypass_cases = [
            {"path": "game.iso\uff0etxt", "spdx": "MIT"},
            {"path": "game.iso\u3002txt", "spdx": "MIT"},
            {"path": "game.iso\uff61txt", "spdx": "MIT"},
            {"path": "game.iso\u2024txt", "spdx": "MIT"},
            {"path": "game.\uff49\uff53\uff4f", "spdx": "MIT"},
            {"path": "game.i\u0301so.txt", "spdx": "MIT"},
            {"path": "game.i\u200bso", "spdx": "MIT"},
            {"path": "game.i\ufe0fso", "spdx": "MIT"},
            {"path": "game.i\u034fso", "spdx": "MIT"},
            {"path": "game.iso\ufe0f", "spdx": "MIT"},
            {"path": "game.iso\uff1aZone.Identifier", "spdx": "MIT"},
            {"path": "dump.iso/clean.txt", "spdx": "MIT"},
            {"path": "dir/ .iso", "spdx": "MIT"},
            {"path": "dir/ .iso.txt", "spdx": "MIT"},
            {"path": "dir/\u3000.bios", "spdx": "MIT"},
            {"path": "dir/ . .iso", "spdx": "MIT"},
            {"path": "../profiles/pad.json", "spdx": "MIT"},
            {"path": "dir/...", "spdx": "MIT"},
            {"path": "dir/", "spdx": "MIT"},
            {"path": "dir/  ", "spdx": "MIT"},
            {"path": "clean.txt", "spdx": "DUALGPL"},
            {"path": "clean.txt", "spdx": "DUAL-GPL-3.0"},
            {"path": "clean.txt", "spdx": "CC-BY-NC-4.0"},
            {"path": "clean.txt", "spdx": "SSPL-1.0"},
            {"path": "clean.txt", "spdx": "MIT AND G\u200bPL-3.0"},
            {"path": "clean.txt", "spdx": "MIT AND G\ufe0fPL-3.0"},
            {"path": "clean.txt", "spdx": "NOASSERTION"},
            {"path": "clean.txt", "spdx": "MIT\n"},
            {"path": "...", "spdx": "MIT"},
        ]
        for asset in bypass_cases:
            with self.subTest(asset=asset):
                errs = check_process_isolation_firewall([asset])
                self.assertGreaterEqual(len(errs), 1, msg=f"expected firewall block for {asset!r}")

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
