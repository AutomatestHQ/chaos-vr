# SPDX-License-Identifier: MIT
"""Unit tests for pinned TLSv1.3 Companion Server and Top-10 VR experience catalog."""
from __future__ import annotations

import json
import ssl
import subprocess
import sys
import tempfile
import threading
import unittest
import urllib.error
import urllib.request
from pathlib import Path

BAKER_ROOT = Path(__file__).resolve().parents[1] / "tools" / "rog-baker"
if str(BAKER_ROOT) not in sys.path:
    sys.path.insert(0, str(BAKER_ROOT))

from chaos_vr_baker.companion_server import (
    SUPPORTED_VIDEO_EXTS,
    CompanionServer,
    detect_stereo_mode,
    ensure_pinned_tls_cert,
)
from chaos_vr_baker.experiences import TOP_10_EXPERIENCES, sync_experiences


class CompanionServerTest(unittest.TestCase):
    def test_top_10_experiences_unique_and_starts_with_coaster(self) -> None:
        self.assertEqual(len(TOP_10_EXPERIENCES), 10)
        ids = {spec.id for spec in TOP_10_EXPERIENCES}
        yt_ids = {spec.youtube_id for spec in TOP_10_EXPERIENCES}
        self.assertEqual(len(ids), 10)
        self.assertEqual(len(yt_ids), 10)
        self.assertEqual(TOP_10_EXPERIENCES[0].youtube_id, "TJ5WOsZuwvQ")
        dry = sync_experiences(Path("/tmp/unused-cvr-exp"), limit=10, dry_run=True)
        self.assertTrue(dry["dry_run"])
        self.assertEqual(len(dry["planned"]), 10)

    def test_stereo_mode_detection_and_supported_extensions(self) -> None:
        for ext in (".mp4", ".mkv", ".webm", ".m4v", ".mov", ".avi", ".ts", ".m2ts", ".flv", ".3gp", ".wmv", ".mpg", ".mpeg", ".ogv"):
            self.assertIn(ext, SUPPORTED_VIDEO_EXTS)
        cases = {
            "coaster.360-sbs.mp4": "VR360_SBS",
            "space_360_ou.mkv": "VR360_OU",
            "jungle.360.webm": "VR360_MONO",
            "dragon.vr180-sbs.mp4": "VR180_SBS",
            "movie.hsbs.mp4": "HALF_SBS",
            "movie.sbs.mp4": "FULL_SBS",
            "movie.hou.mkv": "HALF_OU",
            "movie.over-under.avi": "FULL_OU",
            "movie.anaglyph.mp4": "ANAGLYPH_RC",
            "movie.flat-2d.mov": "FLAT_2D",
            "family_trip.mp4": "REALTIME_2D_TO_3D",
        }
        for name, expected in cases.items():
            self.assertEqual(detect_stereo_mode(name), expected, f"Mismatch for {name}")

    def test_tls_leaf_cert_auth_catalog_range_and_traversal(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            cert_dir = root / "tls"
            movies_dir = root / "movies"
            exp_dir = root / "experiences"
            movies_dir.mkdir()
            exp_dir.mkdir()

            cert_path, key_path, pin_hex = ensure_pinned_tls_cert(cert_dir, san_ips=["127.0.0.1"])
            self.assertTrue(cert_path.is_file())
            self.assertTrue(key_path.is_file())
            self.assertEqual(len(pin_hex), 64)
            text_out = subprocess.check_output(
                ["openssl", "x509", "-in", str(cert_path), "-text", "-noout"],
                text=True,
                timeout=15,
            )
            self.assertIn("CA:FALSE", text_out)

            sample_bytes = bytes((i * 17) % 256 for i in range(4096))
            (movies_dir / "space_movie.hsbs.mp4").write_bytes(sample_bytes)
            (exp_dir / "01-coaster.360-sbs.mp4").write_bytes(b"COASTERDATA")

            server = CompanionServer(movies_dir, exp_dir, host="127.0.0.1", port=0, cert_dir=cert_dir)
            thread = threading.Thread(target=server.serve_forever, daemon=True)
            thread.start()
            try:
                client_ctx = ssl.create_default_context(cafile=str(cert_path))
                client_ctx.minimum_version = ssl.TLSVersion.TLSv1_3
                base = f"https://127.0.0.1:{server.port}"

                # 1. Missing token -> 401
                with self.assertRaises(urllib.error.HTTPError) as ctx_401:
                    urllib.request.urlopen(f"{base}/api/v1/health", context=client_ctx, timeout=5)
                self.assertEqual(ctx_401.exception.code, 401)

                headers = {"X-ChaosVR-Token": server.token}
                # 2. Health endpoint
                req = urllib.request.Request(f"{base}/api/v1/health", headers=headers)
                with urllib.request.urlopen(req, context=client_ctx, timeout=5) as resp:
                    self.assertEqual(resp.status, 200)
                    health = json.loads(resp.read().decode("utf-8"))
                    self.assertEqual(health["version"], "1.1.0")
                    self.assertEqual(health["spki_sha256"], pin_hex)
                    self.assertEqual(health["movies_count"], 1)
                    self.assertEqual(health["experiences_count"], 1)

                # 3. Catalog endpoint
                req = urllib.request.Request(f"{base}/api/v1/catalog", headers=headers)
                with urllib.request.urlopen(req, context=client_ctx, timeout=5) as resp:
                    catalog = json.loads(resp.read().decode("utf-8"))
                    self.assertEqual(catalog["movies"][0]["stereo_mode"], "HALF_SBS")
                    self.assertEqual(catalog["experiences"][0]["stereo_mode"], "VR360_SBS")

                # 4. Range 206 Partial Content exact bytes
                stream_path = catalog["movies"][0]["stream_path"]
                r_req = urllib.request.Request(
                    f"{base}{stream_path}",
                    headers={**headers, "Range": "bytes=100-199"},
                )
                with urllib.request.urlopen(r_req, context=client_ctx, timeout=5) as resp:
                    self.assertEqual(resp.status, 206)
                    self.assertEqual(resp.headers["Content-Range"], "bytes 100-199/4096")
                    self.assertEqual(resp.read(), sample_bytes[100:200])

                # 5. Path traversal rejected (400/403/404)
                t_req = urllib.request.Request(f"{base}/api/v1/media/movies/..%2F..%2Fetc%2Fpasswd", headers=headers)
                with self.assertRaises(urllib.error.HTTPError) as ctx_trav:
                    urllib.request.urlopen(t_req, context=client_ctx, timeout=5)
                self.assertIn(ctx_trav.exception.code, (400, 403, 404))
            finally:
                server.shutdown()


if __name__ == "__main__":
    unittest.main()
