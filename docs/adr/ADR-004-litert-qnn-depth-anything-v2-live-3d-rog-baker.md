<!-- SPDX-License-Identifier: MIT -->
# ADR-004: LiteRT/QNN Depth-Anything-V2-Small W8A16 Live 2D-to-3D (`<= 1.5°` Parallax) & ROG Companion Baker

- **Status:** Accepted
- **Date:** 2026-12-27
- **Wave:** `W3` ([`[CVR-W3-E1]`](https://github.com/AutomatestHQ/chaos-vr/issues?q=CVR-W3-E1))
- **Depends On:** `W1` ([ADR-001](ADR-001-dual-context-gles32-120hz-atw.md), [ADR-002](ADR-002-cardoo-vr-max-optics-kid-ipd-imu.md)), `W2` ([ADR-003](ADR-003-sgsr-4k-prewarp-optical-flow-thermal-governor.md))
- **License Boundary:** First-party `MIT` + `LiteRT` (`Apache-2.0`) + `Depth-Anything-V2` (`Apache-2.0`, on-demand SHA-256 download; `0` weights in git) + dynamic vendor `libQnnHtp.so` ABI (never redistributed)

## 1. Context

Most family/home videos and open animations are 2D flat streams. Real-time stereoscopic depth makes cinema feel magical, yet naive INT8 monocular depth flickers, creates harsh banding on skies/faces, pushes extreme parallax that causes pediatric eye strain, and overheats midrange phones during long movies.

## 2. Decision

ChaosVR splits 2D-to-3D depth synthesis into a **kid-safe real-time on-device W8A16 pipeline** (Tier A unprotected media only) and an **offline ROG Companion Baker** for marathon zero-NPU-heat playback:

1. **Model & Quantization (`W8A16`):**
   - Runtime model: **`Depth-Anything-V2-Small`** (`Apache-2.0`), downloaded on-demand with pinned SHA-256 verification (never checked into git).
   - Quantization: **`W8A16`** (8-bit weights, 16-bit activations). Eliminates smooth-gradient stepping/banding observed in `W8A8` INT8 activations on skin, walls, and horizons while running cleanly on Hexagon HTP/NPU integer+FP16 pipelines.

2. **LiteRT + Qualcomm QNN HTP Runtime & Fallback:**
   - Primary accelerator: LiteRT with Qualcomm QNN HTP delegate loading vendor `libQnnHtp.so` dynamically at runtime (never bundled in MIT repo/release source).
   - Secondary fallback: LiteRT GPU delegate (`FP16`).
   - Fail-closed fallback: On unsupported devices, thermal Tier 3 (ADR-003), missing/hash-mismatched model, or Widevine Tier B protected media (ADR-005), live 2D-to-3D disables cleanly and cinema continues in crisp 2D with zero stutter or crash.

3. **Zero-Copy Async Ingest & Temporal Stability:**
   - Reads decoded Media3 frames via `AHardwareBuffer` -> `EGLImage` zero-copy path into downsampled tensor input (`392 x 224` standard, `518 x 294` flagship NPU).
   - Executes on a **decoupled `30–60 Hz` async depth worker** (never blocking ATW or producer draw).
   - Applies **edge-aware bilateral temporal EMA smoothing** guided by frame luminance gradients and resets history immediately on ADR-003 hard scene cuts to prevent cross-cut depth bleed.

4. **Kid-Safe DIBR Stereo Synthesis (`<= 1.5°` Hard Clamp):**
   - Depth-Image-Based Rendering (DIBR) shader generates L/R eye offsets with:
     - **Hard maximum angular parallax: `<= 1.5°`** (clamped in shader AND host config; cannot be exceeded from kid UI).
     - **Kid-safe default: `1.0°`** (adjustable `0.0°–1.5°` by Dad Co-Pilot, ADR-007).
     - **Zero-parallax convergence plane: `>= 2.5 m`** virtual distance (comfort-aligned with ADR-002).
     - **Background-biased disocclusion fill:** Stretches/in-paints missing edge columns strictly from background depth samples (never foreground smearing) to prevent halo tearing.
     - **Zero stereo inversion:** Monotonic disparity sign validation enforced by unit test.

5. **Offline ROG Companion Baker (`.cvr3d` Sidecar CLI):**
   - Companion host CLI designed for local workstation baking (respects `rog-fan-control` and `gpu-watch` thermal/VRAM guards before heavy GPU runs; never required for normal app usage).
   - Uses **`Depth-Anything-V2-Large`** (`Apache-2.0`) + multi-frame optical-flow temporal consistency + hardware AV1/HEVC encode to emit a **signed `.cvr3d` SBS or RGBD sidecar** with SHA-256 manifest.
   - When a `.cvr3d` sidecar matches a local movie, ChaosVR skips live NPU inference entirely — delivering higher-fidelity 3D at near-zero extra heat for long family sessions.

## 3. Acceptance Targets & Verification

| Metric | Target | Verification Method |
| :--- | :---: | :--- |
| Max disparity / parallax clamp | Hard `<= 1.5°` (default `1.0°`) | Shader + host clamp unit tests (rejects `1.51°`) |
| Live depth ingest on Widevine Tier B | `0` frames (hard-disabled) | DRM state-machine fail-closed test |
| Missing/corrupt model SHA-256 | Graceful 2D fallback | Hash mismatch unit test |
| Temporal flicker index on static shot | Reduced vs raw frame-by-frame | Synthetic depth sequence regression test |
| Zero-copy `AHardwareBuffer` path | No `glReadPixels` in live loop | CI static scan |
| `.cvr3d` manifest integrity | Verified SHA-256 + signature | CLI round-trip unit test |

## 4. Consequences

- **Positive:** Converts any Tier A family clip into gentle, flicker-free, kid-safe 3D on-device while unlocking studio-grade thermal-free marathon playback via `.cvr3d`.
- **Negative / Risk:** Live depth adds NPU power draw (~1–2 W) on sustained playback. Mitigated by ADR-003 thermal shedding (`60 -> 30 -> 24 Hz -> paused`) and the optional ROG baker.
