# SPDX-License-Identifier: MIT
"""Quest 3 (72/90/120 Hz) idempotent spatial-bake MCP checkpoint, circuit breaker, comfort firewall & ROG VRAM gate (#145 / AMX-CVR-E1).

Pure Python stdlib implementation enforcing:
- Idempotent JSON-only spatial-bake checkpointing (blocking pickle/msgpack/revival keys and duplicate keys).
- Bounded MCP spatial-bake circuit breaker (closed -> open -> half_open -> closed, with probe timeout).
- Quest 3 72/90/120 Hz exact ATW frame budgets, [0.45 m, 2.50 m] vergence, <= 1.5 deg disparity,
  <= 3.0 Hz WCAG 2.3.1 flash cap, prefers-reduced-motion compliance, locked world horizon,
  <= 4,740 MiB ROG shared VRAM ceiling, and <= 60.0s chunk deadline.
- Voxel Emerald (#3C8527 CTA / #FFFFFF on-text, #4ADE32 beacon on #0F172A, never #4ADE32 text on #3C8527).
"""

from __future__ import annotations

from dataclasses import dataclass, field
import json
import math
import re
import unicodedata
from typing import Any

try:
    from .vr_spatial_design_md_compiler import _FORBIDDEN_RGB_TUPLES
except ImportError:
    from vr_spatial_design_md_compiler import _FORBIDDEN_RGB_TUPLES  # type: ignore[no-redef]

VOXEL_EMERALD_DARK = "#3C8527"
VOXEL_EMERALD_LIGHT = "#4ADE32"
VOXEL_EMERALD_CTA_TEXT = "#FFFFFF"
VOXEL_EMERALD_DARK_CANVAS = "#0F172A"

MAX_ROG_VRAM_MIB = 4740
MAX_BAKE_CHUNK_DEADLINE_S = 60.0
MIN_VERGENCE_M = 0.45
MAX_VERGENCE_M = 2.50
MAX_DISPARITY_DEG = 1.5
MAX_FLASH_HZ = 3.0
ALLOWED_REFRESH_HZ = frozenset({72, 90, 120})

_HEX_6_RE = re.compile(r"\A#([0-9A-Fa-f]{6})\Z")
_REVIVAL_KEYS = frozenset(
    {
        "__class__",
        "__reduce__",
        "__reduce_ex__",
        "__getstate__",
        "__setstate__",
        "__proto__",
        "$type",
        "lc",
        "py/object",
        "py/reduce",
        "py/newobj",
    }
)
_CHECKPOINT_SCHEMA = "chaosvr.spatial_bake_checkpoint.v1"
_CHECKPOINT_TOP_KEYS = frozenset({"schema", "completed_chunks"})


def _require_finite_float(value: object, name: str) -> float:
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        raise ValueError(f"{name} must be a finite number, got {value!r}")
    fval = float(value)
    if not math.isfinite(fval):
        raise ValueError(f"{name} must be a finite number, got {value!r}")
    return fval


def _require_int(value: object, name: str) -> int:
    if isinstance(value, bool) or not isinstance(value, int):
        raise ValueError(f"{name} must be an integer, got {value!r}")
    return value


def _validate_chunk_token(value: str, name: str) -> str:
    if not isinstance(value, str) or not value or value != value.strip():
        raise ValueError(f"{name} must be a non-empty trimmed string")
    if any(unicodedata.category(ch) in {"Cc", "Cf"} for ch in value):
        raise ValueError(f"{name} must not contain control or format/bidi characters")
    if value in _REVIVAL_KEYS:
        raise ValueError(f"{name} must not use forbidden serialization revival key")
    if name == "chunk_id" and (value == "." or ".." in value or "/" in value or "\\" in value):
        raise ValueError("chunk_id must not contain path traversal segments")
    return value


