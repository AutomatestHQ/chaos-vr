# SPDX-License-Identifier: MIT
'''Owner-authenticated ROG Companion Remote Play 1080p60/4K + 7.1 PCM + Apache-2.0 Depth relay.'''
from __future__ import annotations

import hashlib
import hmac
import math
import os
import re
import shutil
import struct
import subprocess
import threading
from collections import deque
from dataclasses import dataclass
from pathlib import Path
from typing import Iterator

from .thermal_guard import check_rog_guards

CVRP_MAGIC, CVRP_VERSION = b"CVRP", 1
HEADER_STRUCT = struct.Struct("!4sBBHIIHH32s")
FLAG_HAS_VIDEO, FLAG_HAS_AUDIO_71, FLAG_HAS_DEPTH_MAP = 1, 2, 4
ALLOWED_DEPTH_MODELS = {
  "depth-anything-v2-small-w8a16": "Apache-2.0",
  "depth-anything-v2-small-fp16": "Apache-2.0",
  "midas-v21-small-256": "MIT",
}
CAPTURE_MODES: tuple[str, ...] = ("auto", "hdmi_uvc", "window", "synthetic_test")
ALLOWED_VIDEO_CODECS: tuple[str, ...] = ("h264_nvenc", "hevc_nvenc")
ALLOWED_AUDIO_CHANNELS: tuple[int, ...] = (0, 2, 6, 8)
SPDX_FIREWALL_POLICY = "MIT-clean-room-external-capture-only"
MAX_INPUT_PAYLOAD_BYTES = 4096
MAX_STREAM_FRAMES = 600
MAX_CVRP_PACKET_BYTES = 64 * 1024 * 1024
MAX_ANNEXB_BUF_BYTES = 8 * 1024 * 1024

_V4L2_DEVICE_RE = re.compile(r"^/dev/video[0-9]+$")
_DISPLAY_SPEC_RE = re.compile(r"^:[0-9]+(?:\.[0-9]+)?$")
_AXIS_KEY_RE = re.compile(r"^[a-zA-Z0-9_]{1,24}$")
_META_STR_RE = re.compile(r"^[A-Za-z0-9._:/ -]{0,64}$")
_SYNTH_DEPTH_W, _SYNTH_DEPTH_H = 64, 36
_SYNTH_SPS_NALU = b"\x00\x00\x00\x01\x67\x42\xc0\x1f\xda\x01\x40\x16\xec\x04\x40"
_SYNTH_PPS_NALU = b"\x00\x00\x00\x01\x68\xce\x3c\x80"
_H264_NON_VCL_TYPES = frozenset({6, 7, 8, 9})
_HEVC_NON_VCL_TYPES = frozenset({32, 33, 34, 35, 39})


def validate_cleanroom_depth_model(model_id: str, spdx_license: str) -> None:
  cid = (model_id or "").strip().lower()
  if any(b in cid for b in ("base", "large", "giant")) or ALLOWED_DEPTH_MODELS.get(cid) != (spdx_license or "").strip():
    raise ValueError(f"Unapproved depth model/license: {model_id!r} ({spdx_license!r})")


@dataclass(frozen=True)
class RelayFramePacket:
  sequence: int
  pts_ms: int
  width: int
  height: int
  audio_channels: int
  video_payload: bytes = b""
  audio_pcm_f32le: bytes = b""
  depth_u8_payload: bytes = b""


def pack_authenticated_relay_frame(pkt: RelayFramePacket, token: str) -> bytes:
  if not token or len(token.strip()) < 16 or pkt.audio_channels not in ALLOWED_AUDIO_CHANNELS:
    raise ValueError("Invalid session token or audio channel count")
  if pkt.audio_pcm_f32le and (pkt.audio_channels == 0 or len(pkt.audio_pcm_f32le) % (pkt.audio_channels * 4) != 0):
    raise ValueError("CVRP audio PCM length not aligned to channels*4")
  total_len = HEADER_STRUCT.size + 12 + len(pkt.video_payload) + len(pkt.audio_pcm_f32le) + len(pkt.depth_u8_payload)
  if total_len > MAX_CVRP_PACKET_BYTES:
    raise ValueError("CVRP packet exceeds size cap")
  fl = (FLAG_HAS_VIDEO if pkt.video_payload else 0) | (FLAG_HAS_AUDIO_71 if pkt.audio_pcm_f32le else 0) | (FLAG_HAS_DEPTH_MAP if pkt.depth_u8_payload else 0)
  body = struct.pack("!III", len(pkt.video_payload), len(pkt.audio_pcm_f32le), len(pkt.depth_u8_payload)) + pkt.video_payload + pkt.audio_pcm_f32le + pkt.depth_u8_payload
  pre = struct.pack("!4sBBHIIHH", CVRP_MAGIC, CVRP_VERSION, fl, pkt.audio_channels, pkt.sequence & 0xFFFFFFFF, pkt.pts_ms & 0xFFFFFFFF, pkt.width, pkt.height)
  mac = hmac.new(token.encode("utf-8"), pre + body, hashlib.sha256).digest()
  return HEADER_STRUCT.pack(CVRP_MAGIC, CVRP_VERSION, fl, pkt.audio_channels, pkt.sequence & 0xFFFFFFFF, pkt.pts_ms & 0xFFFFFFFF, pkt.width, pkt.height, mac) + body


