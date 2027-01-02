# SPDX-License-Identifier: MIT
"""Unit tests for vr_diegetic_microinteraction_comfort_governor (ATH-CVR-E1)."""

from __future__ import annotations

from pathlib import Path
import sys
import unittest

_BAKER_ROOT = str(Path(__file__).resolve().parents[1] / "tools" / "rog-baker")
if _BAKER_ROOT not in sys.path:
    sys.path.insert(0, _BAKER_ROOT)

from chaos_vr_baker import (  # noqa: E402
    vr_diegetic_microinteraction_comfort_governor as vr,
)


def _baseline(**overrides: object) -> dict[str, object]:
    base: dict[str, object] = {
        "refresh_hz": 90,
        "frame_ms": 10.2,
        "pinch_slide_ratio": 0.92,
        "has_single_pinch_button": True,
        "long_press_dwell_ms": 500,
        "gaze_deadzone_deg": 1.1,
        "head_locked_toast": False,
        "vergence_m": 1.1,
        "flash_hz": 0.8,
        "rog_vram_mib": 4500,
        "palette_pair": ("#3C8527", "#4ADE32"),
    }
    base.update(overrides)
    return base


class TestVrDiegeticGovernor(unittest.TestCase):
    def test_comfortable_quest3_diegetic_controls(self) -> None:
        self.assertEqual(vr.audit_vr_diegetic_microinteraction(**_baseline()), [])  # type: ignore[arg-type]
        self.assertEqual(
            vr.audit_vr_diegetic_microinteraction(**_baseline(card_tilt_deg=-6.0)),  # type: ignore[arg-type]
            [],
        )

    def test_blocks_head_locked_toasts_and_vram_overflow(self) -> None:
        errs = vr.audit_vr_diegetic_microinteraction(
            refresh_hz=120,
            frame_ms=11.0,
            pinch_slide_ratio=0.40,
            has_single_pinch_button=False,
            long_press_dwell_ms=200,
            gaze_deadzone_deg=3.0,
            head_locked_toast=True,
            vergence_m=0.25,
            flash_hz=4.0,
            rog_vram_mib=5100,
            palette_pair=("#111111", "#222222"),
        )
        self.assertEqual(
            errs,
            [
                "QUEST3_FRAME_BUDGET_EXCEEDED",
                "SPATIAL_SLIDE_HYSTERESIS_OR_SINGLE_PINCH_REQUIRED",
                "WCAG_251_SINGLE_PINCH_FALLBACK_MISSING",
                "RADIAL_PIE_DWELL_OR_DEADZONE_UNSAFE",
                "TORSO_ANCHORED_VERGENCE_VIOLATION",
                "WCAG_231_FLASH_EXCEEDED",
                "ROG_VRAM_CEILING_EXCEEDED",
                "VOXEL_EMERALD_PALETTE_MISMATCH",
            ],
        )

    def test_card_tilt_guard(self) -> None:
        for bad_tilt in (6.1, -6.1, float("nan"), float("inf"), 10**400, True):
            with self.subTest(tilt=bad_tilt):
                errs = vr.audit_vr_diegetic_microinteraction(
                    **_baseline(card_tilt_deg=bad_tilt)  # type: ignore[arg-type]
                )
                self.assertEqual(errs, ["DIEGETIC_CARD_TILT_EXCEEDED"])

    def test_fail_closed_on_invalid_types_and_palette(self) -> None:
        errs = vr.audit_vr_diegetic_microinteraction(
            refresh_hz=True,  # type: ignore[arg-type]
            frame_ms=0.0,
            pinch_slide_ratio=1.2,
            has_single_pinch_button="yes",  # type: ignore[arg-type]
            long_press_dwell_ms=500.0,  # type: ignore[arg-type]
            gaze_deadzone_deg=-0.1,
            head_locked_toast=0,  # type: ignore[arg-type]
            vergence_m=float("nan"),
            flash_hz=-0.5,
            rog_vram_mib=False,  # type: ignore[arg-type]
            palette_pair=("#3C8527 ", "#4ADE32\n"),
            card_tilt_deg=7.5,
        )
        self.assertEqual(len(errs), 9)

        for bad_palette in (
            "#3C8527",
            b"#3",
            ("#3C8527",),
            ("#3C8527", "#4ADE32", "#0F172A"),
            ("#4ADE32", "#3C8527"),
            ("#3C8527\x00", "#4ADE32"),
            (123, "#4ADE32"),
        ):
            with self.subTest(palette=bad_palette):
                res = vr.audit_vr_diegetic_microinteraction(
                    **_baseline(palette_pair=bad_palette)  # type: ignore[arg-type]
                )
                self.assertEqual(res, ["VOXEL_EMERALD_PALETTE_MISMATCH"])


if __name__ == "__main__":
    unittest.main()
