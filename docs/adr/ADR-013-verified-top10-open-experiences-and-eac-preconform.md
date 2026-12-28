<!-- SPDX-License-Identifier: MIT -->
# ADR-013: Verified Top-10 Open-Licensed Sample Videos/Experiences & Companion EAC/MV-HEVC Pre-Conform

- **Status:** Accepted (`Wave W8` / `[CVR-OMNI-EXP-E1]`)
- **Context:** Relying solely on third-party YouTube IDs via `yt-dlp` causes bot/PO-token failures, uninspected `EAC` projection mismatches, and opaque audio copyright traps (e.g., NASA SVS `#13733` Bennu visuals are Public Domain, whereas its background music track is licensed from Universal Production Music).
- **Decision:**
  1. Ship a deterministic **Verified Top-10 Open-License & Multi-Modality Master Showcase** (`omni_experiences_catalog.py` + `OmniExperienceModality.kt`) spanning NASA SVS/JPL Public Domain 360 astronomy/Mars missions, NOAA 360 marine sanctuary dive, ESA ISS Columbus 360 tour, Blender Studio `CC-BY-3.0`/`CC-BY-4.0` cinema/RGB-D depth/3D SBS benchmarks (*Spring*, *Wing It!*, *Big Buck Bunny*, *Charge*), and built-in `10-emerald-sky-coaster` + interactive Starlight Planetarium / FOA Safari.
  2. Enforce `strip_licensed_music=True` on SVS `#13733` Bennu during Companion ingest (`-an` or clean-room `CC0-1.0` Zen pad mux) and auto-detect `eac`, `dfisheye`, and `mv-hevc` streams via `ffprobe` to emit pre-conformed `hvc1` MP4s (`v360=eac:equirect`, `v360=dfisheye:equirect:ih_fov=180:iv_fov=180:h_fov=180`, `[0:v:view:0][0:v:view:1]hstack`).
