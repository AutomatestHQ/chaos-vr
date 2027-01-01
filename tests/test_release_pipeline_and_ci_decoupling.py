# SPDX-License-Identifier: MIT
"""End-to-end verification tests for Chaos VR #119, #120 & #123:
- Unified CalVer Android APK + iOS xtool IPA release verification & CycloneDX 1.5 SBOM
- SHA256SUMS.txt constant-time check & zero-secret / zero-Xcode.xip scanner
- Offline CAS 9-world + Voxel Bastion dual-manifest parity
- Decoupled macOS-15 xtool .ipa workflow & PR-safe CI checks.
"""
from __future__ import annotations

import hashlib
import io
import json
import plistlib
import shutil
import struct
import subprocess
import sys
import tempfile
import unittest
import zipfile
from contextlib import redirect_stdout
from pathlib import Path
from unittest import mock

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "scripts"))
sys.path.insert(0, str(ROOT / "scripts" / "ci"))
sys.path.insert(0, str(ROOT / "scripts" / "release"))

import check_supply_chain_governance  # noqa: E402
import install_and_sign  # noqa: E402
import verify_cas_manifest  # noqa: E402
import verify_release_artifacts as vra  # noqa: E402


def _make_synthetic_ipa(
    dest: Path,
    *,
    version: str,
    cf_ver: str,
    overrides: dict[str, object] | None = None,
    macho_bytes: bytes | None = None,
) -> Path:
    info: dict[str, object] = {
        "CFBundleDevelopmentRegion": "en",
        "CFBundleDisplayName": "Chaos VR",
        "CFBundleExecutable": "ChaosVRApp",
        "CFBundleIdentifier": "org.automatest.chaosvr",
        "CFBundleInfoDictionaryVersion": "6.0",
        "CFBundleName": "Chaos VR",
        "CFBundlePackageType": "APPL",
        "CFBundleShortVersionString": version,
        "CFBundleVersion": cf_ver,
        "DTPlatformName": "iphoneos",
        "CADisableMinimumFrameDurationOnPhone": True,
        "NSAppTransportSecurity": {"NSAllowsArbitraryLoads": False},
    }
    if overrides:
        info.update(overrides)
    # 64-bit Mach-O MH_MAGIC_64 + CPU_TYPE_ARM64 (0x0100000C)
    arm64_macho = macho_bytes if macho_bytes is not None else (b"\xcf\xfa\xed\xfe" + struct.pack("<I", 0x0100000C) + b"\x00" * 56)
    with zipfile.ZipFile(dest, "w") as zf:
        zf.writestr("Payload/ChaosVRApp.app/Info.plist", plistlib.dumps(info, fmt=plistlib.FMT_XML))
        zf.writestr("Payload/ChaosVRApp.app/ChaosVRApp", arm64_macho)
    return dest


def _make_synthetic_apk(dest: Path, *, include_owner_uri: bool = False) -> Path:
    with zipfile.ZipFile(dest, "w") as zf:
        zf.writestr("lib/arm64-v8a/libchaosvr.so", b"\x7fELF" + b"\x00" * 32)
        zf.writestr("assets/cas/cas_manifest.json", b'{"version":1}')
        if include_owner_uri:
            zf.writestr("assets/owner-companion.uri", b"chaosvr://pair?host=127.0.0.1")
    return dest


