# SPDX-License-Identifier: MIT
"""Unit tests for VR glTF/GLB digital-twin and comfort gate (Issue #186)."""

from __future__ import annotations

from pathlib import Path
import struct
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "tools"))

from bls_vr_glb_twin_and_comfort_gate import (
    EYEGLASSES_DIELECTRIC_IOR,
    GLB_CHUNK_TYPE_BIN,
    GLB_CHUNK_TYPE_JSON,
    GLB_MAGIC,
    OPEN_VOWEL_VISEMES,
    REQUIRED_VISEME_TARGETS,
    _json_depth,
    compile_bilingual_viseme_track,
    validate_twin_glb_rig_and_blinks,
    validate_vr_glb_twin_placement,
)


def _pad4(data: bytes, fill: bytes) -> bytes:
    rem = len(data) % 4
    return data if rem == 0 else data + fill * (4 - rem)


def _build_glb(json_bytes: bytes, bin_bytes: bytes | None = None, *, trailing: bytes = b"") -> bytes:
    j_padded = _pad4(json_bytes, b" ")
    chunks = struct.pack("<II", len(j_padded), GLB_CHUNK_TYPE_JSON) + j_padded
    if bin_bytes is not None:
        b_padded = _pad4(bin_bytes, b"\x00")
        chunks += struct.pack("<II", len(b_padded), GLB_CHUNK_TYPE_BIN) + b_padded
    total = 12 + len(chunks) + len(trailing)
    return struct.pack("<4sII", GLB_MAGIC, 2, total) + chunks + trailing


