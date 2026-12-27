<!-- SPDX-License-Identifier: MIT -->
# ADR-003: Qualcomm SGSR v1/v2 4K Pre-Warp Upscaling, Optical-Flow Frame Fill & ADPF Thermal Governor

- **Status:** Accepted
- **Date:** 2026-12-27
- **Wave:** `W2` ([`[CVR-W2-E1]`](https://github.com/AutomatestHQ/chaos-vr/issues?q=CVR-W2-E1))
- **Depends On:** `W0`, `W1` ([ADR-001](ADR-001-dual-context-gles32-120hz-atw.md), [ADR-002](ADR-002-cardoo-vr-max-optics-kid-ipd-imu.md))
- **License Boundary:** First-party `MIT` + Qualcomm SGSR shader attribution (`BSD-3-Clause`, see [NOTICE.md](../../NOTICE.md))

## 1. Context

Cardboard lens magnification amplifies pixel shimmer, compression ringing, and low-resolution softness across the center `40°` of vision. Running native 4K stereo per eye through lens distortion exhausts mobile GPU bandwidth and triggers thermal throttling within 8–12 minutes inside an enclosed plastic visor. Upscaling **after** lens distortion ruins edge orientation and wastes cycles on black border regions.

## 2. Decision

ChaosVR places **Qualcomm SGSR v1/v2 upscaling strictly pre-warp**, adds lightweight **optical-flow frame fill**, and protects sustained comfort with an **ADPF 4-tier closed-loop thermal governor**:

1. **Strict Pre-Warp Pipeline Ordering:**
   ```text
   Source Frame (720p/1080p cinema or 0.5x–0.75x 3D world)
     -> [Optional] DIBR 2D-to-3D (ADR-004, Tier A only)
     -> [Optional] Optical-Flow Frame Fill (24/30->60, 60->120 Hz)
     -> Qualcomm SGSR v1 or v2 Upscale -> 4K-equivalent stereo intermediate (>= 1920x1920/eye target)
     -> Single-Pass ATW + CardoO 40mm Pre-Warp + RGB CA (ADR-001, ADR-002)
     -> Display Scanout
   ```
   - **SGSR v1 (Spatial, Single-Pass):** Edge-directed 2x spatial upscaler with controlled sharpening (no ringing overshoot). Default for 2D/3D cinema playback and thermal Tiers 1–2.
   - **SGSR v2 (Temporal, 2/3-Pass):** Temporal accumulation upscaler using Halton sub-pixel jitter, depth buffer, and velocity/motion vectors. Default for 3D VR worlds (ADR-006) at thermal Tier 0 on capable GPUs.
   - **Zero Post-Warp Upscale:** Upscaling never runs on already-distorted Cardboard framebuffers.

2. **Optical-Flow / Motion-Vector Frame Fill:**
   - Lightweight GLES compute/fragment pyramidal block-match flow generates intermediate frames (`24/30 -> 60 fps` cinema cadence, `60 -> 120 Hz` world smoothing) so motion remains fluid under 120 Hz ATW.
   - **Hard Scene-Cut Detector:** Computes normalized luma histogram / SAD delta between consecutive frames; cuts exceeding threshold bypass interpolation and duplicate cleanly to avoid ghost smears.
   - **Occlusion-Mask Fallback:** Bidirectional forward/backward consistency check blends back to nearest clean frame in high-disocclusion silhouettes.
   - Hard-disabled on Widevine Tier B protected surfaces (ADR-005) where pixel sampling is disallowed.

3. **ADPF 4-Tier Closed-Loop Thermal Governor:**
   - Drives real-time telemetry from Android `APerformanceHintManager` (session target duration reporting) and `AThermalManager` / skin-temperature readings (`°C`) with hysteresis (`±0.8°C`, minimum dwell `10 s`) to avoid oscillating quality:

   | Tier | Skin Temp Band | Render Scale | SGSR Mode | Optical Flow | Depth / World Cadence | Alerting |
   | :---: | :---: | :---: | :---: | :---: | :---: | :--- |
   | **0: NOMINAL** | `< 39.0°C` | `1.00x` | `v2` (worlds) / `v1` (cinema) | Enabled | Full (`60 Hz` world / `30–60 Hz` depth) | Normal status |
   | **1: LIGHT** | `39.0–41.0°C` | `0.85x` | `v1` | Enabled (`60 Hz` cap) | `30 Hz` depth | Passive telemetry |
   | **2: MODERATE** | `41.0–43.0°C` | `0.72x` | `v1` (low-sharp) | **Disabled** | `24–30 Hz` depth / `60 Hz` world | Subtle HUD badge |
   | **3: SEVERE / CRITICAL** | `>= 43.0°C` | `0.60x` | Bilinear fast | **Disabled** | **Depth paused (2D safe)** / ATW lock | Alert **Dad Co-Pilot** (ADR-007) + suggest break |

   - **Non-Negotiable Invariant:** ATW tracking lock (ADR-001) and Kid Safety limits (ADR-007) are **never** shed or degraded in any thermal tier.

## 3. Acceptance Targets & Verification

| Metric | Target | Verification Method |
| :--- | :---: | :--- |
| Pre-warp stage ordering | `SGSR -> ATW/Warp` strictly | Frame-graph topology unit test |
| SGSR v1 shader cost (1080p -> 4K eq, Adreno-class) | `< 2.5 ms` | GPU profiling pass |
| Scene-cut ghost frames | `0` on synthetic hard-cut sequence | Automated SSIM/SAD regression test |
| Thermal tier transition hysteresis | `±0.8°C` / `>= 10 s` dwell | Deterministic state-machine unit tests |
| ATW lock preserved at Tier 3 | `100%` | Fault-injected `>= 43.5°C` stress test |

## 4. Consequences

- **Positive:** Crisp text and edges through 40 mm PMMA lenses without draining battery or overheating inside sealed visors; smooth cinema motion with zero hard-cut smearing.
- **Negative / Risk:** SGSR v2 requires valid motion vectors/depth from 3D scenes; cinema falls back cleanly to SGSR v1. Uncalibrated OEM thermal sensors may lag real surface heat, so skin-temperature trend slope triggers proactive stepping.
