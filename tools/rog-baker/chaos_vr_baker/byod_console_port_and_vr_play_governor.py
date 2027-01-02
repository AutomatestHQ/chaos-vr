# SPDX-License-Identifier: MIT
"""Dual-Path PlayStation VR Mode governor, BYOD serial/CRC verifier & comfort invariants (CSK-CVR-E1)."""
from __future__ import annotations

import math
import re
import unicodedata
from dataclasses import dataclass
from typing import Any, Mapping, Sequence

try:
    from ._cvr4_hardening import assert_spdx_permissive, deaccent_lower, has_control_chars
except ImportError:
    from _cvr4_hardening import (  # type: ignore[no-redef]
        assert_spdx_permissive,
        deaccent_lower,
        has_control_chars,
    )

MAX_ROG_VRAM_MIB = 4740
ALLOWED_REFRESH_HZ = frozenset({72, 90, 120})
MIN_VERGENCE_DEPTH_M = 0.45
MAX_VERGENCE_DEPTH_M = 2.50
REQUIRED_HUD_FOCAL_M = 1.75
MAX_BINOCULAR_DISPARITY_DEG = 1.45
MAX_FLASH_HZ = 3.0
MAX_SPL_DBA = 82.0
MAX_TRUE_PEAK_DBTP = -1.0
REQUIRED_REDUCED_MOTION_MS = 0.0

VOXEL_EMERALD_PALETTE = {
    "primary": "#3C8527",
    "highlight": "#4ADE32",
    "surface_dark": "#0F172A",
    "border": "#64748B",
    "calm_canvas": "#FFFFFF",
}
FORBIDDEN_LEGACY_BLUE = "#" + "005596"

SERIAL_RE = re.compile(
    r"\A(?:SLUS|SCUS|SLES|SCES|SLPS)[-_][0-9]{3}\.[0-9]{2}\Z|\A(?:SLUS|SCUS|SLES|SCES|SLPS)[-_][0-9]{5}\Z"
)
CRC32_HEX_RE = re.compile(r"\A[0-9A-Fa-f]{8}\Z")

BANNED_ASSET_EXTS = frozenset({
    ".iso", ".elf", ".irx", ".chd", ".cso", ".zso", ".bios", ".bin", ".rom", ".tm2", ".vag", ".afs",
})

VALID_MODES = frozenset({
    "BYOD_STATIC_RECOMP_ROG_RELAY",
    "BYOD_STATIC_RECOMP_ANDROID_VD",
})


def _is_strict_int(value: object) -> bool:
    return isinstance(value, int) and not isinstance(value, bool)


def _is_finite_real(value: object) -> bool:
    return isinstance(value, (int, float)) and not isinstance(value, bool) and math.isfinite(float(value))


@dataclass(frozen=True)
class VrGovernorResult:
    ok: bool
    mode: str
    atw_required: bool
    violations: tuple[str, ...] = ()


def verify_byod_serial_and_dual_crc(serial: str, crc32_std: str, crc_pnach: str) -> tuple[bool, tuple[str, ...]]:
    """Verify PlayStation disc serial (SLUS/SCUS/SLES/SCES/SLPS) and dual CRC-32 hashes."""
    violations: list[str] = []
    if not isinstance(serial, str) or not SERIAL_RE.match(serial.upper()):
        violations.append(f"invalid PlayStation serial: {serial}")
    if not isinstance(crc32_std, str) or not CRC32_HEX_RE.match(crc32_std):
        violations.append(f"invalid crc32_std hex8: {crc32_std}")
    if not isinstance(crc_pnach, str) or not CRC32_HEX_RE.match(crc_pnach):
        violations.append(f"invalid crc_pnach hex8: {crc_pnach}")
    return (not violations, tuple(violations))


