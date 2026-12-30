#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Supply-chain governance gate for Chaos VR (#117).

Enforces:
1. .github/dependabot.yml covers all 5 repo ecosystems with valid schedule intervals:
   gradle (/), github-actions (/), swift (/ios-player), maven (/e2e-shaft), pip (/tools/rog-baker).
2. .github/workflows/security.yml configures CodeQL SAST across Kotlin/Java, C++20, Python,
   GitHub Actions, and Swift with explicit active security-events: write permissions and init -> analyze order.
3. All .github/workflows/*.yml pin every external `uses:` action (block or flow YAML) to a 40-hex
   commit SHA, declare top-level least-privilege `permissions:` (no write-all / top-level contents: write),
   forbid pull_request_target, and set `persist-credentials: false` on every actions/checkout step.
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
VALID_DEPENDABOT_INTERVALS = frozenset({"daily", "weekly", "monthly"})

REQUIRED_CODEQL_LANGUAGES: tuple[str, ...] = (
    "actions",
    "python",
    "cpp",
    "java-kotlin",
    "swift",
)

# Matches block-style (`uses: foo@sha`, `- uses: foo@sha`) and flow-style (`{ uses: foo@sha }`) action references.
USES_RE = re.compile(r'(?:^\s*(?:-\s+)?|[{,]\s*)uses:\s*["\']?([^\s"\',}]+)["\']?')
PINNED_SHA_RE = re.compile(r"^[^@\s]+@[0-9a-f]{40}$")
DEPENDABOT_ECO_RE = re.compile(r'package-ecosystem:\s*["\']?([A-Za-z0-9_-]+)["\']?')
DEPENDABOT_DIR_RE = re.compile(r'directory:\s*["\']?([^"\'\s#]+)["\']?')
DEPENDABOT_INT_RE = re.compile(r'interval:\s*["\']?([A-Za-z]+)["\']?')
CODEQL_LANG_KEY_RE = re.compile(r'^\s*(?:-\s*)?languages?:\s*(.+)$')


def _strip_yaml_comment(line: str) -> str:
    """Strip unquoted `# ...` YAML comments from a single line."""
    in_single = False
    in_double = False
    for idx, ch in enumerate(line):
        if ch == "'" and not in_double:
            in_single = not in_single
        elif ch == '"' and not in_single:
            in_double = not in_double
        elif ch == "#" and not in_single and not in_double:
            if idx == 0 or line[idx - 1].isspace():
                return line[:idx]
    return line


def _clean_yaml_lines(text: str) -> list[str]:
    return [_strip_yaml_comment(line).rstrip() for line in text.splitlines()]


def _parse_dependabot_updates(text: str) -> list[dict[str, str]]:
    """Parse update blocks from .github/dependabot.yml regardless of key order."""
    blocks: list[dict[str, str]] = []
    cur: dict[str, str] | None = None
    in_updates = False
    item_indent: int | None = None

    for raw_line in _clean_yaml_lines(text):
        if not raw_line.strip():
            continue
        indent = len(raw_line) - len(raw_line.lstrip(" "))
        stripped = raw_line.strip()
        if indent == 0:
            in_updates = stripped.startswith("updates:")
            continue
        if not in_updates:
            continue
        if stripped.startswith("- "):
            if item_indent is None or indent <= item_indent:
                if cur is not None:
                    blocks.append(cur)
                cur = {}
                item_indent = indent
                stripped = stripped[2:].strip()
        if cur is None:
            continue
        eco_m = DEPENDABOT_ECO_RE.search(stripped)
        if eco_m:
            cur["ecosystem"] = eco_m.group(1)
        dir_m = DEPENDABOT_DIR_RE.search(stripped)
        if dir_m:
            cur["directory"] = dir_m.group(1)
        int_m = DEPENDABOT_INT_RE.search(stripped)
        if int_m:
            cur["interval"] = int_m.group(1).lower()
    if cur is not None:
        blocks.append(cur)
    return blocks


def audit_dependabot(root: Path) -> list[str]:
    findings: list[str] = []
    dep_path = root / ".github/dependabot.yml"
    if dep_path.is_symlink():
        return [".github/dependabot.yml: symlink rejected"]
    if not dep_path.is_file():
        return ["missing .github/dependabot.yml"]
    clean_text = "\n".join(_clean_yaml_lines(dep_path.read_text(encoding="utf-8")))
    if not re.search(r"^\s*version:\s*2\b", clean_text, re.MULTILINE):
        findings.append(".github/dependabot.yml: must declare version: 2")

    blocks = _parse_dependabot_updates(clean_text)
    found_map: dict[tuple[str, str], str] = {}
    for blk in blocks:
        eco = blk.get("ecosystem")
        directory = blk.get("directory")
        interval = blk.get("interval", "")
        if eco and directory:
            found_map[(eco, directory)] = interval
            if interval not in VALID_DEPENDABOT_INTERVALS:
                findings.append(
                    f".github/dependabot.yml: ({eco!r}, {directory!r}) missing valid schedule interval ({sorted(VALID_DEPENDABOT_INTERVALS)})"
                )
    for eco, directory in REQUIRED_DEPENDABOT_ENTRIES:
        if (eco, directory) not in found_map:
            findings.append(
                f".github/dependabot.yml: missing required ecosystem entry ({eco!r}, directory={directory!r})"
            )
    return findings


def _check_top_level_permissions(lines: list[str], rel: str) -> list[str]:
    findings: list[str] = []
    perm_idx: int | None = None
    for idx, line in enumerate(lines):
        if re.match(r"^permissions\s*:", line):
            perm_idx = idx
            rhs = line.split(":", 1)[1].strip()
            rhs_low = rhs.lower()
            if rhs_low in ("write-all", "write"):
                findings.append(f"{rel}: top-level permissions must be least-privilege, got {rhs_low!r}")
            if re.search(r"\bcontents\s*:\s*write\b", rhs, re.IGNORECASE):
                findings.append(f"{rel}: top-level permissions must not grant contents: write")
            if re.search(r"\bwrite-all\b", rhs, re.IGNORECASE):
                findings.append(f"{rel}: permissions must not grant write-all")
            break
    if perm_idx is None:
        return [f"{rel}: missing top-level least-privilege permissions block"]

    for line in lines[perm_idx + 1:]:
        if not line.strip():
            continue
        indent = len(line) - len(line.lstrip(" "))
        if indent == 0:
            break
        if re.search(r"\bcontents\s*:\s*write\b", line, re.IGNORECASE):
            findings.append(f"{rel}: top-level permissions must not grant contents: write")
        if re.search(r"\bwrite-all\b", line, re.IGNORECASE):
            findings.append(f"{rel}: permissions must not grant write-all")
    for line in lines:
        if re.search(r"\bpermissions\s*:\s*write-all\b", line, re.IGNORECASE):
            findings.append(f"{rel}: permissions: write-all is forbidden")
    return findings


def _check_checkout_persist_credentials(lines: list[str], rel: str) -> list[str]:
    findings: list[str] = []
    n = len(lines)
    for idx, line in enumerate(lines):
        if "actions/checkout@" not in line:
            continue
        if re.search(r"\bpersist-credentials\s*:\s*false\b", line, re.IGNORECASE):
            continue
        step_indent = len(line) - len(line.lstrip(" "))
        if not line.lstrip().startswith("- "):
            for back in range(idx - 1, -1, -1):
                if not lines[back].strip():
                    continue
                b_indent = len(lines[back]) - len(lines[back].lstrip(" "))
                if lines[back].lstrip().startswith("- "):
                    step_indent = b_indent
                    break
        has_persist_false = False
        for fwd in range(idx + 1, n):
            nxt = lines[fwd]
            if not nxt.strip():
                continue
            nxt_indent = len(nxt) - len(nxt.lstrip(" "))
            if nxt_indent <= step_indent and nxt.lstrip().startswith("- "):
                break
            if nxt_indent < step_indent:
                break
            if re.search(r"\bpersist-credentials\s*:\s*false\b", nxt, re.IGNORECASE):
                has_persist_false = True
                break
        if not has_persist_false:
            findings.append(f"{rel}:{idx + 1}: actions/checkout step must set persist-credentials: false")
    return findings


def _split_workflow_jobs(lines: list[str]) -> dict[str, list[str]]:
    """Split top-level `jobs:` section into {job_id: job_lines}."""
    jobs: dict[str, list[str]] = {}
    in_jobs = False
    cur_job: str | None = None
    job_indent: int | None = None

    for line in lines:
        if not line.strip():
            if cur_job is not None:
                jobs[cur_job].append(line)
            continue
        indent = len(line) - len(line.lstrip(" "))
        stripped = line.strip()
        if indent == 0:
            in_jobs = stripped == "jobs:"
            cur_job = None
            job_indent = None
            continue
        if not in_jobs:
            continue
        if (job_indent is None or indent == job_indent) and re.match(r"^[A-Za-z0-9_-]+\s*:\s*$", stripped):
            job_indent = indent
            cur_job = stripped[:-1].strip()
            jobs[cur_job] = []
            continue
        if cur_job is not None:
            jobs[cur_job].append(line)
    return jobs


def _extract_codeql_languages(lines: list[str]) -> set[str]:
    found: set[str] = set()
    in_lang_list = False
    list_indent = 0
    for line in lines:
        stripped = line.strip()
        if not stripped:
            continue
        indent = len(line) - len(line.lstrip(" "))
        m = CODEQL_LANG_KEY_RE.match(line)
        if m:
            rhs = m.group(1).strip()
            in_lang_list = False
            if rhs.startswith("[") and rhs.endswith("]"):
                for tok in rhs[1:-1].split(","):
                    cleaned = tok.strip().strip('"').strip("'")
                    if cleaned and "${{" not in cleaned:
                        found.add(cleaned)
            elif rhs and "${{" not in rhs:
                cleaned = rhs.strip().strip('"').strip("'")
                if cleaned:
                    found.add(cleaned)
            elif not rhs:
                in_lang_list = True
                list_indent = indent
            continue
        if in_lang_list:
            if indent <= list_indent and not stripped.startswith("- "):
                in_lang_list = False
            elif stripped.startswith("- "):
                val = stripped[2:].strip().strip('"').strip("'")
                if val and ":" not in val and "${{" not in val:
                    found.add(val)
    return found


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
        lines = _clean_yaml_lines(wf.read_text(encoding="utf-8"))
        clean_text = "\n".join(lines)
        findings.extend(_check_top_level_permissions(lines, rel))
        if re.search(r"\bpull_request_target\b", clean_text):
            findings.append(f"{rel}: unsafe pull_request_target trigger forbidden")
        for line in lines:
            for m in USES_RE.finditer(line):
                ref = m.group(1).strip().strip('"').strip("'")
                if ref.startswith("./") or ref.startswith("docker://"):
                    continue
                if not PINNED_SHA_RE.fullmatch(ref):
                    findings.append(f"{rel}: action reference must be pinned to a 40-hex commit SHA: {ref}")
        findings.extend(_check_checkout_persist_credentials(lines, rel))

    sec_wf = wf_dir / "security.yml"
    if sec_wf.is_symlink():
        return findings
    if not sec_wf.is_file():
        findings.append("missing .github/workflows/security.yml (CodeQL SAST workflow)")
    else:
        sec_lines = _clean_yaml_lines(sec_wf.read_text(encoding="utf-8"))
        jobs = _split_workflow_jobs(sec_lines)
        codeql_jobs = {
            jid: jlines
            for jid, jlines in jobs.items()
            if any("github/codeql-action/" in ln for ln in jlines)
        }
        if not codeql_jobs:
            findings.append(".github/workflows/security.yml: no CodeQL analysis jobs found")
        declared_langs: set[str] = set()
        for jid, jlines in codeql_jobs.items():
            jtext = "\n".join(jlines)
            init_pos = jtext.find("github/codeql-action/init@")
            analyze_pos = jtext.find("github/codeql-action/analyze@")
            if init_pos < 0:
                findings.append(f".github/workflows/security.yml ({jid}): missing github/codeql-action/init")
            if analyze_pos < 0:
                findings.append(f".github/workflows/security.yml ({jid}): missing github/codeql-action/analyze")
            if init_pos >= 0 and analyze_pos >= 0 and init_pos > analyze_pos:
                findings.append(
                    f".github/workflows/security.yml ({jid}): codeql-action/init must precede codeql-action/analyze"
                )
            if not re.search(r"\bsecurity-events\s*:\s*write\b", jtext):
                findings.append(
                    f".github/workflows/security.yml ({jid}): missing active security-events: write permission"
                )
            declared_langs.update(_extract_codeql_languages(jlines))
        for lang in REQUIRED_CODEQL_LANGUAGES:
            if lang not in declared_langs:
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
