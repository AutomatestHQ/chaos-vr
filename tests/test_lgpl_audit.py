# SPDX-License-Identifier: MIT
"""Unit tests for LGPL-2.1+ FFmpeg build-flag, doc, and APK symbol audit."""
from __future__ import annotations

import sys
import tempfile
import unittest
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "scripts/ci"))

import check_lgpl_ffmpeg_audit  # noqa: E402


class LgplAuditTest(unittest.TestCase):
    def test_repo_script_and_relinking_doc_pass(self) -> None:
        self.assertEqual(check_lgpl_ffmpeg_audit.audit_build_script_and_docs(ROOT), [])

    def test_rejects_gpl_flag_and_bundled_gpl_so_in_apk(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            (root / "scripts/build").mkdir(parents=True)
            (root / "docs").mkdir(parents=True)
            (root / "scripts/build/build_lgpl_ffmpeg.sh").write_text("--enable-gpl\n", encoding="utf-8")
            (root / "docs/LGPL-FFMPEG-RELINKING.md").write_text("incomplete\n", encoding="utf-8")
            findings = check_lgpl_ffmpeg_audit.audit_build_script_and_docs(root)
            self.assertTrue(any("GPL/nonfree" in f for f in findings))
            self.assertTrue(any("3-year" in f for f in findings))

            bad_apk = root / "bad.apk"
            with zipfile.ZipFile(bad_apk, "w") as zf:
                zf.writestr("lib/arm64-v8a/libx264.so", b"fake")
            apk_findings = check_lgpl_ffmpeg_audit.audit_apk(bad_apk)
            self.assertTrue(any("libx264" in f for f in apk_findings))


if __name__ == "__main__":
    unittest.main()