def check_process_isolation_firewall(assets: Sequence[Mapping[str, Any]]) -> tuple[str, ...]:
    """Fail-closed zero-BIOS/ISO/ELF/IRX/CHD/CSO and copyleft SPDX firewall."""
    if isinstance(assets, (str, bytes, bytearray, Mapping)) or not isinstance(assets, Sequence):
        return ("invalid assets container: expected sequence of asset mappings",)

    violations: list[str] = []
    for idx, asset in enumerate(assets):
        if not isinstance(asset, Mapping):
            violations.append(f"invalid asset entry at index {idx}: expected mapping")
            continue
        raw_path = asset.get("path", "")
        raw_spdx = asset.get("spdx", "")
        if not isinstance(raw_path, str) or not raw_path.strip() or has_control_chars(raw_path):
            violations.append(f"invalid asset path at index {idx}")
            continue
        norm_path = unicodedata.normalize("NFKC", raw_path).strip()
        if not norm_path or has_control_chars(norm_path):
            violations.append(f"invalid asset path at index {idx}")
            continue
        if any(ch in norm_path for ch in (":", "?", "#")):
            violations.append(f"forbidden stream/query/fragment qualifier in asset path: {norm_path}")
            continue

        folded_path = deaccent_lower(norm_path).replace("\u3002", ".")
        trimmed_slashes = folded_path.lstrip("/\\")
        if not trimmed_slashes:
            violations.append(f"invalid asset path at index {idx}")
            continue
        raw_segments = re.split(r"[/\\]+", trimmed_slashes)
        clean_segments: list[str] = []
        path_invalid = False
        for seg in raw_segments:
            seg_stripped = seg.strip()
            if not seg_stripped or not seg_stripped.strip(". "):
                path_invalid = True
                break
            clean_segments.append(seg_stripped)
        if path_invalid or not clean_segments:
            violations.append(f"invalid asset path at index {idx}")
            continue

        banned_ext: str | None = None
        for seg in clean_segments:
            seg_clean = seg.rstrip(". ")
            parts = [p.strip() for p in seg_clean.split(".") if p.strip()]
            ext_tokens = parts if seg_clean.startswith(".") else parts[1:]
            for token in ext_tokens:
                ext = f".{token}"
                if ext in BANNED_ASSET_EXTS:
                    banned_ext = ext
                    break
            if banned_ext is not None:
                break
        if banned_ext is not None:
            violations.append(f"forbidden copyrighted/binary asset ({banned_ext}): {norm_path}")

        if not isinstance(raw_spdx, str) or not raw_spdx.strip():
            violations.append(f"missing or invalid spdx for asset: {norm_path}")
        else:
            try:
                assert_spdx_permissive(raw_spdx)
            except ValueError:
                violations.append(f"forbidden copyleft/unverified SPDX ({raw_spdx.strip()}): {norm_path}")
    return tuple(violations)


