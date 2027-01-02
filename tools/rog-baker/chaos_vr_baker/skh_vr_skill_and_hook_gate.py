# SPDX-License-Identifier: MIT
"""Clean-room skill frontmatter and .grok/config.toml isolation gate (Issue #189 SKH-CVR-E1)."""

from __future__ import annotations

from pathlib import Path
import re
import tomllib
from typing import Any

try:
    from ._cvr4_hardening import (
        VOXEL_EMERALD_BRIGHT,
        VOXEL_EMERALD_PRIMARY,
        assert_spdx_permissive,
        find_forbidden_legacy_hexes,
        has_control_chars,
        safe_read_confined_text,
    )
except ImportError:
    from _cvr4_hardening import (  # type: ignore[no-redef]
        VOXEL_EMERALD_BRIGHT,
        VOXEL_EMERALD_PRIMARY,
        assert_spdx_permissive,
        find_forbidden_legacy_hexes,
        has_control_chars,
        safe_read_confined_text,
    )

MAX_SKILL_BYTES: int = 51_200
MAX_DESCRIPTION_CHARS: int = 195
ACTION_VERB_WINDOW_CHARS: int = 57
REQUIRED_SKILL_NAME: str = "chaos-vr"
REQUIRED_AUTHOR: str = "AutomatestHQ"
REQUIRED_LICENSE: str = "MIT"
REQUIRED_INSTRUCTIONS_FILE: str = "AGENTS.md"
FORBIDDEN_EM_DASH: str = "\u2014"
DO_NOT_USE_PHRASE: str = "Do not use for"

REQUIRED_IGNORE_PATHS: tuple[str, ...] = (
    ".secrets/**",
    "*.p12",
    "*.jks",
    "*.keystore",
    "gdrive-queue.env",
    "*vault*.json",
)
REQUIRED_COMPAT_HOSTS: tuple[str, ...] = ("claude", "cursor")
REQUIRED_COMPAT_KEYS: tuple[str, ...] = (
    "skills",
    "rules",
    "agents",
    "mcps",
    "hooks",
    "sessions",
)
REQUIRED_BODY_TOKENS: tuple[str, ...] = (
    VOXEL_EMERALD_PRIMARY,
    VOXEL_EMERALD_BRIGHT,
    "#0F172A",
    "72",
    "90",
    "120",
    "COPPA",
    "4,740",
    "82.0 dBA",
)

_BLOCK_SCALAR_RE = re.compile(r"^[>|][+-]?[0-9]*$")
_FLOW_LIST_RE = re.compile(r"^\[(.*)\]$")
_ACTION_VERB_PREFIX_RE = re.compile(r"^[A-Z][a-z]+\b")
_KEY_VAL_RE = re.compile(r"^([A-Za-z_][A-Za-z0-9_-]*):(.*)$")


def _strip_matching_quotes(raw: str) -> str:
    if len(raw) >= 2 and raw[0] == raw[-1] and raw[0] in ('"', "'"):
        return raw[1:-1]
    return raw


def _parse_flow_list(raw: str) -> list[str] | None:
    match = _FLOW_LIST_RE.fullmatch(raw)
    if match is None:
        return None
    inner = match.group(1).strip()
    if not inner:
        return []
    items: list[str] = []
    for part in inner.split(","):
        tok = _strip_matching_quotes(part.strip())
        if not tok or has_control_chars(tok):
            return None
        items.append(tok)
    return items