def unpack_authenticated_relay_frame(raw: bytes, token: str) -> RelayFramePacket:
  if not token or len(token.strip()) < 16:
    raise ValueError("Invalid session token")
  if len(raw) < HEADER_STRUCT.size + 12 or len(raw) > MAX_CVRP_PACKET_BYTES:
    raise ValueError("Invalid CVRP packet size")
  magic, ver, fl, ch, seq, pts, w, h, mac = HEADER_STRUCT.unpack(raw[:HEADER_STRUCT.size])
  if magic != CVRP_MAGIC or ver != CVRP_VERSION or ch not in ALLOWED_AUDIO_CHANNELS:
    raise ValueError("Invalid CVRP magic/version/channel count")
  body = memoryview(raw)[HEADER_STRUCT.size:]
  digest = hmac.new(token.encode("utf-8"), digestmod=hashlib.sha256)
  digest.update(memoryview(raw)[:HEADER_STRUCT.size - 32])
  digest.update(body)
  if not hmac.compare_digest(mac, digest.digest()):
    raise PermissionError("CVRP HMAC-SHA256 verification failed")
  vl, al, dl = struct.unpack("!III", body[:12])
  if 12 + vl + al + dl != len(body):
    raise ValueError("CVRP payload size mismatch")
  expected_fl = (FLAG_HAS_VIDEO if vl else 0) | (FLAG_HAS_AUDIO_71 if al else 0) | (FLAG_HAS_DEPTH_MAP if dl else 0)
  if fl != expected_fl:
    raise ValueError("CVRP header flags mismatch payload")
  if al and (ch == 0 or al % (ch * 4) != 0):
    raise ValueError("CVRP audio PCM length not aligned to channels*4")
  return RelayFramePacket(seq, pts, w, h, ch, body[12:12 + vl].tobytes(), body[12 + vl:12 + vl + al].tobytes(), body[12 + vl + al:].tobytes())


def plan_rog_companion_depth_relay(model_id: str = "depth-anything-v2-small-fp16", spdx_license: str = "Apache-2.0", *, allow_cpu_test: bool = False) -> dict[str, object]:
  validate_cleanroom_depth_model(model_id, spdx_license)
  ok, meta = check_rog_guards(allow_cpu_test=allow_cpu_test)
  return {"ok": ok, "model_id": model_id, "spdx_license": spdx_license, "prefer_gpusched": False, "target_fps": 30 if ok else 0, "guard": meta}


def detect_capture_sources() -> dict[str, object]:
  """Safely discover local V4L2 HDMI UVC devices and external OS window capture availability."""
  v4l2_devices: list[str] = []
  dev_dir = Path("/dev")
  try:
    if dev_dir.is_dir():
      for entry in sorted(dev_dir.glob("video*")):
        p_str = str(entry)
        if _V4L2_DEVICE_RE.fullmatch(p_str):
          v4l2_devices.append(p_str)
  except OSError:
    v4l2_devices = []

  has_wayland = bool(os.environ.get("WAYLAND_DISPLAY", "").strip())
  has_x11 = bool(os.environ.get("DISPLAY", "").strip())
  has_pipewire = bool(os.environ.get("PIPEWIRE_REMOTE", "").strip()) or (
    os.environ.get("XDG_SESSION_TYPE", "").strip().lower() == "wayland"
  )
  display_backend = "wayland-pipewire" if has_wayland else ("x11" if has_x11 else "headless")
  ffmpeg_bin = shutil.which("ffmpeg")
  return {
    "v4l2_devices": v4l2_devices,
    "hdmi_uvc_available": bool(v4l2_devices),
    "window_capture_available": bool(has_wayland or has_x11 or has_pipewire),
    "display_backend": display_backend,
    "ffmpeg_available": bool(ffmpeg_bin),
    "spdx_firewall": SPDX_FIREWALL_POLICY,
  }