class BlsVrGlbTwinAndComfortGateTest(unittest.TestCase):
    def test_json_depth_semantics_and_iterative_safety(self) -> None:
        self.assertEqual(_json_depth({}), 0)
        self.assertEqual(_json_depth([]), 0)
        self.assertEqual(_json_depth({"asset": {"version": "2.0"}}), 2)

        nested_36: dict[str, object] = {}
        for _ in range(36):
            nested_36 = {"a": nested_36}
        self.assertEqual(_json_depth(nested_36), 36)

        nested_2000: dict[str, object] = {"v": 1}
        for _ in range(1999):
            nested_2000 = {"a": nested_2000}
        self.assertEqual(_json_depth(nested_2000), 2000)

    def test_placement_valid_dict_and_shallow_glb(self) -> None:
        res_dict = validate_vr_glb_twin_placement(
            {"asset": {"version": "2.0"}},
            distance_m=1.4,
            disparity_deg=1.0,
            flash_hz=2.0,
            refresh_hz=90,
            binaural_dba=74.0,
            true_peak_dbtp=-2.0,
            coppa_egress_bytes=0,
            vram_mib=4200,
            synthetic_yaw_deg=0.0,
        )
        self.assertTrue(res_dict["ok"])
        self.assertEqual(res_dict["gltf_depth"], 2)
        self.assertTrue(res_dict["depth_ok"])
        self.assertTrue(res_dict["privacy_ok"])
        self.assertTrue(res_dict["vram_ok"])
        self.assertTrue(res_dict["yaw_ok"])

        shallow_glb = _build_glb(b'{"asset":{"version":"2.0"}}', b"\x00\x01\x02\x03")
        res_glb = validate_vr_glb_twin_placement(
            shallow_glb,
            distance_m=0.85,
            disparity_deg=1.5,
            flash_hz=3.0,
            refresh_hz=120,
            binaural_dba=82.0,
            true_peak_dbtp=-1.5,
            coppa_egress_bytes=0,
            vram_mib=4740,
            synthetic_yaw_deg=0.0,
        )
        self.assertTrue(res_glb["ok"])
        self.assertEqual(res_glb["gltf_depth"], 2)

    def test_placement_rejects_2000_deep_glb_and_raw_json_bombs(self) -> None:
        deep_json = ('{"a":' * 2000 + "1" + "}" * 2000).encode("utf-8")
        deep_glb = _build_glb(deep_json)
        res_glb = validate_vr_glb_twin_placement(
            deep_glb,
            distance_m=1.4,
            disparity_deg=1.0,
            flash_hz=1.0,
            refresh_hz=90,
            binaural_dba=70.0,
            true_peak_dbtp=-2.0,
        )
        self.assertFalse(res_glb["ok"])
        self.assertFalse(res_glb["depth_ok"])
        self.assertEqual(res_glb["gltf_depth"], 2000)

        res_raw = validate_vr_glb_twin_placement(
            deep_json.decode("utf-8"),
            distance_m=1.4,
            disparity_deg=1.0,
            flash_hz=1.0,
            refresh_hz=90,
            binaural_dba=70.0,
            true_peak_dbtp=-2.0,
        )
        self.assertFalse(res_raw["ok"])
        self.assertFalse(res_raw["depth_ok"])

        trailing_glb = _build_glb(b'{"asset":{"version":"2.0"}}') + b"TAIL"
        res_tail = validate_vr_glb_twin_placement(
            trailing_glb,
            distance_m=1.4,
            disparity_deg=1.0,
            flash_hz=1.0,
            refresh_hz=90,
            binaural_dba=70.0,
            true_peak_dbtp=-2.0,
        )
        self.assertFalse(res_tail["ok"])
        self.assertFalse(res_tail["depth_ok"])

    def test_placement_rejects_privacy_bool_nan_inf_and_yaw(self) -> None:
        base = {"asset": {"version": "2.0"}}
        bad_kwargs = [
            {"coppa_egress_bytes": 1},
            {"coppa_egress_bytes": True},
            {"coppa_egress_bytes": False},
            {"distance_m": float("nan")},
            {"distance_m": 0.5},
            {"disparity_deg": float("inf")},
            {"disparity_deg": 1.6},
            {"flash_hz": 3.5},
            {"refresh_hz": True},
            {"refresh_hz": 60},
            {"binaural_dba": 83.0},
            {"true_peak_dbtp": -1.0},
            {"vram_mib": 4741},
            {"vram_mib": False},
            {"synthetic_yaw_deg": 15.0},
        ]
        defaults = {
            "distance_m": 1.4,
            "disparity_deg": 1.0,
            "flash_hz": 1.0,
            "refresh_hz": 90,
            "binaural_dba": 70.0,
            "true_peak_dbtp": -2.0,
            "coppa_egress_bytes": 0,
            "vram_mib": 4000,
            "synthetic_yaw_deg": 0.0,
        }
        for override in bad_kwargs:
            kw = {**defaults, **override}
            res = validate_vr_glb_twin_placement(base, **kw)  # type: ignore[arg-type]
            self.assertFalse(res["ok"], f"Expected failure for {override}")

    def test_compile_bilingual_viseme_track_bilabial_coverage(self) -> None:
        en_track = compile_bilingual_viseme_track("Map Pop Bob")
        self.assertEqual(en_track.count("Mm"), 6)
        self.assertIn("Ah", en_track)
        self.assertIn("Oh", en_track)

        ar_track = compile_bilingual_viseme_track("\u0645\u0631\u062d\u0628\u0627 \u067e\u0627\u0628\u0627")
        self.assertEqual(ar_track.count("Mm"), 4)
        self.assertIn("Ah", ar_track)

        mixed = compile_bilingual_viseme_track("shoe food \u0641\u0648\u0644")
        self.assertIn("Sh", mixed)
        self.assertIn("Ooh", mixed)
        self.assertIn("Fv", mixed)
        self.assertIn("L", mixed)

    def test_validate_twin_glb_rig_and_blinks(self) -> None:
        good_header = {
            "asset": {"version": "2.0"},
            "meshes": [{"extras": {"targetNames": list(REQUIRED_VISEME_TARGETS)}}],
            "materials": [{"extensions": {"KHR_materials_ior": {"ior": EYEGLASSES_DIELECTRIC_IOR}}}],
        }
        zero_blinks = {v: 0.0 for v in OPEN_VOWEL_VISEMES}
        zero_blinks["Rest"] = 0.25
        res_ok = validate_twin_glb_rig_and_blinks(
            good_header,
            blink_weights_by_viseme=zero_blinks,
            synthetic_yaw_deg=0.0,
            require_dielectric_ior=True,
        )
        self.assertTrue(res_ok["ok"])
        self.assertTrue(res_ok["visemes_ok"])
        self.assertTrue(res_ok["blinks_ok"])
        self.assertTrue(res_ok["ior_ok"])

        bad_blinks = dict(zero_blinks)
        bad_blinks["Ah"] = 0.3
        res_blink = validate_twin_glb_rig_and_blinks(
            good_header,
            blink_weights_by_viseme=bad_blinks,
            synthetic_yaw_deg=0.0,
            require_dielectric_ior=True,
        )
        self.assertFalse(res_blink["ok"])
        self.assertFalse(res_blink["blinks_ok"])
        self.assertIn("Ah", res_blink["bad_open_vowel_blinks"])  # type: ignore[operator]

        bad_header = {
            "asset": {"version": "2.0"},
            "meshes": [{"extras": {"targetNames": list(REQUIRED_VISEME_TARGETS[:-1])}}],
            "materials": [{"extensions": {"KHR_materials_ior": {"ior": 1.33}}}],
        }
        res_bad = validate_twin_glb_rig_and_blinks(
            bad_header,
            blink_weights_by_viseme=zero_blinks,
            synthetic_yaw_deg=5.0,
            require_dielectric_ior=True,
        )
        self.assertFalse(res_bad["ok"])
        self.assertFalse(res_bad["visemes_ok"])
        self.assertEqual(res_bad["missing_visemes"], ("BrowUp",))
        self.assertFalse(res_bad["ior_ok"])
        self.assertFalse(res_bad["yaw_ok"])


if __name__ == "__main__":
    unittest.main()
