# SPDX-License-Identifier: MIT
"""Unit tests for pinned TLSv1.3 Companion Server and Top-10 VR experience catalog."""
from __future__ import annotations

import json
import os
import ssl
import stat
import subprocess
import sys
import tempfile
import threading
import unittest
import urllib.error
import urllib.request
from pathlib import Path
from unittest import mock

BAKER_ROOT = Path(__file__).resolve().parents[1] / "tools" / "rog-baker"
if str(BAKER_ROOT) not in sys.path:
    sys.path.insert(0, str(BAKER_ROOT))

from chaos_vr_baker.companion_server import (
    CloudflaredTunnelManager,
    CompanionState,
    SUPPORTED_VIDEO_EXTS,
    TUNNEL_LOG_RING_MAXLEN,
    TUNNEL_STATE_FILENAME,
    CompanionServer,
    _make_handler,
    build_pairing_uri,
    compute_server_proof,
    detect_stereo_mode,
    ensure_pinned_tls_cert,
    read_tunnel_state,
    redact_tunnel_output,
    thumbnail_crop_filter,
    validate_tunnel_url,
    write_tunnel_state,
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

                # 1b. Query-string token auth MUST be rejected (N7b / CWE-598: header-only auth)
                with self.assertRaises(urllib.error.HTTPError) as ctx_q_get:
                    urllib.request.urlopen(
                        f"{base}/api/v1/health?token={server.token}",
                        context=client_ctx,
                        timeout=5,
                    )
                self.assertEqual(ctx_q_get.exception.code, 401)
                head_q = urllib.request.Request(
                    f"{base}/api/v1/media/movies/space_movie.hsbs.mp4?token={server.token}",
                    method="HEAD",
                )
                with self.assertRaises(urllib.error.HTTPError) as ctx_q_head:
                    urllib.request.urlopen(head_q, context=client_ctx, timeout=5)
                self.assertEqual(ctx_q_head.exception.code, 401)
                post_q = urllib.request.Request(
                    f"{base}/api/v1/enhance/movies/space_movie.hsbs.mp4?token={server.token}",
                    method="POST",
                )
                with self.assertRaises(urllib.error.HTTPError) as ctx_q_post:
                    urllib.request.urlopen(post_q, context=client_ctx, timeout=5)
                self.assertEqual(ctx_q_post.exception.code, 401)

                headers = {"X-ChaosVR-Token": server.token}
                # 2. Health endpoint + mutual server identity proof header
                nonce = "a1b2c3d4e5f60708a1b2c3d4e5f60708"
                req = urllib.request.Request(
                    f"{base}/api/v1/health",
                    headers={**headers, "X-ChaosVR-Nonce": nonce},
                )
                with urllib.request.urlopen(req, context=client_ctx, timeout=5) as resp:
                    self.assertEqual(resp.status, 200)
                    expected_proof = compute_server_proof(server.token, pin_hex, nonce, "/api/v1/health")
                    self.assertEqual(resp.headers["X-ChaosVR-Server-Proof"], expected_proof)
                    self.assertEqual(resp.headers["X-ChaosVR-SPKI"], pin_hex)
                    health = json.loads(resp.read().decode("utf-8"))
                    self.assertEqual(health["spki_sha256"], pin_hex)
                    self.assertEqual(health["movies_count"], 1)
                    self.assertEqual(health["experiences_count"], 1)
                    self.assertIn("tunnel_url", health)
                    self.assertIn("tunnel_mode", health)
                    self.assertIn("tunnel_ready", health)
                    self.assertIn("tunnel_last_event", health)
                    self.assertFalse(health["tunnel_ready"])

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

                # 6. Dual LAN + Internet tunnel pairing URI + zero-argv TUNNEL_TOKEN
                uri = build_pairing_uri("192.168.100.25", 8765, pin_hex, server.token, tunnel_url="https://demo-ride.trycloudflare.com/")
                self.assertIn("tunnel=https%3A%2F%2Fdemo-ride.trycloudflare.com", uri)
                with self.assertRaises(ValueError):
                    validate_tunnel_url("http://insecure.example.com")
                tok_file = root / "cf.token"
                tok_file.write_text("eyJh-secret-tunnel-token-123456789", encoding="utf-8")
                mgr = CloudflaredTunnelManager(8765, cert_dir=cert_dir, token_file=tok_file, named_tunnel_url="https://vr.example.com")
                argv, env, mode = mgr.build_command_and_env()
                self.assertEqual(mode, "named")
                self.assertEqual(env["TUNNEL_TOKEN"], "eyJh-secret-tunnel-token-123456789")
                self.assertFalse(any("eyJh-secret" in arg for arg in argv))
                q_mgr = CloudflaredTunnelManager(8765, cert_dir=cert_dir, quick_tunnel=True)
                q_argv, _, q_mode = q_mgr.build_command_and_env()
                self.assertEqual(q_mode, "quick")
                self.assertIn("--url", q_argv)
            finally:
                server.shutdown()

    def test_tunnel_ring_buffer_redaction_atomic_state_health_and_stop(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            cert_dir = root / "tls"
            movies_dir = root / "movies"
            exp_dir = root / "experiences"
            movies_dir.mkdir()
            exp_dir.mkdir()

            # 1. Atomic write_tunnel_state uses 0600 permissions and leaves no .tmp artifacts.
            state_path = write_tunnel_state(
                cert_dir,
                "https://cool-vr-test.trycloudflare.com",
                "quick",
                ready=True,
                last_event="connected token=supersecret1234567890",
            )
            self.assertEqual(state_path.name, TUNNEL_STATE_FILENAME)
            mode_bits = stat.S_IMODE(os.stat(state_path).st_mode)
            self.assertEqual(mode_bits, 0o600)
            self.assertEqual(list(cert_dir.glob("*.tmp")), [])
            saved = read_tunnel_state(cert_dir)
            self.assertEqual(saved["tunnel_url"], "https://cool-vr-test.trycloudflare.com")
            self.assertTrue(saved["ready"])
            self.assertNotIn("supersecret1234567890", str(saved["last_event"]))
            self.assertIn("<REDACTED>", str(saved["last_event"]))

            # 2. Ring buffer bounded to 40 lines and redacts tokens/JWTs/hex secrets.
            redacted = redact_tunnel_output(
                "TUNNEL_TOKEN=abc123def456 Bearer my-secret-jwt customSecretValue99 eyJhbGciOiJIUzI1NiJ9.payload.sig 0123456789abcdef0123456789abcdef",
                secret_values=("customSecretValue99",),
            )
            self.assertNotIn("abc123def456", redacted)
            self.assertNotIn("my-secret-jwt", redacted)
            self.assertNotIn("customSecretValue99", redacted)
            self.assertNotIn("eyJhbGciOiJIUzI1NiJ9", redacted)
            self.assertNotIn("0123456789abcdef0123456789abcdef", redacted)

            mgr = CloudflaredTunnelManager(8765, cert_dir=cert_dir, quick_tunnel=True)
            for idx in range(55):
                mgr.record_output_line(f"line-{idx} token=secret-{idx}")
            ring = mgr.recent_output()
            self.assertEqual(len(ring), TUNNEL_LOG_RING_MAXLEN)
            self.assertTrue(ring[0].startswith("line-15"))
            self.assertTrue(ring[-1].startswith("line-54"))
            self.assertTrue(all("secret-" not in line for line in ring))

            # 3. Live tunnel manager exposed in /api/v1/health and cleared cleanly on stop().
            cert_path, _, _ = ensure_pinned_tls_cert(cert_dir, san_ips=["127.0.0.1"])
            server = CompanionServer(movies_dir, exp_dir, host="127.0.0.1", port=0, cert_dir=cert_dir)
            mgr.mode = "quick"
            mgr.tunnel_url = "https://cool-vr-test.trycloudflare.com"
            mgr._ready_event.set()
            server.attach_tunnel_manager(mgr)
            thread = threading.Thread(target=server.serve_forever, daemon=True)
            thread.start()
            try:
                client_ctx = ssl.create_default_context(cafile=str(cert_path))
                client_ctx.minimum_version = ssl.TLSVersion.TLSv1_3
                base = f"https://127.0.0.1:{server.port}"
                headers = {"X-ChaosVR-Token": server.token}
                req = urllib.request.Request(f"{base}/api/v1/health", headers=headers)
                with urllib.request.urlopen(req, context=client_ctx, timeout=5) as resp:
                    health = json.loads(resp.read().decode("utf-8"))
                    self.assertEqual(health["tunnel_url"], "https://cool-vr-test.trycloudflare.com")
                    self.assertEqual(health["tunnel_mode"], "quick")
                    self.assertTrue(health["tunnel_ready"])
                    self.assertTrue(health["tunnel_last_event"].startswith("line-54"))

                mgr.stop()
                stopped_disk = read_tunnel_state(cert_dir)
                self.assertEqual(stopped_disk["tunnel_url"], "")
                self.assertEqual(stopped_disk["mode"], "stopped")
                self.assertFalse(stopped_disk["ready"])

                req2 = urllib.request.Request(f"{base}/api/v1/health", headers=headers)
                with urllib.request.urlopen(req2, context=client_ctx, timeout=5) as resp2:
                    health2 = json.loads(resp2.read().decode("utf-8"))
                    self.assertEqual(health2["tunnel_url"], "")
                    self.assertEqual(health2["tunnel_mode"], "stopped")
                    self.assertFalse(health2["tunnel_ready"])
                    self.assertEqual(health2["tunnel_last_event"], "stopped")
            finally:
                server.shutdown()

    def test_wfile_write_swallows_ssl_and_os_disconnect_errors(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            movies_dir = root / "movies"
            exp_dir = root / "experiences"
            movies_dir.mkdir()
            exp_dir.mkdir()
            state = CompanionState(movies_dir, exp_dir, "a" * 64, "b" * 32, cert_dir=root / "tls")
            handler_cls = _make_handler(state)
            inst = handler_cls.__new__(handler_cls)
            for err in (BrokenPipeError("pipe"), ConnectionResetError("reset"), ssl.SSLError("eof"), OSError("closed")):
                inst.close_connection = False
                inst.wfile = mock.Mock()
                inst.wfile.write.side_effect = err
                self.assertFalse(inst._write_bytes(b"chunk"))
                self.assertTrue(inst.close_connection)

    def test_enqueue_enhance_emits_cvr3d_and_meta_json_via_preprocess_movie(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            movies_dir = root / "movies"
            exp_dir = root / "experiences"
            movies_dir.mkdir()
            exp_dir.mkdir()
            src = movies_dir / "space_trip.mp4"
            src.write_bytes(b"RAWVIDEO")

            state = CompanionState(movies_dir, exp_dir, "a" * 64, "b" * 32, cert_dir=root / "tls")

            def _fake_bake(**kwargs):
                sbs_out = Path(kwargs["sbs_out_path"])
                sbs_out.write_bytes(b"FULLSBSMP4")
                return b"DEPTHPAYLOAD"

            spawned: list[threading.Thread] = []
            real_thread = threading.Thread

            def _track_thread(*args, **kwargs):
                t = real_thread(*args, **kwargs)
                spawned.append(t)
                return t

            fake_probe = {"width": 3840, "height": 1080, "fps": 60.0, "audio_channels": 6}
            with mock.patch("chaos_vr_baker.companion_server.threading.Thread", side_effect=_track_thread), \
                 mock.patch("chaos_vr_baker.library_manager.bake_video_gpu", side_effect=_fake_bake), \
                 mock.patch("chaos_vr_baker.library_manager._probe_media", return_value=fake_probe):
                receipt = state.enqueue_enhance("movies", src)
                self.assertEqual(receipt["status"], "running")
                self.assertEqual(len(spawned), 1)
                spawned[0].join(timeout=5.0)
                self.assertFalse(spawned[0].is_alive())

            job = dict(state._enhance_jobs.get("movies/space_trip.mp4", {}))
            self.assertEqual(job.get("status"), "done", f"Enhance job failed: {job}")
            self.assertEqual(job.get("output"), "space_trip.sbs.mp4")
            self.assertEqual(job.get("sidecar"), "space_trip.sbs.cvr3d")
            self.assertEqual(job.get("meta"), "space_trip.sbs.meta.json")
            self.assertTrue((movies_dir / "space_trip.sbs.mp4").is_file())
            self.assertTrue((movies_dir / "space_trip.sbs.cvr3d").is_file())
            self.assertTrue((movies_dir / "space_trip.sbs.meta.json").is_file())
            meta = json.loads((movies_dir / "space_trip.sbs.meta.json").read_text(encoding="utf-8"))
            self.assertEqual(meta["stereo_mode"], "FULL_SBS")
            self.assertTrue(meta["enhanced"])
            self.assertEqual(meta["audio_channels"], 6)

    def test_thumb_endpoint_auth_crop_cache_and_traversal(self) -> None:
        self.assertIn("crop=iw/2:ih:0:0", thumbnail_crop_filter("VR360_SBS"))
        self.assertIn("crop=iw/2:ih:0:0", thumbnail_crop_filter("HALF_SBS"))
        self.assertIn("crop=iw:ih/2:0:0", thumbnail_crop_filter("VR360_OU"))
        self.assertIn("crop=iw:ih/2:0:0", thumbnail_crop_filter("FULL_OU"))
        self.assertNotIn("crop=iw/2", thumbnail_crop_filter("VR360_MONO"))
        self.assertNotIn("crop=iw:ih/2", thumbnail_crop_filter("VR360_MONO"))

        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            cert_dir = root / "tls"
            movies_dir = root / "movies"
            exp_dir = root / "experiences"
            thumbs_dir = root / "thumbs"
            movies_dir.mkdir()
            exp_dir.mkdir()
            (movies_dir / "hero.hsbs.mp4").write_bytes(b"FAKEVIDEO")

            cert_path, _, pin_hex = ensure_pinned_tls_cert(cert_dir, san_ips=["127.0.0.1"])
            server = CompanionServer(
                movies_dir, exp_dir, host="127.0.0.1", port=0, cert_dir=cert_dir, thumbs_dir=thumbs_dir,
            )
            t = threading.Thread(target=server.serve_forever, daemon=True)
            t.start()
            fake_jpeg = b"\xff\xd8\xff\xe0MOCKJPEG\xff\xd9"
            extract_calls = 0

            def _fake_which(name: str) -> str | None:
                return f"/usr/bin/{name}" if name in ("ffmpeg", "ffprobe") else None

            def _fake_run(cmd, **kwargs):
                nonlocal extract_calls
                if Path(str(cmd[0])).name == "ffmpeg":
                    extract_calls += 1
                    Path(cmd[-1]).write_bytes(fake_jpeg)
                    return mock.Mock(returncode=0, stdout="", stderr="")
                return mock.Mock(returncode=0, stdout="40.0\n", stderr="")

            try:
                client_ctx = ssl.create_default_context(cafile=str(cert_path))
                client_ctx.minimum_version = ssl.TLSVersion.TLSv1_3
                base = f"https://127.0.0.1:{server.port}"
                headers = {"X-ChaosVR-Token": server.token}

                # Catalog emits thumb_path
                cat_req = urllib.request.Request(f"{base}/api/v1/catalog", headers=headers)
                with urllib.request.urlopen(cat_req, context=client_ctx, timeout=5) as resp:
                    cat = json.loads(resp.read().decode("utf-8"))
                thumb_path = cat["movies"][0]["thumb_path"]
                self.assertEqual(thumb_path, "/api/v1/thumb/movies/hero.hsbs.mp4")

                # Missing token -> 401
                with self.assertRaises(urllib.error.HTTPError) as ctx_401:
                    urllib.request.urlopen(f"{base}{thumb_path}", context=client_ctx, timeout=5)
                self.assertEqual(ctx_401.exception.code, 401)

                # Traversal -> 403/404
                trav_req = urllib.request.Request(f"{base}/api/v1/thumb/movies/..%2F..%2Fetc%2Fpasswd", headers=headers)
                with self.assertRaises(urllib.error.HTTPError) as ctx_trav:
                    urllib.request.urlopen(trav_req, context=client_ctx, timeout=5)
                self.assertIn(ctx_trav.exception.code, (400, 403, 404))

                # Authenticated fetch extracts once, returns server proof + SPKI, and hits disk cache on 2nd request
                nonce = "11223344556677889900aabbccddeeff"
                with mock.patch("chaos_vr_baker.companion_server.shutil.which", side_effect=_fake_which), \
                     mock.patch("chaos_vr_baker.companion_server.subprocess.run", side_effect=_fake_run):
                    req1 = urllib.request.Request(f"{base}{thumb_path}", headers={**headers, "X-ChaosVR-Nonce": nonce})
                    with urllib.request.urlopen(req1, context=client_ctx, timeout=5) as r1:
                        self.assertEqual(r1.status, 200)
                        self.assertEqual(r1.headers["Content-Type"], "image/jpeg")
                        self.assertEqual(r1.headers["X-ChaosVR-SPKI"], pin_hex)
                        self.assertEqual(
                            r1.headers["X-ChaosVR-Server-Proof"],
                            compute_server_proof(server.token, pin_hex, nonce, thumb_path),
                        )
                        self.assertEqual(r1.read(), fake_jpeg)
                    req2 = urllib.request.Request(f"{base}{thumb_path}", headers=headers)
                    with urllib.request.urlopen(req2, context=client_ctx, timeout=5) as r2:
                        self.assertEqual(r2.read(), fake_jpeg)
                self.assertEqual(extract_calls, 1)
            finally:
                server.shutdown()

    def test_cloudflared_tunnel_adoption_and_stale_pid_fallback(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            cert_dir = Path(tmp) / "tls"
            live_url = "https://adopt-me-vr.trycloudflare.com"
            write_tunnel_state(cert_dir, live_url, "quick", ready=True, last_event="registered", pid=42424)
            saved = read_tunnel_state(cert_dir)
            self.assertEqual(saved["pid"], 42424)

            mgr = CloudflaredTunnelManager(8765, cert_dir=cert_dir, quick_tunnel=True)
            with mock.patch("chaos_vr_baker.companion_server._is_live_cloudflared_pid", return_value=True), \
                 mock.patch("chaos_vr_baker.companion_server.subprocess.Popen") as popen_mock:
                got = mgr.start(timeout_s=1.0)
            self.assertEqual(got, live_url)
            self.assertTrue(mgr._adopted_tunnel)
            popen_mock.assert_not_called()

            # stop() on an adopted tunnel detaches without wiping cloudflared-tunnel.json
            mgr.stop()
            still_saved = read_tunnel_state(cert_dir)
            self.assertEqual(still_saved["tunnel_url"], live_url)
            self.assertEqual(still_saved["pid"], 42424)

            # Stale PID falls back cleanly to spawning a fresh cloudflared supervisor
            mgr2 = CloudflaredTunnelManager(8765, cert_dir=cert_dir, quick_tunnel=True)
            with mock.patch("chaos_vr_baker.companion_server._is_live_cloudflared_pid", return_value=False), \
                 mock.patch("chaos_vr_baker.companion_server.threading.Thread") as thread_mock:
                mgr2._ready_event.set()
                mgr2.start(timeout_s=0.1)
            self.assertFalse(mgr2._adopted_tunnel)
            thread_mock.assert_called_once()

    def test_is_live_cloudflared_pid_checks_bool_uid_exact_basename_and_url_forms(self) -> None:
        from chaos_vr_baker.companion_server import _is_live_cloudflared_pid

        self.assertFalse(_is_live_cloudflared_pid(True, 8765))  # bool rejected
        self.assertFalse(_is_live_cloudflared_pid(1, 8765))
        fake_stat = mock.Mock(st_uid=os.getuid())
        other_uid_stat = mock.Mock(st_uid=os.getuid() + 1)

        with mock.patch("chaos_vr_baker.companion_server.os.stat", return_value=other_uid_stat), \
             mock.patch("chaos_vr_baker.companion_server.os.kill"):
            self.assertFalse(_is_live_cloudflared_pid(12345, 8765))

        with mock.patch("chaos_vr_baker.companion_server.os.stat", return_value=fake_stat), \
             mock.patch("chaos_vr_baker.companion_server.os.kill"), \
             mock.patch.object(Path, "read_bytes", return_value=b"/usr/bin/fake-cloudflared\x00--url\x00https://127.0.0.1:8765\x00"):
            self.assertFalse(_is_live_cloudflared_pid(12345, 8765))

        with mock.patch("chaos_vr_baker.companion_server.os.stat", return_value=fake_stat), \
             mock.patch("chaos_vr_baker.companion_server.os.kill"), \
             mock.patch.object(Path, "read_bytes", return_value=b"/usr/bin/cloudflared\x00tunnel\x00--url\x00https://127.0.0.1:8765\x00"):
            self.assertTrue(_is_live_cloudflared_pid(12345, 8765))

        with mock.patch("chaos_vr_baker.companion_server.os.stat", return_value=fake_stat), \
             mock.patch("chaos_vr_baker.companion_server.os.kill"), \
             mock.patch.object(Path, "read_bytes", return_value=b"/usr/bin/cloudflared\x00--url=https://127.0.0.1:8765\x00"):
            self.assertTrue(_is_live_cloudflared_pid(12345, 8765))

    def test_thumb_negative_cache_and_symlink_escape_rejected(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            movies = root / "movies"
            exps = root / "experiences"
            thumbs = root / "thumbs"
            movies.mkdir()
            exps.mkdir()
            outside = root / "secret.mp4"
            outside.write_bytes(b"SECRET")
            link = movies / "escape.mp4"
            link.symlink_to(outside)
            bad = movies / "corrupt.mp4"
            bad.write_bytes(b"NOTAVIDEO")

            state = CompanionState(movies, exps, "a" * 64, "b" * 32, cert_dir=root / "tls", thumbs_dir=thumbs)
            self.assertIsNone(state.resolve_safe_file("movies", "escape.mp4"))
            self.assertIsNone(state.resolve_safe_file("movies", "a\\b.mp4"))
            self.assertIsNone(state.resolve_safe_file("movies", "a\x00b.mp4"))

            ff_calls = 0

            def _fail_run(cmd, **kwargs):
                nonlocal ff_calls
                if Path(str(cmd[0])).name == "ffmpeg":
                    ff_calls += 1
                    return mock.Mock(returncode=1, stdout="", stderr="bad")
                return mock.Mock(returncode=0, stdout="0\n", stderr="")

            def _which(name: str) -> str | None:
                return f"/usr/bin/{name}" if name in ("ffmpeg", "ffprobe") else None

            with mock.patch("chaos_vr_baker.companion_server.shutil.which", side_effect=_which), \
                 mock.patch("chaos_vr_baker.companion_server.subprocess.run", side_effect=_fail_run):
                self.assertIsNone(state.get_or_create_thumbnail("movies", bad))
                first_calls = ff_calls
                self.assertGreater(first_calls, 0)
                # Second call inside negative-cache TTL must NOT re-spawn ffmpeg
                self.assertIsNone(state.get_or_create_thumbnail("movies", bad))
                self.assertEqual(ff_calls, first_calls)

    def test_companion_server_pairing_uri_and_beacon_interval_wiring(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            srv = CompanionServer(
                root / "movies",
                root / "experiences",
                host="127.0.0.1",
                port=0,
                cert_dir=root / "tls",
                thumbs_dir=root / "thumbs",
            )
            try:
                base_uri = srv.pairing_uri(advertise_host="192.168.1.10", tunnel_url="https://demo-vr.trycloudflare.com")
                self.assertTrue(base_uri.startswith("chaosvr://pair?"))
                self.assertIn("host=192.168.1.10", base_uri)
                self.assertIn(f"port={srv.port}", base_uri)
                self.assertIn(f"pin={srv.spki_sha256}", base_uri)
                self.assertIn("tunnel=https%3A%2F%2Fdemo-vr.trycloudflare.com", base_uri)
                self.assertNotIn("relay=", base_uri)

                explicit = srv.pairing_uri(
                    advertise_host="192.168.1.10",
                    relay_url="https://relay.example.org:8443/",
                )
                self.assertIn("relay=https%3A%2F%2Frelay.example.org%3A8443", explicit)

                mgr = CloudflaredTunnelManager(
                    srv.port,
                    cert_dir=root / "tls",
                    beacon_enabled=True,
                    beacon_relay_url="https://custom-relay.example",
                    beacon_interval_s=1800.0,
                    beacon_failure_retry_s=120.0,
                )
                srv.attach_tunnel_manager(mgr)
                auto_uri = srv.pairing_uri(advertise_host="192.168.1.10")
                self.assertIn("relay=https%3A%2F%2Fcustom-relay.example", auto_uri)
                self.assertIsNotNone(mgr._beacon_publisher)
                assert mgr._beacon_publisher is not None
                self.assertEqual(mgr._beacon_publisher.interval_s, 1800.0)
                self.assertEqual(mgr._beacon_publisher.failure_retry_s, 120.0)

                # Disabled beacon must not advertise relay.
                mgr_off = CloudflaredTunnelManager(srv.port, cert_dir=root / "tls", beacon_enabled=False)
                srv.attach_tunnel_manager(mgr_off)
                self.assertNotIn("relay=", srv.pairing_uri(advertise_host="192.168.1.10"))

                # Direct CloudflaredTunnelManager rejects bad beacon_interval_s / beacon_failure_retry_s.
                for bad_int in (True, 0, 5, float("nan"), float("inf")):
                    with self.assertRaises(ValueError):
                        CloudflaredTunnelManager(srv.port, cert_dir=root / "tls", beacon_enabled=True, beacon_interval_s=bad_int)  # type: ignore[arg-type]
                for bad_retry in (True, 0, -1, float("nan"), float("inf")):
                    with self.assertRaises(ValueError):
                        CloudflaredTunnelManager(srv.port, cert_dir=root / "tls", beacon_enabled=True, beacon_failure_retry_s=bad_retry)  # type: ignore[arg-type]
            finally:
                srv.httpd.server_close()


if __name__ == "__main__":
    unittest.main()
