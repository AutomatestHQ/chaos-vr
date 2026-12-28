# SPDX-License-Identifier: MIT
"""Unit tests for universal Chaos commit-derived CalVer versioning (0-based .0)."""
from __future__ import annotations

import json
import os
import subprocess
import sys
import tempfile
import unittest
from datetime import datetime, timezone
from pathlib import Path

BAKER_ROOT = Path(__file__).resolve().parents[1] / "tools" / "rog-baker"
if str(BAKER_ROOT) not in sys.path:
    sys.path.insert(0, str(BAKER_ROOT))

from chaos_vr_baker.version_resolver import (
    android_code_to_version,
    default_release_meta_candidates,
    derive_from_git,
    is_valid_version,
    parse_commit_version,
    resolve_baker_version,
    resolve_runtime_version,
    version_to_android_code,
)


def _git(repo: Path, *args: str, ct: int | None = None) -> str:
    env = dict(os.environ)
    env["GIT_AUTHOR_NAME"] = "Test"
    env["GIT_AUTHOR_EMAIL"] = "test@example.com"
    env["GIT_COMMITTER_NAME"] = "Test"
    env["GIT_COMMITTER_EMAIL"] = "test@example.com"
    if ct is not None:
        env["GIT_AUTHOR_DATE"] = f"{ct} +0000"
        env["GIT_COMMITTER_DATE"] = f"{ct} +0000"
    proc = subprocess.run(["git", *args], cwd=str(repo), env=env, capture_output=True, text=True, check=True)
    return proc.stdout.strip()


class VersionResolverTest(unittest.TestCase):
    def test_bijection_roundtrip_and_bounds(self) -> None:
        for ver in ("1.20260101.0", "1.20261228.0", "1.20261228.7", "4.20261228.2", "3.20270514.999"):
            code = version_to_android_code(ver)
            self.assertEqual(android_code_to_version(code), ver)
        self.assertEqual(version_to_android_code("1.20260101.0"), 100_000_000)
        self.assertTrue(is_valid_version("v1.20261228.0"))
        self.assertFalse(is_valid_version("1.20261228.1000"))
        with self.assertRaises(ValueError):
            parse_commit_version("1.20261399.0")
        with self.assertRaises(ValueError):
            version_to_android_code("1.20251231.0")

    def test_derive_from_git_zero_based_same_day_increment(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            repo = Path(tmp)
            _git(repo, "init", "-b", "main")
            day1 = int(datetime(2026, 12, 28, 8, 0, tzinfo=timezone.utc).timestamp())
            (repo / "a.txt").write_text("one\n", encoding="utf-8")
            _git(repo, "add", "a.txt")
            _git(repo, "commit", "-m", "first", ct=day1)

            meta0 = derive_from_git(repo, major=1, now_utc=datetime(2026, 12, 28, 12, 0, tzinfo=timezone.utc))
            self.assertEqual(meta0["version"], "1.20261228.0")
            self.assertEqual(meta0["release_tag"], "v1.20261228.0")
            self.assertEqual(android_code_to_version(meta0["android_version_code"]), "1.20261228.0")

            (repo / "b.txt").write_text("two\n", encoding="utf-8")
            _git(repo, "add", "b.txt")
            _git(repo, "commit", "-m", "second", ct=day1 + 60)
            meta1 = derive_from_git(repo, major=1, now_utc=datetime(2026, 12, 28, 12, 0, tzinfo=timezone.utc))
            self.assertEqual(meta1["version"], "1.20261228.1")
            self.assertEqual(meta1["android_version_code"], meta0["android_version_code"] + 1)

            with self.assertRaises(RuntimeError):
                derive_from_git(repo, major=1, now_utc=datetime(2026, 12, 27, 0, 0, tzinfo=timezone.utc))

            day2 = int(datetime(2026, 12, 29, 0, 1, tzinfo=timezone.utc).timestamp())
            (repo / "c.txt").write_text("three\n", encoding="utf-8")
            _git(repo, "add", "c.txt")
            _git(repo, "commit", "-m", "next day", ct=day2)
            meta_next = derive_from_git(repo, major=1, now_utc=datetime(2026, 12, 29, 12, 0, tzinfo=timezone.utc))
            self.assertEqual(meta_next["version"], "1.20261229.0")

    def test_resolve_runtime_version_tiers(self) -> None:
        self.assertEqual(
            resolve_runtime_version(env={"CHAOS_VR_DERIVED_VERSION": "v1.20261228.3"})["version"],
            "1.20261228.3",
        )
        with tempfile.TemporaryDirectory() as tmp:
            meta = Path(tmp) / "RELEASE_META.json"
            good_code = version_to_android_code("1.20261228.4")
            meta.write_text(json.dumps({"version": "1.20261228.4", "android_version_code": good_code}), encoding="utf-8")
            res = resolve_runtime_version(env={}, release_meta_path=meta)
            self.assertEqual(res["version"], "1.20261228.4")
            self.assertEqual(res["source"], "release_meta")

            meta.write_text(json.dumps({"version": "1.20261228.4", "android_version_code": 999}), encoding="utf-8")
            res_bad = resolve_runtime_version(env={}, release_meta_path=meta)
            self.assertEqual(res_bad["source"], "fallback")

            fake_pkg = Path(tmp) / "site-packages" / "chaos_vr_baker" / "version_resolver.py"
            cands = default_release_meta_candidates(fake_pkg)
            self.assertEqual(cands[0], fake_pkg.parent / "RELEASE_META.json")
            self.assertEqual(cands[1], fake_pkg.parents[1] / "RELEASE_META.json")

    def test_resolve_baker_version_prefers_bundled_meta_and_guards_shallow_paths(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            pkg_dir = root / "chaos_vr_baker"
            pkg_dir.mkdir(parents=True)
            mod_file = pkg_dir / "desktop_gui.py"
            mod_file.write_text("", encoding="utf-8")

            # Parent meta vs bundled parent/RELEASE_META.json: bundled MUST win.
            code_parent = version_to_android_code("1.20261227.0")
            code_bundled = version_to_android_code("1.20261228.5")
            (root / "RELEASE_META.json").write_text(
                json.dumps({"version": "1.20261227.0", "android_version_code": code_parent}),
                encoding="utf-8",
            )
            (pkg_dir / "RELEASE_META.json").write_text(
                json.dumps({"version": "1.20261228.5", "android_version_code": code_bundled}),
                encoding="utf-8",
            )
            res = resolve_baker_version(mod_file, env={})
            self.assertEqual(res["version"], "1.20261228.5")
            self.assertEqual(res["source"], "release_meta")

            # Falls back to parents[1]/RELEASE_META.json when bundled meta is absent.
            (pkg_dir / "RELEASE_META.json").unlink()
            res_parent = resolve_baker_version(mod_file, env={})
            self.assertEqual(res_parent["version"], "1.20261227.0")
            self.assertEqual(res_parent["source"], "release_meta")

            # Shallow path (fewer than 4 parents) must never raise IndexError.
            shallow = Path("/tmp/shallow_mod.py")
            res_shallow = resolve_baker_version(shallow, env={})
            self.assertTrue(is_valid_version(res_shallow["version"]))


if __name__ == "__main__":
    unittest.main()
