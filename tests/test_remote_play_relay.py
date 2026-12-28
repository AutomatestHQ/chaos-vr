# SPDX-License-Identifier: MIT
"""Unit tests for ROG Companion Remote Play 4K/3D/7.1 authenticated relay & SPDX depth guard."""
from __future__ import annotations

import sys
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
if str(ROOT / "tools" / "rog-baker") not in sys.path:
  sys.path.insert(0, str(ROOT / "tools" / "rog-baker"))

from chaos_vr_baker.remote_play_relay import (  # noqa: E402
  RelayFramePacket,
  pack_authenticated_relay_frame,
  plan_rog_companion_depth_relay,
  unpack_authenticated_relay_frame,
  validate_cleanroom_depth_model,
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
      unpack_authenticated_relay_frame(pack_authenticated_relay_frame(unaligned, tok), tok)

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

if __name__ == "__main__":
  unittest.main()
