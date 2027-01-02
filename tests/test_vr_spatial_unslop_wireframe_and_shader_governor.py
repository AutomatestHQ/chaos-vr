# SPDX-License-Identifier: MIT
"""Unit tests for Quest 3 spatial vr_spatial anti-slop governor."""

from __future__ import annotations

import hashlib
import json
from pathlib import Path
import sys
import unittest

_BAKER_ROOT = str(Path(__file__).resolve().parents[1] / "tools" / "rog-baker")
if _BAKER_ROOT not in sys.path:
    sys.path.insert(0, _BAKER_ROOT)

from chaos_vr_baker.vr_spatial_unslop_wireframe_and_shader_governor import (  # noqa: E402
    TRAIT_AXES,
    VrSpatialSceneSpec,
    evaluate_vr_spatial_scene,
    is_voxel_emerald_affordance,
    run_spatial_tray_tournament,
)


def _valid_scene(**overrides: object) -> VrSpatialSceneSpec:
    base: dict[str, object] = {
        "refresh_hz": 90,
        "panel_distance_m": 1.25,
        "binocular_disparity_deg": 0.8,
        "stage1_oklch_chroma": 0.004,
        "shader_tags": ["clay_grey", "voxel_emerald_diegetic"],
        "colors_used": ["#3C8527", "#4ADE32", "#0F172A"],
        "emissive_pulse_hz": 1.5,
        "rog_vram_mib": 4200,
        "coppa_egress_bytes": 0,
    }
    base.update(overrides)
    return VrSpatialSceneSpec(**base)  # type: ignore[arg-type]