def _parse_frontmatter(skill_text: str) -> tuple[dict[str, Any] | None, str, list[str]]:
    """Strictly parse YAML frontmatter without external dependencies."""
    issues: list[str] = []
    normalized = skill_text.replace("\r\n", "\n")
    if not normalized.startswith("---\n"):
        return None, skill_text, ["skill_frontmatter_missing_open"]
    lines = normalized.split("\n")
    close_idx: int | None = None
    for idx in range(1, len(lines)):
        if lines[idx] == "---":
            close_idx = idx
            break
    if close_idx is None:
        return None, skill_text, ["skill_frontmatter_missing_close"]

    fm_lines = lines[1:close_idx]
    body = "\n".join(lines[close_idx + 1 :])
    data: dict[str, Any] = {}
    i = 0

    while i < len(fm_lines):
        line = fm_lines[i]
        if not line.strip() or line.lstrip().startswith("#"):
            i += 1
            continue
        if line.startswith("\t") or line.startswith(" "):
            issues.append(f"skill_frontmatter_unexpected_indent:line_{i + 2}")
            i += 1
            continue
        m = _KEY_VAL_RE.fullmatch(line)
        if m is None:
            issues.append(f"skill_frontmatter_malformed_line:{i + 2}")
            i += 1
            continue
        key = m.group(1)
        raw_val = m.group(2).strip()
        if key in data:
            issues.append(f"skill_frontmatter_duplicate_key:{key}")

        if key == "metadata":
            if raw_val:
                issues.append("skill_metadata_must_be_mapping")
                i += 1
                continue
            meta: dict[str, Any] = {}
            i += 1
            while i < len(fm_lines):
                sub = fm_lines[i]
                if not sub.strip() or sub.lstrip().startswith("#"):
                    i += 1
                    continue
                if "\t" in sub[: len(sub) - len(sub.lstrip())]:
                    issues.append(f"skill_metadata_tab_indent:line_{i + 2}")
                    i += 1
                    continue
                indent = len(sub) - len(sub.lstrip(" "))
                if indent == 0:
                    break
                if indent < 2:
                    issues.append(f"skill_metadata_bad_indent:line_{i + 2}")
                    i += 1
                    continue
                sm = _KEY_VAL_RE.fullmatch(sub.strip())
                if sm is None:
                    issues.append(f"skill_metadata_malformed_line:{i + 2}")
                    i += 1
                    continue
                skey = sm.group(1)
                sval = sm.group(2).strip()
                if skey in meta:
                    issues.append(f"skill_metadata_duplicate_key:{skey}")
                if skey == "tags":
                    if sval:
                        parsed_tags = _parse_flow_list(sval)
                        if parsed_tags is None:
                            issues.append("skill_metadata_tags_invalid")
                            meta[skey] = []
                        else:
                            meta[skey] = parsed_tags
                        i += 1
                    else:
                        block_tags: list[str] = []
                        i += 1
                        while i < len(fm_lines):
                            tline = fm_lines[i]
                            if not tline.strip():
                                i += 1
                                continue
                            tindent = len(tline) - len(tline.lstrip(" "))
                            if tindent <= indent:
                                break
                            stripped = tline.strip()
                            if not stripped.startswith("- "):
                                issues.append("skill_metadata_tags_invalid")
                                break
                            item = _strip_matching_quotes(stripped[2:].strip())
                            if not item or has_control_chars(item):
                                issues.append("skill_metadata_tags_invalid")
                            else:
                                block_tags.append(item)
                            i += 1
                        meta[skey] = block_tags
                else:
                    if not sval or has_control_chars(sval):
                        issues.append(f"skill_metadata_invalid_value:{skey}")
                    meta[skey] = _strip_matching_quotes(sval)
                    i += 1
            data[key] = meta
            continue

        # Reject unexpected continuation lines on scalar keys (catches folded/multiline description).
        if key == "description":
            data[key] = raw_val
            i += 1
            if i < len(fm_lines):
                nxt = fm_lines[i]
                if nxt.startswith((" ", "\t")):
                    issues.append("skill_description_must_be_single_line")
                    while i < len(fm_lines) and (
                        not fm_lines[i].strip() or fm_lines[i].startswith((" ", "\t"))
                    ):
                        i += 1
            continue

        data[key] = raw_val
        i += 1

    return data, body, issues


def _validate_grok_config(repo_root: Path, issues: list[str]) -> None:
    try:
        raw_toml = safe_read_confined_text(
            repo_root,
            (".grok", "config.toml"),
            max_bytes=MAX_SKILL_BYTES - 1,
        )
    except (OSError, ValueError, UnicodeDecodeError) as exc:
        issues.append(f"grok_config_read_failed:{exc}")
        return

    if FORBIDDEN_EM_DASH in raw_toml:
        issues.append("grok_config_contains_em_dash")

    grok_hexes = find_forbidden_legacy_hexes(raw_toml)
    if grok_hexes:
        issues.append(f"grok_config_forbidden_legacy_hex:{','.join(grok_hexes)}")

    try:
        cfg = tomllib.loads(raw_toml)
    except tomllib.TOMLDecodeError as exc:
        issues.append(f"grok_config_invalid_toml:{exc}")
        return

    instr = cfg.get("instructions_files")
    if (
        not isinstance(instr, list)
        or not all(isinstance(item, str) for item in instr)
        or REQUIRED_INSTRUCTIONS_FILE not in instr
    ):
        issues.append("grok_instructions_files_missing_agents_md")

    tools = cfg.get("tools")
    if not isinstance(tools, dict):
        issues.append("grok_tools_section_missing")
    else:
        if tools.get("respect_gitignore") is not True:
            issues.append("grok_respect_gitignore_must_be_true")
        ignore_paths = tools.get("ignore_paths")
        if not isinstance(ignore_paths, list) or not all(
            isinstance(item, str) for item in ignore_paths
        ):
            issues.append("grok_ignore_paths_invalid")
        else:
            missing = [glob for glob in REQUIRED_IGNORE_PATHS if glob not in ignore_paths]
            for glob in missing:
                issues.append(f"grok_ignore_path_missing:{glob}")

    features = cfg.get("features")
    if (
        not isinstance(features, dict)
        or features.get("worktree_inherits_main_approvals") is not False
    ):
        issues.append("grok_worktree_inherits_main_approvals_must_be_false")

    compat = cfg.get("compat")
    if not isinstance(compat, dict):
        issues.append("grok_compat_section_missing")
        return

    for host in REQUIRED_COMPAT_HOSTS:
        host_cfg = compat.get(host)
        if not isinstance(host_cfg, dict):
            issues.append(f"grok_compat_{host}_missing")
            continue
        for key in REQUIRED_COMPAT_KEYS:
            val = host_cfg.get(key)
            if not (isinstance(val, bool) and val is False):
                issues.append(f"grok_compat_{host}_{key}_must_be_false")