def _validate_stream_params(
  capture_mode: str,
  codec: str,
  width: int,
  height: int,
  fps: int,
  audio_channels: int,
) -> tuple[str, str, int, int, int, int]:
  mode = (capture_mode or "").strip().lower()
  if mode not in CAPTURE_MODES:
    raise ValueError(f"Unsupported capture_mode: {capture_mode!r}")
  eff_codec = (codec or "").strip().lower()
  if eff_codec == "h264":
    eff_codec = "h264_nvenc"
  elif eff_codec == "hevc":
    eff_codec = "hevc_nvenc"
  if eff_codec not in ALLOWED_VIDEO_CODECS:
    raise ValueError(f"Unsupported codec: {codec!r}")
  for label, val, lo, hi in (
    ("width", width, 320, 3840),
    ("height", height, 240, 2160),
    ("fps", fps, 15, 120),
  ):
    if isinstance(val, bool) or not isinstance(val, int) or not (lo <= val <= hi):
      raise ValueError(f"Invalid {label}: {val!r} (expected int in {lo}..{hi})")
  if isinstance(audio_channels, bool) or not isinstance(audio_channels, int) or audio_channels not in ALLOWED_AUDIO_CHANNELS:
    raise ValueError(f"Unsupported audio_channels: {audio_channels!r}")
  return mode, eff_codec, width, height, fps, audio_channels


class AnnexBFrameAssembler:
  """Bounded Annex-B NAL splitter that keeps parameter sets attached to their VCL access unit."""

  def __init__(self, codec: str = "hevc_nvenc", max_buf_bytes: int = MAX_ANNEXB_BUF_BYTES) -> None:
    eff = (codec or "").strip().lower()
    if eff not in ALLOWED_VIDEO_CODECS and eff not in ("h264", "hevc"):
      raise ValueError(f"Unsupported Annex-B codec: {codec!r}")
    if isinstance(max_buf_bytes, bool) or not isinstance(max_buf_bytes, int) or max_buf_bytes < 1024:
      raise ValueError("max_buf_bytes must be an int >= 1024")
    self._is_hevc = eff.startswith("hevc")
    self._max_buf_bytes = max_buf_bytes
    self._buf = bytearray()
    self._pending_au = bytearray()
    self._pending_has_vcl = False

  @staticmethod
  def _find_start_codes(data: bytes | bytearray) -> list[tuple[int, int]]:
    hits: list[tuple[int, int]] = []
    i = 0
    n = len(data)
    while i <= n - 3:
      if data[i] == 0 and data[i + 1] == 0:
        if i <= n - 4 and data[i + 2] == 0 and data[i + 3] == 1:
          hits.append((i, 4))
          i += 4
          continue
        if data[i + 2] == 1:
          hits.append((i, 3))
          i += 3
          continue
      i += 1
    return hits

  def _is_vcl_nal(self, nalu: bytes, start_len: int) -> bool:
    if len(nalu) <= start_len:
      return False
    hdr = nalu[start_len]
    if self._is_hevc:
      nal_type = (hdr >> 1) & 0x3F
      return nal_type not in _HEVC_NON_VCL_TYPES
    nal_type = hdr & 0x1F
    return nal_type not in _H264_NON_VCL_TYPES

  def _push_nal(self, nalu: bytes, start_len: int, out: list[bytes]) -> None:
    if not nalu:
      return
    is_vcl = self._is_vcl_nal(nalu, start_len)
    if self._pending_has_vcl:
      # Any new NAL after a VCL slice starts the next access unit.
      out.append(bytes(self._pending_au))
      self._pending_au.clear()
      self._pending_has_vcl = False
    if len(self._pending_au) + len(nalu) > self._max_buf_bytes:
      self._pending_au.clear()
      self._pending_has_vcl = False
      raise ValueError("Annex-B access unit exceeded max_buf_bytes")
    self._pending_au.extend(nalu)
    if is_vcl:
      self._pending_has_vcl = True

  def feed(self, chunk: bytes) -> list[bytes]:
    if not chunk:
      return []
    if len(self._buf) + len(chunk) > self._max_buf_bytes:
      self._buf.clear()
      raise ValueError("Annex-B stream buffer exceeded max_buf_bytes")
    self._buf.extend(chunk)
    out: list[bytes] = []
    hits = self._find_start_codes(self._buf)
    if len(hits) < 2:
      return out
    for idx in range(len(hits) - 1):
      pos, sc_len = hits[idx]
      next_pos, _ = hits[idx + 1]
      nalu = bytes(self._buf[pos:next_pos])
      self._push_nal(nalu, sc_len, out)
    keep_from = hits[-1][0]
    del self._buf[:keep_from]
    return out

  def flush(self) -> list[bytes]:
    out: list[bytes] = []
    if self._buf:
      hits = self._find_start_codes(self._buf)
      if hits:
        for idx, (pos, sc_len) in enumerate(hits):
          end = hits[idx + 1][0] if idx + 1 < len(hits) else len(self._buf)
          self._push_nal(bytes(self._buf[pos:end]), sc_len, out)
      self._buf.clear()
    if self._pending_au:
      out.append(bytes(self._pending_au))
      self._pending_au.clear()
      self._pending_has_vcl = False
    return out


