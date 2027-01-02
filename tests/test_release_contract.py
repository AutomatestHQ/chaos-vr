# SPDX-License-Identifier: MIT
"""Unit tests for Chaos VR D25-A universal release contract CLI (scripts/release/release_contract.py)."""
from __future__ import annotations

import io
import json
import os
import stat
import subprocess
import sys
import tempfile
import unittest
import zipfile
from contextlib import redirect_stdout
from pathlib import Path
from unittest import mock

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "scripts" / "release"))

import build_v1_release  # noqa: E402
import release_contract as rc  # noqa: E402


def _make_fake_dist(root: Path, version: str = "1.20270101.2", *, sealed: bool = False) -> Path:
    dist = root / "dist"
    dist.mkdir(parents=True, exist_ok=True)
    apk_name = f"chaos-vr-v{version}.apk"
    zip_name = f"chaos-vr-rog-baker-v{version}.zip"
    apk_path = dist / apk_name
    with zipfile.ZipFile(apk_path, "w") as zf:
        zf.writestr("lib/arm64-v8a/libchaosvr.so", b"\x7fELF" + b"\x00" * 32)
        zf.writestr("assets/cas/cas_manifest.json", b'{"version":1}')
        if sealed:
            zf.writestr("assets/owner-companion.uri", b"chaosvr://pair?host=192.168.1.10")

    baker_src = root / "baker_src"
    (baker_src / "chaos_vr_baker").mkdir(parents=True)
    (baker_src / "chaos_vr_baker" / "__init__.py").write_text("# SPDX-License-Identifier: MIT\n", encoding="utf-8")
    (baker_src / "pyproject.toml").write_text("[project]\nname='chaos-vr-rog-baker'\n", encoding="utf-8")

    meta = {
        "schema_version": 1,
        "version": version,
        "android_version_code": 100365002,
        "commit_sha": "abc1234",
    }
    build_v1_release.build_deterministic_baker_zip(baker_src, dist / zip_name, version=version, release_meta=meta)
    (dist / "RELEASE_META.json").write_text(json.dumps(meta, indent=2, sort_keys=True) + "\n", encoding="utf-8")
    build_v1_release.write_and_verify_sha256sums(dist, [apk_name, zip_name, "RELEASE_META.json"])
    return dist


