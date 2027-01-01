# Chaos VR — Standalone Signing, Companion Packaging & Default Release Guide

Standalone, zero-secret operational manual for building, signing, verifying, and shipping **Chaos VR** (`org.automatest.chaosvr`) Android APKs, **ROG Companion Baker** archives (`tools/rog-baker`), and zero-secret `xtool` iOS `.ipa` bundles.

## 1. Non-Negotiable Release & Security Invariants

1. **Default Release-on-Change Rule (`D25-A`):** Whenever source changes merge to `main`, run the 5-stage universal release contract (`scripts/release/release_contract.py`: `preflight` -> `build-sealed` -> `verify` -> `publish-drive` -> `upgrade-local`): verify `SHA256SUMS.txt` and `rclone check --one-way` (`0 differences found`) in `publish-drive` before archiving superseded Drive assets, then atomically update the active local companion service in `upgrade-local`.
2. **Commit-Derived CalVer & Invertible `versionCode`:**
   - Version format: `1.<YYYYMMDD>.<INDEX>` (UTC committer date on non-shallow `--first-parent` `main`, 0-based `.0` index) via `tools/rog-baker/chaos_vr_baker/version_resolver.py`.
   - Invertible 32-bit `versionCode = 1 * 100_000_000 + utc_days_since_2026_01_01 * 1_000 + INDEX` (strictly greater than `--baseline-version-code`, default `4`).
3. **Zero-Secret Signing Policy (`D21-A` / `CWE-798` / `CWE-214`):**
   - **Never** upload the permanent owner `RSA-4096` Android release keystore to GitHub Secrets or commit `*.p12`, `*.jks`, `*.keystore`, `*.pass`, `*.idsig`, or `owner-companion.uri` to git.
   - Keep permanent owner signing files strictly outside the git checkout (`0600` permissions, `0700` directory) under `~/.config/chaos-vr/.secrets/` (overridable via `SIGNING_P12_PATH`, `SIGNING_PASS_FILE`, `SIGNING_FP_FILE`):
     - `chaos-vr-release.p12` — `RSA-4096` PKCS#12 keystore
     - `chaos-vr-release.pass` — keystore password file (never passed on CLI `argv`)
     - `chaos-vr-release.sha256` — lowercase 64-hex signer certificate SHA-256 digest checked on every local release build
   - Always reuse the exact same signing certificate across upgrades so Android performs zero-data-loss in-place upgrades (`adb install -r`).
   - **Public GitHub Releases (`D21-A`):** Public CI workflows (`.github/workflows/release-android-apk.yml`, `.github/workflows/release-ios-ipa.yml`) default to zero-secret public template builds: Android APKs are signed with an ephemeral CI debug key and explicitly named `chaos-vr-v<CALVER>-android-arm64-template-debug-signed.apk` (zero `owner-companion.uri`, zero unlabeled `*-ephemeral.apk`), while iOS `.ipa` artifacts are built unsigned via SHA-256-pinned `xtool` (`chaos-vr-v<CALVER>-ios-unsigned.ipa`). Permanent owner-sealed `RSA-4096` fleet APKs are built locally and delivered privately.
4. **COPPA Zero-Egress, Clean-Room SPDX/LGPL & Caliber v2.1 Palette:**
   - Zero microphone, camera, contacts, location, or tracking permissions (`python3 scripts/ci/check_coppa_zero_egress.py`).
   - Zero binary blobs, ML weights, Mojang/Minecraft IP, GPL/nonfree FFmpeg, or Apple SDK archives (`check_cleanroom_spdx.py`, `check_lgpl_ffmpeg_audit.py`, `verify_cas_manifest.py`, `check_supply_chain_governance.py`).
   - Voxel Emerald (`#3C8527` / `#4ADE32`) on Stealth Obsidian (`#0F172A`) with `0%` banned legacy hexes (`python3 scripts/ci/check_brand_palette.py`).

