<p align="left">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/brand/chaos-vr-lockup-dark.svg">
    <source media="(prefers-color-scheme: light)" srcset="docs/brand/chaos-vr-lockup-light.svg">
    <img alt="Chaos VR" src="docs/brand/chaos-vr-lockup-light.svg" height="64">
  </picture>
</p>

# Chaos VR (by Automatest)

Open-source **MIT** Android Cardboard & **iOS 17+ (`xtool` SwiftPM `.ipa`)** VR cinema, **120 Hz** Asynchronous TimeWarp (ATW) compositor, **CardoO VR Max** `40 mm` pre-warp optics & kid-safe `50–70 mm` IPD engine, Qualcomm **SGSR v1/v2** pre-warp upscaling, live **W8A16 LiteRT/QNN** 2D-to-3D depth synthesis (`<= 1.5°` parallax) + **ROG Companion Baker**, **Media3** + dynamically linked **LGPL FFmpeg** + **Resonance 5.1 HRTF** + compliant **Widevine `EGL_EXT_protected_content`**, clean-room **CC0 Voxel Bastion** + **9 offline CAS 60 fps VR worlds**, and **Kid Safety Guard** paired with **ChaosControl mTLS Dad Co-Pilot**.

> **Status:** Active CalVer releases (`1.<YYYYMMDD>.<INDEX>`) shipping zero-secret Android `.apk`, native **`xtool` iOS `.ipa`** (`ios-player/`, `DTPlatformName=iphoneos`, strict COPPA zero mic/camera/tracking), and deterministic **ROG Companion Baker** archives. Zero binary blobs, zero ML weights, zero Mojang/Minecraft IP, zero Apple `Xcode.xip`, and zero DRM bypass logic in this repository.

## Live Demo (Android & iOS)

| Android (OnePlus 13) | iOS (iPhone Simulator · xtool) |
| :---: | :---: |
| ![Chaos VR Android live demo on OnePlus 13](docs/media/android-demo.gif) | ![Chaos VR iOS live demo on iPhone Simulator](docs/media/ios-demo.gif) |
| Live 120 Hz GLES 3.2 offline CAS worlds (`Voxel Bastion`, `Starlight Dome`, `Coral Lagoon`, `Emerald Canopy`) & CardoO VR Max stereoscopic pre-warp ([static preview](docs/media/android-preview.png)) | Native SwiftUI Caliber v2.1 + Voxel Emerald dashboard, ADR-007 & COPPA Safety Guard (`82 dBA`, `0 Mic/Cam`), acoustic presets & 20s Eye-Rest Sanctuary ([static preview](docs/media/ios-preview.png)) |

## Quick Start — Interactive Setup & Signing (Linux / macOS / Windows+WSL2)

Run one command to interactively install the **ROG Companion Baker**, install or sign the **Chaos VR** Android APK (`adb install -r`), or sideload the SHA-256-verified iOS `.ipa` via **`xtool`** (`xtool auth && xtool install <ipa>` — **zero Apple `Xcode.xip` required**!):

**Linux / macOS / WSL2 (single-line deterministic command):**

```bash
git clone https://github.com/AutomatestHQ/chaos-vr.git && cd chaos-vr && python3 scripts/install_and_sign.py
```

**Windows PowerShell (single-line deterministic command):**

```powershell
$ErrorActionPreference='Stop'; git clone https://github.com/AutomatestHQ/chaos-vr.git; if ($LASTEXITCODE -eq 0) { Set-Location chaos-vr; if (Get-Command py -ErrorAction SilentlyContinue) { py -3 scripts/install_and_sign.py } else { python scripts/install_and_sign.py } }
```

> Already inside a cloned repo? Run `python3 scripts/install_and_sign.py` (or `./scripts/install_companion_and_mobile.sh` / `.\scripts\install_companion_and_mobile.ps1`). Supports `[1] ROG Companion Baker`, `[2] Signed Android APK`, `[3] Signed iOS IPA`, `[4] Companion Baker + Android APK`, `[5] All`, plus `--non-interactive`, `--dry-run`, and `--json`. On Windows/WSL2, attach your iPhone via `usbipd-win` (`usbipd attach --wsl --busid <ID>`) or forward `USBMUXD_SOCKET_ADDRESS`.

**Single-line baby-steps agentic prompt (paste into any AI coding agent):**

```text
Clone https://github.com/AutomatestHQ/chaos-vr (or use my current checkout), run `python3 scripts/install_and_sign.py --dry-run --json` first to inspect my OS and missing prerequisites, then guide me step-by-step in plain baby steps—asking ONLY for the minimum missing values (kept strictly local, never committed)—to set up the Chaos VR ROG Companion Baker and install/sign the Android APK or sideload the SHA-256-verified iOS .ipa via xtool without needing Xcode.xip.
```

