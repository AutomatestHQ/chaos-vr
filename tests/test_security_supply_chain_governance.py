# SPDX-License-Identifier: MIT
"""Deterministic unit & negative-fixture E2E tests for CodeQL, Dependabot & SPDX/LGPL gates (#117)."""
from __future__ import annotations

import sys
import tempfile
import unittest
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "scripts/ci"))

import check_cleanroom_spdx  # noqa: E402
import check_lgpl_ffmpeg_audit  # noqa: E402
import check_supply_chain_governance  # noqa: E402


class SecuritySupplyChainGovernanceTest(unittest.TestCase):
    def _seed_valid_github(self, root: Path) -> None:
        wf_dir = root / ".github/workflows"
        wf_dir.mkdir(parents=True)
        (root / ".github/dependabot.yml").write_text(
            "version: 2\nupdates:\n"
            "  - package-ecosystem: gradle\n    directory: /\n    schedule:\n      interval: weekly\n"
            "  - package-ecosystem: github-actions\n    directory: /\n    schedule:\n      interval: weekly\n"
            "  - package-ecosystem: swift\n    directory: /ios-player\n    schedule:\n      interval: weekly\n"
            "  - package-ecosystem: maven\n    directory: /e2e-shaft\n    schedule:\n      interval: weekly\n"
            "  - package-ecosystem: pip\n    directory: /tools/rog-baker\n    schedule:\n      interval: weekly\n",
            encoding="utf-8",
        )
        (wf_dir / "security.yml").write_text(
            "name: Security\npermissions:\n  contents: read\njobs:\n  codeql:\n"
            "    permissions:\n      security-events: write\n"
            "    strategy:\n      matrix:\n        language: [actions, python, cpp, java-kotlin, swift]\n"
            "    steps:\n"
            "      - uses: actions/checkout@3d3c42e5aac5ba805825da76410c181273ba90b1\n"
            "      - uses: github/codeql-action/init@536ab0cf61cdc964bbc218ac93b5274e7c297b2c\n"
            "      - uses: github/codeql-action/analyze@536ab0cf61cdc964bbc218ac93b5274e7c297b2c\n",
            encoding="utf-8",
        )

    def test_live_repo_passes_supply_chain_spdx_and_lgpl_gates(self) -> None:
        self.assertEqual(check_supply_chain_governance.audit_repo(ROOT), [])
        self.assertEqual(check_cleanroom_spdx.audit_repo(ROOT), [])
        self.assertEqual(check_lgpl_ffmpeg_audit.audit_build_script_and_docs(ROOT), [])

    def test_rejects_unpinned_action_tag_and_missing_permissions(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            self._seed_valid_github(root)
            self.assertEqual(check_supply_chain_governance.audit_repo(root), [])

            (root / ".github/workflows/bad.yml").write_text(
                "name: Bad\njobs:\n  j:\n    steps:\n      - uses: actions/checkout@v4\n",
                encoding="utf-8",
            )
            findings = check_supply_chain_governance.audit_repo(root)
            self.assertTrue(any("40-hex commit SHA" in f for f in findings), findings)
            self.assertTrue(any("permissions" in f for f in findings), findings)

    def test_rejects_missing_dependabot_ecosystem_and_missing_codeql_language(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            self._seed_valid_github(root)

            # Remove pip ecosystem
            dep = root / ".github/dependabot.yml"
            dep.write_text(dep.read_text(encoding="utf-8").replace("pip", "npm"), encoding="utf-8")
            findings = check_supply_chain_governance.audit_dependabot(root)
            self.assertTrue(any("pip" in f and "/tools/rog-baker" in f for f in findings), findings)

            # Remove cpp language from security.yml
            sec = root / ".github/workflows/security.yml"
            sec.write_text(sec.read_text(encoding="utf-8").replace("cpp, ", ""), encoding="utf-8")
            wf_findings = check_supply_chain_governance.audit_workflows(root)
            self.assertTrue(any("'cpp'" in f for f in wf_findings), wf_findings)

    def test_deterministic_failure_on_injected_gpl_weight_and_ip_fixtures(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            (root / "scripts/build").mkdir(parents=True)
            (root / "docs").mkdir(parents=True)
            (root / "ios-player/Sources").mkdir(parents=True)

            # 1. Injected GPL flag in FFmpeg script
            (root / "scripts/build/build_lgpl_ffmpeg.sh").write_text(
                "# SPDX-License-Identifier: MIT\n./configure --enable-gpl --enable-libx264\n",
                encoding="utf-8",
            )
            (root / "docs/LGPL-FFMPEG-RELINKING.md").write_text("--disable-gpl 3 years\n", encoding="utf-8")
            lgpl_findings = check_lgpl_ffmpeg_audit.audit_build_script_and_docs(root)
            self.assertTrue(any("GPL/nonfree" in f for f in lgpl_findings), lgpl_findings)

            # 2. Injected binary ML weights (.onnx, .tflite, .safetensors, .mlmodel)
            for weight_name in ("depth.onnx", "model.tflite", "weights.safetensors", "head.mlmodel"):
                (root / weight_name).write_bytes(b"MOCK_WEIGHT_BYTES")

            # 3. Injected Mojang/Minecraft IP string in Swift source
            (root / "ios-player/Sources/BadIp.swift").write_text(
                "// SPDX-License-Identifier: MIT\nlet label = \"Mojang\"\n",
                encoding="utf-8",
            )
            spdx_findings = check_cleanroom_spdx.audit_repo(root)
            self.assertTrue(any("depth.onnx" in f for f in spdx_findings), spdx_findings)
            self.assertTrue(any("model.tflite" in f for f in spdx_findings), spdx_findings)
            self.assertTrue(any("weights.safetensors" in f for f in spdx_findings), spdx_findings)
            self.assertTrue(any("head.mlmodel" in f for f in spdx_findings), spdx_findings)
            self.assertTrue(any("BadIp.swift" in f and "Mojang/Minecraft" in f for f in spdx_findings), spdx_findings)
            self.assertTrue(any("GPL/nonfree" in f for f in spdx_findings), spdx_findings)

            # 4. Injected GPL .so + ML weight inside APK archive
            bad_apk = root / "injected.apk"
            with zipfile.ZipFile(bad_apk, "w") as zf:
                zf.writestr("lib/arm64-v8a/libx265.so", b"ELF")
                zf.writestr("assets/depth_anything.onnx", b"ONNX")
            apk_findings = check_lgpl_ffmpeg_audit.audit_apk(bad_apk)
            self.assertTrue(any("libx265" in f for f in apk_findings), apk_findings)
            self.assertTrue(any("depth_anything.onnx" in f for f in apk_findings), apk_findings)


if __name__ == "__main__":
    unittest.main()
