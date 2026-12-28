# Chaos VR ROG Companion Baker (`v1.0.2`)

Offline workstation CLI converting 2D movies into **`3840x1080` Full-SBS `hevc_nvenc` `.mp4` videos** (with SGSR sharpening upscale, optional `minterpolate` 60 fps frame filling, preserved 5.1/7.1 surround audio, and signed `.cvr3d` sidecars using strictly Apache-2.0 **`depth-anything-v2-small`**) plus verified phone-storage transfer via ADB or private Google Drive.

## Usage

```bash
chaos-vr-baker --check-guards
chaos-vr-baker --bake movie.mp4 \
  --sbs-out movie.sbs.mp4 --out movie.cvr3d \
  --upscale sgsr --interpolate-fps 60 \
  --device auto --parallax-deg 1.0 \
  --transfer adb --key-env CVR_BAKER_HMAC_KEY
```

- Uses `depth-anything-v2-small` (Apache-2.0) strictly; non-Apache-2.0 model IDs fail closed.
- Uses FP16 autocast on CUDA (graceful CPU fallback via `--device cpu` or tight VRAM beside resident `llama-server`).
- `--transfer adb` pushes directly to `/sdcard/Android/data/org.automatest.chaosvr/files/Movies/` (zero storage permissions needed!) and verifies SHA-256 on-device; `--transfer drive` uploads & checks via `rclone`.
- Respects `rog-fan-control` / `gpu-watch` / `~/.local/bin/rog-spawn-guard.py --json` (`--allow-cpu-test` solely for deterministic CI unit tests).
