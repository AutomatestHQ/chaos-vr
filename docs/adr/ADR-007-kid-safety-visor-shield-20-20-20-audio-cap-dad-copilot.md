<!-- SPDX-License-Identifier: MIT -->
# ADR-007: 5 s Visor Touch-Shield, 20-20-20 Voxel Emerald Rest Timer, 82 dBA Cap & ChaosControl mTLS Dad Co-Pilot

- **Status:** Accepted
- **Date:** 2026-12-27
- **Wave:** `W6` ([`[CVR-W6-E1]`](https://github.com/AutomatestHQ/chaos-vr/issues?q=CVR-W6-E1))
- **Depends On:** `W2` ([ADR-003](ADR-003-sgsr-4k-prewarp-optical-flow-thermal-governor.md)), `W3` ([ADR-004](ADR-004-litert-qnn-depth-anything-v2-live-3d-rog-baker.md)), `W4` ([ADR-005](ADR-005-media3-lgpl-ffmpeg-resonance-hrtf-widevine-tiers.md)), `W5` ([ADR-006](ADR-006-cc0-voxel-bastion-and-9-offline-cas-vr-worlds.md))
- **License Boundary:** First-party `MIT`, reusing [`AutomatestHQ/chaos-control`](https://github.com/AutomatestHQ/chaos-control) zero-trust contract (`MIT`)

## 1. Context

Standard mobile VR apps leak kids out to Android settings via accidental screen-edge touches on headset clips, lack mandatory visual-break reminders, allow unsafe headphone loudness spikes, and force parents to pull the visor off every time the child asks to pause, switch worlds, or adjust comfort.

## 2. Decision

ChaosVR integrates four non-bypassable **Kid Safety** protections and a zero-trust **ChaosControl mTLS Dad Co-Pilot**:

1. **5-Second Visor Touch-Shield:**
   - Runs in `IMMERSIVE_STICKY` with screen-edge capacitive deadzones (ignoring visor-clip/strap ghost touches).
   - Exiting VR or opening parent settings requires either:
     - Holding the center exit hotspot continuously for **`5.0 s`** with a clear circular progress ring (**`#64748B`** neutral track, **`#4ADE32`** Voxel Emerald fill, **`#C4162A`** Cyber Garnet abort flash if released early), OR
     - A 3-finger parent chord, OR
     - Remote unlock/stop from the paired **ChaosControl Dad Co-Pilot**.
   - Back/gesture swipes are absorbed while shielded (always reversible via the 5 s hold or physical power button — never locks the OS).

2. **20-20-20 Voxel Emerald Rest Timer:**
   - Every **`20 minutes`** of active VR display, gently fades into **`09-zen-lantern-courtyard`** (ADR-006) or a `#0F172A` Stealth Obsidian horizon card displaying a calm **`#3C8527` / `#4ADE32` Voxel Emerald** 20-second countdown inviting the child to remove the visor or focus on an optical-infinity (`>= 20 ft`) target.
   - Configurable **session/daily hard cap** (`20`, `30`, or `40 min`, parent-controlled).
   - Kid UI cannot disable, silence, or skip the rest timer; Dad Co-Pilot can trigger an early break, extend once if desired, or end the session.

3. **`82 dBA` Acoustic Safety Cap (Post-HRTF DSP Sink):**
   - Single mandatory final output stage downstream of Resonance 5.1 HRTF (ADR-005) and all world SFX (ADR-006): no audio path may bypass it.
   - Combines:
     - Android hardware stream volume state,
     - Configured headphone sensitivity profile (conservative **`100 dB/mW`** uncalibrated default),
     - **ITU-R BS.1770** short-term loudness governor, and
     - **True-peak brickwall limiter**.
   - Hard-caps estimated SPL at **`<= 82 dBA`** (aligned with pediatric listening guidance). Parent UI may select a verified lower-sensitivity headphone profile only via explicit parent unlock.

4. **ChaosControl mTLS Dad Co-Pilot (Zero-Trust Remote):**
   - Reuses **`AutomatestHQ/chaos-control`** cryptographic primitives (`ADR-001`, `ADR-003`, `ADR-005`, `ADR-009`):
     - Pairwise **`TLSv1.3`** mutual authentication with dual-pin leaf-SPKI verification (`chain.length == 1`, `BasicConstraints CA:FALSE`, constant-time `{current_sha256, next_sha256}` match, zero public CA fallback).
     - **`ChaosEnvelope v3`** signed & encrypted commands (`ECDSA-P256 + HKDF-SHA256 + AES-256-GCM`) with monotonic replay sequence rejection.
     - **`MAX_APPROVALS = 1`** upfront pairing lease (zero mid-run approval popups, zero plaintext LAN broadcasts, zero unauthenticated mDNS control endpoints).
     - **Strict privacy floor:** Zero camera feed, zero microphone eavesdropping, zero external telemetry.
   - **Scoped Remote Command Allowlist:**
     - `media.select` / `media.transport` (`play`, `pause`, `seek`, `stop`)
     - `world.switch` (`01`..`09` + `voxel-bastion`)
     - `comfort.set_ipd` (clamped `50.0–70.0 mm`)
     - `comfort.set_parallax` (clamped `0.0°–1.5°`)
     - `audio.set_volume_cap` (clamped `<= 82 dBA`)
     - `tracking.recenter`
     - `safety.trigger_rest` / `safety.end_session`
     - `telemetry.get_status` (low-bandwidth: active mode, thermal tier from ADR-003, timer remaining, battery %, estimated dBA, FPS/ATW health)
   - Unknown or out-of-range commands fail closed with typed error receipts.

## 3. UI Palette Compliance (Caliber v2.0 + Voxel Emerald)

All safety overlays use `#0F172A` background, `#162033` elevated cards, `#64748B` WCAG 2.2 SC 1.4.11 focus/button framing (`3.75:1` on `#0F172A`), `#FFFFFF` primary text, `#3C8527`/`#4ADE32` Voxel Emerald timers/confirmations, and `#C4162A` Cyber Garnet abort/critical alerts (framed with `#64748B` or `#FFFFFF` on dark surfaces). `0% #005596`.

## 4. Acceptance Targets & Verification

| Metric | Target | Verification Method |
| :--- | :---: | :--- |
| Touch-shield hold threshold | Exact `5.0 s` ± `100 ms`; early release aborts | State-machine unit tests |
| 20-20-20 skip from kid UI | Impossible (`0` bypass paths) | Policy + UI integration test |
| Audio bus peak/short-term SPL | `<= 82 dBA` at `100 dB/mW` default | Synthetic full-scale `0 dBFS` sine/pink-noise DSP test |
| Unpaired / wrong-SPKI mTLS client | Rejected (`TLS` handshake / envelope fail) | Negative cryptographic unit tests |
| Out-of-range Co-Pilot commands (`ipd=75`, `parallax=2.5`, `cap=95`) | Rejected fail-closed | Allowlist validation unit tests |
| Camera / mic permissions requested | `0` | AndroidManifest CI check |

## 5. Consequences

- **Positive:** Gives parents effortless, private, zero-trust control while protecting children's eyes, ears, and focus automatically — even completely offline.
- **Negative / Risk:** Uncalibrated headphones can vary from the `100 dB/mW` assumption; conservative default errs quietly on the side of safety until a parent enters the exact headphone spec.
