# Chaos VR ROG Companion Baker (`v1.0.1`)

Offline workstation CLI generating `3840x1080` Full-SBS `hevc_nvenc` `.mp4` videos and signed `.cvr3d` stereo/RGBD sidecars (SHA-256 manifest + HMAC-SHA256 signature) using strictly Apache-2.0 **`depth-anything-v2-small`** (PyTorch CUDA or ONNX Runtime CUDA).

## Usage

```bash
python3 -m chaos_vr_baker.cli --check-guards
python3 -m chaos_vr_baker.cli --bake input.mp4 --sbs-out movie.sbs.mp4 --out movie.cvr3d --key-env CVR_BAKER_HMAC_KEY --parallax-deg 1.0 --backend auto
python3 -m chaos_vr_baker.cli --verify movie.cvr3d --key-env CVR_BAKER_HMAC_KEY
```

- Uses `depth-anything-v2-small` (Apache-2.0) strictly; non-Apache-2.0 model IDs fail closed.
- Streams FFmpeg decode -> CUDA Depth-Anything-V2-Small -> EMA temporal smoother (hard-cut reset) -> `<= 1.5°` DIBR Full-SBS warp -> FFmpeg `hevc_nvenc` `3840x1080`.
- Respects `rog-fan-control` / `gpu-watch` / `~/.local/bin/rog-spawn-guard.py --json` before heavy GPU runs (use `--allow-cpu-test` solely for deterministic CI unit tests).
- Zero secrets or ML model weights bundled in this archive.
