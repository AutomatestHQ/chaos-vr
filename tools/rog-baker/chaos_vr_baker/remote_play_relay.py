# SPDX-License-Identifier: MIT
'''Owner-authenticated ROG Companion Remote Play 1080p60/4K + 7.1 PCM + Apache-2.0 Depth relay.'''
from __future__ import annotations

import hashlib
import hmac
import struct
from dataclasses import dataclass
from .thermal_guard import check_rog_guards

CVRP_MAGIC, CVRP_VERSION = b"CVRP", 1
HEADER_STRUCT = struct.Struct("!4sBBHIIHH32s")
FLAG_HAS_VIDEO, FLAG_HAS_AUDIO_71, FLAG_HAS_DEPTH_MAP = 1, 2, 4
ALLOWED_DEPTH_MODELS = {
  "depth-anything-v2-small-w8a16": "Apache-2.0",
  "depth-anything-v2-small-fp16": "Apache-2.0",
  "midas-v21-small-256": "MIT",
}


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
  if not token or len(token.strip()) < 16 or pkt.audio_channels not in (0, 2, 6, 8):
    raise ValueError("Invalid session token or audio channel count")
  total_len = HEADER_STRUCT.size + 12 + len(pkt.video_payload) + len(pkt.audio_pcm_f32le) + len(pkt.depth_u8_payload)
  if total_len > MAX_CVRP_PACKET_BYTES:
    raise ValueError("CVRP packet exceeds size cap")
  fl = (FLAG_HAS_VIDEO if pkt.video_payload else 0) | (FLAG_HAS_AUDIO_71 if pkt.audio_pcm_f32le else 0) | (FLAG_HAS_DEPTH_MAP if pkt.depth_u8_payload else 0)
  body = struct.pack("!III", len(pkt.video_payload), len(pkt.audio_pcm_f32le), len(pkt.depth_u8_payload)) + pkt.video_payload + pkt.audio_pcm_f32le + pkt.depth_u8_payload
  pre = struct.pack("!4sBBHIIHH", CVRP_MAGIC, CVRP_VERSION, fl, pkt.audio_channels, pkt.sequence & 0xFFFFFFFF, pkt.pts_ms & 0xFFFFFFFF, pkt.width, pkt.height)
  mac = hmac.new(token.encode("utf-8"), pre + body, hashlib.sha256).digest()
  return HEADER_STRUCT.pack(CVRP_MAGIC, CVRP_VERSION, fl, pkt.audio_channels, pkt.sequence & 0xFFFFFFFF, pkt.pts_ms & 0xFFFFFFFF, pkt.width, pkt.height, mac) + body


MAX_CVRP_PACKET_BYTES = 64 * 1024 * 1024


def unpack_authenticated_relay_frame(raw: bytes, token: str) -> RelayFramePacket:
  if not token or len(token.strip()) < 16:
    raise ValueError("Invalid session token")
  if len(raw) < HEADER_STRUCT.size + 12 or len(raw) > MAX_CVRP_PACKET_BYTES:
    raise ValueError("Invalid CVRP packet size")
  magic, ver, fl, ch, seq, pts, w, h, mac = HEADER_STRUCT.unpack(raw[:HEADER_STRUCT.size])
  if magic != CVRP_MAGIC or ver != CVRP_VERSION or ch not in (0, 2, 6, 8):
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
