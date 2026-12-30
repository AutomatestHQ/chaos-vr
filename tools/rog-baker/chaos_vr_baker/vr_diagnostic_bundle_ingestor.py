# SPDX-License-Identifier: MIT
"""Clean-room Wave CVX ROG Baker Companion Diagnostic Bundle Ingestor & Triage Summarizer."""

from __future__ import annotations

import json
import re
from dataclasses import dataclass
from typing import Any

INGEST_SCHEMA = "chaosvr-baker-diag-triage/v1"
MAX_BUNDLE_BYTES = 1_048_576

_PII_PATTERNS: tuple[re.Pattern[str], ...] = (
    re.compile(r"(?i)(?:bearer|basic)\s+(?!\[REDACTED\])[^\s\"'&]+"),
    re.compile(r"(?i)\b(?:authorization|cookie)\s*:\s*(?!\[REDACTED\])[^\r\n\"']+"),
    re.compile(r"(?i)[?&](?:token|access_token|auth_token|jwt|session|session_id|pin|key|apikey|api_key|client_secret|sig|auth|secret|pwd|password|cookie)=(?!\[REDACTED\])[^&\s\"']+"),
    re.compile(r"\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}\b"),
    re.compile(r"\b(?:\d{1,3}\.){3}\d{1,3}(?::\d{1,5})?\b"),
    re.compile(r"(?i)(?:::ffff:(?:\d{1,3}\.){3}\d{1,3}|(?:[0-9a-f]{1,4}:){2,7}[0-9a-f]{1,4}|(?:[0-9a-f]{1,4}:){1,6}:(?:[0-9a-f]{1,4}(?::[0-9a-f]{1,4})*)?)"),
    re.compile(r"(?:/storage/emulated/\d+/|/sdcard/|/data/(?:user/\d+|data)/|/home/[A-Za-z0-9_.-]+/|/Users/[A-Za-z0-9_.-]+/|[A-Za-z]:\\Users\\)"),
)


@dataclass(frozen=True)
class DiagnosticTriageSummary:
    schema: str
    total_records: int
    unique_fingerprints: tuple[str, ...]
    fatal_or_error_records: int
    codec_reclaimed_events: int
    passed_zero_pii_check: bool


def summarize_vr_diagnostic_jsonl(raw_jsonl: str) -> DiagnosticTriageSummary:
    """Parses exported Chaos VR ring-0.jsonl / crash-ledger.jsonl bundles on ROG workstation."""
    raw_bytes = (raw_jsonl or "").encode("utf-8")
    if len(raw_bytes) > MAX_BUNDLE_BYTES:
        raise ValueError("Diagnostic JSONL exceeds 1 MiB limit")
    fps: list[str] = []
    total = 0
    errors = 0
    reclaimed = 0
    pii_clean = True

    for line in (raw_jsonl or "").splitlines():
        s = line.strip()
        if not s:
            continue
        if any(p.search(s) for p in _PII_PATTERNS):
            pii_clean = False
        parsed: Any = json.loads(s)
        if not isinstance(parsed, dict):
            raise ValueError("Each diagnostic JSONL line must be a JSON object")
        rec: dict[str, Any] = parsed
        total += 1
        fp = str(rec.get("fp") or "")
        if fp and fp not in fps:
            fps.append(fp)
        sev = str(rec.get("sev") or "").upper()
        if sev in ("ERROR", "FATAL"):
            errors += 1
        if str(rec.get("code") or "").upper() == "ERROR_RECLAIMED":
            reclaimed += 1

    return DiagnosticTriageSummary(
        schema=INGEST_SCHEMA,
        total_records=total,
        unique_fingerprints=tuple(fps),
        fatal_or_error_records=errors,
        codec_reclaimed_events=reclaimed,
        passed_zero_pii_check=pii_clean,
    )