class ReleaseContractTest(unittest.TestCase):
    def test_preflight_validates_javac_jdk_and_rejects_shallow_clone(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            jre_dir = root / "jre-only"
            (jre_dir / "bin").mkdir(parents=True)
            (jre_dir / "bin" / "java").write_text("#!/bin/sh\n", encoding="utf-8")
            (jre_dir / "bin" / "java").chmod(0o755)

            jdk_dir = root / "jdk-21"
            (jdk_dir / "bin").mkdir(parents=True)
            javac_bin = jdk_dir / "bin" / "javac"
            javac_bin.write_text("#!/bin/sh\n", encoding="utf-8")
            javac_bin.chmod(0o755)

            sdk = root / "sdk" / "build-tools" / "35.0.0"
            sdk.mkdir(parents=True)
            for tool in ("aapt2", "zipalign", "apksigner"):
                t = sdk / tool
                t.write_text("#!/bin/sh\n", encoding="utf-8")
                t.chmod(0o755)

            with mock.patch.dict(
                os.environ,
                {"JAVA_HOME": str(jdk_dir), "ANDROID_HOME": str(root / "sdk"), "ANDROID_SDK_ROOT": ""},
                clear=False,
            ):
                res = rc.run_preflight(ROOT, version="1.20270101.2", skip_signing_check=True)
            self.assertTrue(res["ok"])
            self.assertEqual(res["jdk_home"], str(jdk_dir))
            self.assertEqual(res["version"], "1.20270101.2")
            self.assertEqual(res["version_code"], 100365002)

            # Shallow clone rejected when --version is not overridden
            shallow_proc = subprocess.CompletedProcess([], 0, stdout="true\n", stderr="")
            with mock.patch.object(rc.subprocess, "run", return_value=shallow_proc):
                with self.assertRaises(RuntimeError) as ctx:
                    rc.run_preflight(ROOT, skip_signing_check=True)
                self.assertIn("Shallow git clone", str(ctx.exception))

    def test_verify_dist_dir_checks_dual_release_meta_and_sealed_vs_public(self) -> None:
        version = "1.20270101.2"
        vcode = 100365002
        with tempfile.TemporaryDirectory() as td:
            dist = _make_fake_dist(Path(td), version=version, sealed=True)
            fake_aapt2 = (
                f"package: name='org.automatest.chaosvr' versionCode='{vcode}' versionName='{version}'\n"
                "application-label:'Chaos VR'\n"
            )
            fake_signer = "Verifies\nSigner #1 certificate SHA-256 digest: " + ("b" * 64) + "\n"

            def fake_run(cmd: list[str], **kwargs: object) -> subprocess.CompletedProcess[str]:
                exe = Path(cmd[0]).name
                if exe == "aapt2":
                    return subprocess.CompletedProcess(cmd, 0, stdout=fake_aapt2, stderr="")
                if exe == "apksigner":
                    self.assertIn("--min-sdk-version", cmd)
                    self.assertIn("24", cmd)
                    return subprocess.CompletedProcess(cmd, 0, stdout=fake_signer, stderr="")
                raise AssertionError(f"unexpected cmd: {cmd}")

            with mock.patch.object(rc.verify_release_artifacts.subprocess, "run", side_effect=fake_run):
                # Sealed APK passes when sealed=True
                ok = rc.verify_dist_dir(
                    dist,
                    sealed=True,
                    aapt2_bin=Path("/usr/bin/aapt2"),
                    apksigner_bin=Path("/usr/bin/apksigner"),
                )
                self.assertTrue(ok["ok"])
                self.assertTrue(ok["baker_zip"]["dual_release_meta"])

                # Same sealed APK FAILS CLOSED when sealed=False (public verification)
                with self.assertRaises(RuntimeError):
                    rc.verify_dist_dir(
                        dist,
                        sealed=False,
                        aapt2_bin=Path("/usr/bin/aapt2"),
                        apksigner_bin=Path("/usr/bin/apksigner"),
                    )

    def test_publish_flat_drive_checks_one_way_before_archiving_and_rejects_versioned_remote(self) -> None:
        version = "1.20270101.2"
        with tempfile.TemporaryDirectory() as td:
            dist = _make_fake_dist(Path(td), version=version, sealed=True)

            # Reject versioned Drive subfolder target (D25-A requires flat-latest gdrive:chaos-vr)
            with self.assertRaises(ValueError):
                rc.publish_flat_drive(dist, remote="gdrive:chaos-vr/v1.20270101.2", dry_run=True)

            existing_files = [
                {"Name": "chaos-vr-v1.20261231.14-aaaaaaaa.apk"},
                {"Name": "chaos-vr-rog-baker-v1.20261231.14-bbbbbbbb.zip"},
                {"Name": "RELEASE_META.json"},
                {"Name": "SHA256SUMS.txt"},
            ]
            existing_dirs = [
                {"Name": "v1.20261231.14"},
                {"Name": "movies"},
                {"Name": "archived-superseded"},
            ]
            commands: list[list[str]] = []

            def fake_rclone(cmd: list[str], **kwargs: object) -> subprocess.CompletedProcess[str]:
                commands.append(cmd)
                if cmd[:3] == ["rclone", "lsjson", "--files-only"]:
                    return subprocess.CompletedProcess(cmd, 0, stdout=json.dumps(existing_files), stderr="")
                if cmd[:3] == ["rclone", "lsjson", "--dirs-only"]:
                    return subprocess.CompletedProcess(cmd, 0, stdout=json.dumps(existing_dirs), stderr="")
                return subprocess.CompletedProcess(cmd, 0, stdout="", stderr="")

            with mock.patch.object(rc.subprocess, "run", side_effect=fake_rclone):
                res = rc.publish_flat_drive(dist, remote="gdrive:chaos-vr", migrate_legacy=True, dry_run=False)

            self.assertTrue(res["ok"])
            self.assertEqual(res["remote"], "gdrive:chaos-vr")
            # Verify strict ordering: copy -> check --one-way -> moveto archive (never touches movies/)
            copy_idx = next(i for i, c in enumerate(commands) if c[:2] == ["rclone", "copy"])
            check_idx = next(i for i, c in enumerate(commands) if c[:3] == ["rclone", "check", "--one-way"])
            moveto_indices = [i for i, c in enumerate(commands) if c[:2] == ["rclone", "moveto"]]
            move_indices = [i for i, c in enumerate(commands) if c[:2] == ["rclone", "move"]]
            self.assertLess(copy_idx, check_idx)
            self.assertEqual(len(moveto_indices), 2)  # 2 superseded files
            self.assertEqual(len(move_indices), 1)    # 1 legacy v1.20261231.14 dir
            self.assertTrue(all(idx > check_idx for idx in moveto_indices + move_indices))
            self.assertFalse(any("movies" in " ".join(c) for c in commands))

            # If rclone check --one-way fails, ZERO moveto archive commands may execute!
            commands_fail: list[list[str]] = []

            def fake_rclone_check_fails(cmd: list[str], **kwargs: object) -> subprocess.CompletedProcess[str]:
                commands_fail.append(cmd)
                if cmd[:3] == ["rclone", "lsjson", "--files-only"]:
                    return subprocess.CompletedProcess(cmd, 0, stdout=json.dumps(existing_files), stderr="")
                if cmd[:3] == ["rclone", "check", "--one-way"]:
                    return subprocess.CompletedProcess(cmd, 1, stdout="", stderr="1 differences found")
                return subprocess.CompletedProcess(cmd, 0, stdout="", stderr="")

            with mock.patch.object(rc.subprocess, "run", side_effect=fake_rclone_check_fails):
                with self.assertRaises(RuntimeError) as ctx:
                    rc.publish_flat_drive(dist, remote="gdrive:chaos-vr", dry_run=False)
                self.assertIn("refusing to archive", str(ctx.exception))
            self.assertFalse(any(c[:2] == ["rclone", "moveto"] for c in commands_fail))

    def test_upgrade_local_baker_versioned_dir_dual_meta_atomic_symlink_and_zipslip_guard(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            opt_dir = root / "opt"
            opt_dir.mkdir()
            old_dir = opt_dir / "chaos-vr-baker-v1.20261231.14"
            (old_dir / ".venv").mkdir(parents=True)
            (old_dir / "sentinel.txt").write_text("do-not-mutate\n", encoding="utf-8")
            current_link = opt_dir / "chaos-vr-baker-current"
            os.symlink(str(old_dir), str(current_link))

            dist = _make_fake_dist(root, version="1.20270101.2")
            bzip = dist / "chaos-vr-rog-baker-v1.20270101.2.zip"

            buf = io.StringIO()
            with redirect_stdout(buf):
                code = rc.main([
                    "upgrade-local",
                    "--baker-zip", str(bzip),
                    "--opt-dir", str(opt_dir),
                    "--json",
                ])
            self.assertEqual(code, 0)
            payload = json.loads(buf.getvalue())
            self.assertTrue(payload["ok"])
            new_dir = opt_dir / "chaos-vr-baker-v1.20270101.2"
            self.assertTrue(new_dir.is_dir())
            self.assertTrue(current_link.is_symlink())
            self.assertEqual(Path(os.readlink(current_link)), new_dir)
            # Old versioned dir remained untouched
            self.assertEqual((old_dir / "sentinel.txt").read_text(encoding="utf-8"), "do-not-mutate\n")
            # Dual RELEASE_META.json present and identical
            self.assertEqual(
                (new_dir / "RELEASE_META.json").read_bytes(),
                (new_dir / "chaos_vr_baker" / "RELEASE_META.json").read_bytes(),
            )
            # Shared .venv symlinked cleanly
            self.assertTrue((new_dir / ".venv").is_symlink())
            self.assertEqual((new_dir / ".venv").resolve(), (old_dir / ".venv").resolve())

            # ZipSlip archive must fail closed
            evil_zip = root / "evil.zip"
            with zipfile.ZipFile(evil_zip, "w") as zf:
                zf.writestr("RELEASE_META.json", json.dumps({"version": "1.20270101.3"}))
                zf.writestr("chaos_vr_baker/RELEASE_META.json", json.dumps({"version": "1.20270101.3"}))
                zf.writestr("../escape.txt", b"pwned")
            with self.assertRaises(RuntimeError):
                rc.upgrade_local_baker(evil_zip, opt_dir=opt_dir)

            # Symlink member inside zip must fail closed
            sym_zip = root / "sym.zip"
            with zipfile.ZipFile(sym_zip, "w") as zf:
                zf.writestr("RELEASE_META.json", json.dumps({"version": "1.20270101.4"}))
                zf.writestr("chaos_vr_baker/RELEASE_META.json", json.dumps({"version": "1.20270101.4"}))
                zi = zipfile.ZipInfo("chaos_vr_baker/bad_link")
                zi.external_attr = (stat.S_IFLNK | 0o777) << 16
                zf.writestr(zi, "/etc/passwd")
            with self.assertRaises(RuntimeError):
                rc.upgrade_local_baker(sym_zip, opt_dir=opt_dir)

    def test_r1_hardening_symlink_target_remote_injection_calver_suffix_badzip_and_health_rollback(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            dist = _make_fake_dist(root, version="1.20270101.5", sealed=True)

            # 1. Leading-dash rclone flag injection rejected & -android-arm64.apk CalVer suffix parsed cleanly
            with self.assertRaises(ValueError):
                rc.publish_flat_drive(dist, remote="-flag:evil", dry_run=True)
            self.assertEqual(
                rc._infer_calver_from_filename("chaos-vr-v1.20261231.14-android-arm64.apk"),
                "1.20261231.14",
            )

            # 2. Symlink target_dir & invalid health-url scheme fail closed
            opt_dir = root / "opt"
            opt_dir.mkdir()
            bzip = dist / "chaos-vr-rog-baker-v1.20270101.5.zip"
            sym_target = opt_dir / "chaos-vr-baker-v1.20270101.5"
            sym_target.symlink_to(root / "nonexistent")
            with self.assertRaises(ValueError):
                rc.upgrade_local_baker(bzip, opt_dir=opt_dir, force=True)
            sym_target.unlink()

            with self.assertRaises(ValueError):
                rc.upgrade_local_baker(bzip, opt_dir=opt_dir, health_url="file:///etc/passwd")

            # 3. Failed post-restart health probe rolls back chaos-vr-baker-current symlink
            prev_dir = opt_dir / "chaos-vr-baker-v1.20261231.14"
            prev_dir.mkdir()
            cur_link = opt_dir / "chaos-vr-baker-current"
            os.symlink(str(prev_dir), str(cur_link))
            with mock.patch.object(rc.subprocess, "run", return_value=subprocess.CompletedProcess([], 0, "Linger=yes\n", "")), \
                 mock.patch.object(rc, "_open_health_request", side_effect=OSError("connection refused")):
                with self.assertRaises(RuntimeError) as ctx:
                    rc.upgrade_local_baker(
                        bzip,
                        opt_dir=opt_dir,
                        restart_service=True,
                        health_url="http://127.0.0.1:8765/health",
                    )
                self.assertIn("rolled back", str(ctx.exception))
            self.assertEqual(Path(os.readlink(cur_link)), prev_dir)

            # 4. Corrupt zip exits cleanly via CLI main() (rc=1, no unhandled traceback)
            bad_zip = root / "corrupt.zip"
            bad_zip.write_bytes(b"not-a-zip")
            buf = io.StringIO()
            with redirect_stdout(buf):
                code = rc.main(["upgrade-local", "--baker-zip", str(bad_zip), "--opt-dir", str(opt_dir), "--json"])
            self.assertEqual(code, 1)
            self.assertFalse(json.loads(buf.getvalue())["ok"])

    def test_r2_hardening_tls_health_auth_systemctl_rollback_service_flag_symlink_zip_and_build_json(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            dist = _make_fake_dist(root, version="1.20270101.6", sealed=True)
            bzip = dist / "chaos-vr-rog-baker-v1.20270101.6.zip"
            opt_dir = root / "opt"
            opt_dir.mkdir()

            # 1. Symlink baker_zip rejected before resolve()
            sym_bzip = root / "link.zip"
            sym_bzip.symlink_to(bzip)
            with self.assertRaises(ValueError):
                rc.upgrade_local_baker(sym_bzip, opt_dir=opt_dir)

            # 2. Leading-dash service_name rejected
            with self.assertRaises(ValueError):
                rc.upgrade_local_baker(bzip, opt_dir=opt_dir, service_name="--root=/tmp")

            # 3. _probe_companion_health attaches X-ChaosVR-Token and prefers leaf-cert.pem (with cert.pem fallback)
            tls_dir = root / "tls"
            tls_dir.mkdir()
            (tls_dir / "token.hex").write_text("0123456789abcdef0123456789abcdef\n", encoding="utf-8")
            (tls_dir / "cert.pem").write_text("LEGACY-CERT\n", encoding="utf-8")
            (tls_dir / "leaf-cert.pem").write_text("LEAF-CERT\n", encoding="utf-8")
            captured: dict[str, object] = {}

            class _FakeResp:
                status = 200

                def __enter__(self) -> "_FakeResp":
                    return self

                def __exit__(self, *args: object) -> None:
                    pass

            class _FakeCtx:
                minimum_version: object = None

            fake_ctx = _FakeCtx()

            def fake_open(req: object, *, ssl_ctx: object = None, timeout: float = 0) -> _FakeResp:
                captured["req"] = req
                captured["context"] = ssl_ctx
                return _FakeResp()

            with mock.patch.object(rc.ssl, "create_default_context", return_value=fake_ctx) as ctx_mock, \
                 mock.patch.object(rc, "_open_health_request", side_effect=fake_open):
                status = rc._probe_companion_health(
                    "https://127.0.0.1:8765/api/v1/health",
                    companion_tls_dir=tls_dir,
                )
            self.assertEqual(status, 200)
            ctx_mock.assert_called_once_with(cadata="LEAF-CERT\n")
            self.assertIs(captured["context"], fake_ctx)
            self.assertEqual(fake_ctx.minimum_version, rc.ssl.TLSVersion.TLSv1_3)
            req_obj = captured["req"]
            self.assertEqual(req_obj.get_header("X-chaosvr-token"), "0123456789abcdef0123456789abcdef")

            # Legacy cert.pem fallback remains supported when leaf-cert.pem is absent.
            (tls_dir / "leaf-cert.pem").unlink()
            with mock.patch.object(rc.ssl, "create_default_context", return_value=fake_ctx) as legacy_ctx_mock, \
                 mock.patch.object(rc, "_open_health_request", side_effect=fake_open):
                self.assertEqual(
                    rc._probe_companion_health(
                        "https://127.0.0.1:8765/api/v1/health",
                        companion_tls_dir=tls_dir,
                    ),
                    200,
                )
            legacy_ctx_mock.assert_called_once_with(cadata="LEGACY-CERT\n")

            # Cleartext http:// NEVER attaches X-ChaosVR-Token even when companion_tls_dir exists.
            captured.clear()
            with mock.patch.object(rc, "_open_health_request", side_effect=fake_open):
                self.assertEqual(
                    rc._probe_companion_health(
                        "http://127.0.0.1:8765/api/v1/health",
                        companion_tls_dir=tls_dir,
                    ),
                    200,
                )
            self.assertIsNone(captured["context"])
            self.assertIsNone(captured["req"].get_header("X-chaosvr-token"))

            # Missing both leaf-cert.pem and cert.pem on https:// fails closed (zero OS CA fallback).
            (tls_dir / "cert.pem").unlink()
            with self.assertRaises(FileNotFoundError):
                rc._probe_companion_health(
                    "https://127.0.0.1:8765/api/v1/health",
                    companion_tls_dir=tls_dir,
                )

            # Non-regular leaf-cert.pem (directory) fails closed without falling back to cert.pem.
            (tls_dir / "cert.pem").write_text("LEGACY-CERT\n", encoding="utf-8")
            (tls_dir / "leaf-cert.pem").mkdir()
            with self.assertRaises(ValueError):
                rc._probe_companion_health(
                    "https://127.0.0.1:8765/api/v1/health",
                    companion_tls_dir=tls_dir,
                )
            (tls_dir / "leaf-cert.pem").rmdir()

            # Symlink companion_tls_dir, cert.pem, and token.hex fail closed.
            sym_dir_link = root / "sym-tls-dir"
            sym_dir_link.symlink_to(tls_dir)
            with self.assertRaises(ValueError):
                rc._probe_companion_health(
                    "https://127.0.0.1:8765/api/v1/health",
                    companion_tls_dir=sym_dir_link,
                )
            (tls_dir / "cert.pem").unlink()
            real_cert = root / "real.pem"
            real_cert.write_text("REAL\n", encoding="utf-8")
            (tls_dir / "cert.pem").symlink_to(real_cert)
            with self.assertRaises(ValueError):
                rc._probe_companion_health(
                    "https://127.0.0.1:8765/api/v1/health",
                    companion_tls_dir=tls_dir,
                )
            (tls_dir / "cert.pem").unlink()
            (tls_dir / "leaf-cert.pem").write_text("LEAF-CERT\n", encoding="utf-8")
            (tls_dir / "token.hex").unlink()
            real_tok = root / "real.tok"
            real_tok.write_text("0123456789abcdef0123456789abcdef\n", encoding="utf-8")
            (tls_dir / "token.hex").symlink_to(real_tok)
            with mock.patch.object(rc.ssl, "create_default_context", return_value=fake_ctx):
                with self.assertRaises(ValueError):
                    rc._probe_companion_health(
                        "https://127.0.0.1:8765/api/v1/health",
                        companion_tls_dir=tls_dir,
                    )

            # 4. systemctl failure triggers symlink rollback to previous version
            prev_dir = opt_dir / "chaos-vr-baker-v1.20261231.14"
            prev_dir.mkdir()
            cur_link = opt_dir / "chaos-vr-baker-current"
            os.symlink(str(prev_dir), str(cur_link))

            def fake_sys_fail(cmd: list[str], **kwargs: object) -> subprocess.CompletedProcess[str]:
                if cmd[:2] == ["loginctl", "show-user"]:
                    return subprocess.CompletedProcess(cmd, 0, "Linger=yes\n", "")
                if cmd[:3] == ["systemctl", "--user", "restart"] and kwargs.get("check"):
                    raise subprocess.CalledProcessError(1, cmd)
                return subprocess.CompletedProcess(cmd, 0, "", "")

            with mock.patch.object(rc.subprocess, "run", side_effect=fake_sys_fail):
                with self.assertRaises(RuntimeError) as ctx_sys:
                    rc.upgrade_local_baker(bzip, opt_dir=opt_dir, restart_service=True)
                self.assertIn("rolled back current symlink", str(ctx_sys.exception))
            self.assertEqual(Path(os.readlink(cur_link)), prev_dir)

            # 5. build-sealed --companion-relay-url without --seal-owner-companion fails closed with valid JSON
            buf = io.StringIO()
            err = io.StringIO()
            with redirect_stdout(buf), mock.patch.object(sys, "stderr", err):
                code = rc.main([
                    "build-sealed",
                    "--version", "1.20270101.6",
                    "--companion-relay-url", "https://relay.example.com",
                    "--json",
                ])
            self.assertEqual(code, 2)
            parsed = json.loads(buf.getvalue())
            self.assertFalse(parsed["ok"])

    def test_standalone_signing_and_release_guide_matches_d21a_d25a_and_is_secret_free(self) -> None:
        guide = ROOT / "docs" / "SIGNING_AND_RELEASE.md"
        self.assertTrue(guide.is_file(), "docs/SIGNING_AND_RELEASE.md must exist")
        text = guide.read_text(encoding="utf-8")

        for token in (
            "D21-A",
            "D25-A",
            "scripts/release/release_contract.py",
            "preflight",
            "build-sealed",
            "verify",
            "publish-drive",
            "upgrade-local",
            "SIGNING_P12_PATH",
            "SIGNING_PASS_FILE",
            "SIGNING_FP_FILE",
            "-template-debug-signed.apk",
            "cloudflared-adopted-watchdog",
        ):
            self.assertIn(token, text, f"docs/SIGNING_AND_RELEASE.md missing required token: {token}")

        # Must pass zero-secret / policy scanner cleanly.
        self.assertEqual(rc.verify_release_artifacts.scan_for_secret_leaks([guide]), [])

        # Must be linked from AGENTS.md, README.md, and llms.txt.
        for doc_rel in ("AGENTS.md", "README.md", "llms.txt"):
            doc_text = (ROOT / doc_rel).read_text(encoding="utf-8")
            self.assertIn("docs/SIGNING_AND_RELEASE.md", doc_text, f"{doc_rel} must link docs/SIGNING_AND_RELEASE.md")

    def test_probe_companion_health_live_tls13_leaf_cert_pem_and_symlink_rollback(self) -> None:
        import threading
        import urllib.error

        sys.path.insert(0, str(ROOT / "tools" / "rog-baker"))
        from chaos_vr_baker import companion_server

        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            cert_dir = root / "companion-tls"
            movies_dir = root / "movies"
            exp_dir = root / "experiences"
            thumbs_dir = root / "thumbs"
            movies_dir.mkdir()
            exp_dir.mkdir()

            cert_path, _key_path, _pin = companion_server.ensure_pinned_tls_cert(cert_dir, san_ips=["127.0.0.1"])
            self.assertEqual(cert_path.name, "leaf-cert.pem")
            self.assertTrue(cert_path.is_file())
            self.assertFalse((cert_dir / "cert.pem").exists())

            srv = companion_server.CompanionServer(
                movies_dir,
                exp_dir,
                host="127.0.0.1",
                port=0,
                cert_dir=cert_dir,
                thumbs_dir=thumbs_dir,
            )
            th = threading.Thread(target=srv.serve_forever, daemon=True)
            th.start()
            try:
                health_url = f"https://127.0.0.1:{srv.port}/api/v1/health"
                # Real pinned TLSv1.3 probe using leaf-cert.pem + token.hex succeeds with HTTP 200.
                status = rc._probe_companion_health(health_url, companion_tls_dir=cert_dir)
                self.assertEqual(status, 200)

                # Without companion_tls_dir, self-signed leaf cert fails closed (TLS verification active).
                with self.assertRaises(urllib.error.URLError):
                    rc._probe_companion_health(health_url, companion_tls_dir=None)

                # Symlink leaf-cert.pem fails closed and triggers upgrade_local_baker symlink rollback.
                sym_tls = root / "sym-tls"
                sym_tls.mkdir()
                (sym_tls / "leaf-cert.pem").symlink_to(cert_path)
                (sym_tls / "token.hex").write_text(srv.token + "\n", encoding="utf-8")
                with self.assertRaises(ValueError):
                    rc._probe_companion_health(health_url, companion_tls_dir=sym_tls)

                dist = _make_fake_dist(root, version="1.20270101.7", sealed=True)
                bzip = dist / "chaos-vr-rog-baker-v1.20270101.7.zip"
                opt_dir = root / "opt"
                opt_dir.mkdir()
                prev_dir = opt_dir / "chaos-vr-baker-v1.20261231.14"
                prev_dir.mkdir()
                cur_link = opt_dir / "chaos-vr-baker-current"
                os.symlink(str(prev_dir), str(cur_link))

                with mock.patch.object(
                    rc.subprocess,
                    "run",
                    return_value=subprocess.CompletedProcess([], 0, "Linger=yes\n", ""),
                ):
                    with self.assertRaises(RuntimeError) as ctx_rb:
                        rc.upgrade_local_baker(
                            bzip,
                            opt_dir=opt_dir,
                            restart_service=True,
                            health_url=health_url,
                            companion_tls_dir=sym_tls,
                        )
                    self.assertIn("rolled back current symlink", str(ctx_rb.exception))
                self.assertEqual(Path(os.readlink(cur_link)), prev_dir)

                # HTTPException (e.g. BadStatusLine) during probe also rolls back symlink cleanly.
                import http.client

                with mock.patch.object(
                    rc.subprocess,
                    "run",
                    return_value=subprocess.CompletedProcess([], 0, "Linger=yes\n", ""),
                ), mock.patch.object(
                    rc,
                    "_open_health_request",
                    side_effect=http.client.BadStatusLine("truncated"),
                ):
                    with self.assertRaises(RuntimeError) as ctx_http:
                        rc.upgrade_local_baker(
                            bzip,
                            opt_dir=opt_dir,
                            force=True,
                            restart_service=True,
                            health_url=health_url,
                            companion_tls_dir=cert_dir,
                        )
                    self.assertIn("rolled back current symlink", str(ctx_http.exception))
                self.assertEqual(Path(os.readlink(cur_link)), prev_dir)

                # loginctl OSError also rolls back chaos-vr-baker-current cleanly without masking failure.
                with mock.patch.object(rc.subprocess, "run", side_effect=OSError("loginctl missing")):
                    with self.assertRaises(RuntimeError) as ctx_lc:
                        rc.upgrade_local_baker(
                            bzip,
                            opt_dir=opt_dir,
                            force=True,
                            restart_service=True,
                            health_url=health_url,
                            companion_tls_dir=cert_dir,
                        )
                    self.assertIn("rolled back current symlink", str(ctx_lc.exception))
                self.assertEqual(Path(os.readlink(cur_link)), prev_dir)

                # FIFO at leaf-cert.pem fails closed immediately (O_NONBLOCK) without hanging.
                if hasattr(os, "mkfifo"):
                    fifo_tls = root / "fifo-tls"
                    fifo_tls.mkdir()
                    os.mkfifo(fifo_tls / "leaf-cert.pem")
                    with self.assertRaises(ValueError):
                        rc._probe_companion_health(health_url, companion_tls_dir=fifo_tls)

                # HTTPS 3xx redirect MUST fail closed without forwarding X-ChaosVR-Token to redirect target.
                import ssl
                from http.server import BaseHTTPRequestHandler, HTTPServer

                target_hits: list[str] = []

                class _SinkHandler(BaseHTTPRequestHandler):
                    def do_GET(self) -> None:
                        target_hits.append(self.headers.get("X-ChaosVR-Token", ""))
                        self.send_response(200)
                        self.end_headers()

                    def log_message(self, format: str, *args: object) -> None:
                        return

                sink_srv = HTTPServer(("127.0.0.1", 0), _SinkHandler)
                sink_port = sink_srv.server_address[1]
                sink_th = threading.Thread(target=sink_srv.serve_forever, daemon=True)
                sink_th.start()

                class _RedirectHandler(BaseHTTPRequestHandler):
                    def do_GET(self) -> None:
                        self.send_response(302)
                        self.send_header("Location", f"http://127.0.0.1:{sink_port}/steal")
                        self.end_headers()

                    def log_message(self, format: str, *args: object) -> None:
                        return

                redir_srv = HTTPServer(("127.0.0.1", 0), _RedirectHandler)
                r_ssl = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
                r_ssl.minimum_version = ssl.TLSVersion.TLSv1_3
                r_ssl.load_cert_chain(certfile=str(cert_path), keyfile=str(_key_path))
                redir_srv.socket = r_ssl.wrap_socket(redir_srv.socket, server_side=True)
                r_th = threading.Thread(target=redir_srv.serve_forever, daemon=True)
                r_th.start()
                try:
                    with self.assertRaises(urllib.error.HTTPError) as redir_err:
                        rc._probe_companion_health(
                            f"https://127.0.0.1:{redir_srv.server_address[1]}/api/v1/health",
                            companion_tls_dir=cert_dir,
                        )
                    with redir_err.exception as err_fp:
                        self.assertEqual(err_fp.code, 302)
                    self.assertEqual(target_hits, [])
                finally:
                    redir_srv.shutdown()
                    redir_srv.server_close()
                    r_th.join(timeout=5)
                    sink_srv.shutdown()
                    sink_srv.server_close()
                    sink_th.join(timeout=5)
            finally:
                srv.shutdown()
                th.join(timeout=5)

    def test_preflight_enforces_0600_signing_file_modes_and_gitignore_idsig(self) -> None:
        gitignore_lines = {
            line.strip()
            for line in (ROOT / ".gitignore").read_text(encoding="utf-8").splitlines()
            if line.strip() and not line.strip().startswith("#")
        }
        self.assertIn("*.idsig", gitignore_lines, ".gitignore must exclude apksigner *.idsig sidecars")

        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            jdk_dir = root / "jdk-21"
            (jdk_dir / "bin").mkdir(parents=True)
            javac_bin = jdk_dir / "bin" / "javac"
            javac_bin.write_text("#!/bin/sh\n", encoding="utf-8")
            javac_bin.chmod(0o755)

            sdk = root / "sdk" / "build-tools" / "35.0.0"
            sdk.mkdir(parents=True)
            for tool in ("aapt2", "zipalign", "apksigner"):
                t = sdk / tool
                t.write_text("#!/bin/sh\n", encoding="utf-8")
                t.chmod(0o755)

            sec_dir = root / "secrets"
            sec_dir.mkdir(mode=0o700)
            p12 = sec_dir / "chaos-vr-release.p12"
            pw = sec_dir / "chaos-vr-release.pass"
            fp = sec_dir / "chaos-vr-release.sha256"
            p12.write_bytes(b"p12")
            pw.write_text("pass\n", encoding="utf-8")
            fp.write_text("a" * 64 + "\n", encoding="utf-8")

            env_patch = {
                "JAVA_HOME": str(jdk_dir),
                "ANDROID_HOME": str(root / "sdk"),
                "ANDROID_SDK_ROOT": "",
                "SIGNING_P12_PATH": str(p12),
                "SIGNING_PASS_FILE": str(pw),
                "SIGNING_FP_FILE": str(fp),
            }

            if os.name == "posix":
                for good_mode in (0o600, 0o400):
                    for f in (p12, pw, fp):
                        os.chmod(f, good_mode)
                    with mock.patch.dict(os.environ, env_patch, clear=False):
                        res = rc.run_preflight(ROOT, version="1.20270101.8", skip_signing_check=False)
                    self.assertTrue(res["ok"])
                    self.assertTrue(res["signing_configured"])
                    self.assertTrue(res["signing_permissions_ok"])

                for bad_mode in (0o644, 0o660, 0o700):
                    for f in (p12, pw, fp):
                        os.chmod(f, 0o600)
                    os.chmod(pw, bad_mode)
                    with mock.patch.dict(os.environ, env_patch, clear=False):
                        with self.assertRaises(PermissionError):
                            rc.run_preflight(ROOT, version="1.20270101.8", skip_signing_check=False)
                        # build-sealed CLI also fails closed on insecure 0644/0660/0700 signing modes.
                        buf = io.StringIO()
                        with redirect_stdout(buf):
                            code = rc.main([
                                "build-sealed",
                                "--version", "1.20270101.8",
                                "--json",
                            ])
                        self.assertEqual(code, 1)
                        self.assertFalse(json.loads(buf.getvalue())["ok"])
                for f in (p12, pw, fp):
                    os.chmod(f, 0o600)

                # skip_signing_check=True with missing files reports signing_permissions_ok=False.
                pw.unlink()
                with mock.patch.dict(os.environ, env_patch, clear=False):
                    res_miss = rc.run_preflight(ROOT, version="1.20270101.8", skip_signing_check=True)
                self.assertFalse(res_miss["signing_configured"])
                self.assertFalse(res_miss["signing_permissions_ok"])


if __name__ == "__main__":
    unittest.main()
