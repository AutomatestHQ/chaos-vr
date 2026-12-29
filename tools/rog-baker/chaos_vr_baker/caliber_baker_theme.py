# SPDX-License-Identifier: MIT
"""Caliber Design System v2.1 theme, motion laws, and 12-widget registry for ROG Baker Desktop GUI."""
from __future__ import annotations

import math
from dataclasses import dataclass

DESIGN_SYSTEM_VERSION = "2.1"
DATA_GEOMETRY = "caliber-v1"
PRODUCTION_TUNER_ENABLED = False

# Light surfaces (L0 -> L1 -> L2)
LIGHT_BG_L0 = "#FFFFFF"
LIGHT_SURFACE_L1 = "#F8FAFC"
LIGHT_SURFACE_L2 = "#E2E8F0"
LIGHT_TEXT_PRIMARY = "#0F172A"
LIGHT_TEXT_MUTED = "#475569"

# Dark surfaces (L0 -> L1 -> L2)
DARK_BG_L0 = "#0F172A"
DARK_SURFACE_L1 = "#162033"
DARK_SURFACE_L2 = "#1E293B"
DARK_HAIRLINE_SUBTLE = "#293548"
DARK_HAIRLINE = "#334155"
BORDER_INTERACTIVE = "#64748B"
DARK_TEXT_PRIMARY = "#FFFFFF"
DARK_TEXT_MUTED = "#CBD5E1"

# Brand crest & semantic accents
TITANIUM_RAIL = "#526378"
DEEP_NAVY_RAIL = "#00335C"
VOXEL_EMERALD_LIGHT = "#3C8527"
VOXEL_EMERALD_DARK = "#4ADE32"
GARNET_ERROR = "#C4162A"

# Layout, typography & UX floors
TEXT_ALIGN = "start"
BODY_FONT_WEIGHT = 400
DISPLAY_LINE_HEIGHT = 1.15
NUMERIC_FORMAT = "tabular-nums slashed-zero"
DESKTOP_MIN_HIT_TARGET_PX = 36
MAX_PRIMARY_CTAS_PER_SURFACE = 1
SYNC_FEEDBACK_MAX_MS = 100
TOTAL_SETTLE_MAX_MS = 400
RUBBER_BAND_COEFFICIENT = 0.55
SCRIM_ALPHA = 0.56

MOTION_AND_UX_LAWS: tuple[str, ...] = (
    "ConfirmPulse",
    "SharedElementMorph",
    "OpticalIconSwap",
    "RubberBandBoundary",
    "MaskedDirectionalReveal",
    "StagedFocusScrim",
    "FrequencyZeroGate",
    "FittsHitTargetGuard",
    "HicksProgressiveDisclosure",
    "DohertyFlowBudget",
)

COMPONENT_STATES: tuple[str, ...] = (
    "default",
    "hover",
    "focus_visible",
    "active",
    "disabled",
    "loading",
    "empty",
    "error",
)

COMPONENT_NAMES: tuple[str, ...] = (
    "CaliberSquircleBadge",
    "CaliberActionButton",
    "CaliberCalmPill",
    "CaliberCardSurface",
    "CaliberSharedModalSheet",
    "CaliberSegmentedSwitch",
    "CaliberStatusIndicator",
    "CaliberDisclosurePanel",
    "CaliberToastBanner",
    "CaliberSearchCommandBar",
    "CaliberMetricTile",
    "CaliberEmptyErrorState",
)

_PRIMARY_CTA_CAPABLE = frozenset({
    "CaliberActionButton",
    "CaliberCardSurface",
    "CaliberSharedModalSheet",
    "CaliberEmptyErrorState",
})
_TABULAR_METRICS = frozenset({"CaliberMetricTile"})
_HIGH_FREQ = frozenset({"CaliberMetricTile", "CaliberStatusIndicator"})


@dataclass(frozen=True)
class DesktopStateStyle:
    state: str
    container_hex: str
    border_hex: str
    content_hex: str
    alpha: float
    focus_ring_px: int
    motion_ms: int


@dataclass(frozen=True)
class DesktopWidgetSpec:
    name: str
    min_hit_target_px: int
    max_primary_ctas: int
    numeric_format: str
    accent_hex: str
    surface_l2_hex: str
    states: dict[str, DesktopStateStyle]


def concentric_outer_radius(inner_radius: float, padding: float) -> float:
    """Optical concentric corner rule: R_outer = R_inner + padding."""
    return max(0.0, float(inner_radius)) + max(0.0, float(padding))


def rubber_band_offset(distance: float, span: float, c: float = RUBBER_BAND_COEFFICIENT) -> float:
    """Compute overflow-safe d' = sign(d) * r / (1 + r / |d|), where r = c * span."""
    if not (math.isfinite(distance) and math.isfinite(span) and math.isfinite(c)):
        return 0.0
    if span <= 0.0 or c <= 0.0 or distance == 0.0:
        return 0.0
    mag = abs(distance)
    r = c * span
    if r <= 0.0 or not math.isfinite(r) or mag <= 0.0:
        return 0.0
    damped = r / (1.0 + r / mag)
    return -damped if distance < 0.0 else damped


