# SPDX-License-Identifier: MIT
"""Unit tests for reproducible Chaos VR release packaging & .idsig exclusion."""
from __future__ import annotations

import hashlib
import io
import json
import os
import stat
import subprocess
import sys
import tempfile
import unittest
from contextlib import redirect_stderr, redirect_stdout
from unittest import mock
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "scripts/release"))

import build_v1_release as rel  # noqa: E402


class ReleaseScriptTest(unittest.TestCase):
    def test_deterministic_baker_zip_excludes_pycache(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            src = root / "baker"
            (src / "pkg/__pycache__").mkdir(parents=True)
            (src / "pkg/a.py").write_text("# SPDX-License-Identifier: MIT\n", encoding="utf-8")
            (src / "pkg/b.py").write_text("x = 1\n", encoding="utf-8")
            (src / "pkg/__pycache__/a.cpython-312.pyc").write_bytes(b"pyc")

            z1 = rel.build_deterministic_baker_zip(src, root / "out1.zip")
            z2 = rel.build_deterministic_baker_zip(src, root / "out2.zip")
            self.assertEqual(z1.read_bytes(), z2.read_bytes())
            with zipfile.ZipFile(z1, "r") as zf:
                self.assertEqual(zf.namelist(), ["pkg/a.py", "pkg/b.py"])

            z_meta = rel.build_deterministic_baker_zip(
                src,
                root / "with_meta.zip",
                release_meta={"schema_version": 1, "version": "1.20261228.7", "android_version_code": 100361007},
            )
            with zipfile.ZipFile(z_meta, "r") as zf:
                names = zf.namelist()
                self.assertIn("RELEASE_META.json", names)
                self.assertIn("chaos_vr_baker/RELEASE_META.json", names)
                self.assertEqual(
                    zf.read("RELEASE_META.json"),
                    zf.read("chaos_vr_baker/RELEASE_META.json"),
                )

    def test_idsig_strip_and_sha256sums_verification(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            dist = Path(td)
            apk = dist / "chaos-vr-v1.0.1.apk"
            zp = dist / "chaos-vr-rog-baker-v1.0.1.zip"
            idsig = dist / "chaos-vr-v1.0.1.apk.idsig"
            apk.write_bytes(b"apk-content")
            zp.write_bytes(b"zip-content")
            idsig.write_bytes(b"sidecar")

            removed = rel.strip_idsig_files(dist)
            self.assertEqual(removed, [idsig])
            self.assertFalse(idsig.exists())

            sums = rel.write_and_verify_sha256sums(dist, [apk.name, zp.name])
            text = sums.read_text(encoding="utf-8")
            self.assertIn(hashlib.sha256(b"apk-content").hexdigest(), text)
            self.assertIn(hashlib.sha256(b"zip-content").hexdigest(), text)

    def test_find_build_tool_prefers_35_0_0_then_highest_sorted_then_path(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            sdk = Path(td) / "sdk"
            bt34 = sdk / "build-tools" / "34.0.0"
            bt35 = sdk / "build-tools" / "35.0.0"
            bt36_rc2 = sdk / "build-tools" / "36.0.0-rc2"
            bt36_rc10 = sdk / "build-tools" / "36.0.0-rc10"
            bt36 = sdk / "build-tools" / "36.0.0"
            bt37_empty = sdk / "build-tools" / "37.0.0"
            bt_bad = sdk / "build-tools" / "99.foo.1"
            for d in (bt34, bt35, bt36_rc2, bt36_rc10, bt36, bt37_empty, bt_bad):
                d.mkdir(parents=True)
            for d in (bt34, bt35, bt36_rc2, bt36_rc10, bt36, bt_bad):
                tool = d / "zipalign"
                tool.write_text("#!/bin/sh\n", encoding="utf-8")
                tool.chmod(0o755)
            non_exec = bt37_empty / "zipalign"
            non_exec.write_text("not-executable", encoding="utf-8")
            non_exec.chmod(0o644)

            with mock.patch.dict(os.environ, {"ANDROID_HOME": "", "ANDROID_SDK_ROOT": str(sdk)}, clear=False), \
                 mock.patch.object(rel.shutil, "which", return_value="/usr/bin/zipalign"):
                self.assertEqual(rel._find_build_tool("zipalign"), bt35 / "zipalign")

                (bt35 / "zipalign").unlink()
                self.assertEqual(rel._find_build_tool("zipalign"), bt36 / "zipalign")

                (bt36 / "zipalign").unlink()
                self.assertEqual(rel._find_build_tool("zipalign"), bt36_rc10 / "zipalign")

                for d in (bt34, bt36_rc2, bt36_rc10, bt_bad):
                    (d / "zipalign").unlink()
                self.assertEqual(rel._find_build_tool("zipalign"), Path("/usr/bin/zipalign"))

            with mock.patch.dict(os.environ, {"ANDROID_HOME": str(sdk), "ANDROID_SDK_ROOT": ""}, clear=False), \
                 mock.patch.object(rel.shutil, "which", return_value=None):
                with self.assertRaises(FileNotFoundError):
                    rel._find_build_tool("zipalign")

    def test_seal_owner_companion_asset_mode_0600_and_cleanup_on_failure(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            repo = root / "repo"
            repo.mkdir()
            tls = root / "tls"
            tls.mkdir()
            dist = root / "dist"
            secrets_dir = root / "secrets"
            secrets_dir.mkdir()
            (secrets_dir / "chaos-vr-release.p12").write_bytes(b"p12")
            (secrets_dir / "chaos-vr-release.pass").write_text("dummy\n", encoding="utf-8")
            (secrets_dir / "chaos-vr-release.sha256").write_text("c" * 64 + "\n", encoding="utf-8")

            pin = "a" * 64
            tok = "0123456789abcdef" * 2
            (tls / "spki.sha256").write_text(pin + "\n", encoding="utf-8")
            (tls / "token.hex").write_text(tok + "\n", encoding="utf-8")
            (tls / "cloudflared-tunnel.json").write_text(
                json.dumps({"tunnel_url": "https://sealed-vr.trycloudflare.com", "mode": "quick", "ready": True}),
                encoding="utf-8",
            )

            seen_mode: list[int] = []
            seen_uri: list[str] = []
            asset_path = repo / rel.OWNER_COMPANION_ASSET_REL

            def fake_run(cmd: list[str], **kwargs: object) -> subprocess.CompletedProcess[str]:
                self.assertTrue(asset_path.is_file())
                seen_mode.append(stat.S_IMODE(asset_path.stat().st_mode))
                seen_uri.append(asset_path.read_text(encoding="utf-8").strip())
                raise subprocess.CalledProcessError(1, cmd)

            out_buf = io.StringIO()
            err_buf = io.StringIO()
            with mock.patch.object(rel, "ROOT", repo), \
                 mock.patch.dict(
                     os.environ,
                     {
                         "SIGNING_P12_PATH": str(secrets_dir / "chaos-vr-release.p12"),
                         "SIGNING_PASS_FILE": str(secrets_dir / "chaos-vr-release.pass"),
                         "SIGNING_FP_FILE": str(secrets_dir / "chaos-vr-release.sha256"),
                     },
                     clear=False,
                 ), \
                 mock.patch.object(rel.subprocess, "run", side_effect=fake_run), \
                 redirect_stdout(out_buf), \
                 redirect_stderr(err_buf):
                with self.assertRaises(subprocess.CalledProcessError):
                    rel.main([
                        "--version", "1.20261228.0",
                        "--dist-dir", str(dist),
                        "--seal-owner-companion",
                        "--companion-tls-dir", str(tls),
                        "--companion-host", "192.168.100.25",
                        "--companion-port", "8765",
                    ])

            self.assertEqual(seen_mode, [0o600])
            self.assertTrue(seen_uri[0].startswith("chaosvr://pair?"))
            self.assertIn("host=192.168.100.25", seen_uri[0])
            self.assertIn("port=8765", seen_uri[0])
            self.assertIn("sealed-vr.trycloudflare.com", seen_uri[0])
            self.assertFalse(asset_path.exists())
            self.assertFalse((repo / "app/src/main/assets").exists())
            self.assertNotIn(tok, out_buf.getvalue() + err_buf.getvalue())
            self.assertNotIn(pin, out_buf.getvalue() + err_buf.getvalue())

            # Custom --companion-relay-url seals &relay=... cleanly and rejects insecure/dirty URLs.
            staged_relay, created_relay = rel.stage_owner_companion_asset(
                repo,
                tls,
                host="192.168.100.25",
                port=8765,
                relay_url="https://RELAY.EXAMPLE.COM:8443/",
            )
            try:
                sealed_txt = staged_relay.read_text(encoding="utf-8").strip()
                self.assertIn("relay=https%3A%2F%2Frelay.example.com%3A8443", sealed_txt)
            finally:
                rel._cleanup_owner_companion_asset(staged_relay, created_relay)

            for bad_relay in (
                "",
                "   ",
                "http://insecure.example",
                "https://user:secretpass@evil.example",
                "https://evil.example\r\nX-Injected: 1",
                "https://evil.example\x00",
                "https://evil.example/path",
                "https://evil.example?q=secret",
                "https://evil.example\\",
                "https://evil.example\x85",
                "https://evil.example\u2028",
            ):
                err_r = io.StringIO()
                with mock.patch.object(rel, "ROOT", repo), redirect_stderr(err_r):
                    self.assertEqual(
                        rel.main([
                            "--version", "1.20261228.0",
                            "--seal-owner-companion",
                            "--companion-relay-url", bad_relay,
                        ]),
                        2,
                    )
                self.assertNotIn("secretpass", err_r.getvalue())
                self.assertNotIn("X-Injected", err_r.getvalue())

            # --companion-relay-url without --seal-owner-companion fails closed (exit 2).
            with mock.patch.object(rel, "ROOT", repo), redirect_stderr(io.StringIO()):
                self.assertEqual(
                    rel.main(["--version", "1.20261228.0", "--companion-relay-url", "https://relay.example"]),
                    2,
                )

            # --seal-owner-companion + --skip-gradle must fail closed (exit 2).
            with mock.patch.object(rel, "ROOT", repo), \
                 mock.patch.dict(
                     os.environ,
                     {
                         "SIGNING_P12_PATH": str(secrets_dir / "chaos-vr-release.p12"),
                         "SIGNING_PASS_FILE": str(secrets_dir / "chaos-vr-release.pass"),
                         "SIGNING_FP_FILE": str(secrets_dir / "chaos-vr-release.sha256"),
                     },
                     clear=False,
                 ), \
                 redirect_stderr(io.StringIO()):
                self.assertEqual(rel.main(["--version", "1.20261228.0", "--seal-owner-companion", "--skip-gradle"]), 2)

            # Pre-existing symlink must be unlinked without modifying symlink target.
            victim = root / "victim.txt"
            victim.write_text("KEEP_ME\n", encoding="utf-8")
            victim.chmod(0o644)
            asset_path.parent.mkdir(parents=True, exist_ok=True)
            asset_path.symlink_to(victim)
            staged, created = rel.stage_owner_companion_asset(repo, tls, host="192.168.100.25", port=8765)
            try:
                self.assertFalse(staged.is_symlink())
                self.assertEqual(stat.S_IMODE(staged.stat().st_mode), 0o600)
                self.assertEqual(victim.read_text(encoding="utf-8"), "KEEP_ME\n")
                self.assertEqual(stat.S_IMODE(victim.stat().st_mode), 0o644)
                # Public build (without --seal-owner-companion) must fail closed on leftover asset!
                with mock.patch.object(rel, "ROOT", repo), redirect_stderr(io.StringIO()):
                    self.assertEqual(rel.main(["--version", "1.20261228.0", "--dist-dir", str(dist)]), 2)
            finally:
                rel._cleanup_owner_companion_asset(staged, created)

            # verify_apk_contents enforces presence when sealed and absence when public.
            sealed_apk = root / "sealed.apk"
            public_apk = root / "public.apk"
            with zipfile.ZipFile(sealed_apk, "w") as zf:
                zf.writestr("lib/arm64-v8a/libchaosvr.so", b"so")
                zf.writestr("assets/cas/cas_manifest.json", b"{}")
                zf.writestr("assets/owner-companion.uri", b"uri")
            with zipfile.ZipFile(public_apk, "w") as zf:
                zf.writestr("lib/arm64-v8a/libchaosvr.so", b"so")
                zf.writestr("assets/cas/cas_manifest.json", b"{}")
            rel.verify_apk_contents(sealed_apk, require_owner_companion=True)
            rel.verify_apk_contents(public_apk, require_owner_companion=False)
            with self.assertRaises(RuntimeError):
                rel.verify_apk_contents(public_apk, require_owner_companion=True)
            with self.assertRaises(RuntimeError):
                rel.verify_apk_contents(sealed_apk, require_owner_companion=False)

    def test_aapt2_badging_preflight_and_drive_cache_guard(self) -> None:
        sample_badging = (
            "package: name='org.automatest.chaosvr' versionCode='100361005' "
            "versionName='1.20261228.5' platformBuildVersionName='15'\n"
            "sdkVersion:'29'\n"
        )
        self.assertEqual(rel.parse_aapt2_badging(sample_badging), ("1.20261228.5", 100361005))
        with self.assertRaises(RuntimeError):
            rel.parse_aapt2_badging("sdkVersion:'29'\n")
        with self.assertRaises(RuntimeError):
            rel.parse_aapt2_badging("package: name='org.automatest.chaosvr' versionCode='1'\n")

        fake_apk = Path("/tmp/fake.apk")
        fake_aapt2 = Path("/usr/bin/aapt2")
        ok_proc = subprocess.CompletedProcess([], 0, stdout=sample_badging, stderr="")
        with mock.patch.object(rel.subprocess, "run", return_value=ok_proc):
            self.assertEqual(
                rel.verify_apk_badging(
                    fake_apk,
                    "1.20261228.5",
                    100361005,
                    baseline_version_code=100361004,
                    aapt2_bin=fake_aapt2,
                ),
                ("1.20261228.5", 100361005),
            )
            # Downgraded / equal versionCode blocked before/after aapt2
            with self.assertRaises(RuntimeError):
                rel.verify_apk_badging(
                    fake_apk,
                    "1.20261228.5",
                    100361005,
                    baseline_version_code=100361005,
                    aapt2_bin=fake_aapt2,
                )
            with self.assertRaises(RuntimeError):
                rel.verify_apk_badging(
                    fake_apk,
                    "1.20261228.5",
                    100361004,
                    baseline_version_code=100361005,
                    aapt2_bin=fake_aapt2,
                )
            # versionName mismatch rejected
            with self.assertRaises(RuntimeError):
                rel.verify_apk_badging(
                    fake_apk,
                    "1.20261228.6",
                    100361005,
                    baseline_version_code=100361004,
                    aapt2_bin=fake_aapt2,
                )
            # versionCode mismatch rejected
            with self.assertRaises(RuntimeError):
                rel.verify_apk_badging(
                    fake_apk,
                    "1.20261228.5",
                    100361006,
                    baseline_version_code=100361004,
                    aapt2_bin=fake_aapt2,
                )
            # Wrong package name rejected
            bad_pkg_proc = subprocess.CompletedProcess(
                [], 0, stdout="package: name='evil.pkg' versionCode='100361005' versionName='1.20261228.5'\n", stderr=""
            )
            with mock.patch.object(rel.subprocess, "run", return_value=bad_pkg_proc):
                with self.assertRaises(RuntimeError):
                    rel.verify_apk_badging(
                        fake_apk,
                        "1.20261228.5",
                        100361005,
                        baseline_version_code=100361004,
                        aapt2_bin=fake_aapt2,
                    )
            # Non-zero aapt2 exit surfaces stderr cleanly
            fail_proc = subprocess.CompletedProcess([], 1, stdout="", stderr="corrupt zip")
            with mock.patch.object(rel.subprocess, "run", return_value=fail_proc):
                with self.assertRaises(RuntimeError) as ctx_aapt:
                    rel.verify_apk_badging(
                        fake_apk,
                        "1.20261228.5",
                        100361005,
                        baseline_version_code=100361004,
                        aapt2_bin=fake_aapt2,
                    )
                self.assertIn("corrupt zip", str(ctx_aapt.exception))

        # CLI preflight fails closed on non-CalVer --version and versionCode <= baseline.
        with redirect_stderr(io.StringIO()):
            self.assertEqual(rel.main(["--version", "1.2.3", "--baseline-version-code", "0"]), 2)
            self.assertEqual(rel.main(["--version", "1.abcdefgh.0", "--baseline-version-code", "0"]), 2)
            self.assertEqual(
                rel.main([
                    "--version", "1.20261228.5",
                    "--baseline-version-code", "100361005",
                ]),
                2,
            )

        # Fresh Drive-ID upload naming & collision guard.
        sha_a = "1" * 64
        sha_b = "2" * 64
        sha_z = "3" * 64
        names_a = rel.compute_fresh_upload_names("v1.20261228.5", sha_a, sha_z)
        names_b = rel.compute_fresh_upload_names("v1.20261228.5", sha_b, sha_z)
        self.assertEqual(names_a["fresh_upload_apk_name"], "chaos-vr-v1.20261228.5-11111111.apk")
        self.assertEqual(names_a["fresh_upload_zip_name"], "chaos-vr-rog-baker-v1.20261228.5-33333333.zip")
        self.assertNotEqual(names_a["fresh_upload_apk_name"], names_b["fresh_upload_apk_name"])
        rel.verify_drive_upload_collision(names_b["fresh_upload_apk_name"], [names_a["fresh_upload_apk_name"]])
        with self.assertRaises(RuntimeError):
            rel.verify_drive_upload_collision(
                names_a["fresh_upload_apk_name"].upper(),
                [names_a["fresh_upload_apk_name"]],
            )
        with self.assertRaises(ValueError):
            rel.compute_fresh_upload_names("../bad", sha_a)
        with self.assertRaises(ValueError):
            rel.compute_fresh_upload_names("1.20261228.5", "not-hex")

        with tempfile.TemporaryDirectory() as td:
            jpath = Path(td) / "meta.json"
            jpath.write_text(json.dumps({"fresh_upload_apk_name": names_a["fresh_upload_apk_name"]}), encoding="utf-8")
            self.assertEqual(rel._load_known_drive_names(jpath), [names_a["fresh_upload_apk_name"]])
            tpath = Path(td) / "names.txt"
            tpath.write_text("# comment\n" + names_a["fresh_upload_apk_name"] + "\n", encoding="utf-8")
            self.assertEqual(rel._load_known_drive_names(tpath), [names_a["fresh_upload_apk_name"]])
            lpath = Path(td) / "list.json"
            lpath.write_text(json.dumps([names_a["fresh_upload_apk_name"]]), encoding="utf-8")
            self.assertEqual(rel._load_known_drive_names(lpath), [names_a["fresh_upload_apk_name"]])
            # rclone lsjson format extracts Name cleanly, falls back to basename(Path) if Name is empty
            rcpath = Path(td) / "rclone.json"
            rcpath.write_text(json.dumps([
                {"Name": names_a["fresh_upload_apk_name"], "Size": 100},
                {"Name": "", "Path": "sub/dir/other.apk"},
            ]), encoding="utf-8")
            self.assertEqual(
                rel._load_known_drive_names(rcpath),
                [names_a["fresh_upload_apk_name"], "other.apk"],
            )
            # Double-v prefix rejected cleanly by removeprefix("v")
            with self.assertRaises(ValueError):
                rel.compute_fresh_upload_names("vv1.20261228.5", sha_a)
            # Malformed / unrecognized JSON / non-string / symlink all fail closed
            bad_obj = Path(td) / "bad_obj.json"
            bad_obj.write_text(json.dumps({"unexpected": ["x"]}), encoding="utf-8")
            with self.assertRaises(ValueError):
                rel._load_known_drive_names(bad_obj)
            bad_list = Path(td) / "bad_list.json"
            bad_list.write_text(json.dumps([{"NoNameHere": 1}]), encoding="utf-8")
            with self.assertRaises(ValueError):
                rel._load_known_drive_names(bad_list)
            sym = Path(td) / "sym.json"
            sym.symlink_to(jpath)
            with self.assertRaises(ValueError):
                rel._load_known_drive_names(sym)
            with redirect_stderr(io.StringIO()):
                self.assertEqual(
                    rel.main(["--version", "1.20261228.5", "--known-drive-names", str(bad_obj)]),
                    2,
                )
            with redirect_stderr(io.StringIO()):
                self.assertEqual(
                    rel.main(["--version", "vv1.20261228.5"]),
                    2,
                )
            fake_apk = Path(td) / "dummy.apk"
            fake_apk.write_bytes(b"apk")
            with self.assertRaises(ValueError):
                rel.verify_apk_badging(
                    fake_apk,
                    "v1.20261228.5",
                    100361005,
                    baseline_version_code=100361004,
                )
            fake_aapt = Path(td) / "fake_aapt2.py"
            fake_aapt.write_text(
                "#!/usr/bin/env python3\n"
                "print(\"package: name='org.automatest.chaosvr' versionCode='100361005' versionName='v1.20261228.5'\")\n",
                encoding="utf-8",
            )
            fake_aapt.chmod(0o755)
            with self.assertRaises(RuntimeError):
                rel.verify_apk_badging(
                    fake_apk,
                    "1.20261228.5",
                    100361005,
                    baseline_version_code=100361004,
                    aapt2_bin=fake_aapt,
                )

    def test_javac_validated_jdk_probe_rejects_jre_and_preflight_only_works(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            fake_home = root / "home"
            jre_dir = root / "jre-21"
            (jre_dir / "bin").mkdir(parents=True)
            (jre_dir / "bin" / "java").write_text("#!/bin/sh\n", encoding="utf-8")
            (jre_dir / "bin" / "java").chmod(0o755)

            jdk_dir = fake_home / ".jdks" / "temurin-21"
            (jdk_dir / "bin").mkdir(parents=True)
            javac_path = jdk_dir / "bin" / "javac"
            javac_path.write_text("#!/bin/sh\n", encoding="utf-8")
            javac_path.chmod(0o755)

            sdk_bt = fake_home / "Android" / "Sdk" / "build-tools" / "35.0.0"
            sdk_bt.mkdir(parents=True)
            for tool_name in ("zipalign", "apksigner", "aapt2"):
                tp = sdk_bt / tool_name
                tp.write_text("#!/bin/sh\n", encoding="utf-8")
                tp.chmod(0o755)

            # JRE-only JAVA_HOME must be skipped in favor of ~/.jdks/temurin-21 containing javac.
            with mock.patch.dict(
                os.environ,
                {"JAVA_HOME": str(jre_dir), "ANDROID_HOME": str(fake_home / "Android" / "Sdk"), "ANDROID_SDK_ROOT": ""},
                clear=False,
            ), mock.patch.object(rel.Path, "home", return_value=fake_home), mock.patch.object(rel.shutil, "which", return_value=None):
                resolved = rel.find_valid_jdk()
                self.assertEqual(resolved, jdk_dir)
                env = rel.build_gradle_env(resolved)
                self.assertEqual(env["JAVA_HOME"], str(jdk_dir))
                self.assertTrue(env["PATH"].startswith(str(jdk_dir / "bin")))

                out_buf = io.StringIO()
                with redirect_stdout(out_buf):
                    code = rel.main(["--version", "1.20270101.0", "--preflight-only", "--skip-signing-check", "--json"])
                self.assertEqual(code, 0)
                report = json.loads(out_buf.getvalue())
                self.assertTrue(report["ok"])
                self.assertEqual(report["jdk_home"], str(jdk_dir))
                self.assertFalse(report["signing_configured"])

            # Removing javac fails closed cleanly (exit 2).
            javac_path.unlink()
            with mock.patch.dict(
                os.environ,
                {"JAVA_HOME": str(jre_dir), "ANDROID_HOME": str(fake_home / "Android" / "Sdk"), "ANDROID_SDK_ROOT": ""},
                clear=False,
            ), mock.patch.object(rel.Path, "home", return_value=fake_home), mock.patch.object(rel.shutil, "which", return_value=None), \
                 mock.patch.object(rel, "_is_valid_jdk_home", return_value=False):
                with self.assertRaises(FileNotFoundError):
                    rel.find_valid_jdk()
                err_buf = io.StringIO()
                with redirect_stderr(err_buf):
                    self.assertEqual(rel.main(["--version", "1.20270101.0", "--preflight-only", "--skip-signing-check"]), 2)
                self.assertIn("bin/javac", err_buf.getvalue())


if __name__ == "__main__":
    unittest.main()
