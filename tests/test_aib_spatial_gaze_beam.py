# SPDX-License-Identifier: MIT
"""Unit tests for 120 Hz ATW-safe spatial gaze BorderBeam baker."""

from __future__ import annotations

import math
from pathlib import Path
import sys
import unittest

_BAKER_ROOT = str(Path(__file__).resolve().parents[1] / "tools" / "rog-baker")
if _BAKER_ROOT not in sys.path:
    sys.path.insert(0, _BAKER_ROOT)

from chaos_vr_baker import aib_spatial_gaze_beam as beam  # noqa: E402


class TestAibSpatialGazeBeam(unittest.TestCase):
    def test_bake_and_baseline_guards(self) -> None:
        tone = [math.sin(2 * math.pi * 200 * i / 16000) for i in range(160)]
        frame = beam.bake_frame(60, 1.9, tone, 4096, False)
        self.assertEqual(
            (
                frame["hz"],
                frame["phase"],
                frame["wave_deg"],
                frame["palette"]["emerald_dark"],  # type: ignore[index]
            ),
            (120.0, 0.25, 0.8, "#3C8527"),
        )
        self.assertTrue(frame["atw_safe"])
        self.assertGreater(frame["voice"], 0.1)  # type: ignore[arg-type]
        self.assertEqual(beam.clamp_deg(0.7, True), 0.0)
        self.assertEqual(beam.clamp_deg(-1.9, False), -0.8)
        with self.assertRaises(ValueError):
            beam.bake_frame(0, 0.2, [], 4741)

    def test_palette_copy_is_isolated(self) -> None:
        frame = beam.bake_frame(0, 0.0, [])
        palette = frame["palette"]
        assert isinstance(palette, dict)
        palette["emerald_dark"] = "#000000"
        self.assertEqual(beam.PALETTE["emerald_dark"], "#3C8527")

    def test_spdx_allows_permissive_and_lgpl(self) -> None:
        for lic in (
            "MIT",
            "Apache-2.0",
            "BSD-2-Clause",
            "BSD-3-Clause",
            "ISC",
            "LGPL-2.1+",
            "LGPL-2.1-or-later",
            "LGPLv2.1",
            "CC0-1.0",
        ):
            with self.subTest(lic=lic):
                self.assertIsNone(beam.assert_spdx(lic))

    def test_spdx_blocks_firewalled_obfuscated_and_copyleft(self) -> None:
        blocked_cases: tuple[object, ...] = (
            "Libraries.dev-Model-1.8",
            "libraries dev model 1 8",
            "Bencho-Pro",
            "b\u00e9ncho pro",
            "cuelume",
            "David Feldman",
            "charles-unslop",
            "paper.shaders",
            "CC-BY-4.0",
            "CC-BY-SA-4.0",
            "NOASSERTION",
            "unverified",
            "proprietary",
            "fal.ai",
            "model.mfxl",
            "MoodRecognition.json",
            "All Rights Reserved",
            "GPL-2.0",
            "GPL-3.0-only",
            "AGPL-3.0",
            "SSPL-1.0",
            "G-P-L-3.0",
            "LGPL-2.1+ AND GPL-3.0",
            "DUAL-GPL-3.0",
            "FULL-GPL-3.0",
            "COMMERCIAL-GPL-2.0",
            "LINUX-KERNEL-GPL-2.0",
            "MIT OR OFFICIAL-GPL-3.0",
            "AL-GPL-3.0",
            "",
            "   ",
            "MIT\x00",
            "MIT\u202e",
            "MIT\u200b",
            123,
            None,
        )
        for bad in blocked_cases:
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                beam.assert_spdx(bad)  # type: ignore[arg-type]

    def test_clamp_deg_validation(self) -> None:
        self.assertEqual(math.copysign(1.0, beam.clamp_deg(-0.0)), 1.0)
        for bad_deg in (True, False, float("nan"), float("inf"), float("-inf"), 10**400, "0.2"):
            with self.subTest(deg=bad_deg), self.assertRaises(ValueError):
                beam.clamp_deg(bad_deg)  # type: ignore[arg-type]
        for bad_flag in (0, 1, "false", None):
            with self.subTest(flag=bad_flag), self.assertRaises(ValueError):
                beam.clamp_deg(0.2, bad_flag)  # type: ignore[arg-type]

    def test_goertzel_ring_validation(self) -> None:
        self.assertEqual(beam.goertzel_ring([]), 0.0)
        self.assertEqual(beam.goertzel_ring((0.0, 0.0, 0.0)), 0.0)
        huge_tone = [1e200 * math.sin(2 * math.pi * 200 * i / 16000) for i in range(160)]
        self.assertEqual(beam.goertzel_ring(huge_tone), 1.0)
        self.assertGreaterEqual(beam.goertzel_ring([0.5, -0.5, 0.5, -0.5], sr=1e308, f=5e307), 0.0)
        for bad_x in ("abc", b"\x00\x01", bytearray(b"\x00"), {0.1, 0.2}, 42):
            with self.subTest(x=bad_x), self.assertRaises(ValueError):
                beam.goertzel_ring(bad_x)  # type: ignore[arg-type]
        for bad_sample in (True, False, float("nan"), float("inf"), "1.0"):
            with self.subTest(sample=bad_sample), self.assertRaises(ValueError):
                beam.goertzel_ring([0.0, bad_sample])  # type: ignore[list-item]
        for bad_sr in (0.0, -16000.0, float("nan"), float("inf"), True):
            with self.subTest(sr=bad_sr), self.assertRaises(ValueError):
                beam.goertzel_ring([0.1], sr=bad_sr)  # type: ignore[arg-type]
        for bad_f in (-1.0, 8001.0, float("nan"), float("inf"), False):
            with self.subTest(f=bad_f), self.assertRaises(ValueError):
                beam.goertzel_ring([0.1], sr=16000.0, f=bad_f)  # type: ignore[arg-type]

    def test_bake_frame_rejects_invalid_idx_and_vram(self) -> None:
        huge_idx_frame = beam.bake_frame(10**400, 0.1, [])
        self.assertEqual(huge_idx_frame["phase"], round(((10**400) % 240) / 240.0, 6))
        for bad_idx in (-1, True, False, 1.5, "0"):
            with self.subTest(idx=bad_idx), self.assertRaises(ValueError):
                beam.bake_frame(bad_idx, 0.1, [])  # type: ignore[arg-type]
        for bad_vram in (-1, 4741, True, False, 4096.0, "4096"):
            with self.subTest(vram=bad_vram), self.assertRaises(ValueError):
                beam.bake_frame(0, 0.1, [], vram_mib=bad_vram)  # type: ignore[arg-type]


if __name__ == "__main__":
    unittest.main()
