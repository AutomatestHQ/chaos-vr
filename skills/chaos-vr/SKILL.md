---
name: chaos-vr
description: Build, bake, and verify Chaos VR OpenXR worlds, 72/90/120 Hz Quest 3 comfort gates, PlayStation CVRP streams, and Cinema 7.1 HRTF audio. Do not use for 2D web apps.
license: MIT
metadata:
  author: AutomatestHQ
  tags: [vr, openxr, quest3, coppa, caliber-v21, playstation-cvrp, spatial-media]
---

# Chaos VR OpenXR & Spatial Media Skill

Use this skill for `AutomatestHQ/chaos-vr` OpenXR scene baking, Quest 3 comfort validation, PlayStation CVRP streaming, and Cinema 7.1 spatial audio verification.

## Comfort, Frame Budget, and Safety Invariants

- **Quest 3 Refresh & ATW:** Target `72 / 90 / 120 Hz` ATW frame pacing with floor-truncated VSync budgets (`13.89 ms`, `11.11 ms`, `8.33 ms`).
- **Stereo Vergence & Disparity:** Keep interactive UI and hero depth inside `[0.45 m, 2.50 m]` with binocular disparity `<= 1.5 deg`.
- **Photosafety (WCAG 2.3.1):** Enforce flash frequency `<= 3.0 Hz` and honor `prefers-reduced-motion` (`0.0 Hz` flashing when enabled).
- **Spatial Audio (KU100 HRTF 7.1):** Render Cinema 7.1 HRTF surround at `<= 82.0 dBA` SPL with true peak `<= -1.0 dBTP` and integrated loudness centered at `-14.0 LUFS`.
- **COPPA Zero-Egress:** Strictly zero microphone, camera, contacts, location, ad-ID, or cloud-egress permissions (`scripts/ci/check_coppa_zero_egress.py`).
- **Workstation VRAM Governor:** Keep `rog` total scene VRAM `<= 4,740 MiB` during baking, avatar evaluation, and stereo playback.
- **PlayStation CVRP Streams:** Maintain deterministic CVRP frame delivery with bounded latency and clean-room SPDX compliance.

## Visual Identity (Caliber v2.1 + Voxel Emerald)

- Primary CTA / accent: `#3C8527` (`#FFFFFF` foreground text).
- Active beacon: `#4ADE32` on dark canvas `#0F172A`.
- Zero legacy Krypton Sapphire blue and zero legacy retired palette hex codes (`scripts/ci/check_brand_palette.py`).

## 4-Layer ISO 29119 VR Test Pyramid

Run all four verification layers through `vr_skill_evaluator_safety_gate.py`:

1. `L1_MATH` - Pure-stdlib comfort, vergence, disparity, palette, and SPDX math gates.
2. `L2_SHADER` - Headless shader, material, dielectric IOR, and optical invariant checks.
3. `L3_SCENE_90HZ` - Scene graph, VRAM ceiling (`<= 4,740 MiB`), and `90 Hz` frame-budget simulation.
4. `L4_DEVICE_ATW` - On-device Quest 3 ATW timing, audio SPL, and COPPA runtime confirmation.

## Security & Local Harness Rules

- Keep `.grok/config.toml` isolated: `respect_gitignore = true`, `worktree_inherits_main_approvals = false`, and all `[compat.claude]` / `[compat.cursor]` bridges set to `false`.
- Never commit secrets, keystores, binary blobs, ML weights, Mojang/Minecraft IP, or copyleft/non-commercial assets.
