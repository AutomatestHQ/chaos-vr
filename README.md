<div align="center">

<p align="center">
  <a href="https://github.com/AutomatestHQ/chaos-vr#gh-light-mode-only"><img src="docs/brand/chaos-vr-lockup-light.svg#gh-light-mode-only" alt="Chaos VR" width="257" height="72"></a><a href="https://github.com/AutomatestHQ/chaos-vr#gh-dark-mode-only"><img src="docs/brand/chaos-vr-lockup-dark.svg#gh-dark-mode-only" alt="Chaos VR" width="257" height="72"></a>
  <br>
  <sub>by <a href="https://www.automatest.org/"><strong>Automatest</strong></a></sub>
</p>

<p align="center">
  <strong>120 Hz open-source VR cinema for Android and iOS.</strong><br>
  CardoO VR Max 40 mm pre-warp optics, live W8A16 2D-to-3D depth, offline CAS worlds, native <code>xtool</code> iOS builds, and COPPA-safe Kid Safety Guard.
</p>

<p align="center">
  <a href="https://github.com/AutomatestHQ/chaos-vr/actions/workflows/ci.yml"><img src="https://img.shields.io/github/actions/workflow/status/AutomatestHQ/chaos-vr/ci.yml?branch=main&style=flat-square&labelColor=0F172A&label=ci" alt="CI"></a>
  <a href="#caliber-design-system-v21--voxel-emerald"><img src="https://img.shields.io/badge/design-Voxel%20Emerald-3C8527?style=flat-square&labelColor=0F172A" alt="Design System"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-MIT-526378?style=flat-square&labelColor=0F172A" alt="License"></a>
  <a href="https://www.automatest.org/"><img src="https://img.shields.io/badge/ecosystem-Automatest-C4162A?style=flat-square&labelColor=0F172A" alt="Automatest Ecosystem"></a>
</p>

<p align="center">
  <a href="https://raw.githubusercontent.com/AutomatestHQ/.github/81038a2463cdfbf7af0df011f43d6778f7169019/profile/assets/heroes/chaos-vr/hero-light.gif#gh-light-mode-only"><img src="https://raw.githubusercontent.com/AutomatestHQ/.github/81038a2463cdfbf7af0df011f43d6778f7169019/profile/assets/heroes/chaos-vr/hero-light.gif#gh-light-mode-only" alt="Chaos VR live workflow demo" width="820" height="461"></a><a href="https://raw.githubusercontent.com/AutomatestHQ/.github/81038a2463cdfbf7af0df011f43d6778f7169019/profile/assets/heroes/chaos-vr/hero-dark.gif#gh-dark-mode-only"><img src="https://raw.githubusercontent.com/AutomatestHQ/.github/81038a2463cdfbf7af0df011f43d6778f7169019/profile/assets/heroes/chaos-vr/hero-dark.gif#gh-dark-mode-only" alt="Chaos VR live workflow demo" width="820" height="461"></a>
</p>

</div>

## Quickstart

### Deterministic (1-liner)

```bash
git clone https://github.com/AutomatestHQ/chaos-vr.git && cd chaos-vr && python3 scripts/install_and_sign.py
```

<details>
<summary>Windows PowerShell</summary>

```powershell
$ErrorActionPreference='Stop'; git clone https://github.com/AutomatestHQ/chaos-vr.git; if ($LASTEXITCODE -eq 0) { Set-Location chaos-vr; if (Get-Command py -ErrorAction SilentlyContinue) { py -3 scripts/install_and_sign.py } else { python scripts/install_and_sign.py } }
```

</details>

> Already inside a cloned repo? Run `python3 scripts/install_and_sign.py` (or `./scripts/install_companion_and_mobile.sh` / `.\scripts\install_companion_and_mobile.ps1`). Supports `--mode baker|apk|ipa|baker-apk|all`, `--non-interactive`, `--dry-run`, and `--json`. On Windows/WSL2, attach your iPhone via `usbipd-win` (`usbipd attach --wsl --busid <ID>`) or forward `USBMUXD_SOCKET_ADDRESS`.

### Agentic (1-liner)

```text
Clone https://github.com/AutomatestHQ/chaos-vr (or use my current checkout), run `python3 scripts/install_and_sign.py --dry-run --json` first to inspect my OS and missing prerequisites, then guide me step-by-step in plain baby steps—asking ONLY for the minimum missing values (kept strictly local, never committed)—to set up the Chaos VR ROG Companion Baker and install/sign the Android APK or sideload the SHA-256-verified iOS .ipa via xtool without needing Xcode.xip.
```

> **Status:** Active CalVer releases (`1.<YYYYMMDD>.<INDEX>`) shipping zero-secret Android `.apk`, native **`xtool` iOS `.ipa`** (`ios-player/`, `DTPlatformName=iphoneos`, strict COPPA zero mic/camera/tracking), and deterministic **ROG Companion Baker** archives. Zero binary blobs, zero ML weights, zero Mojang/Minecraft IP, zero Apple `Xcode.xip`, and zero DRM bypass logic in this repository.

## End-to-End Architecture

