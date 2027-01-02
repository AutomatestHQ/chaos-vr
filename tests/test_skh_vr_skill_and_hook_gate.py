# SPDX-License-Identifier: MIT
"""Unit tests for Issue #189 (SKH-CVR-E1) skill frontmatter and .grok/config.toml gate."""

from __future__ import annotations

import os
from pathlib import Path
import shutil
import sys
import tempfile
import unittest

REPO_ROOT = Path(__file__).resolve().parents[1]
BAKER_ROOT = REPO_ROOT / "tools" / "rog-baker"
if str(BAKER_ROOT) not in sys.path:
    sys.path.insert(0, str(BAKER_ROOT))

from chaos_vr_baker.skh_vr_skill_and_hook_gate import (  # noqa: E402
    MAX_SKILL_BYTES,
    validate_chaos_vr_skill_and_grok,
)

# Constructed without writing a literal forbidden hex string.
_LEGACY_BLUE = "#" + "0055" + "96"


def _copy_fixture(dst: Path) -> None:
    (dst / ".grok").mkdir(parents=True, exist_ok=True)
    (dst / "skills" / "chaos-vr").mkdir(parents=True, exist_ok=True)
    shutil.copy2(REPO_ROOT / ".grok" / "config.toml", dst / ".grok" / "config.toml")
    shutil.copy2(REPO_ROOT / "skills" / "chaos-vr" / "SKILL.md", dst / "skills" / "chaos-vr" / "SKILL.md")


