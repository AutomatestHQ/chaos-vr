<!-- SPDX-License-Identifier: MIT -->
# ADR-005: Media3 + LGPL FFmpeg, Resonance 5.1 HRTF & Compliant `EGL_EXT_protected_content` Widevine Tiers

- **Status:** Accepted
- **Date:** 2026-12-27
- **Wave:** `W4` ([`[CVR-W4-E1]`](https://github.com/AutomatestHQ/chaos-vr/issues?q=CVR-W4-E1))
- **Depends On:** `W1` ([ADR-001](ADR-001-dual-context-gles32-120hz-atw.md), [ADR-002](ADR-002-cardoo-vr-max-optics-kid-ipd-imu.md))
- **License Boundary:** First-party `MIT` + `Media3` (`Apache-2.0`) + dynamic `FFmpeg` (`LGPL-2.1-or-later`, `--disable-gpl --disable-nonfree`) + `Resonance Audio` (`Apache-2.0`)

## 1. Context

Families watch both unprotected home/LAN/open media (`MKV`, `AC-3`/`DTS`, `Opus`, `ASS` subtitles) and DRM-protected streaming content (Widevine L1/L3). Meanwhile, mixing GPL FFmpeg builds into an MIT app violates licensing, flat stereo headphones break spatial VR immersion, and any attempt to sample Widevine protected textures for neural depth or screenshots violates platform security contracts and hardware DRM guarantees.

## 2. Decision

ChaosVR standardizes a **Media3 + dynamically linked LGPL FFmpeg** decoder stack, **head-tracked Resonance 5.1/7.1 HRTF spatial audio**, and **strictly compliant two-tier Widevine handling**:

1. **Media3 Core & Dynamic LGPL-2.1+ FFmpeg Extension:**
   - Primary playback engine: **AndroidX Media3 (`ExoPlayer`)** preferring hardware `MediaCodec` video decoding (zero-copy `SurfaceTexture` / `AHardwareBuffer`).
   - Software codec fallback: Media3 FFmpeg extension compiled strictly with **`--disable-gpl --disable-nonfree --enable-shared --disable-static`** and distributed as replaceable dynamic `.so` libraries (zero `libx264`, `libx265`, `libfdk-aac`, or GPL flags).
   - Supports `AC-3`, `E-AC-3`, `DTS`, `Opus`, `FLAC`, `MKV` containers, and `ASS`/`SRT` timed subtitles rendered onto a world-space quad locked beyond `2.5 m` optical distance.
   - CI checks build configuration strings and packaged APK entries to enforce `LGPL-2.1-or-later` compliance (see [NOTICE.md](../../NOTICE.md)).

2. **Google Resonance Audio 5.1/7.1 Head-Tracked HRTF:**
   - Custom Media3 `AudioProcessor` intercepts decoded multi-channel PCM (`5.1`, `7.1`, stereo, mono).
   - Maps each discrete channel onto fixed virtual cinema speaker positions inside the world theater (e.g., `L/R ±30°`, `C 0°`, `Ls/Rs ±110°`, `LFE` non-directional low-pass bus).
   - Updates head rotation quaternion continuously from the **200 Hz IMU** (ADR-002) and synthesizes binaural stereo HRTF + subtle cinema early reflections (configurable dry/warm/hall presets).
   - Feeds output unconditionally into ADR-007's **`82 dBA` acoustic safety limiter** before reaching Android `AudioTrack`.

3. **Compliant Two-Tier Widevine DRM Contract (Zero Bypass):**

   | Capability | Tier A: Unprotected (Local / LAN / Open) | Tier B: Widevine L1 / L3 Protected |
   | :--- | :---: | :---: |
   | Media3 Hardware Playback & VR Cinema Quad | Enabled | Enabled (when `EGL_EXT_protected_content` supported) |
   | Resonance 5.1 HRTF + `82 dBA` Cap | Enabled | Enabled (post-decoder audio bus if unprotected PCM permitted by license) |
   | Qualcomm SGSR v1/v2 Pre-Warp | Enabled | **Disabled** unless executed inside hardware-isolated protected EGL context |
   | Optical-Flow Frame Fill (ADR-003) | Enabled | **Hard-disabled** |
   | Live 2D-to-3D Depth Ingest (ADR-004) | Enabled | **Hard-disabled (zero CPU/GPU readback)** |
   | Screenshots / Recording / Pixel Copy | Standard app policy | **Hard-disabled (`SurfaceView.setSecure(true)` + `FLAG_SECURE`)** |

   - **Tier B Hardware Isolation:** Uses `MediaDrm`, `EGL_PROTECTED_CONTENT_EXT` context and surface attributes, and `AHARDWAREBUFFER_USAGE_PROTECTED_CONTENT` so decrypted video frames never enter unprotected memory.
   - **Fail-Closed Fallback:** If the device GPU/driver lacks `EGL_EXT_protected_content`, ChaosVR displays an honest localized explanation card offering standard flat protected playback — **zero L1-to-L3 downgrades, zero DRM circumvention, zero `FLAG_SECURE` stripping**.

## 3. Acceptance Targets & Verification

| Metric | Target | Verification Method |
| :--- | :---: | :--- |
| FFmpeg GPL/nonfree symbols in APK | `0` | CI `avutil_configuration()` / `nm` audit |
| Dynamic `.so` linkage & relinking docs | Verified | `W0`/`W4` packaging gate |
| HRTF update latency vs IMU | `< 10 ms` audio block | Audio benchmark / ring-buffer test |
| Protected Tier B readback / depth ingest calls | `0` (fail-closed) | Automated DRM capability-mock unit test |
| Unsupported `EGL_EXT_protected_content` behavior | Honest fallback card, `0` crashes | Mock extension-absent test |
| Audio bypass around `82 dBA` cap | Impossible (single sink) | Signal-graph invariant test |

## 4. Consequences

- **Positive:** Plays virtually every family media container legally with theater-grade spatial audio while maintaining clean, auditable Widevine L1/L3 compliance.
- **Negative / Risk:** Protected Tier B disables live 2D-to-3D depth and optical flow by design — communicated honestly in UI so parents understand why.
