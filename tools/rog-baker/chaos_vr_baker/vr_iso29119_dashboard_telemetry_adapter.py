# SPDX-License-Identifier: MIT
"""ISO 29119 4-layer VR test pyramid adapter for SHAFT Dashboard (#140 / SDB-CVR-E1).

Maps 4-layer ISO 29119 VR Test Pyramid runs (L1_MATH, L2_SHADER, L3_SCENE_90HZ,
L4_DEVICE_ATW), Quest 3 72/90/120 Hz ATW frame budgets, ROG <= 4,740 MiB VRAM
checks, and zero-PII Android ApplicationExitInfo ring diagnostics into SHAFT
Dashboard events.ndjson and quality-gate.json with Voxel Emerald status badges.
"""

from __future__ import annotations

from dataclasses import dataclass
import hashlib
import json
import math
import re
from typing import Mapping

PYRAMID_LAYERS: tuple[str, ...] = (
    "L1_MATH",
    "L2_SHADER",
    "L3_SCENE_90HZ",
    "L4_DEVICE_ATW",
)
_PYRAMID_LAYER_SET: frozenset[str] = frozenset(PYRAMID_LAYERS)

QUEST3_FRAME_BUDGETS_MS: dict[int, float] = {
    72: 13.89,
    90: 11.11,
    120: 8.33,
}

ROG_VRAM_CEILING_MIB = 4740
VOXEL_EMERALD_LIGHT = "#3C8527"
VOXEL_EMERALD_DARK = "#4ADE32"
DARK_CANVAS = "#0F172A"
GARNET_ERROR_BG = "#C4162A"
GARNET_ERROR_BORDER = "#FFFFFF"

_EMAIL_RE = re.compile(r"[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}")
_AUTH_HEADER_RE = re.compile(
    r"(?i)([\"']?\b(?:proxy-)?authorization[\"']?\s*[:=]\s*[\"']?(?:Bearer|Basic|Digest|Token)\s+)(?:\"[^\"]*\"|'[^']*'|[^\s,;\"'}]+)"
)
_AUTH_SCHEME_RE = re.compile(
    r"(?i)\b(Bearer|Basic|Digest|Token)\s+(?:\"[^\"]*\"|'[^']*'|[^\s,;\"'}]+)"
)
_SECRET_KV_RE = re.compile(
    r"(?i)([\"']?(?:\b|(?<=_))(?:access_token|refresh_token|id_token|client_secret|api[_-]?key|password|passwd|secret|token|cookie|session[_-]?id|sessionid|session|sid|signature|sig)[\"']?\s*[:=]\s*)(?:\"[^\"]*\"|'[^']*'|[^\s,;\"'}]+)"
)
_JWT_RE = re.compile(r"\beyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]+(?:\.[A-Za-z0-9_-]+)?\b")
_IPV4_RE = re.compile(r"\b(?:\d{1,3}\.){3}\d{1,3}(?::\d+)?\b")
_IPV6_RE = re.compile(
    r"(?:"
    r"\[[0-9A-Fa-f:]{2,39}(?:%[A-Za-z0-9_.-]+)?\](?::\d+)?"
    r"|(?<![A-Za-z0-9_:])(?:[0-9A-Fa-f]{1,4}:){7}[0-9A-Fa-f]{1,4}(?:%[A-Za-z0-9_.-]+)?(?![A-Za-z0-9_:])"
    r"|(?<![A-Za-z0-9_:])(?:[0-9A-Fa-f]{1,4}:){1,7}:(?:[0-9A-Fa-f]{1,4}(?::[0-9A-Fa-f]{1,4}){0,6}|(?:\d{1,3}\.){3}\d{1,3})?(?:%[A-Za-z0-9_.-]+)?(?![A-Za-z0-9_:])"
    r"|(?<![A-Za-z0-9_:])::(?:(?:[0-9A-Fa-f]{1,4}:){0,6}(?:[0-9A-Fa-f]{1,4}|(?:\d{1,3}\.){3}\d{1,3}))?(?:%[A-Za-z0-9_.-]+)?(?![A-Za-z0-9_:])"
    r")"
)
_UNIX_HOME_RE = re.compile(r"/(?:home|Users)/[^/\s,;\"']+")
_WIN_HOME_RE = re.compile(r"[A-Za-z]:[/\\]Users[/\\][^/\\\s,;\"']+")


@dataclass(frozen=True)
class VrFrameBudgetVerdict:
    """Immutable Quest 3 frame-budget evaluation result."""

    refresh_hz: int
    budget_ms: float
    p99_frame_ms: float
    within_budget: bool

    def to_dict(self) -> dict[str, object]:
        return {
            "refreshHz": self.refresh_hz,
            "budgetMs": self.budget_ms,
            "p99FrameMs": self.p99_frame_ms,
            "withinBudget": self.within_budget,
        }


