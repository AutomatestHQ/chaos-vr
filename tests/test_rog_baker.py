# SPDX-License-Identifier: MIT
"""Unit tests for Chaos VR ROG Companion Baker (Apache-2.0 Depth-Anything-V2-Small pipeline & .cvr3d)."""
from __future__ import annotations

import hashlib
import hmac
import json
import os
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "tools/rog-baker"))

from chaos_vr_baker import cli  # noqa: E402
from chaos_vr_baker.cvr3d_format import (  # noqa: E402
    DEFAULT_MODEL_ID,
    verify_cvr3d_sidecar,
    write_cvr3d_sidecar,
)
from chaos_vr_baker.pipeline import (  # noqa: E402
    ANDROID_MOVIES_DIR,
    TemporalDepthSmoother,
    build_adb_transfer_cmds,
    build_decode_cmd,
    build_drive_transfer_cmds,
    build_hevc_nvenc_cmd,
    compute_max_disparity_px,
    warp_dibr_full_sbs_rgb,
)


class RogBakerTest(unittest.TestCase):
    def test_cvr3d_round_trip_strict_model_id_and_tamper_rejection(self) -> None:
        key = b"unit-test-key-minimum-16-bytes"
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            src = root / "sample.mp4"
            src.write_bytes(b"fake-2d-video-bytes")
            out = root / "sample.cvr3d"

            manifest = write_cvr3d_sidecar(out, src, b"depth-stream", key, parallax_deg=1.0)
            self.assertEqual(manifest["model_id"], DEFAULT_MODEL_ID)
            self.assertEqual(manifest["codec"], "hevc")
            ok, msg = verify_cvr3d_sidecar(out, key)
            self.assertTrue(ok, msg)

            # Non-Apache-2.0 model IDs rejected on write AND verify.
            with self.assertRaises(ValueError):
                write_cvr3d_sidecar(
                    root / "bad_model.cvr3d", src, b"x", key,
                    model_id="depth-anything-v2-large-apache2",
                )
            bad_model_zip = root / "tampered_model.cvr3d"
            tampered_manifest = dict(manifest, model_id="depth-anything-v2-large")
            raw_m = json.dumps(tampered_manifest, sort_keys=True, separators=(",", ":")).encode("utf-8")
            bad_sig = hmac.new(key, raw_m, hashlib.sha256).hexdigest().encode("ascii")
            with zipfile.ZipFile(bad_model_zip, "w") as zf:
                zf.writestr("manifest.json", raw_m)
                zf.writestr("signature.hmac", bad_sig)
                zf.writestr("depth_stream.bin", b"depth-stream")
            ok_bm, msg_bm = verify_cvr3d_sidecar(bad_model_zip, key)
            self.assertFalse(ok_bm)
            self.assertIn("disallowed model_id", msg_bm)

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

    def test_temporal_ema_smoother_and_hard_cut_reset(self) -> None:
        smoother = TemporalDepthSmoother(alpha=0.25, cut_threshold=0.18)
        f1 = smoother.smooth([0.2, 0.2, 0.2, 0.2])
        self.assertEqual(f1, [0.2, 0.2, 0.2, 0.2])
        f2 = smoother.smooth([0.3, 0.3, 0.3, 0.3])
        self.assertAlmostEqual(f2[0], 0.225, places=4)
        self.assertEqual(smoother.cut_resets, 0)
        # Hard cut jumps by > 0.18 -> immediate reset, zero ghosting.
        f3 = smoother.smooth([0.9, 0.9, 0.9, 0.9])
        self.assertEqual(f3, [0.9, 0.9, 0.9, 0.9])
        self.assertEqual(smoother.cut_resets, 1)

    def test_dibr_full_sbs_dimensions_and_ffmpeg_nvenc_commands(self) -> None:
        disp_ok = compute_max_disparity_px(1920, 1.0)
        self.assertGreater(disp_ok, 0.0)
        self.assertLess(disp_ok, compute_max_disparity_px(1920, 1.5))
        with self.assertRaises(ValueError):
            compute_max_disparity_px(1920, 1.51)

        w, h = 8, 4
        rgb = bytes([i % 255 for i in range(w * h * 3)])
        depth = [0.0 if (i % w) < 4 else 1.0 for i in range(w * h)]
        sbs = warp_dibr_full_sbs_rgb(rgb, depth, w, h, parallax_deg=1.5)
        self.assertEqual(len(sbs), w * 2 * h * 3)

        dec = build_decode_cmd(Path("in.mp4"), upscale="sgsr", interpolate_fps=60.0)
        self.assertIn("rawvideo", dec)
        self.assertIn("rgb24", dec)
        vf = dec[dec.index("-vf") + 1]
        self.assertIn("minterpolate=fps=60.000", vf)
        self.assertIn("unsharp=5:5:0.8:5:5:0.0", vf)

        enc = build_hevc_nvenc_cmd(
            Path("out.sbs.mp4"),
            fps=60.0,
            source_audio_path=Path("in.mp4"),
            preserve_surround=True,
        )
        self.assertIn("hevc_nvenc", enc)
        self.assertIn("3840x1080", enc)
        self.assertIn("1:a?", enc)
        self.assertIn("384k", enc)

        adb_cmds = build_adb_transfer_cmds(Path("/tmp/m.sbs.mp4"), Path("/tmp/m.cvr3d"), serial="SER1")
        self.assertEqual(adb_cmds[0][:3], ["adb", "-s", "SER1"])
        self.assertIn(ANDROID_MOVIES_DIR, adb_cmds[0])
        self.assertEqual(adb_cmds[-1][3:5], ["shell", "sha256sum"])

        drive_cmds = build_drive_transfer_cmds(Path("/tmp/m.sbs.mp4"), Path("/tmp/m.cvr3d"))
        self.assertEqual(drive_cmds[0][0:2], ["rclone", "copy"])
        self.assertEqual(drive_cmds[2][0:2], ["rclone", "check"])

    def test_cli_bake_and_verify_deterministic_ci_mode(self) -> None:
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

    def test_cli_doctor_reports_readiness_json(self) -> None:
        import io
        from contextlib import redirect_stdout

        buf = io.StringIO()
        with redirect_stdout(buf):
            rc = cli.main(["--doctor", "--allow-cpu-test"])
        self.assertEqual(rc, 0)
        report = json.loads(buf.getvalue())
        self.assertEqual(report["model_id"], DEFAULT_MODEL_ID)
        self.assertNotEqual(report["version"], "1.0.2")
        self.assertIn("dependencies", report)
        self.assertIn("ffmpeg", report)
        self.assertTrue(report["guards_ok"])
        pyproject = (ROOT / "tools/rog-baker/pyproject.toml").read_text(encoding="utf-8")
        self.assertIn("[project.optional-dependencies]", pyproject)
        self.assertIn("gpu =", pyproject)
        self.assertIn("onnx =", pyproject)


if __name__ == "__main__":
    unittest.main()
