# Chaos VR — Agent Contract

See [llms.txt](llms.txt) for full index, [README.md](README.md) for architecture and Quickstart, and [docs/SIGNING_AND_RELEASE.md](docs/SIGNING_AND_RELEASE.md) for standalone zero-secret signing (`D21-A`) and default release contract (`D25-A`) rules.

## Non-Negotiable Invariants

- **COPPA & Zero-Egress:** Never add microphone, camera, user-tracking, location, contacts, or photo-library permissions/plist keys (`scripts/ci/check_coppa_zero_egress.py`).
- **Clean-Room SPDX / LGPL:** Never commit binary blobs, ML weights, Mojang/Minecraft IP, `Xcode.xip`, or DRM bypass logic (`scripts/ci/check_cleanroom_spdx.py`, `scripts/ci/check_lgpl_ffmpeg_audit.py`).
- **Caliber v2.1 + Voxel Emerald:** `#3C8527` primary CTA / `#4ADE32` active beacon on `#0F172A`; zero Krypton Sapphire (`#005596`) (`scripts/ci/check_brand_palette.py`).
- **iOS `xtool` Gate:** Always keep `scripts/ci/check_ios_xtool_package.py` passing on Linux; `ios-xtool-ipa` (`macos-15`) runs on `ios-player/**` changes or `workflow_dispatch`.

## Local Verification

```bash
python3 scripts/ci/check_brand_palette.py
python3 scripts/ci/check_cleanroom_spdx.py
python3 scripts/ci/check_lgpl_ffmpeg_audit.py
python3 scripts/ci/check_coppa_zero_egress.py
python3 scripts/ci/check_ios_xtool_package.py
python3 scripts/ci/verify_cas_manifest.py
python3 -m unittest discover -s tests -p "test_*.py"
```
