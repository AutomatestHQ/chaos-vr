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
    MAX_SPL_DBA,
    SUPPORTED_VIDEO_EXTS,
    TUNNEL_LOG_RING_MAXLEN,
    TUNNEL_STATE_FILENAME,
    CompanionServer,
    _make_handler,
    build_pairing_uri,
    compute_server_proof,
    detect_stereo_mode,
    ensure_pinned_tls_cert,
    estimate_spl_dba,
    limit_pcm_82_dba,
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
                if os.name == "posix":
                    os.chmod(tok_file, 0o600)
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
             mock.patch.object(Path, "read_bytes", return_value=b"/usr/bin/cloudflared\x00tunnel\x00--url\x00https://127.0.0.1:8765\x00"), \
             mock.patch.object(Path, "read_text", return_value="12345 (cloudflared) S 1 1 1 0 -1"):
            self.assertTrue(_is_live_cloudflared_pid(12345, 8765))

        with mock.patch("chaos_vr_baker.companion_server.os.stat", return_value=fake_stat), \
             mock.patch("chaos_vr_baker.companion_server.os.kill"), \
             mock.patch.object(Path, "read_bytes", return_value=b"/usr/bin/cloudflared\x00--url=https://127.0.0.1:8765\x00"), \
             mock.patch.object(Path, "read_text", return_value="12345 (cloudflared) S 1 1 1 0 -1"):
            self.assertTrue(_is_live_cloudflared_pid(12345, 8765))

        # Zombie or unreadable /proc/<pid>/stat must fail closed (False).
        with mock.patch("chaos_vr_baker.companion_server.os.stat", return_value=fake_stat), \
             mock.patch("chaos_vr_baker.companion_server.os.kill"), \
             mock.patch.object(Path, "read_bytes", return_value=b"/usr/bin/cloudflared\x00--url=https://127.0.0.1:8765\x00"), \
             mock.patch.object(Path, "read_text", return_value="12345 (cloudflared) Z 1 1 1 0 -1"):
            self.assertFalse(_is_live_cloudflared_pid(12345, 8765))

        with mock.patch("chaos_vr_baker.companion_server.os.stat", return_value=fake_stat), \
             mock.patch("chaos_vr_baker.companion_server.os.kill"), \
             mock.patch.object(Path, "read_bytes", return_value=b"/usr/bin/cloudflared\x00--url=https://127.0.0.1:8765\x00"), \
             mock.patch.object(Path, "read_text", side_effect=OSError("stat unreadable")):
            self.assertFalse(_is_live_cloudflared_pid(12345, 8765))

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

    def test_companion_restart_rotated_tunnel_publishes_decryptable_cvrb1_beacon(self) -> None:
        from chaos_vr_baker.rendezvous_beacon import (
            RendezvousBeaconPublisher,
            decrypt_beacon,
            encrypt_beacon,
        )

        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            cert_dir = root / "tls"
            movies_dir = root / "movies"
            exp_dir = root / "experiences"
            movies_dir.mkdir()
            exp_dir.mkdir()

            wires: list[str] = []
            ev = threading.Event()

            def _capture_publish(tok: str, pin: str, url: str, **kwargs: object) -> tuple[bool, str]:
                wires.append(encrypt_beacon(tok, pin, url, host=str(kwargs["host"]), port=int(kwargs["port"])))
                ev.set()
                return True, "beacon published (HTTP 200)"

            # Restart server onto a rotated static/tunnel URL and verify immediate publish + decryption.
            srv = CompanionServer(movies_dir, exp_dir, host="127.0.0.1", port=0, cert_dir=cert_dir)
            try:
                pub = RendezvousBeaconPublisher(
                    srv.token,
                    srv.spki_sha256,
                    host=srv.primary_host,
                    port=srv.port,
                    publish_fn=_capture_publish,
                )
                rotated_url = "https://rotated-second-vr.trycloudflare.com"
                mgr = CloudflaredTunnelManager(
                    srv.port,
                    cert_dir=cert_dir,
                    named_tunnel_url=rotated_url,
                    beacon_publisher=pub,
                )
                srv.attach_tunnel_manager(mgr)
                self.assertEqual(mgr.start(timeout_s=1.0), rotated_url)
                self.assertTrue(ev.wait(timeout=3.0))
                self.assertTrue(wires)
                decoded = decrypt_beacon(wires[-1], srv.token, srv.spki_sha256)
                self.assertIsNotNone(decoded)
                assert decoded is not None
                self.assertEqual(decoded["url"], rotated_url)
                self.assertEqual(decoded["port"], srv.port)
                mgr.stop()
            finally:
                srv.httpd.server_close()

    def test_remoteplay_https_e2e_stream_auth_input_and_spdx_guard(self) -> None:
        import struct
        from chaos_vr_baker.remote_play_relay import unpack_authenticated_relay_frame

        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            cert_dir = root / "tls"
            movies_dir = root / "movies"
            exp_dir = root / "experiences"
            movies_dir.mkdir()
            exp_dir.mkdir()

            cert_path, _, pin_hex = ensure_pinned_tls_cert(cert_dir, san_ips=["127.0.0.1"])
            server = CompanionServer(movies_dir, exp_dir, host="127.0.0.1", port=0, cert_dir=cert_dir)
            t = threading.Thread(target=server.serve_forever, daemon=True)
            t.start()
            try:
                client_ctx = ssl.create_default_context(cafile=str(cert_path))
                client_ctx.minimum_version = ssl.TLSVersion.TLSv1_3
                base = f"https://127.0.0.1:{server.port}"
                hdrs = {"X-ChaosVR-Token": server.token}
                bearer_hdrs = {"Authorization": f"Bearer {server.token}"}

                # Health reports remote_play_available=True.
                with urllib.request.urlopen(urllib.request.Request(f"{base}/api/v1/health", headers=hdrs), context=client_ctx, timeout=5) as r:
                    self.assertTrue(json.loads(r.read().decode("utf-8"))["remote_play_available"])

                # Bad token rejected (401) across remoteplay routes.
                with self.assertRaises(urllib.error.HTTPError) as ctx_401:
                    urllib.request.urlopen(
                        urllib.request.Request(f"{base}/api/v1/remoteplay/status", headers={"X-ChaosVR-Token": "bad-token-1234567890"}),
                        context=client_ctx,
                        timeout=5,
                    )
                self.assertEqual(ctx_401.exception.code, 401)

                # Bearer auth accepted on status endpoint.
                with urllib.request.urlopen(urllib.request.Request(f"{base}/api/v1/remoteplay/status", headers=bearer_hdrs), context=client_ctx, timeout=5) as r:
                    st = json.loads(r.read().decode("utf-8"))
                    self.assertTrue(st["available"])
                    self.assertFalse(st["active"])

                # Non-synthetic stream before start returns 409 Conflict.
                with self.assertRaises(urllib.error.HTTPError) as ctx_409:
                    urllib.request.urlopen(urllib.request.Request(f"{base}/api/v1/remoteplay/stream?max_frames=5", headers=hdrs), context=client_ctx, timeout=5)
                self.assertEqual(ctx_409.exception.code, 409)

                # Invalid depth model rejected (400).
                bad_req = urllib.request.Request(
                    f"{base}/api/v1/remoteplay/start",
                    data=json.dumps({
                        "capture_mode": "synthetic_test",
                        "depth_enabled": True,
                        "depth_model_id": "depth-anything-v2-large-fp16",
                        "depth_spdx_license": "CC-BY-NC-4.0",
                    }).encode("utf-8"),
                    headers={**hdrs, "Content-Type": "application/json"},
                    method="POST",
                )
                with self.assertRaises(urllib.error.HTTPError) as ctx_400:
                    urllib.request.urlopen(bad_req, context=client_ctx, timeout=5)
                self.assertEqual(ctx_400.exception.code, 400)

                # Start synthetic bridge with 7.1 PCM audio + Apache-2.0 depth map.
                start_req = urllib.request.Request(
                    f"{base}/api/v1/remoteplay/start",
                    data=json.dumps({
                        "capture_mode": "synthetic_test",
                        "codec": "hevc_nvenc",
                        "width": 1280,
                        "height": 720,
                        "fps": 60,
                        "audio_channels": 8,
                        "depth_enabled": True,
                        "depth_model_id": "depth-anything-v2-small-fp16",
                        "depth_spdx_license": "Apache-2.0",
                    }).encode("utf-8"),
                    headers={**hdrs, "Content-Type": "application/json"},
                    method="POST",
                )
                with urllib.request.urlopen(start_req, context=client_ctx, timeout=5) as r:
                    started = json.loads(r.read().decode("utf-8"))
                    self.assertTrue(started["active"])
                    self.assertTrue(started["depth_enabled"])

                # Stream 35 authenticated CVRP packets over HTTPS + verify X-ChaosVR-Server-Proof + HMAC-SHA256.
                nonce = "fedcba9876543210fedcba9876543210"
                stream_req = urllib.request.Request(
                    f"{base}/api/v1/remoteplay/stream?max_frames=35&synthetic=1",
                    headers={**hdrs, "X-ChaosVR-Nonce": nonce},
                )
                with urllib.request.urlopen(stream_req, context=client_ctx, timeout=10) as r:
                    self.assertEqual(r.status, 200)
                    self.assertEqual(r.headers["Content-Type"], "application/octet-stream")
                    self.assertEqual(
                        r.headers["X-ChaosVR-Server-Proof"],
                        compute_server_proof(server.token, pin_hex, nonce, "/api/v1/remoteplay/stream"),
                    )
                    raw_stream = r.read()

                offset = 0
                decoded_pkts = []
                while offset < len(raw_stream):
                    (plen,) = struct.unpack_from("!I", raw_stream, offset)
                    offset += 4
                    frame_bytes = raw_stream[offset : offset + plen]
                    offset += plen
                    pkt = unpack_authenticated_relay_frame(frame_bytes, server.token)
                    decoded_pkts.append(pkt)
                self.assertEqual(len(decoded_pkts), 35)
                self.assertEqual(decoded_pkts[0].sequence, 0)
                self.assertTrue(decoded_pkts[0].video_payload.startswith(b"\x00\x00\x00\x01"))
                self.assertEqual(decoded_pkts[0].audio_channels, 8)
                self.assertGreater(len(decoded_pkts[0].audio_pcm_f32le), 0)
                self.assertGreater(len(decoded_pkts[0].depth_u8_payload), 0)

                # Relay valid DualSense fallback input.
                in_req = urllib.request.Request(
                    f"{base}/api/v1/remoteplay/input",
                    data=json.dumps({
                        "vid": 0x054C,
                        "pid": 0x0CE6,
                        "buttons": 0x0001,
                        "hat": 0,
                        "axes": {"lx": 0.25, "ly": -0.5},
                        "triggers": {"l2": 0.0, "r2": 0.75},
                    }).encode("utf-8"),
                    headers={**hdrs, "Content-Type": "application/json"},
                    method="POST",
                )
                with urllib.request.urlopen(in_req, context=client_ctx, timeout=5) as r:
                    receipt = json.loads(r.read().decode("utf-8"))
                    self.assertTrue(receipt["accepted"])
                    self.assertEqual(receipt["inputs_received"], 1)

                # Reject out-of-range axis (400) and oversized input payload (413).
                bad_axis = urllib.request.Request(
                    f"{base}/api/v1/remoteplay/input",
                    data=json.dumps({"axes": {"lx": 1.5}}).encode("utf-8"),
                    headers={**hdrs, "Content-Type": "application/json"},
                    method="POST",
                )
                with self.assertRaises(urllib.error.HTTPError) as ctx_axis:
                    urllib.request.urlopen(bad_axis, context=client_ctx, timeout=5)
                self.assertEqual(ctx_axis.exception.code, 400)

                big_in = urllib.request.Request(
                    f"{base}/api/v1/remoteplay/input",
                    data=b"{" + (b'"a":1,' * 800) + b'"z":1}',
                    headers={**hdrs, "Content-Type": "application/json"},
                    method="POST",
                )
                with self.assertRaises(urllib.error.HTTPError) as ctx_big:
                    urllib.request.urlopen(big_in, context=client_ctx, timeout=5)
                self.assertEqual(ctx_big.exception.code, 413)

                # Stop bridge cleanly.
                stop_req = urllib.request.Request(f"{base}/api/v1/remoteplay/stop", headers=hdrs, method="POST")
                with urllib.request.urlopen(stop_req, context=client_ctx, timeout=5) as r:
                    stopped = json.loads(r.read().decode("utf-8"))
                    self.assertFalse(stopped["active"])
                    self.assertEqual(stopped["frames_sent"], 35)

                # Android client fields (/start metadata + flat /input) round-trip cleanly.
                android_start = urllib.request.Request(
                    f"{base}/api/v1/remoteplay/start",
                    data=json.dumps({
                        "target": "ps5",
                        "mode": "synthetic_test",
                        "upscale": "sgsr",
                        "surround71": True,
                        "panini_d": 0.5,
                        "fov_deg": 100.0,
                        "parallax_deg": 1.2,
                    }).encode("utf-8"),
                    headers={**hdrs, "Content-Type": "application/json"},
                    method="POST",
                )
                with urllib.request.urlopen(android_start, context=client_ctx, timeout=5) as r:
                    ast_res = json.loads(r.read().decode("utf-8"))
                    self.assertEqual(ast_res["audio_channels"], 8)
                    self.assertEqual(ast_res["projection"]["target"], "ps5")
                    self.assertEqual(ast_res["projection"]["panini_d"], 0.5)

                flat_in = urllib.request.Request(
                    f"{base}/api/v1/remoteplay/input",
                    data=json.dumps({
                        "device_vid": 0x054C,
                        "device_pid": 0x0CE6,
                        "ts_ms": 999,
                        "lx": 0.1,
                        "ly": -0.2,
                        "rx": 0.3,
                        "ry": -0.4,
                        "l2": 0.5,
                        "r2": 1.0,
                        "dx": -1.0,
                        "dy": 0.0,
                    }).encode("utf-8"),
                    headers={**hdrs, "Content-Type": "application/json"},
                    method="POST",
                )
                with urllib.request.urlopen(flat_in, context=client_ctx, timeout=5) as r:
                    frec = json.loads(r.read().decode("utf-8"))
                    self.assertTrue(frec["accepted"])
                    self.assertEqual(frec["input"]["vid"], 0x054C)
                    self.assertEqual(frec["input"]["sticks"]["lx"], 0.1)
                    self.assertEqual(frec["input"]["triggers"]["r2"], 1.0)
                    self.assertEqual(frec["input"]["hat"]["dx"], -1.0)

                # Live capture preflight returns JSON 503 BEFORE sending 200 chunked headers if ffmpeg missing.
                live_start = urllib.request.Request(
                    f"{base}/api/v1/remoteplay/start",
                    data=json.dumps({"capture_mode": "hdmi_uvc"}).encode("utf-8"),
                    headers={**hdrs, "Content-Type": "application/json"},
                    method="POST",
                )
                with urllib.request.urlopen(live_start, context=client_ctx, timeout=5) as r:
                    self.assertTrue(json.loads(r.read().decode("utf-8"))["active"])
                with mock.patch("chaos_vr_baker.remote_play_relay.shutil.which", return_value=None):
                    with self.assertRaises(urllib.error.HTTPError) as ctx_503:
                        urllib.request.urlopen(
                            urllib.request.Request(f"{base}/api/v1/remoteplay/stream?max_frames=5", headers=hdrs),
                            context=client_ctx,
                            timeout=5,
                        )
                self.assertEqual(ctx_503.exception.code, 503)
                urllib.request.urlopen(urllib.request.Request(f"{base}/api/v1/remoteplay/stop", headers=hdrs, method="POST"), context=client_ctx, timeout=5).close()
            finally:
                server.shutdown()

    def test_read_json_body_slowloris_timeout_returns_408(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            movies = root / "movies"
            exps = root / "experiences"
            movies.mkdir()
            exps.mkdir()
            state = CompanionState(movies, exps, "a" * 64, "b" * 32, cert_dir=root / "tls")
            handler_cls = _make_handler(state)
            inst = handler_cls.__new__(handler_cls)
            inst.headers = {"Content-Length": "16"}
            inst.close_connection = False
            inst.connection = mock.Mock()
            inst.connection.gettimeout.return_value = None
            inst.rfile = mock.Mock()
            inst.rfile.read.side_effect = TimeoutError("slow client")
            data, code, msg = inst._read_json_body(timeout_s=0.1)
            self.assertIsNone(data)
            self.assertEqual(code, 408)
            self.assertEqual(msg, "request_timeout")
            self.assertTrue(inst.close_connection)
            inst.connection.settimeout.assert_any_call(0.1)
            inst.connection.settimeout.assert_any_call(None)

    def test_quick_tunnel_start_replaces_stale_url_and_syncs_state_0600(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            cert_dir = Path(tmp) / "tls"
            cert_dir.mkdir(mode=0o700)
            state_path = cert_dir / TUNNEL_STATE_FILENAME
            stale_ts = "2020-01-01T00:00:00Z"
            stale_url = "https://stale-yesterday.trycloudflare.com"
            state_path.write_text(
                json.dumps({
                    "tunnel_url": stale_url,
                    "mode": "quick",
                    "ready": True,
                    "last_event": "old",
                    "updated_utc": stale_ts,
                    "pid": 999999,
                }),
                encoding="utf-8",
            )

            new_url = "https://today-fresh-vr.trycloudflare.com"
            seen_mid_start: dict[str, object] = {}

            class _FakeProc:
                def __init__(self, *args, **kwargs) -> None:
                    seen_mid_start.update(read_tunnel_state(cert_dir))
                    self.pid = 43210
                    self.stdout = iter([
                        "INF +--------------------------------------+\n",
                        f"INF |  {new_url}  |\n",
                    ])
                    self._done = threading.Event()
                    self._rc: int | None = None

                def poll(self) -> int | None:
                    return self._rc

                def wait(self, timeout: float | None = None) -> int:
                    self._done.wait(timeout=timeout if timeout is not None else 5.0)
                    if self._rc is None:
                        self._rc = 0
                    return self._rc

                def terminate(self) -> None:
                    self._rc = 0
                    self._done.set()

                def kill(self) -> None:
                    self._rc = -9
                    self._done.set()

            mgr = CloudflaredTunnelManager(8765, cert_dir=cert_dir, quick_tunnel=True)
            with mock.patch("chaos_vr_baker.companion_server._is_live_cloudflared_pid", return_value=False), \
                 mock.patch("chaos_vr_baker.companion_server.subprocess.Popen", side_effect=_FakeProc):
                got = mgr.start(timeout_s=3.0)
                self.assertEqual(got, new_url)
                # Stale previous-day URL was cleared before cloudflared emitted its new URL.
                self.assertEqual(seen_mid_start["tunnel_url"], "")
                self.assertFalse(seen_mid_start["ready"])
                synced = read_tunnel_state(cert_dir)
                self.assertEqual(synced["tunnel_url"], new_url)
                self.assertEqual(synced["mode"], "quick")
                self.assertTrue(synced["ready"])
                self.assertEqual(synced["pid"], 43210)
                self.assertNotEqual(synced["updated_utc"], stale_ts)
                if os.name == "posix":
                    self.assertEqual(stat.S_IMODE(os.lstat(state_path).st_mode), 0o600)
                self.assertEqual(list(cert_dir.glob("*.tmp")), [])
                mgr.stop()

    def test_adopt_live_quick_tunnel_rewrites_state_atomically_0600(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            cert_dir = Path(tmp) / "tls"
            cert_dir.mkdir(mode=0o700)
            state_path = cert_dir / TUNNEL_STATE_FILENAME
            live_url = "https://adopted-live-vr.trycloudflare.com"
            old_ts = "2020-01-01T00:00:00Z"
            state_path.write_text(
                json.dumps({
                    "tunnel_url": live_url,
                    "mode": "quick",
                    "ready": False,
                    "last_event": "stale",
                    "updated_utc": old_ts,
                    "pid": 54321,
                }),
                encoding="utf-8",
            )

            mgr = CloudflaredTunnelManager(8765, cert_dir=cert_dir, quick_tunnel=True)
            with mock.patch("chaos_vr_baker.companion_server._is_live_cloudflared_pid", return_value=True), \
                 mock.patch("chaos_vr_baker.companion_server.subprocess.Popen") as popen_mock:
                got = mgr.start(timeout_s=1.0)
            self.assertEqual(got, live_url)
            popen_mock.assert_not_called()
            synced = read_tunnel_state(cert_dir)
            self.assertEqual(synced["tunnel_url"], live_url)
            self.assertEqual(synced["mode"], "quick")
            self.assertTrue(synced["ready"])
            self.assertEqual(synced["pid"], 54321)
            self.assertEqual(synced["last_event"], "adopted live cloudflared tunnel pid=54321")
            self.assertNotEqual(synced["updated_utc"], old_ts)
            if os.name == "posix":
                self.assertEqual(stat.S_IMODE(os.lstat(state_path).st_mode), 0o600)
            self.assertEqual(list(cert_dir.glob("*.tmp")), [])
            mgr.stop()

            # Boolean PID must be rejected rather than adopted.
            state_path.write_text(
                json.dumps({
                    "tunnel_url": live_url,
                    "mode": "quick",
                    "ready": True,
                    "pid": True,
                }),
                encoding="utf-8",
            )
            mgr_bool = CloudflaredTunnelManager(8765, cert_dir=cert_dir, quick_tunnel=True)
            with mock.patch("chaos_vr_baker.companion_server._is_live_cloudflared_pid", return_value=True), \
                 mock.patch("chaos_vr_baker.companion_server.threading.Thread"):
                mgr_bool._ready_event.set()
                mgr_bool.start(timeout_s=0.1)
            self.assertFalse(mgr_bool._adopted_tunnel)

    def test_tunnel_state_symlink_nofollow_refusal_and_crash_safety(self) -> None:
        import errno

        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            outside = root / "outside-secret.json"
            outside.write_text('{"sentinel": true}\n', encoding="utf-8")

            cert_dir = root / "tls"
            cert_dir.mkdir(mode=0o700)
            state_path = cert_dir / TUNNEL_STATE_FILENAME

            if os.name == "posix":
                # 1. Symlinked cert_dir refused on write and returns {} on read.
                link_dir = root / "tls-link"
                real_target_dir = root / "real-target-dir"
                real_target_dir.mkdir()
                link_dir.symlink_to(real_target_dir)
                with self.assertRaises(OSError) as dir_err:
                    write_tunnel_state(link_dir, "https://bad-vr.trycloudflare.com", "quick", ready=True, pid=2222)
                self.assertEqual(dir_err.exception.errno, errno.ELOOP)
                self.assertEqual(read_tunnel_state(link_dir), {})
                self.assertFalse((real_target_dir / TUNNEL_STATE_FILENAME).exists())

                # 2. Symlinked cloudflared-tunnel.json refused on write and returns {} on read.
                state_path.symlink_to(outside)
                with self.assertRaises(OSError) as file_err:
                    write_tunnel_state(cert_dir, "https://bad-vr.trycloudflare.com", "quick", ready=True, pid=2222)
                self.assertEqual(file_err.exception.errno, errno.ELOOP)
                self.assertEqual(read_tunnel_state(cert_dir), {})
                self.assertEqual(outside.read_text(encoding="utf-8"), '{"sentinel": true}\n')
                state_path.unlink()

            # 3. Temp file open enforces O_NOFOLLOW | O_EXCL | O_CREAT with 0600 mode.
            observed_opens: list[tuple[str, int, int]] = []
            real_os_open = os.open

            def _spy_open(path, flags, mode=0o600, *, dir_fd=None):
                observed_opens.append((str(path), flags, mode))
                return real_os_open(path, flags, mode, dir_fd=dir_fd)

            with mock.patch("chaos_vr_baker.companion_server.os.open", side_effect=_spy_open):
                write_tunnel_state(cert_dir, "https://good-vr.trycloudflare.com", "quick", ready=True, pid=3333)
            tmp_opens = [item for item in observed_opens if item[0].endswith(".tmp")]
            self.assertEqual(len(tmp_opens), 1)
            _, tmp_flags, tmp_mode = tmp_opens[0]
            self.assertTrue(tmp_flags & os.O_CREAT)
            self.assertTrue(tmp_flags & os.O_EXCL)
            if hasattr(os, "O_NOFOLLOW"):
                self.assertTrue(tmp_flags & os.O_NOFOLLOW)
            self.assertEqual(tmp_mode, 0o600)
            if os.name == "posix":
                self.assertEqual(stat.S_IMODE(os.lstat(state_path).st_mode), 0o600)

            # 4. Simulated crash during fsync or os.replace leaves prior valid JSON intact & no .tmp files.
            prior_bytes = state_path.read_bytes()
            with mock.patch("chaos_vr_baker.companion_server.os.fsync", side_effect=OSError(errno.EIO, "simulated fsync crash")):
                with self.assertRaises(OSError):
                    write_tunnel_state(cert_dir, "https://crash-vr.trycloudflare.com", "quick", ready=True, pid=4444)
            self.assertEqual(state_path.read_bytes(), prior_bytes)
            if os.name == "posix":
                self.assertEqual(stat.S_IMODE(os.lstat(state_path).st_mode), 0o600)
            self.assertEqual(list(cert_dir.glob("*.tmp")), [])

            with mock.patch("chaos_vr_baker.companion_server.os.replace", side_effect=OSError(errno.ENOSPC, "simulated rename crash")):
                with self.assertRaises(OSError):
                    write_tunnel_state(cert_dir, "https://crash2-vr.trycloudflare.com", "quick", ready=True, pid=5555)
            self.assertEqual(state_path.read_bytes(), prior_bytes)
            if os.name == "posix":
                self.assertEqual(stat.S_IMODE(os.lstat(state_path).st_mode), 0o600)
            self.assertEqual(list(cert_dir.glob("*.tmp")), [])

            # 5. Supervisor handles OSError during state write without crashing silently or corrupting JSON.
            mgr = CloudflaredTunnelManager(8765, cert_dir=cert_dir, quick_tunnel=True)

            class _UrlProc:
                def __init__(self, *args, **kwargs) -> None:
                    self.pid = 65432
                    self.stdout = iter(["INF https://fail-write-vr.trycloudflare.com\n"])
                    self._rc: int | None = None

                def poll(self) -> int | None:
                    return self._rc

                def wait(self, timeout: float | None = None) -> int:
                    mgr._stop_event.set()
                    self._rc = 0
                    return 0

                def terminate(self) -> None:
                    self._rc = 0

                def kill(self) -> None:
                    self._rc = -9

            with mock.patch("chaos_vr_baker.companion_server.subprocess.Popen", side_effect=_UrlProc), \
                 mock.patch("chaos_vr_baker.companion_server.write_tunnel_state", side_effect=OSError(errno.ENOSPC, "disk full")):
                mgr._supervise(["cloudflared"], {}, "quick")
            self.assertEqual(state_path.read_bytes(), prior_bytes)
            self.assertEqual(mgr.tunnel_url, "")
            self.assertFalse(mgr._ready_event.is_set())
            self.assertIn("tunnel state write failed", str(mgr.diagnostics()["tunnel_last_event"]))

    def test_tunnel_state_r1_hardening_nofollow_fifo_fdleak_fallback_and_adopted_death(self) -> None:
        import errno
        from chaos_vr_baker.companion_server import _SUPPORTS_DIR_FD, _open_cert_dir_nofollow

        if os.name == "posix":
            self.assertTrue(_SUPPORTS_DIR_FD)

        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            cert_dir = root / "tls"
            cert_dir.mkdir(mode=0o700)

            # 1. _open_cert_dir_nofollow opens raw path directly without calling Path.resolve().
            if _SUPPORTS_DIR_FD:
                with mock.patch.object(Path, "resolve", side_effect=AssertionError("must not call resolve()")):
                    opened_path, dir_fd = _open_cert_dir_nofollow(cert_dir, create=False)
                    os.close(dir_fd)
                self.assertEqual(opened_path, cert_dir)

            # 2. POSIX-only FIFO refusal (O_NONBLOCK prevents hang) on read and EINVAL on write.
            if os.name == "posix" and hasattr(os, "mkfifo"):
                fifo_path = cert_dir / TUNNEL_STATE_FILENAME
                os.mkfifo(fifo_path)
                try:
                    self.assertEqual(read_tunnel_state(cert_dir), {})
                    with self.assertRaises(OSError) as fifo_err:
                        write_tunnel_state(cert_dir, "https://fifo-vr.trycloudflare.com", "quick", ready=True, pid=1111)
                    self.assertEqual(fifo_err.exception.errno, errno.EINVAL)
                finally:
                    fifo_path.unlink()

            # 3. os.fdopen failure closes the raw fd and cleans up the .tmp file (no FD leak).
            closed_fds: list[int] = []
            real_close = os.close

            def _track_close(fd: int) -> None:
                closed_fds.append(fd)
                real_close(fd)

            with mock.patch("chaos_vr_baker.companion_server.os.fdopen", side_effect=OSError(errno.EMFILE, "fdopen failed")), \
                 mock.patch("chaos_vr_baker.companion_server.os.close", side_effect=_track_close):
                with self.assertRaises(OSError):
                    write_tunnel_state(cert_dir, "https://fdleak-vr.trycloudflare.com", "quick", ready=True, pid=2222)
            self.assertGreaterEqual(len(closed_fds), 2 if _SUPPORTS_DIR_FD else 1)  # temp fd (+ dir_fd when supported) closed
            self.assertEqual(list(cert_dir.glob("*.tmp")), [])

            # 4. Non-dir_fd (Windows fallback) path writes atomically and reads back cleanly.
            with mock.patch("chaos_vr_baker.companion_server._SUPPORTS_DIR_FD", False):
                win_path = write_tunnel_state(cert_dir, "https://win-fallback-vr.trycloudflare.com", "quick", ready=True, pid=3333)
                self.assertEqual(win_path.name, TUNNEL_STATE_FILENAME)
                win_saved = read_tunnel_state(cert_dir)
                self.assertEqual(win_saved["tunnel_url"], "https://win-fallback-vr.trycloudflare.com")
                self.assertEqual(win_saved["pid"], 3333)
                if os.name == "posix":
                    self.assertEqual(stat.S_IMODE(os.lstat(win_path).st_mode), 0o600)
                self.assertEqual(list(cert_dir.glob("*.tmp")), [])

            # 5. Adopted live quick tunnel death is detected in diagnostics() and synced to disk.
            live_url = "https://adopted-dies-vr.trycloudflare.com"
            write_tunnel_state(cert_dir, live_url, "quick", ready=True, pid=77777)
            mgr_adopt = CloudflaredTunnelManager(8765, cert_dir=cert_dir, quick_tunnel=True)
            try:
                with mock.patch("chaos_vr_baker.companion_server._is_live_cloudflared_pid", return_value=True):
                    self.assertEqual(mgr_adopt.start(timeout_s=1.0), live_url)
                with mock.patch("chaos_vr_baker.companion_server._is_live_cloudflared_pid", return_value=False):
                    diag = mgr_adopt.diagnostics()
                self.assertFalse(diag["tunnel_ready"])
                self.assertEqual(diag["tunnel_url"], "")
                self.assertEqual(diag["tunnel_mode"], "error")
                dead_disk = read_tunnel_state(cert_dir)
                self.assertFalse(dead_disk["ready"])
                self.assertEqual(dead_disk["tunnel_url"], "")
                self.assertEqual(dead_disk["mode"], "error")
            finally:
                mgr_adopt.stop()

            # 6. Uniform OSError handling: adopt/static/named never flip ready/tunnel_url on failed write.
            write_tunnel_state(cert_dir, live_url, "quick", ready=True, pid=88888)
            mgr_adopt_fail = CloudflaredTunnelManager(8765, cert_dir=cert_dir, quick_tunnel=True)
            with mock.patch("chaos_vr_baker.companion_server._is_live_cloudflared_pid", return_value=True), \
                 mock.patch("chaos_vr_baker.companion_server.write_tunnel_state", side_effect=OSError(errno.ENOSPC, "disk full")):
                self.assertEqual(mgr_adopt_fail._try_adopt_live_quick_tunnel(), "")
            self.assertFalse(mgr_adopt_fail._adopted_tunnel)
            self.assertEqual(mgr_adopt_fail.tunnel_url, "")
            self.assertFalse(mgr_adopt_fail._ready_event.is_set())
            self.assertIn("tunnel state write failed", str(mgr_adopt_fail.diagnostics()["tunnel_last_event"]))

            mgr_static_fail = CloudflaredTunnelManager(8765, cert_dir=cert_dir, named_tunnel_url="https://static-vr.example.com")
            with mock.patch("chaos_vr_baker.companion_server.write_tunnel_state", side_effect=OSError(errno.ENOSPC, "disk full")):
                self.assertEqual(mgr_static_fail.start(timeout_s=0.1), "")
            self.assertEqual(mgr_static_fail.tunnel_url, "")
            self.assertEqual(mgr_static_fail.mode, "error")
            self.assertFalse(mgr_static_fail._ready_event.is_set())

            named_pub = mock.Mock()
            mgr_named_fail = CloudflaredTunnelManager(
                8765,
                cert_dir=cert_dir,
                named_tunnel_url="https://named-vr.example.com",
                beacon_publisher=named_pub,
            )
            mgr_named_fail.tunnel_url = "https://named-vr.example.com"
            closed_stdout = False

            class _CloseableStdout:
                def __init__(self, lines: list[str]) -> None:
                    self._it = iter(lines)

                def __iter__(self):
                    return self

                def __next__(self) -> str:
                    return next(self._it)

                def close(self) -> None:
                    nonlocal closed_stdout
                    closed_stdout = True

            class _NamedProc:
                def __init__(self, *args, **kwargs) -> None:
                    self.pid = 99991
                    self.stdout = _CloseableStdout(["INF Registered tunnel connection connIndex=0\n"])

                def poll(self) -> int:
                    return 0

                def wait(self, timeout: float | None = None) -> int:
                    mgr_named_fail._stop_event.set()
                    return 0

                def terminate(self) -> None:
                    pass

                def kill(self) -> None:
                    pass

            with mock.patch("chaos_vr_baker.companion_server.subprocess.Popen", side_effect=_NamedProc), \
                 mock.patch("chaos_vr_baker.companion_server.write_tunnel_state", side_effect=OSError(errno.ENOSPC, "disk full")):
                mgr_named_fail._supervise(["cloudflared"], {}, "named")
            self.assertTrue(closed_stdout)
            self.assertFalse(mgr_named_fail._ready_event.is_set())
            named_pub.notify_tunnel_url.assert_not_called()
            self.assertIn("tunnel state write failed", str(mgr_named_fail.diagnostics()["tunnel_last_event"]))

            # 7. _notify_beacon skips publishing once _stop_event is set.
            mgr_stopped = CloudflaredTunnelManager(
                8765,
                cert_dir=cert_dir,
                beacon_publisher=named_pub,
            )
            mgr_stopped._stop_event.set()
            mgr_stopped._notify_beacon("https://after-stop.trycloudflare.com", force=True)
            named_pub.notify_tunnel_url.assert_not_called()

    def test_adopted_quick_tunnel_watchdog_detects_exit_clears_ready_and_respawns_165(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            cert_dir = Path(tmp) / "tls"
            cert_dir.mkdir(mode=0o700)
            old_url = "https://adopted-old-vr.trycloudflare.com"
            new_url = "https://respawned-new-vr.trycloudflare.com"
            write_tunnel_state(cert_dir, old_url, "quick", ready=True, last_event="registered", pid=65432)

            alive_flag = {"alive": True}
            respawn_ready = threading.Event()
            observed_states: list[tuple[bool, str, str]] = []
            real_write = write_tunnel_state

            def tracking_write(cdir: Path, url: str, mode: str, **kwargs: object) -> Path:
                p = real_write(cdir, url, mode, **kwargs)
                observed_states.append((bool(kwargs.get("ready")), url, str(kwargs.get("last_event", ""))))
                if url == new_url and kwargs.get("ready") is True:
                    respawn_ready.set()
                return p

            class _RespawnProc:
                def __init__(self, *args: object, **kwargs: object) -> None:
                    self.pid = 77777
                    self._gate = threading.Event()
                    self.stdout = self._iter_lines()

                def _iter_lines(self):
                    yield f"INF |  {new_url}  |\n"
                    self._gate.wait(timeout=5.0)

                def poll(self) -> int | None:
                    return 0 if self._gate.is_set() else None

                def wait(self, timeout: float | None = None) -> int:
                    self._gate.wait(timeout=timeout or 5.0)
                    return 0

                def terminate(self) -> None:
                    self._gate.set()

                def kill(self) -> None:
                    self._gate.set()

            beacon_mock = mock.Mock()
            mgr = CloudflaredTunnelManager(
                8765,
                cert_dir=cert_dir,
                quick_tunnel=True,
                beacon_publisher=beacon_mock,
                adopted_poll_interval_s=0.02,
            )

            with mock.patch(
                "chaos_vr_baker.companion_server._is_live_cloudflared_pid",
                side_effect=lambda pid, port: alive_flag["alive"] and pid == 65432,
            ), mock.patch(
                "chaos_vr_baker.companion_server.write_tunnel_state",
                side_effect=tracking_write,
            ), mock.patch(
                "chaos_vr_baker.companion_server.subprocess.Popen",
                side_effect=_RespawnProc,
            ) as popen_mock:
                try:
                    self.assertEqual(mgr.start(timeout_s=1.0), old_url)
                    self.assertTrue(mgr._adopted_tunnel)
                    popen_mock.assert_not_called()
                    beacon_mock.notify_tunnel_url.assert_called_once_with(old_url, force=True)

                    # Simulate adopted cloudflared process exiting silently overnight (#165).
                    alive_flag["alive"] = False
                    self.assertTrue(respawn_ready.wait(timeout=3.0), f"watchdog did not respawn: {observed_states}")

                    self.assertEqual(popen_mock.call_count, 1)
                    self.assertFalse(mgr._adopted_tunnel)
                    self.assertIsNone(mgr._adopted_pid)
                    beacon_mock.clear_tunnel_url.assert_called()
                    beacon_mock.notify_tunnel_url.assert_any_call(new_url, force=True)

                    # Verify intermediate ready=False state was written before respawn succeeded.
                    self.assertTrue(
                        any(ready is False and url == "" and "exited; respawning" in ev for ready, url, ev in observed_states),
                        observed_states,
                    )
                    final_disk = read_tunnel_state(cert_dir)
                    self.assertTrue(final_disk["ready"])
                    self.assertEqual(final_disk["tunnel_url"], new_url)
                    self.assertEqual(final_disk["pid"], 77777)
                finally:
                    mgr.stop()

            # R1 race regression: double start() reuses existing watchdog without spawning duplicate threads,
            # and stop() during live adoption preserves cloudflared-tunnel.json.
            write_tunnel_state(cert_dir, old_url, "quick", ready=True, last_event="registered", pid=65432)
            mgr_dup = CloudflaredTunnelManager(
                8765,
                cert_dir=cert_dir,
                quick_tunnel=True,
                adopted_poll_interval_s=1.0,
            )
            with mock.patch("chaos_vr_baker.companion_server._is_live_cloudflared_pid", return_value=True):
                try:
                    self.assertEqual(mgr_dup.start(timeout_s=1.0), old_url)
                    first_watchdog = mgr_dup._watchdog_thread
                    self.assertIsNotNone(first_watchdog)
                    self.assertEqual(mgr_dup.start(timeout_s=1.0), old_url)
                    self.assertIs(mgr_dup._watchdog_thread, first_watchdog)
                finally:
                    mgr_dup.stop()
            preserved = read_tunnel_state(cert_dir)
            self.assertEqual(preserved["tunnel_url"], old_url)
            self.assertEqual(preserved["pid"], 65432)

            # R2 regression: RendezvousBeaconPublisher.clear_tunnel_url() clears target so dead URLs stop rebroadcasting.
            from chaos_vr_baker.rendezvous_beacon import RendezvousBeaconPublisher
            pub = RendezvousBeaconPublisher(
                "0123456789abcdef0123456789abcdef",
                "a" * 64,
                interval_s=3600.0,
                publish_fn=lambda *a, **kw: (True, "ok"),
            )
            pub._target_url = old_url
            pub._dirty = True
            pub.clear_tunnel_url()
            self.assertEqual(pub._target_url, "")
            self.assertFalse(pub._dirty)

    def test_d1a_named_tunnel_token_file_0600_symlink_and_quick_fallback(self) -> None:
        """D1-A parity: Named Tunnel enforces 0600/0400 + O_NOFOLLOW + UID; Quick Tunnel fallback preserved."""
        from chaos_vr_baker import cli as baker_cli

        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            cert_dir = root / "tls"
            cert_dir.mkdir(mode=0o700)
            tok_file = root / "named-tunnel.token"
            tok_value = "eyJh-d1a-named-tunnel-secret-9876543210"
            tok_file.write_text(tok_value + "\n", encoding="utf-8")

            if os.name == "posix":
                # 1. Non-0600/0400 modes MUST fail closed (real 0o700 on disk + lstat checks for group/world bits
                # so test fixtures never create world-readable files on disk).
                os.chmod(tok_file, 0o700)
                mgr_exec = CloudflaredTunnelManager(
                    8765,
                    cert_dir=cert_dir,
                    quick_tunnel=True,
                    token_file=tok_file,
                    named_tunnel_url="https://vr.automatest.org",
                )
                with self.assertRaises(PermissionError, msg="mode 0o700 must fail"):
                    mgr_exec.build_command_and_env()

                os.chmod(tok_file, 0o600)
                base_st = os.lstat(tok_file)
                for bad_mode in (0o644, 0o640, 0o604, 0o777):
                    bad_st = os.stat_result(
                        (
                            stat.S_IFREG | bad_mode,
                            base_st.st_ino,
                            base_st.st_dev,
                            base_st.st_nlink,
                            base_st.st_uid,
                            base_st.st_gid,
                            base_st.st_size,
                            base_st.st_atime,
                            base_st.st_mtime,
                            base_st.st_ctime,
                        )
                    )
                    with mock.patch("chaos_vr_baker.companion_server.os.lstat", return_value=bad_st):
                        mgr_bad = CloudflaredTunnelManager(
                            8765,
                            cert_dir=cert_dir,
                            quick_tunnel=True,
                            token_file=tok_file,
                            named_tunnel_url="https://vr.automatest.org",
                        )
                        with self.assertRaises(PermissionError, msg=f"mode {oct(bad_mode)} must fail"):
                            mgr_bad.build_command_and_env()

                # 2. Symlink target MUST fail closed even if target file itself is 0600.
                sym_tok = root / "symlink.token"
                os.symlink(tok_file, sym_tok)
                mgr_sym = CloudflaredTunnelManager(
                    8765,
                    cert_dir=cert_dir,
                    token_file=sym_tok,
                    named_tunnel_url="https://vr.automatest.org",
                )
                with self.assertRaises(PermissionError):
                    mgr_sym.build_command_and_env()

                # 3. Directory MUST fail closed.
                dir_tok = root / "dir.token"
                dir_tok.mkdir(mode=0o700)
                with self.assertRaises(PermissionError):
                    CloudflaredTunnelManager(8765, cert_dir=cert_dir, token_file=dir_tok).build_command_and_env()

                # 4. UID mismatch (lstat AND post-open fstat TOCTOU) and fstat mode swap MUST fail closed.
                fake_st = os.lstat(tok_file)
                fake_uid_st = os.stat_result(
                    (
                        fake_st.st_mode,
                        fake_st.st_ino,
                        fake_st.st_dev,
                        fake_st.st_nlink,
                        os.getuid() + 1,
                        fake_st.st_gid,
                        fake_st.st_size,
                        fake_st.st_atime,
                        fake_st.st_mtime,
                        fake_st.st_ctime,
                    )
                )
                with mock.patch("chaos_vr_baker.companion_server.os.lstat", return_value=fake_uid_st):
                    with self.assertRaises(PermissionError):
                        CloudflaredTunnelManager(8765, cert_dir=cert_dir, token_file=tok_file).build_command_and_env()
                with mock.patch("chaos_vr_baker.companion_server.os.fstat", return_value=fake_uid_st):
                    with self.assertRaises(PermissionError):
                        CloudflaredTunnelManager(8765, cert_dir=cert_dir, token_file=tok_file).build_command_and_env()
                fake_fmode_st = os.stat_result(
                    (
                        stat.S_IFREG | 0o644,
                        fake_st.st_ino,
                        fake_st.st_dev,
                        fake_st.st_nlink,
                        fake_st.st_uid,
                        fake_st.st_gid,
                        fake_st.st_size,
                        fake_st.st_atime,
                        fake_st.st_mtime,
                        fake_st.st_ctime,
                    )
                )
                with mock.patch("chaos_vr_baker.companion_server.os.fstat", return_value=fake_fmode_st):
                    with self.assertRaises(PermissionError):
                        CloudflaredTunnelManager(8765, cert_dir=cert_dir, token_file=tok_file).build_command_and_env()

                # 4b. Invalid UTF-8, >16 KiB, whitespace/non-ASCII, and short tokens MUST fail closed.
                bad_utf8 = root / "bad-utf8.token"
                bad_utf8.write_bytes(b"\xff\xfe" * 20)
                os.chmod(bad_utf8, 0o600)
                with self.assertRaises(ValueError):
                    CloudflaredTunnelManager(8765, cert_dir=cert_dir, token_file=bad_utf8).build_command_and_env()

                huge_tok = root / "huge.token"
                huge_tok.write_text("A" * (17 * 1024), encoding="utf-8")
                os.chmod(huge_tok, 0o600)
                with self.assertRaises(ValueError):
                    CloudflaredTunnelManager(8765, cert_dir=cert_dir, token_file=huge_tok).build_command_and_env()

                ws_tok = root / "ws.token"
                ws_tok.write_text("eyJh-bad token\u200b1234567890", encoding="utf-8")
                os.chmod(ws_tok, 0o600)
                with self.assertRaises(ValueError):
                    CloudflaredTunnelManager(8765, cert_dir=cert_dir, token_file=ws_tok).build_command_and_env()

                # 5. Both 0600 and 0400 owner-only files succeed with zero-argv TUNNEL_TOKEN.
                for good_mode in (0o600, 0o400):
                    os.chmod(tok_file, good_mode)
                    mgr_ok = CloudflaredTunnelManager(
                        8765,
                        cert_dir=cert_dir,
                        token_file=tok_file,
                        named_tunnel_url="https://vr.automatest.org",
                    )
                    argv, env, mode = mgr_ok.build_command_and_env()
                    self.assertEqual(mode, "named")
                    self.assertEqual(env["TUNNEL_TOKEN"], tok_value)
                    self.assertNotIn("CHAOSVR_CLOUDFLARED_TOKEN", env)
                    self.assertNotIn("CHAOSVR_CLOUDFLARED_TOKEN_FILE", env)
                    self.assertFalse(any(tok_value in arg for arg in argv))
                    self.assertEqual(argv[-3:], ["tunnel", "--no-autoupdate", "run"])
                os.chmod(tok_file, 0o600)

                # 6. Env-var parity (CHAOSVR_CLOUDFLARED_TOKEN_FILE) honors 0600 and fails closed on 0644.
                with mock.patch.dict(
                    os.environ,
                    {"CHAOSVR_CLOUDFLARED_TOKEN_FILE": str(tok_file)},
                    clear=False,
                ):
                    mgr_env = CloudflaredTunnelManager(
                        8765,
                        cert_dir=cert_dir,
                        quick_tunnel=True,
                        named_tunnel_url="https://vr.automatest.org",
                    )
                    argv_env, env_out, mode_env = mgr_env.build_command_and_env()
                    self.assertEqual(mode_env, "named")
                    self.assertEqual(env_out["TUNNEL_TOKEN"], tok_value)
                    self.assertNotIn("CHAOSVR_CLOUDFLARED_TOKEN_FILE", env_out)
                    self.assertFalse(any(tok_value in arg for arg in argv_env))

                os.chmod(tok_file, 0o700)
                with mock.patch.dict(
                    os.environ,
                    {"CHAOSVR_CLOUDFLARED_TOKEN_FILE": str(tok_file)},
                    clear=False,
                ):
                    with self.assertRaises(PermissionError):
                        CloudflaredTunnelManager(
                            8765,
                            cert_dir=cert_dir,
                            quick_tunnel=True,
                            named_tunnel_url="https://vr.automatest.org",
                        ).build_command_and_env()

                # 7. CLI --serve fails closed with exit code 2 when token file is not 0600/0400.
                rc = baker_cli.main(
                    [
                        "--serve",
                        "--cert-dir",
                        str(cert_dir),
                        "--cloudflared-token-file",
                        str(tok_file),
                        "--public-url",
                        "https://vr.automatest.org",
                    ]
                )
                self.assertEqual(rc, 2)
                os.chmod(tok_file, 0o600)

            # 8. Quick Tunnel fallback is preserved cleanly when no Named Tunnel token is configured.
            with mock.patch.dict(
                os.environ,
                {"CHAOSVR_CLOUDFLARED_TOKEN": "", "CHAOSVR_CLOUDFLARED_TOKEN_FILE": ""},
                clear=False,
            ):
                q_mgr = CloudflaredTunnelManager(8765, cert_dir=cert_dir, quick_tunnel=True)
                q_argv, q_env, q_mode = q_mgr.build_command_and_env()
                self.assertEqual(q_mode, "quick")
                self.assertIn("--url", q_argv)
                self.assertIn("https://127.0.0.1:8765", q_argv)
                self.assertNotIn("TUNNEL_TOKEN", q_env)

            # 9. Named Tunnel start() + registered tunnel connection writes 0600 atomic state without racing stop().
            class _FakeNamedProc:
                def __init__(self) -> None:
                    self.pid = 88888
                    self._closed = threading.Event()
                    self.stdout = self._gen()

                def _gen(self):
                    yield "INF Registered tunnel connection connIndex=0\n"
                    self._closed.wait(timeout=5.0)

                def poll(self) -> int | None:
                    return 0 if self._closed.is_set() else None

                def wait(self, timeout: float | None = None) -> int:
                    self._closed.wait(timeout=timeout or 1.0)
                    return 0

                def terminate(self) -> None:
                    self._closed.set()

                def kill(self) -> None:
                    self._closed.set()

            beacon_mock = mock.MagicMock()
            mgr_live = CloudflaredTunnelManager(
                8765,
                cert_dir=cert_dir,
                token_file=tok_file,
                named_tunnel_url="https://vr.automatest.org",
                beacon_enabled=True,
                beacon_publisher=beacon_mock,
            )
            with mock.patch("chaos_vr_baker.companion_server.subprocess.Popen", return_value=_FakeNamedProc()):
                try:
                    url = mgr_live.start(timeout_s=2.0)
                    self.assertEqual(url, "https://vr.automatest.org")
                    self.assertEqual(mgr_live.mode, "named")
                    disk_state = read_tunnel_state(cert_dir)
                    self.assertEqual(disk_state["tunnel_url"], "https://vr.automatest.org")
                    self.assertEqual(disk_state["mode"], "named")
                    self.assertTrue(disk_state["ready"])
                    self.assertEqual(disk_state["pid"], 88888)
                    if os.name == "posix":
                        self.assertEqual(stat.S_IMODE(os.stat(cert_dir / TUNNEL_STATE_FILENAME).st_mode), 0o600)
                    beacon_mock.notify_tunnel_url.assert_called_once_with("https://vr.automatest.org", force=True)
                finally:
                    mgr_live.stop()

            # 10. Named Tunnel spawn OSError clears tunnel_url, does NOT publish beacon, and returns "".
            beacon_err = mock.MagicMock()
            mgr_err = CloudflaredTunnelManager(
                8765,
                cert_dir=cert_dir,
                token_file=tok_file,
                named_tunnel_url="https://vr.automatest.org",
                beacon_enabled=True,
                beacon_publisher=beacon_err,
            )
            with mock.patch("chaos_vr_baker.companion_server.subprocess.Popen", side_effect=OSError("missing binary")):
                try:
                    err_url = mgr_err.start(timeout_s=2.0)
                    self.assertEqual(err_url, "")
                    self.assertEqual(mgr_err.mode, "error")
                    beacon_err.notify_tunnel_url.assert_not_called()
                    beacon_err.clear_tunnel_url.assert_called()
                finally:
                    mgr_err.stop()

            # 11. Named Tunnel with empty named_tunnel_url clears stale prior tunnel state on disk.
            write_tunnel_state(cert_dir, "https://stale-old.trycloudflare.com", "quick", ready=True, pid=12345)
            mgr_empty_url = CloudflaredTunnelManager(
                8765,
                cert_dir=cert_dir,
                token_file=tok_file,
                named_tunnel_url="",
                beacon_enabled=False,
            )
            with mock.patch("chaos_vr_baker.companion_server.subprocess.Popen", return_value=_FakeNamedProc()):
                try:
                    mgr_empty_url.start(timeout_s=2.0)
                    cleared_disk = read_tunnel_state(cert_dir)
                    self.assertEqual(cleared_disk["tunnel_url"], "")
                    self.assertEqual(cleared_disk["mode"], "named")
                    self.assertFalse(cleared_disk["ready"])
                finally:
                    mgr_empty_url.stop()

            # 12. Standard & URL-safe base64 JSON Cloudflare tunnel tokens (+, /, ==) are fully redacted.
            import base64
            dotless_cf_tok = "eyJhIjoiMTIzNDU2Nzg5MCIsInQiOiJhYmNkZWZnaGlqa2xtbm9wIiwicyI6InNlY3JldCJ9"
            std_b64_tok = base64.b64encode(
                b'{"a":"0123456789abcdef0123456789abcdef","t":"11111111-2222-3333-4444-555555555555","s":"???>>>~~~secret1234567890"}'
            ).decode("ascii")
            early_slash_tok = base64.b64encode(
                b'{"a":"?>?","t":"11111111-2222-3333-4444-555555555555","s":"superSecretKey999999"}'
            ).decode("ascii")
            for raw_tok in (dotless_cf_tok, std_b64_tok, early_slash_tok):
                red = redact_tunnel_output(f"ERR auth failed {raw_tok} end")
                self.assertEqual(red, "ERR auth failed <REDACTED> end")

    def test_e2e_137_http_baker_atomic_tunnel_82dba_limiter_dad_copilot_and_voxel_emerald(self) -> None:
        """Real #137 E2E: pinned TLS leaf-cert.pem -> atomic tunnel JSON -> <=82 dBA -> Dad Co-Pilot -> Voxel Emerald."""
        import math
        import secrets

        repo_root = Path(__file__).resolve().parents[1]
        for extra_dir in (repo_root / "scripts" / "release", repo_root / "scripts" / "ci"):
            if str(extra_dir) not in sys.path:
                sys.path.insert(0, str(extra_dir))

        import check_coppa_zero_egress
        import release_contract
        from chaos_vr_baker import caliber_baker_theme, vr_spatial_design_md_compiler

        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            cert_dir = root / "companion-tls"
            movies_dir = root / "movies"
            exp_dir = root / "experiences"
            thumbs_dir = root / "thumbs"
            movies_dir.mkdir()
            exp_dir.mkdir()

            # 1. Seed stale previous-day cloudflared-tunnel.json and start real pinned TLSv1.3 Baker.
            cert_path, _key_path, spki_pin = ensure_pinned_tls_cert(cert_dir, san_ips=["127.0.0.1"])
            self.assertEqual(cert_path.name, "leaf-cert.pem")
            self.assertFalse((cert_dir / "cert.pem").exists())

            stale_ts = "2020-01-01T00:00:00Z"
            state_path = cert_dir / TUNNEL_STATE_FILENAME
            state_path.write_text(
                json.dumps({
                    "tunnel_url": "https://stale-prev-day.trycloudflare.com",
                    "mode": "quick",
                    "ready": True,
                    "last_event": "stale",
                    "updated_utc": stale_ts,
                    "pid": 999999,
                }),
                encoding="utf-8",
            )

            fresh_url = "https://live-e2e-137.trycloudflare.com"

            class _FakeTunnelProc:
                def __init__(self, *args, **kwargs) -> None:
                    self.pid = 65432
                    self._done = threading.Event()
                    self._rc: int | None = None
                    self.stdout = self._lines()

                def _lines(self):
                    yield f"INF |  {fresh_url}  |\n"
                    self._done.wait(timeout=5.0)

                def poll(self) -> int | None:
                    return self._rc

                def wait(self, timeout: float | None = None) -> int:
                    self._done.wait(timeout=timeout if timeout is not None else 2.0)
                    if self._rc is None:
                        self._rc = 0
                    return self._rc

                def terminate(self) -> None:
                    self._rc = 0
                    self._done.set()

                def kill(self) -> None:
                    self._rc = -9
                    self._done.set()

            tunnel_mgr = CloudflaredTunnelManager(8765, cert_dir=cert_dir, quick_tunnel=True)
            try:
                with mock.patch("chaos_vr_baker.companion_server._is_live_cloudflared_pid", return_value=False), \
                     mock.patch("chaos_vr_baker.companion_server.subprocess.Popen", side_effect=_FakeTunnelProc):
                    got_url = tunnel_mgr.start(timeout_s=3.0)
                self.assertEqual(got_url, fresh_url)
                synced = read_tunnel_state(cert_dir)
                self.assertEqual(synced["tunnel_url"], fresh_url)
                self.assertTrue(synced["ready"])
                self.assertEqual(synced["pid"], 65432)
                self.assertNotEqual(synced["updated_utc"], stale_ts)
                if os.name == "posix":
                    self.assertEqual(stat.S_IMODE(os.lstat(state_path).st_mode), 0o600)

                # Symlink attack on cloudflared-tunnel.json fails closed without touching victim.
                if os.name == "posix":
                    sym_dir = root / "sym-tunnel-dir"
                    sym_dir.mkdir(mode=0o700)
                    victim = root / "victim.json"
                    victim.write_text('{"keep": true}\n', encoding="utf-8")
                    (sym_dir / TUNNEL_STATE_FILENAME).symlink_to(victim)
                    with self.assertRaises(OSError):
                        write_tunnel_state(sym_dir, fresh_url, "quick", ready=True, pid=os.getpid())
                    self.assertEqual(victim.read_text(encoding="utf-8"), '{"keep": true}\n')

                srv = CompanionServer(
                    movies_dir,
                    exp_dir,
                    host="127.0.0.1",
                    port=0,
                    cert_dir=cert_dir,
                    thumbs_dir=thumbs_dir,
                )
                th = threading.Thread(target=srv.serve_forever, daemon=True)
                th.start()
                try:
                    base = f"https://127.0.0.1:{srv.port}"

                    # 2. Real pinned TLS health probe via release_contract against leaf-cert.pem.
                    self.assertEqual(
                        release_contract._probe_companion_health(
                            f"{base}/api/v1/health",
                            companion_tls_dir=cert_dir,
                        ),
                        200,
                    )

                    ctx = ssl.create_default_context(cafile=str(cert_path))
                    ctx.minimum_version = ssl.TLSVersion.TLSv1_3

                    # Unauthenticated copilot status MUST fail closed (401).
                    with self.assertRaises(urllib.error.HTTPError) as unauth_ctx:
                        urllib.request.urlopen(f"{base}/api/v1/copilot/status", context=ctx, timeout=5)
                    with unauth_ctx.exception as err_fp:
                        self.assertEqual(err_fp.code, 401)
                        self.assertEqual(json.loads(err_fp.read().decode("utf-8"))["error"], "unauthorized")

                    def _authed_json(path: str, payload: dict[str, object] | None = None) -> dict[str, object]:
                        nonce = secrets.token_hex(16)
                        hdrs = {
                            "X-ChaosVR-Token": srv.token,
                            "X-ChaosVR-Nonce": nonce,
                        }
                        data = None
                        method = "GET"
                        if payload is not None:
                            data = json.dumps(payload).encode("utf-8")
                            hdrs["Content-Type"] = "application/json"
                            method = "POST"
                        req = urllib.request.Request(f"{base}{path}", data=data, headers=hdrs, method=method)
                        with urllib.request.urlopen(req, context=ctx, timeout=5) as resp:
                            self.assertEqual(resp.status, 200)
                            self.assertEqual(
                                resp.headers.get("X-ChaosVR-Server-Proof"),
                                compute_server_proof(srv.token, spki_pin, nonce, path),
                            )
                            return json.loads(resp.read().decode("utf-8"))

                    def _expect_copilot_error(payload: dict[str, object], expected_code: int, expected_err: str) -> None:
                        req = urllib.request.Request(
                            f"{base}/api/v1/copilot/command",
                            data=json.dumps(payload).encode("utf-8"),
                            headers={"X-ChaosVR-Token": srv.token, "Content-Type": "application/json"},
                            method="POST",
                        )
                        with self.assertRaises(urllib.error.HTTPError) as err_ctx:
                            urllib.request.urlopen(req, context=ctx, timeout=5)
                        with err_ctx.exception as err_fp:
                            self.assertEqual(err_fp.code, expected_code)
                            body = json.loads(err_fp.read().decode("utf-8"))
                            self.assertEqual(body["error"], expected_err)
                            self.assertEqual(body["coppa_egress_bytes"], 0)

                    health = _authed_json("/api/v1/health")
                    self.assertEqual(health["status"], "ok")
                    self.assertEqual(health["tunnel_url"], fresh_url)
                    self.assertTrue(health["tunnel_ready"])
                    self.assertEqual(health["coppa_egress_bytes"], 0)
                    self.assertLessEqual(float(health["audio_cap_dba"]), MAX_SPL_DBA)
                    self.assertFalse(health["copilot_paused"])

                    # 3. Non-bypassable <= 82.0 dBA audio limiter on hot, poisoned, and overflow PCM + HTTP cap validation.
                    hot_pcm = [1.0, -1.0, float("nan"), float("inf"), float("-inf"), 0.95] * 64
                    limited_82 = limit_pcm_82_dba(hot_pcm, max_spl_dba=float(health["audio_cap_dba"]))
                    self.assertTrue(all(math.isfinite(s) for s in limited_82))
                    self.assertLessEqual(estimate_spl_dba(limited_82), MAX_SPL_DBA + 1e-6)
                    # Overflow-safe SPL estimation and limiting for huge finite floats and ints.
                    self.assertGreater(estimate_spl_dba([1e200, -1e200]), 1000.0)
                    limited_huge = limit_pcm_82_dba([1e200, -1e200, 10**400])
                    self.assertTrue(all(math.isfinite(s) for s in limited_huge))
                    self.assertLessEqual(estimate_spl_dba(limited_huge), MAX_SPL_DBA + 1e-6)

                    # Invalid sequence, arg types, underscore literals, and out-of-range caps fail closed (HTTP 400).
                    _expect_copilot_error({"command": "audio.set_volume_cap", "arg": "85.0", "sequence": 1}, 400, "volume_cap_exceeds_82_dba")
                    _expect_copilot_error({"command": "audio.set_volume_cap", "arg": "49.5", "sequence": 1}, 400, "volume_cap_exceeds_82_dba")
                    _expect_copilot_error({"command": "audio.set_volume_cap", "arg": "7_5.0", "sequence": 1}, 400, "invalid_cap")
                    _expect_copilot_error({"command": "audio.set_volume_cap", "arg": True, "sequence": 1}, 400, "invalid_arg")
                    _expect_copilot_error({"command": "audio.set_volume_cap", "arg": "nan", "sequence": 1}, 400, "volume_cap_exceeds_82_dba")
                    _expect_copilot_error({"command": "media.transport", "arg": "pause", "sequence": True}, 400, "invalid_sequence")
                    _expect_copilot_error({"command": "media.transport", "arg": "pause", "sequence": 0}, 400, "invalid_sequence")
                    _expect_copilot_error({"command": "media.transport", "arg": "pause", "sequence": -5}, 400, "invalid_sequence")
                    _expect_copilot_error({"command": "media.transport", "arg": "pause", "sequence": (1 << 63)}, 400, "invalid_sequence")
                    _expect_copilot_error({"command": "telemetry.get_status", "arg": "unexpected", "sequence": 1}, 400, "unexpected_arg")

                    # Lowering cap to 75.0 dBA succeeds and drives limiter <= 75.0 dBA.
                    cap_ok = _authed_json(
                        "/api/v1/copilot/command",
                        {"command": "audio.set_volume_cap", "arg": "75.0", "sequence": 1},
                    )
                    self.assertEqual(cap_ok["max_spl_dba"], 75.0)
                    self.assertEqual(cap_ok["coppa_egress_bytes"], 0)
                    limited_75 = limit_pcm_82_dba(hot_pcm, max_spl_dba=float(cap_ok["max_spl_dba"]))
                    self.assertLessEqual(estimate_spl_dba(limited_75), 75.0 + 1e-6)

                    # 4. Real Dad Co-Pilot pause -> replay rejection -> resume -> rest-lock -> session-end round-trip.
                    paused = _authed_json(
                        "/api/v1/copilot/command",
                        {"command": "media.transport", "arg": "pause", "sequence": 2},
                    )
                    self.assertTrue(paused["paused"])
                    self.assertEqual(paused["transport_state"], "paused")
                    self.assertEqual(paused["coppa_egress_bytes"], 0)
                    status_paused = _authed_json("/api/v1/copilot/status")
                    self.assertTrue(status_paused["paused"])
                    self.assertEqual(status_paused["coppa_egress_bytes"], 0)

                    # Replay of sequence=2 MUST fail closed with HTTP 409.
                    _expect_copilot_error({"command": "media.transport", "arg": "pause", "sequence": 2}, 409, "replay_rejected")

                    resumed = _authed_json(
                        "/api/v1/copilot/command",
                        {"command": "media.transport", "arg": "play", "sequence": 3},
                    )
                    self.assertFalse(resumed["paused"])
                    self.assertEqual(resumed["transport_state"], "playing")
                    self.assertEqual(resumed["coppa_egress_bytes"], 0)

                    # 20-20-20 Rest Sanctuary locks ALL media.transport (play & stop) fail-closed (HTTP 409).
                    rest_res = _authed_json(
                        "/api/v1/copilot/command",
                        {"command": "safety.trigger_rest", "arg": "", "sequence": 4},
                    )
                    self.assertTrue(rest_res["rest_break_active"])
                    self.assertTrue(rest_res["paused"])
                    _expect_copilot_error({"command": "media.transport", "arg": "play", "sequence": 5}, 409, "rest_sanctuary_locked")
                    _expect_copilot_error({"command": "media.transport", "arg": "stop", "sequence": 5}, 409, "rest_sanctuary_locked")
                    self.assertTrue(_authed_json("/api/v1/copilot/status")["paused"])

                    # safety.end_session permanently ends session and locks transport commands fail-closed (HTTP 409).
                    ended = _authed_json(
                        "/api/v1/copilot/command",
                        {"command": "safety.end_session", "arg": "", "sequence": 5},
                    )
                    self.assertTrue(ended["session_ended"])
                    self.assertTrue(ended["paused"])
                    self.assertEqual(ended["transport_state"], "stopped")
                    _expect_copilot_error({"command": "media.transport", "arg": "play", "sequence": 6}, 409, "session_ended")
                    _expect_copilot_error({"command": "media.transport", "arg": "pause", "sequence": 6}, 409, "session_ended")
                    _expect_copilot_error({"command": "media.transport", "arg": "stop", "sequence": 6}, 409, "session_ended")
                finally:
                    srv.shutdown()
                    th.join(timeout=5)
            finally:
                tunnel_mgr.stop()

        # Verify 20-20-20 monotonic rest window expires cleanly without permanent lockout.
        from chaos_vr_baker.companion_server import DadCopilotSessionState

        now_s = [100.0]
        cp_timer = DadCopilotSessionState(rest_duration_s=20.0, clock=lambda: now_s[0])
        cp_timer.apply_command("safety.trigger_rest", "", 1)
        self.assertTrue(cp_timer.status()["rest_break_active"])
        now_s[0] = 119.5
        self.assertTrue(cp_timer.status()["rest_break_active"])
        now_s[0] = 120.0
        self.assertFalse(cp_timer.status()["rest_break_active"])
        res_after_rest = cp_timer.apply_command("media.transport", "play", 2)
        self.assertFalse(res_after_rest["paused"])
        self.assertEqual(res_after_rest["transport_state"], "playing")

        # 5. Caliber v2.1 Voxel Emerald contrast + reduced-motion + CaliberAsyncAction + COPPA zero-egress.
        hud = vr_spatial_design_md_compiler.compile_vr_spatial_hud_manifest(
            {"color": {"cta": {"$value": "#3C8527"}, "beacon": {"$value": "#4ADE32"}}},
            refresh_hz=90,
            pulse_hz=2.0,
            audio_dba=82.0,
            coppa_egress_bytes=0,
            prefers_reduced_motion=True,
        )
        self.assertEqual(hud["palette"]["dark_canvas"], "#0F172A")
        self.assertEqual(hud["palette"]["cta_bg"], "#3C8527")
        self.assertEqual(hud["palette"]["cta_on_text"], "#FFFFFF")
        self.assertEqual(hud["palette"]["beacon"], "#4ADE32")
        self.assertGreaterEqual(hud["palette"]["cta_contrast_ratio"], 4.5)
        self.assertGreaterEqual(hud["palette"]["beacon_contrast_ratio"], 4.5)
        self.assertEqual(hud["pulse_hz"], 0.0)
        self.assertEqual(hud["caliber_async_action"]["phases"], ["idle", "loading", "success", "error"])
        self.assertEqual(hud["caliber_async_action"]["optical_swap_ms"], 0)
        self.assertEqual(hud["caliber_async_action"]["confirm_pulse_ms"], 0)
        self.assertEqual(hud["coppa_egress_bytes"], 0)

        # #4ADE32 text on #3C8527 MUST fail closed.
        with self.assertRaises(ValueError):
            vr_spatial_design_md_compiler.validate_voxel_emerald_pair("#4ADE32", "#3C8527", role="cta")

        # #64748B WCAG 2.2 SC 1.4.11 focus/control border on #0F172A >= 3.0:1 (~3.75:1) + surface tiers.
        focus_ratio = vr_spatial_design_md_compiler.contrast_ratio("#64748B", "#0F172A")
        self.assertGreaterEqual(focus_ratio, 3.0)
        self.assertEqual(caliber_baker_theme.DARK_BG_L0, "#0F172A")
        self.assertEqual(caliber_baker_theme.DARK_SURFACE_L1, "#162033")
        self.assertEqual(caliber_baker_theme.DARK_SURFACE_L2, "#1E293B")
        self.assertEqual(caliber_baker_theme.BORDER_INTERACTIVE, "#64748B")
        colors_xml = (repo_root / "app/src/main/res/values/colors.xml").read_text(encoding="utf-8")
        for token in ("#0F172A", "#162033", "#1E293B", "#64748B", "#3C8527", "#4ADE32"):
            self.assertIn(token, colors_xml)

        # COPPA zero-egress repository gate MUST pass with 0 findings.
        self.assertEqual(check_coppa_zero_egress.audit_repo(repo_root), [])


if __name__ == "__main__":
    unittest.main()
