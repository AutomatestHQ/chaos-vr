#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Reference math & CI acceptance verifier for Chaos VR Wave CMC Real-Time Cinema Media Core."""

from __future__ import annotations

import math
from dataclasses import dataclass

MAX_STEREO_DISPARITY_DEG = 1.5
MAX_WCAG_FLASH_HZ = 3.0
MAX_PCVR_VRAM_MIB = 4_740
MAX_DIRECT_LAUNCH_MS = 400.0
MAX_FORMAT_PROBE_MS = 50.0
MAX_TRUE_PEAK_DBTP = -1.0


@dataclass(frozen=True)
class OuStereoFrameAudit:
    width: int
    height: int
    hfov_deg: float
    divergence_uv: float
    convergence_z0: float
    flash_hz: float
    seam_clamp_texels: float = 1.5


def compute_max_angular_disparity_deg(divergence_uv: float, hfov_deg: float = 96.0) -> float:
    if not math.isfinite(hfov_deg) or not math.isfinite(divergence_uv) or hfov_deg <= 0.0 or divergence_uv < 0.0:
        raise ValueError("hfov_deg must be finite > 0 and divergence_uv finite >= 0")
    return divergence_uv * hfov_deg


def clamp_divergence_for_w8_comfort(requested_uv: float, hfov_deg: float = 96.0) -> float:
    if not math.isfinite(requested_uv) or not math.isfinite(hfov_deg) or hfov_deg <= 0.0:
        raise ValueError("requested_uv and hfov_deg must be finite and hfov_deg > 0")
    max_uv = MAX_STEREO_DISPARITY_DEG / hfov_deg
    return max(0.0, min(requested_uv, max_uv))


def push_pull_disocclusion_fill(bg_left: float, bg_right: float, fg_mask: float) -> float:
    """Extrapolates background luma across disoccluded silhouette gaps without foreground rubber-sheeting."""
    if not (math.isfinite(bg_left) and math.isfinite(bg_right) and math.isfinite(fg_mask)):
        raise ValueError("push_pull_disocclusion_fill inputs must be finite")
    w_l = 1.0 - min(1.0, max(0.0, fg_mask))
    w_r = 1.0
    return (bg_left * w_l + bg_right * w_r) / max(1e-6, w_l + w_r)


def simulate_cinema_upmix_71(left: float, right: float) -> tuple[float, ...]:
    """Deterministic single-sample 2.0 -> 7.1 energy-steered cinema dialogue + surround split."""
    if not (math.isfinite(left) and math.isfinite(right)):
        raise ValueError("left and right samples must be finite")
    mid = 0.5 * (left + right)
    side = 0.5 * (left - right)
    energy = left * left + right * right + 1e-9
    corr = min(1.0, max(0.0, (2.0 * mid * mid) / energy))
    fc = mid * (0.55 + 0.35 * corr)
    resid = 1.0 - 0.45 * corr
    fl = left * resid
    fr = right * resid
    lfe = mid * 0.25
    sl = side * 0.62 * (1.0 - 0.35 * corr)
    sr = -side * 0.58 * (1.0 - 0.35 * corr)
    sbl = side * 0.45 * (1.0 - 0.45 * corr)
    sbr = -side * 0.45 * (1.0 - 0.45 * corr)
    return (fl, fr, fc, lfe, sl, sr, sbl, sbr)


def validate_cinema_media_pipeline(
    *,
    uri_filename: str,
    mime_type: str,
    width: int,
    height: int,
    audio_channels: int,
    requested_divergence_uv: float,
    hfov_deg: float = 96.0,
    flash_hz: float = 1.8,
    direct_launch_ms: float = 240.0,
    format_probe_ms: float = 16.0,
    true_peak_dbtp: float = -1.2,
    vram_mib: int = 0,
) -> dict[str, object]:
    errors: list[str] = []
    exts = (".mkv", ".mp4", ".webm", ".avi", ".mov", ".m4v", ".ts")
    lower_name = uri_filename.split("?", 1)[0].split("#", 1)[0].lower()
    lower_mime = mime_type.lower()
    if not (
        lower_mime.startswith("video/")
        or lower_mime == "application/x-matroska"
        or (lower_mime == "application/octet-stream" and lower_name.endswith(exts))
    ):
        errors.append("intent_filter_rejected")
    if width <= 0 or height <= 0 or (width % 2) != 0 or (height % 4) != 0:
        errors.append("ou_output_requires_mod2_width_mod4_height")
    if not math.isfinite(requested_divergence_uv) or requested_divergence_uv < 0.0 or not math.isfinite(hfov_deg) or hfov_deg <= 0.0:
        errors.append("invalid_divergence_or_fov")
        clamped_uv = 0.0
        ang_deg = 0.0
    else:
        clamped_uv = clamp_divergence_for_w8_comfort(requested_divergence_uv, hfov_deg)
        ang_deg = compute_max_angular_disparity_deg(clamped_uv, hfov_deg)
        if ang_deg > MAX_STEREO_DISPARITY_DEG + 1e-6:
            errors.append("disparity_clamp_failed")
    if not math.isfinite(flash_hz) or flash_hz < 0.0 or flash_hz > MAX_WCAG_FLASH_HZ:
        errors.append("wcag_flash_exceeded")
    if not math.isfinite(direct_launch_ms) or direct_launch_ms < 0.0 or direct_launch_ms > MAX_DIRECT_LAUNCH_MS:
        errors.append("direct_launch_budget_exceeded")
    if not math.isfinite(format_probe_ms) or format_probe_ms < 0.0 or format_probe_ms > MAX_FORMAT_PROBE_MS:
        errors.append("format_probe_budget_exceeded")
    if not math.isfinite(true_peak_dbtp) or true_peak_dbtp > MAX_TRUE_PEAK_DBTP:
        errors.append("true_peak_exceeded")
    if vram_mib < 0 or vram_mib > MAX_PCVR_VRAM_MIB:
        errors.append("pcvr_vram_exceeded")
    ok = not errors
    return {
        "ok": ok,
        "errors": errors,
        "clamped_divergence_uv": round(clamped_uv, 6),
        "max_disparity_deg": round(ang_deg, 4),
        "surround_engine": "TRUE_HRTF_71" if audio_channels >= 6 else "SIMULATED_CINEMA_UPMIX_71",
        "direct_cinema_inserted": ok,
    }
