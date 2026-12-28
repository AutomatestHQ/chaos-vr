<!-- SPDX-License-Identifier: MIT -->
# ADR-014: WCAG 2.3.1 Photosensitive Flash Clamp, Angular Comfort Vignette & Dad Co-Pilot Spectator Budget

- **Status:** Accepted (`Wave W8` / `[CVR-OMNI-EXP-E1]`)
- **Context:** Pediatric 10-year-old VR safety requires preventing photosensitive strobing (`> 3.0 Hz`), vection-induced cybersickness during fast yaw/coaster motion, and thermal throttling when mirroring a spectator view to Dad Co-Pilot.
- **Decision:**
  1. Clamp general scalar luminance reversals (`>= 0.10` normalized delta with darker anchor `< 0.80`, WCAG 2.3.1) strictly below `3` flashes per rolling `1.0 s` window in `WcagFlashLimiter` using extrema anchors (saturated-red RGB check queued for shader integration).
  2. Engage a smooth radial peripheral comfort vignette narrowing effective FOV from `100 deg` toward `55 deg` whenever angular speed crosses `45..110 deg/s` or linear acceleration crosses `2.5..8.5 m/s^2`, paired with `30/45 deg` snap-turns and `FOA` (`ACN-SN3D` 4ch) inverse head-quaternion audio rotation capped at `<= 82.0 dBA`.
  3. Cap phone-originated Dad Co-Pilot mono spectator mirroring to `854x480 @ 15 fps` (`<= 1.2 Mbps`, auto-dropping to `5 fps` on `AdpfThermalGovernor` `MODERATE` and `0 fps` on `SEVERE` or unknown telemetry).