def evaluate_vr_play_governor(spec: Mapping[str, Any]) -> VrGovernorResult:
    """Validate dual-path PlayStation VR Mode runtime & Quest 3 / Cardoo comfort invariants."""
    if not isinstance(spec, Mapping):
        raise TypeError("spec must be a mapping")

    violations: list[str] = []
    raw_mode = spec.get("mode", "")
    mode = raw_mode if isinstance(raw_mode, str) else ""
    if mode not in VALID_MODES:
        violations.append(f"unsupported mode: {raw_mode}")

    serial_ok, serial_errs = verify_byod_serial_and_dual_crc(
        spec.get("serial", ""),  # type: ignore[arg-type]
        spec.get("crc32_std", ""),  # type: ignore[arg-type]
        spec.get("crc_pnach", ""),  # type: ignore[arg-type]
    )
    if not serial_ok:
        violations.extend(serial_errs)

    violations.extend(check_process_isolation_firewall(spec.get("assets", [])))

    raw_hz = spec.get("refresh_hz", 0)
    refresh_hz = raw_hz if _is_strict_int(raw_hz) else -1
    if refresh_hz not in ALLOWED_REFRESH_HZ:
        violations.append(f"refresh_hz {raw_hz} not in {sorted(ALLOWED_REFRESH_HZ)}")

    raw_guest_fps = spec.get("guest_cpu_gs_fps", 0.0)
    guest_fps_valid = _is_finite_real(raw_guest_fps) and float(raw_guest_fps) > 0.0
    guest_fps = float(raw_guest_fps) if guest_fps_valid else 0.0
    if not guest_fps_valid:
        violations.append(f"invalid guest_cpu_gs_fps: {raw_guest_fps}")

    raw_atw = spec.get("async_atw_frame_hold", False)
    if not isinstance(raw_atw, bool):
        violations.append("async_atw_frame_hold must be bool")
        async_atw = False
    else:
        async_atw = raw_atw
    atw_required = False

    if mode == "BYOD_STATIC_RECOMP_ROG_RELAY":
        raw_vram = spec.get("rog_vram_mib", 0)
        if not _is_strict_int(raw_vram) or raw_vram < 0:
            violations.append(f"invalid rog_vram_mib: {raw_vram}")
        elif raw_vram > MAX_ROG_VRAM_MIB:
            violations.append(f"rog_vram_mib {raw_vram} exceeds cap {MAX_ROG_VRAM_MIB}")
    elif mode == "BYOD_STATIC_RECOMP_ANDROID_VD":
        if refresh_hz > 0 and (not guest_fps_valid or guest_fps < refresh_hz):
            atw_required = True
            if not async_atw:
                violations.append(
                    f"ANDROID_VD requires async_atw_frame_hold=True when guest_fps ({guest_fps}) < refresh_hz ({refresh_hz})"
                )

    raw_vergence = spec.get("vergence_depth_m", 0.0)
    if not _is_finite_real(raw_vergence) or not (MIN_VERGENCE_DEPTH_M <= float(raw_vergence) <= MAX_VERGENCE_DEPTH_M):
        violations.append(f"vergence_depth_m {raw_vergence} outside [{MIN_VERGENCE_DEPTH_M}, {MAX_VERGENCE_DEPTH_M}]")

    raw_hud_focal = spec.get("hud_focal_m", 0.0)
    if not _is_finite_real(raw_hud_focal) or abs(float(raw_hud_focal) - REQUIRED_HUD_FOCAL_M) > 1e-6:
        violations.append(f"hud_focal_m {raw_hud_focal} != {REQUIRED_HUD_FOCAL_M}")

    raw_disparity = spec.get("binocular_disparity_deg", 99.0)
    if not _is_finite_real(raw_disparity) or float(raw_disparity) < 0.0 or float(raw_disparity) > MAX_BINOCULAR_DISPARITY_DEG:
        violations.append(f"binocular_disparity_deg {raw_disparity} > {MAX_BINOCULAR_DISPARITY_DEG}")

    raw_flash = spec.get("flash_hz", 99.0)
    if not _is_finite_real(raw_flash) or float(raw_flash) < 0.0 or float(raw_flash) > MAX_FLASH_HZ:
        violations.append(f"flash_hz {raw_flash} > {MAX_FLASH_HZ}")

    raw_spl = spec.get("spl_dba", 999.0)
    if not _is_finite_real(raw_spl) or float(raw_spl) < 0.0 or float(raw_spl) > MAX_SPL_DBA:
        violations.append(f"spl_dba {raw_spl} > {MAX_SPL_DBA}")

    raw_peak = spec.get("true_peak_dbtp", 0.0)
    if not _is_finite_real(raw_peak) or float(raw_peak) > MAX_TRUE_PEAK_DBTP:
        violations.append(f"true_peak_dbtp {raw_peak} > {MAX_TRUE_PEAK_DBTP}")

    raw_reduced_motion = spec.get("reduced_motion_snap_ms", 1.0)
    if not _is_finite_real(raw_reduced_motion) or abs(float(raw_reduced_motion) - REQUIRED_REDUCED_MOTION_MS) > 1e-9:
        violations.append(f"reduced_motion_snap_ms {raw_reduced_motion} != {REQUIRED_REDUCED_MOTION_MS}")

    raw_coppa = spec.get("coppa_egress_bytes", 0)
    if not _is_strict_int(raw_coppa) or raw_coppa != 0:
        violations.append(f"coppa_egress_bytes must be 0, got {raw_coppa}")

    raw_palette = spec.get("palette", list(VOXEL_EMERALD_PALETTE.values()))
    if isinstance(raw_palette, (str, bytes, bytearray, Mapping)) or not isinstance(raw_palette, Sequence):
        violations.append("palette must be a sequence of hex strings")
    else:
        norm_palette: list[str] = []
        for entry in raw_palette:
            if not isinstance(entry, str) or entry != entry.strip():
                violations.append(f"invalid palette token: {entry!r}")
                continue
            norm_palette.append(entry.upper())
        if FORBIDDEN_LEGACY_BLUE in norm_palette:
            violations.append("forbidden legacy blue hex detected in palette")
        for req in ("#3C8527", "#4ADE32", "#0F172A"):
            if req not in norm_palette:
                violations.append(f"missing required Voxel Emerald token: {req}")

    return VrGovernorResult(
        ok=not violations,
        mode=mode,
        atw_required=atw_required,
        violations=tuple(violations),
    )
