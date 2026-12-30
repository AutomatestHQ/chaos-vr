# ADR-020: Real-Time System Media Player Registration, 2D-to-Over-Under-3D DIBR Frame-Fill VSR & Dual-Mode Spatial Cinema Surround

- **Status:** Accepted (`Wave CMC`, `2026-12-29`)
- **Note on Prior ADR Numbering:** Reconciles the dual `ADR-018` numbering across `#59` (Nether & Ranged Combat) and `#81` (Stereo-Locked Post-FX) by reserving `ADR-020` cleanly for the Real-Time Cinema Media Core.

## Context

When tapping a local multi-gigabyte video file (such as a `9.21 GB` `Batman.V.Superman...AC5.1-[YTS.MX].mkv` file) in Android file managers, `org.automatest.chaosvr` was omitted from Android's `"Open with"` chooser sheet because `app/src/main/AndroidManifest.xml` lacked `ACTION_VIEW` video & `application/octet-stream` multi-dot `.mkv` intent filters. Once selected, the player must:

1. Open `> 4 GiB` `content://` / `file://` URIs with **zero temp-file copying** via 64-bit `ParcelFileDescriptor` (`androidx.media3:1.11.2`, `Apache-2.0`).
2. Identify 2D vs. 3D (`OU`, `SBS`, `VR180`, `360`) and active letterbox crop (`2.39:1` inside `16:9`) in **`< 50 ms`** via a 3-tier cascade (Matroska EBML `0x53B8` / MP4 `st3d`+`sv3d` -> filename tokens -> GPU half-frame correlation + border luma hysteresis).
3. Convert 2D videos in **real time** (`60 Hz` Android / `90 Hz` paired `rog` PCVR `<= 4,740 MiB` VRAM) into **Over-Under (`Top = Left Eye`, `Bottom = Right Eye`) 3D** via async `Depth-Anything-V2-Small` (`Apache-2.0`, `w8a16` QNN/ONNX or TensorRT FP16; `Base`/`Large`/`Giant` `CC-BY-NC-4.0` hard-firewalled) + Joint Bilateral Luma-Guided Upsampling + 2-Layer Foreground/Background Peel + Multi-Scale Push-Pull Disocclusion Frame-Filling + UV-seam-clamped `SGSR v1` / `FSR 1.0 EASU+RCAS` Super-Resolution.
4. Bypass the home lobby (`< 400 ms` Direct-to-Cinema fast-path), yaw-recenter the curved IMAX screen in front of the viewer, and render **True 5.1/7.1 Binaural HRTF Surround** (`SADIE II v2-2 KU100` `.sofa`, `Apache-2.0`) when `channels >= 6` or **Simulated Cinema Auditorium 7.1 Upmix** (energy-steered center dialogue lock + 90-degree quadrature Haas `14/22 ms` surrounds + 80 Hz Linkwitz-Riley LFE + dialogue-ducked `RT60 = 0.36 s` early/late reflections) when `channels < 6`.

## Decision & Invariants

- **3-Block `AndroidManifest.xml` Chooser Filter:** Separate local MIME (`video/*`, `video/x-matroska`, `application/x-matroska`), `application/octet-stream` (`android:host="*"` + API-31 `pathSuffix` + 7-dot `pathPattern`), and host-free `http`/`https` blocks on `singleTask` `CinemaPlayerActivity` alias targeting `MainActivity`.
- **Over-Under `v = 0.5` Seam Isolation:** Clamp Top-eye UV sampling to `[eps, 0.5 - eps]` and Bottom-eye UV sampling to `[0.5 + eps, 1.0 - eps]` during VSR & lens CA pre-warp so eyes never bleed across the stereo split.
- **Comfort & Safety Locks:** `max_disparity <= 1.5 deg` (W8), `flash_rate <= 3.0 Hz` (WCAG 2.3.1), `true_peak <= -1.0 dBTP`, `SPL <= 82.0 dBA`, `SPATIALIZATION_BEHAVIOR_NEVER` when internal HRTF is active, `0` `RECORD_AUDIO`, `0` network egress for local playback.
