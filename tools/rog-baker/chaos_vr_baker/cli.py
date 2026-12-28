# SPDX-License-Identifier: MIT
"""CLI entrypoint for Chaos VR ROG Companion Baker."""
from __future__ import annotations

import argparse
import hashlib
import json
import os
import shutil
import subprocess
import sys
from pathlib import Path

from .cvr3d_format import DEFAULT_MODEL_ID, MAX_PARALLAX_DEG, verify_cvr3d_sidecar, write_cvr3d_sidecar
from .pipeline import bake_video_gpu, transfer_to_drive, transfer_to_phone_adb
from .thermal_guard import check_rog_guards


def collect_doctor_report(allow_cpu_test: bool = False) -> dict[str, object]:
    """Collects runtime readiness for Chaos VR ROG Companion Baker without failing on missing GPU libs."""
    deps: dict[str, dict[str, object]] = {}
    cuda_available = False
    for mod_name in ("torch", "transformers", "onnxruntime", "PIL", "numpy", "yaml"):
        try:
            mod = __import__(mod_name)
            entry: dict[str, object] = {
                "installed": True,
                "version": str(getattr(mod, "__version__", "unknown")),
            }
            if mod_name == "torch":
                cuda_available = bool(mod.cuda.is_available())
                entry["cuda_available"] = cuda_available
            if mod_name == "onnxruntime":
                entry["providers"] = list(mod.get_available_providers())
            deps[mod_name] = entry
        except Exception as exc:  # noqa: BLE001
            deps[mod_name] = {"installed": False, "error": str(exc)}

    ffmpeg_path = shutil.which("ffmpeg")
    hevc_nvenc = False
    av1_nvenc = False
    if ffmpeg_path:
        enc_proc = subprocess.run(
            [ffmpeg_path, "-hide_banner", "-encoders"],
            capture_output=True,
            text=True,
            check=False,
        )
        enc_text = enc_proc.stdout or ""
        hevc_nvenc = "hevc_nvenc" in enc_text
        av1_nvenc = "av1_nvenc" in enc_text

    vram_free_mib: int | None = None
    vram_total_mib: int | None = None
    vram_advisory = ""
    nvidia_smi = shutil.which("nvidia-smi")
    if nvidia_smi:
        smi_proc = subprocess.run(
            [nvidia_smi, "--query-gpu=memory.free,memory.total", "--format=csv,noheader,nounits"],
            capture_output=True,
            text=True,
            check=False,
        )
        if smi_proc.returncode == 0 and smi_proc.stdout.strip():
            parts = [p.strip() for p in smi_proc.stdout.splitlines()[0].split(",")]
            if len(parts) == 2 and parts[0].isdigit() and parts[1].isdigit():
                vram_free_mib = int(parts[0])
                vram_total_mib = int(parts[1])
                if vram_free_mib < 1500:
                    vram_advisory = (
                        f"Low free VRAM ({vram_free_mib} MiB / {vram_total_mib} MiB); "
                        "coordinate GPU bakes via gpusched/rog-gpu-session or pass --device cpu."
                    )

    guards_ok, guards_report = check_rog_guards(allow_cpu_test=allow_cpu_test)
    baker_version = "1.0.2"
    meta_path = Path(__file__).resolve().parents[1] / "RELEASE_META.json"
    if meta_path.is_file():
        try:
            meta_obj = json.loads(meta_path.read_text(encoding="utf-8"))
            if isinstance(meta_obj, dict) and meta_obj.get("version"):
                baker_version = str(meta_obj["version"])
        except (OSError, ValueError):
            pass

    return {
        "version": baker_version,
        "python_executable": sys.executable,
        "python_version": sys.version.split()[0],
        "model_id": DEFAULT_MODEL_ID,
        "dependencies": deps,
        "cuda_available": cuda_available,
        "ffmpeg": {
            "path": ffmpeg_path,
            "hevc_nvenc": hevc_nvenc,
            "av1_nvenc": av1_nvenc,
        },
        "vram_free_mib": vram_free_mib,
        "vram_total_mib": vram_total_mib,
        "vram_advisory": vram_advisory,
        "guards_ok": guards_ok,
        "guards": guards_report,
    }


