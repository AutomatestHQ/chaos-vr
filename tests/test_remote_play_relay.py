# SPDX-License-Identifier: MIT
"""Unit tests for ROG Companion Remote Play 4K/3D/7.1 authenticated relay & SPDX depth guard."""
from __future__ import annotations

import struct
import sys
import unittest
from pathlib import Path
from unittest import mock

ROOT = Path(__file__).resolve().parents[1]
if str(ROOT / "tools" / "rog-baker") not in sys.path:
  sys.path.insert(0, str(ROOT / "tools" / "rog-baker"))

from chaos_vr_baker.remote_play_relay import (  # noqa: E402
  SPDX_FIREWALL_POLICY,
  AnnexBFrameAssembler,
  RelayFramePacket,
  RemotePlayBridgeSession,
  build_remote_play_audio_ffmpeg_argv,
  build_remote_play_ffmpeg_argv,
  detect_capture_sources,
  pack_authenticated_relay_frame,
  plan_rog_companion_depth_relay,
  synthesize_test_frame,
  unpack_authenticated_relay_frame,
  validate_cleanroom_depth_model,
  validate_gamepad_input,
)

class RemotePlayRelayTests(unittest.TestCase):
  def test_pack_and_unpack_authenticated_71_depth_frame(self) -> None:
    tok = "owner-paired-secret-token-0123456789"
    pkt = RelayFramePacket(42, 700, 1920, 1080, 8, b"\x00\x00\x00\x01hevc", b"\x00" * 1024, b"\x80" * 256)
    wire = pack_authenticated_relay_frame(pkt, tok)
    self.assertEqual(unpack_authenticated_relay_frame(wire, tok), pkt)
    with self.assertRaises(PermissionError):
      unpack_authenticated_relay_frame(wire, "wrong-paired-secret-token-0123456789")
    bad = bytearray(wire); bad[-1] ^= 0xFF
    with self.assertRaises(PermissionError):
      unpack_authenticated_relay_frame(bytes(bad), tok)
    with self.assertRaises(ValueError):
      unpack_authenticated_relay_frame(wire, "short")
    with self.assertRaises(ValueError):
      unpack_authenticated_relay_frame(b"BAD!", tok)
    unaligned = RelayFramePacket(1, 0, 1920, 1080, 8, b"", b"\x00" * 5, b"")
    with self.assertRaises(ValueError):
      pack_authenticated_relay_frame(unaligned, tok)
    unaligned_zero_ch = RelayFramePacket(1, 0, 1920, 1080, 0, b"", b"\x00" * 32, b"")
    with self.assertRaises(ValueError):
      pack_authenticated_relay_frame(unaligned_zero_ch, tok)

  def test_cleanroom_depth_model_spdx_guard_blocks_non_commercial_weights(self) -> None:
    validate_cleanroom_depth_model("depth-anything-v2-small-w8a16", "Apache-2.0")
    validate_cleanroom_depth_model("midas-v21-small-256", "MIT")
    for bid, blic in (("depth-anything-v2-large-fp16", "CC-BY-NC-4.0"), ("depth-anything-v2-base-fp16", "Apache-2.0")):
      with self.assertRaises(ValueError):
        validate_cleanroom_depth_model(bid, blic)

  def test_rog_companion_depth_relay_plan_sets_prefer_gpusched_false(self) -> None:
    plan = plan_rog_companion_depth_relay(allow_cpu_test=True)
    self.assertTrue(plan["ok"])
    self.assertFalse(plan["prefer_gpusched"])

  def test_detect_capture_sources_and_lgpl_ffmpeg_argv(self) -> None:
    sources = detect_capture_sources()
    self.assertIn("v4l2_devices", sources)
    self.assertEqual(sources["spdx_firewall"], SPDX_FIREWALL_POLICY)

    uvc_argv = build_remote_play_ffmpeg_argv(
      "hdmi_uvc",
      codec="h264_nvenc",
      width=1920,
      height=1080,
      fps=60,
      audio_channels=2,
      video_device="/dev/video0",
    )
    self.assertIn("v4l2", uvc_argv)
    self.assertIn("h264_nvenc", uvc_argv)
    self.assertIn("-zerolatency", uvc_argv)
    self.assertIn("ull", uvc_argv)
    self.assertIn("p1", uvc_argv)
    self.assertIn("30", uvc_argv)

    with mock.patch.dict("os.environ", {"DISPLAY": ":1.0"}, clear=False):
      win_argv = build_remote_play_ffmpeg_argv("window", codec="hevc_nvenc", audio_channels=8)
    self.assertIn("x11grab", win_argv)
    self.assertIn("hevc_nvenc", win_argv)
    self.assertIn("-an", win_argv)
    self.assertNotIn("pulse", win_argv)

    audio_argv = build_remote_play_audio_ffmpeg_argv(audio_channels=8, audio_source="default")
    self.assertIn("pulse", audio_argv)
    self.assertIn("pcm_f32le", audio_argv)
    self.assertIn("f32le", audio_argv)
    self.assertIn("48000", audio_argv)
    with self.assertRaises(ValueError):
      build_remote_play_audio_ffmpeg_argv(audio_channels=0)
    with self.assertRaises(ValueError):
      build_remote_play_audio_ffmpeg_argv(audio_source="--bad")

    with self.assertRaises(ValueError):
      build_remote_play_ffmpeg_argv("hdmi_uvc", video_device="/etc/passwd")
    with self.assertRaises(ValueError):
      build_remote_play_ffmpeg_argv("window", x11_display=":0;rm -rf /")
    with self.assertRaises(ValueError):
      build_remote_play_ffmpeg_argv("synthetic_test")

  def test_synthesize_gamepad_validation_and_bridge_session(self) -> None:
    idr = synthesize_test_frame(0, width=1280, height=720, fps=60, audio_channels=8, include_depth=True)
    self.assertTrue(idr.video_payload.startswith(b"\x00\x00\x00\x01\x67"))
    self.assertEqual(len(idr.audio_pcm_f32le) % (8 * 4), 0)
    self.assertGreater(len(idr.depth_u8_payload), 0)

    pframe = synthesize_test_frame(1, audio_channels=2, include_depth=False)
    self.assertTrue(pframe.video_payload.startswith(b"\x00\x00\x00\x01\x41"))
    self.assertEqual(pframe.depth_u8_payload, b"")

    valid_in = validate_gamepad_input({
      "vid": 0x054C,
      "pid": 0x0CE6,
      "buttons": 3,
      "hat": -1,
      "axes": {"lx": -1.0, "rx": 1.0},
      "triggers": {"l2": 0.0, "r2": 1.0},
    })
    self.assertEqual(valid_in["vid"], 0x054C)
    for bad in (
      "not-a-dict",
      {"vid": True},
      {"vid": 70000},
      {"hat": 99},
      {"axes": {"lx": float("nan")}},
      {"axes": {"lx": 1.2}},
      {"triggers": {"r2": -0.1}},
      {"axes": {"bad key!": 0.0}},
    ):
      with self.assertRaises(ValueError):
        validate_gamepad_input(bad)

    tok = "bridge-test-secret-token-0123456789"
    session = RemotePlayBridgeSession()
    with self.assertRaises(ValueError):
      session.start(
        capture_mode="synthetic_test",
        depth_enabled=False,
        depth_model_id="depth-anything-v2-large-fp16",
        depth_spdx_license="CC-BY-NC-4.0",
      )
    st = session.start(capture_mode="synthetic_test", codec="hevc_nvenc", audio_channels=8, depth_enabled=True)
    self.assertTrue(st["active"])
    frames = list(session.iter_authenticated_frames(tok, max_frames=10))
    self.assertEqual(len(frames), 10)
    for idx, framed in enumerate(frames):
      (plen,) = struct.unpack_from("!I", framed, 0)
      pkt = unpack_authenticated_relay_frame(framed[4 : 4 + plen], tok)
      self.assertEqual(pkt.sequence, idx)
    rec = session.accept_gamepad_input({"vid": 0x045E, "pid": 0x028E, "buttons": 1})
    self.assertTrue(rec["accepted"])
    self.assertEqual(len(session.drain_inputs()), 1)
    self.assertEqual(len(session.drain_inputs()), 0)
    stopped = session.stop()
    self.assertFalse(stopped["active"])
    self.assertEqual(stopped["frames_sent"], 10)
    self.assertEqual(stopped["clients_connected"], 0)

  def test_annexb_assembler_flat_input_projection_meta_and_multiprocs(self) -> None:
    # 1. H.264 Annex-B splits cleanly across arbitrary chunk boundaries, keeping SPS+PPS+IDR together.
    sps = b"\x00\x00\x00\x01\x67\x42\x00\x1f"
    pps = b"\x00\x00\x01\x68\xce\x3c"
    idr = b"\x00\x00\x00\x01\x65\x88\x84\x01"
    p1 = b"\x00\x00\x00\x01\x41\x9a\x02"
    p2 = b"\x00\x00\x01\x41\x9a\x03"
    stream = sps + pps + idr + p1 + p2
    asm = AnnexBFrameAssembler(codec="h264_nvenc")
    aus = []
    for i in range(0, len(stream), 5):
      aus.extend(asm.feed(stream[i : i + 5]))
    aus.extend(asm.flush())
    self.assertEqual(aus, [sps + pps + idr, p1, p2])

    # HEVC VPS/SPS/PPS stay attached to IDR slice.
    vps = b"\x00\x00\x00\x01\x40\x01\x0c"
    hsps = b"\x00\x00\x00\x01\x42\x01\x01"
    hpps = b"\x00\x00\x00\x01\x44\x01\xc0"
    hidr = b"\x00\x00\x00\x01\x26\x01\xaf"
    hp = b"\x00\x00\x00\x01\x02\x01\xd0"
    hasm = AnnexBFrameAssembler(codec="hevc_nvenc")
    haus = hasm.feed(vps + hsps + hpps + hidr + hp) + hasm.flush()
    self.assertEqual(haus, [vps + hsps + hpps + hidr, hp])

    # Overflow protection.
    small_asm = AnnexBFrameAssembler(codec="h264_nvenc", max_buf_bytes=1024)
    with self.assertRaises(ValueError):
      small_asm.feed(b"\x00" * 2048)

    # 2. Flat + nested Android gamepad input fields preserved without dropping data.
    flat = validate_gamepad_input({
      "device_vid": 0x054C,
      "device_pid": 0x0CE6,
      "ts_ms": 12345,
      "buttons": 7,
      "lx": -0.5,
      "ly": 0.25,
      "rx": 0.75,
      "ry": -1.0,
      "l2": 0.2,
      "r2": 0.9,
      "dx": -1.0,
      "dy": 1.0,
    })
    self.assertEqual(flat["vid"], 0x054C)
    self.assertEqual(flat["pid"], 0x0CE6)
    self.assertEqual(flat["timestamp_ms"], 12345)
    self.assertEqual(flat["sticks"], {"lx": -0.5, "ly": 0.25, "rx": 0.75, "ry": -1.0})
    self.assertEqual(flat["triggers"], {"l2": 0.2, "r2": 0.9})
    self.assertEqual(flat["hat"], {"dx": -1.0, "dy": 1.0})

    nested_hat = validate_gamepad_input({"hat": {"dx": 0.0, "dy": -1.0}, "sticks": {"lx": 0.1}, "ry": 0.2})
    self.assertEqual(nested_hat["hat"], {"dx": 0.0, "dy": -1.0})
    self.assertEqual(nested_hat["sticks"], {"lx": 0.1, "ry": 0.2})

    # 3. Android projection metadata + surround71 mapping in start().
    s = RemotePlayBridgeSession()
    st = s.start(
      target="ps5",
      mode="synthetic_test",
      upscale="sgsr",
      surround71=True,
      panini_d=0.65,
      fov_deg=150.0,
      parallax_deg=1.5,
    )
    self.assertEqual(st["capture_mode"], "synthetic_test")
    self.assertEqual(st["audio_channels"], 8)
    self.assertEqual(st["projection"]["target"], "ps5")
    self.assertEqual(st["projection"]["upscale"], "sgsr")
    self.assertEqual(st["projection"]["panini_d"], 0.65)
    self.assertEqual(st["projection"]["fov_deg"], 150.0)
    self.assertEqual(st["projection"]["parallax_deg"], 1.5)
    st_max_fov = s.start(fov_deg=180.0)
    self.assertEqual(st_max_fov["projection"]["fov_deg"], 180.0)
    with self.assertRaises(ValueError):
      s.start(fov_deg=180.5)
    st2 = s.start(surround71=False)
    self.assertEqual(st2["audio_channels"], 2)

    # 4. Multi-client active process tracking: start() and stop() terminate ALL tracked procs.
    p_a = mock.Mock()
    p_a.poll.return_value = None
    p_a.stdout = mock.Mock()
    p_b = mock.Mock()
    p_b.poll.return_value = None
    p_b.stdout = mock.Mock()
    with s._lock:
      s._active_procs.update({p_a, p_b})
    s.start(capture_mode="synthetic_test")
    p_a.terminate.assert_called_once()
    p_b.terminate.assert_called_once()
    p_c = mock.Mock()
    p_c.poll.return_value = None
    p_c.stdout = mock.Mock()
    with s._lock:
      s._active_procs.add(p_c)
    s.stop()
    p_c.terminate.assert_called_once()

  def test_kotlin_start_payload_and_status_and_prefixed_depth_contract(self) -> None:
    """Cross-language contract test: exact Kotlin RemotePlayApiClient.startSession() JSON -> Python start()/status()."""
    kotlin_payload = {
      "capture_mode": "synthetic_test",
      "codec": "h264_nvenc",
      "width": 1920,
      "height": 1080,
      "fps": 60,
      "audio_channels": 8,
      "depth_enabled": True,
      "depth_model_id": "depth-anything-v2-small-fp16",
      "depth_spdx_license": "Apache-2.0",
      "target": "psplay.grill.com",
      "mode": "VR_180_PANINI_DOME",
      "upscale": "ULTRA_4K_SGSR_CAS",
      "surround71": True,
      "panini_d": 0.85,
      "fov_deg": 150.0,
      "parallax_deg": 1.0,
    }
    session = RemotePlayBridgeSession()
    st = session.start(**kotlin_payload)
    self.assertTrue(st["available"])
    self.assertTrue(st["ready"])
    self.assertTrue(st["active"])
    self.assertEqual(st["codec"], "h264_nvenc")
    self.assertEqual(st["target_app"], "psplay.grill.com")
    self.assertEqual(st["projection"]["mode"], "VR_180_PANINI_DOME")
    self.assertEqual(st["projection"]["upscale"], "ULTRA_4K_SGSR_CAS")
    self.assertEqual(st["rtt_ms"], 0)

    # Alias normalization ("h264" -> "h264_nvenc", "hevc" -> "hevc_nvenc")
    st_alias = session.start(capture_mode="synthetic_test", codec="h264")
    self.assertEqual(st_alias["codec"], "h264_nvenc")
    st_hevc = session.start(capture_mode="synthetic_test", codec="hevc")
    self.assertEqual(st_hevc["codec"], "hevc_nvenc")

    # Synthetic depth payload carries explicit 4-byte !HH dimensions matching Kotlin resolveDepthDimensions.
    pkt = synthesize_test_frame(0, width=1280, height=720, include_depth=True)
    dw, dh = struct.unpack_from("!HH", pkt.depth_u8_payload, 0)
    self.assertEqual((dw, dh), (64, 36))
    self.assertEqual(len(pkt.depth_u8_payload), 4 + dw * dh)
    self.assertFalse(st["live_audio_capture"])

    # Live ffmpeg stdout streaming uses read1() for low-latency P-frame delivery (never blocks for 64KB fill).
    live_session = RemotePlayBridgeSession()
    live_session.start(capture_mode="hdmi_uvc", source_label="/dev/video0", codec="h264_nvenc")
    fake_proc = mock.Mock()
    fake_proc.poll.return_value = 0
    chunks = [b"\x00\x00\x00\x01\x67\x42\x00\x1f\x00\x00\x00\x01\x65\x88\x84\x01", b""]
    fake_proc.stdout = mock.Mock()
    fake_proc.stdout.read1.side_effect = chunks
    fake_proc.stdout.read.side_effect = AssertionError("must prefer read1() over blocking read()")
    with mock.patch("chaos_vr_baker.remote_play_relay.shutil.which", return_value="/usr/bin/ffmpeg"), \
         mock.patch("chaos_vr_baker.remote_play_relay.subprocess.Popen", return_value=fake_proc):
      out = list(live_session.iter_authenticated_frames("bridge-test-secret-token-0123456789", max_frames=2))
    self.assertEqual(len(out), 1)
    self.assertGreaterEqual(fake_proc.stdout.read1.call_count, 1)

if __name__ == "__main__":
  unittest.main()