## 2. One-Time Local Signing Keystore Setup (New Maintainers Only)

Skip this section when upgrading an existing installation — always reuse your existing `0600` `.p12` keystore.

```bash
set -euo pipefail
install -d -m 0700 "$HOME/.config/chaos-vr/.secrets"
umask 077
openssl rand -base64 32 > "$HOME/.config/chaos-vr/.secrets/chaos-vr-release.pass"
keytool -genkeypair -storetype PKCS12 \
  -keystore "$HOME/.config/chaos-vr/.secrets/chaos-vr-release.p12" \
  -storepass:file "$HOME/.config/chaos-vr/.secrets/chaos-vr-release.pass" \
  -alias chaosvr-release -keyalg RSA -keysize 4096 -validity 9125 \
  -dname "CN=Chaos VR Release, O=Automatest"

# Record the lowercase 64-hex signer certificate SHA-256 digest (expected by build_v1_release.py)
CERT_SHA256="$(keytool -list -v -storetype PKCS12 \
  -keystore "$HOME/.config/chaos-vr/.secrets/chaos-vr-release.p12" \
  -storepass:file "$HOME/.config/chaos-vr/.secrets/chaos-vr-release.pass" \
  | awk '/SHA256:/ { gsub(/:/, "", $2); print tolower($2); exit }')"
test "${#CERT_SHA256}" -eq 64
printf '%s\n' "$CERT_SHA256" > "$HOME/.config/chaos-vr/.secrets/chaos-vr-release.sha256"
chmod 0600 "$HOME/.config/chaos-vr/.secrets/chaos-vr-release."*
```

## 3. Universal 5-Stage Release Contract (`D25-A`)

Run from a clean, non-shallow checkout of `origin/main` (optional custom signing paths may be exported via `SIGNING_P12_PATH`, `SIGNING_PASS_FILE`, and `SIGNING_FP_FILE`):

```bash
# 0. Pre-release governance & targeted unit verification
python3 scripts/ci/check_supply_chain_governance.py
python3 scripts/ci/check_brand_palette.py
python3 scripts/ci/check_cleanroom_spdx.py
python3 scripts/ci/check_lgpl_ffmpeg_audit.py
python3 scripts/ci/check_coppa_zero_egress.py
python3 scripts/ci/check_ios_xtool_package.py
python3 scripts/ci/verify_cas_manifest.py
pytest tests/test_companion_server.py tests/test_release_contract.py -q

# 1. Preflight: validates non-shallow git, CalVer/versionCode, javac-capable JDK, build-tools & 0600 signing files
python3 scripts/release/release_contract.py preflight --json

# 2. Build & sign APK + deterministic ROG Companion Baker zip (dual RELEASE_META.json + SHA256SUMS.txt, 0 *.idsig)
#    Omit --seal-owner-companion for a clean public-compatible local signed build.
python3 scripts/release/release_contract.py build-sealed \
  --dist-dir dist/release \
  --seal-owner-companion \
  --companion-host <LAN_HOST_OR_IP> \
  --companion-port 8765 \
  --json

# 3. Verify APK signature/badging, baker zip dual RELEASE_META.json, strict SHA256SUMS.txt & zero secret leaks
#    Omit --sealed if built without --seal-owner-companion.
python3 scripts/release/release_contract.py verify \
  --dist-dir dist/release \
  --sealed \
  --json

# 4. Private flat-latest Drive delivery (uploads digest-suffixed names, checks --one-way, then archives prior)
python3 scripts/release/release_contract.py publish-drive \
  --dist-dir dist/release \
  --remote gdrive:chaos-vr \
  --dry-run \
  --json
python3 scripts/release/release_contract.py publish-drive \
  --dist-dir dist/release \
  --remote gdrive:chaos-vr \
  --json

# 5. Atomic local workstation companion upgrade (swaps ~/.local/opt/chaos-vr-baker-current, rolls back on health fail)
python3 scripts/release/release_contract.py upgrade-local \
  --dist-dir dist/release \
  --restart-service \
  --health-url https://127.0.0.1:8765/api/v1/health \
  --json
```

