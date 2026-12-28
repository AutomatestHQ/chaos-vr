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
            finally:
                server.shutdown()


if __name__ == "__main__":
    unittest.main()
