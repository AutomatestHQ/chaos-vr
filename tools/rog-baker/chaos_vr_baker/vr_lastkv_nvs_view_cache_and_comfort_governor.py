# SPDX-License-Identifier: MIT
"""Clean-room 1-layer NVS multi-view cache budgeter & Quest 3 comfort governor for Chaos VR (LKV-CVR-E1).

Re-implements 24L->1L shared view-cache sizing and non-advancing write_tail_view target-pose rendering
in pure stdlib while blocking DL3DV-10K, unfiltered Objaverse NC/SA, and ImageNet VGG19 supervision.
"""
from __future__ import annotations

import math
import re
import unicodedata
from typing import Any

ROG_VRAM_LIMIT_MIB = 4740
ALLOWED_SUPERVISION = frozenset({"l1_ssim_edge", "charbonnier_fft"})
BLOCKED_SOURCES = ("dl3dv", "objaverse_unfiltered", "imagenet_vgg19", "vgg19")
_BLOCKED_NORMALIZED_TOKENS = ("dl3dv", "objaverse", "imagenetvgg19", "vgg19")
VALID_QUEST3_HZ = frozenset({72, 90, 120})
_NON_ALNUM_RE = re.compile(r"[^a-z0-9]+")


def _is_strict_int(value: object) -> bool:
    return isinstance(value, int) and not isinstance(value, bool)


def _is_finite_real(value: object) -> bool:
    return isinstance(value, (int, float)) and not isinstance(value, bool) and math.isfinite(float(value))


def _normalize_provenance_token(raw: str) -> str:
    decomposed = unicodedata.normalize("NFKD", raw)
    stripped = "".join(ch for ch in decomposed if unicodedata.combining(ch) == 0)
    return _NON_ALNUM_RE.sub("", stripped.lower())


def plan_vr_nvs_view_cache(
    *,
    context_views: int,
    target_preview_views: int,
    resolution_px: int = 512,
    patch_size: int = 8,
    num_layers: int = 24,
    donor_layers: int = 1,
    hidden_dim: int = 768,
    weights_mib: float = 370.0,
    supervision_loss: str = "l1_ssim_edge",
    dataset_source: str = "first_party_pbr_captures",
    quest3_hz: int = 90,
    vergence_m: float = 1.25,
    disparity_deg: float = 0.85,
    pulse_hz: float = 1.5,
    coppa_egress_bytes: int = 0,
    synchronous_headset_nvs: bool = False,
) -> dict[str, Any]:
    """Size 24L->1L NVS view cache on rog (<= 4,740 MiB) and enforce Quest 3 comfort & SPDX rules."""
    if (
        not _is_strict_int(context_views)
        or not _is_strict_int(target_preview_views)
        or not _is_strict_int(resolution_px)
        or not _is_strict_int(patch_size)
        or context_views <= 0
        or target_preview_views < 0
        or resolution_px <= 0
        or patch_size <= 0
        or resolution_px < patch_size
    ):
        raise ValueError("View counts and geometry must be positive integers with resolution_px >= patch_size")
    if (
        not _is_strict_int(num_layers)
        or not _is_strict_int(donor_layers)
        or not _is_strict_int(hidden_dim)
        or num_layers <= 0
        or donor_layers <= 0
        or donor_layers > num_layers
        or hidden_dim <= 0
    ):
        raise ValueError("Layer counts and hidden_dim must be positive integers with donor_layers <= num_layers")
    if not _is_finite_real(weights_mib) or float(weights_mib) < 0.0:
        raise ValueError("weights_mib must be a non-negative finite real number")

    reasons: list[str] = []

    if not isinstance(supervision_loss, str) or not supervision_loss.strip():
        reasons.append(f"TAINTED_PERCEPTUAL_LOSS:{supervision_loss}")
    else:
        low_sup = supervision_loss.strip().lower()
        norm_sup = _normalize_provenance_token(supervision_loss)
        if (
            low_sup not in ALLOWED_SUPERVISION
            or any(b in low_sup for b in BLOCKED_SOURCES)
            or any(b in norm_sup for b in _BLOCKED_NORMALIZED_TOKENS)
        ):
            reasons.append(f"TAINTED_PERCEPTUAL_LOSS:{supervision_loss}")

    if not isinstance(dataset_source, str) or not dataset_source.strip():
        reasons.append(f"TAINTED_NVS_DATASET:{dataset_source}")
    else:
        low_ds = dataset_source.strip().lower()
        norm_ds = _normalize_provenance_token(dataset_source)
        if any(b in low_ds for b in BLOCKED_SOURCES) or any(b in norm_ds for b in _BLOCKED_NORMALIZED_TOKENS):
            reasons.append(f"TAINTED_NVS_DATASET:{dataset_source}")

    if not isinstance(synchronous_headset_nvs, bool) or synchronous_headset_nvs:
        reasons.append("SYNCHRONOUS_HEADSET_NVS_FORBIDDEN")

    tokens_per_view = (resolution_px // patch_size) ** 2
    # BF16 K+V = 4 bytes * hidden_dim per token per layer
    bytes_per_view_layer = tokens_per_view * hidden_dim * 4
    full_24l_mib = (context_views * num_layers * bytes_per_view_layer) / (1024.0 * 1024.0)
    # Context views stored in 1 donor layer; transient tail preview overwritten in place (0 when no preview)
    shared_1l_mib = ((context_views + min(1, target_preview_views)) * donor_layers * bytes_per_view_layer) / (
        1024.0 * 1024.0
    )
    total_rog_mib_exact = float(weights_mib) + shared_1l_mib + 380.0
    total_rog_mib = round(total_rog_mib_exact, 2)
    if total_rog_mib_exact > ROG_VRAM_LIMIT_MIB:
        reasons.append(f"ROG_VRAM_EXCEEDED:{total_rog_mib}>{ROG_VRAM_LIMIT_MIB}")

    if not _is_strict_int(quest3_hz) or quest3_hz not in VALID_QUEST3_HZ:
        reasons.append(f"INVALID_QUEST3_REFRESH_HZ:{quest3_hz}")
    if not _is_finite_real(vergence_m) or not (0.45 <= float(vergence_m) <= 2.50):
        reasons.append("VERGENCE_OUTSIDE_COMFORT_ZONE")
    if not _is_finite_real(disparity_deg) or float(disparity_deg) < 0.0 or float(disparity_deg) > 1.50:
        reasons.append("BINOCULAR_DISPARITY_EXCEEDED")
    if not _is_finite_real(pulse_hz) or float(pulse_hz) < 0.0 or float(pulse_hz) > 3.00:
        reasons.append("WCAG_231_PULSE_HZ_EXCEEDED")
    if not _is_strict_int(coppa_egress_bytes) or coppa_egress_bytes != 0:
        reasons.append("COPPA_ZERO_EGRESS_VIOLATION")

    return {
        "ok": len(reasons) == 0,
        "reasons": reasons,
        "full_24l_kv_mib": round(full_24l_mib, 2),
        "shared_1l_kv_mib": round(shared_1l_mib, 2),
        "compression_ratio": round(full_24l_mib / shared_1l_mib, 2) if shared_1l_mib else 1.0,
        "total_rog_vram_mib": total_rog_mib,
        "committed_context_views_after_preview": context_views,
        "hud_tokens": ("#3C8527", "#4ADE32"),
    }
