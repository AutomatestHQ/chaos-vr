# SPDX-License-Identifier: MIT
"""Unit tests for shared CVR-4 stdlib hardening primitives."""

from __future__ import annotations

import math
import os
from pathlib import Path
import struct
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "tools" / "rog-baker"))

from chaos_vr_baker._cvr4_hardening import (  # noqa: E402
    GLB_CHUNK_TYPE_JSON,
    GLB_MAGIC,
    LEGACY_BLUE_HEX,
    assert_spdx_permissive,
    decode_escapes_fixed_point,
    find_forbidden_legacy_hexes,
    is_finite_real,
    measure_json_depth_non_recursive,
    parse_glb_json_chunk,
    periodic_phase,
    require_bounded_int,
    require_finite_real,
    require_real_sequence,
    require_string_iterable,
    safe_json_loads,
    safe_read_confined_text,
    scale_normalized_goertzel,
)


class TestCvr4Hardening(unittest.TestCase):
    def test_overflow_and_bounded_int_guards(self) -> None:
        self.assertFalse(is_finite_real(10**400))
        self.assertFalse(is_finite_real(True))
        self.assertFalse(is_finite_real(float("nan")))
        self.assertFalse(is_finite_real(float("inf")))
        self.assertTrue(is_finite_real(42))
        with self.assertRaises(ValueError):
            require_finite_real(10**400, "x")
        with self.assertRaises(ValueError):
            require_bounded_int(True, "n")
        with self.assertRaises(ValueError):
            require_bounded_int(1 << 80, "n")
        self.assertEqual(require_bounded_int(90, "hz", lo=72, hi=120), 90)

    def test_mapping_rejected_in_iterables(self) -> None:
        with self.assertRaises(ValueError):
            require_string_iterable({"a": "b"}, "items")
        with self.assertRaises(ValueError):
            require_string_iterable("abc", "items")
        with self.assertRaises(ValueError):
            require_real_sequence({"a": 1.0}, "nums")
        self.assertEqual(require_string_iterable(["a", "b"], "items"), ("a", "b"))
        self.assertEqual(require_real_sequence((1, 2.5), "nums"), (1.0, 2.5))

    def test_spdx_standalone_lgpl_prevents_fusion_bypass(self) -> None:
        self.assertEqual(assert_spdx_permissive("MIT"), "MIT")
        self.assertEqual(assert_spdx_permissive("LGPL-2.1-or-later"), "LGPL-2.1-or-later")
        self.assertEqual(
            assert_spdx_permissive("CC-BY-4.0", allow_cc_by_4_notice=True),
            "CC-BY-4.0",
        )
        self.assertEqual(
            assert_spdx_permissive("CC-BY-4.0 AND MIT", allow_cc_by_4_notice=True),
            "CC-BY-4.0 AND MIT",
        )
        self.assertEqual(
            assert_spdx_permissive("(CC-BY-4.0)", allow_cc_by_4_notice=True),
            "(CC-BY-4.0)",
        )
        self.assertEqual(
            assert_spdx_permissive(
                "CC-BY-4.0 AND LGPL-2.1-or-later",
                allow_cc_by_4_notice=True,
            ),
            "CC-BY-4.0 AND LGPL-2.1-or-later",
        )
        self.assertEqual(
            assert_spdx_permissive(
                "CC-BY-4.0 (non-defamatory commercial clause)",
                allow_cc_by_4_notice=True,
            ),
            "CC-BY-4.0 (non-defamatory commercial clause)",
        )
        for bad_cc in (
            "CC-BY-4.0+",
            "CC-BY-4.0\uff0b",
            "CC-BY-4.0 +",
            "(CC-BY-4.0+)",
            "(CC-BY-4.0)+",
            "(CC-BY-4.0) +",
            "(CC-BY-4.0) SA",
            "(CC-BY-4.0) or later",
            "CC-BY-4.0 (+)",
            "CC-BY-4.0 (SA)",
            "CC-BY-4.0 (ND)",
            "CC-BY-4.0 (NC)",
            "CC-BY-4.0 (or later)",
            "CC-BY-4.0 - SA",
            "CC-BY-4.0 / SA",
            "CC-BY-4.0, +",
            "CC-BY-4.0; SA",
            "CC-BY-4.0 or/later",
            "CC-BY-4.0 ShareAlike",
            "CC-BY-4.0 NoDerivatives",
            "CC-BY-4.0 (Attribution-ShareAlike)",
            "CC-BY-4.0 (Attribution-NoDerivatives)",
            "CC-BY-4.0 \ufe0f+",
            "CC-BY-4.0 \ufe0fSA",
            "CC-BY-4.0 \u034f+",
            "CC-BY-4.0 AND CC-BY-4.0+",
            "CC-BY-4.0 OR CC-BYSA-4.0",
            "CC-BY-4.0 OR CC-BYND-4.0",
            "CC-BY-4.0 OR CC/BY/3.0",
            "CC-BY-4.0 OR CC/BY/4.0+",
            "CC-BY-4.0 AND CCBY3.0",
            "CC-BY-4.00",
            "CC-BY-4.0.1",
            "CC-BY-4.0-alpha",
            "CC-BY-4.0_alpha",
            "CC-BY-4.0_ND",
            "CC-BY-4.0/SA",
            "CC-BY-4.0 SA",
            "CC-BY-4.0 ND",
            "CC-BY-4.0 NC",
            "CC-BY-4.0 plus",
            "CC-BY-4.0 or later",
            "CC-BY-4.0 or-later",
            "CC-BY-2.0 OR CC-BY-4.0",
            "CC-BY-4.0 OR CC-BY-3.0",
            "CC-BY-NC-4.0",
            "CC-BY-4.0-ND",
        ):
            with self.subTest(bad_cc=bad_cc):
                with self.assertRaises(ValueError):
                    assert_spdx_permissive(bad_cc, allow_cc_by_4_notice=True)
        for bad in (
            "",
            "   ",
            "---",
            "DUAL-GPL-3.0",
            "FULL-GPL",
            "COMMERCIAL-GPL-2.0",
            "OFFICIAL-GPL",
            "AGPL-3.0-only",
            "GPL-3.0-only",
            "LGPL-2.1 AND GPL-3.0",
            "Non-Commercial",
        ):
            with self.subTest(lic=bad):
                with self.assertRaises(ValueError):
                    assert_spdx_permissive(bad)

    def test_fixed_point_escape_decode_and_legacy_hex(self) -> None:
        obfuscated = "#" + "00\u200b55\\u0039\\x36"
        self.assertEqual(decode_escapes_fixed_point(obfuscated), LEGACY_BLUE_HEX)
        self.assertIn(LEGACY_BLUE_HEX, find_forbidden_legacy_hexes(obfuscated))
        # CSS #RRGGBBAA, Android #AARRGGBB, 0xRRGGBBAA, and _0x prefix variants
        css_alpha = "#" + "0055" + "96FF"
        android_alpha = "#FF" + "0055" + "96"
        prefixed_hex = "color_0x" + "0055" + "96"
        hex_alpha = "0x" + "0055" + "9680"
        for variant in (css_alpha, android_alpha, prefixed_hex, hex_alpha):
            with self.subTest(variant=variant):
                self.assertIn(LEGACY_BLUE_HEX, find_forbidden_legacy_hexes(variant))
        # Deeply nested >16-layer backslash escapes fail closed
        deep = "\\u005c" + ("u005c" * 20) + "u0039"
        with self.assertRaises(ValueError):
            decode_escapes_fixed_point(deep)
        self.assertIn("ESCAPE_NESTING_LIMIT_EXCEEDED", find_forbidden_legacy_hexes(deep))
        self.assertEqual(find_forbidden_legacy_hexes("#3C8527 #4ADE32"), [])

    def test_json_depth_bomb_duplicate_keys_and_non_finite(self) -> None:
        bomb = "[" * 5000 + "]" * 5000
        with self.assertRaises(ValueError):
            measure_json_depth_non_recursive(bomb, max_depth=32)
        with self.assertRaises(ValueError):
            safe_json_loads(bomb, max_depth=32)
        with self.assertRaises(ValueError):
            safe_json_loads('{"a": 1, "a": 2}')
        with self.assertRaises(ValueError):
            safe_json_loads('{"x": NaN}')
        with self.assertRaises(ValueError):
            safe_json_loads('{"x": Infinity}')
        self.assertEqual(safe_json_loads('{"ok": true}'), {"ok": True})

    def test_glb_parser_and_depth_bomb(self) -> None:
        payload = b'{"asset":{"version":"2.0"}}'
        pad = (4 - (len(payload) % 4)) % 4
        chunk = payload + b" " * pad
        glb = (
            struct.pack("<4sII", GLB_MAGIC, 2, 12 + 8 + len(chunk))
            + struct.pack("<II", len(chunk), GLB_CHUNK_TYPE_JSON)
            + chunk
        )
        self.assertEqual(parse_glb_json_chunk(glb)["asset"]["version"], "2.0")

        bad_payload = b'{"a":' + b"[" * 40 + b"]" * 40 + b"}"
        pad2 = (4 - (len(bad_payload) % 4)) % 4
        c2 = bad_payload + b" " * pad2
        glb_bomb = (
            struct.pack("<4sII", GLB_MAGIC, 2, 12 + 8 + len(c2))
            + struct.pack("<II", len(c2), GLB_CHUNK_TYPE_JSON)
            + c2
        )
        with self.assertRaises(ValueError):
            parse_glb_json_chunk(glb_bomb, max_depth=16)

    def test_confined_text_read_blocks_traversal_and_symlinks(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            sub = root / "sub"
            sub.mkdir()
            target = sub / "ok.txt"
            target.write_text("hello", encoding="utf-8")
            self.assertEqual(safe_read_confined_text(root, ("sub", "ok.txt")), "hello")
            with self.assertRaises(ValueError):
                safe_read_confined_text(root, ("..", "etc", "passwd"))
            sym = sub / "link.txt"
            os.symlink(target, sym)
            with self.assertRaises(OSError):
                safe_read_confined_text(root, ("sub", "link.txt"))
            if hasattr(os, "mkfifo"):
                fifo = sub / "pipe.txt"
                os.mkfifo(fifo)
                with self.assertRaises(ValueError):
                    safe_read_confined_text(root, ("sub", "pipe.txt"))

    def test_periodic_phase_and_scale_normalized_goertzel(self) -> None:
        self.assertEqual(periodic_phase(240_000_000_000_060, 240), 0.25)
        tone = [1e150 * math.sin(2.0 * math.pi * 200.0 * i / 16000.0) for i in range(160)]
        mag = scale_normalized_goertzel(tone, sr=16000.0, freq_hz=200.0)
        self.assertGreater(mag, 0.0)
        self.assertLessEqual(mag, 1.0)


if __name__ == "__main__":
    unittest.main()
