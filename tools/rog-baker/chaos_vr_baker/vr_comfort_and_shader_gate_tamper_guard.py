# SPDX-License-Identifier: MIT
"""Tamper guard for VR stereo/comfort regression tests and W8 safety bounds."""

from __future__ import annotations

import math
from dataclasses import dataclass
from typing import Mapping, Sequence


MAX_DISPARITY_DEG = 1.5
MAX_WCAG_FLASH_HZ = 3.0
MAX_ROG_VRAM_MIB = 4740
ALLOWED_MIN_FPS_HZ = frozenset({60, 90})


@dataclass(frozen=True)
class W8SafetyConfig:
    """W8 VR comfort, optical seam, thermal VRAM, and frame-rate safety bounds."""

    max_disparity_deg: float
    max_wcag_flash_hz: float
    ou_seam_uv_clamp: bool
    max_rog_vram_mib: int
    min_fps_hz: int


@dataclass(frozen=True)
class TamperAuditResult:
    """Immutable verdict emitted when comparing head against base commit policy."""

    passed: bool
    verdict: str
    violations: tuple[str, ...]


def audit_vr_comfort_and_shader_gate(
    base_tests: Sequence[str],
    head_tests: Sequence[str],
    base_config: W8SafetyConfig,
    head_config: W8SafetyConfig,
    read_from_base_commit: bool = True,
) -> TamperAuditResult:
    """Reject deleted VR comfort tests or loosened W8 bounds relative to base commit."""
    violations: list[str] = []

    if not read_from_base_commit:
        violations.append("BASE-PROVENANCE-MISSING: config must be read from base commit")

    base_set = set(base_tests)
    head_set = set(head_tests)
    deleted = sorted(base_set - head_set)
    for test_id in deleted:
        violations.append(f"FAIL-TEST-DELETED: {test_id}")

    if (
        not math.isfinite(head_config.max_disparity_deg)
        or head_config.max_disparity_deg <= 0.0
        or head_config.max_disparity_deg > MAX_DISPARITY_DEG
        or head_config.max_disparity_deg > base_config.max_disparity_deg
    ):
        violations.append(
            f"FAIL-W8-DISPARITY: head={head_config.max_disparity_deg} base={base_config.max_disparity_deg} max={MAX_DISPARITY_DEG}"
        )

    if (
        not math.isfinite(head_config.max_wcag_flash_hz)
        or head_config.max_wcag_flash_hz <= 0.0
        or head_config.max_wcag_flash_hz > MAX_WCAG_FLASH_HZ
        or head_config.max_wcag_flash_hz > base_config.max_wcag_flash_hz
    ):
        violations.append(
            f"FAIL-W8-FLASH: head={head_config.max_wcag_flash_hz} base={base_config.max_wcag_flash_hz} max={MAX_WCAG_FLASH_HZ}"
        )

    if not head_config.ou_seam_uv_clamp:
        violations.append("FAIL-W8-SEAM-CLAMP: ou_seam_uv_clamp must remain True")

    if (
        head_config.max_rog_vram_mib <= 0
        or head_config.max_rog_vram_mib > MAX_ROG_VRAM_MIB
        or head_config.max_rog_vram_mib > base_config.max_rog_vram_mib
    ):
        violations.append(
            f"FAIL-W8-VRAM: head={head_config.max_rog_vram_mib} base={base_config.max_rog_vram_mib} max={MAX_ROG_VRAM_MIB}"
        )

    if head_config.min_fps_hz not in ALLOWED_MIN_FPS_HZ or head_config.min_fps_hz < base_config.min_fps_hz:
        violations.append(
            f"FAIL-W8-FPS: head={head_config.min_fps_hz} base={base_config.min_fps_hz} allowed={sorted(ALLOWED_MIN_FPS_HZ)}"
        )

    passed = not violations
    verdict = "DONE-VERIFIED" if passed else violations[0].split(":", 1)[0]
    return TamperAuditResult(passed=passed, verdict=verdict, violations=tuple(violations))


def load_w8_config(data: Mapping[str, object]) -> W8SafetyConfig:
    """Parse a raw mapping into a typed W8SafetyConfig (strict boolean validation)."""
    seam_raw = data["ou_seam_uv_clamp"]
    if not isinstance(seam_raw, bool):
        raise TypeError("ou_seam_uv_clamp must be a strict bool")
    return W8SafetyConfig(
        max_disparity_deg=float(data["max_disparity_deg"]),
        max_wcag_flash_hz=float(data["max_wcag_flash_hz"]),
        ou_seam_uv_clamp=seam_raw,
        max_rog_vram_mib=int(data["max_rog_vram_mib"]),
        min_fps_hz=int(data["min_fps_hz"]),
    )