def _require_nonneg_finite_float(value: object, name: str) -> float:
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        raise ValueError(f"{name} must be a finite non-negative number, got {value!r}")
    fval = float(value)
    if not math.isfinite(fval) or fval < 0.0:
        raise ValueError(f"{name} must be a finite non-negative number, got {value!r}")
    return fval


def _require_nonneg_int(value: object, name: str) -> int:
    if isinstance(value, bool) or not isinstance(value, int) or value < 0:
        raise ValueError(f"{name} must be a non-negative integer, got {value!r}")
    return value


def _coerce_signed_int(value: object, default: int = 0) -> int:
    if isinstance(value, bool):
        return default
    if isinstance(value, int):
        return value
    if isinstance(value, str):
        try:
            return int(value.strip())
        except ValueError:
            return default
    return default


def _coerce_nonneg_int(value: object, default: int = 0) -> int:
    return max(0, _coerce_signed_int(value, default=default))


def _scrub_pii(text: str) -> str:
    cleaned = _EMAIL_RE.sub("[REDACTED_EMAIL]", text)
    cleaned = _AUTH_HEADER_RE.sub(r"\1[REDACTED]", cleaned)
    cleaned = _AUTH_SCHEME_RE.sub(r"\1 [REDACTED]", cleaned)
    cleaned = _SECRET_KV_RE.sub(r"\1[REDACTED]", cleaned)
    cleaned = _JWT_RE.sub("[REDACTED_JWT]", cleaned)
    cleaned = _IPV6_RE.sub("[REDACTED_IP]", cleaned)
    cleaned = _IPV4_RE.sub("[REDACTED_IP]", cleaned)
    cleaned = _UNIX_HOME_RE.sub("/home/[REDACTED]", cleaned)
    cleaned = _WIN_HOME_RE.sub(r"C:/Users/[REDACTED]", cleaned)
    return cleaned


def evaluate_quest3_frame_budget(refresh_hz: int, p99_frame_ms: float) -> dict[str, object]:
    """Evaluate Quest 3 frame timing against 72/90/120 Hz budgets."""
    if isinstance(refresh_hz, bool) or not isinstance(refresh_hz, int) or refresh_hz not in QUEST3_FRAME_BUDGETS_MS:
        raise ValueError(f"Unsupported Quest 3 refresh rate: {refresh_hz} Hz")
    p99 = _require_nonneg_finite_float(p99_frame_ms, "p99_frame_ms")
    budget = QUEST3_FRAME_BUDGETS_MS[refresh_hz]
    verdict = VrFrameBudgetVerdict(
        refresh_hz=refresh_hz,
        budget_ms=budget,
        p99_frame_ms=p99,
        within_budget=p99 <= budget,
    )
    return verdict.to_dict()


def map_exit_info_to_error_fp(exit_record: Mapping[str, object]) -> str:
    """Compute a deterministic zero-PII 16-hex SHA-256 errorFp for an ApplicationExitInfo record."""
    if not isinstance(exit_record, Mapping):
        raise ValueError(f"exit_record must be a mapping, got {type(exit_record).__name__}")
    raw_reason = str(exit_record.get("reason", "UNKNOWN"))
    safe_reason = _scrub_pii(raw_reason).strip() or "UNKNOWN"
    safe_desc = _scrub_pii(str(exit_record.get("description", ""))).strip()
    payload = f"{safe_reason}|{safe_desc}".encode("utf-8")
    return hashlib.sha256(payload).hexdigest()[:16]


def map_application_exit_info(exit_record: Mapping[str, object]) -> dict[str, object]:
    """Map Android ApplicationExitInfo into zero-PII ring-diagnostics metadata."""
    if not isinstance(exit_record, Mapping):
        raise ValueError(f"exit_record must be a mapping, got {type(exit_record).__name__}")
    raw_reason = str(exit_record.get("reason", "UNKNOWN"))
    safe_reason_raw = _scrub_pii(raw_reason)
    safe_reason = safe_reason_raw.strip() or "UNKNOWN"
    raw_desc = str(exit_record.get("description", ""))
    safe_desc = _scrub_pii(raw_desc)
    error_fp = hashlib.sha256(f"{safe_reason}|{safe_desc.strip()}".encode("utf-8")).hexdigest()[:16]
    return {
        "reason": safe_reason,
        "status": _coerce_signed_int(exit_record.get("status", 0)),
        "pssKb": _coerce_nonneg_int(exit_record.get("pssKb", 0)),
        "rssKb": _coerce_nonneg_int(exit_record.get("rssKb", 0)),
        "description": safe_desc,
        "piiScrubbed": (safe_desc != raw_desc) or (safe_reason_raw != raw_reason),
        "errorFp": error_fp,
    }


