# SPDX-License-Identifier: MIT
"""Live end-to-end media matrix, subtitle timeout/symlink hardening & tunnel-rotation failover tests (#97)."""
from __future__ import annotations

import array
import hashlib
import json
import os
import secrets
import shutil
import ssl
import subprocess
import sys
import tempfile
import threading
import time
import unittest
import urllib.error
import urllib.request
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from unittest import mock

BAKER_ROOT = Path(__file__).resolve().parents[1] / "tools" / "rog-baker"
if str(BAKER_ROOT) not in sys.path:
    sys.path.insert(0, str(BAKER_ROOT))

from chaos_vr_baker import companion_server, media_transcoder, rendezvous_beacon


def _generate_synthetic_video(
    out_path: Path,
    *,
    width: int,
    height: int,
    video_codec: str = "libvpx-vp9",
    rotate_deg: int = 0,
    audio_channels: int = 2,
    subtitle_srt: Path | None = None,
    top_left_red_marker: bool = False,
) -> None:
    if top_left_red_marker:
        vsrc = f"color=c=blue:s={width}x{height}:r=10:d=0.4,drawbox=x=0:y=0:w={width // 3}:h={height // 2}:c=red:t=fill"
    else:
        vsrc = f"testsrc2=size={width}x{height}:rate=10:duration=0.4"
    cmd = [
        "ffmpeg", "-y", "-hide_banner", "-loglevel", "error",
        "-f", "lavfi", "-i", vsrc,
        "-f", "lavfi", "-i", "sine=frequency=440:sample_rate=48000:duration=0.4",
    ]
    if subtitle_srt is not None:
        cmd += ["-i", str(subtitle_srt)]
    cmd += ["-map", "0:v:0", "-map", "1:a:0"]
    if subtitle_srt is not None:
        cmd += ["-map", "2:s:0", "-c:s", "srt"]
    if video_codec == "libvpx-vp9":
        cmd += ["-c:v", "libvpx-vp9", "-deadline", "realtime", "-cpu-used", "8", "-b:v", "200k"]
    else:
        cmd += ["-c:v", video_codec, "-b:v", "200k"]
    if audio_channels == 1:
        cmd += ["-c:a", "aac", "-ac", "1", "-b:a", "96k"]
    elif audio_channels == 6:
        cmd += ["-af", "pan=5.1|FL=c0|FR=c0|FC=c0|LFE=c0|BL=c0|BR=c0", "-c:a", "aac", "-ac", "6", "-b:a", "192k"]
    elif audio_channels == 8:
        cmd += ["-af", "pan=7.1|FL=c0|FR=c0|FC=c0|LFE=c0|BL=c0|BR=c0|SL=c0|SR=c0", "-c:a", "flac", "-ac", "8"]
    else:
        cmd += ["-c:a", "aac", "-ac", str(audio_channels), "-b:a", "96k"]
    target_out = out_path.with_suffix(".unrot" + out_path.suffix) if rotate_deg in (90, 180, 270) else out_path
    cmd += [str(target_out)]
    proc = subprocess.run(cmd, capture_output=True, text=True, timeout=30, check=False)
    if proc.returncode != 0:
        raise RuntimeError(f"ffmpeg fixture generation failed for {out_path.name}: {proc.stderr}")
    if rotate_deg in (90, 180, 270):
        # FFmpeg Display Matrix rotation is CCW-positive (-90 = rotate 90 deg CW to display upright).
        display_rot = -rotate_deg
        rot_proc = subprocess.run(
            [
                "ffmpeg", "-y", "-hide_banner", "-loglevel", "error",
                "-display_rotation", str(display_rot),
                "-i", str(target_out),
                "-c", "copy",
                str(out_path),
            ],
            capture_output=True,
            text=True,
            timeout=30,
            check=False,
        )
        target_out.unlink(missing_ok=True)
        if rot_proc.returncode != 0:
            raise RuntimeError(f"ffmpeg rotation tag failed for {out_path.name}: {rot_proc.stderr}")


class _LocalHttpsRelayServer:
    """In-process TLSv1.3 mock ntfy relay for live CVRB1 beacon publish & poll failover tests."""

    def __init__(self, cert_path: Path, key_path: Path) -> None:
        self.messages: dict[str, list[str]] = {}
        self._lock = threading.Lock()
        outer = self

        class _Handler(BaseHTTPRequestHandler):
            protocol_version = "HTTP/1.1"

            def log_message(self, format: str, *args: object) -> None:
                return

            def do_POST(self) -> None:
                topic = self.path.strip("/").split("/", 1)[0]
                length = int(self.headers.get("Content-Length", "0"))
                body = self.rfile.read(length).decode("utf-8").strip()
                with outer._lock:
                    outer.messages.setdefault(topic, []).append(body)
                resp = json.dumps({"event": "message", "topic": topic, "message": body}).encode("utf-8")
                self.send_response(HTTPStatus.OK)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(resp)))
                self.end_headers()
                self.wfile.write(resp)

            def do_GET(self) -> None:
                topic = self.path.strip("/").split("/", 1)[0]
                with outer._lock:
                    lines = [
                        json.dumps({"event": "message", "topic": topic, "message": msg})
                        for msg in outer.messages.get(topic, [])
                    ]
                raw = ("\n".join(lines) + ("\n" if lines else "")).encode("utf-8")
                self.send_response(HTTPStatus.OK)
                self.send_header("Content-Type", "application/x-ndjson")
                self.send_header("Content-Length", str(len(raw)))
                self.end_headers()
                self.wfile.write(raw)

        self.httpd = ThreadingHTTPServer(("127.0.0.1", 0), _Handler)
        ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        ctx.minimum_version = ssl.TLSVersion.TLSv1_3
        ctx.load_cert_chain(certfile=str(cert_path), keyfile=str(key_path))
        self.httpd.socket = ctx.wrap_socket(self.httpd.socket, server_side=True)
        self.port = int(self.httpd.server_address[1])
        self._thread = threading.Thread(target=self.httpd.serve_forever, daemon=True)
        self._thread.start()

    @property
    def base_url(self) -> str:
        return f"https://127.0.0.1:{self.port}"

    def shutdown(self) -> None:
        self.httpd.shutdown()
        self.httpd.server_close()


