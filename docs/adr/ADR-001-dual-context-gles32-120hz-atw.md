<!-- SPDX-License-Identifier: MIT -->
# ADR-001: Dual-Context GLES 3.2 & 120 Hz Asynchronous TimeWarp (ATW) Compositor

- **Status:** Accepted
- **Date:** 2026-12-27
- **Wave:** `W1` ([`[CVR-W1-E1]`](https://github.com/AutomatestHQ/chaos-vr/issues?q=CVR-W1-E1))
- **Depends On:** `W0` (NDK/CMake/Gradle scaffold)
- **License Boundary:** First-party `MIT` (`EGL 1.5` / `GLES 3.2` / Android NDK)

## 1. Context

Cardboard VR comfort on 120 Hz Android OLED displays depends on deterministic scanout latency (`<= 8.33 ms` per frame) even when media decoding, neural depth inference, or voxel chunk meshing occasionally spike above frame budget. A single-context render loop blocks head-tracking reprojection whenever the scene producer stalls, inducing motion sickness and visible judder.

## 2. Decision

ChaosVR implements a **dual shared EGL 1.5 / OpenGL ES 3.2 context compositor** with a dedicated high-priority Asynchronous TimeWarp (ATW) thread decoupled from the scene/cinema producer thread:

1. **Dual Shared Contexts:**
   - **Compositor Context (`EGL_CONTEXT_PRIORITY_HIGH_IMG`):** Dedicated real-time RT/elevated-priority thread owning the window `EGLSurface`, ATW reprojection shader, CardoO `64x64`/eye pre-warp mesh (ADR-002), and `Choreographer` VSYNC loop. Never compiles shaders, allocates large buffers, or parses media frames during active display.
   - **Producer Context (`EGL_CONTEXT_PRIORITY_MEDIUM_IMG`):** Shares texture namespace with the compositor context. Renders cinema quads, SGSR v1/v2 intermediate passes (ADR-003), DIBR stereo synthesis (ADR-004), or voxel/world eye buffers (ADR-006).
   - Graceful fallback: if `EGL_IMG_context_priority` is absent or downgraded by the driver, both contexts initialize at default priority and log a non-fatal capability flag.

2. **Triple-Buffered Stereo Eye Ring & Zero-Stall GPU Fences:**
   - The producer writes into a **3-slot stereo eye texture ring** (left/right `GL_TEXTURE_2D` or `GL_TEXTURE_2D_ARRAY` in `RGBA16F` or `RGBA8_SRGB` per thermal tier).
   - Each committed frame carries its exact `render_pose_q` (quaternion from ADR-002), `render_timestamp_ns`, `eye_fov`, and an `EGLSyncKHR` fence (`eglCreateSyncKHR(EGL_SYNC_FENCE_KHR)`).
   - The compositor issues `eglWaitSyncKHR` (GPU-side wait only) and never calls `glFinish()` or blocking CPU `glClientWaitSync` on the hot path.
   - Expired or overwritten slots are recycled only after the compositor releases its read fence.

3. **120 Hz `Choreographer` Cadence & Graceful Fallback:**
   - Requests native display mode `120 Hz` via `Surface.setFrameRate` / `WindowManager.LayoutParams.preferredDisplayModeId`, gracefully negotiating `90 Hz` or `60 Hz` on unsupported panels.
   - Drives reprojection from `AChoreographer_postFrameCallback64` and stamps target scanout with `eglPresentationTimeANDROID`.

4. **Rolling-Shutter Scanline-Aware 3DoF ATW:**
   - For each scanout tick at predicted time $t_{\text{scanout}}$, queries top-of-panel and bottom-of-panel predicted quaternions $q_{\text{top}}$ and $q_{\text{bottom}}$ from the 200 Hz IMU ring buffer (ADR-002).
   - Computes delta rotation $\Delta q = q_{\text{predicted}}(t_{\text{scanout}}) \cdot q_{\text{render}}^{-1}$ and interpolates across the vertical mesh rows of the pre-warp mesh to compensate for landscape OLED rolling shutter.
   - Merges ATW reprojection, Brown-Conrady distortion, RGB chromatic aberration correction, and comfort vignette into a **single fragment pass** per eye to minimize memory bandwidth and thermals.

5. **Single-Buffer / Mutable Render Buffer (Allowlisted Opt-In):**
   - On SoCs verified in the device allowlist exposing `EGL_KHR_mutable_render_buffer` and `EGL_ANDROID_front_buffer_auto_refresh`, enables front-buffer scanout for minimum motion-to-photon latency.
   - Defaults safely to standard double/triple-buffered `eglSwapBuffers` on all unverified GPUs or when Widevine protected composition requires strict swap isolation (ADR-005).

## 3. Protected Content Compatibility

When ADR-005 activates **Tier B (Widevine Protected)** playback, the compositor spins a parallel `EGL_PROTECTED_CONTENT_EXT` surface/context pair strictly honoring `EGL_EXT_protected_content` isolation, keeping ATW active on the protected texture without any unprotected readback or intermediate copy.

## 4. Acceptance Targets & Verification

| Metric | Target | Verification Method |
| :--- | :---: | :--- |
| ATW compositor frame time (p99, 120 Hz) | `< 8.33 ms` | GPU timestamp query + `dumpsys SurfaceFlinger --latency` |
| Dropped ATW frames under synthetic 15 ms producer stall | `0` over 10 min | Automated stall-injection harness |
| GL errors / leaked `EGLSyncKHR` fences | `0` | `glGetError()` debug callback + fence ref-counter unit test |
| `glFinish()` calls on hot render/compositor path | `0` | CI static scan in `W0`/`W1` |
| Display cadence fallback (120 / 90 / 60 Hz) | Clean | Mock display-mode negotiation unit tests |

## 5. Consequences

- **Positive:** Rock-solid head tracking even during 24/30 fps cinema, heavy depth inference, or chunk reloads; single-pass warp saves GPU fill-rate and battery.
- **Negative / Risk:** Shared EGL context ownership requires strict fence lifecycle discipline and careful driver-quirk gating for front-buffer mode. Mitigated by deterministic ring-buffer unit tests and safe default buffering.