```mermaid
flowchart TD
  subgraph Sources["Media & Content Sources"]
    S1["Media3 (ExoPlayer) + dynamic LGPL FFmpeg (.so, --disable-gpl)"]
    S2["Widevine L1/L3 via EGL_EXT_protected_content (Tier B, fail-closed)"]
    S3["Voxel Bastion (CC0) + 9 offline CAS 60 fps worlds (<= 150 MB)"]
  end

  subgraph Depth["Enhancement & Depth Plane (Tier A unprotected only)"]
    D1["Depth-Anything-V2-Small (W8A16) LiteRT/QNN HTP + GPU FP16 (<= 1.5 deg parallax)"]
    D2["ROG Companion Baker (.cvr3d sidecar) + optical-flow fill + cut guard"]
    D3["Qualcomm SGSR v1/v2 4K pre-warp upscaling"]
    D1 --> D2 --> D3
  end

  subgraph Compositor["Dual-Context GLES 3.2 + 120 Hz ATW Compositor (ADR-001, ADR-002)"]
    C1["HIGH-priority ATW thread + MEDIUM producer (EGLSyncKHR)"]
    C2["CardoO VR Max 40 mm Brown-Conrady 64x64 mesh + RGB CA + 50-70 mm IPD"]
    C3["200 Hz GAME_ROTATION_VECTOR + gyro lead (8-14 ms) + ADPF 4-tier thermal governor"]
  end

  subgraph Safety["Audio, Kid Safety Guard & Remote Co-Pilot (ADR-005, ADR-007)"]
    A1["Resonance 5.1/7.1 head-tracked HRTF -> ITU-R BS.1770 82 dBA cap"]
    A2["5.0 s visor touch-shield + 20-20-20 Voxel Emerald rest timer"]
    A3["Chaos Control TLSv1.3 dual-pin leaf-SPKI + ChaosEnvelope v3 Co-Pilot"]
  end

  S1 --> Depth
  S3 --> Depth
  S2 --> Compositor
  Depth --> Compositor
  Compositor --> Safety
```

## Caliber Design System v2.1 + Voxel Emerald

Chaos VR follows **Caliber Design System v2.1** (`caliber-v1`, obsidian-first dark mode) extended with the **Voxel Emerald** product accent (zero Krypton Sapphire, reserved strictly for `SHAFT` and `Automatest`):

| Token | Hex | Role & Usage Rule |
| :--- | :---: | :--- |
| Stealth Obsidian | `#0F172A` | Primary dark-mode canvas, cinema theater & 20-20-20 rest background |
| Elevated Surface | `#162033` | Elevated dark cards, bars & modal panels |
| Decorative Hairline | `#334155` | Non-interactive dark dividers and subtle container outlines |
| Interactive Focus Stroke | `#64748B` | WCAG 2.2 SC 1.4.11 interactive/focus boundary (`3.75:1` on `#0F172A`, `3.42:1` on `#162033`) |
| Calm Canvas | `#FFFFFF` | Light-mode canvas and primary text on `#0F172A` (`17.85:1`) |
| Light Keyline | `#CBD5E1` | Light-mode structural keyline |
| Deep Navy | `#00335C` | Light-mode structural steel & compact badge discs only |
| Cyber Garnet | `#C4162A` | Chaos* safety/abort/critical alerts (pair with `#64748B` or `#FFFFFF` framing on dark surfaces) |
| Anodized Titanium | `#526378` | Chaos* machined metallic secondary accent (decorative hairlines/labels) |
| Voxel Emerald (Primary) | `#3C8527` | Chaos VR brand fill, primary action, bastion blocks & epic accent |
| Voxel Emerald (Luminous) | `#4ADE32` | Active beacon, confirmation ring, 20-20-20 optical-infinity rest timer on `#0F172A` |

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
| `W0` | `[CVR-W0-E1]` | Android NDK/CMake/Gradle scaffold, Caliber v2.1 + Voxel Emerald CI gate, SPDX/LGPL audit & CAS verifier | Unblocked (Root) |
| `W1` | `[CVR-W1-E1]` | Dual-context GLES 3.2 + 120 Hz ATW, CardoO 40 mm mesh, 50–70 mm IPD & 200 Hz IMU (`ADR-001`, `ADR-002`) | `W0` |
| `W2` | `[CVR-W2-E1]` | Qualcomm SGSR v1/v2 4K pre-warp, optical-flow frame fill & ADPF 4-tier thermal governor (`ADR-003`) | `W0`, `W1` |
| `W3` | `[CVR-W3-E1]` | LiteRT/QNN `Depth-Anything-V2-Small` W8A16 (`<= 1.5°` parallax) & ROG Companion Baker (`ADR-004`) | `W1`, `W2` |
| `W4` | `[CVR-W4-E1]` | Media3 + dynamic LGPL FFmpeg, Resonance 5.1 HRTF & Widevine `EGL_EXT_protected_content` tiers (`ADR-005`) | `W1` |
| `W5` | `[CVR-W5-E1]` | CC0 Voxel Bastion (1-button Survival Night) & 9 offline CAS 60 fps VR worlds (`ADR-006`) | `W0` |
| `W6` | `[CVR-W6-E1]` | 5 s visor touch-shield, 20-20-20 Emerald rest timer, 82 dBA cap & Chaos Control mTLS Dad Co-Pilot (`ADR-007`) | `W2`, `W3`, `W4`, `W5` |
| Meta | `[CVR-ROADMAP]` | Master roadmap & wave execution DAG tracker | Unblocked (Tracker) |

Dependency DAG: `W1 <- W0`, `W2 <- W0 + W1`, `W3 <- W1 + W2`, `W4 <- W1`, `W5 <- W0`, `W6 <- W2 + W3 + W4 + W5`.

## Documentation & Ecosystem

**For AI Agents & Maintainers:** [llms.txt](llms.txt) · [AGENTS.md](AGENTS.md) · [Signing & Release](docs/SIGNING_AND_RELEASE.md) · [Automatest Docs Portal](https://docs.automatest.org/llms.txt)

[Releases](https://github.com/AutomatestHQ/chaos-vr/releases) · [License](LICENSE) · [NOTICE.md](NOTICE.md) · [Chaos Control](https://github.com/AutomatestHQ/chaos-control) · [AutomatestHQ](https://github.com/AutomatestHQ) · [automatest.org](https://www.automatest.org/)
