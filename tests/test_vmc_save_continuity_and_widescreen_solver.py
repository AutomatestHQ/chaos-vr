# SPDX-License-Identifier: MIT
"""Tests for PS2 Memory Card superblock inspector, safe 3-way sync & aspect solver (CSK-CVR-S2)."""
from __future__ import annotations

import math
import os
import pathlib
import struct
import sys
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[1]
BAKER_ROOT = ROOT / "tools" / "rog-baker"
if str(BAKER_ROOT) not in sys.path:
    sys.path.insert(0, str(BAKER_ROOT))

from chaos_vr_baker.vmc_save_continuity_and_widescreen_solver import (
    PS2_MC_MAGIC,
    compute_spare_len,
    inspect_ps2_mc_superblock,
    inspect_psu_metadata,
    plan_three_way_save_sync,
    solve_widescreen_aspect_and_hud_disparity,
)


class TestVmcSaveContinuityAndWidescreen(unittest.TestCase):
    def test_superblock_and_spare_calculation(self) -> None:
        self.assertEqual(compute_spare_len(512), 16)
        buf = bytearray(PS2_MC_MAGIC.ljust(0x28, b"\x00"))
        buf.extend(struct.pack("<H", 512))
        info_ecc = inspect_ps2_mc_superblock(bytes(buf), total_file_size=528 * 16384)
        self.assertTrue(info_ecc.valid)
        self.assertEqual(info_ecc.page_len, 512)
        self.assertEqual(info_ecc.spare_len, 16)
        self.assertTrue(info_ecc.is_ecc_size)

        info_bad = inspect_ps2_mc_superblock(b"NOT_A_CARD")
        self.assertFalse(info_bad.valid)
        with self.assertRaises(ValueError):
            compute_spare_len(0)
        with self.assertRaises(ValueError):
            compute_spare_len(True)  # type: ignore[arg-type]

    def test_psu_metadata_enforces_containment_nofollow_intermediate_symlinks_and_cap(self) -> None:
        with tempfile.TemporaryDirectory() as tmp, tempfile.TemporaryDirectory() as outside:
            ok_file = os.path.join(tmp, "save.psu")
            with open(ok_file, "wb") as f:
                f.write(b"PSU0" + b"\x00" * 124)
            meta = inspect_psu_metadata(ok_file, tmp, max_bytes=1024)
            self.assertEqual(meta["size_bytes"], 128)
            self.assertEqual(meta["header_magic_hex"], "50535530")

            with self.assertRaises(ValueError):
                inspect_psu_metadata(ok_file, tmp, max_bytes=32)

            # Leaf symlink rejected with O_NOFOLLOW
            sym = os.path.join(tmp, "link.psu")
            os.symlink(ok_file, sym)
            with self.assertRaises(OSError):
                inspect_psu_metadata(sym, tmp, max_bytes=1024)

            # Intermediate directory symlink escaping allowed_root rejected with O_NOFOLLOW
            outside_file = os.path.join(outside, "escape.psu")
            with open(outside_file, "wb") as f:
                f.write(b"PSU0" + b"\x00" * 16)
            sym_dir = os.path.join(tmp, "sublink")
            os.symlink(outside, sym_dir)
            with self.assertRaises(OSError):
                inspect_psu_metadata(os.path.join(sym_dir, "escape.psu"), tmp, max_bytes=1024)

            # Directory target rejected (non-regular file)
            sub_dir = os.path.join(tmp, "subdir")
            os.mkdir(sub_dir)
            with self.assertRaises(OSError):
                inspect_psu_metadata(sub_dir, tmp, max_bytes=1024)

            # Traversal and non-string root rejected with ValueError
            with self.assertRaises(ValueError):
                inspect_psu_metadata(os.path.join(tmp, "..", os.path.basename(outside_file)), tmp, max_bytes=1024)
            with self.assertRaises(ValueError):
                inspect_psu_metadata(ok_file, None, max_bytes=1024)  # type: ignore[arg-type]

    def test_three_way_sync_preserves_conflicts(self) -> None:
        plan = plan_three_way_save_sync(
            base_slots={"s1": "h0", "s2": "h0", "s3": "h0"},
            local_slots={"s1": "h1", "s2": "h0", "s3": "hL"},
            remote_slots={"s1": "h0", "s2": "h2", "s3": "hR"},
        )
        self.assertEqual(plan["s1"]["action"], "KEEP_LOCAL")
        self.assertEqual(plan["s2"]["action"], "TAKE_REMOTE")
        self.assertEqual(plan["s3"]["action"], "PRESERVE_BOTH_CONFLICT")
        for bad_key in ("../escape", ".", "   ", "slot\n1"):
            with self.assertRaises(ValueError):
                plan_three_way_save_sync({bad_key: "h0"}, {}, {})

    def test_widescreen_aspect_and_hud_disparity_solver(self) -> None:
        ntsc_16_9 = solve_widescreen_aspect_and_hud_disparity(640, 448, "16:9", base_disparity_deg=1.2)
        pal_21_9 = solve_widescreen_aspect_and_hud_disparity(640, 512, "21:9", base_disparity_deg=1.2)
        self.assertAlmostEqual(ntsc_16_9["horizontal_fov_scale"], 1.3333, places=3)
        self.assertAlmostEqual(pal_21_9["horizontal_fov_scale"], 1.75, places=3)
        self.assertLessEqual(ntsc_16_9["effective_hud_disparity_deg"], 1.45)
        self.assertLess(pal_21_9["hud_disparity_weight"], ntsc_16_9["hud_disparity_weight"])
        with self.assertRaises(ValueError):
            solve_widescreen_aspect_and_hud_disparity(640, 448, "16:9", base_disparity_deg=math.nan)
        with self.assertRaises(ValueError):
            solve_widescreen_aspect_and_hud_disparity(True, 448, "16:9")  # type: ignore[arg-type]


if __name__ == "__main__":
    unittest.main()
