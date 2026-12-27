# SPDX-License-Identifier: MIT
"""Unit tests for Chaos VR ROG Companion Baker (.cvr3d sign/verify round-trip)."""
from __future__ import annotations

import os
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "tools/rog-baker"))

from chaos_vr_baker import cli  # noqa: E402
from chaos_vr_baker.cvr3d_format import verify_cvr3d_sidecar, write_cvr3d_sidecar  # noqa: E402


class RogBakerTest(unittest.TestCase):
    def test_cvr3d_round_trip_and_tamper_rejection(self) -> None:
        key = b"unit-test-key-minimum-16-bytes"
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            src = root / "sample.mp4"
            src.write_bytes(b"fake-2d-video-bytes")
            out = root / "sample.cvr3d"

            write_cvr3d_sidecar(out, src, b"depth-stream", key, parallax_deg=1.0)
            ok, msg = verify_cvr3d_sidecar(out, key)
            self.assertTrue(ok, msg)

            # Wrong key fails closed.
            ok_wrong, _ = verify_cvr3d_sidecar(out, b"different-key-minimum-16-bytes")
            self.assertFalse(ok_wrong)

            # Parallax > 1.5 deg rejected.
            with self.assertRaises(ValueError):
                write_cvr3d_sidecar(root / "bad.cvr3d", src, b"x", key, parallax_deg=1.51)

            # Tampered depth payload rejected.
            tampered = root / "tampered.cvr3d"
            with zipfile.ZipFile(out, "r") as zin, zipfile.ZipFile(tampered, "w") as zout:
                for info in zin.infolist():
                    data = b"CORRUPTED" if info.filename == "depth_stream.bin" else zin.read(info.filename)
                    zout.writestr(info, data)
            ok_t, msg_t = verify_cvr3d_sidecar(tampered, key)
            self.assertFalse(ok_t)
            self.assertIn("mismatch", msg_t)

    def test_cli_bake_and_verify(self) -> None:
        env_key = "CVR_BAKER_TEST_KEY"
        os.environ[env_key] = "cli-roundtrip-key-at-least-16b"
        try:
            with tempfile.TemporaryDirectory() as td:
                root = Path(td)
                src = root / "clip.mp4"
                src.write_bytes(b"clip-bytes")
                out = root / "clip.cvr3d"
                rc_bake = cli.main([
                    "--bake", str(src), "--out", str(out),
                    "--key-env", env_key, "--parallax-deg", "1.2", "--allow-cpu-test",
                ])
                self.assertEqual(rc_bake, 0)
                rc_verify = cli.main(["--verify", str(out), "--key-env", env_key])
                self.assertEqual(rc_verify, 0)
        finally:
            os.environ.pop(env_key, None)


if __name__ == "__main__":
    unittest.main()