## End-to-End Architecture

```text
+-------------------------------------------------------------------------+
|  Media & Content Sources                                                |
|  - Media3 (ExoPlayer) + dynamic LGPL FFmpeg (.so, --disable-gpl)       |
|  - Widevine L1/L3 via EGL_EXT_protected_content (Tier B, fail-closed)   |
|  - Voxel Bastion (CC0 1-button) + 9 offline CAS 60fps worlds (<=150MB)  |
+-------------------+---------------------------------+-------------------+
                    | (Tier A unprotected only)       | (Tier B protected)
                    v                                 |
+-----------------------------------------+           |
|  Enhancement & Depth Plane              |           |
|  - Depth-Anything-V2-Small (W8A16)      |           |
|    LiteRT/QNN HTP + GPU FP16 fallback   |           |
|    <= 1.5 deg parallax (1.0 deg default)|           |
|  - ROG Companion Baker (.cvr3d sidecar) |           |
|  - Optical-flow frame fill + cut guard  |           |
|  - Qualcomm SGSR v1/v2 pre-warp 4K      |           |
+-------------------+---------------------+           |
                    v                                 v
+-------------------------------------------------------------------------+
|  Dual-Context GLES 3.2 + 120Hz ATW Compositor (ADR-001, ADR-002)        |
|  - HIGH-priority ATW thread + MEDIUM-priority producer (EGLSyncKHR)     |
|  - CardoO VR Max 40mm Brown-Conrady 64x64 mesh + RGB CA + 50-70mm IPD   |
|  - 200Hz TYPE_GAME_ROTATION_VECTOR + gyro lead prediction (8-14 ms)     |
|  - ADPF 4-tier thermal governor (<39 / 39-41 / 41-43 / >=43 C)          |
+-------------------------------------------------------------------------+
|  Audio & Kid Safety Guard + Remote Co-Pilot (ADR-005, ADR-007)          |
|  - Resonance 5.1/7.1 head-tracked HRTF -> ITU-R BS.1770 82 dBA cap      |
|  - 5.0 s visor touch-shield + 20-20-20 Voxel Emerald rest timer         |
|  - ChaosControl TLSv1.3 dual-pin leaf-SPKI + ChaosEnvelope v3 Co-Pilot  |
+-------------------------------------------------------------------------+
```

## Caliber Design System v2.1 + Voxel Emerald

Chaos VR follows **Caliber Design System v2.1** (`caliber-v1`, obsidian-first dark mode) extended with the **Voxel Emerald** product accent (`0% #005596` Krypton Sapphire — strictly reserved for `SHAFT` and `Automatest`):

| Token | Hex | Role & Usage Rule |
| :--- | :---: | :--- |
| Stealth Obsidian | `#0F172A` | Primary dark-mode canvas, cinema theater & 20-20-20 rest background |
| Elevated Surface | `#162033` | Elevated dark cards, bars & modal panels |
| Decorative Hairline | `#334155` | Non-interactive dark dividers and subtle container outlines |
| Interactive Focus Stroke | `#64748B` | WCAG 2.2 SC 1.4.11 interactive/focus boundary (`3.75:1` on `#0F172A`, `3.42:1` on `#162033`) |
| Calm Canvas | `#FFFFFF` | Light-mode canvas and primary text on `#0F172A` (`17.85:1`) |
| Light Keyline | `#CBD5E1` | Light-mode structural keyline |
| Deep Navy | `#00335C` | Light-mode structural steel & compact badge discs only (never dark-mode background slabs) |
| Cyber Garnet | `#C4162A` | Chaos* safety/abort/critical alerts (pair with `#64748B` or `#FFFFFF` framing on dark surfaces) |
| Anodized Titanium | `#526378` | Chaos* machined metallic secondary accent (decorative hairlines/labels) |
| Voxel Emerald (Primary) | `#3C8527` | Chaos VR brand fill, primary action, bastion blocks & epic accent |
| Voxel Emerald (Luminous) | `#4ADE32` | Active beacon, confirmation ring, 20-20-20 optical-infinity rest timer on `#0F172A` |

> **Color-Partition Law:** `#005596` is forbidden in Chaos VR UI, code, SVGs, and GitHub labels (`0% #005596`). All 32 legacy Caliber hexes are banned by CI gate in Wave `W0` (`[CVR-W0-E1]`).

## Architecture Decision Records (`ADR-001`..`ADR-007`)