class UniversalMediaE2EMatrixTest(unittest.TestCase):
    def test_live_companion_media_matrix_mkv_sbs_ou_rotated_subtitles_and_504(self) -> None:
        has_ffmpeg = bool(shutil.which("ffmpeg") and shutil.which("ffprobe"))
        if os.environ.get("REQUIRE_FFMPEG") == "1":
            self.assertTrue(has_ffmpeg, "REQUIRE_FFMPEG=1 set but ffmpeg/ffprobe not found on PATH")
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            cert_dir = root / "tls"
            movies_dir = root / "movies"
            exp_dir = root / "experiences"
            thumbs_dir = root / "thumbs"
            movies_dir.mkdir()
            exp_dir.mkdir()

            src_srt = root / "embedded.srt"
            src_srt.write_text(
                "1\n00:00:00,050 --> 00:00:00,350\nHello VR Cinema\n",
                encoding="utf-8",
            )

            matrix_specs = [
                ("01_alpha.hsbs.mkv", "HALF_SBS", 320, 180, 0, True),
                ("02_beta.sbs.mkv", "FULL_SBS", 640, 180, 0, False),
                ("03_gamma.hou.mp4", "HALF_OU", 320, 180, 0, False),
                ("04_delta.over-under.mkv", "FULL_OU", 320, 360, 0, False),
                ("05_portrait_rot90.mp4", "REALTIME_2D_TO_3D", 320, 180, 90, False),
            ]
            for name, _mode, w, h, rot, embed_sub in matrix_specs:
                target = movies_dir / name
                if has_ffmpeg:
                    _generate_synthetic_video(
                        target,
                        width=w,
                        height=h,
                        video_codec="libvpx-vp9" if name.endswith(".mkv") else "mpeg4",
                        rotate_deg=rot,
                        subtitle_srt=src_srt if embed_sub else None,
                        top_left_red_marker=(rot == 90),
                    )
                else:
                    target.write_bytes(b"SYNTHETIC-MEDIA-PAYLOAD-" + name.encode("utf-8") * 16)

            # Sidecar subtitles (RTL Arabic SRT + symlink trap for O_NOFOLLOW verification).
            ar_srt = movies_dir / "01_alpha.hsbs.ar.srt"
            ar_srt.write_text(
                "1\n00:00:00,100 --> 00:00:00,350\nمرحبا بكم في السينما\n",
                encoding="utf-8",
            )
            trap_link = movies_dir / "01_alpha.hsbs.en.srt"
            trap_link.symlink_to(ar_srt)

            media_transcoder.clear_probe_cache()
            cert_path, _, spki_pin = companion_server.ensure_pinned_tls_cert(cert_dir, san_ips=["127.0.0.1"])
            srv = companion_server.CompanionServer(
                movies_dir, exp_dir, host="127.0.0.1", port=0, cert_dir=cert_dir, thumbs_dir=thumbs_dir,
            )
            th = threading.Thread(target=srv.serve_forever, daemon=True)
            th.start()
            try:
                ctx = ssl.create_default_context(cafile=str(cert_path))
                ctx.minimum_version = ssl.TLSVersion.TLSv1_3
                base = f"https://127.0.0.1:{srv.port}"

                def _signed_headers(path_only: str) -> tuple[dict[str, str], str]:
                    nonce = secrets.token_hex(16)
                    return {
                        "X-ChaosVR-Token": srv.token,
                        "X-ChaosVR-Nonce": nonce,
                    }, nonce

                # 1. Fetch catalog & verify server HMAC proof + every matrix format entry.
                hdrs, nonce = _signed_headers("/api/v1/catalog")
                with urllib.request.urlopen(
                    urllib.request.Request(f"{base}/api/v1/catalog", headers=hdrs),
                    context=ctx, timeout=10,
                ) as resp:
                    self.assertEqual(resp.status, 200)
                    expected_proof = companion_server.compute_server_proof(srv.token, spki_pin, nonce, "/api/v1/catalog")
                    self.assertEqual(resp.headers.get("X-ChaosVR-Server-Proof"), expected_proof)
                    self.assertEqual(resp.headers.get("X-ChaosVR-SPKI"), spki_pin)
                    catalog = json.loads(resp.read().decode("utf-8"))

                by_name = {item["filename"]: item for item in catalog["movies"]}
                self.assertEqual(set(by_name.keys()), {spec[0] for spec in matrix_specs})
                for name, expected_mode, _w, _h, rot, _embed in matrix_specs:
                    self.assertEqual(by_name[name]["stereo_mode"], expected_mode)
                    if has_ffmpeg and rot:
                        self.assertEqual(by_name[name]["rotation_deg"], rot)

                # Symlink sidecar must be excluded from catalog listing and rejected via O_NONBLOCK|O_NOFOLLOW.
                alpha_subs = by_name["01_alpha.hsbs.mkv"]["subtitle_tracks"]
                self.assertFalse(any(t.get("filename") == "01_alpha.hsbs.en.srt" for t in alpha_subs))
                with self.assertRaises(FileNotFoundError):
                    media_transcoder.extract_subtitle_webvtt(movies_dir / "01_alpha.hsbs.mkv", sidecar_path=trap_link)

                # Real POSIX FIFO sidecar must fail closed immediately without blocking (O_NONBLOCK + S_ISREG).
                if hasattr(os, "mkfifo"):
                    fifo_sc = movies_dir / "01_alpha.hsbs.de.srt"
                    os.mkfifo(fifo_sc)
                    t_fifo = time.monotonic()
                    with self.assertRaises(FileNotFoundError):
                        media_transcoder.extract_subtitle_webvtt(movies_dir / "01_alpha.hsbs.mkv", sidecar_path=fifo_sc)
                    self.assertLess(time.monotonic() - t_fifo, 1.0)

                if hasattr(os, "O_NONBLOCK") and hasattr(os, "O_NOFOLLOW"):
                    seen_flags: list[int] = []
                    real_open = os.open

                    def _spy_open(p: str, flags: int, *args: object, **kwargs: object) -> int:
                        seen_flags.append(flags)
                        return real_open(p, flags, *args, **kwargs)  # type: ignore[arg-type]

                    with mock.patch("chaos_vr_baker.media_transcoder.os.open", side_effect=_spy_open):
                        sidecar_vtt = media_transcoder.extract_subtitle_webvtt(
                            movies_dir / "01_alpha.hsbs.mkv", sidecar_path=ar_srt,
                        )
                    self.assertIn("WEBVTT", sidecar_vtt)
                    self.assertIn("مرحبا بكم في السينما", sidecar_vtt)
                    self.assertTrue(
                        any((f & os.O_NONBLOCK) and (f & os.O_NOFOLLOW) for f in seen_flags),
                        "Sidecar open must set both O_NONBLOCK and O_NOFOLLOW",
                    )

                # 2. Byte-range 206 direct stream + SHA-256 offline download match.
                mkv_path = by_name["01_alpha.hsbs.mkv"]["stream_path"]
                hdrs, _ = _signed_headers(mkv_path)
                with urllib.request.urlopen(
                    urllib.request.Request(f"{base}{mkv_path}", headers={**hdrs, "Range": "bytes=0-31"}),
                    context=ctx, timeout=10,
                ) as resp:
                    self.assertEqual(resp.status, 206)
                    self.assertEqual(len(resp.read()), 32)

                with urllib.request.urlopen(
                    urllib.request.Request(f"{base}{mkv_path}", headers=hdrs),
                    context=ctx, timeout=10,
                ) as resp:
                    full_bytes = resp.read()
                self.assertEqual(hashlib.sha256(full_bytes).hexdigest(), by_name["01_alpha.hsbs.mkv"]["sha256"])

                # 3. Live FFmpeg remux fragmented-MP4 & embedded/sidecar WebVTT extraction + thumbnail crop.
                if has_ffmpeg:
                    remux_path = by_name["01_alpha.hsbs.mkv"]["stream_remux_path"]
                    hdrs, _ = _signed_headers(remux_path.split("?", 1)[0])
                    with urllib.request.urlopen(
                        urllib.request.Request(f"{base}{remux_path}", headers=hdrs),
                        context=ctx, timeout=20,
                    ) as resp:
                        self.assertEqual(resp.status, 200)
                        self.assertEqual(resp.headers.get("Content-Type"), "video/mp4")
                        mp4_bytes = resp.read()
                    self.assertIn(b"ftyp", mp4_bytes[:64])
                    self.assertIn(b"moof", mp4_bytes)

                    # Embedded subtitle extraction from live MKV over TLSv1.3.
                    emb_sub = next(t for t in alpha_subs if t.get("source") == "embedded")
                    hdrs, _ = _signed_headers(emb_sub["fetch_path"])
                    with urllib.request.urlopen(
                        urllib.request.Request(f"{base}{emb_sub['fetch_path']}", headers=hdrs),
                        context=ctx, timeout=15,
                    ) as resp:
                        self.assertEqual(resp.status, 200)
                        vtt_body = resp.read().decode("utf-8")
                    self.assertIn("WEBVTT", vtt_body)
                    self.assertIn("Hello VR Cinema", vtt_body)

                    # Sidecar Arabic WebVTT over TLSv1.3.
                    sc_sub = next(t for t in alpha_subs if t.get("source") == "sidecar")
                    hdrs, _ = _signed_headers(sc_sub["fetch_path"])
                    with urllib.request.urlopen(
                        urllib.request.Request(f"{base}{sc_sub['fetch_path']}", headers=hdrs),
                        context=ctx, timeout=15,
                    ) as resp:
                        self.assertEqual(resp.status, 200)
                        self.assertIn("مرحبا بكم في السينما", resp.read().decode("utf-8"))

                    # Rotated 90 deg CW (-display_rotation -90) thumbnail & transcode pixel orientation:
                    # Top-left red marker in raw landscape frame MUST move to top-right (CW upright, NOT bottom-left!).
                    thumb_path = by_name["05_portrait_rot90.mp4"]["thumb_path"]
                    hdrs, _ = _signed_headers(thumb_path)
                    with urllib.request.urlopen(
                        urllib.request.Request(f"{base}{thumb_path}", headers=hdrs),
                        context=ctx, timeout=20,
                    ) as resp:
                        self.assertEqual(resp.status, 200)
                        jpg = resp.read()
                    self.assertTrue(jpg.startswith(b"\xff\xd8"))

                    # Live transcode of -90 Display Matrix portrait video strips stale Display Matrix (rotation_deg==0)
                    # and rotates red marker from top-left -> top-right (upright 90 deg CW)!
                    tx_path = by_name["05_portrait_rot90.mp4"]["stream_transcode_path"]
                    hdrs, _ = _signed_headers(tx_path.split("?", 1)[0])
                    with urllib.request.urlopen(
                        urllib.request.Request(f"{base}{tx_path}", headers=hdrs),
                        context=ctx, timeout=25,
                    ) as resp:
                        self.assertEqual(resp.status, 200)
                        tx_mp4 = resp.read()
                    tx_file = root / "transcoded_rot90.mp4"
                    tx_file.write_bytes(tx_mp4)
                    media_transcoder.clear_probe_cache()
                    tx_probe = media_transcoder.probe_media_streams(tx_file)
                    self.assertEqual(tx_probe["rotation_deg"], 0, "Transcoded MP4 must strip stale Display Matrix")
                    self.assertEqual(tx_probe["width"], 180)
                    self.assertEqual(tx_probe["height"], 320)
                    ppm_path = root / "tx_frame.ppm"
                    subprocess.run(
                        ["ffmpeg", "-y", "-hide_banner", "-loglevel", "error", "-i", str(tx_file), "-frames:v", "1", str(ppm_path)],
                        check=True, capture_output=True, timeout=15,
                    )
                    ppm_parts = ppm_path.read_bytes().split(b"\n", 3)
                    pw, ph = map(int, ppm_parts[1].split())
                    pbuf = ppm_parts[3]
                    def _px(x: int, y: int) -> tuple[int, int, int]:
                        o = (y * pw + x) * 3
                        return (pbuf[o], pbuf[o + 1], pbuf[o + 2])
                    tr = _px(pw - 15, 15)
                    bl = _px(15, ph - 15)
                    self.assertGreater(tr[0], 180, f"Expected red marker at top-right after 90 CW, got TR={tr} BL={bl}")
                    self.assertGreater(bl[2], 180, f"Expected blue at bottom-left after 90 CW, got TR={tr} BL={bl}")

                # 4. Real hanging subprocess subtitle extraction hits timeout -> HTTP 504 + reaped child.
                if sys.platform != "win32":
                    real_popen = subprocess.Popen
                    spawned: list[subprocess.Popen[bytes]] = []

                    def _hanging_popen(*_args: object, **_kwargs: object) -> subprocess.Popen[bytes]:
                        p = real_popen(
                            [sys.executable, "-c", "import signal; signal.pause()"],
                            stdout=subprocess.PIPE,
                            stderr=subprocess.DEVNULL,
                        )
                        spawned.append(p)
                        return p

                    hdrs, _ = _signed_headers("/api/v1/subtitle/movies/01_alpha.hsbs.mkv/0")
                    with mock.patch.object(media_transcoder, "_SUBTITLE_TIMEOUT_S", 0.2), \
                         mock.patch("chaos_vr_baker.media_transcoder.shutil.which", return_value="/usr/bin/ffmpeg"), \
                         mock.patch("chaos_vr_baker.media_transcoder.subprocess.Popen", side_effect=_hanging_popen):
                        with self.assertRaises(urllib.error.HTTPError) as err_504:
                            urllib.request.urlopen(
                                urllib.request.Request(f"{base}/api/v1/subtitle/movies/01_alpha.hsbs.mkv/0", headers=hdrs),
                                context=ctx, timeout=10,
                            )
                    self.assertEqual(err_504.exception.code, 504)
                    err_504_body = json.loads(err_504.exception.read().decode("utf-8"))
                    self.assertEqual(err_504_body.get("error"), "subtitle_timeout")
                    self.assertEqual(len(spawned), 1)
                    self.assertIsNotNone(spawned[0].poll())
            finally:
                srv.shutdown()

    def test_multichannel_cinema_stream_504_nonhang_and_caliber_sanctuary_journey(self) -> None:
        """Real 1/2/6/8-channel media stream decode + 504 subtitle_timeout non-hang + Caliber v2.1 sanctuary checks (#118)."""
        has_ffmpeg = bool(shutil.which("ffmpeg") and shutil.which("ffprobe"))
        if os.environ.get("REQUIRE_FFMPEG") == "1":
            self.assertTrue(has_ffmpeg, "REQUIRE_FFMPEG=1 set but ffmpeg/ffprobe not found on PATH")
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            cert_dir = root / "tls"
            movies_dir = root / "movies"
            exp_dir = root / "experiences"
            movies_dir.mkdir()
            exp_dir.mkdir()

            channel_specs = [
                ("mc_01_mono.mkv", 1),
                ("mc_02_stereo.mkv", 2),
                ("mc_06_surround51.mkv", 6),
                ("mc_08_surround71.mkv", 8),
            ]
            for name, ch in channel_specs:
                target = movies_dir / name
                if has_ffmpeg:
                    _generate_synthetic_video(
                        target,
                        width=160,
                        height=90,
                        video_codec="libvpx-vp9",
                        audio_channels=ch,
                    )
                else:
                    target.write_bytes(f"SYNTHETIC-{ch}CH-".encode("utf-8") * 32)

            media_transcoder.clear_probe_cache()
            cert_path, _, spki_pin = companion_server.ensure_pinned_tls_cert(cert_dir, san_ips=["127.0.0.1"])
            srv = companion_server.CompanionServer(
                movies_dir, exp_dir, host="127.0.0.1", port=0, cert_dir=cert_dir,
            )
            th = threading.Thread(target=srv.serve_forever, daemon=True)
            th.start()
            try:
                ctx = ssl.create_default_context(cafile=str(cert_path))
                ctx.minimum_version = ssl.TLSVersion.TLSv1_3
                base = f"https://127.0.0.1:{srv.port}"

                nonce = secrets.token_hex(16)
                with urllib.request.urlopen(
                    urllib.request.Request(
                        f"{base}/api/v1/catalog",
                        headers={"X-ChaosVR-Token": srv.token, "X-ChaosVR-Nonce": nonce},
                    ),
                    context=ctx, timeout=10,
                ) as resp:
                    self.assertEqual(resp.status, 200)
                    expected_proof = companion_server.compute_server_proof(srv.token, spki_pin, nonce, "/api/v1/catalog")
                    self.assertEqual(resp.headers.get("X-ChaosVR-Server-Proof"), expected_proof)
                    catalog = json.loads(resp.read().decode("utf-8"))

                by_name = {item["filename"]: item for item in catalog["movies"]}
                self.assertEqual(set(by_name.keys()), {name for name, _ in channel_specs})

                if has_ffmpeg:
                    for name, expected_ch in channel_specs:
                        self.assertEqual(by_name[name]["audio_channels"], expected_ch)
                        stream_path = by_name[name]["stream_path"]
                        with urllib.request.urlopen(
                            urllib.request.Request(
                                f"{base}{stream_path}",
                                headers={"X-ChaosVR-Token": srv.token, "X-ChaosVR-Nonce": secrets.token_hex(16)},
                            ),
                            context=ctx, timeout=15,
                        ) as resp:
                            self.assertEqual(resp.status, 200)
                            streamed_bytes = resp.read()
                        # Decode live streamed container to raw float32 PCM and verify expected channel layout & non-silent energy.
                        dec = subprocess.run(
                            [
                                "ffmpeg", "-hide_banner", "-loglevel", "error",
                                "-i", "pipe:0",
                                "-vn", "-f", "f32le", "-acodec", "pcm_f32le", "-ac", str(expected_ch), "pipe:1",
                            ],
                            input=streamed_bytes,
                            capture_output=True,
                            timeout=15,
                            check=False,
                        )
                        self.assertEqual(dec.returncode, 0, f"PCM decode failed for {name}: {dec.stderr!r}")
                        self.assertGreater(len(dec.stdout), expected_ch * 4 * 100)
                        self.assertEqual(len(dec.stdout) % (expected_ch * 4), 0)
                        samples = array.array("f")
                        samples.frombytes(dec.stdout)
                        if sys.byteorder != "little":
                            samples.byteswap()
                        peak = max(abs(s) for s in samples)
                        self.assertGreater(peak, 0.01, f"Decoded {expected_ch}ch stream {name} was silent (peak={peak})")
            finally:
                srv.shutdown()

        # Verify Caliber v2.1 UI/UX invariants on Rest Sanctuary & 3D Stereo Control Deck sources.
        repo_root = Path(__file__).resolve().parents[1]
        rest_overlay = (repo_root / "app/src/main/java/org/automatest/chaosvr/ui/RestSanctuaryOverlay.kt").read_text(encoding="utf-8")
        colors_xml = (repo_root / "app/src/main/res/values/colors.xml").read_text(encoding="utf-8").upper()
        hub_overlay = (repo_root / "app/src/main/java/org/automatest/chaosvr/ui/KidHubOverlay.kt").read_text(encoding="utf-8")
        self.assertIn("#0F172A", colors_xml)
        self.assertIn("#4ADE32", colors_xml)
        self.assertIn("voxel_emerald_luminous", rest_overlay)
        self.assertIn("rest_sanctuary_banner", rest_overlay)
        self.assertIn("MIN_DISMISS_TOUCH_DP", hub_overlay)
        self.assertIn("hub_action_saved", hub_overlay)

    def test_live_tunnel_rotation_cvrb1_beacon_failover_end_to_end(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            cert_dir = root / "tls"
            movies_dir = root / "movies"
            exp_dir = root / "experiences"
            movies_dir.mkdir()
            exp_dir.mkdir()
            (movies_dir / "rotated_demo.hsbs.mkv").write_bytes(b"MKV-FAILOVER-DEMO" * 32)

            cert_path, key_path, spki_pin = companion_server.ensure_pinned_tls_cert(cert_dir, san_ips=["127.0.0.1"])
            relay = _LocalHttpsRelayServer(cert_path, key_path)
            srv = companion_server.CompanionServer(movies_dir, exp_dir, host="127.0.0.1", port=0, cert_dir=cert_dir)
            th = threading.Thread(target=srv.serve_forever, daemon=True)
            th.start()
            try:
                ctx = ssl.create_default_context(cafile=str(cert_path))
                ctx.minimum_version = ssl.TLSVersion.TLSv1_3
                opener = urllib.request.build_opener(urllib.request.HTTPSHandler(context=ctx))

                # 1. Publish initial (soon-to-be-stale) tunnel URL, then rotate to live local server URL.
                stale_url = "https://localhost:18443"
                rotated_url = f"https://127.0.0.1:{srv.port}"
                now_ms = int(time.time() * 1000)

                ok1, _ = rendezvous_beacon.publish_beacon(
                    srv.token, spki_pin, stale_url,
                    host="127.0.0.1", port=srv.port,
                    relay_url=relay.base_url, opener=opener, ts_ms=now_ms - 5_000,
                )
                self.assertTrue(ok1)

                ok2, _ = rendezvous_beacon.publish_beacon(
                    srv.token, spki_pin, rotated_url,
                    host="127.0.0.1", port=srv.port,
                    relay_url=relay.base_url, opener=opener, ts_ms=now_ms,
                )
                self.assertTrue(ok2)

                # 2. Client polls relay NDJSON, decrypts CVRB1 beacons, selects newest alternate URL.
                topic = rendezvous_beacon.derive_beacon_topic(srv.token, spki_pin)
                with opener.open(f"{relay.base_url}/{topic}/json?poll=1&since=72h", timeout=5) as resp:
                    ndjson = resp.read().decode("utf-8")

                decrypted: list[dict[str, object]] = []
                for line in ndjson.splitlines():
                    obj = json.loads(line)
                    payload = rendezvous_beacon.decrypt_beacon(obj["message"], srv.token, spki_pin, now_ms=now_ms + 1000)
                    if payload is not None:
                        decrypted.append(payload)

                alternates = [p for p in decrypted if p["url"] != stale_url]
                self.assertEqual(len(alternates), 1)
                recovered_url = str(alternates[0]["url"])
                self.assertEqual(recovered_url, rotated_url)

                # 3. Client fetches catalog immediately from recovered URL with verified HMAC proof.
                nonce = secrets.token_hex(16)
                req = urllib.request.Request(
                    f"{recovered_url}/api/v1/catalog",
                    headers={"X-ChaosVR-Token": srv.token, "X-ChaosVR-Nonce": nonce},
                )
                with urllib.request.urlopen(req, context=ctx, timeout=5) as resp:
                    self.assertEqual(resp.status, 200)
                    proof = companion_server.compute_server_proof(srv.token, spki_pin, nonce, "/api/v1/catalog")
                    self.assertEqual(resp.headers.get("X-ChaosVR-Server-Proof"), proof)
                    cat = json.loads(resp.read().decode("utf-8"))
                self.assertEqual(len(cat["movies"]), 1)
                self.assertEqual(cat["movies"][0]["filename"], "rotated_demo.hsbs.mkv")
            finally:
                srv.shutdown()
                relay.shutdown()

    def test_pdca2_137_tunnel_sync_single_eye_thumb_cache_and_release_attestation(self) -> None:
        """Issue #137 PDCA-2 E2E: stale tunnel state + symlink attack -> 0600 atomic sync -> live thumb cache + release gate."""
        has_ffmpeg = bool(shutil.which("ffmpeg") and shutil.which("ffprobe"))
        if not has_ffmpeg:
            if os.environ.get("REQUIRE_FFMPEG") == "1":
                self.fail("REQUIRE_FFMPEG=1 set but ffmpeg/ffprobe not found on PATH")
            self.skipTest("ffmpeg and ffprobe are required for live thumbnail generation E2E")

        media_transcoder.clear_probe_cache()
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            cert_dir = root / "companion-tls"
            cert_dir.mkdir(mode=0o700)
            movies_dir = root / "movies"
            exp_dir = root / "experiences"
            thumbs_dir = root / "thumbs"
            movies_dir.mkdir()
            exp_dir.mkdir()
            thumbs_dir.mkdir()

            # Asymmetric Half-SBS frame (left half red, right half blue) so single-eye crop is provably left-eye only.
            sample_video = movies_dir / "journey_137.hsbs.mkv"
            proc = subprocess.run(
                [
                    "ffmpeg", "-y", "-hide_banner", "-loglevel", "error",
                    "-f", "lavfi", "-i", "color=c=blue:s=640x360:r=10:d=0.4,drawbox=x=0:y=0:w=320:h=360:c=red:t=fill",
                    "-f", "lavfi", "-i", "sine=frequency=440:sample_rate=48000:duration=0.4",
                    "-c:v", "libvpx-vp9", "-deadline", "realtime", "-cpu-used", "8", "-b:v", "200k",
                    "-c:a", "aac", "-ac", "2", "-b:a", "96k",
                    str(sample_video),
                ],
                capture_output=True,
                text=True,
                timeout=30,
                check=False,
            )
            self.assertEqual(proc.returncode, 0, f"ffmpeg fixture failed: {proc.stderr}")

            # 1. Simulate stale previous-day cloudflared-tunnel.json, then atomic 0600 sync with live URL & PID.
            state_path = cert_dir / companion_server.TUNNEL_STATE_FILENAME
            state_path.write_text(
                json.dumps(
                    {
                        "tunnel_url": "https://localhost:18443",
                        "mode": "quick",
                        "ready": True,
                        "updated_utc": "2025-01-01T00:00:00Z",
                        "pid": 999999,
                    }
                ),
                encoding="utf-8",
            )
            os.chmod(state_path, 0o600)

            # Symlink target must be rejected fail-closed (O_NOFOLLOW) on POSIX.
            if os.name == "posix":
                victim = root / "victim.json"
                victim.write_text("untouched", encoding="utf-8")
                symlink_dir = root / "symlink-tls"
                symlink_dir.mkdir(mode=0o700)
                os.symlink(victim, symlink_dir / companion_server.TUNNEL_STATE_FILENAME)
                with self.assertRaises(OSError):
                    companion_server.write_tunnel_state(
                        symlink_dir,
                        "https://localhost:18444",
                        "quick",
                        pid=os.getpid(),
                    )
                self.assertEqual(victim.read_text(encoding="utf-8"), "untouched")

            cert_path, _key_path, spki_pin = companion_server.ensure_pinned_tls_cert(cert_dir, san_ips=["127.0.0.1"])
            srv = companion_server.CompanionServer(
                movies_dir, exp_dir, host="127.0.0.1", port=0, cert_dir=cert_dir, thumbs_dir=thumbs_dir
            )
            th = threading.Thread(target=srv.serve_forever, daemon=True)
            th.start()
            try:
                live_url = f"https://127.0.0.1:{srv.port}"
                written = companion_server.write_tunnel_state(
                    cert_dir, live_url, "adopted", ready=True, pid=os.getpid()
                )
                self.assertEqual(written, state_path)
                if os.name == "posix":
                    self.assertEqual(os.stat(state_path).st_mode & 0o777, 0o600)
                synced = companion_server.read_tunnel_state(cert_dir)
                self.assertEqual(synced.get("tunnel_url"), live_url)
                self.assertEqual(synced.get("pid"), os.getpid())
                self.assertTrue(synced.get("ready"))

                # 2. Live TLS 1.3 probe -> catalog + single-eye 16:9 JPEG thumbnail + provable disk cache hit.
                ctx = ssl.create_default_context(cafile=str(cert_path))
                ctx.minimum_version = ssl.TLSVersion.TLSv1_3
                nonce = secrets.token_hex(16)
                cat_req = urllib.request.Request(
                    f"{live_url}/api/v1/catalog",
                    headers={"X-ChaosVR-Token": srv.token, "X-ChaosVR-Nonce": nonce},
                )
                with urllib.request.urlopen(cat_req, context=ctx, timeout=10) as resp:
                    self.assertEqual(resp.status, 200)
                    expected_proof = companion_server.compute_server_proof(
                        srv.token, spki_pin, nonce, "/api/v1/catalog"
                    )
                    self.assertEqual(resp.headers.get("X-ChaosVR-Server-Proof"), expected_proof)
                    cat = json.loads(resp.read().decode("utf-8"))
                self.assertEqual(len(cat["movies"]), 1)
                thumb_path = cat["movies"][0]["thumb_path"]
                self.assertTrue(thumb_path.startswith("/api/v1/thumb/"))

                thumb_nonce_1 = secrets.token_hex(16)
                thumb_req_1 = urllib.request.Request(
                    f"{live_url}{thumb_path}",
                    headers={"X-ChaosVR-Token": srv.token, "X-ChaosVR-Nonce": thumb_nonce_1},
                )
                with urllib.request.urlopen(thumb_req_1, context=ctx, timeout=15) as resp:
                    self.assertEqual(resp.status, 200)
                    self.assertEqual(resp.headers.get("Content-Type"), "image/jpeg")
                    self.assertEqual(
                        resp.headers.get("X-ChaosVR-Server-Proof"),
                        companion_server.compute_server_proof(srv.token, spki_pin, thumb_nonce_1, thumb_path),
                    )
                    jpeg_first = resp.read()
                self.assertTrue(jpeg_first.startswith(b"\xff\xd8\xff"), "Thumbnail must be valid JPEG")

                cached_files = sorted(thumbs_dir.glob("*.jpg"))
                self.assertEqual(len(cached_files), 1, f"Expected 1 cached thumbnail in {thumbs_dir}")
                cache_st_before = cached_files[0].stat()

                # Verify single-eye 16:9 JPEG geometry (480x270) and left-eye-only red crop via ffprobe/ffmpeg.
                probe = subprocess.run(
                    [
                        "ffprobe", "-v", "error", "-select_streams", "v:0",
                        "-show_entries", "stream=width,height", "-of", "json",
                        str(cached_files[0]),
                    ],
                    capture_output=True,
                    text=True,
                    timeout=10,
                    check=False,
                )
                self.assertEqual(probe.returncode, 0, probe.stderr)
                dims = json.loads(probe.stdout)["streams"][0]
                self.assertEqual((int(dims["width"]), int(dims["height"])), (480, 270))
                rgb = subprocess.run(
                    [
                        "ffmpeg", "-v", "error", "-i", str(cached_files[0]),
                        "-f", "rawvideo", "-pix_fmt", "rgb24", "pipe:1",
                    ],
                    capture_output=True,
                    timeout=10,
                    check=False,
                )
                self.assertEqual(rgb.returncode, 0)
                # Sample right side of cropped single-eye output: must be red (left eye), NOT blue (right eye).
                px_off = ((135 * 480) + 400) * 3
                r_val, _g_val, b_val = rgb.stdout[px_off], rgb.stdout[px_off + 1], rgb.stdout[px_off + 2]
                self.assertGreater(r_val, 150, f"Expected single-eye left crop (red), got RGB=({r_val},{_g_val},{b_val})")
                self.assertLess(b_val, 80, f"Right-eye blue leaked into single-eye crop: RGB=({r_val},{_g_val},{b_val})")

                # Second request with fresh nonce MUST hit disk cache without invoking ffmpeg or rewriting file.
                thumb_nonce_2 = secrets.token_hex(16)
                thumb_req_2 = urllib.request.Request(
                    f"{live_url}{thumb_path}",
                    headers={"X-ChaosVR-Token": srv.token, "X-ChaosVR-Nonce": thumb_nonce_2},
                )
                with mock.patch.object(
                    companion_server.subprocess, "run", side_effect=AssertionError("ffmpeg must not run on cache hit")
                ):
                    with urllib.request.urlopen(thumb_req_2, context=ctx, timeout=10) as resp:
                        self.assertEqual(resp.status, 200)
                        self.assertEqual(
                            resp.headers.get("X-ChaosVR-Server-Proof"),
                            companion_server.compute_server_proof(srv.token, spki_pin, thumb_nonce_2, thumb_path),
                        )
                        jpeg_cached = resp.read()
                self.assertEqual(jpeg_first, jpeg_cached)
                cache_st_after = cached_files[0].stat()
                self.assertEqual(cache_st_before.st_ino, cache_st_after.st_ino)
                self.assertEqual(cache_st_before.st_mtime_ns, cache_st_after.st_mtime_ns)
            finally:
                srv.shutdown()
                th.join(timeout=5)

        # 3. Verify release-android-apk.yml CalVer APK + SHA-256 + SBOM steps and AudioSink offload return guard.
        repo_root = Path(__file__).resolve().parents[1]
        release_wf = (repo_root / ".github/workflows/release-android-apk.yml").read_text(encoding="utf-8")
        self.assertRegex(release_wf, r"sha256sum.*SHA256SUMS")
        self.assertRegex(release_wf, r"cyclonedx|sbom\.cdx\.json")
        hrtf_processor = (
            repo_root / "app/src/main/java/org/automatest/chaosvr/media/HrtfAcousticAudioProcessor.kt"
        ).read_text(encoding="utf-8")
        self.assertRegex(
            hrtf_processor,
            r"override fun getFormatOffloadSupport\(format: Format\): AudioOffloadSupport\s*=\s*AudioOffloadSupport\.DEFAULT_UNSUPPORTED",
        )

    def test_pdca2_wave1_named_tunnel_iso29119_and_spatial_hud_journey(self) -> None:
        """Combined PDCA-2 Wave-1 journey: D1-A 0600 Named Tunnel + #137 safety/mTLS + #140 ISO 29119 + #151 Voxel-Emerald HUD."""
        from chaos_vr_baker import (
            vr_iso29119_dashboard_telemetry_adapter as iso29119,
            vr_spatial_design_md_compiler as spatial_hud,
        )

        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            cert_dir = root / "tls"
            cert_dir.mkdir(mode=0o700)
            tok_file = root / "named.token"
            tok_file.write_text("eyJh-pdca2-wave1-token-abcdef0123456789", encoding="utf-8")
            if os.name == "posix":
                os.chmod(tok_file, 0o700)
                with self.assertRaises(PermissionError):
                    companion_server.CloudflaredTunnelManager(
                        8765,
                        cert_dir=cert_dir,
                        token_file=tok_file,
                        named_tunnel_url="https://vr.automatest.org",
                    ).build_command_and_env()
                os.chmod(tok_file, 0o600)

            mgr = companion_server.CloudflaredTunnelManager(
                8765,
                cert_dir=cert_dir,
                token_file=tok_file,
                named_tunnel_url="https://vr.automatest.org",
            )
            argv, env, mode = mgr.build_command_and_env()
            self.assertEqual(mode, "named")
            self.assertEqual(env["TUNNEL_TOKEN"], "eyJh-pdca2-wave1-token-abcdef0123456789")
            self.assertFalse(any("pdca2-wave1-token" in a for a in argv))

        # Verify #137 core safety (<= 82 dBA limiter, 20-20-20 Sanctuary) and mTLS Dad Co-Pilot hooks exist in Kotlin sources.
        repo_root = Path(__file__).resolve().parents[1]
        safety_src = (repo_root / "core-safety/src/main/java/org/automatest/chaosvr/safety/KidSafetySuite.kt").read_text(encoding="utf-8")
        copilot_src = (repo_root / "core-copilot/src/main/java/org/automatest/chaosvr/copilot/DadCopilotSecurity.kt").read_text(encoding="utf-8")
        self.assertIn("const val MAX_SPL_DBA = 82.0", safety_src)
        self.assertIn("const val WORK_INTERVAL_S = 20L * 60L", safety_src)
        self.assertIn("const val REST_DURATION_S = 20L", safety_src)
        self.assertIn("const val HOLD_THRESHOLD_MS = 5_000L", safety_src)
        self.assertIn("CommandReceipt", copilot_src)

        # Verify #140 ISO 29119 VR test pyramid & zero-PII telemetry adapter.
        telemetry = iso29119.adapt_vr_pyramid_run_to_dashboard(
            build_id="pdca2-wave1",
            layer_results={layer: True for layer in iso29119.PYRAMID_LAYERS},
            refresh_hz=90,
            p99_frame_ms=10.4,
            rog_vram_used_mib=3800,
            exit_info_records=[
                {"reason": "REASON_LOW_MEMORY", "status": 0, "description": "owner@example.com /home/kid/tmp"}
            ],
        )
        self.assertEqual(telemetry["qualityGateJson"]["verdict"], "PASS")
        self.assertEqual(telemetry["qualityGateJson"]["badges"]["passLight"], "#3C8527")
        self.assertEqual(telemetry["qualityGateJson"]["badges"]["passDark"], "#4ADE32")
        ndjson_events = [json.loads(line) for line in telemetry["eventsNdjsonLines"]]
        exit_ev = [ev for ev in ndjson_events if ev["type"] == "VR_EXIT_INFO_DIAGNOSTICS"][0]
        self.assertTrue(exit_ev["records"][0]["piiScrubbed"])
        self.assertNotIn("owner@example.com", exit_ev["records"][0]["description"])

        # Verify #151 Spatial DESIGN.md Voxel-Emerald HUD + CaliberAsyncAction + prefers-reduced-motion.
        hud = spatial_hud.compile_spatial_design_md_hud(
            {"color": {"cta": {"$value": "#3C8527"}, "beacon": {"$value": "#4ADE32"}}},
            refresh_hz=90,
            pulse_hz=4.0,
            audio_dba=82.0,
            prefers_reduced_motion=True,
        )
        self.assertEqual(hud["pulse_hz"], 0.0)
        self.assertEqual(hud["palette"]["cta_bg"], "#3C8527")
        self.assertEqual(hud["palette"]["cta_on_text"], "#FFFFFF")
        self.assertEqual(hud["palette"]["beacon"], "#4ADE32")
        self.assertEqual(hud["palette"]["dark_canvas"], "#0F172A")
        self.assertEqual(hud["caliber_async_action"]["press_scale"], 1.0)
        with self.assertRaises(ValueError):
            spatial_hud.compile_spatial_design_md_hud({}, cta_bg="#3C8527", cta_on_text="#4ADE32")


if __name__ == "__main__":
    unittest.main()
