# SPDX-License-Identifier: MIT
"""Unit and adversarial tests for vr_microgen_shader_and_scene_dsl_compiler (Issue #144 / CMG-CVR-E1)."""

from __future__ import annotations

import json
from pathlib import Path
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "tools" / "rog-baker"))

from chaos_vr_baker.vr_microgen_shader_and_scene_dsl_compiler import (  # noqa: E402
    MAX_AUDIO_DBA,
    MAX_AUDIO_DBTP,
    MAX_DEPTH_M,
    MAX_DISPARITY_DEG,
    MAX_FLASH_HZ,
    MIN_DEPTH_M,
    ROG_VRAM_CAP_MIB,
    VOXEL_EMERALD_BRIGHT,
    VOXEL_EMERALD_DARK,
    clamp_comfort,
    compile_diegetic_hud_manifest,
    compile_shader_preset_dsl,
    verify_cmg_cartridge_spdx,
)


class TestVrMicrogenShaderAndSceneDslCompiler(unittest.TestCase):
    def test_constants(self) -> None:
        self.assertEqual(MIN_DEPTH_M, 0.45)
        self.assertEqual(MAX_DEPTH_M, 2.50)
        self.assertEqual(MAX_DISPARITY_DEG, 1.50)
        self.assertEqual(MAX_FLASH_HZ, 3.0)
        self.assertEqual(MAX_AUDIO_DBA, 82.0)
        self.assertEqual(MAX_AUDIO_DBTP, -1.0)
        self.assertEqual(VOXEL_EMERALD_DARK, "#3C8527")
        self.assertEqual(VOXEL_EMERALD_BRIGHT, "#4ADE32")
        self.assertEqual(ROG_VRAM_CAP_MIB, 4740)

    def test_clamp_comfort_happy_and_adversarial(self) -> None:
        self.assertEqual(clamp_comfort(1.0, 0.45, 2.50), 1.0)
        self.assertEqual(clamp_comfort(-5.0, 0.45, 2.50), 0.45)
        self.assertEqual(clamp_comfort(9.0, 0.45, 2.50), 2.50)

        with self.assertRaises(ValueError):
            clamp_comfort(1.0, 3.0, 2.0)
        for bad in (True, False, float("nan"), float("inf"), float("-inf"), 10**400):
            with self.subTest(bad=bad):
                with self.assertRaises(ValueError):
                    clamp_comfort(bad, 0.0, 1.0)  # type: ignore[arg-type]
                with self.assertRaises(ValueError):
                    clamp_comfort(0.5, bad, 1.0)  # type: ignore[arg-type]
                with self.assertRaises(ValueError):
                    clamp_comfort(0.5, 0.0, bad)  # type: ignore[arg-type]

    def test_compile_diegetic_hud_manifest_clamping_and_schema(self) -> None:
        raw = compile_diegetic_hud_manifest(
            panel_id="hud_main.v1-alpha",
            depth_m=0.1,
            disparity_deg=5.0,
            flash_hz=12.0,
            audio_dba=110.0,
            audio_dbtp=2.5,
            vram_mib=0,
        )
        doc = json.loads(raw)
        self.assertEqual(
            doc,
            {
                "schema": "chaos-vr-hud/v1",
                "panelId": "hud_main.v1-alpha",
                "depthM": 0.45,
                "disparityDeg": 1.50,
                "flashHz": 3.0,
                "audioDba": 82.0,
                "audioDbtp": -1.0,
                "palette": {
                    "emeraldDark": "#3C8527",
                    "emeraldBright": "#4ADE32",
                },
                "vramMib": 0,
            },
        )
        # Determinism check
        self.assertEqual(
            raw,
            compile_diegetic_hud_manifest(
                panel_id="hud_main.v1-alpha",
                depth_m=0.1,
                disparity_deg=5.0,
                flash_hz=12.0,
                audio_dba=110.0,
                audio_dbtp=2.5,
            ),
        )

    def test_compile_diegetic_hud_manifest_lower_clamps(self) -> None:
        doc = json.loads(
            compile_diegetic_hud_manifest(
                panel_id="hud_low",
                depth_m=9.0,
                disparity_deg=-1.0,
                flash_hz=-2.0,
                audio_dba=-10.0,
                audio_dbtp=-99.0,
            )
        )
        self.assertEqual(doc["depthM"], 2.50)
        self.assertEqual(doc["disparityDeg"], 0.0)
        self.assertEqual(doc["flashHz"], 0.0)
        self.assertEqual(doc["audioDba"], 0.0)
        self.assertEqual(doc["audioDbtp"], -60.0)

    def test_compile_diegetic_hud_manifest_adversarial_rejections(self) -> None:
        for bad_vram in (False, True, 1, -1, 10**400):
            with self.subTest(bad_vram=bad_vram):
                with self.assertRaises(ValueError):
                    compile_diegetic_hud_manifest(
                        "ok_panel", 1.0, 0.5, 1.0, 60.0, -6.0, vram_mib=bad_vram  # type: ignore[arg-type]
                    )

        for bad_id in (
            "",
            "1bad",
            "bad panel",
            "bad\npanel",
            "bad{panel}",
            "scify_hud",
            "sci-fy.panel",
            "daynamic_ui",
            "DAY.NAMIC",
            "a" * 65,
            "bad\u200bpanel",
        ):
            with self.subTest(bad_id=bad_id):
                with self.assertRaises(ValueError):
                    compile_diegetic_hud_manifest(bad_id, 1.0, 0.5, 1.0, 60.0, -6.0)

        for bad_num in (True, float("nan"), float("inf"), 10**400):
            with self.subTest(bad_num=bad_num):
                with self.assertRaises(ValueError):
                    compile_diegetic_hud_manifest("ok_panel", bad_num, 0.5, 1.0, 60.0, -6.0)  # type: ignore[arg-type]

    def test_compile_shader_preset_dsl_happy_and_injection(self) -> None:
        dsl = compile_shader_preset_dsl("emerald_pulse_01", 8.0)
        self.assertEqual(
            dsl,
            "preset emerald_pulse_01 {\n"
            "  accent_dark = #3C8527;\n"
            "  accent_bright = #4ADE32;\n"
            "  max_pulse_hz = 3.00;\n"
            "  wcag_231_clamped = true;\n"
            "}\n",
        )

        for bad_name in (
            "",
            "1preset",
            "a b",
            "a{b}",
            "a;b",
            "a\nb",
            "a\n",
            "a.b",
            "a-b",
            "scify_preset",
            "SCI_FY",
            "daynamic_glow",
            "day_namic",
            "ok\u200b",
            "a" * 65,
        ):
            with self.subTest(bad_name=bad_name):
                with self.assertRaises(ValueError):
                    compile_shader_preset_dsl(bad_name, 1.5)

        for bad_hz in (True, False, float("nan"), float("inf"), 10**400):
            with self.subTest(bad_hz=bad_hz):
                with self.assertRaises(ValueError):
                    compile_shader_preset_dsl("ok_preset", bad_hz)  # type: ignore[arg-type]

    def test_verify_cmg_cartridge_spdx(self) -> None:
        self.assertEqual(verify_cmg_cartridge_spdx("MIT"), "MIT")
        self.assertEqual(verify_cmg_cartridge_spdx("Apache-2.0"), "Apache-2.0")
        for bad in ("GPL-3.0-only", "DUAL-GPL-3.0", "AGPL-3.0-only", "NOASSERTION", ""):
            with self.subTest(bad=bad):
                with self.assertRaises(ValueError):
                    verify_cmg_cartridge_spdx(bad)


if __name__ == "__main__":
    unittest.main()