def build_vr_dashboard_telemetry(
    *,
    build_id: str,
    layer_results: Mapping[str, bool],
    refresh_hz: int,
    p99_frame_ms: float,
    rog_vram_used_mib: int,
    exit_info_records: list[Mapping[str, object]] | tuple[Mapping[str, object], ...] | None = None,
) -> dict[str, object]:
    """Emit SHAFT Dashboard events.ndjson and quality-gate.json with Voxel Emerald badges."""
    if not isinstance(build_id, str) or not build_id.strip():
        raise ValueError("build_id must be a non-empty string")
    clean_build_id = build_id.strip()
    if not isinstance(layer_results, Mapping):
        raise ValueError("layer_results must be a mapping")
    unknown_layers = sorted(str(k) for k in layer_results if k not in _PYRAMID_LAYER_SET)
    if unknown_layers:
        raise ValueError(f"Unknown ISO 29119 VR pyramid layer(s): {unknown_layers}")
    for layer_name, passed in layer_results.items():
        if not isinstance(passed, bool):
            raise ValueError(f"layer_results[{layer_name!r}] must be a bool, got {passed!r}")

    if exit_info_records is None:
        raw_exits: list[Mapping[str, object]] = []
    elif isinstance(exit_info_records, (list, tuple)):
        raw_exits = list(exit_info_records)
        for idx, rec in enumerate(raw_exits):
            if not isinstance(rec, Mapping):
                raise ValueError(f"exit_info_records[{idx}] must be a mapping, got {type(rec).__name__}")
    else:
        raise ValueError(
            f"exit_info_records must be a list or tuple of mappings, got {type(exit_info_records).__name__}"
        )

    vram_used = _require_nonneg_int(rog_vram_used_mib, "rog_vram_used_mib")
    missing_layers = [layer for layer in PYRAMID_LAYERS if layer not in layer_results]
    failed_layers = [layer for layer in PYRAMID_LAYERS if layer in layer_results and not layer_results[layer]]
    budget = evaluate_quest3_frame_budget(refresh_hz, p99_frame_ms)
    vram_ok = vram_used <= ROG_VRAM_CEILING_MIB
    exits = [map_application_exit_info(r) for r in raw_exits]

    pyramid_ok = len(missing_layers) == 0 and len(failed_layers) == 0
    all_ok = pyramid_ok and bool(budget["withinBudget"]) and vram_ok

    events: list[dict[str, object]] = [
        {
            "type": "VR_ISO29119_PYRAMID",
            "buildId": clean_build_id,
            "layers": list(PYRAMID_LAYERS),
            "missingLayers": missing_layers,
            "failedLayers": failed_layers,
            "badgeColor": VOXEL_EMERALD_DARK if pyramid_ok else GARNET_ERROR_BG,
            "badgeBorder": DARK_CANVAS if pyramid_ok else GARNET_ERROR_BORDER,
        },
        {
            "type": "VR_FRAME_BUDGET",
            "buildId": clean_build_id,
            **budget,
            "rogVramUsedMib": vram_used,
            "rogVramCeilingMib": ROG_VRAM_CEILING_MIB,
            "vramOk": vram_ok,
        },
    ]
    if exits:
        events.append(
            {
                "type": "VR_EXIT_INFO_DIAGNOSTICS",
                "buildId": clean_build_id,
                "records": exits,
            }
        )

    quality_gate = {
        "schema": "shaft.quality-gate/v1",
        "domain": "chaos-vr-iso29119",
        "buildId": clean_build_id,
        "verdict": "PASS" if all_ok else "FAIL",
        "badges": {
            "passLight": VOXEL_EMERALD_LIGHT,
            "passDark": VOXEL_EMERALD_DARK,
            "passDarkSurface": DARK_CANVAS,
            "failBg": GARNET_ERROR_BG,
            "failBorder": GARNET_ERROR_BORDER,
        },
        "missingLayers": missing_layers,
        "failedLayers": failed_layers,
        "frameBudget": budget,
        "rogVramOk": vram_ok,
        "exitInfoCount": len(exits),
    }

    return {
        "eventsNdjsonLines": [json.dumps(e, sort_keys=True) for e in events],
        "qualityGateJson": quality_gate,
    }


def adapt_vr_pyramid_run_to_dashboard(
    *,
    build_id: str,
    layer_results: Mapping[str, bool],
    refresh_hz: int,
    p99_frame_ms: float,
    rog_vram_used_mib: int,
    exit_info_records: list[Mapping[str, object]] | tuple[Mapping[str, object], ...] | None = None,
) -> dict[str, object]:
    """Alias matching SDB-CVR-E1 contract symbol for adapting an ISO 29119 VR run."""
    return build_vr_dashboard_telemetry(
        build_id=build_id,
        layer_results=layer_results,
        refresh_hz=refresh_hz,
        p99_frame_ms=p99_frame_ms,
        rog_vram_used_mib=rog_vram_used_mib,
        exit_info_records=exit_info_records,
    )
