# SPDX-License-Identifier: MIT
"""Unit tests for reproducible Chaos VR release packaging & .idsig exclusion."""
from __future__ import annotations

import hashlib
import sys
import tempfile
import unittest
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


if __name__ == "__main__":
    unittest.main()
