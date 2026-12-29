# SPDX-License-Identifier: MIT
"""Unit tests for universal format registry, LGPL transcoder planner, WebVTT extraction, and streaming HTTP routes."""
from __future__ import annotations

import io
import json
import os
import ssl
import sys
import tempfile
import threading
import time
import unittest
import urllib.error
import urllib.request
from pathlib import Path
from unittest import mock

BAKER_ROOT = Path(__file__).resolve().parents[1] / "tools" / "rog-baker"
if str(BAKER_ROOT) not in sys.path:
    sys.path.insert(0, str(BAKER_ROOT))

from chaos_vr_baker import companion_server, media_transcoder

FORBIDDEN_ENC_TOKENS = (
    "lib" + "x264",
    "lib" + "x265",
    "lib" + "fdk",
    "lib" + "xvid",
    "--enable-" + "gpl",
    "--enable-" + "nonfree",
)


class UniversalMediaAndTranscoderTest(unittest.TestCase):
    def test_all_33_extensions_and_content_types_present(self) -> None:
        expected = {
            ".mp4", ".m4v", ".mkv", ".mk3d", ".webm", ".mov",
            ".3gp", ".3g2", ".3gpp",
            ".avi", ".divx", ".xvid",
            ".ts", ".m2ts", ".mts", ".m2t", ".vob", ".mpg", ".mpeg", ".m2v",
            ".flv", ".f4v", ".wmv", ".asf",
            ".ogv", ".ogg",
            ".rm", ".rmvb",
            ".mxf", ".dv",
            ".insv", ".360", ".lrv",
        }
        self.assertEqual(len(expected), 33)
        self.assertEqual(media_transcoder.SUPPORTED_VIDEO_EXTS, expected)
        self.assertEqual(companion_server.SUPPORTED_VIDEO_EXTS, expected)
        for ext in expected:
            self.assertIn(ext, media_transcoder.CONTENT_TYPES)
            self.assertIn(ext, companion_server.CONTENT_TYPES)

    def test_parse_ffprobe_json_extracts_stereo_rotation_hdr_tracks_and_chapters(self) -> None:
        mkv_payload = {
            "format": {"format_name": "matroska,webm", "duration": "125.432", "tags": {"STEREO_MODE": "side_by_side_left"}},
            "streams": [
                {
                    "index": 0,
                    "codec_type": "video",
                    "codec_name": "hevc",
                    "codec_tag_string": "dvh1",
                    "pix_fmt": "yuv420p10le",
                    "color_transfer": "smpte2084",
                    "color_primaries": "bt2020",
                    "width": 7680,
                    "height": 4320,
                    "r_frame_rate": "60000/1001",
                    "side_data_list": [
                        {"side_data_type": "Display Matrix", "rotation": -90},
                        {"side_data_type": "DOVI configuration record"},
                    ],
                },
                {
                    "index": 1,
                    "codec_type": "audio",
                    "codec_name": "truehd",
                    "channels": 8,
                    "tags": {"language": "eng", "title": "Atmos"},
                    "disposition": {"default": 1},
                },
                {
                    "index": 2,
                    "codec_type": "subtitle",
                    "codec_name": "ass",
                    "tags": {"language": "ara", "title": "Arabic"},
                    "disposition": {"default": 1},
                },
            ],
            "chapters": [
                {"id": 1, "start_time": "0.0", "end_time": "60.5", "tags": {"title": "Intro"}},
            ],
        }
        parsed = media_transcoder.parse_ffprobe_json(mkv_payload, Path("/tmp/demo.mkv"))
        self.assertEqual(parsed["video_codec"], "hevc")
        self.assertEqual(parsed["bit_depth"], 10)
        self.assertEqual(parsed["hdr_format"], "dolby_vision")
        # FFmpeg Display Matrix rotation is CCW-positive: -90 means rotate 90 deg CW to display upright.
        self.assertEqual(parsed["rotation_deg"], 90)
        self.assertEqual(parsed["effective_width"], 4320)
        self.assertEqual(parsed["effective_height"], 7680)
        # Positive +90 Display Matrix rotation maps to 270 deg CW; legacy tags.rotate stays CW-positive.
        ccw90_payload = {
            "streams": [{"index": 0, "codec_type": "video", "codec_name": "h264", "width": 1920, "height": 1080,
                         "side_data_list": [{"side_data_type": "Display Matrix", "rotation": 90}]}],
        }
        self.assertEqual(media_transcoder.parse_ffprobe_json(ccw90_payload, Path("/tmp/ccw.mp4"))["rotation_deg"], 270)
        tag90_payload = {
            "streams": [{"index": 0, "codec_type": "video", "codec_name": "h264", "width": 1920, "height": 1080,
                         "tags": {"rotate": "90"}}],
        }
        self.assertEqual(media_transcoder.parse_ffprobe_json(tag90_payload, Path("/tmp/tag.mp4"))["rotation_deg"], 90)
        self.assertEqual(parsed["fps"], 59.94)
        self.assertEqual(parsed["stereo_mode_meta"], "side_by_side_left")
        self.assertEqual(parsed["audio_tracks"][0]["codec"], "truehd")
        self.assertEqual(parsed["subtitle_tracks"][0]["language"], "ara")
        self.assertEqual(parsed["chapters"][0]["title"], "Intro")

        mp4_spatial = {
            "format": {"format_name": "mov,mp4", "duration": "10.0"},
            "streams": [
                {
                    "index": 0,
                    "codec_type": "video",
                    "codec_name": "h264",
                    "width": 3840,
                    "height": 2160,
                    "r_frame_rate": "30/1",
                    "side_data_list": [
                        {"side_data_type": "Stereo 3D", "type": "top and bottom"},
                        {"side_data_type": "Spherical Mapping", "projection": "equirectangular"},
                    ],
                },
            ],
        }
        s_parsed = media_transcoder.parse_ffprobe_json(mp4_spatial, Path("/tmp/vr.mp4"))
        self.assertEqual(s_parsed["stereo_mode_meta"], "equirectangular:top and bottom")

    def test_plan_playback_strategy_and_zero_gpl_argv_validation(self) -> None:
        direct_probe = {
            "extension": ".mp4", "video_codec": "h264", "bit_depth": 8,
            "hdr_format": "", "rotation_deg": 0, "width": 1920, "height": 1080,
            "audio_tracks": [{"codec": "aac", "channels": 2}],
        }
        self.assertEqual(media_transcoder.plan_playback_strategy(direct_probe)["mode"], "direct")

        remux_probe = {
            "extension": ".mkv", "video_codec": "hevc", "bit_depth": 10,
            "hdr_format": "", "rotation_deg": 0, "width": 3840, "height": 2160,
            "audio_tracks": [{"codec": "eac3", "channels": 6}],
        }
        remux_plan = media_transcoder.plan_playback_strategy(remux_probe)
        self.assertEqual(remux_plan["mode"], "remux")
        remux_argv = media_transcoder.build_stream_ffmpeg_argv("/tmp/m.mkv", remux_plan, audio_index=0, start_s=12.5)
        self.assertIn("-c:v", remux_argv)
        self.assertIn("copy", remux_argv)
        self.assertIn("frag_keyframe+empty_moov+default_base_moof", remux_argv)
        self.assertEqual(remux_argv[-1], "pipe:1")
        self.assertIn("6", remux_argv)

        hdr_8k_rot_probe = {
            "extension": ".mp4", "video_codec": "hevc", "bit_depth": 10,
            "hdr_format": "hdr10", "rotation_deg": 90, "width": 7680, "height": 4320,
            "audio_tracks": [{"codec": "truehd", "channels": 8}],
        }
        tx_plan = media_transcoder.plan_playback_strategy(hdr_8k_rot_probe, encoder="h264_nvenc")
        self.assertEqual(tx_plan["mode"], "transcode")
        self.assertTrue(tx_plan["needs_hdr_tonemap"])
        self.assertTrue(tx_plan["needs_downscale"])
        tx_argv = media_transcoder.build_stream_ffmpeg_argv("/tmp/hdr.mp4", tx_plan, start_s=0.0)
        joined = " ".join(tx_argv)
        self.assertIn("transpose=1", joined)
        self.assertIn("tonemap=tonemap=hable", joined)
        self.assertIn("min(3840,iw)", joined)
        self.assertIn("h264_nvenc", tx_argv)
        self.assertIn("-noautorotate", tx_argv)
        for bad in FORBIDDEN_ENC_TOKENS:
            self.assertNotIn(bad, joined.lower())

        # Strict rejection of disallowed encoders and bad start_s/audio_index/path
        with self.assertRaises(ValueError):
            media_transcoder.build_stream_ffmpeg_argv("/tmp/a.mp4", "transcode", encoder=FORBIDDEN_ENC_TOKENS[0])
        for bad_start in (-1.0, float("nan"), float("inf"), True):
            with self.assertRaises(ValueError):
                media_transcoder.build_stream_ffmpeg_argv("/tmp/a.mp4", "remux", start_s=bad_start)  # type: ignore[arg-type]
        for bad_audio in (-1, 999, True):
            with self.assertRaises(ValueError):
                media_transcoder.build_stream_ffmpeg_argv("/tmp/a.mp4", "remux", audio_index=bad_audio)  # type: ignore[arg-type]
        with self.assertRaises(ValueError):
            media_transcoder.build_stream_ffmpeg_argv("-evil.mp4", "remux")

    def test_subtitle_sidecar_lookup_and_webvtt_conversion_rtl_arabic(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            d = Path(tmp)
            movie = d / "dune.mkv"
            movie.write_bytes(b"MKV")
            srt = d / "dune.ar.srt"
            srt.write_bytes(
                ("\ufeff1\r\n00:00:01,000 --> 00:00:03,500\r\nمرحباً بكم في الكثيب\r\n\r\n"
                 "2\r\n-00:00:01,000 --> 00:00:02,000\r\nbad\r\n").encode("utf-8")
            )
            ass = d / "dune.en.ass"
            ass.write_text(
                "[Events]\n"
                "Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\n"
                "Dialogue: 0,0:00:02.00,0:00:04.50,Default,,0,0,0,,{\\b1}Hello,\\NDesert!\n",
                encoding="utf-8",
            )
            sidecars = media_transcoder.find_subtitle_sidecars(movie)
            self.assertEqual([s["id"] for s in sidecars], ["sidecar-0", "sidecar-1"])

            vtt_ar = media_transcoder.extract_subtitle_webvtt(movie, sidecar_path=srt)
            self.assertTrue(vtt_ar.startswith("WEBVTT"))
            self.assertIn("00:00:01.000 --> 00:00:03.500", vtt_ar)
            self.assertIn("مرحباً بكم في الكثيب", vtt_ar)
            self.assertNotIn("bad", vtt_ar)

            vtt_en = media_transcoder.extract_subtitle_webvtt(movie, sidecar_path=ass)
            self.assertIn("00:00:02.000 --> 00:00:04.500", vtt_en)
            self.assertIn("Hello,\nDesert!", vtt_en)
            self.assertNotIn("\\b1", vtt_en)

    def test_http_stream_and_subtitle_endpoints_auth_traversal_and_cleanup(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            cert_dir = root / "tls"
            movies_dir = root / "movies"
            exp_dir = root / "experiences"
            movies_dir.mkdir()
            exp_dir.mkdir()

            sample = b"0123456789ABCDEF" * 64
            (movies_dir / "clip.mkv").write_bytes(sample)
            (movies_dir / "clip.ar.srt").write_text(
                "1\n00:00:00,500 --> 00:00:02,000\nمرحبا\n",
                encoding="utf-8",
            )
            cert_path, _, _ = companion_server.ensure_pinned_tls_cert(cert_dir, san_ips=["127.0.0.1"])
            srv = companion_server.CompanionServer(movies_dir, exp_dir, host="127.0.0.1", port=0, cert_dir=cert_dir)
            th = threading.Thread(target=srv.serve_forever, daemon=True)
            th.start()
            try:
                ctx = ssl.create_default_context(cafile=str(cert_path))
                ctx.minimum_version = ssl.TLSVersion.TLSv1_3
                base = f"https://127.0.0.1:{srv.port}"
                hdrs = {"X-ChaosVR-Token": srv.token}

                # Catalog exposes enriched metadata and sidecar subtitle fetch_path
                cat_req = urllib.request.Request(f"{base}/api/v1/catalog", headers=hdrs)
                with urllib.request.urlopen(cat_req, context=ctx, timeout=5) as resp:
                    cat = json.loads(resp.read().decode("utf-8"))
                item = cat["movies"][0]
                self.assertEqual(item["recommended_mode"], "remux")
                self.assertEqual(item["stream_remux_path"], "/api/v1/stream/movies/clip.mkv?mode=remux")
                self.assertEqual(item["stream_transcode_path"], "/api/v1/stream/movies/clip.mkv?mode=transcode")
                self.assertEqual(item["subtitle_tracks"][0]["fetch_path"], "/api/v1/subtitle/movies/clip.mkv/sidecar-0")

                # Auth required on stream & subtitle
                for path in (item["stream_remux_path"], item["subtitle_tracks"][0]["fetch_path"]):
                    with self.assertRaises(urllib.error.HTTPError) as err:
                        urllib.request.urlopen(f"{base}{path}", context=ctx, timeout=5)
                    self.assertEqual(err.exception.code, 401)

                # Direct mode delegates to byte-range handler (206)
                d_req = urllib.request.Request(
                    f"{base}/api/v1/stream/movies/clip.mkv?mode=direct",
                    headers={**hdrs, "Range": "bytes=0-15"},
                )
                with urllib.request.urlopen(d_req, context=ctx, timeout=5) as resp:
                    self.assertEqual(resp.status, 206)
                    self.assertEqual(resp.read(), sample[:16])

                # Remux streams chunked MP4 and cleanly reaps child process
                fake_proc = mock.Mock()
                fake_proc.stdout = io.BytesIO(b"FRAGMP4BYTES")
                fake_proc.poll.return_value = None
                fake_proc.wait.return_value = 0
                with mock.patch("chaos_vr_baker.companion_server.shutil.which", return_value="/usr/bin/ffmpeg"), \
                     mock.patch("chaos_vr_baker.companion_server.subprocess.Popen", return_value=fake_proc):
                    s_req = urllib.request.Request(f"{base}{item['stream_remux_path']}", headers=hdrs)
                    with urllib.request.urlopen(s_req, context=ctx, timeout=5) as resp:
                        self.assertEqual(resp.status, 200)
                        self.assertEqual(resp.headers["Content-Type"], "video/mp4")
                        self.assertEqual(resp.read(), b"FRAGMP4BYTES")
                fake_proc.terminate.assert_called_once()
                fake_proc.wait.assert_called()

                # Invalid query rejected with 400
                bad_req = urllib.request.Request(f"{base}/api/v1/stream/movies/clip.mkv?start=-5", headers=hdrs)
                with self.assertRaises(urllib.error.HTTPError) as err_bad:
                    urllib.request.urlopen(bad_req, context=ctx, timeout=5)
                self.assertEqual(err_bad.exception.code, 400)

                # Sidecar subtitle served as UTF-8 WebVTT
                sub_req = urllib.request.Request(f"{base}{item['subtitle_tracks'][0]['fetch_path']}", headers=hdrs)
                with urllib.request.urlopen(sub_req, context=ctx, timeout=5) as resp:
                    self.assertEqual(resp.status, 200)
                    self.assertTrue(resp.headers["Content-Type"].startswith("text/vtt"))
                    body = resp.read().decode("utf-8")
                    self.assertIn("WEBVTT", body)
                    self.assertIn("مرحبا", body)

                # Traversal rejected
                trav_sub = urllib.request.Request(f"{base}/api/v1/subtitle/movies/..%2Fetc%2Fpasswd/sidecar-0", headers=hdrs)
                with self.assertRaises(urllib.error.HTTPError) as err_trav:
                    urllib.request.urlopen(trav_sub, context=ctx, timeout=5)
                self.assertIn(err_trav.exception.code, (400, 403, 404))
            finally:
                srv.shutdown()

    def test_redos_caps_rotation_symlink_ascii_and_semaphore_regressions(self) -> None:
        # P1-1: unclosed '{' * 30000 runs in linear time
        t0 = time.monotonic()
        evil = "{" * 30000 + "hello"
        self.assertEqual(media_transcoder._clean_sub_text(evil), evil)
        self.assertLess(time.monotonic() - t0, 1.0)

        # P1-3: embedded subtitle > 8MB aborted & reaped
        class _EndlessStream:
            def __init__(self, chunk: bytes) -> None:
                self._chunk = chunk

            def read(self, n: int = -1) -> bytes:
                return self._chunk[:n] if n and n > 0 else self._chunk

            def close(self) -> None:
                pass

        over_proc = mock.Mock()
        over_proc.stdout = _EndlessStream(b"A" * 65536)
        over_proc.poll.return_value = None
        over_proc.wait.return_value = 0
        with mock.patch("chaos_vr_baker.media_transcoder.shutil.which", return_value="/usr/bin/ffmpeg"), \
             mock.patch("chaos_vr_baker.media_transcoder.subprocess.Popen", return_value=over_proc):
            with self.assertRaises(ValueError):
                media_transcoder.extract_subtitle_webvtt(Path("/tmp/big.mkv"), track_index=0)
        over_proc.terminate.assert_called_once()
        over_proc.wait.assert_called()

        # P1-3 / P2-4: embedded subtitle > MAX_SUBTITLE_CUES rejected
        too_many_vtt = ("WEBVTT\n\n" + "00:00:01.000 --> 00:00:02.000\nx\n\n" * (media_transcoder.MAX_SUBTITLE_CUES + 1)).encode("utf-8")
        cue_proc = mock.Mock()
        cue_proc.stdout = io.BytesIO(too_many_vtt)
        cue_proc.returncode = 0
        cue_proc.wait.return_value = 0
        with mock.patch("chaos_vr_baker.media_transcoder.shutil.which", return_value="/usr/bin/ffmpeg"), \
             mock.patch("chaos_vr_baker.media_transcoder.subprocess.Popen", return_value=cue_proc):
            with self.assertRaises(ValueError):
                media_transcoder.extract_subtitle_webvtt(Path("/tmp/many.mkv"), track_index=0)

        # P2-4 / P3: sidecar cue cap, double-dot rejection, O_NOFOLLOW, cross-dir rejection, start_s cap, deepcopy cache
        with tempfile.TemporaryDirectory() as tmp:
            d = Path(tmp)
            other = Path(tempfile.mkdtemp())
            try:
                movie = d / "movie.mkv"
                movie.write_bytes(b"MKV")
                (d / "movie.ar..srt").write_text("1\n00:00:01,000 --> 00:00:02,000\nno\n", encoding="utf-8")
                valid_sc = d / "movie.ar.srt"
                valid_sc.write_text("1\n00:00:01,000 --> 00:00:02,000\nok\n", encoding="utf-8")
                sidecars = media_transcoder.find_subtitle_sidecars(movie)
                self.assertEqual([s["filename"] for s in sidecars], ["movie.ar.srt"])

                link_sc = d / "movie.en.srt"
                link_sc.symlink_to(valid_sc)
                with self.assertRaises(FileNotFoundError):
                    media_transcoder.extract_subtitle_webvtt(movie, sidecar_path=link_sc)

                cross_sc = other / "movie.fr.srt"
                cross_sc.write_text("1\n00:00:01,000 --> 00:00:02,000\ncross\n", encoding="utf-8")
                with self.assertRaises(ValueError):
                    media_transcoder.extract_subtitle_webvtt(movie, sidecar_path=cross_sc)

                if hasattr(os, "O_NOFOLLOW"):
                    seen_flags: list[int] = []
                    real_open = os.open

                    def _spy_open(p: str, flags: int, *args: object, **kwargs: object) -> int:
                        seen_flags.append(flags)
                        return real_open(p, flags, *args, **kwargs)  # type: ignore[arg-type]

                    with mock.patch("chaos_vr_baker.media_transcoder.os.open", side_effect=_spy_open):
                        media_transcoder.extract_subtitle_webvtt(movie, sidecar_path=valid_sc)
                    self.assertTrue(any(f & os.O_NOFOLLOW for f in seen_flags))

                many_srt = d / "many.srt"
                many_srt.write_text(
                    "\n\n".join(f"{i}\n00:00:01,000 --> 00:00:02,000\na" for i in range(1, media_transcoder.MAX_SUBTITLE_CUES + 2)),
                    encoding="utf-8",
                )
                vtt_capped = media_transcoder.extract_subtitle_webvtt(d / "many.mkv", sidecar_path=many_srt)
                self.assertEqual(vtt_capped.count("-->"), media_transcoder.MAX_SUBTITLE_CUES)

                many_vtt = d / "many.vtt"
                many_vtt.write_text(
                    "WEBVTT\n\n" + "\n\n".join("00:00:01.000 --> 00:00:02.000\na" for _ in range(media_transcoder.MAX_SUBTITLE_CUES + 1)),
                    encoding="utf-8",
                )
                vtt_pass_capped = media_transcoder.extract_subtitle_webvtt(d / "many.mkv", sidecar_path=many_vtt)
                self.assertEqual(vtt_pass_capped.count("-->"), media_transcoder.MAX_SUBTITLE_CUES)

                with self.assertRaises(ValueError):
                    media_transcoder.build_stream_ffmpeg_argv(movie, "remux", start_s=604800.1)

                # probe_media_streams returns deep copy
                media_transcoder.clear_probe_cache()
                fake_ffprobe = json.dumps({
                    "format": {"format_name": "matroska", "duration": "10.0"},
                    "streams": [{"index": 0, "codec_type": "audio", "codec_name": "aac", "channels": 2}],
                })
                mock_probe_res = mock.Mock(returncode=0, stdout=fake_ffprobe)
                with mock.patch("chaos_vr_baker.media_transcoder.shutil.which", return_value="/usr/bin/ffprobe"), \
                     mock.patch("chaos_vr_baker.media_transcoder.subprocess.run", return_value=mock_probe_res):
                    p1 = media_transcoder.probe_media_streams(movie)
                    p1["audio_tracks"].append({"codec": "corrupted"})  # type: ignore[union-attr]
                    p2 = media_transcoder.probe_media_streams(movie)
                self.assertEqual(len(p2["audio_tracks"]), 1)  # type: ignore[arg-type]
            finally:
                for child in other.iterdir():
                    child.unlink()
                other.rmdir()

        # P1-2, P2-1, P3: thumbnail -noautorotate, symlink skip, re.ASCII, read1, semaphore 429
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            cert_dir = root / "tls"
            movies_dir = root / "movies"
            exp_dir = root / "experiences"
            thumbs_dir = root / "thumbs"
            movies_dir.mkdir()
            exp_dir.mkdir()
            real_vid = movies_dir / "rot.mkv"
            real_vid.write_bytes(b"MKVDATA")
            (movies_dir / "sym.mkv").symlink_to(real_vid)

            cert_path, _, _ = companion_server.ensure_pinned_tls_cert(cert_dir, san_ips=["127.0.0.1"])
            srv = companion_server.CompanionServer(
                movies_dir, exp_dir, host="127.0.0.1", port=0, cert_dir=cert_dir, thumbs_dir=thumbs_dir
            )
            th = threading.Thread(target=srv.serve_forever, daemon=True)
            th.start()
            try:
                # Symlink skipped in _list_dir
                with mock.patch("chaos_vr_baker.companion_server.probe_media_streams", return_value={"rotation_deg": 90, "hdr_format": "", "duration_s": 10.0}):
                    listed = srv.state._list_dir("movies")
                    self.assertEqual([item["filename"] for item in listed], ["rot.mkv"])

                    # Thumbnail includes -noautorotate before -i for 90 deg
                    captured_cmds: list[list[str]] = []

                    def _fake_thumb_run(cmd: list[str], **kwargs: object) -> mock.Mock:
                        captured_cmds.append(list(cmd))
                        Path(cmd[-1]).write_bytes(b"\xff\xd8\xff\xe0OK")
                        return mock.Mock(returncode=0)

                    with mock.patch("chaos_vr_baker.companion_server.shutil.which", return_value="/usr/bin/ffmpeg"), \
                         mock.patch("chaos_vr_baker.companion_server.subprocess.run", side_effect=_fake_thumb_run):
                        thumb = srv.state.get_or_create_thumbnail("movies", real_vid)
                    self.assertIsNotNone(thumb)
                    self.assertIn("-noautorotate", captured_cmds[0])
                    self.assertLess(captured_cmds[0].index("-noautorotate"), captured_cmds[0].index("-i"))

                ctx = ssl.create_default_context(cafile=str(cert_path))
                ctx.minimum_version = ssl.TLSVersion.TLSv1_3
                base = f"https://127.0.0.1:{srv.port}"
                hdrs = {"X-ChaosVR-Token": srv.token}

                # re.ASCII rejects Unicode Arabic-Indic digit in audio/subtitle params
                for bad_url in (
                    f"{base}/api/v1/stream/movies/rot.mkv?mode=remux&audio=%D9%A1",
                    f"{base}/api/v1/subtitle/movies/rot.mkv/%D9%A1",
                    f"{base}/api/v1/stream/movies/rot.mkv?mode=remux&start=604801",
                ):
                    with self.assertRaises(urllib.error.HTTPError) as err:
                        urllib.request.urlopen(urllib.request.Request(bad_url, headers=hdrs), context=ctx, timeout=5)
                    self.assertEqual(err.exception.code, 400)

                # read1 preferred on stream stdout
                class _Read1Spy:
                    def __init__(self, data: bytes) -> None:
                        self._bio = io.BytesIO(data)
                        self.read1_calls = 0

                    def read1(self, n: int = -1) -> bytes:
                        self.read1_calls += 1
                        return self._bio.read(n)

                    def read(self, n: int = -1) -> bytes:
                        raise AssertionError("read() should not be called when read1() exists")

                    def close(self) -> None:
                        self._bio.close()

                spy_out = _Read1Spy(b"LOWLAT")
                r1_proc = mock.Mock(stdout=spy_out)
                r1_proc.poll.return_value = 0
                r1_proc.wait.return_value = 0
                with mock.patch("chaos_vr_baker.companion_server.probe_media_streams", return_value={"rotation_deg": 0, "hdr_format": "", "duration_s": 10.0}), \
                     mock.patch("chaos_vr_baker.companion_server.shutil.which", return_value="/usr/bin/ffmpeg"), \
                     mock.patch("chaos_vr_baker.companion_server.subprocess.Popen", return_value=r1_proc):
                    with urllib.request.urlopen(
                        urllib.request.Request(f"{base}/api/v1/stream/movies/rot.mkv?mode=remux", headers=hdrs),
                        context=ctx, timeout=5,
                    ) as resp:
                        self.assertEqual(resp.read(), b"LOWLAT")
                self.assertGreaterEqual(spy_out.read1_calls, 1)

                # Semaphore 429 when saturated
                for _ in range(companion_server.MAX_CONCURRENT_STREAMS):
                    self.assertTrue(srv.state._stream_sem.acquire(blocking=False))
                try:
                    with mock.patch("chaos_vr_baker.companion_server.probe_media_streams", return_value={"rotation_deg": 0, "hdr_format": "", "duration_s": 10.0}), \
                         mock.patch("chaos_vr_baker.companion_server.shutil.which", return_value="/usr/bin/ffmpeg"):
                        with self.assertRaises(urllib.error.HTTPError) as err_429:
                            urllib.request.urlopen(
                                urllib.request.Request(f"{base}/api/v1/stream/movies/rot.mkv?mode=remux", headers=hdrs),
                                context=ctx, timeout=5,
                            )
                        self.assertEqual(err_429.exception.code, 429)
                        self.assertEqual(err_429.exception.headers.get("Retry-After"), "2")
                finally:
                    for _ in range(companion_server.MAX_CONCURRENT_STREAMS):
                        srv.state._stream_sem.release()

                # HTTP 504 on embedded subtitle timeout
                with mock.patch("chaos_vr_baker.companion_server.probe_media_streams", return_value={"rotation_deg": 0, "hdr_format": "", "duration_s": 10.0}), \
                     mock.patch("chaos_vr_baker.companion_server.extract_subtitle_webvtt", side_effect=RuntimeError("Embedded subtitle extraction timed out")):
                    with self.assertRaises(urllib.error.HTTPError) as err_504:
                        urllib.request.urlopen(
                            urllib.request.Request(f"{base}/api/v1/subtitle/movies/rot.mkv/0", headers=hdrs),
                            context=ctx, timeout=5,
                        )
                    self.assertEqual(err_504.exception.code, 504)
            finally:
                srv.shutdown()

    def test_embedded_subtitle_silent_hang_times_out_and_reaps_child(self) -> None:
        if sys.platform == "win32":
            self.skipTest("POSIX select timeout test")
        import subprocess

        real_popen = subprocess.Popen
        spawned: list[subprocess.Popen[bytes]] = []

        def _silent_popen(*_args: object, **_kwargs: object) -> subprocess.Popen[bytes]:
            proc = real_popen(
                [sys.executable, "-c", "import signal; signal.pause()"],
                stdout=subprocess.PIPE,
                stderr=subprocess.DEVNULL,
            )
            spawned.append(proc)
            return proc

        t0 = time.monotonic()
        with mock.patch.object(media_transcoder, "_SUBTITLE_TIMEOUT_S", 0.25), \
             mock.patch("chaos_vr_baker.media_transcoder.shutil.which", return_value="/usr/bin/ffmpeg"), \
             mock.patch("chaos_vr_baker.media_transcoder.subprocess.Popen", side_effect=_silent_popen):
            with self.assertRaises(RuntimeError) as ctx:
                media_transcoder.extract_subtitle_webvtt(Path("/tmp/silent.mkv"), track_index=0)
        elapsed = time.monotonic() - t0
        self.assertIn("timed out", str(ctx.exception).lower())
        self.assertLess(elapsed, 3.0)
        self.assertEqual(len(spawned), 1)
        self.assertIsNotNone(spawned[0].poll())


if __name__ == "__main__":
    unittest.main()