def build_remote_play_ffmpeg_argv(
  capture_mode: str,
  *,
  codec: str = "hevc_nvenc",
  width: int = 1920,
  height: int = 1080,
  fps: int = 60,
  audio_channels: int = 0,
  video_device: str = "/dev/video0",
  x11_display: str = "",
  ffmpeg_bin: str = "ffmpeg",
) -> list[str]:
  """Build a strictly LGPL-compliant low-latency video-only FFmpeg capture/NVENC argv."""
  mode, eff_codec, w, h, eff_fps, _ch = _validate_stream_params(
    capture_mode, codec, width, height, fps, audio_channels,
  )
  if mode == "synthetic_test":
    raise ValueError("synthetic_test does not invoke external FFmpeg capture")
  if mode == "auto":
    sources = detect_capture_sources()
    if sources["hdmi_uvc_available"]:
      mode = "hdmi_uvc"
      devs = sources["v4l2_devices"]
      if isinstance(devs, list) and devs:
        video_device = str(devs[0])
    elif sources["window_capture_available"]:
      mode = "window"
    else:
      raise RuntimeError("No HDMI UVC device or external desktop capture backend detected")

  argv = [
    ffmpeg_bin,
    "-hide_banner",
    "-loglevel", "error",
    "-fflags", "nobuffer",
    "-flags", "low_delay",
  ]
  if mode == "hdmi_uvc":
    dev = (video_device or "").strip()
    if not _V4L2_DEVICE_RE.fullmatch(dev):
      raise ValueError(f"Invalid V4L2 device path: {video_device!r}")
    argv += [
      "-f", "v4l2",
      "-framerate", str(eff_fps),
      "-video_size", f"{w}x{h}",
      "-i", dev,
    ]
  elif mode == "window":
    disp = (x11_display or os.environ.get("DISPLAY") or ":0.0").strip()
    if not _DISPLAY_SPEC_RE.fullmatch(disp):
      raise ValueError(f"Invalid X11 display spec: {disp!r}")
    argv += [
      "-f", "x11grab",
      "-framerate", str(eff_fps),
      "-video_size", f"{w}x{h}",
      "-i", disp,
    ]

  out_fmt = "h264" if eff_codec == "h264_nvenc" else "hevc"
  argv += [
    "-an",
    "-c:v", eff_codec,
    "-preset", "p1",
    "-tune", "ull",
    "-zerolatency", "1",
    "-g", "30",
    "-bf", "0",
    "-pix_fmt", "yuv420p",
    "-f", out_fmt,
    "pipe:1",
  ]
  return argv


def build_remote_play_audio_ffmpeg_argv(
  *,
  audio_channels: int = 8,
  audio_source: str = "default",
  sample_rate_hz: int = 48000,
  ffmpeg_bin: str = "ffmpeg",
) -> list[str]:
  """Build a dedicated LGPL FFmpeg argv capturing 48kHz f32le PCM from PulseAudio/PipeWire."""
  if isinstance(audio_channels, bool) or not isinstance(audio_channels, int) or audio_channels not in (2, 6, 8):
    raise ValueError(f"Unsupported audio_channels: {audio_channels!r}")
  if isinstance(sample_rate_hz, bool) or not isinstance(sample_rate_hz, int) or not (8000 <= sample_rate_hz <= 96000):
    raise ValueError(f"Invalid sample_rate_hz: {sample_rate_hz!r}")
  safe_audio = (audio_source or "default").strip()
  if any(ord(c) < 32 for c in safe_audio) or len(safe_audio) > 128 or safe_audio.startswith("-"):
    raise ValueError("Invalid audio_source identifier")
  return [
    ffmpeg_bin,
    "-hide_banner",
    "-loglevel", "error",
    "-fflags", "nobuffer",
    "-f", "pulse",
    "-ac", str(audio_channels),
    "-ar", str(sample_rate_hz),
    "-i", safe_audio,
    "-vn",
    "-c:a", "pcm_f32le",
    "-f", "f32le",
    "pipe:1",
  ]


