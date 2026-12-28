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


if __name__ == "__main__":
    unittest.main()