### Manual APK Signing Fallback (`zipalign` + `apksigner`)

If signing an unsigned Gradle release APK (`app/build/outputs/apk/release/app-release-unsigned.apk`) directly with Android SDK `build-tools`:

```bash
set -euo pipefail
export SIGNING_P12_PATH="${SIGNING_P12_PATH:-$HOME/.config/chaos-vr/.secrets/chaos-vr-release.p12}"
export SIGNING_PASS_FILE="${SIGNING_PASS_FILE:-$HOME/.config/chaos-vr/.secrets/chaos-vr-release.pass}"
export SIGNING_FP_FILE="${SIGNING_FP_FILE:-$HOME/.config/chaos-vr/.secrets/chaos-vr-release.sha256}"
CALVER="$(python3 scripts/release/release_contract.py preflight --json | python3 -c 'import json, sys; print(json.load(sys.stdin)["version"])')"

mkdir -p dist
zipalign -p -f -v 4 app/build/outputs/apk/release/app-release-unsigned.apk dist/chaos-vr-aligned.apk
apksigner sign \
  --ks "$SIGNING_P12_PATH" \
  --ks-type PKCS12 \
  --ks-pass "file:$SIGNING_PASS_FILE" \
  --v1-signing-enabled true \
  --v2-signing-enabled true \
  --v3-signing-enabled true \
  --out "dist/chaos-vr-v${CALVER}.apk" \
  dist/chaos-vr-aligned.apk
rm -f dist/*.idsig dist/chaos-vr-aligned.apk
ACTUAL_FP="$(apksigner verify --min-sdk-version 24 --print-certs "dist/chaos-vr-v${CALVER}.apk" \
  | awk -F': ' '/certificate SHA-256 digest:/ { print tolower($2); exit }')"
EXPECTED_FP="$(awk '{ print tolower($1); exit }' "$SIGNING_FP_FILE")"
test -n "$ACTUAL_FP" && test "$ACTUAL_FP" = "$EXPECTED_FP"
```

## 4. Cross-OS Companion Setup, Tunnel Persistence & Zero-Secret iOS `xtool`

- **Interactive cross-OS installer (Linux / macOS / Windows / WSL2):**
  ```bash
  python3 scripts/install_and_sign.py --dry-run --json
  python3 scripts/install_and_sign.py --mode baker-apk
  ```
- **Companion TLS & Quick Tunnel persistence (`#165`):** Keep `~/.config/chaos-vr/companion-tls/` (`0700`) intact across upgrades so paired mobile headsets retain their leaf SPKI pin (`X-ChaosVR-Server-Proof`), bearer token, and active `cloudflared` Quick Tunnel (`cloudflared-tunnel.json`) without re-scanning QR codes. When the companion adopts an existing live Quick Tunnel PID, `cloudflared-adopted-watchdog` (`tools/rog-baker/chaos_vr_baker/companion_server.py`) monitors process liveness, clears stale readiness/beacon URLs on unexpected exit, and automatically respawns a fresh tunnel.
- **Zero-secret iOS `.ipa` (`xtool`, no local Xcode archive required for sideloading):**
  ```bash
  CALVER="$(python3 -c 'import sys; from pathlib import Path; sys.path.insert(0, "tools/rog-baker"); from chaos_vr_baker import version_resolver; print(version_resolver.derive_from_git(Path.cwd(), major=1)["version"])')"
  python3 scripts/release/stamp_ios_plist.py --plist ios-player/Support/Info.xtool.plist --version "$CALVER"
  xtool auth status && xtool devices --no-wait && xtool install "chaos-vr-v${CALVER}-ios-unsigned.ipa"
  ```
