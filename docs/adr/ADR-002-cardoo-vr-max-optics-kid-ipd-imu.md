<!-- SPDX-License-Identifier: MIT -->
# ADR-002: CardoO VR Max 40 mm Pre-Warp Optics, 50–70 mm Kid IPD & 200 Hz GameRotation IMU

- **Status:** Accepted
- **Date:** 2026-12-27
- **Wave:** `W1` ([`[CVR-W1-E1]`](https://github.com/AutomatestHQ/chaos-vr/issues?q=CVR-W1-E1))
- **Depends On:** `W0`, pairs directly with [ADR-001](ADR-001-dual-context-gles32-120hz-atw.md)
- **License Boundary:** First-party `MIT` (Android NDK `ASensorManager`)

## 1. Context

Generic Cardboard QR profiles assume adult interpupillary distances (`62–66 mm`) and often include magnet-sensitive rotation vectors (`TYPE_ROTATION_VECTOR`) that drift inside visors containing magnetic latches, nose-clips, or steel fasteners. For children (`50–58 mm` IPD), mis-centered lenses cause eye strain, diplopia, and vergence-accommodation conflict.

## 2. Decision

ChaosVR standardizes a first-class **CardoO VR Max 40 mm** optical profile, a continuous **50.0–70.0 mm kid-to-adult IPD engine**, and a **magnetometer-free 200 Hz IMU pipeline**:

1. **CardoO VR Max `40 mm` Lens Profile:**
   - Lens type: `40 mm` diameter biconvex/aspheric PMMA element, configurable calibrated screen-to-lens distance (`d_sl`, default `42.0 mm`), tray-to-bottom offset, and per-device FOV envelope.
   - Radial distortion modeled with the Brown-Conrady polynomial inverse mapping:
     $$r_d = r_u \cdot (1 + k_1 r_u^2 + k_2 r_u^4)$$
   - Lateral chromatic aberration corrected per RGB channel via independent scale factors $(c_R, c_G, c_B)$ evaluated in the same single fragment pass as ATW (ADR-001).
   - Baked into a **`64 x 64` vertices per eye** indexed triangle strip mesh whenever optical parameters or IPD change (never regenerated per frame).
   - Supports JSON import/export of alternate Cardboard-compatible lens profiles while defaulting to CardoO VR Max.

2. **Continuous `50.0–70.0 mm` Kid-Safe Software IPD Engine:**
   - Converts millimeters directly to exact screen pixels using `DisplayMetrics.xdpi` / `ydpi` (plus a per-phone credit-card/ruler DPI calibration override to counter inaccurate OEM `xdpi` values).
   - Enforces hard bounds `[50.0 mm, 70.0 mm]` in `0.5 mm` increments; **kid default preset: `54.0 mm`**.
   - **Center Septum Guard:** Dynamically clips inner eye viewports along the physical divider centerline so neither eye bleeds across the nasal septum at narrow `50 mm` or wide `70 mm` extremes.
   - **Optical-Infinity Comfort Plane:** Virtual cinema screens, UI HUDs, and 20-20-20 rest markers sit at `>= 2.0–4.0 m` virtual depth with stereo disparity clamped to `<= 1.5°` (aligning with ADR-004 and ADR-007).
   - Parent-locked adjustment via 5 s touch-shield exit menu or ChaosControl Dad Co-Pilot (ADR-007).

3. **200 Hz Magnetometer-Free IMU & Lead Prediction:**
   - Uses NDK `ASensorEventQueue` polling at `5000 µs` (`200 Hz`) with graceful rate negotiation down to the device maximum supported rate:
     - Primary orientation: `ASENSOR_TYPE_GAME_ROTATION_VECTOR` (6-DoF accel + gyro fusion, **zero magnetometer** to eliminate visor clip/latch yaw drift).
     - Angular velocity lead: `ASENSOR_TYPE_GYROSCOPE_UNCALIBRATED` (bias-compensated online) for forward pose prediction across **`8–14 ms`** to match display scanout time $t_{\text{scanout}}$ (ADR-001).
   - **Seated Recenter:** One-tap or Dad Co-Pilot yaw recenter aligns the virtual horizon forward without pitching away natural gravity tilt.
   - **Landscape Orientation Lock:** Locks sensor frame mapping to the headset's physical tray insertion side (left/right USB-C clearance) so flipped phone insertion remains upright.

## 3. Data & Calibration Persistence

Optical profile and calibrated `xdpi`/`ydpi` + IPD values persist in encrypted app-private storage (zero PII, zero network transmission). Changing IPD updates mesh uniforms and viewport scissor bounds in `< 1 ms` without tearing down EGL contexts.

## 4. Acceptance Targets & Verification

| Metric | Target | Verification Method |
| :--- | :---: | :--- |
| Distortion mesh resolution | `64 x 64` per eye (`>= 8,192` tris/eye) | Unit test on mesh generator |
| IPD bounds & step clamping | `[50.0, 70.0] mm`, `0.5 mm` step | Boundary + septum-clip unit tests |
| Static yaw drift (stationary near magnet) | `< 0.5° / 10 min` | Sensor replay bench test (no magnetometer path) |
| IMU delivery rate (capable SoC) | `200 Hz` (`5000 µs` period) | On-device NDK timestamp histogram |
| Prediction window | `8–14 ms` configurable | Analytic gyro-integration unit test |

## 5. Consequences

- **Positive:** Comfortable stereo fusion for children and adults alike; immune to visor magnets; zero runtime mesh rebuild overhead.
- **Negative / Risk:** Inaccurate vendor `xdpi`/`ydpi` metadata can shift apparent IPD by several millimeters until calibrated once via ruler/credit-card check. Mitigated by first-run parent calibration wizard.
