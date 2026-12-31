# SPDX-License-Identifier: MIT
"""Unit & parity tests for Chaos VR #113: native xtool iOS package, COPPA plist gate,
CalVer plist stamper, cross-platform install_and_sign.py, README quickstart, and CI workflows."""
from __future__ import annotations

import hashlib
import io
import json
import os
import plistlib
import shutil
import subprocess
import sys
import tempfile
import unittest
from contextlib import redirect_stderr, redirect_stdout
from pathlib import Path
from unittest import mock

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "scripts"))
sys.path.insert(0, str(ROOT / "scripts" / "ci"))
sys.path.insert(0, str(ROOT / "scripts" / "release"))

import check_coppa_zero_egress  # noqa: E402
import check_ios_xtool_package  # noqa: E402
import install_and_sign  # noqa: E402
import stamp_ios_plist  # noqa: E402


class _FakeHttpResp(io.BytesIO):
    def __init__(self, payload: bytes, url: str) -> None:
        super().__init__(payload)
        self._url = url

    def geturl(self) -> str:
        return self._url

    def __enter__(self) -> "_FakeHttpResp":
        return self

    def __exit__(self, *args: object) -> None:
        self.close()


class XtoolIosAndSetup113Test(unittest.TestCase):
    def test_ios_xtool_package_gate_passes_on_repo(self) -> None:
        self.assertEqual(check_ios_xtool_package.audit_ios_xtool_package(ROOT), [])
        self.assertEqual(check_coppa_zero_egress.audit_repo(ROOT), [])

    def test_ios_xtool_package_gate_rejects_macros_executable_wrong_platform_coppa_and_blue(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            shutil.copytree(ROOT / "ios-player", root / "ios-player")
            self.assertEqual(check_ios_xtool_package.audit_ios_xtool_package(root), [])

            plist_path = root / "ios-player" / "Support" / "Info.xtool.plist"
            base_plist = plistlib.loads(plist_path.read_bytes())

            # 1. Xcode macro rejected
            bad_macro = dict(base_plist)
            bad_macro["CFBundleDisplayName"] = "$(PRODUCT_NAME)"
            plist_path.write_bytes(plistlib.dumps(bad_macro))
            errs = check_ios_xtool_package.audit_ios_xtool_package(root)
            self.assertTrue(any("Xcode macro" in e for e in errs), errs)

            # 2. CFBundleExecutable rejected
            bad_exec = dict(base_plist)
            bad_exec["CFBundleExecutable"] = "ChaosVRApp"
            plist_path.write_bytes(plistlib.dumps(bad_exec))
            errs = check_ios_xtool_package.audit_ios_xtool_package(root)
            self.assertTrue(any("CFBundleExecutable" in e for e in errs), errs)

            # 3. Wrong DTPlatformName rejected
            bad_plat = dict(base_plist)
            bad_plat["DTPlatformName"] = "iphonesimulator"
            plist_path.write_bytes(plistlib.dumps(bad_plat))
            errs = check_ios_xtool_package.audit_ios_xtool_package(root)
            self.assertTrue(any("DTPlatformName" in e for e in errs), errs)

            # 4. COPPA forbidden keys rejected by BOTH xtool gate and COPPA gate
            for banned_key in (
                "NSMicrophoneUsageDescription",
                "NSCameraUsageDescription",
                "NSUserTrackingUsageDescription",
                "NSLocationWhenInUseUsageDescription",
            ):
                bad_coppa = dict(base_plist)
                bad_coppa[banned_key] = "Forbidden"
                plist_path.write_bytes(plistlib.dumps(bad_coppa))
                errs_x = check_ios_xtool_package.audit_ios_xtool_package(root)
                self.assertTrue(any(banned_key in e for e in errs_x), errs_x)
                errs_c = check_coppa_zero_egress.audit_repo(root)
                self.assertTrue(any(banned_key in e for e in errs_c), errs_c)

            # 5. ATS arbitrary loads & bypass keys rejected
            bad_ats = dict(base_plist)
            bad_ats["NSAppTransportSecurity"] = {"NSAllowsArbitraryLoads": True}
            plist_path.write_bytes(plistlib.dumps(bad_ats))
            self.assertTrue(
                any("NSAllowsArbitraryLoads" in e for e in check_coppa_zero_egress.audit_repo(root))
            )
            bad_ats_web = dict(base_plist)
            bad_ats_web["NSAppTransportSecurity"] = {
                "NSAllowsArbitraryLoads": False,
                "NSAllowsArbitraryLoadsInWebContent": True,
                "NSExceptionDomains": {"evil.example": {"NSExceptionAllowsInsecureHTTPLoads": True}},
            }
            plist_path.write_bytes(plistlib.dumps(bad_ats_web))
            ats_errs = check_coppa_zero_egress.audit_repo(root)
            self.assertTrue(any("NSAllowsArbitraryLoadsInWebContent" in e for e in ats_errs), ats_errs)
            self.assertTrue(any("NSExceptionDomains" in e for e in ats_errs), ats_errs)

            # Restore valid plist and test Package.swift .executable + forbidden hex
            plist_path.write_bytes(plistlib.dumps(base_plist))
            pkg_path = root / "ios-player" / "Package.swift"
            pkg_path.write_text(
                pkg_path.read_text(encoding="utf-8").replace(".library(", ".executable(", 1),
                encoding="utf-8",
            )
            self.assertTrue(
                any(".executable(" in e for e in check_ios_xtool_package.audit_ios_xtool_package(root))
            )

            bad_swift = root / "ios-player" / "Sources" / "ChaosVRApp" / "BadColor.swift"
            bad_swift.write_text('let bad = "#' + '005596"\n', encoding="utf-8")
            self.assertTrue(
                any("forbidden hex" in e for e in check_ios_xtool_package.audit_ios_xtool_package(root))
            )

    def test_stamp_ios_plist_calver_and_symlink_guard(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            plist_path = root / "Info.xtool.plist"
            shutil.copy2(ROOT / "ios-player" / "Support" / "Info.xtool.plist", plist_path)

            meta = stamp_ios_plist.stamp_ios_plist(plist_path, version_override="1.20261230.7")
            self.assertEqual(meta["version"], "1.20261230.7")
            self.assertEqual(meta["cf_bundle_version"], "100363007")
            stamped = plistlib.loads(plist_path.read_bytes())
            self.assertEqual(stamped["CFBundleShortVersionString"], "1.20261230.7")
            self.assertEqual(stamped["CFBundleVersion"], "100363007")
            self.assertEqual(stamped["DTPlatformName"], "iphoneos")
            self.assertNotIn("CFBundleExecutable", stamped)

            sym = root / "sym.plist"
            sym.symlink_to(plist_path)
            with self.assertRaises(ValueError):
                stamp_ios_plist.stamp_ios_plist(sym, version_override="1.20261230.8")
            with self.assertRaises(ValueError):
                stamp_ios_plist.main(["--plist", str(sym), "--version", "1.20261230.8"])
            sym_meta = root / "sym-meta.json"
            sym_meta.symlink_to(root / "target-meta.json")
            with self.assertRaises(ValueError):
                stamp_ios_plist.main([
                    "--plist", str(plist_path),
                    "--version", "1.20261230.8",
                    "--write-release-meta", str(sym_meta),
                ])

    def test_install_and_sign_dry_run_matrix_linux_macos_windows_wsl(self) -> None:
        fake_java = subprocess.CompletedProcess([], 0, stdout="", stderr='openjdk version "21.0.5"\n')
        fake_xtool_devs = subprocess.CompletedProcess(
            [],
            0,
            stdout="UDID\tName\n00008130-0011223344556677\towner@example.com iPhone token=supersecret123\n",
            stderr="",
        )

        def fake_run(cmd: list[str], **kwargs: object) -> subprocess.CompletedProcess[str]:
            if cmd and Path(cmd[0]).name == "java":
                return fake_java
            if cmd and Path(cmd[0]).name == "xtool" and len(cmd) >= 3 and cmd[1] == "devices":
                self.assertIn("--no-wait", cmd)
                return fake_xtool_devs
            if cmd and Path(cmd[0]).name == "xcode-select":
                return subprocess.CompletedProcess([], 0, stdout="/Library/Developer/CommandLineTools\n", stderr="")
            return subprocess.CompletedProcess([], 0, stdout="", stderr="")

        def fake_which(name: str) -> str | None:
            return f"/usr/bin/{name}" if name in ("java", "keytool", "adb", "xtool", "ffmpeg") else None

        for plat in ("linux", "macos", "windows"):
            for mode in ("baker", "apk", "ipa", "baker-apk", "all"):
                buf = io.StringIO()
                with redirect_stdout(buf):
                    rc = install_and_sign.main(
                        ["--non-interactive", "--dry-run", "--json", "--platform", plat, "--mode", mode],
                        which_fn=fake_which,
                        run_fn=fake_run,
                    )
                self.assertEqual(rc, 0)
                data = json.loads(buf.getvalue())
                self.assertTrue(data["ok"])
                self.assertEqual(data["platform"], plat)
                self.assertEqual(data["mode"], mode)
                # PII redaction verified in xtool devices --no-wait probe
                xtool_dev_summary = data["prerequisites"]["xtool_devices"]["summary"]
                self.assertNotIn("owner@example.com", xtool_dev_summary)
                self.assertNotIn("supersecret123", xtool_dev_summary)
                self.assertNotIn("00008130-0011223344556677", xtool_dev_summary)
                self.assertIn("<REDACTED_EMAIL>", xtool_dev_summary)
                self.assertIn("<REDACTED_UDID>", xtool_dev_summary)
                self.assertIn("token=<REDACTED>", xtool_dev_summary)

        # Interactive menu [1]..[5] mapping
        for choice, expected_mode in (("1", "baker"), ("2", "apk"), ("3", "ipa"), ("4", "baker-apk"), ("5", "all")):
            buf = io.StringIO()
            with mock.patch.object(sys.stdin, "isatty", return_value=True), redirect_stdout(buf):
                rc = install_and_sign.main(
                    ["--dry-run", "--json", "--platform", "linux"],
                    input_fn=lambda _prompt, c=choice: c,
                    which_fn=lambda _n: None,
                    run_fn=fake_run,
                )
            self.assertEqual(rc, 0)
            payload = json.loads(buf.getvalue())
            self.assertEqual(payload["mode"], expected_mode)
            if expected_mode in ("ipa", "all"):
                ipa_guidance = " ".join(payload["missing_guidance"].get("ipa", []))
                self.assertIn("NO Xcode.xip", ipa_guidance)
                self.assertIn("usbmuxd", ipa_guidance)

        # Windows/WSL2 guidance mentions usbipd-win & USBMUXD_SOCKET_ADDRESS
        wsl_prereqs = install_and_sign.detect_prerequisites(
            "linux",
            is_wsl=True,
            which_fn=lambda _n: None,
            run_fn=fake_run,
        )
        wsl_ipa_msg = " ".join(wsl_prereqs["guidance"]["ipa"])
        self.assertIn("usbipd-win", wsl_ipa_msg)
        self.assertIn("USBMUXD_SOCKET_ADDRESS", wsl_ipa_msg)

        # --non-interactive without --mode fails closed when not --dry-run
        with redirect_stderr(io.StringIO()):
            self.assertEqual(install_and_sign.main(["--non-interactive"]), 2)

    def test_install_and_sign_https_allowlist_sha256_and_verified_fetch(self) -> None:
        # HTTPS allowlist & redirect handler checks
        self.assertEqual(
            install_and_sign._validate_https_allowed_url("https://api.github.com/repos/AutomatestHQ/chaos-vr/releases/latest"),
            "https://api.github.com/repos/AutomatestHQ/chaos-vr/releases/latest",
        )
        for bad_url in (
            "http://github.com/AutomatestHQ/chaos-vr",
            "https://evil.example/chaos.ipa",
            "https://user:pass@github.com/file.ipa",
            "https://github.com:8443/file.ipa",
        ):
            with self.assertRaises(ValueError):
                install_and_sign._validate_https_allowed_url(bad_url)
        handler = install_and_sign._HttpsAllowlistedRedirectHandler()
        orig_req = install_and_sign.urllib.request.Request("https://github.com/AutomatestHQ/chaos-vr/releases/latest")
        with self.assertRaises(ValueError):
            handler.redirect_request(orig_req, None, 302, "Found", {}, "https://evil.example/hijack.ipa")
        self.assertEqual(
            install_and_sign.redact_auth_pii("Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.secret"),
            "Authorization: Bearer <REDACTED>",
        )

        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            ipa_bytes = b"PK\x03\x04fake-ipa-payload"
            ipa_sha = hashlib.sha256(ipa_bytes).hexdigest()
            ipa_name = "chaos-vr-v1.20261230.2-ios-unsigned.ipa"
            sums_bytes = f"{ipa_sha}  {ipa_name}\n".encode("utf-8")

            local_ipa = root / ipa_name
            local_ipa.write_bytes(ipa_bytes)
            ok, digest = install_and_sign.verify_file_sha256_against_manifest(local_ipa, sums_bytes.decode("utf-8"))
            self.assertTrue(ok)
            self.assertEqual(digest, ipa_sha)

            ok_bad, msg_bad = install_and_sign.verify_file_sha256_against_manifest(local_ipa, f"{'0'*64}  {ipa_name}\n")
            self.assertFalse(ok_bad)
            self.assertIn("SHA-256 mismatch", msg_bad)

            ok_dup, msg_dup = install_and_sign.verify_file_sha256_against_manifest(
                local_ipa,
                f"{ipa_sha}  {ipa_name}\n{ipa_sha}  {ipa_name}\n",
            )
            self.assertFalse(ok_dup)
            self.assertIn("Duplicate", msg_dup)

            # Symlink target rejected by _download_https_file
            sym_dest = root / "sym.ipa"
            sym_dest.symlink_to(local_ipa)
            with self.assertRaises(ValueError):
                install_and_sign._download_https_file(
                    "https://objects.githubusercontent.com/test.ipa",
                    sym_dest,
                )

            # Mocked end-to-end verified release fetch
            api_payload = json.dumps({
                "tag_name": "v1.20261230.2",
                "assets": [
                    {
                        "name": ipa_name,
                        "browser_download_url": "https://objects.githubusercontent.com/a/chaos-vr.ipa",
                    },
                    {
                        "name": "SHA256SUMS.txt",
                        "browser_download_url": "https://objects.githubusercontent.com/a/SHA256SUMS.txt",
                    },
                ],
            }).encode("utf-8")

            def fake_open(req: object, timeout: int = 30) -> _FakeHttpResp:
                url = getattr(req, "full_url", str(req))
                if "api.github.com" in url:
                    return _FakeHttpResp(api_payload, url)
                if url.endswith(".ipa"):
                    return _FakeHttpResp(ipa_bytes, url)
                return _FakeHttpResp(sums_bytes, url)

            fake_opener = mock.Mock()
            fake_opener.open.side_effect = fake_open
            dl_dir = root / "dl"
            with mock.patch.object(install_and_sign, "_https_opener", return_value=fake_opener):
                res = install_and_sign.fetch_verified_release_asset("AutomatestHQ/chaos-vr", "latest", dl_dir, extension=".ipa")
            self.assertTrue(res["ok"])
            self.assertEqual(res["sha256"], ipa_sha)
            self.assertTrue(Path(res["asset_path"]).is_file())

            # Mocked live IPA install uses xtool devices --no-wait, auth, install
            seen_cmds: list[list[str]] = []

            def fake_exec(cmd: list[str], **kwargs: object) -> subprocess.CompletedProcess[str]:
                seen_cmds.append(list(cmd))
                return subprocess.CompletedProcess(cmd, 0, stdout="", stderr="")

            buf = io.StringIO()
            with redirect_stdout(buf):
                rc = install_and_sign.main(
                    ["--non-interactive", "--json", "--mode", "ipa", "--ipa-path", str(local_ipa)],
                    which_fn=lambda name: "/usr/local/bin/xtool" if name == "xtool" else None,
                    run_fn=fake_exec,
                )
            self.assertEqual(rc, 0)
            self.assertIn(["/usr/local/bin/xtool", "devices", "--no-wait"], seen_cmds)
            self.assertIn(["/usr/local/bin/xtool", "auth"], seen_cmds)
            self.assertIn(["/usr/local/bin/xtool", "install", str(local_ipa)], seen_cmds)

            # TimeoutExpired during non-fatal `xtool devices --no-wait` must not abort IPA install
            def fake_exec_timeout(cmd: list[str], **kwargs: object) -> subprocess.CompletedProcess[str]:
                if len(cmd) >= 2 and cmd[1] == "devices":
                    raise subprocess.TimeoutExpired(cmd=cmd, timeout=15)
                return subprocess.CompletedProcess(cmd, 0, stdout="", stderr="")

            buf_to = io.StringIO()
            with redirect_stdout(buf_to):
                rc_to = install_and_sign.main(
                    ["--non-interactive", "--json", "--mode", "ipa", "--ipa-path", str(local_ipa)],
                    which_fn=lambda name: "/usr/local/bin/xtool" if name == "xtool" else None,
                    run_fn=fake_exec_timeout,
                )
            self.assertEqual(rc_to, 0)
            payload_to = json.loads(buf_to.getvalue())
            self.assertTrue(payload_to["ok"])

    def test_readme_quickstart_wrappers_and_workflow_parity(self) -> None:
        readme = (ROOT / "README.md").read_text(encoding="utf-8")
        self.assertIn(
            "git clone https://github.com/AutomatestHQ/chaos-vr.git && cd chaos-vr && python3 scripts/install_and_sign.py",
            readme,
        )
        self.assertIn("Set-Location chaos-vr;", readme)
        self.assertIn("py -3 scripts/install_and_sign.py", readme)
        self.assertIn("./scripts/install_companion_and_mobile.sh", readme)
        self.assertIn(r".\scripts\install_companion_and_mobile.ps1", readme)
        self.assertIn("python3 scripts/install_and_sign.py --dry-run --json", readme)
        self.assertIn("without needing Xcode.xip", readme)
        self.assertIn("Chaos VR", readme)

        sh_wrapper = ROOT / "scripts" / "install_companion_and_mobile.sh"
        ps1_wrapper = ROOT / "scripts" / "install_companion_and_mobile.ps1"
        self.assertTrue(sh_wrapper.is_file())
        self.assertTrue(ps1_wrapper.is_file())
        self.assertIn("install_and_sign.py", sh_wrapper.read_text(encoding="utf-8"))
        self.assertIn("install_and_sign.py", ps1_wrapper.read_text(encoding="utf-8"))

        ci_yml = (ROOT / ".github" / "workflows" / "ci.yml").read_text(encoding="utf-8")
        self.assertIn("check_ios_xtool_package.py", ci_yml)
        self.assertNotIn("xtool dev build -c release --ipa", ci_yml)

        ios_wf = (ROOT / ".github" / "workflows" / "ios-xtool-ipa.yml").read_text(encoding="utf-8")
        self.assertIn("macos-15", ios_wf)
        self.assertIn("cdb817bb7cb68dc625c077373ade66ba9e8b19bf42c511d82494a67de12091b3", ios_wf)
        self.assertIn("xtool dev build -c release --ipa", ios_wf)
        self.assertIn("swift test", ios_wf)
        self.assertIn("timeout-minutes: 35", ios_wf)

        rel_yml = (ROOT / ".github" / "workflows" / "release-ios-ipa.yml").read_text(encoding="utf-8")
        self.assertIn("macos-15", rel_yml)
        self.assertIn("GH_REPO: ${{ github.repository }}", rel_yml)
        self.assertIn("xtool dev build -c release --ipa", rel_yml)
        self.assertIn("DTPlatformName", rel_yml)
        self.assertIn("NSMicrophoneUsageDescription", rel_yml)


if __name__ == "__main__":
    unittest.main()
