#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""SPDX, LGPL FFmpeg, hot-path GL, binary ML weight, and clean-room IP gate for Chaos VR."""
from __future__ import annotations

import argparse
import hashlib
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
ALWAYS_SKIP_DIRS = frozenset({".git", ".gradle", ".cxx", "__pycache__"})
ROOT_BUILD_SKIP_DIRS = frozenset({
    "build", "build-host", "build-codeql-cpp", "dist", "target",
    "allure-report", "allure-results", "execution-summary", "performanceReport",
})
MODULE_BUILD_SKIP_DIRS = frozenset({
    "build", "target", "allure-report", "allure-results", "execution-summary", "performanceReport",
})
SKIP_DIRS = ALWAYS_SKIP_DIRS | ROOT_BUILD_SKIP_DIRS
SKIP_GEN_FILES = frozenset({"e2e-shaft/generate_allure_report.sh"})
SPDX_MIT_RE = re.compile(r"(?:^|#|//|<!--|/\*|\*)\s*SPDX-License-Identifier:\s*MIT(?:\s*$|\s*\*/|\s*-->)", re.MULTILINE)
SPDX_BSD3_RE = re.compile(r"(?:^|#|//|<!--|/\*|\*)\s*SPDX-License-Identifier:\s*BSD-3-Clause(?:\s*$|\s*\*/|\s*-->)", re.MULTILINE)

SPDX_EXTS = frozenset({
    ".kt", ".java", ".swift", ".h", ".hpp", ".cpp", ".c",
    ".glsl", ".vert", ".frag", ".comp", ".py", ".sh", ".xml", ".kts",
})
SGSR_BSD_PREFIX = "native/shaders/sgsr_"

BANNED_BINARY_EXTS = frozenset({
    ".tflite", ".litertlm", ".onnx", ".pt", ".pth", ".safetensors", ".gguf",
    ".mlmodel", ".mlpackage", ".so", ".cvrmc",
})
AUDITED_WRAPPER_JAR = "gradle/wrapper/gradle-wrapper.jar"
# Pinned after Gradle 9.9.4 wrapper generation (verified against services.gradle.org)
PINNED_WRAPPER_JAR_SHA256 = "621008afc4f5d59357fcf06ffa644dd5aade5e091bdc363742710445f73cdaf8"

FORBIDDEN_CODE_PATTERNS: tuple[tuple[str, re.Pattern[str]], ...] = (
    ("GPL/nonfree FFmpeg flag", re.compile(r"--enable-(?:gpl|nonfree)\b")),
    ("GPL/nonfree codec library", re.compile(r"\b(?:libx264|libx265|libfdk[-_]aac|libxvid)\b")),
    ("blocking glFinish() in source", re.compile(r"\bglFinish\s*\(")),
    ("blocking glReadPixels() in source", re.compile(r"\bglReadPixels\s*\(")),
    ("Mojang/Minecraft IP reference", re.compile(r"\b(?:mojang|minecraft|creeper|enderman|notch)\b", re.IGNORECASE)),
)
ALLOW_TERM_FILES = frozenset({
    "README.md",
    "NOTICE.md",
    "scripts/ci/check_cleanroom_spdx.py",
    "scripts/ci/check_lgpl_ffmpeg_audit.py",
    "tests/test_ci_gates.py",
    "tests/test_lgpl_audit.py",
    "tests/test_security_supply_chain_governance.py",
})
# Clean-room BYOA path-validator & host launcher files (0 Mojang assets/bytes committed).
# Exempts ONLY the Mojang/Minecraft text-token rule; GPL, blocking-GL, binary & SPDX checks stay enforced.
ALLOW_BYOA_REF_FILES = frozenset({
    "core-worlds/src/main/java/org/automatest/chaosvr/worlds/MinecraftSurvivalVrSpec.kt",
    "core-worlds/src/test/java/org/automatest/chaosvr/worlds/MinecraftSurvivalVrSpecTest.kt",
    "native/include/chaosvr/voxel_survival_sim.hpp",
    "native/tests/test_w9_minecraft_survival_vr.cpp",
    "tests/test_minecraft_vr_suite.py",
    "tools/rog-baker/chaos_vr_baker/minecraft_byoa_baker.py",
    "tools/rog-baker/chaos_vr_baker/vivecraft_rog_streamer.py",
})