def frequency_zero_ms(requested_ms: int, *, high_frequency: bool = False, reduce_motion: bool = False) -> int:
    """Collapse decorative motion to 0ms on high-frequency ticks or reduced-motion."""
    if high_frequency or reduce_motion or requested_ms <= 0:
        return 0
    return requested_ms


def enforce_desktop_hit_target_px(requested_px: int | float) -> int:
    """Enforce Desktop Fitts hit-target floor of 36px."""
    if isinstance(requested_px, bool):
        return DESKTOP_MIN_HIT_TARGET_PX
    if not isinstance(requested_px, (int, float)) or not math.isfinite(requested_px):
        return DESKTOP_MIN_HIT_TARGET_PX
    return max(DESKTOP_MIN_HIT_TARGET_PX, int(requested_px))


def validate_primary_ctas(count: int) -> None:
    """Enforce Hick's Law: at most 1 primary CTA per card or dialog."""
    if count < 0 or count > MAX_PRIMARY_CTAS_PER_SURFACE:
        raise ValueError(f"Expected 0..{MAX_PRIMARY_CTAS_PER_SURFACE} primary CTAs, got {count}")


def within_doherty_budget(feedback_ms: int, settle_ms: int) -> bool:
    """Enforce <= 100ms feedback and <= 400ms total settle."""
    return 0 <= feedback_ms <= SYNC_FEEDBACK_MAX_MS and feedback_ms <= settle_ms <= TOTAL_SETTLE_MAX_MS


def build_dev_tuner_config(is_production: bool = True) -> dict[str, object] | None:
    """Return spatial spring dev-tuner configuration only outside production builds."""
    if is_production is not False:
        return None
    return {
        "enabled": True,
        "stiffness": 520.0,
        "damping_ratio": 0.72,
        "optical_swap_ms": 180,
    }


def resolve_widget_spec(
    name: str,
    *,
    dark_mode: bool = True,
    reduce_motion: bool = False,
) -> DesktopWidgetSpec:
    """Build a CaliberKit desktop widget specification covering all 8 states."""
    if name not in COMPONENT_NAMES:
        raise KeyError(f"Unknown CaliberKit component: {name}")
    l1 = DARK_SURFACE_L1 if dark_mode else LIGHT_SURFACE_L1
    l2 = DARK_SURFACE_L2 if dark_mode else LIGHT_SURFACE_L2
    accent = VOXEL_EMERALD_DARK if dark_mode else VOXEL_EMERALD_LIGHT
    fg = DARK_TEXT_PRIMARY if dark_mode else LIGHT_TEXT_PRIMARY
    muted = DARK_TEXT_MUTED if dark_mode else LIGHT_TEXT_MUTED
    active_fg = DARK_BG_L0 if dark_mode else DARK_TEXT_PRIMARY
    base_ms = frequency_zero_ms(
        300 if name == "CaliberSharedModalSheet" else 180,
        high_frequency=name in _HIGH_FREQ,
        reduce_motion=reduce_motion,
    )
    max_ctas = MAX_PRIMARY_CTAS_PER_SURFACE if name in _PRIMARY_CTA_CAPABLE else 0
    validate_primary_ctas(max_ctas)

    states: dict[str, DesktopStateStyle] = {
        "default": DesktopStateStyle("default", l1, BORDER_INTERACTIVE, fg, 1.0, 0, base_ms),
        "hover": DesktopStateStyle("hover", l2, BORDER_INTERACTIVE, fg, 1.0, 0, base_ms),
        "focus_visible": DesktopStateStyle("focus_visible", l2, accent, fg, 1.0, 2, base_ms),
        "active": DesktopStateStyle("active", accent, BORDER_INTERACTIVE, active_fg, 1.0, 0, base_ms),
        "disabled": DesktopStateStyle("disabled", l1, BORDER_INTERACTIVE, muted, 0.52, 0, 0),
        "loading": DesktopStateStyle("loading", l2, BORDER_INTERACTIVE, muted, 0.88, 0, base_ms),
        "empty": DesktopStateStyle("empty", l1, BORDER_INTERACTIVE, muted, 1.0, 0, base_ms),
        "error": DesktopStateStyle("error", GARNET_ERROR, BORDER_INTERACTIVE, DARK_TEXT_PRIMARY, 1.0, 2, base_ms),
    }
    return DesktopWidgetSpec(
        name=name,
        min_hit_target_px=DESKTOP_MIN_HIT_TARGET_PX,
        max_primary_ctas=max_ctas,
        numeric_format=NUMERIC_FORMAT if name in _TABULAR_METRICS else "normal",
        accent_hex=accent,
        surface_l2_hex=l2,
        states=states,
    )


def build_all_widget_specs(
    *,
    dark_mode: bool = True,
    reduce_motion: bool = False,
) -> dict[str, DesktopWidgetSpec]:
    """Return all 12 CaliberKit desktop widget specs."""
    return {
        name: resolve_widget_spec(name, dark_mode=dark_mode, reduce_motion=reduce_motion)
        for name in COMPONENT_NAMES
    }
