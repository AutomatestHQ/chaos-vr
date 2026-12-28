# SPDX-License-Identifier: MIT
"""Unit tests for reproducible Chaos VR release packaging & .idsig exclusion."""
from __future__ import annotations

import hashlib
import os
import sys
import tempfile
import unittest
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


if __name__ == "__main__":
    unittest.main()