def synthesize_test_frame(
  sequence: int,
  *,
  width: int = 1280,
  height: int = 720,
  fps: int = 60,
  audio_channels: int = 8,
  include_depth: bool = False,
) -> RelayFramePacket:
  """Generate deterministic Annex-B H.264 IDR/P-frame + 48kHz float32 PCM (+ optional depth) test packet."""
  seq = max(0, int(sequence))
  eff_fps = max(15, min(120, int(fps)))
  pts_ms = (seq * 1000) // eff_fps
  seq_tag = struct.pack(">I", seq)
  if seq % 30 == 0:
    video = _SYNTH_SPS_NALU + _SYNTH_PPS_NALU + b"\x00\x00\x00\x01\x65\x88\x84" + seq_tag + b"\x00" * 24
  else:
    video = b"\x00\x00\x00\x01\x41\x9a\x24" + seq_tag + b"\x00" * 16

  audio = b""
  if audio_channels > 0:
    if audio_channels not in ALLOWED_AUDIO_CHANNELS:
      raise ValueError(f"Unsupported audio_channels: {audio_channels!r}")
    samples = max(1, 48000 // eff_fps)
    buf = bytearray(samples * audio_channels * 4)
    phase_base = seq * samples
    omega = 2.0 * math.pi * 440.0 / 48000.0
    for s in range(samples):
      val = 0.05 * math.sin((phase_base + s) * omega)
      base_off = s * audio_channels * 4
      struct.pack_into("<f", buf, base_off, val)
      if audio_channels >= 2:
        struct.pack_into("<f", buf, base_off + 4, val)
    audio = bytes(buf)

  depth = b""
  if include_depth:
    shift = seq % 256
    raw_depth = bytes(((x * 4 + y * 2 + shift) & 0xFF) for y in range(_SYNTH_DEPTH_H) for x in range(_SYNTH_DEPTH_W))
    depth = struct.pack("!HH", _SYNTH_DEPTH_W, _SYNTH_DEPTH_H) + raw_depth

  return RelayFramePacket(
    sequence=seq,
    pts_ms=pts_ms,
    width=width,
    height=height,
    audio_channels=audio_channels,
    video_payload=video,
    audio_pcm_f32le=audio,
    depth_u8_payload=depth,
  )


def _validate_finite_range(val: object, lo: float, hi: float, label: str) -> float:
  if isinstance(val, bool) or not isinstance(val, (int, float)):
    raise ValueError(f"Invalid {label}: expected finite float in [{lo}, {hi}]")
  fval = float(val)
  if not math.isfinite(fval) or fval < lo or fval > hi:
    raise ValueError(f"Invalid {label}: value out of range [{lo}, {hi}]")
  return fval


def _validate_meta_str(val: object, label: str) -> str:
  if not isinstance(val, str) or not _META_STR_RE.fullmatch(val.strip()):
    raise ValueError(f"Invalid {label}")
  return val.strip()


def validate_gamepad_input(payload: object) -> dict[str, object]:
  """Validate nested or flat DualSense/XInput remote fallback input payload with strict bounds."""
  if not isinstance(payload, dict):
    raise ValueError("Input payload must be a JSON object")
  clean: dict[str, object] = {}

  # Accept both canonical vid/pid and Android client device_vid/device_pid.
  for canonical, alias in (("vid", "device_vid"), ("pid", "device_pid")):
    if canonical in payload:
      raw = payload[canonical]
    elif alias in payload:
      raw = payload[alias]
    else:
      continue
    if isinstance(raw, bool) or not isinstance(raw, int) or not (0 <= raw <= 0xFFFF):
      raise ValueError(f"Invalid {canonical}: expected int in 0..65535")
    clean[canonical] = raw

  if "buttons" in payload:
    raw = payload["buttons"]
    if isinstance(raw, bool) or not isinstance(raw, int) or not (0 <= raw <= 0xFFFFFFFF):
      raise ValueError("Invalid buttons: expected uint32 int")
    clean["buttons"] = raw

  # Accept both canonical timestamp_ms and Android client ts_ms.
  if "timestamp_ms" in payload:
    raw_ts = payload["timestamp_ms"]
  elif "ts_ms" in payload:
    raw_ts = payload["ts_ms"]
  else:
    raw_ts = None
  if raw_ts is not None:
    if isinstance(raw_ts, bool) or not isinstance(raw_ts, int) or raw_ts < 0:
      raise ValueError("Invalid timestamp_ms: expected non-negative int")
    clean["timestamp_ms"] = raw_ts

  # Accept nested hat={dx,dy} OR integer hat (-1..8) OR flat dx/dy.
  hat_xy: dict[str, float] = {}
  if "hat" in payload:
    raw_hat = payload["hat"]
    if isinstance(raw_hat, dict):
      if len(raw_hat) > 2:
        raise ValueError("Invalid hat object: expected dx/dy entries")
      for k, v in raw_hat.items():
        if k not in ("dx", "dy"):
          raise ValueError(f"Invalid hat key: {k!r}")
        hat_xy[k] = _validate_finite_range(v, -1.0, 1.0, f"hat.{k}")
      clean["hat"] = hat_xy
    elif isinstance(raw_hat, bool) or not isinstance(raw_hat, int) or not (-1 <= raw_hat <= 8):
      raise ValueError("Invalid hat: expected int in -1..8 or {dx, dy}")
    else:
      clean["hat"] = raw_hat

  for dpad_key in ("dx", "dy"):
    if dpad_key in payload:
      hat_xy[dpad_key] = _validate_finite_range(payload[dpad_key], -1.0, 1.0, dpad_key)
  if hat_xy and not isinstance(clean.get("hat"), dict):
    clean["hat"] = dict(hat_xy)

  for dict_key, max_keys, lo, hi in (
    ("axes", 16, -1.0, 1.0),
    ("sticks", 8, -1.0, 1.0),
    ("triggers", 4, 0.0, 1.0),
  ):
    if dict_key in payload:
      raw_map = payload[dict_key]
      if not isinstance(raw_map, dict) or len(raw_map) > max_keys:
        raise ValueError(f"Invalid {dict_key}: expected object with <= {max_keys} entries")
      sanitized: dict[str, float] = {}
      for k, v in raw_map.items():
        if not isinstance(k, str) or not _AXIS_KEY_RE.fullmatch(k):
          raise ValueError(f"Invalid key in {dict_key}")
        sanitized[k] = _validate_finite_range(v, lo, hi, f"{dict_key}.{k}")
      clean[dict_key] = sanitized

  # Merge flat stick/trigger fields without dropping nested data.
  flat_sticks: dict[str, float] = {}
  for sk in ("lx", "ly", "rx", "ry"):
    if sk in payload:
      flat_sticks[sk] = _validate_finite_range(payload[sk], -1.0, 1.0, sk)
  if flat_sticks:
    merged_sticks = dict(clean.get("sticks") or {})  # type: ignore[arg-type]
    merged_sticks.update(flat_sticks)
    clean["sticks"] = merged_sticks

  flat_triggers: dict[str, float] = {}
  for tk in ("l2", "r2"):
    if tk in payload:
      flat_triggers[tk] = _validate_finite_range(payload[tk], 0.0, 1.0, tk)
  if flat_triggers:
    merged_triggers = dict(clean.get("triggers") or {})  # type: ignore[arg-type]
    merged_triggers.update(flat_triggers)
    clean["triggers"] = merged_triggers

  return clean


class RemotePlayBridgeSession:
  """Thread-safe clean-room Console/HDMI capture & authenticated CVRP relay session controller."""

  def __init__(
    self,
    *,
    capture_mode: str = "auto",
    source_label: str = "",
    width: int = 1920,
    height: int = 1080,
    fps: int = 60,
    codec: str = "hevc_nvenc",
    audio_channels: int = 8,
    depth_enabled: bool = False,
    depth_model_id: str = "depth-anything-v2-small-fp16",
    depth_spdx_license: str = "Apache-2.0",
  ) -> None:
    mode, eff_codec, w, h, eff_fps, ch = _validate_stream_params(
      capture_mode, codec, width, height, fps, audio_channels,
    )
    validate_cleanroom_depth_model(depth_model_id, depth_spdx_license)
    self._lock = threading.Lock()
    self._active = False
    self._capture_mode = mode
    self._source_label = str(source_label or "")[:128]
    self._width = w
    self._height = h
    self._fps = eff_fps
    self._codec = eff_codec
    self._audio_channels = ch
    self._depth_enabled = bool(depth_enabled)
    self._depth_model_id = depth_model_id
    self._depth_spdx_license = depth_spdx_license
    self._frames_sent = 0
    self._clients_connected = 0
    self._sequence = 0
    self._inputs_received = 0
    self._input_queue: deque[dict[str, object]] = deque(maxlen=128)
    self._active_procs: set[subprocess.Popen[bytes]] = set()
    self._projection_meta: dict[str, object] = {
      "target": "",
      "mode": "",
      "upscale": "",
      "surround71": audio_channels == 8,
      "panini_d": 0.0,
      "fov_deg": 90.0,
      "parallax_deg": 1.0,
    }

  @staticmethod
  def _terminate_proc(proc: subprocess.Popen[bytes]) -> None:
    if proc.stdout is not None:
      try:
        proc.stdout.close()
      except OSError:
        pass
    if proc.poll() is None:
      proc.terminate()
      try:
        proc.wait(timeout=2)
      except subprocess.TimeoutExpired:
        proc.kill()
        try:
          proc.wait(timeout=2)
        except subprocess.TimeoutExpired:
          pass

  def start(
    self,
    *,
    capture_mode: str | None = None,
    source_label: str | None = None,
    width: int | None = None,
    height: int | None = None,
    fps: int | None = None,
    codec: str | None = None,
    audio_channels: int | None = None,
    depth_enabled: bool | None = None,
    depth_model_id: str | None = None,
    depth_spdx_license: str | None = None,
    target: str | None = None,
    mode: str | None = None,
    upscale: str | None = None,
    surround71: bool | None = None,
    panini_d: float | None = None,
    fov_deg: float | None = None,
    parallax_deg: float | None = None,
  ) -> dict[str, object]:
    old_procs: list[subprocess.Popen[bytes]] = []
    with self._lock:
      if capture_mode is not None:
        eff_mode = capture_mode
      elif mode is not None and str(mode).strip().lower() in CAPTURE_MODES:
        eff_mode = str(mode)
      else:
        eff_mode = self._capture_mode
      eff_label = self._source_label if source_label is None else str(source_label)[:128]
      eff_w = self._width if width is None else width
      eff_h = self._height if height is None else height
      eff_fps = self._fps if fps is None else fps
      eff_codec = self._codec if codec is None else codec
      if audio_channels is not None:
        eff_ch = audio_channels
      elif surround71 is not None:
        if not isinstance(surround71, bool):
          raise ValueError("Invalid surround71: expected boolean")
        eff_ch = 8 if surround71 else 2
      else:
        eff_ch = self._audio_channels
      eff_depth = self._depth_enabled if depth_enabled is None else bool(depth_enabled)
      eff_model = self._depth_model_id if depth_model_id is None else depth_model_id
      eff_lic = self._depth_spdx_license if depth_spdx_license is None else depth_spdx_license

      norm_mode, norm_codec, norm_w, norm_h, norm_fps, norm_ch = _validate_stream_params(
        eff_mode, eff_codec, eff_w, eff_h, eff_fps, eff_ch,
      )
      if eff_depth or depth_model_id is not None or depth_spdx_license is not None:
        validate_cleanroom_depth_model(eff_model, eff_lic)
      if any(ord(c) < 32 for c in eff_label):
        raise ValueError("Invalid source_label")

      new_meta = dict(self._projection_meta)
      if target is not None:
        new_meta["target"] = _validate_meta_str(target, "target")
      if mode is not None:
        new_meta["mode"] = _validate_meta_str(mode, "mode")
      if upscale is not None:
        new_meta["upscale"] = _validate_meta_str(upscale, "upscale")
      if surround71 is not None:
        if not isinstance(surround71, bool):
          raise ValueError("Invalid surround71: expected boolean")
        new_meta["surround71"] = surround71
      else:
        new_meta["surround71"] = norm_ch == 8
      if panini_d is not None:
        new_meta["panini_d"] = _validate_finite_range(panini_d, 0.0, 2.0, "panini_d")
      if fov_deg is not None:
        new_meta["fov_deg"] = _validate_finite_range(fov_deg, 30.0, 180.0, "fov_deg")
      if parallax_deg is not None:
        new_meta["parallax_deg"] = _validate_finite_range(parallax_deg, 0.0, 5.0, "parallax_deg")

      old_procs = list(self._active_procs)
      self._active_procs.clear()
      self._capture_mode = norm_mode
      self._source_label = eff_label
      self._width = norm_w
      self._height = norm_h
      self._fps = norm_fps
      self._codec = norm_codec
      self._audio_channels = norm_ch
      self._depth_enabled = eff_depth
      self._depth_model_id = eff_model
      self._depth_spdx_license = eff_lic
      self._projection_meta = new_meta
      self._sequence = 0
      self._active = True
      snap = self._status_locked()
    for proc in old_procs:
      self._terminate_proc(proc)
    return snap

  def stop(self) -> dict[str, object]:
    with self._lock:
      self._active = False
      procs = list(self._active_procs)
      self._active_procs.clear()
      snap = self._status_locked()
    for proc in procs:
      self._terminate_proc(proc)
    return snap

  def preflight_stream(self, *, synthetic: bool = False) -> tuple[bool, int, str]:
    """Validate stream readiness before sending HTTP 200 chunked headers."""
    with self._lock:
      mode = "synthetic_test" if synthetic else self._capture_mode
      active = self._active
      label = self._source_label
      codec = self._codec
      w = self._width
      h = self._height
      fps = self._fps
    if not synthetic and not active:
      return False, 409, "remote_play_not_active"
    if mode == "synthetic_test":
      return True, 200, ""
    ffmpeg_bin = shutil.which("ffmpeg")
    if not ffmpeg_bin:
      return False, 503, "ffmpeg_unavailable"
    try:
      video_dev = label if _V4L2_DEVICE_RE.fullmatch(label) else "/dev/video0"
      build_remote_play_ffmpeg_argv(
        mode,
        codec=codec,
        width=w,
        height=h,
        fps=fps,
        audio_channels=0,
        video_device=video_dev,
        ffmpeg_bin=ffmpeg_bin,
      )
    except RuntimeError as exc:
      return False, 503, str(exc)
    except ValueError as exc:
      return False, 400, str(exc)
    return True, 200, ""

  def _status_locked(self) -> dict[str, object]:
    sources = detect_capture_sources()
    return {
      "available": True,
      "ready": True,
      "active": self._active,
      "capture_mode": self._capture_mode,
      "source_label": self._source_label,
      "width": self._width,
      "height": self._height,
      "fps": self._fps,
      "rtt_ms": 0,
      "target_app": str(self._projection_meta.get("target", "")),
      "codec": self._codec,
      "audio_channels": self._audio_channels,
      "live_audio_capture": False,
      "depth_enabled": self._depth_enabled,
      "depth_model_id": self._depth_model_id,
      "depth_spdx_license": self._depth_spdx_license,
      "projection": dict(self._projection_meta),
      "frames_sent": self._frames_sent,
      "clients_connected": self._clients_connected,
      "inputs_received": self._inputs_received,
      "spdx_firewall": SPDX_FIREWALL_POLICY,
      "sources": sources,
    }

  def status(self) -> dict[str, object]:
    with self._lock:
      return self._status_locked()

  def accept_gamepad_input(self, payload: object) -> dict[str, object]:
    clean = validate_gamepad_input(payload)
    with self._lock:
      self._input_queue.append(clean)
      self._inputs_received += 1
      return {
        "accepted": True,
        "queued": len(self._input_queue),
        "inputs_received": self._inputs_received,
        "input": clean,
      }

  def drain_inputs(self) -> list[dict[str, object]]:
    with self._lock:
      items = list(self._input_queue)
      self._input_queue.clear()
      return items

  def iter_authenticated_frames(
    self,
    token: str,
    *,
    max_frames: int = 60,
    synthetic: bool = False,
  ) -> Iterator[bytes]:
    """Yield length-prefixed HMAC-SHA256-authenticated CVRP binary packets."""
    if not token or len(token.strip()) < 16:
      raise ValueError("Invalid session token")
    if isinstance(max_frames, bool) or not isinstance(max_frames, int) or not (1 <= max_frames <= MAX_STREAM_FRAMES):
      raise ValueError(f"max_frames must be an int in 1..{MAX_STREAM_FRAMES}")

    with self._lock:
      mode = "synthetic_test" if synthetic else self._capture_mode
      active = self._active
      w = self._width
      h = self._height
      fps = self._fps
      codec = self._codec
      ch = self._audio_channels
      depth_on = self._depth_enabled
      label = self._source_label
      if not synthetic and not active:
        raise RuntimeError("Remote Play bridge session is not active")
      self._clients_connected += 1

    proc: subprocess.Popen[bytes] | None = None
    try:
      if mode == "synthetic_test":
        for _ in range(max_frames):
          with self._lock:
            seq = self._sequence
            self._sequence += 1
          pkt = synthesize_test_frame(
            seq,
            width=w,
            height=h,
            fps=fps,
            audio_channels=ch,
            include_depth=depth_on,
          )
          raw = pack_authenticated_relay_frame(pkt, token)
          with self._lock:
            self._frames_sent += 1
          yield struct.pack("!I", len(raw)) + raw
        return

      ffmpeg_bin = shutil.which("ffmpeg")
      if not ffmpeg_bin:
        raise RuntimeError("ffmpeg unavailable for live capture")
      video_dev = label if _V4L2_DEVICE_RE.fullmatch(label) else "/dev/video0"
      argv = build_remote_play_ffmpeg_argv(
        mode,
        codec=codec,
        width=w,
        height=h,
        fps=fps,
        audio_channels=0,
        video_device=video_dev,
        ffmpeg_bin=ffmpeg_bin,
      )
      proc = subprocess.Popen(argv, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
      with self._lock:
        if not self._active:
          should_abort = True
        else:
          self._active_procs.add(proc)
          should_abort = False
      if should_abort:
        self._terminate_proc(proc)
        return

      assembler = AnnexBFrameAssembler(codec=codec)
      read_fn = getattr(proc.stdout, "read1", proc.stdout.read) if proc.stdout is not None else None
      emitted = 0
      while emitted < max_frames:
        with self._lock:
          if not self._active:
            break
        chunk = read_fn(65536) if read_fn is not None else b""
        if not chunk:
          access_units = assembler.flush()
          done = True
        else:
          access_units = assembler.feed(chunk)
          done = False
        for au in access_units:
          if emitted >= max_frames:
            break
          with self._lock:
            seq = self._sequence
            self._sequence += 1
          pkt = RelayFramePacket(
            sequence=seq,
            pts_ms=(seq * 1000) // max(1, fps),
            width=w,
            height=h,
            audio_channels=0,
            video_payload=au,
            audio_pcm_f32le=b"",
            depth_u8_payload=b"",
          )
          raw = pack_authenticated_relay_frame(pkt, token)
          with self._lock:
            self._frames_sent += 1
          emitted += 1
          yield struct.pack("!I", len(raw)) + raw
        if done:
          break
    finally:
      if proc is not None:
        with self._lock:
          self._active_procs.discard(proc)
        self._terminate_proc(proc)
      with self._lock:
        self._clients_connected = max(0, self._clients_connected - 1)
