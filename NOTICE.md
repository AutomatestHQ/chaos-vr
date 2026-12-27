<!-- SPDX-License-Identifier: MIT -->
# Third-Party Notices & Clean-Room Provenance (`AutomatestHQ/chaos-vr`)

ChaosVR is a **100% clean-room** MIT-licensed project by Automatest. Zero copyleft source lines are copied into this repository, zero Mojang/Minecraft intellectual property is referenced or reproduced, zero DRM bypass/circumvention logic exists, and zero binary ML model weights or opaque media blobs are committed to git.

## Component Attribution & SPDX Boundary Matrix

| Component | SPDX License | Linkage / Distribution Model | Role in ChaosVR |
| :--- | :--- | :--- | :--- |
| ChaosVR first-party source & ADRs | `MIT` | First-party source (`Copyright (c) 2026 Automatest`) | Compositor, optics, governors, voxel engine, safety shell, Dad Co-Pilot |
| AndroidX Media3 / ExoPlayer | `Apache-2.0` | Maven artifact (unmodified) | Playback engine, timeline, `AudioProcessor`, `MediaDrm` surface pipeline |
| FFmpeg (Media3 decoder extension) | `LGPL-2.1-or-later` | **Dynamic `.so` linkage only** (`--disable-gpl --disable-nonfree`); never statically linked into MIT objects | Software fallback codecs (AC-3, E-AC-3, DTS, Opus, FLAC, MKV, ASS) |
| Google Resonance Audio SDK | `Apache-2.0` | Source/Maven (unmodified) | Head-tracked 5.1/7.1 virtual speaker bed to binaural HRTF stereo |
| Google LiteRT (TensorFlow Lite Next) | `Apache-2.0` | Maven / AAR runtime | On-device inference host for 2D-to-3D depth synthesis |
| Qualcomm QNN / AI Engine Direct ABI | `Apache-2.0` (wrapper) | Dynamic load of vendor `libQnnHtp.so` on device; vendor `.so` binaries are **never** redistributed in this repo | Hexagon HTP/NPU acceleration delegate for W8A16 depth inference |
| Qualcomm Snapdragon Game Super Resolution (SGSR v1/v2) | `BSD-3-Clause` | Shader attribution (Qualcomm Innovation Center, Inc.) | Pre-warp spatial (v1) and temporal (v2) upscaling passes |
| Depth-Anything-V2-Small (runtime) / Large (ROG baker) | `Apache-2.0` | **On-demand download only** with pinned SHA-256 manifest; `0` weights stored in git | Monocular relative depth maps for DIBR `<= 1.5°` stereo synthesis |
| Voxel Bastion & 9 Offline CAS Worlds | `CC0-1.0` / `MIT` | Procedural generators + SHA-256 verified Content-Addressable Store (`<= 150 MB` offline) | Clean-room VR environments and 1-button Survival Night experience |
| ChaosControl Protocol (`AutomatestHQ/chaos-control`) | `MIT` | Shared specification (`ChaosEnvelope v3`, dual-pin `TLSv1.3` mTLS, `MAX_APPROVALS = 1`) | Zero-trust Dad Co-Pilot remote session & safety control |

## LGPL-2.1+ FFmpeg Compliance Obligations

1. FFmpeg shared libraries (`libavcodec.so`, `libavutil.so`, `libswresample.so`, etc.) MUST be built strictly with `--disable-gpl --disable-nonfree --enable-shared --disable-static`.
2. GPL-only encoders/decoders (`libx264`, `libx265`, `libxvid`, `libfdk-aac`, `gpl` postproc) are **hard-blocked** by CI inspection of `avutil_configuration()` / build logs (`[CVR-W0-E1]`, `[CVR-W4-E1]`).
3. Release artifacts bundle the exact FFmpeg version tag, configure flags, build scripts, and instructions enabling end users to replace/relink the dynamic `.so` files inside the APK (`LGPL-2.1` Section 6).
4. Corresponding FFmpeg source tarballs and patches (if any) are offered for at least 3 years alongside every binary release.

## On-Demand ML Weights & Content-Addressable Store (CAS)

- ML model files (`.tflite` / `.litertlm`) and optional `.cvr3d` pre-baked depth sidecars are excluded from git history and verified strictly by SHA-256 before loading.
- If a model file fails hash verification or belongs to an unknown origin, ChaosVR fails closed to standard 2D cinema mode without crashing or skipping checks.

## Firewalled / Explicitly Prohibited

The following are strictly excluded from ChaosVR source, dependencies, assets, and CI:

- **Copyleft VR engines & libraries:** GPL/AGPL game engines, renderers, or statically linked GPL FFmpeg builds.
- **Mojang / Microsoft Minecraft IP:** Trademarks, textures, audio, models, biome names, mob names, shaders, or decompiled code.
- **DRM circumvention:** Widevine L1/L3 key extraction, HDCP stripping, root/Magisk/LSPosed hooks, `FLAG_SECURE` bypasses, or forced L1-to-L3 downgrades.
- **Unverified / proprietary redistribution:** Bundled vendor `libQnnHtp.so` blobs, unattributed CC-BY/Mixkit audio clips, or non-commercial-restricted ML checkpoints.
- **Caliber forbidden palette tokens:** `#005596` (reserved exclusively for `SHAFT` and `Automatest`) and all 32 legacy Caliber hex codes.
