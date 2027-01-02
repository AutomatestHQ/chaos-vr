# SPDX-License-Identifier: MIT
"""Tests for 6-profile controller remapper, DS2 0x73 packer, Back chord & poll replay (CSK-CVR-S1)."""
from __future__ import annotations

import math
import pathlib
import struct
import sys
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[1]
BAKER_ROOT = ROOT / "tools" / "rog-baker"
if str(BAKER_ROOT) not in sys.path:
    sys.path.insert(0, str(BAKER_ROOT))

from chaos_vr_baker.canonical_vr_controller_and_poll_replay import (
    CONTROLLER_PROFILES,
    ChaosVrBackNavigationEngine,
    PadPollReplayCodec,
    PollReplayEntry,
    RemapOptions,
    analog_to_pressure_byte,
    apply_radial_deadzone,
    pack_ds2_0x73_report,
    remap_stick_pair,
)


class TestCanonicalVrControllerAndPollReplay(unittest.TestCase):
    def test_six_profiles_and_radial_deadzone(self) -> None:
        self.assertEqual(len(CONTROLLER_PROFILES), 6)
        self.assertEqual(apply_radial_deadzone(0.10, 0.05, 0.15), (0.0, 0.0))
        x, y = apply_radial_deadzone(1.0, 0.0, 0.15)
        self.assertAlmostEqual(x, 1.0, places=5)
        self.assertAlmostEqual(y, 0.0, places=5)
        with self.assertRaises(ValueError):
            apply_radial_deadzone(0.5, 0.0, 1.0)
        with self.assertRaises(ValueError):
            apply_radial_deadzone(math.nan, 0.0, 0.15)

    def test_stick_swap_and_invert_y(self) -> None:
        opts = RemapOptions(profile="SWITCH_POSITIONAL", stick_swap=True, invert_y="both")
        lx, ly, rx, ry = remap_stick_pair(0.0, 0.5, 0.0, -0.5, opts)
        self.assertGreater(ly, 0.0)
        self.assertLess(ry, 0.0)

    def test_ds2_0x73_packer_isolates_ports_and_trigger_threshold(self) -> None:
        r0 = pack_ds2_0x73_report(0, {"CROSS"}, 0.0, 0.0, 0.0, 0.0, analog_triggers={"L2": 0.6})
        r1 = pack_ds2_0x73_report(1, {"TRIANGLE"}, 0.0, 0.0, 0.0, 0.0, analog_triggers={"L2": 0.2})
        self.assertEqual(r0[0], 0)
        self.assertEqual(r0[1], 0x73)
        self.assertEqual(r1[0], 1)
        self.assertNotEqual(r0[3:5], r1[3:5])
        self.assertEqual(analog_to_pressure_byte(1.0), 0xFF)
        self.assertEqual(analog_to_pressure_byte(0.0), 0x00)
        # L2 bit (8) active-low cleared in r0, set in r1
        self.assertEqual((r0[4] & 0x01), 0)
        self.assertEqual((r1[4] & 0x01), 1)
        with self.assertRaises(ValueError):
            pack_ds2_0x73_report(True, {"CROSS"}, 0.0, 0.0, 0.0, 0.0)  # type: ignore[arg-type]
        with self.assertRaises(ValueError):
            pack_ds2_0x73_report(0, "CROSS", 0.0, 0.0, 0.0, 0.0)
        with self.assertRaises(ValueError):
            pack_ds2_0x73_report(0, {"NONEXISTENT"}, 0.0, 0.0, 0.0, 0.0)
        for bad_triggers in ([], "", 0, False):
            with self.assertRaises(ValueError):
                pack_ds2_0x73_report(0, set(), 0.0, 0.0, 0.0, 0.0, analog_triggers=bad_triggers)  # type: ignore[arg-type]

    def test_back_navigation_dedup_and_exit_toast(self) -> None:
        nav = ChaosVrBackNavigationEngine()
        self.assertEqual(nav.handle_back_chord(1000, at_root=False), "POP_ROUTE")
        self.assertEqual(nav.handle_back_chord(1100, at_root=False), "IGNORE_DEDUP")
        self.assertEqual(nav.handle_back_chord(1300, at_root=True), "SHOW_EXIT_TOAST")
        self.assertEqual(nav.handle_back_chord(2500, at_root=True), "EXIT_APP")
        with self.assertRaises(ValueError):
            nav.handle_back_chord(2400, at_root=True)
        with self.assertRaises(ValueError):
            nav.handle_back_chord(True, at_root=True)  # type: ignore[arg-type]

    def test_poll_replay_codec_roundtrip_and_guards(self) -> None:
        entries = [
            PollReplayEntry(10, 0, 0xFFFF, 128, 128, 128, 128),
            PollReplayEntry(25, 1, 0xBFFF, 200, 128, 128, 128),
        ]
        blob = PadPollReplayCodec.encode(entries)
        self.assertTrue(blob.startswith(b"PS2X_INPUT_SCRIPT"))
        decoded = PadPollReplayCodec.decode(blob)
        self.assertEqual(decoded, entries)

        with self.assertRaises(ValueError):
            PadPollReplayCodec.encode([entries[1], entries[0]])
        with self.assertRaises(ValueError):
            PadPollReplayCodec.encode([PollReplayEntry(10, 2, 0xFFFF, 128, 128, 128, 128)])
        with self.assertRaises(ValueError):
            PadPollReplayCodec.decode(blob + b"\x00")
        huge_count_blob = PadPollReplayCodec.MAGIC + struct.pack("<I", 0xFFFFFFFF)
        with self.assertRaises(ValueError):
            PadPollReplayCodec.decode(huge_count_blob)


if __name__ == "__main__":
    unittest.main()