class ReleasePipelineAndCiDecouplingTest(unittest.TestCase):
    def test_verify_android_apk_ipa_sbom_sums_and_secret_scan_end_to_end(self) -> None:
        version = "1.20261231.4"
        vcode = 100364004
        with tempfile.TemporaryDirectory() as td:
            stage = Path(td)
            apk_path = _make_synthetic_apk(stage / f"chaos-vr-v{version}-android-arm64.apk")
            ipa_path = _make_synthetic_ipa(stage / f"chaos-vr-v{version}-ios-unsigned.ipa", version=version, cf_ver=str(vcode))

            fake_aapt2_out = (
                f"package: name='org.automatest.chaosvr' versionCode='{vcode}' versionName='{version}'\n"
                "application-label:'Chaos VR'\n"
            )
            fake_apksigner_out = (
                "Verifies\n"
                "Signer #1 certificate SHA-256 digest: " + ("a" * 64) + "\n"
            )

            def fake_run(cmd: list[str], **kwargs: object) -> subprocess.CompletedProcess[str]:
                exe = Path(cmd[0]).name
                if exe == "aapt2":
                    return subprocess.CompletedProcess(cmd, 0, stdout=fake_aapt2_out, stderr="")
                if exe == "apksigner":
                    return subprocess.CompletedProcess(cmd, 0, stdout=fake_apksigner_out, stderr="")
                raise AssertionError(f"unexpected subprocess call: {cmd}")

            with mock.patch.object(vra.subprocess, "run", side_effect=fake_run), \
                 mock.patch.object(vra.build_v1_release.subprocess, "run", side_effect=fake_run):
                apk_res = vra.verify_android_apk(
                    apk_path,
                    version,
                    vcode,
                    aapt2_bin=Path("/usr/bin/aapt2"),
                    apksigner_bin=Path("/usr/bin/apksigner"),
                )
            self.assertTrue(apk_res["ok"])
            self.assertEqual(apk_res["application_label"], "Chaos VR")
            self.assertEqual(apk_res["abis"], ["arm64-v8a"])
            self.assertTrue(apk_res["signature_verified"])
            self.assertEqual(apk_res["cert_sha256"], "a" * 64)

            ipa_res = vra.verify_ios_ipa(ipa_path, version, str(vcode))
            self.assertTrue(ipa_res["ok"])
            self.assertEqual(ipa_res["platform"], "iphoneos")
            self.assertEqual(ipa_res["display_name"], "Chaos VR")

            # Deterministic CycloneDX 1.5 SBOM generation (byte-for-byte reproducible).
            sbom1 = stage / f"chaos-vr-v{version}-sbom.cdx.json"
            sbom2 = stage / f"chaos-vr-v{version}-sbom2.cdx.json"
            data1 = vra.generate_cyclonedx_sbom(ROOT, version, vcode, [apk_path, ipa_path], sbom1, commit_sha="9e45341")
            vra.generate_cyclonedx_sbom(ROOT, version, vcode, [ipa_path, apk_path], sbom2, commit_sha="9e45341")
            self.assertEqual(sbom1.read_bytes(), sbom2.read_bytes())
            self.assertEqual(data1["bomFormat"], "CycloneDX")
            self.assertEqual(data1["specVersion"], "1.5")
            self.assertEqual(data1["metadata"]["component"]["name"], "Chaos VR")
            comp_names = {c["name"] for c in data1["components"]}
            self.assertIn(apk_path.name, comp_names)
            self.assertIn(ipa_path.name, comp_names)
            self.assertIn("media3-exoplayer", comp_names)
            sbom2.unlink()

            # SHA256SUMS.txt verification & secret-leak scan
            sums_path = stage / "SHA256SUMS.txt"
            lines = []
            for p in sorted([apk_path, ipa_path, sbom1], key=lambda x: x.name):
                lines.append(f"{vra.sha256_file(p)}  {p.name}")
            sums_path.write_text("\n".join(lines) + "\n", encoding="utf-8")

            verified = vra.verify_sha256sums(sums_path, expected_files=[apk_path.name, ipa_path.name, sbom1.name])
            self.assertEqual(len(verified), 3)
            self.assertEqual(vra.scan_for_secret_leaks(stage.iterdir()), [])

    def test_negative_rejections_for_label_signature_coppa_tamper_and_secret_leaks(self) -> None:
        version = "1.20261231.5"
        vcode = 100364005
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)

            # 1. Wrong APK label rejected
            apk = _make_synthetic_apk(root / "bad-label.apk")
            bad_badge = subprocess.CompletedProcess(
                [], 0,
                stdout=f"package: name='org.automatest.chaosvr' versionCode='{vcode}' versionName='{version}'\napplication-label:'ChaosVR'\n",
                stderr="",
            )
            with mock.patch.object(vra.subprocess, "run", return_value=bad_badge), \
                 mock.patch.object(vra.build_v1_release.subprocess, "run", return_value=bad_badge):
                with self.assertRaises(RuntimeError) as ctx:
                    vra.verify_android_apk(
                        apk, version, vcode,
                        require_signature=False,
                        aapt2_bin=Path("/usr/bin/aapt2"),
                    )
                self.assertIn("application-label mismatch", str(ctx.exception))

            # 2. Bad IPA DTPlatformName, COPPA key, or Xcode macro rejected
            bad_plat_ipa = _make_synthetic_ipa(root / "sim.ipa", version=version, cf_ver=str(vcode), overrides={"DTPlatformName": "iphonesimulator"})
            with self.assertRaises(RuntimeError):
                vra.verify_ios_ipa(bad_plat_ipa, version, str(vcode))

            bad_coppa_ipa = _make_synthetic_ipa(root / "mic.ipa", version=version, cf_ver=str(vcode), overrides={"NSMicrophoneUsageDescription": "nope"})
            with self.assertRaises(RuntimeError):
                vra.verify_ios_ipa(bad_coppa_ipa, version, str(vcode))

            bad_macro_ipa = _make_synthetic_ipa(root / "macro.ipa", version=version, cf_ver=str(vcode), overrides={"CFBundleDisplayName": "$(PRODUCT_NAME)"})
            with self.assertRaises(RuntimeError):
                vra.verify_ios_ipa(bad_macro_ipa, version, str(vcode))

            # 2b. Non-ARM64 x86_64 Mach-O & Java .class spoofed binaries rejected
            x86_64_macho = b"\xcf\xfa\xed\xfe" + struct.pack("<I", 0x01000007) + b"\x00" * 56
            x86_ipa = _make_synthetic_ipa(root / "x86.ipa", version=version, cf_ver=str(vcode), macho_bytes=x86_64_macho)
            with self.assertRaises(RuntimeError):
                vra.verify_ios_ipa(x86_ipa, version, str(vcode))
            java_class = b"\xca\xfe\xba\xbe" + struct.pack(">HH", 0, 61) + b"\x00" * 56
            java_ipa = _make_synthetic_ipa(root / "java.ipa", version=version, cf_ver=str(vcode), macho_bytes=java_class)
            with self.assertRaises(RuntimeError):
                vra.verify_ios_ipa(java_ipa, version, str(vcode))

            # 3. Tampered SHA256SUMS.txt, unlisted extra file, or .idsig sidecar rejected
            sums_dir = root / "sums_stage"
            sums_dir.mkdir()
            f1 = sums_dir / "artifact.zip"
            f1.write_bytes(b"clean")
            sums = sums_dir / "SHA256SUMS.txt"
            sums.write_text(f"{'0' * 64}  artifact.zip\n", encoding="utf-8")
            with self.assertRaises(RuntimeError):
                vra.verify_sha256sums(sums)
            sums.write_text(f"{hashlib.sha256(b'clean').hexdigest()}  artifact.zip\n", encoding="utf-8")
            stray = sums_dir / "unlisted-extra.bin"
            stray.write_bytes(b"stray")
            with self.assertRaises(RuntimeError):
                vra.verify_sha256sums(sums)
            stray.unlink()
            (sums_dir / "leftover.apk.idsig").write_bytes(b"idsig")
            with self.assertRaises(RuntimeError):
                vra.verify_sha256sums(sums)

            # 4. Secret & Xcode.xip leak scanner catches private keys, pairing URIs, archive members, and .xip files
            leak_txt = root / "leak.json"
            leak_txt.write_text('{"note":"-----BEGIN PRIVATE KEY-----","uri":"chaosvr://pair?host=1.2.3.4","x":"Xcode.xip"}', encoding="utf-8")
            (root / "release.p12").write_bytes(b"p12")
            sealed_apk = _make_synthetic_apk(root / "leaked-owner.apk", include_owner_uri=True)
            leaks = vra.scan_for_secret_leaks([leak_txt, root / "release.p12", sealed_apk])
            self.assertTrue(any("PEM private key" in item for item in leaks), leaks)
            self.assertTrue(any("Owner pairing URI" in item for item in leaks), leaks)
            self.assertTrue(any("Xcode.xip" in item for item in leaks), leaks)
            self.assertTrue(any("release.p12" in item for item in leaks), leaks)
            self.assertTrue(any("owner-companion.uri" in item for item in leaks), leaks)

    def test_repo_cas_manifests_cover_all_ten_worlds_and_match_deterministically(self) -> None:
        self.assertEqual(verify_cas_manifest.verify_repo_cas_manifests(ROOT), [])
        with tempfile.TemporaryDirectory() as td:
            fake_repo = Path(td)
            shutil.copytree(ROOT / "assets" / "cas", fake_repo / "assets" / "cas")
            shutil.copytree(ROOT / "app" / "src" / "main" / "assets" / "cas", fake_repo / "app" / "src" / "main" / "assets" / "cas")
            self.assertEqual(verify_cas_manifest.verify_repo_cas_manifests(fake_repo), [])
            # Drift app manifest -> fails closed
            app_m = fake_repo / "app" / "src" / "main" / "assets" / "cas" / "cas_manifest.json"
            data = json.loads(app_m.read_text(encoding="utf-8"))
            data["objects"] = data["objects"][:-1]
            app_m.write_text(json.dumps(data), encoding="utf-8")
            findings = verify_cas_manifest.verify_repo_cas_manifests(fake_repo)
            self.assertTrue(any("missing required offline world" in f for f in findings), findings)
            self.assertTrue(any("drifted" in f for f in findings), findings)
            # Bool max_bytes rejected
            bool_m = fake_repo / "bool_manifest.json"
            bool_m.write_text(json.dumps({"version": 1, "max_bytes": True, "objects": []}), encoding="utf-8")
            self.assertTrue(any("max_bytes out of range" in f for f in verify_cas_manifest.verify_manifest(bool_m)))

    def test_ci_decoupling_123_and_unified_release_workflows_119(self) -> None:
        # All workflows must pass supply-chain governance (100% SHA-pinned, least-privilege, persist-credentials: false)
        self.assertEqual(check_supply_chain_governance.audit_repo(ROOT), [])

        ci_yml = (ROOT / ".github" / "workflows" / "ci.yml").read_text(encoding="utf-8")
        # 3 required checks from #123 preserved verbatim
        self.assertIn("Brand, SPDX, COPPA, CAS, iOS xtool & Python Tests", ci_yml)
        self.assertIn("Native C++20 Host CTest (-Werror)", ci_yml)
        self.assertIn("Android NDK arm64-v8a Build, Unit Tests & Lint", ci_yml)
        # xtool .ipa build decoupled from ci.yml
        self.assertNotIn("ios-xtool-ipa:", ci_yml)
        self.assertNotIn("xtool dev build", ci_yml)
        # Real E2E CalVer release APK + SBOM + installer dry-run matrix present in ci.yml
        self.assertIn("verify_release_artifacts.py", ci_yml)
        self.assertIn("Installer Dry-Run Matrix (${{ matrix.os }})", ci_yml)
        self.assertIn("windows-latest", ci_yml)
        self.assertIn("install_companion_and_mobile.ps1", ci_yml)

        # Decoupled iOS xtool workflow (#123, nightly schedule + workflow_dispatch only; strict lowercase macos-15 in display name for D4-C)
        ios_wf = (ROOT / ".github" / "workflows" / "ios-xtool-ipa.yml").read_text(encoding="utf-8")
        self.assertNotIn("push:", ios_wf)
        self.assertNotIn("pull_request:", ios_wf)
        self.assertIn("workflow_dispatch:", ios_wf)
        self.assertIn("schedule:", ios_wf)
        self.assertIn("install_companion_and_mobile.sh --non-interactive --dry-run --json --mode all", ios_wf)
        self.assertIn("runs-on: macos-15", ios_wf)
        self.assertIn("iOS macos-15 Zero-Secret xtool .ipa Build & Verify", ios_wf)
        self.assertIn("timeout-minutes: 35", ios_wf)
        self.assertIn("actions/cache@", ios_wf)

        # Unified CalVer release workflow + standalone Android CalVer APK release workflow (#119, D21-A #166)
        rel_unified = (ROOT / ".github" / "workflows" / "release-ios-ipa.yml").read_text(encoding="utf-8")
        self.assertIn("build-android-apk:", rel_unified)
        self.assertIn("build-ios-ipa:", rel_unified)
        self.assertIn("chaosVrVersionName", rel_unified)
        self.assertIn("chaosVrVersionCode", rel_unified)
        self.assertIn("--generate-sbom", rel_unified)
        self.assertIn("SHA256SUMS.txt", rel_unified)
        self.assertIn("-template-debug-signed.apk", rel_unified)
        self.assertIn('SIGNING_MODE="template-debug"', rel_unified)
        self.assertIn("Partial release keystore configuration", rel_unified)
        self.assertIn("release mode cannot publish *-template-debug-signed.apk", rel_unified)

        rel_android = (ROOT / ".github" / "workflows" / "release-android-apk.yml").read_text(encoding="utf-8")
        self.assertIn("chaosVrVersionName", rel_android)
        self.assertIn("chaosVrVersionCode", rel_android)
        self.assertIn("--verify-apk", rel_android)
        self.assertIn("--generate-sbom", rel_android)
        self.assertIn("SHA256SUMS.txt", rel_android)
        self.assertIn("publish-release:", rel_android)
        self.assertIn("-template-debug-signed.apk", rel_android)
        self.assertIn('SIGNING_MODE="template-debug"', rel_android)
        self.assertIn("Partial release keystore configuration", rel_android)
        self.assertIn("release mode cannot publish *-template-debug-signed.apk", rel_android)

        # Path-filtered CodeQL Swift SAST on macos-15 (#155)
        sec_wf = (ROOT / ".github" / "workflows" / "security.yml").read_text(encoding="utf-8")
        self.assertIn("detect-swift-changes:", sec_wf)
        self.assertIn("needs: [detect-swift-changes]", sec_wf)
        self.assertIn("needs.detect-swift-changes.outputs.swift_changed == 'true'", sec_wf)
        self.assertIn('cron: "0 4 * * 1"', sec_wf)
        self.assertIn("git diff-tree --root", sec_wf)

        # Live dry-run JSON output carries Caliber v2.1 Space-Separated Title Case "Chaos VR"
        buf = io.StringIO()
        with redirect_stdout(buf):
            rc = install_and_sign.main(["--non-interactive", "--dry-run", "--json", "--mode", "all"])
        self.assertEqual(rc, 0)
        payload = json.loads(buf.getvalue())
        self.assertTrue(payload["ok"])
        self.assertEqual(payload["app_display_name"], "Chaos VR")


if __name__ == "__main__":
    unittest.main()
