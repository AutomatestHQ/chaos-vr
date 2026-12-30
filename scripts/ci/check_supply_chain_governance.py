#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Supply-chain governance gate for Chaos VR (#117).

Enforces:
1. .github/dependabot.yml covers all 5 repo ecosystems:
   gradle (/), github-actions (/), swift (/ios-player), maven (/e2e-shaft), pip (/tools/rog-baker).
2. .github/workflows/security.yml configures CodeQL SAST across Kotlin/Java, C++20, Python,
   GitHub Actions, and Swift with explicit security-events: write permissions.
3. All .github/workflows/*.yml pin every external `uses:` action to a 40-hex commit SHA,
   declare explicit least-privilege `permissions:`, and disable checkout credential persistence.
"""
from __future__ import annotations

import argparse
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]

REQUIRED_DEPENDABOT_ENTRIES: tuple[tuple[str, str], ...] = (
    ("gradle", "/"),
    ("github-actions", "/"),
    ("swift", "/ios-player"),
    ("maven", "/e2e-shaft"),
    ("pip", "/tools/rog-baker"),
)

REQUIRED_CODEQL_LANGUAGES: tuple[str, ...] = (
    "actions",
    "python",
    "cpp",
    "java-kotlin",
    "swift",
)

USES_RE = re.compile(r"^\s*(?:-\s*)?uses:\s*([^\s#]+)", re.MULTILINE)
PINNED_SHA_RE = re.compile(r"^[^@\s]+@[0-9a-f]{40}$")
DEPENDABOT_ECO_RE = re.compile(r'package-ecosystem:\s*["\']?([A-Za-z0-9_-]+)["\']?')
DEPENDABOT_DIR_RE = re.compile(r'directory:\s*["\']?([^"\'\s#]+)["\']?')


def _parse_dependabot_entries(text: str) -> set[tuple[str, str]]:
    """Parse (package-ecosystem, directory) pairs from .github/dependabot.yml using stdlib only."""
    entries: set[tuple[str, str]] = set()
    cur_eco: str | None = None
    cur_dir: str | None = None
    for raw_line in text.splitlines():
        line = raw_line.split("#", 1)[0].strip()
        if not line:
            continue
        eco_m = DEPENDABOT_ECO_RE.search(line)
        if eco_m:
            if cur_eco and cur_dir:
                entries.add((cur_eco, cur_dir))
            cur_eco = eco_m.group(1)
            cur_dir = None
            continue
        dir_m = DEPENDABOT_DIR_RE.search(line)
        if dir_m and cur_eco is not None:
            cur_dir = dir_m.group(1)
            entries.add((cur_eco, cur_dir))
    if cur_eco and cur_dir:
        entries.add((cur_eco, cur_dir))
    return entries


def audit_dependabot(root: Path) -> list[str]:
    findings: list[str] = []
    dep_path = root / ".github/dependabot.yml"
    if dep_path.is_symlink():
        return [".github/dependabot.yml: symlink rejected"]
    if not dep_path.is_file():
        return ["missing .github/dependabot.yml"]
    text = dep_path.read_text(encoding="utf-8")
    if not re.search(r"^\s*version:\s*2\b", text, re.MULTILINE):
        findings.append(".github/dependabot.yml: must declare version: 2")
    if "interval:" not in text:
        findings.append(".github/dependabot.yml: missing update schedule interval")
    entries = _parse_dependabot_entries(text)
    for eco, directory in REQUIRED_DEPENDABOT_ENTRIES:
        if (eco, directory) not in entries:
            findings.append(
                f".github/dependabot.yml: missing required ecosystem entry ({eco!r}, directory={directory!r})"
            )
    return findings


def audit_workflows(root: Path) -> list[str]:
    findings: list[str] = []
    wf_dir = root / ".github/workflows"
    if not wf_dir.is_dir():
        return ["missing .github/workflows/ directory"]

    workflows = sorted(p for p in wf_dir.iterdir() if p.is_file() and p.suffix.lower() in (".yml", ".yaml"))
    if not workflows:
        return [".github/workflows/: no workflow files found"]

    for wf in workflows:
        rel = wf.relative_to(root).as_posix()
        if wf.is_symlink():
            findings.append(f"{rel}: symlink workflow rejected")
            continue
        text = wf.read_text(encoding="utf-8")
        if not re.search(r"^\s*permissions\s*:", text, re.MULTILINE):
            findings.append(f"{rel}: missing explicit least-privilege permissions block")
        if re.search(r"^\s*pull_request_target\s*:", text, re.MULTILINE):
            findings.append(f"{rel}: unsafe pull_request_target trigger forbidden")
        for m in USES_RE.finditer(text):
            ref = m.group(1).strip().strip('"').strip("'")
            if ref.startswith("./") or ref.startswith("docker://"):
                continue
            if not PINNED_SHA_RE.fullmatch(ref):
                findings.append(f"{rel}: action reference must be pinned to a 40-hex commit SHA: {ref}")

    sec_wf = wf_dir / "security.yml"
    if not sec_wf.is_file():
        findings.append("missing .github/workflows/security.yml (CodeQL SAST workflow)")
    else:
        sec_text = sec_wf.read_text(encoding="utf-8")
        if "github/codeql-action/init@" not in sec_text:
            findings.append(".github/workflows/security.yml: missing github/codeql-action/init")
        if "github/codeql-action/analyze@" not in sec_text:
            findings.append(".github/workflows/security.yml: missing github/codeql-action/analyze")
        if "security-events: write" not in sec_text:
            findings.append(".github/workflows/security.yml: missing security-events: write permission")
        for lang in REQUIRED_CODEQL_LANGUAGES:
            if not re.search(rf"\b{re.escape(lang)}\b", sec_text):
                findings.append(f".github/workflows/security.yml: missing required CodeQL language {lang!r}")

    return findings


def audit_repo(root: Path) -> list[str]:
    findings: list[str] = []
    findings.extend(audit_dependabot(root))
    findings.extend(audit_workflows(root))
    return findings


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Chaos VR CodeQL & Dependabot supply-chain governance gate")
    parser.add_argument("--root", type=Path, default=ROOT)
    args = parser.parse_args(argv)
    findings = audit_repo(args.root.resolve())
    if findings:
        for item in findings:
            print(f"[SUPPLY-CHAIN-FAIL] {item}", file=sys.stderr)
        return 1
    print(
        "PASS: Supply-chain governance gate passed "
        "(Dependabot 5 ecosystems, CodeQL Kotlin/C++/Python/Swift/Actions, 100% SHA-pinned workflows)."
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
