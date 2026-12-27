# Chaos VR ROG Companion Baker (`v1.0.0`)

Offline workstation CLI generating signed `.cvr3d` stereo/RGBD sidecars (SHA-256 manifest + HMAC-SHA256 signature) so Chaos VR bypasses live NPU depth inference during marathon family cinema sessions.

## Usage

```bash
python3 -m chaos_vr_baker.cli --check-guards
python3 -m chaos_vr_baker.cli --bake input.mp4 --out movie.cvr3d --key-env CVR_BAKER_HMAC_KEY --parallax-deg 1.0
python3 -m chaos_vr_baker.cli --verify movie.cvr3d --key-env CVR_BAKER_HMAC_KEY
```

- Respects `rog-fan-control` / `gpu-watch` / `~/.local/bin/rog-spawn-guard.py --json` before heavy GPU runs (use `--allow-cpu-test` solely for CI unit tests).
- Enforces kid-safe angular parallax cap `<= 1.5°` (default `1.0°`).
- Zero secrets or ML model weights bundled in this archive.
