# SPDX-License-Identifier: MIT
"""CLI entrypoint for Chaos VR ROG Companion Baker."""
from __future__ import annotations

import argparse
import hashlib
import json
import os
import sys
from pathlib import Path

from .cvr3d_format import MAX_PARALLAX_DEG, verify_cvr3d_sidecar, write_cvr3d_sidecar
from .thermal_guard import check_rog_guards


def _read_key(env_name: str) -> bytes:
    val = os.environ.get(env_name, "")
    if not val:
        raise ValueError(f"missing signing key env var: {env_name}")
    return val.encode("utf-8")


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Chaos VR ROG Companion Baker (.cvr3d)")
    parser.add_argument("--check-guards", action="store_true")
    parser.add_argument("--bake", type=Path, help="Input 2D video path")
    parser.add_argument("--out", type=Path, help="Output .cvr3d sidecar path")
    parser.add_argument("--verify", type=Path, help="Verify existing .cvr3d sidecar")
    parser.add_argument("--key-env", default="CVR_BAKER_HMAC_KEY")
    parser.add_argument("--parallax-deg", type=float, default=1.0)
    parser.add_argument("--codec", choices=("av1", "hevc"), default="av1")
    parser.add_argument("--dry-run", action="store_true")
    parser.add_argument("--allow-cpu-test", action="store_true")
    args = parser.parse_args(argv)

    if args.check_guards:
        ok, report = check_rog_guards(allow_cpu_test=args.allow_cpu_test)
        print(json.dumps(report, indent=2))
        return 0 if ok else 2

    if args.verify:
        try:
            key = _read_key(args.key_env)
        except ValueError as exc:
            print(f"[ERROR] {exc}", file=sys.stderr)
            return 2
        ok, msg = verify_cvr3d_sidecar(args.verify, key)
        print(f"{'PASS' if ok else 'FAIL'}: {msg}")
        return 0 if ok else 1

    if args.bake:
        if not args.out:
            print("[ERROR] --out is required with --bake", file=sys.stderr)
            return 2
        if not (0.0 <= args.parallax_deg <= MAX_PARALLAX_DEG):
            print(f"[ERROR] parallax_deg must be in [0.0, {MAX_PARALLAX_DEG}]", file=sys.stderr)
            return 2
        ok_guard, report = check_rog_guards(allow_cpu_test=args.allow_cpu_test)
        if not ok_guard:
            print(f"[GUARD-BLOCK] {json.dumps(report)}", file=sys.stderr)
            return 3
        if args.dry_run:
            print(json.dumps({"dry_run": True, "input": str(args.bake), "out": str(args.out)}))
            return 0
        try:
            key = _read_key(args.key_env)
        except ValueError as exc:
            print(f"[ERROR] {exc}", file=sys.stderr)
            return 2
        # Deterministic placeholder RGBD frame descriptor when baking in host/CI mode.
        src_digest = hashlib.sha256(args.bake.read_bytes()).digest()
        depth_payload = b"CVR3D-RGBD-V1:" + src_digest
        manifest = write_cvr3d_sidecar(
            args.out, args.bake, depth_payload, key,
            parallax_deg=args.parallax_deg, codec=args.codec,
        )
        print(json.dumps(manifest, indent=2))
        return 0

    parser.print_help()
    return 1


if __name__ == "__main__":
    raise SystemExit(main())