def _hex_to_rgb(hex_color: str) -> tuple[int, int, int] | None:
    if not isinstance(hex_color, str):
        return None
    if any(ord(ch) < 32 or ord(ch) == 127 for ch in hex_color):
        return None
    match = _HEX_6_RE.fullmatch(hex_color.strip(" "))
    if not match:
        return None
    raw = match.group(1)
    return (int(raw[0:2], 16), int(raw[2:4], 16), int(raw[4:6], 16))


def _strict_json_object_pairs_hook(pairs: list[tuple[str, Any]]) -> dict[str, Any]:
    obj: dict[str, Any] = {}
    for key, val in pairs:
        if key in _REVIVAL_KEYS:
            raise ValueError(f"checkpoint payload contains forbidden serialization revival key: {key!r}")
        if key in obj:
            raise ValueError(f"checkpoint payload contains duplicate JSON key: {key!r}")
        obj[key] = val
    return obj


def _reject_json_constant(token: str) -> Any:
    raise ValueError(f"checkpoint payload contains non-standard JSON constant: {token!r}")


@dataclass
class SpatialBakeCheckpoint:
    """Idempotent JSON-only checkpoint ledger skipping unchanged chunks on resume."""

    completed_chunks: dict[str, str] = field(default_factory=dict)

    def __post_init__(self) -> None:
        if not isinstance(self.completed_chunks, dict):
            raise ValueError("completed_chunks must be a dict")
        validated: dict[str, str] = {}
        for cid, digest in self.completed_chunks.items():
            validated[_validate_chunk_token(cid, "chunk_id")] = _validate_chunk_token(
                digest, "recipe_sha256"
            )
        self.completed_chunks = validated

    def should_bake(self, chunk_id: str, recipe_sha256: str) -> bool:
        cid = _validate_chunk_token(chunk_id, "chunk_id")
        digest = _validate_chunk_token(recipe_sha256, "recipe_sha256")
        return self.completed_chunks.get(cid) != digest

    def mark_baked(self, chunk_id: str, recipe_sha256: str) -> None:
        cid = _validate_chunk_token(chunk_id, "chunk_id")
        digest = _validate_chunk_token(recipe_sha256, "recipe_sha256")
        self.completed_chunks[cid] = digest

    def to_json(self) -> str:
        payload = {
            "schema": _CHECKPOINT_SCHEMA,
            "completed_chunks": dict(sorted(self.completed_chunks.items())),
        }
        return json.dumps(payload, sort_keys=True, separators=(",", ":"), allow_nan=False)

    @classmethod
    def from_json(cls, payload: str) -> SpatialBakeCheckpoint:
        if not isinstance(payload, str):
            raise ValueError("checkpoint payload must be a JSON string")
        raw = json.loads(
            payload,
            object_pairs_hook=_strict_json_object_pairs_hook,
            parse_constant=_reject_json_constant,
        )
        if not isinstance(raw, dict):
            raise ValueError("checkpoint payload must decode to a JSON object")
        if set(raw.keys()) != _CHECKPOINT_TOP_KEYS:
            raise ValueError("checkpoint payload must contain only schema and completed_chunks keys")
        if raw.get("schema") != _CHECKPOINT_SCHEMA:
            raise ValueError(f"unsupported checkpoint schema: {raw.get('schema')!r}")
        chunks = raw.get("completed_chunks")
        if not isinstance(chunks, dict):
            raise ValueError("completed_chunks must be a JSON object")
        return cls(completed_chunks=chunks)


