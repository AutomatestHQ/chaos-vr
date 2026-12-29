# SPDX-License-Identifier: MIT
"""Unit tests for Chaos VR Desktop Companion library manager, launcher, and GUI."""
from __future__ import annotations

import importlib
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

BAKER_ROOT = Path(__file__).resolve().parents[1] / "tools" / "rog-baker"
if str(BAKER_ROOT) not in sys.path:
    sys.path.insert(0, str(BAKER_ROOT))

from chaos_vr_baker.desktop_installer import install_desktop_launcher
from chaos_vr_baker.library_manager import ChaosVrLibraryManager


class LibraryManagerAndGuiTest(unittest.TestCase):
    def test_import_remove_delete_and_traversal_guard(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            movies = root / "Movies"
            exps = root / "Experiences"
            archive = root / "Archive"
            src = root / "family_trip.mp4"
            src.write_bytes(b"MP4DATA")

            mgr = ChaosVrLibraryManager(movies_dir=movies, experiences_dir=exps, archive_dir=archive)
            imported = mgr.import_movie(src)
            self.assertEqual(imported["filename"], "family_trip.mp4")
            self.assertEqual(len(mgr.list_items("movies")), 1)

            # Sidecar archived along with media
            (movies / "family_trip.cvr3d").write_bytes(b"SIDECAR")
            res_rm = mgr.remove_from_library("movies", "family_trip.mp4")
            self.assertEqual(res_rm["action"], "removed_to_archive")
            self.assertEqual(len(mgr.list_items("movies")), 0)
            self.assertTrue((archive / "movies" / "family_trip.mp4").is_file())
            self.assertTrue((archive / "movies" / "family_trip.cvr3d").is_file())

            # Re-import and permanently delete
            mgr.import_movie(src)
            (movies / "family_trip.meta.json").write_text("{}", encoding="utf-8")
            res_del = mgr.delete_from_disk("movies", "family_trip.mp4")
            self.assertEqual(res_del["action"], "deleted_from_disk")
            self.assertFalse((movies / "family_trip.mp4").exists())
            self.assertFalse((movies / "family_trip.meta.json").exists())

            with self.assertRaises(ValueError):
                mgr.delete_from_disk("movies", "../secret.mp4")

    def test_import_experience_file_and_url_mocked(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            movies = root / "Movies"
            exps = root / "Experiences"
            src = root / "my_coaster.mp4"
            src.write_bytes(b"RAWVR")
            mgr = ChaosVrLibraryManager(movies_dir=movies, experiences_dir=exps, archive_dir=root / "Archive")

            meta = mgr.import_experience_file(src, stereo_mode="VR360_SBS", title="My Coaster", enhance=False)
            self.assertEqual(meta["stereo_mode"], "VR360_SBS")
            self.assertTrue((exps / "My-Coaster.360-sbs.mp4").is_file())
            self.assertTrue((exps / "My-Coaster.360-sbs.meta.json").is_file())

            def _fake_run(cmd, **kwargs):
                if "-o" not in cmd:
                    return mock.Mock(returncode=0, stdout='{"streams":[]}', stderr="")
                out_idx = cmd.index("-o") + 1
                raw_path = Path(cmd[out_idx].replace("%(ext)s", "mp4"))
                raw_path.write_bytes(b"YTDLPVIDEO")
                return mock.Mock(returncode=0, stdout="", stderr="")

            with mock.patch("chaos_vr_baker.library_manager.shutil.which", return_value="/usr/bin/yt-dlp"):
                with mock.patch("chaos_vr_baker.library_manager.subprocess.run", side_effect=_fake_run):
                    with mock.patch("chaos_vr_baker.library_manager._enhance_clip", side_effect=lambda s, d, **kw: (d.write_bytes(s.read_bytes()), True)[1]):
                        url_meta = mgr.import_experience_url("https://youtu.be/TJ5WOsZuwvQ", title="URL Ride", stereo_mode="VR360_MONO")
            self.assertEqual(url_meta["source_url"], "https://youtu.be/TJ5WOsZuwvQ")
            self.assertTrue(url_meta["enhanced"])
            self.assertTrue((exps / "URL-Ride.360.mp4").is_file())

    def test_desktop_launcher_installer_and_gui_import(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            desk = root / "Desktop"
            desk.mkdir()
            info = install_desktop_launcher(
                bin_gui_path=Path("/usr/local/bin/chaos-vr-companion-gui"),
                applications_dir=root / "apps",
                desktop_dir=desk,
                icon_dir=root / "icons",
            )
            icon_path = Path(info["icon_path"])
            self.assertTrue(icon_path.is_file())
            self.assertTrue(icon_path.read_bytes().startswith(b"\x89PNG\r\n\x1a\n"))
            desktop_text = Path(info["desktop_shortcut"]).read_text(encoding="utf-8")
            self.assertIn("Name=Chaos VR Companion", desktop_text)
            self.assertIn("Exec=/usr/local/bin/chaos-vr-companion-gui", desktop_text)
            self.assertIn(f"Icon={icon_path}", desktop_text)

        mod = importlib.import_module("chaos_vr_baker.desktop_gui")
        self.assertTrue(callable(mod.main))

    def test_push_selected_movie_invokes_manager_adb_push(self) -> None:
        mod = importlib.import_module("chaos_vr_baker.desktop_gui")
        app = mod.ChaosVrCompanionApp.__new__(mod.ChaosVrCompanionApp)
        app.manager = mock.Mock()
        app.manager.push_movie_to_phone_adb.return_value = {
            "transport": "adb",
            "remote_dir": "/sdcard/Android/data/org.automatest.chaosvr/files/Movies",
            "verified_files": {"clip.sbs.mp4": "abc"},
        }
        app._selected_filename = mock.Mock(return_value="clip.sbs.mp4")

        captured: list[tuple[str, str]] = []

        def _fake_run_bg(label: str, fn: object) -> None:
            msg = fn()  # type: ignore[operator]
            captured.append((label, str(msg)))

        app._run_bg = _fake_run_bg
        app._push_selected_movie()

        app.manager.push_movie_to_phone_adb.assert_called_once_with("clip.sbs.mp4")
        self.assertEqual(len(captured), 1)
        self.assertEqual(captured[0][0], "push clip.sbs.mp4")
        self.assertIn("clip.sbs.mp4", captured[0][1])

        # Errors from push_movie_to_phone_adb must propagate to _run_bg instead of returning fake success.
        app.manager.push_movie_to_phone_adb.side_effect = FileNotFoundError("Preprocess movie first")
        with self.assertRaises(FileNotFoundError):
            app._push_selected_movie()

    def test_import_movie_uses_atomic_part_and_cleans_up_on_error(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            movies = root / "Movies"
            exps = root / "Experiences"
            src = root / "family_movie.mp4"
            src.write_bytes(b"ATOMIC_MP4_BYTES")
            mgr = ChaosVrLibraryManager(movies_dir=movies, experiences_dir=exps, archive_dir=root / "Archive")

            observed_replace: list[tuple[str, str]] = []
            real_replace = __import__("os").replace

            def _spy_replace(src_p: str, dst_p: str) -> None:
                observed_replace.append((src_p, dst_p))
                self.assertTrue(Path(src_p).name.startswith("."))
                self.assertTrue(Path(src_p).name.endswith(".import.part"))
                self.assertTrue(Path(src_p).is_file())
                real_replace(src_p, dst_p)

            with mock.patch("chaos_vr_baker.library_manager.os.replace", side_effect=_spy_replace):
                res = mgr.import_movie(src)
            self.assertEqual(res["filename"], "family_movie.mp4")
            self.assertEqual(len(observed_replace), 1)
            self.assertEqual(list(movies.glob("*.import.part")), [])

            # Error during replace must leave zero stray .import.part files and no partial target.
            src2 = root / "broken.mp4"
            src2.write_bytes(b"DATA")
            with mock.patch("chaos_vr_baker.library_manager.os.replace", side_effect=OSError("disk full")):
                with self.assertRaises(OSError):
                    mgr.import_movie(src2)
            self.assertFalse((movies / "broken.mp4").exists())
            self.assertEqual(list(movies.glob("*.import.part")), [])

    def test_verify_tunnel_health_and_structured_error_feedback(self) -> None:
        import ssl
        import threading
        from chaos_vr_baker.companion_server import (
            CompanionServer,
            ensure_pinned_tls_cert,
            write_tunnel_state,
        )
        from chaos_vr_baker.desktop_gui import format_action_error, verify_tunnel_health

        # Structured error feedback classification + redaction
        err_missing = format_action_error("push movie", FileNotFoundError("Preprocess movie first"))
        self.assertEqual(err_missing["category"], "MISSING_FILE")
        self.assertIn("[MISSING_FILE]", err_missing["display"])

        err_pipe = format_action_error("preprocess clip", RuntimeError("ffmpeg nvenc token=secret1234567890 failed"))
        self.assertEqual(err_pipe["category"], "PIPELINE_ERROR")
        self.assertNotIn("secret1234567890", err_pipe["display"])
        self.assertIn("<REDACTED>", err_pipe["display"])

        err_val = format_action_error("import", ValueError("Unsupported video extension"))
        self.assertEqual(err_val["category"], "INVALID_INPUT")

        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            cert_dir = root / "tls"
            movies_dir = root / "movies"
            exp_dir = root / "experiences"
            movies_dir.mkdir()
            exp_dir.mkdir()

            # 1. No tunnel configured -> OFF
            res_off = verify_tunnel_health(cert_dir)
            self.assertFalse(res_off["ok"])
            self.assertEqual(res_off["state"], "OFF")

            # 2. DNS failure -> DNS_ERROR
            write_tunnel_state(cert_dir, "https://nonexistent.invalid", "named", ready=True)
            with mock.patch("chaos_vr_baker.desktop_gui.socket.getaddrinfo", side_effect=OSError("NXDOMAIN")):
                res_dns = verify_tunnel_health(cert_dir)
            self.assertFalse(res_dns["ok"])
            self.assertEqual(res_dns["state"], "DNS_ERROR")
            self.assertFalse(res_dns["dns_ok"])

            # 3. Live healthy HTTPS verification against pinned CompanionServer (with server proof)
            cert_path, _, _ = ensure_pinned_tls_cert(cert_dir, san_ips=["127.0.0.1"])
            (movies_dir / "demo.mp4").write_bytes(b"MP4")
            server = CompanionServer(movies_dir, exp_dir, host="127.0.0.1", port=0, cert_dir=cert_dir)
            t = threading.Thread(target=server.serve_forever, daemon=True)
            t.start()
            try:
                write_tunnel_state(cert_dir, f"https://127.0.0.1:{server.port}", "quick", ready=True)
                client_ctx = ssl.create_default_context(cafile=str(cert_path))
                client_ctx.minimum_version = ssl.TLSVersion.TLSv1_3
                res_ok = verify_tunnel_health(cert_dir, ssl_context=client_ctx, timeout_s=5.0)
                self.assertTrue(res_ok["ok"], f"Expected healthy tunnel, got {res_ok}")
                self.assertEqual(res_ok["state"], "HEALTHY")
                self.assertTrue(res_ok["dns_ok"])
                self.assertTrue(res_ok["https_ok"])
                self.assertNotIn(server.token, str(res_ok["detail"]))
                self.assertIn("1 movies", str(res_ok["detail"]))

                # 4. Missing SPKI pin fails closed (and missing token does not mutate disk)
                pin_path = cert_dir / "spki.sha256"
                saved_pin = pin_path.read_text(encoding="utf-8")
                pin_path.unlink()
                res_no_pin = verify_tunnel_health(cert_dir, ssl_context=client_ctx, timeout_s=5.0)
                self.assertFalse(res_no_pin["ok"])
                self.assertEqual(res_no_pin["state"], "MISSING_PIN")
                pin_path.write_text(saved_pin, encoding="utf-8")

                empty_cert_dir = root / "empty_tls"
                write_tunnel_state(empty_cert_dir, f"https://127.0.0.1:{server.port}", "quick", ready=True)
                res_no_tok = verify_tunnel_health(empty_cert_dir, ssl_context=client_ctx, timeout_s=5.0)
                self.assertFalse(res_no_tok["ok"])
                self.assertEqual(res_no_tok["state"], "MISSING_TOKEN")
                self.assertFalse((empty_cert_dir / "token.hex").exists())

                # 5. Missing/tampered server proof fails closed
                class _FakeResp:
                    def __init__(self, body_bytes: bytes, hdrs: dict[str, str], status: int = 200) -> None:
                        self.status = status
                        self._body = body_bytes
                        self.headers = hdrs
                    def read(self, size: int = -1) -> bytes:
                        return self._body if size < 0 else self._body[:size]
                    def __enter__(self):
                        return self
                    def __exit__(self, *args):
                        return False

                fake_opener = mock.Mock()
                fake_opener.open.return_value = _FakeResp(b'{"status":"ok","movies_count":1,"experiences_count":0}', {})
                with mock.patch("chaos_vr_baker.desktop_gui.urllib.request.build_opener", return_value=fake_opener):
                    res_no_proof = verify_tunnel_health(cert_dir, ssl_context=client_ctx, timeout_s=5.0)
                self.assertFalse(res_no_proof["ok"])
                self.assertEqual(res_no_proof["state"], "PROOF_MISSING")

                fake_opener.open.return_value = _FakeResp(
                    b'{"status":"ok","movies_count":1,"experiences_count":0}',
                    {"X-ChaosVR-Server-Proof": "0" * 64},
                )
                with mock.patch("chaos_vr_baker.desktop_gui.urllib.request.build_opener", return_value=fake_opener):
                    res_bad_proof = verify_tunnel_health(cert_dir, ssl_context=client_ctx, timeout_s=5.0)
                self.assertFalse(res_bad_proof["ok"])
                self.assertEqual(res_bad_proof["state"], "PROOF_MISMATCH")

                # 6. Malformed counts JSON fails closed as BAD_RESPONSE
                orig_compute = __import__("chaos_vr_baker.desktop_gui", fromlist=["compute_server_proof"]).compute_server_proof
                with mock.patch("chaos_vr_baker.desktop_gui.secrets.token_hex", return_value="a" * 32):
                    valid_proof = orig_compute(server.token, saved_pin.strip().lower(), "a" * 32, "/api/v1/health")
                    fake_opener.open.return_value = _FakeResp(
                        b'{"status":"ok","movies_count":"not-an-int","experiences_count":0}',
                        {"X-ChaosVR-Server-Proof": valid_proof},
                    )
                    with mock.patch("chaos_vr_baker.desktop_gui.urllib.request.build_opener", return_value=fake_opener):
                        res_bad_cnt = verify_tunnel_health(cert_dir, ssl_context=client_ctx, timeout_s=5.0)
                self.assertFalse(res_bad_cnt["ok"])
                self.assertEqual(res_bad_cnt["state"], "BAD_RESPONSE")
            finally:
                server.shutdown()

            # 7. HTTP 302 redirect MUST NOT be followed (prevents X-ChaosVR-Token leak)
            from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
            redirect_targets_hit: list[str] = []

            class _RedirectHandler(BaseHTTPRequestHandler):
                def log_message(self, format: str, *args: object) -> None:
                    return
                def do_GET(self) -> None:
                    if self.path == "/api/v1/health":
                        self.send_response(302)
                        self.send_header("Location", "/leaked")
                        self.end_headers()
                    else:
                        redirect_targets_hit.append(self.headers.get("X-ChaosVR-Token", ""))
                        self.send_response(200)
                        self.end_headers()

            r_srv = ThreadingHTTPServer(("127.0.0.1", 0), _RedirectHandler)
            r_ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
            r_ctx.minimum_version = ssl.TLSVersion.TLSv1_3
            r_ctx.load_cert_chain(certfile=str(cert_dir / "leaf-cert.pem"), keyfile=str(cert_dir / "leaf-key.pem"))
            r_srv.socket = r_ctx.wrap_socket(r_srv.socket, server_side=True)
            r_port = int(r_srv.server_address[1])
            rt = threading.Thread(target=r_srv.serve_forever, daemon=True)
            rt.start()
            try:
                write_tunnel_state(cert_dir, f"https://127.0.0.1:{r_port}", "quick", ready=True)
                client_ctx = ssl.create_default_context(cafile=str(cert_dir / "leaf-cert.pem"))
                client_ctx.minimum_version = ssl.TLSVersion.TLSv1_3
                res_redir = verify_tunnel_health(cert_dir, ssl_context=client_ctx, timeout_s=5.0)
                self.assertFalse(res_redir["ok"])
                self.assertEqual(res_redir["state"], "UNREACHABLE")
                self.assertEqual(redirect_targets_hit, [])
            finally:
                r_srv.shutdown()
                r_srv.server_close()

            # 8. _verify_tunnel always clears _verifying_tunnel even if verify_tunnel_health raises unexpectedly
            mod = importlib.import_module("chaos_vr_baker.desktop_gui")
            app = mod.ChaosVrCompanionApp.__new__(mod.ChaosVrCompanionApp)
            app._verifying_tunnel = False
            app.tunnel_indicator_var = mock.Mock()
            app.status_var = mock.Mock()
            app.tunnel_indicator_lbl = None
            app.root = mock.Mock()
            app.root.after.side_effect = lambda _ms, fn: fn()

            spawned: list[threading.Thread] = []
            real_thread = threading.Thread

            def _track_t(*args, **kwargs):
                th = real_thread(*args, **kwargs)
                spawned.append(th)
                return th

            with mock.patch("chaos_vr_baker.desktop_gui.threading.Thread", side_effect=_track_t), \
                 mock.patch("chaos_vr_baker.desktop_gui.verify_tunnel_health", side_effect=RuntimeError("boom")):
                app._verify_tunnel()
                self.assertEqual(len(spawned), 1)
                spawned[0].join(timeout=5.0)
            self.assertFalse(app._verifying_tunnel)

    def test_gui_preview_info_and_png_extraction_cache(self) -> None:
        import json as _json
        from chaos_vr_baker.desktop_gui import build_media_preview_info, render_preview_png_bytes

        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            vid = root / "01-hyper-rollercoaster.360-sbs.mp4"
            vid.write_bytes(b"FAKEVIDEO")
            vid.with_suffix(".meta.json").write_text(
                _json.dumps({
                    "title": "Hyper VR Roller Coaster",
                    "stereo_mode": "VR360_SBS",
                    "width": 3840,
                    "height": 1920,
                    "fps": 60.0,
                    "youtube_id": "TJ5WOsZuwvQ",
                }),
                encoding="utf-8",
            )
            info = build_media_preview_info({"path": str(vid), "filename": vid.name})
            self.assertEqual(info["title"], "Hyper VR Roller Coaster")
            self.assertIn("3840x1920", info["specs"])
            self.assertIn("60 fps", info["specs"])
            self.assertIn("VR360_SBS", info["specs"])
            self.assertEqual(info["source"], "YouTube ID: TJ5WOsZuwvQ")

            cache_dir = root / "cache"
            fake_png = b"\x89PNG\r\n\x1a\nMOCKPNG"
            calls = 0

            def _fake_which(name: str) -> str | None:
                return f"/usr/bin/{name}" if name in ("ffmpeg", "ffprobe") else None

            def _fake_run(cmd, **kwargs):
                nonlocal calls
                if Path(str(cmd[0])).name == "ffmpeg":
                    calls += 1
                    self.assertIn("crop=iw/2:ih:0:0", cmd[cmd.index("-vf") + 1])
                    Path(cmd[-1]).write_bytes(fake_png)
                    return mock.Mock(returncode=0, stdout="", stderr="")
                return mock.Mock(returncode=0, stdout="12.0\n", stderr="")

            with mock.patch("chaos_vr_baker.desktop_gui.shutil.which", side_effect=_fake_which), \
                 mock.patch("chaos_vr_baker.desktop_gui.subprocess.run", side_effect=_fake_run):
                b1 = render_preview_png_bytes(vid, "VR360_SBS", cache_dir=cache_dir)
                b2 = render_preview_png_bytes(vid, "VR360_SBS", cache_dir=cache_dir)
            self.assertEqual(b1, fake_png)
            self.assertEqual(b2, fake_png)
            self.assertEqual(calls, 1)

    def test_move_to_archive_defaults_to_archive_rejects_symlinks_and_wires_gui(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            fake_home = root / "home"
            with mock.patch("chaos_vr_baker.library_manager.Path.home", return_value=fake_home):
                mgr = ChaosVrLibraryManager()
            self.assertEqual(mgr.archive_dir, (fake_home / "ChaosVR" / "Archive").resolve())

            vid = mgr.experiences_dir / "10-busch-gardens-coaster.360.mp4"
            vid.write_bytes(b"COASTER_ONE")
            sidecar = vid.with_suffix(".meta.json")
            sidecar.write_text('{"title":"Busch Gardens"}', encoding="utf-8")

            # Pre-seed an existing archive file and a dangling symlink at -1 to prove zero overwrite.
            arch_exp = mgr.archive_dir / "experiences"
            arch_exp.mkdir(parents=True, exist_ok=True)
            (arch_exp / vid.name).write_bytes(b"EXISTING_ARCHIVE")
            (arch_exp / "10-busch-gardens-coaster.360-1.mp4").symlink_to(root / "nonexistent-target")

            res = mgr.move_to_archive("experiences", vid.name)
            self.assertEqual(res["action"], "removed_to_archive")
            self.assertFalse(vid.exists())
            self.assertFalse(sidecar.exists())
            self.assertEqual((arch_exp / vid.name).read_bytes(), b"EXISTING_ARCHIVE")
            # Whole stem family moves together to matching -2 suffix without detaching sidecar!
            self.assertEqual((arch_exp / "10-busch-gardens-coaster.360-2.mp4").read_bytes(), b"COASTER_ONE")
            self.assertTrue((arch_exp / "10-busch-gardens-coaster.360-2.meta.json").is_file())
            self.assertFalse((arch_exp / sidecar.name).exists())

            # Cross-FS fallback (EXDEV) copies atomically via O_EXCL|O_NOFOLLOW without overwriting.
            vid2 = mgr.experiences_dir / "exdev_clip.360.mp4"
            vid2.write_bytes(b"EXDEV_PAYLOAD")
            with mock.patch("chaos_vr_baker.library_manager.os.link", side_effect=OSError(18, "cross-device link")):
                res_exdev = mgr.move_to_archive("experiences", vid2.name)
            self.assertFalse(vid2.exists())
            self.assertEqual(Path(res_exdev["archived"][0]).read_bytes(), b"EXDEV_PAYLOAD")

            # EXDEV FileExistsError MUST preserve pre-existing destination file and dangling symlink!
            from chaos_vr_baker.library_manager import _atomic_move_no_overwrite
            src_keep = mgr.experiences_dir / "keep_src.mp4"
            src_keep.write_bytes(b"SRC_KEEP")
            existing_dst = arch_exp / "existing_dst.mp4"
            existing_dst.write_bytes(b"DO_NOT_DELETE")
            dangling_dst = arch_exp / "dangling_dst.mp4"
            dangling_dst.symlink_to(root / "missing-target")
            with mock.patch("chaos_vr_baker.library_manager.os.link", side_effect=OSError(18, "EXDEV")):
                with self.assertRaises(FileExistsError):
                    _atomic_move_no_overwrite(src_keep, existing_dst)
                with self.assertRaises(FileExistsError):
                    _atomic_move_no_overwrite(src_keep, dangling_dst)
            self.assertTrue(src_keep.is_file())
            self.assertEqual(existing_dst.read_bytes(), b"DO_NOT_DELETE")
            self.assertTrue(dangling_dst.is_symlink())

            # Mid-batch non-FileExistsError rolls back already-moved target so stem family never splits!
            vid3 = mgr.experiences_dir / "rollback_clip.360.mp4"
            vid3.write_bytes(b"VID3")
            meta3 = vid3.with_suffix(".meta.json")
            meta3.write_text('{"title":"Rollback"}', encoding="utf-8")
            real_move = _atomic_move_no_overwrite
            move_calls = 0

            def _fail_second(s: Path, d: Path) -> None:
                nonlocal move_calls
                move_calls += 1
                if move_calls == 2:
                    raise OSError(28, "No space left on device")
                real_move(s, d)

            with mock.patch("chaos_vr_baker.library_manager._atomic_move_no_overwrite", side_effect=_fail_second):
                with self.assertRaises(OSError):
                    mgr.move_to_archive("experiences", vid3.name)
            self.assertTrue(vid3.is_file())
            self.assertTrue(meta3.is_file())
            self.assertFalse((arch_exp / vid3.name).exists())

            # Symlink media item inside library dir must be rejected.
            real_inner = mgr.experiences_dir / "real.mp4"
            real_inner.write_bytes(b"REAL")
            sym_inner = mgr.experiences_dir / "link.mp4"
            sym_inner.symlink_to(real_inner)
            with self.assertRaises(ValueError):
                mgr.move_to_archive("experiences", "link.mp4")
            self.assertTrue(real_inner.is_file())

            # Symlink archive subdir must be rejected.
            sym_movies_arch = mgr.archive_dir / "movies"
            sym_movies_arch.symlink_to(root)
            mv = mgr.movies_dir / "safe.mp4"
            mv.write_bytes(b"KEEP")
            with self.assertRaises(ValueError):
                mgr.move_to_archive("movies", "safe.mp4")
            self.assertTrue(mv.is_file())

            # GUI _archive_selected calls move_to_archive and updates status/refresh.
            mod = importlib.import_module("chaos_vr_baker.desktop_gui")
            app = mod.ChaosVrCompanionApp.__new__(mod.ChaosVrCompanionApp)
            app.manager = mock.Mock()
            app.manager.archive_dir = mgr.archive_dir
            app.manager.move_to_archive.return_value = {"archived": [str(arch_exp / "a.mp4")]}
            app._selected_filename = mock.Mock(return_value="a.mp4")
            app.status_var = mock.Mock()
            app.refresh_all = mock.Mock()
            app._archive_selected("experiences")
            app.manager.move_to_archive.assert_called_once_with("experiences", "a.mp4")
            app.refresh_all.assert_called_once()
            self.assertIn("Moved 'a.mp4'", app.status_var.set.call_args.args[0])

            # Error path surfaces clean error dialog & status without uncaught Tk exception.
            app.manager.move_to_archive.side_effect = ValueError("Symlink rejected: 'bad.mp4'")
            app._selected_filename = mock.Mock(return_value="bad.mp4")
            with mock.patch("chaos_vr_baker.desktop_gui.messagebox.showerror") as mock_err:
                app._archive_selected("experiences")
            mock_err.assert_called_once()
            self.assertIn("[INVALID_INPUT]", app.status_var.set.call_args.args[0])

    def test_desktop_gui_caliber_v2_restraint_and_cross_platform_font_helper(self) -> None:
        import ast
        from chaos_vr_baker import desktop_gui

        # Cross-platform font stack helper avoids Linux-only "Sans"
        self.assertEqual(desktop_gui.resolve_ui_font_family("win32"), "Segoe UI")
        self.assertEqual(desktop_gui.resolve_ui_font_family("darwin"), "Helvetica Neue")
        self.assertEqual(desktop_gui.resolve_ui_font_family("linux"), "TkDefaultFont")
        self.assertEqual(desktop_gui.ui_font(12, "bold", "darwin"), ("Helvetica Neue", 12, "bold"))
        self.assertEqual(desktop_gui.ui_font(10, platform_name="win32"), ("Segoe UI", 10))

        # Button palette enforces Caliber v2.0 60/30/10 roles & #64748B borders
        self.assertEqual(
            desktop_gui.button_palette("primary"),
            {"bg": "#3C8527", "fg": "#FFFFFF", "border": "#64748B", "active_bg": "#3C8527"},
        )
        self.assertEqual(
            desktop_gui.button_palette("secondary"),
            {"bg": "#162033", "fg": "#FFFFFF", "border": "#64748B", "active_bg": "#1E293B"},
        )
        self.assertEqual(
            desktop_gui.button_palette("destructive"),
            {"bg": "#C4162A", "fg": "#FFFFFF", "border": "#64748B", "active_bg": "#C4162A"},
        )
        with self.assertRaises(ValueError):
            desktop_gui.button_palette("neon")

        src = Path(desktop_gui.__file__).read_text(encoding="utf-8")
        self.assertNotIn('("Sans"', src)
        self.assertNotIn("border=EMERALD_HI", src)
        self.assertIn('HAIRLINE_SUBTLE = "#293548"', src)
        self.assertIn('Treeview.Heading", background=BG_DARK, foreground=TEXT_MUTED', src)
        self.assertIn('LIVE PREVIEW (SINGLE EYE 16:9)", bg=CARD_BG, fg=TEXT_MUTED', src)
        self.assertIn("lbl.configure(bg=GARNET_DEL, fg=TEXT_WHITE)", src)

        tree = ast.parse(src)
        primary_counts: dict[str, int] = {"right": 0, "m_btns": 0, "imp": 0, "e_btns": 0, "c_btns": 0}
        allowed_roles = {"primary", "secondary", "destructive"}
        for node in ast.walk(tree):
            if (
                isinstance(node, ast.Call)
                and isinstance(node.func, ast.Attribute)
                and node.func.attr == "_btn"
            ):
                self.assertTrue(node.args and isinstance(node.args[0], ast.Name))
                parent_id = node.args[0].id
                self.assertIn(parent_id, primary_counts)
                for kw in node.keywords:
                    self.assertEqual(kw.arg, "role", f"Unexpected _btn kwarg: {kw.arg}")
                    self.assertIsInstance(kw.value, ast.Constant)
                    self.assertIn(kw.value.value, allowed_roles)
                    if kw.value.value == "primary":
                        primary_counts[parent_id] += 1
        self.assertEqual(primary_counts["right"], 1)
        self.assertEqual(primary_counts["m_btns"], 1)
        self.assertEqual(primary_counts["imp"] + primary_counts["e_btns"], 1)
        self.assertEqual(primary_counts["c_btns"], 1)

    def test_desktop_gui_caliber_v21_theme_hover_font_and_icon_wiring(self) -> None:
        import ast
        import base64
        import struct
        import tkinter as tk
        from chaos_vr_baker import (
            caliber_baker_theme,
            cvr_green_lantern_icon_rasterizer,
            desktop_gui,
        )

        # Palette stays synchronized with caliber_baker_theme.
        self.assertEqual(desktop_gui.BG_DARK, caliber_baker_theme.DARK_BG_L0)
        self.assertEqual(desktop_gui.CARD_BG, caliber_baker_theme.DARK_SURFACE_L1)
        self.assertEqual(desktop_gui.SURFACE_RAISED, caliber_baker_theme.DARK_SURFACE_L2)
        self.assertEqual(desktop_gui.HAIRLINE_SUBTLE, caliber_baker_theme.DARK_HAIRLINE_SUBTLE)
        self.assertEqual(desktop_gui.BORDER_SLATE, caliber_baker_theme.BORDER_INTERACTIVE)
        self.assertEqual(desktop_gui.EMERALD_BG, caliber_baker_theme.VOXEL_EMERALD_LIGHT)
        self.assertEqual(desktop_gui.EMERALD_HI, caliber_baker_theme.VOXEL_EMERALD_DARK)
        self.assertEqual(desktop_gui.GARNET_DEL, caliber_baker_theme.GARNET_ERROR)
        self.assertEqual(desktop_gui.TEXT_WHITE, caliber_baker_theme.DARK_TEXT_PRIMARY)
        self.assertEqual(desktop_gui.TEXT_MUTED, caliber_baker_theme.DARK_TEXT_MUTED)

        # Interaction states derive from CaliberActionButton spec.
        sec_styles = desktop_gui.button_interaction_styles("secondary")
        self.assertEqual(sec_styles["default"]["bg"], "#162033")
        self.assertEqual(sec_styles["hover"]["bg"], "#1E293B")
        self.assertEqual(sec_styles["focus_visible"]["border"], "#4ADE32")
        self.assertEqual(sec_styles["focus_visible"]["ring_px"], 2)
        pri_styles = desktop_gui.button_interaction_styles("primary")
        self.assertEqual(pri_styles["hover"]["bg"], "#3C8527")
        self.assertEqual(pri_styles["focus_visible"]["ring_px"], 2)

        # Hover/focus callbacks mutate widget colors cleanly and restore defaults.
        bindings: dict[str, object] = {}
        fake_btn = mock.Mock()
        fake_btn.bind.side_effect = lambda event, fn, add=None: bindings.setdefault(event, fn)
        desktop_gui.bind_button_hover(fake_btn, "secondary")
        self.assertEqual(set(bindings.keys()), {"<Enter>", "<Leave>", "<FocusIn>", "<FocusOut>"})
        bindings["<Enter>"](None)  # type: ignore[operator]
        self.assertEqual(fake_btn.configure.call_args.kwargs["bg"], "#1E293B")
        bindings["<FocusIn>"](None)  # type: ignore[operator]
        self.assertEqual(fake_btn.configure.call_args.kwargs["highlightbackground"], "#4ADE32")
        self.assertEqual(fake_btn.configure.call_args.kwargs["highlightcolor"], "#4ADE32")
        self.assertEqual(fake_btn.configure.call_args.kwargs["highlightthickness"], 2)
        # Leaving pointer while focused must preserve focus_visible state (no clobber).
        # assert-justified: strengthens assertion to verify focus survives pointer Leave
        bindings["<Leave>"](None)  # type: ignore[operator]
        self.assertEqual(fake_btn.configure.call_args.kwargs["bg"], "#1E293B")
        self.assertEqual(fake_btn.configure.call_args.kwargs["highlightthickness"], 2)
        bindings["<FocusOut>"](None)  # type: ignore[operator]
        self.assertEqual(fake_btn.configure.call_args.kwargs["bg"], "#162033")
        self.assertEqual(fake_btn.configure.call_args.kwargs["highlightthickness"], 1)

        # Window icon helper encodes a valid Green Lantern PNG with 0% sapphire.
        b64 = desktop_gui.load_window_icon_png_b64(64)
        png = base64.b64decode(b64)
        self.assertEqual(png[:8], b"\x89PNG\r\n\x1a\n")
        w, h = struct.unpack(">II", png[16:24])
        self.assertEqual((w, h), (64, 64))
        dist = cvr_green_lantern_icon_rasterizer.color_distribution(
            cvr_green_lantern_icon_rasterizer.rasterize_rgba(64),
            64,
        )
        self.assertEqual(dist.get("#" + "005596", 0.0), 0.0)

        # Headless failure returns None cleanly; working Tk sets iconphoto.
        fake_root = mock.Mock()
        fake_photo = mock.Mock()
        with mock.patch("chaos_vr_baker.desktop_gui.tk.PhotoImage", return_value=fake_photo) as mock_img:
            result = desktop_gui.apply_window_icon(fake_root, size=32)
        self.assertIs(result, fake_photo)
        self.assertIn("data", mock_img.call_args.kwargs)
        fake_root.iconphoto.assert_called_once_with(True, fake_photo)

        with mock.patch("chaos_vr_baker.desktop_gui.tk.PhotoImage", side_effect=tk.TclError("no display")):
            self.assertIsNone(desktop_gui.apply_window_icon(fake_root, size=32))

        # Every Tk text/button/input widget and ttk text style sets font=ui_font(...).
        src = Path(desktop_gui.__file__).read_text(encoding="utf-8")
        tree = ast.parse(src)
        checked = 0
        for node in ast.walk(tree):
            if not isinstance(node, ast.Call) or not isinstance(node.func, ast.Attribute):
                continue
            attr = node.func.attr
            if attr in {"Label", "Entry", "Button", "Combobox"}:
                font_kws = [kw for kw in node.keywords if kw.arg == "font"]
                self.assertEqual(len(font_kws), 1, f"{attr} at line {node.lineno} missing font=ui_font(...)")
                self.assertIsInstance(font_kws[0].value, ast.Call)
                self.assertIsInstance(font_kws[0].value.func, ast.Name)
                self.assertEqual(font_kws[0].value.func.id, "ui_font")
                checked += 1
        self.assertGreaterEqual(checked, 15)
        self.assertIn("enforce_desktop_hit_target_px", src)
        self.assertIn('style.configure("TNotebook.Tab", background=CARD_BG, foreground=TEXT_MUTED, font=ui_font(10, "bold")', src)
        self.assertIn('style.configure("Treeview", background=CARD_BG, foreground=TEXT_WHITE, fieldbackground=CARD_BG, font=ui_font(10), rowheight=row_h)', src)
        self.assertIn('style.configure("Treeview.Heading", background=BG_DARK, foreground=TEXT_MUTED, font=ui_font(9, "bold")', src)

    def test_desktop_gui_console_tab_helpers_and_toggle(self) -> None:
        from chaos_vr_baker import desktop_gui
        from chaos_vr_baker.remote_play_relay import RemotePlayBridgeSession

        opts = desktop_gui.console_capture_options()
        mode_keys = [m for m, _ in opts]
        self.assertEqual(mode_keys, ["auto", "hdmi_uvc", "window", "synthetic_test"])

        payload = desktop_gui.build_console_start_payload("synthetic_test", "hevc_nvenc", "/dev/video0", depth_enabled=True)
        self.assertEqual(payload["capture_mode"], "synthetic_test")
        self.assertEqual(payload["codec"], "hevc_nvenc")
        self.assertEqual(payload["depth_model_id"], "depth-anything-v2-small-fp16")
        self.assertEqual(payload["depth_spdx_license"], "Apache-2.0")
        self.assertTrue(payload["depth_enabled"])

        with self.assertRaises(ValueError):
            desktop_gui.build_console_start_payload("invalid_mode", "hevc_nvenc")
        with self.assertRaises(ValueError):
            desktop_gui.build_console_start_payload("auto", "bad_codec")

        src = Path(desktop_gui.__file__).read_text(encoding="utf-8")
        self.assertIn("Console / PlayStation", src)
        self.assertIn("SPDX Firewall", src)
        self.assertNotIn("#" + "005596", src)

        app = desktop_gui.ChaosVrCompanionApp.__new__(desktop_gui.ChaosVrCompanionApp)
        app.remote_play_bridge = RemotePlayBridgeSession()
        app.console_source_var = mock.Mock(get=lambda: "synthetic_test")
        app.console_codec_var = mock.Mock(get=lambda: "h264_nvenc")
        app.console_device_var = mock.Mock(get=lambda: "")
        app.console_depth_var = mock.Mock(get=lambda: True)
        app.console_status_var = mock.Mock()
        app.console_sources_var = mock.Mock()
        app.status_var = mock.Mock()
        app.console_status_lbl = None

        app._refresh_console_sources()
        self.assertIn("Sources:", app.console_sources_var.set.call_args.args[0])

        app._toggle_console_bridge()
        self.assertTrue(app.remote_play_bridge.status()["active"])
        self.assertIn("ACTIVE", app.console_status_var.set.call_args.args[0])

        app._toggle_console_bridge()
        self.assertFalse(app.remote_play_bridge.status()["active"])
        self.assertIn("STOPPED", app.console_status_var.set.call_args.args[0])

        # WM_DELETE_WINDOW close handler stops active bridge and destroys root cleanly.
        app._toggle_console_bridge()
        self.assertTrue(app.remote_play_bridge.status()["active"])
        app.root = mock.Mock()
        app._on_close()
        self.assertFalse(app.remote_play_bridge.status()["active"])
        app.root.destroy.assert_called_once()


if __name__ == "__main__":
    unittest.main()