def _validate_skill_md(repo_root: Path, issues: list[str]) -> None:
    try:
        skill_text = safe_read_confined_text(
            repo_root,
            ("skills", "chaos-vr", "SKILL.md"),
            max_bytes=MAX_SKILL_BYTES - 1,
        )
    except (OSError, ValueError, UnicodeDecodeError) as exc:
        issues.append(f"skill_read_failed:{exc}")
        return

    if len(skill_text.encode("utf-8")) >= MAX_SKILL_BYTES:
        issues.append("skill_size_exceeded")

    if FORBIDDEN_EM_DASH in skill_text:
        issues.append("skill_contains_em_dash")

    forbidden_hexes = find_forbidden_legacy_hexes(skill_text)
    if forbidden_hexes:
        issues.append(f"skill_forbidden_legacy_hex:{','.join(forbidden_hexes)}")

    fm, body, parse_issues = _parse_frontmatter(skill_text)
    issues.extend(parse_issues)
    if fm is None:
        return

    raw_name = fm.get("name")
    if not isinstance(raw_name, str) or raw_name != REQUIRED_SKILL_NAME:
        issues.append("skill_name_invalid")

    raw_license = fm.get("license")
    if not isinstance(raw_license, str) or not raw_license:
        issues.append("skill_license_missing")
    else:
        try:
            checked_lic = assert_spdx_permissive(raw_license)
        except ValueError:
            issues.append("skill_license_blocked")
        else:
            if checked_lic != REQUIRED_LICENSE:
                issues.append("skill_license_must_be_mit")

    meta = fm.get("metadata")
    if not isinstance(meta, dict):
        issues.append("skill_metadata_missing")
    else:
        if meta.get("author") != REQUIRED_AUTHOR:
            issues.append("skill_metadata_author_invalid")
        tags = meta.get("tags")
        if not isinstance(tags, list) or not tags or not all(
            isinstance(t, str) and bool(t.strip()) for t in tags
        ):
            issues.append("skill_metadata_tags_empty")

    raw_desc = fm.get("description")
    if not isinstance(raw_desc, str) or not raw_desc:
        issues.append("skill_description_missing")
    else:
        if has_control_chars(raw_desc):
            issues.append("skill_description_control_chars")
        if _BLOCK_SCALAR_RE.fullmatch(raw_desc):
            issues.append("skill_description_block_scalar_forbidden")
        if raw_desc[0] in ('"', "'") or raw_desc[-1] in ('"', "'"):
            issues.append("skill_description_must_be_unquoted")
        if "\n" in raw_desc or "\r" in raw_desc:
            issues.append("skill_description_must_be_single_line")
        if len(raw_desc) > MAX_DESCRIPTION_CHARS:
            issues.append("skill_description_too_long")
        if DO_NOT_USE_PHRASE not in raw_desc:
            issues.append("skill_description_missing_negative_trigger")
        window = raw_desc[:ACTION_VERB_WINDOW_CHARS]
        if _ACTION_VERB_PREFIX_RE.match(window) is None:
            issues.append("skill_description_missing_leading_action_verb")

    for tok in REQUIRED_BODY_TOKENS:
        if tok.isdigit():
            if re.search(rf"(?<![0-9]){re.escape(tok)}(?![0-9])", body) is None:
                issues.append(f"skill_body_missing_token:{tok}")
        elif tok not in body:
            issues.append(f"skill_body_missing_token:{tok}")


def validate_chaos_vr_skill_and_grok(repo_root: Path) -> dict[str, Any]:
    """Validate .grok/config.toml isolation and skills/chaos-vr/SKILL.md contracts."""
    issues: list[str] = []
    if not isinstance(repo_root, Path):
        return {"ok": False, "issues": ["repo_root_must_be_path"]}
    if not repo_root.is_dir():
        return {"ok": False, "issues": ["repo_root_not_directory"]}

    _validate_grok_config(repo_root, issues)
    _validate_skill_md(repo_root, issues)
    return {"ok": len(issues) == 0, "issues": issues}