@dataclass
class SpatialBakeCircuitBreaker:
    """Bounded circuit breaker protecting MCP spatial-bake workers from cascading retries."""

    failure_threshold: int = 3
    cooldown_s: float = 30.0
    probe_timeout_s: float = MAX_BAKE_CHUNK_DEADLINE_S
    _consecutive_failures: int = field(default=0, init=False, repr=False)
    _opened_at_s: float | None = field(default=None, init=False, repr=False)
    _probe_started_at_s: float | None = field(default=None, init=False, repr=False)
    _probe_generation: int = field(default=0, init=False, repr=False)
    _active_probe_gen: int | None = field(default=None, init=False, repr=False)

    def __post_init__(self) -> None:
        self.failure_threshold = _require_int(self.failure_threshold, "failure_threshold")
        if self.failure_threshold < 1:
            raise ValueError("failure_threshold must be >= 1")
        self.cooldown_s = _require_finite_float(self.cooldown_s, "cooldown_s")
        if self.cooldown_s <= 0.0:
            raise ValueError("cooldown_s must be > 0")
        self.probe_timeout_s = _require_finite_float(self.probe_timeout_s, "probe_timeout_s")
        if self.probe_timeout_s <= 0.0:
            raise ValueError("probe_timeout_s must be > 0")

    @property
    def active_probe_token(self) -> int | None:
        return self._active_probe_gen

    def state(self, now_s: float) -> str:
        now = _require_finite_float(now_s, "now_s")
        if self._opened_at_s is None:
            return "closed"
        if (now - self._opened_at_s) >= self.cooldown_s:
            return "half_open"
        return "open"

    def allow_request(self, now_s: float) -> bool:
        now = _require_finite_float(now_s, "now_s")
        current = self.state(now)
        if current == "closed":
            return True
        if current == "half_open":
            if (
                self._probe_started_at_s is None
                or (now - self._probe_started_at_s) >= self.probe_timeout_s
            ):
                self._probe_generation += 1
                self._active_probe_gen = self._probe_generation
                self._probe_started_at_s = now
                return True
        return False

    def record_success(
        self,
        *,
        now_s: float | None = None,
        probe_token: int | None = None,
    ) -> bool:
        """Close breaker when closed or on current unexpired half_open probe; ignore late/superseded probes."""
        if self._opened_at_s is not None:
            if self._probe_started_at_s is None:
                return False
            if probe_token is not None and probe_token != self._active_probe_gen:
                return False
            if now_s is not None:
                now = _require_finite_float(now_s, "now_s")
                if now < self._probe_started_at_s or (now - self._probe_started_at_s) >= self.probe_timeout_s:
                    return False
        self._consecutive_failures = 0
        self._opened_at_s = None
        self._probe_started_at_s = None
        self._active_probe_gen = None
        return True

    def record_failure(self, now_s: float, *, probe_token: int | None = None) -> str:
        now = _require_finite_float(now_s, "now_s")
        if self._probe_started_at_s is not None:
            if probe_token is not None and probe_token != self._active_probe_gen:
                return self.state(now)
            probe_started = self._probe_started_at_s
            self._probe_started_at_s = None
            self._active_probe_gen = None
            self._opened_at_s = max(
                t for t in (self._opened_at_s, probe_started, now) if t is not None
            )
            self._consecutive_failures = max(self._consecutive_failures + 1, self.failure_threshold)
            return "open"
        if self._opened_at_s is not None and (now - self._opened_at_s) < self.cooldown_s:
            return "open"
        self._consecutive_failures += 1
        if self._consecutive_failures >= self.failure_threshold:
            self._opened_at_s = max(self._opened_at_s, now) if self._opened_at_s is not None else now
            return "open"
        return "closed"


