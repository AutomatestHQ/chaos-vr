<!-- SPDX-License-Identifier: MIT -->
# ADR-006: CC0 Clean-Room Voxel Bastion (1-Button Survival Night) & 9 Offline CAS 60 fps VR Worlds

- **Status:** Accepted
- **Date:** 2026-12-27
- **Wave:** `W5` ([`[CVR-W5-E1]`](https://github.com/AutomatestHQ/chaos-vr/issues?q=CVR-W5-E1))
- **Depends On:** `W0` (scaffold & CAS verifier)
- **License Boundary:** `CC0-1.0` / `MIT` clean-room only (`0` Mojang/Minecraft IP, `0` ads, `0` IAP, `0` network calls)

## 1. Context

A VR headset for children needs engaging offline experiences that work with **only a Cardboard 1-button trigger and gaze reticle**, run rock-solid at `>= 60 fps` (smoothed by 120 Hz ATW, ADR-001) without overheating, consume modest offline storage, and carry zero copyright risk, lootboxes, or online tracking.

## 2. Decision

ChaosVR ships a clean-room **`CC0-1.0` Content-Addressable Store (CAS)** (`<= 150 MB` total offline budget, SHA-256 verified) containing the flagship **Voxel Bastion** mini-game plus **9 offline 60 fps VR worlds**:

1. **Flagship Experience: Voxel Bastion (1-Button Survival Night):**
   - **Zero Mojang/Minecraft IP:** Original geometric palette (Stealth Obsidian `#0F172A` night sky, Timber/Stone neutrals, Voxel Emerald `#3C8527` / `#4ADE32` light beacons, Anodized Titanium `#526378` walls), original procedural soundscape, and original goofy blocky **Shadow Sprites** (non-violent — dissolve into emerald sparkles when illuminated).
   - **Pure 1-Button + Gaze Grammar:**
     - **Short tap:** Place block / harvest loose crystal / light a `#4ADE32` Voxel Emerald beacon at gaze reticle.
     - **Hold (`0.4 s`):** Comfort-vignetted smooth gaze locomotion (gradual peripheral vignette reduces vection sickness).
     - **Look down (`<= -60°`) + tap:** Cycle 3-slot diegetic hotbar (`Wall`, `Emerald Beacon`, `Pick`).
   - **Gameplay Loop:** Cozy 4-minute dusk-to-dawn bastion defense collecting emerald shards and lighting beacons before sunrise celebrates with lantern fireworks.
   - **C++20 / GLES 3.2 Voxel Engine:** Greedy-meshed `16 x 16 x 16` chunks with face culling, baked vertex ambient occlusion, single texture atlas, zero dynamic shadow maps (baked + emerald point-light approximation), locked to `>= 60 fps` with `<= 400k` visible triangles/eye.

2. **9 Offline CAS 60 fps VR Worlds:**

   | ID | World Slug | Visual Theme & Comfort Role | Target Budget (Triangles/Eye) |
   | :---: | :--- | :--- | :---: |
   | `01` | `01-caliber-obsidian-cinema` | Default private theater in `#0F172A` Stealth Obsidian, `#334155` acoustic baffles, `#3C8527`/`#4ADE32` aisle accents | `<= 120k` |
   | `02` | `02-starlight-observatory` | Glass dome under calm procedural constellation sky for space documentaries | `<= 180k` |
   | `03` | `03-coral-reef-sanctuary` | Sun-dappled shallow reef with gentle low-poly fish schooling & caustic shimmer | `<= 250k` |
   | `04` | `04-emerald-treehouse-canopy` | Breezy elevated forest deck lit by `#3C8527`/`#4ADE32` fireflies | `<= 260k` |
   | `05` | `05-alpine-aurora-cabin` | Warm timber hearth looking out at slow emerald aurora ribbons over snow peaks | `<= 200k` |
   | `06` | `06-dino-valley-overlook` | Safe high-ledge overlook with distant slow-moving stylized herbivores | `<= 300k` |
   | `07` | `07-orbital-station-cupola` | Curved planet-horizon cupola with subtle interior instrument glows (`#64748B` frames) | `<= 220k` |
   | `08` | `08-clockwork-toy-workshop` | Cozy miniature wood-and-brass gear room with gentle ticking spatial audio | `<= 280k` |
   | `09` | `09-zen-lantern-courtyard` | Calm stone garden & distant moonlit lake; **also serves as ADR-007's 20-20-20 optical-infinity rest sanctuary** | `<= 160k` |

3. **Offline SHA-256 CAS Storage Contract:**
   - Every mesh, texture atlas, shader pack, and procedural audio stem is indexed in `cas_manifest.json` keyed by SHA-256 digest (`<= 150 MB` total compressed on disk).
   - Loader verifies digest on first unpack/mount and fails closed to `01-caliber-obsidian-cinema` procedural fallback on corruption.
   - `0` network permissions required to load or play any world; `0` telemetry, ads, or in-app purchases.

## 3. Acceptance Targets & Verification

| Metric | Target | Verification Method |
| :--- | :---: | :--- |
| Total offline CAS pack footprint | `<= 150 MB` | CI manifest size check |
| SHA-256 verification coverage | `100%` of CAS objects | Corrupt-blob unit test triggers fail-closed fallback |
| World render cadence | `>= 60 fps` (120 Hz ATW) | GPU frame-time budget gate across all 9 worlds + Voxel Bastion |
| Greedy-mesher quad reduction | `>= 60%` vs naive cube mesh | C++ unit test on `16x16x16` fixtures |
| External IP / network calls | `0` | CI IP/keyword lint + offline-mode integration check |
| 1-button grammar coverage | Tap, `0.4 s` hold, `-60°` hotbar | Input state-machine unit tests |

## 4. Consequences

- **Positive:** Immediate offline family value right after install, completely copyright-clean, calm and non-addictive, and thermally efficient for mobile GPUs.
- **Negative / Risk:** Procedural/CC0 low-poly aesthetics prioritize clarity and comfort over photorealism — a deliberate trade-off for `60+ fps` enclosed-visor stability.