def _read_key(env_name: str) -> bytes:
    val = os.environ.get(env_name, "")
    if not val:
        raise ValueError(f"missing signing key env var: {env_name}")
    return val.encode("utf-8")


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Chaos VR ROG Companion Baker (.cvr3d + Full-SBS hevc_nvenc)")
    parser.add_argument("--check-guards", action="store_true")
    parser.add_argument("--doctor", action="store_true", help="Print JSON readiness report for Python, CUDA, FFmpeg NVENC, VRAM, and guards")
    parser.add_argument("--bake", type=Path, help="Input 2D video path")
    parser.add_argument("--out", type=Path, help="Output .cvr3d sidecar path")
    parser.add_argument("--sbs-out", type=Path, help="Output 3840x1080 Full-SBS .mp4 path (GPU mode)")
    parser.add_argument("--verify", type=Path, help="Verify existing .cvr3d sidecar")
    parser.add_argument("--key-env", default="CVR_BAKER_HMAC_KEY")
    parser.add_argument("--parallax-deg", type=float, default=1.0)
    parser.add_argument("--codec", choices=("hevc", "av1"), default="hevc")
    parser.add_argument("--backend", choices=("auto", "torch", "onnx"), default="auto")
    parser.add_argument("--device", choices=("auto", "cuda", "cpu"), default="auto")
    parser.add_argument("--upscale", choices=("none", "lanczos", "sgsr"), default="sgsr")
    parser.add_argument("--interpolate-fps", type=float, default=None, help="Optional motion-compensated target FPS (e.g. 60)")
    parser.add_argument("--no-surround", action="store_true", help="Omit source audio mapping")
    parser.add_argument("--transfer", choices=("none", "adb", "drive"), default="none")
    parser.add_argument("--adb-serial", default=None)
    parser.add_argument("--drive-dir", default="gdrive:chaos-vr/movies")
    parser.add_argument("--onnx-model", type=Path, help="Path to local Apache-2.0 Depth-Anything-V2-Small ONNX model")
    parser.add_argument("--fps", type=float, default=30.0)
    parser.add_argument("--dry-run", action="store_true")
    parser.add_argument("--allow-cpu-test", action="store_true")
    args = parser.parse_args(argv)

    if args.check_guards:
        ok, report = check_rog_guards(allow_cpu_test=args.allow_cpu_test)
        print(json.dumps(report, indent=2))
        return 0 if ok else 2

    if args.doctor:
        report = collect_doctor_report(allow_cpu_test=args.allow_cpu_test)
        print(json.dumps(report, indent=2))
        return 0 if report["guards_ok"] else 2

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
        sbs_out = args.sbs_out or args.out.with_name(f"{args.out.stem}.sbs.mp4")
        if args.dry_run:
            print(json.dumps({
                "dry_run": True,
                "model_id": DEFAULT_MODEL_ID,
                "codec": args.codec,
                "device": args.device,
                "upscale": args.upscale,
                "interpolate_fps": args.interpolate_fps,
                "preserve_surround": not args.no_surround,
                "transfer": args.transfer,
                "input": str(args.bake),
                "out": str(args.out),
                "sbs_out": str(sbs_out),
            }))
            return 0
        try:
            key = _read_key(args.key_env)
        except ValueError as exc:
            print(f"[ERROR] {exc}", file=sys.stderr)
            return 2

        if args.allow_cpu_test:
            # Deterministic CI-only payload (no GPU/CUDA runtime required).
            src_digest = hashlib.sha256(args.bake.read_bytes()).digest()
            depth_payload = f"CVR3D-RGBD-V1:ci:{DEFAULT_MODEL_ID}:".encode("ascii") + src_digest
        else:
            try:
                depth_payload = bake_video_gpu(
                    input_path=args.bake,
                    sbs_out_path=sbs_out,
                    parallax_deg=args.parallax_deg,
                    backend=args.backend,
                    onnx_model_path=args.onnx_model,
                    fps=args.fps,
                    upscale=args.upscale,
                    interpolate_fps=args.interpolate_fps,
                    device=args.device,
                    preserve_surround=not args.no_surround,
                )
            except (OSError, RuntimeError, ValueError) as exc:
                print(f"[BAKER-ERROR] {exc}", file=sys.stderr)
                return 4

        manifest = write_cvr3d_sidecar(
            args.out,
            args.bake,
            depth_payload,
            key,
            parallax_deg=args.parallax_deg,
            model_id=DEFAULT_MODEL_ID,
            codec=args.codec,
        )
        if not args.allow_cpu_test and args.transfer == "adb":
            manifest["transfer"] = transfer_to_phone_adb(sbs_out, args.out, serial=args.adb_serial)
        elif not args.allow_cpu_test and args.transfer == "drive":
            manifest["transfer"] = transfer_to_drive(sbs_out, args.out, remote_dir=args.drive_dir)
        print(json.dumps(manifest, indent=2))
        return 0

    parser.print_help()
    return 1


if __name__ == "__main__":
    raise SystemExit(main())