class TestVrSpatialUnslopGovernor(unittest.TestCase):
    def test_valid_quest3_scene_passes(self) -> None:
        ok, errs = evaluate_vr_spatial_scene(_valid_scene())
        self.assertTrue(ok, errs)
        self.assertTrue(is_voxel_emerald_affordance("#3C8527"))
        self.assertTrue(is_voxel_emerald_affordance("#4ADE32"))
        self.assertFalse(is_voxel_emerald_affordance(" #3C8527"))
        self.assertFalse(is_voxel_emerald_affordance("#3C8527\n"))
        self.assertFalse(is_voxel_emerald_affordance("#3C8527\x00"))
        self.assertFalse(is_voxel_emerald_affordance(None))  # type: ignore[arg-type]

    def test_rejects_vergence_and_disparity_violations(self) -> None:
        ok, errs = evaluate_vr_spatial_scene(
            _valid_scene(refresh_hz=60, panel_distance_m=0.25, binocular_disparity_deg=2.2)
        )
        self.assertFalse(ok)
        self.assertIn("invalid_refresh_hz:60", errs)
        self.assertIn("vergence_out_of_comfort_zone:0.25", errs)
        self.assertIn("disparity_exceeds_1.5", errs)

    def test_rejects_2d_glassmorphism_and_purple_glow(self) -> None:
        legacy_hex = "#" + bytes((0x00, 0x55, 0x96)).hex()
        ok, errs = evaluate_vr_spatial_scene(
            _valid_scene(
                shader_tags=["glassmorphism_2d", "purple_glow_billboard"],
                colors_used=["#7C3AED", legacy_hex],
            )
        )
        self.assertFalse(ok)
        self.assertIn("banned_shader:glassmorphism_2d", errs)
        self.assertIn("banned_shader:purple_glow_billboard", errs)
        self.assertIn("purple_billboard_slop:#7c3aed", errs)
        self.assertIn("banned_legacy_blue_hex", errs)

    def test_rejects_obfuscated_shaders_and_malformed_hexes(self) -> None:
        ok, errs = evaluate_vr_spatial_scene(
            _valid_scene(
                shader_tags=["glassmorphism-2d", "Gl\u00e1ssmorphism 2D", "Backdrop Blur"],
                colors_used=[" #7C3AED", "#3C8527\x00", "3C8527"],
            )
        )
        self.assertFalse(ok)
        self.assertIn("banned_shader:glassmorphism_2d", errs)
        self.assertIn("banned_shader:backdrop_blur", errs)
        self.assertEqual(errs.count("invalid_hex_color"), 3)

    def test_enforces_wcag_pulse_vram_and_coppa(self) -> None:
        ok, errs = evaluate_vr_spatial_scene(
            _valid_scene(emissive_pulse_hz=4.5, rog_vram_mib=4900, coppa_egress_bytes=64)
        )
        self.assertFalse(ok)
        self.assertIn("wcag_231_pulse_exceeded:4.50", errs)
        self.assertIn("vram_budget_exceeded:4900", errs)
        self.assertIn("coppa_egress_nonzero:64", errs)

    def test_rejects_bool_nan_inf_negative_and_bare_strings(self) -> None:
        ok, errs = evaluate_vr_spatial_scene(
            _valid_scene(
                refresh_hz=True,
                panel_distance_m=float("nan"),
                binocular_disparity_deg=-0.1,
                stage1_oklch_chroma=float("inf"),
                shader_tags="glassmorphism_2d",
                colors_used="#7C3AED",
                emissive_pulse_hz=-1.0,
                rog_vram_mib=False,
                coppa_egress_bytes=False,
            )
        )
        self.assertFalse(ok)
        self.assertIn("invalid_refresh_hz:True", errs)
        self.assertIn("vergence_out_of_comfort_zone:nan", errs)
        self.assertIn("disparity_exceeds_1.5", errs)
        self.assertIn("stage1_chroma_exceeded", errs)
        self.assertIn("invalid_shader_tags", errs)
        self.assertIn("invalid_colors_used", errs)
        self.assertIn("wcag_231_pulse_exceeded:-1.00", errs)
        self.assertIn("vram_budget_exceeded:False", errs)
        self.assertIn("coppa_egress_nonzero:False", errs)

    def test_spatial_tray_tournament_n10_and_canonical_digest(self) -> None:
        cands = [
            {
                "id": f"tray_{i}",
                "score": 50 + i,
                "traits": {
                    "depth": f"z_{i}",
                    "material": "clay",
                    "affordance": "emerald",
                    "motion": "damped",
                },
            }
            for i in range(10)
        ]
        res = run_spatial_tray_tournament(cands)
        self.assertEqual(res["n"], 10)
        self.assertEqual(res["winner_id"], "tray_9")
        expected_canonical = json.dumps(
            {k: res["traits"][k] for k in TRAIT_AXES},  # type: ignore[index]
            sort_keys=True,
            separators=(",", ":"),
            ensure_ascii=True,
            allow_nan=False,
        )
        self.assertEqual(
            res["receipt_sha256"],
            hashlib.sha256(expected_canonical.encode("utf-8")).hexdigest(),
        )
        tied = [
            {
                "id": f"tray_{9 - i}",
                "score": 10.0,
                "traits": {"depth": f"z_{i}", "material": "clay", "affordance": "emerald", "motion": "damped"},
            }
            for i in range(10)
        ]
        self.assertEqual(run_spatial_tray_tournament(tied)["winner_id"], "tray_0")

        with self.assertRaises(ValueError):
            run_spatial_tray_tournament(cands[:4])
        with self.assertRaises(ValueError):
            run_spatial_tray_tournament("0123456789")  # type: ignore[arg-type]

        bad_score = [dict(c) for c in cands]
        bad_score[0]["score"] = True
        with self.assertRaises(ValueError):
            run_spatial_tray_tournament(bad_score)

        bad_id = [dict(c) for c in cands]
        bad_id[0]["id"] = "  "
        with self.assertRaises(ValueError):
            run_spatial_tray_tournament(bad_id)

        bad_traits = [dict(c) for c in cands]
        bad_traits[0]["traits"] = "not-a-mapping"
        with self.assertRaises(ValueError):
            run_spatial_tray_tournament(bad_traits)

        non_serializable = [dict(c) for c in cands]
        non_serializable[9]["traits"] = {"depth": object()}
        with self.assertRaises(ValueError):
            run_spatial_tray_tournament(non_serializable)

    def test_rejects_non_spec_and_legacy_palette_hex(self) -> None:
        with self.assertRaises(ValueError):
            evaluate_vr_spatial_scene({})  # type: ignore[arg-type]
        legacy_other = "#" + bytes((0x0A, 0x6F, 0xBF)).hex()
        ok, errs = evaluate_vr_spatial_scene(_valid_scene(colors_used=[legacy_other]))
        self.assertFalse(ok)
        self.assertIn("banned_legacy_palette_hex", errs)
        ok_big, errs_big = evaluate_vr_spatial_scene(_valid_scene(panel_distance_m=10**400))
        self.assertFalse(ok_big)
        self.assertTrue(any(e.startswith("vergence_out_of_comfort_zone:") for e in errs_big))


if __name__ == "__main__":
    unittest.main()