def evaluate_quest3_comfort(
    *,
    refresh_hz: int,
    frame_time_ms: float,
    vergence_m: float,
    disparity_deg: float,
    flash_hz: float,
    world_horizon_locked: bool,
    rog_vram_mib: int,
    chunk_deadline_s: float,
    prefers_reduced_motion: bool = False,
) -> list[str]:
    """Enforce Quest 3 72/90/120 Hz, vergence/disparity/WCAG 2.3.1, horizon, VRAM ceiling, and reduced motion."""
    hz = _require_int(refresh_hz, "refresh_hz")
    frame_ms = _require_finite_float(frame_time_ms, "frame_time_ms")
    vergence = _require_finite_float(vergence_m, "vergence_m")
    disparity = _require_finite_float(disparity_deg, "disparity_deg")
    flash = _require_finite_float(flash_hz, "flash_hz")
    if not isinstance(world_horizon_locked, bool):
        raise ValueError("world_horizon_locked must be a boolean")
    if not isinstance(prefers_reduced_motion, bool):
        raise ValueError("prefers_reduced_motion must be a boolean")
    vram = _require_int(rog_vram_mib, "rog_vram_mib")
    deadline = _require_finite_float(chunk_deadline_s, "chunk_deadline_s")

    violations: list[str] = []
    if hz not in ALLOWED_REFRESH_HZ:
        violations.append("UNSUPPORTED_REFRESH_HZ")
        if frame_ms < 0.0:
            violations.append("FRAME_BUDGET_EXCEEDED")
    else:
        budget_ms = 1000.0 / hz
        if frame_ms < 0.0 or frame_ms > budget_ms:
            violations.append("FRAME_BUDGET_EXCEEDED")
    if not (MIN_VERGENCE_M <= vergence <= MAX_VERGENCE_M):
        violations.append("VERGENCE_OUT_OF_RANGE")
    if disparity < 0.0 or disparity > MAX_DISPARITY_DEG:
        violations.append("DISPARITY_EXCEEDED")
    if flash < 0.0 or flash > MAX_FLASH_HZ:
        violations.append("WCAG_231_FLASH_VIOLATION")
    if prefers_reduced_motion and flash > 0.0:
        violations.append("REDUCED_MOTION_FLASH_VIOLATION")
    if not world_horizon_locked:
        violations.append("HORIZON_UNLOCKED")
    if vram < 0 or vram > MAX_ROG_VRAM_MIB:
        violations.append("ROG_VRAM_CEILING_EXCEEDED")
    if deadline <= 0.0 or deadline > MAX_BAKE_CHUNK_DEADLINE_S:
        violations.append("BAKE_CHUNK_DEADLINE_EXCEEDED")
    return violations


def validate_voxel_emerald_palette(
    primary_hex: str,
    accent_hex: str,
    *,
    cta_text_hex: str = VOXEL_EMERALD_CTA_TEXT,
    canvas_hex: str = VOXEL_EMERALD_DARK_CANVAS,
) -> bool:
    """Lock Voxel Emerald (#3C8527 CTA / #FFFFFF on-text + #4ADE32 beacon on #0F172A) and reject forbidden hexes."""
    for candidate in (primary_hex, accent_hex, cta_text_hex, canvas_hex):
        rgb = _hex_to_rgb(candidate)
        if rgb is None or rgb in _FORBIDDEN_RGB_TUPLES:
            return False
    p = primary_hex.strip(" ").upper()
    a = accent_hex.strip(" ").upper()
    t = cta_text_hex.strip(" ").upper()
    c = canvas_hex.strip(" ").upper()
    return (
        p == VOXEL_EMERALD_DARK
        and a == VOXEL_EMERALD_LIGHT
        and t == VOXEL_EMERALD_CTA_TEXT
        and c == VOXEL_EMERALD_DARK_CANVAS
    )


def build_caliber_async_action_contract(*, prefers_reduced_motion: bool = False) -> dict[str, Any]:
    """Return CaliberAsyncAction zero-deformation invariants for Quest 3 spatial HUD controls."""
    if not isinstance(prefers_reduced_motion, bool):
        raise ValueError("prefers_reduced_motion must be a boolean")
    return {
        "phases": ("idle", "loading", "success", "error"),
        "prefers_reduced_motion": prefers_reduced_motion,
        "no_parent_container_scale": True,
        "pre_reserved_max_phase_sizer": True,
        "press_scale": 1.0 if prefers_reduced_motion else 0.97,
        "min_enter_scale": 1.0 if prefers_reduced_motion else 0.92,
        "optical_swap_ms": 0 if prefers_reduced_motion else 180,
        "confirm_pulse_ms": 0 if prefers_reduced_motion else 220,
    }