class SkhVrSkillAndHookGateTests(unittest.TestCase):
    def test_real_repo_passes(self) -> None:
        res = validate_chaos_vr_skill_and_grok(REPO_ROOT)
        self.assertTrue(res["ok"], res["issues"])
        self.assertEqual(res["issues"], [])

    def test_non_path_and_missing_dir_fail_closed(self) -> None:
        res_type = validate_chaos_vr_skill_and_grok(str(REPO_ROOT))  # type: ignore[arg-type]
        self.assertFalse(res_type["ok"])
        self.assertIn("repo_root_must_be_path", res_type["issues"])

        with tempfile.TemporaryDirectory() as tmp:
            res_missing = validate_chaos_vr_skill_and_grok(Path(tmp) / "nope")
            self.assertFalse(res_missing["ok"])
            self.assertIn("repo_root_not_directory", res_missing["issues"])

    def test_toml_invalid_and_missing_ignore_glob_rejected(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            _copy_fixture(root)
            cfg_path = root / ".grok" / "config.toml"
            cfg_path.write_text("[broken\n", encoding="utf-8")
            res = validate_chaos_vr_skill_and_grok(root)
            self.assertFalse(res["ok"])
            self.assertTrue(any(i.startswith("grok_config_invalid_toml") for i in res["issues"]))

            _copy_fixture(root)
            text = cfg_path.read_text(encoding="utf-8").replace('"*vault*.json", ', "").replace(', "*vault*.json"', "")
            cfg_path.write_text(text, encoding="utf-8")
            res2 = validate_chaos_vr_skill_and_grok(root)
            self.assertFalse(res2["ok"])
            self.assertIn("grok_ignore_path_missing:*vault*.json", res2["issues"])

    def test_toml_compat_and_feature_flags_must_be_strict_bool(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            _copy_fixture(root)
            cfg_path = root / ".grok" / "config.toml"
            text = cfg_path.read_text(encoding="utf-8")
            text = text.replace("worktree_inherits_main_approvals = false", "worktree_inherits_main_approvals = true")
            text = text.replace("hooks = false", 'hooks = "false"', 1)
            text = text.replace("respect_gitignore = true", "respect_gitignore = 1")
            cfg_path.write_text(text, encoding="utf-8")
            res = validate_chaos_vr_skill_and_grok(root)
            self.assertFalse(res["ok"])
            self.assertIn("grok_worktree_inherits_main_approvals_must_be_false", res["issues"])
            self.assertIn("grok_compat_claude_hooks_must_be_false", res["issues"])
            self.assertIn("grok_respect_gitignore_must_be_true", res["issues"])

    def test_toml_commented_substring_does_not_bypass_parser(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            _copy_fixture(root)
            cfg_path = root / ".grok" / "config.toml"
            cfg_path.write_text(
                '# instructions_files = ["AGENTS.md"]\n# respect_gitignore = true\n',
                encoding="utf-8",
            )
            res = validate_chaos_vr_skill_and_grok(root)
            self.assertFalse(res["ok"])
            self.assertIn("grok_instructions_files_missing_agents_md", res["issues"])
            self.assertIn("grok_tools_section_missing", res["issues"])

    def test_skill_quoted_and_block_scalar_and_too_long_description_rejected(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            _copy_fixture(root)
            skill_path = root / "skills" / "chaos-vr" / "SKILL.md"
            orig = skill_path.read_text(encoding="utf-8")

            # Quoted description
            quoted = orig.replace(
                "description: Build, bake, and verify Chaos VR OpenXR worlds, 72/90/120 Hz Quest 3 comfort gates, PlayStation CVRP streams, and Cinema 7.1 HRTF audio. Do not use for 2D web apps.",
                'description: "Build, bake, and verify Chaos VR. Do not use for 2D web apps."',
            )
            skill_path.write_text(quoted, encoding="utf-8")
            res_q = validate_chaos_vr_skill_and_grok(root)
            self.assertFalse(res_q["ok"])
            self.assertIn("skill_description_must_be_unquoted", res_q["issues"])

            # Block scalar description
            block = orig.replace(
                "description: Build, bake, and verify Chaos VR OpenXR worlds, 72/90/120 Hz Quest 3 comfort gates, PlayStation CVRP streams, and Cinema 7.1 HRTF audio. Do not use for 2D web apps.",
                "description: >-\n  Build Chaos VR. Do not use for 2D web apps.",
            )
            skill_path.write_text(block, encoding="utf-8")
            res_b = validate_chaos_vr_skill_and_grok(root)
            self.assertFalse(res_b["ok"])
            self.assertIn("skill_description_block_scalar_forbidden", res_b["issues"])
            self.assertIn("skill_description_must_be_single_line", res_b["issues"])

            # Over 195 chars
            too_long = orig.replace(
                "description: Build, bake, and verify Chaos VR OpenXR worlds, 72/90/120 Hz Quest 3 comfort gates, PlayStation CVRP streams, and Cinema 7.1 HRTF audio. Do not use for 2D web apps.",
                "description: Build " + ("x" * 185) + " Do not use for 2D web apps.",
            )
            skill_path.write_text(too_long, encoding="utf-8")
            res_l = validate_chaos_vr_skill_and_grok(root)
            self.assertFalse(res_l["ok"])
            self.assertIn("skill_description_too_long", res_l["issues"])

    def test_skill_em_dash_and_legacy_hex_and_obfuscated_escape_rejected(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            _copy_fixture(root)
            skill_path = root / "skills" / "chaos-vr" / "SKILL.md"
            orig = skill_path.read_text(encoding="utf-8")

            skill_path.write_text(orig + "\nNote \u2014 forbidden em-dash\n", encoding="utf-8")
            res_em = validate_chaos_vr_skill_and_grok(root)
            self.assertFalse(res_em["ok"])
            self.assertIn("skill_contains_em_dash", res_em["issues"])

            skill_path.write_text(orig + f"\nBad color {_LEGACY_BLUE}\n", encoding="utf-8")
            res_hex = validate_chaos_vr_skill_and_grok(root)
            self.assertFalse(res_hex["ok"])
            self.assertTrue(any(i.startswith("skill_forbidden_legacy_hex:") for i in res_hex["issues"]))

            # Obfuscated escape + Cf invisible zero-width joiner
            obfuscated = "#\\u0030\\u200b05596"
            skill_path.write_text(orig + f"\nSneaky {obfuscated}\n", encoding="utf-8")
            res_obf = validate_chaos_vr_skill_and_grok(root)
            self.assertFalse(res_obf["ok"])
            self.assertTrue(any(i.startswith("skill_forbidden_legacy_hex:") for i in res_obf["issues"]))

    def test_skill_size_limit_enforced(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            _copy_fixture(root)
            skill_path = root / "skills" / "chaos-vr" / "SKILL.md"
            orig = skill_path.read_text(encoding="utf-8")
            pad = "a" * (MAX_SKILL_BYTES - len(orig.encode("utf-8")))
            skill_path.write_text(orig + pad, encoding="utf-8")
            res = validate_chaos_vr_skill_and_grok(root)
            self.assertFalse(res["ok"])
            self.assertTrue(any("skill_read_failed:" in i for i in res["issues"]))

    def test_skill_symlink_rejected(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            _copy_fixture(root)
            outside = root.parent / f"outside_{os.getpid()}.md"
            skill_path = root / "skills" / "chaos-vr" / "SKILL.md"
            outside.write_text(skill_path.read_text(encoding="utf-8"), encoding="utf-8")
            try:
                skill_path.unlink()
                skill_path.symlink_to(outside)
                res = validate_chaos_vr_skill_and_grok(root)
                self.assertFalse(res["ok"])
                self.assertTrue(any("skill_read_failed:" in i for i in res["issues"]))
            finally:
                outside.unlink(missing_ok=True)


if __name__ == "__main__":
    unittest.main()