| ADR | Title | Primary Wave |
| :--- | :--- | :---: |
| [ADR-001](docs/adr/ADR-001-dual-context-gles32-120hz-atw.md) | Dual-Context GLES 3.2 & 120 Hz Asynchronous TimeWarp (ATW) Compositor | `W1` |
| [ADR-002](docs/adr/ADR-002-cardoo-vr-max-optics-kid-ipd-imu.md) | CardoO VR Max 40 mm Pre-Warp Optics, 50–70 mm Kid IPD & 200 Hz GameRotation IMU | `W1` |
| [ADR-003](docs/adr/ADR-003-sgsr-4k-prewarp-optical-flow-thermal-governor.md) | Qualcomm SGSR v1/v2 4K Pre-Warp Upscaling, Optical-Flow Frame Fill & ADPF Thermal Governor | `W2` |
| [ADR-004](docs/adr/ADR-004-litert-qnn-depth-anything-v2-live-3d-rog-baker.md) | LiteRT/QNN Depth-Anything-V2-Small W8A16 Live 2D-to-3D (`<= 1.5°` Parallax) & ROG Companion Baker | `W3` |
| [ADR-005](docs/adr/ADR-005-media3-lgpl-ffmpeg-resonance-hrtf-widevine-tiers.md) | Media3 + LGPL FFmpeg, Resonance 5.1 HRTF & Compliant `EGL_EXT_protected_content` Widevine Tiers | `W4` |
| [ADR-006](docs/adr/ADR-006-cc0-voxel-bastion-and-9-offline-cas-vr-worlds.md) | CC0 Clean-Room Voxel Bastion (1-Button Survival Night) & 9 Offline CAS 60 fps VR Worlds | `W5` |
| [ADR-007](docs/adr/ADR-007-kid-safety-visor-shield-20-20-20-audio-cap-dad-copilot.md) | 5 s Visor Touch-Shield, 20-20-20 Voxel Emerald Rest Timer, 82 dBA Cap & ChaosControl mTLS Dad Co-Pilot | `W6` |

## 7-Wave Execution Roadmap

| Wave | Epic Code | Scope | Blocked By |
| :---: | :--- | :--- | :--- |
| `W0` | `[CVR-W0-E1]` | Android NDK/CMake/Gradle scaffold, Caliber v2.0 + Voxel Emerald CI gate, SPDX/LGPL audit & CAS verifier | Unblocked (Root) |
| `W1` | `[CVR-W1-E1]` | Dual-context GLES 3.2 + 120 Hz ATW, CardoO 40 mm mesh, 50–70 mm IPD & 200 Hz IMU (`ADR-001`, `ADR-002`) | `W0` |
| `W2` | `[CVR-W2-E1]` | Qualcomm SGSR v1/v2 4K pre-warp, optical-flow frame fill & ADPF 4-tier thermal governor (`ADR-003`) | `W0`, `W1` |
| `W3` | `[CVR-W3-E1]` | LiteRT/QNN `Depth-Anything-V2-Small` W8A16 (`<= 1.5°` parallax) & ROG Companion Baker (`ADR-004`) | `W1`, `W2` |
| `W4` | `[CVR-W4-E1]` | Media3 + dynamic LGPL FFmpeg, Resonance 5.1 HRTF & Widevine `EGL_EXT_protected_content` tiers (`ADR-005`) | `W1` |
| `W5` | `[CVR-W5-E1]` | CC0 Voxel Bastion (1-button Survival Night) & 9 offline CAS 60 fps VR worlds (`ADR-006`) | `W0` |
| `W6` | `[CVR-W6-E1]` | 5 s visor touch-shield, 20-20-20 Emerald rest timer, 82 dBA cap & ChaosControl mTLS Dad Co-Pilot (`ADR-007`) | `W2`, `W3`, `W4`, `W5` |
| Meta | `[CVR-ROADMAP]` | Master roadmap & wave execution DAG tracker | Unblocked (Tracker) |

Dependency DAG: `W1 <- W0`, `W2 <- W0 + W1`, `W3 <- W1 + W2`, `W4 <- W1`, `W5 <- W0`, `W6 <- W2 + W3 + W4 + W5`.

## License & Clean-Room Provenance

- First-party code and documentation are released under the **MIT License** — Copyright (c) 2026 Automatest. See [LICENSE](LICENSE).
- Third-party attributions, dynamic LGPL-2.1+ FFmpeg boundaries, on-demand ML model hashes, and firewalled/prohibited components are documented in [NOTICE.md](NOTICE.md).
- Companion zero-trust control plane: [`AutomatestHQ/chaos-control`](https://github.com/AutomatestHQ/chaos-control) (`MIT`).