def _should_skip(rel_parts: tuple[str, ...]) -> bool:
    dirs = rel_parts[:-1]
    if not dirs:
        return False
    if any(part in ALWAYS_SKIP_DIRS for part in dirs):
        return True
    if dirs[0] in ROOT_BUILD_SKIP_DIRS:
        return True
    if len(dirs) >= 2 and dirs[1] in MODULE_BUILD_SKIP_DIRS and dirs[0] not in ("scripts", "docs", "tests"):
        return True
    return False


def _sha256_file(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def audit_repo(root: Path, expected_wrapper_sha256: str = PINNED_WRAPPER_JAR_SHA256) -> list[str]:
    findings: list[str] = []

    for path in sorted(root.rglob("*")):
        if not path.is_file():
            continue
        rel_parts = path.relative_to(root).parts
        if _should_skip(rel_parts):
            continue
        rel = path.relative_to(root).as_posix()
        if rel in SKIP_GEN_FILES:
            continue
        if path.is_symlink():
            findings.append(f"{rel}: symlink rejected in clean-room SPDX gate")
            continue

        # 1. Binary ML weights & opaque .so files
        if path.suffix.lower() in BANNED_BINARY_EXTS:
            findings.append(f"{rel}: committed binary artifact banned ({path.suffix})")
            continue

        # 2. Audited gradle-wrapper.jar SHA-256 check
        if rel == AUDITED_WRAPPER_JAR:
            if expected_wrapper_sha256:
                actual = _sha256_file(path)
                if actual != expected_wrapper_sha256:
                    findings.append(f"{rel}: SHA-256 mismatch ({actual} != {expected_wrapper_sha256})")
            continue

        if path.suffix.lower() == ".jar":
            findings.append(f"{rel}: unexpected committed JAR binary")
            continue

        # 3. SPDX license header on first-party code/config/shader files
        if path.suffix.lower() in SPDX_EXTS:
            try:
                text = path.read_text(encoding="utf-8")
            except (OSError, UnicodeDecodeError):
                findings.append(f"{rel}: unreadable UTF-8 text file")
                continue
            head = "\n".join(text.splitlines()[:6])
            if rel.startswith(SGSR_BSD_PREFIX):
                if not SPDX_BSD3_RE.search(head):
                    findings.append(f"{rel}: missing SPDX-License-Identifier: BSD-3-Clause header")
                if "Qualcomm Innovation Center" not in head:
                    findings.append(f"{rel}: missing Qualcomm Innovation Center attribution")
            else:
                if not SPDX_MIT_RE.search(head):
                    findings.append(f"{rel}: missing SPDX-License-Identifier: MIT header")

            # 4. Forbidden flags, blocking GL calls, and IP strings
            if rel in ALLOW_TERM_FILES or rel.startswith("docs/adr/"):
                continue
            for label, pat in FORBIDDEN_CODE_PATTERNS:
                if label == "Mojang/Minecraft IP reference" and rel in ALLOW_BYOA_REF_FILES:
                    continue
                if pat.search(text):
                    findings.append(f"{rel}: forbidden pattern ({label})")

    return findings


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--root", type=Path, default=ROOT)
    args = parser.parse_args(argv)
    findings = audit_repo(args.root.resolve())
    if findings:
        for item in findings:
            print(f"[SPDX-FAIL] {item}", file=sys.stderr)
        return 1
    print("PASS: Clean-room SPDX/LGPL/GL/ML-weight gate passed.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
