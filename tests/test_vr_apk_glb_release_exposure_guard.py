# SPDX-License-Identifier: MIT
"""Unit tests for VR APK and glTF 2.0 (.glb) release exposure guard (Issue #182)."""

from __future__ import annotations

from pathlib import Path
import struct
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "tools" / "rog-baker"))

from chaos_vr_baker.vr_apk_glb_release_exposure_guard import (
    GLB_CHUNK_TYPE_BIN,
    GLB_CHUNK_TYPE_JSON,
    GLB_MAGIC,
    MAX_GLTF_JSON_DEPTH,
    REQUIRED_PRE_SIGN_STAGES,
    VOXEL_EMERALD_PALETTE,
    audit_vr_apk_glb_release_exposure,
    check_vr,
    detect_fake_compliance_directives,
    extract_glb_json_chunk,
    measure_json_nesting_depth,
    measure_object_depth,
    validate_presign_lifecycle,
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
    header = struct.pack("<4sII", GLB_MAGIC, 2, total)
    return header + chunks + trailing


class VrApkGlbReleaseExposureGuardTest(unittest.TestCase):
    def test_check_vr_baseline_pass_and_fail(self) -> None:
        ok_res = check_vr('{"a":1}', 0, 0, 0, 1.2, 2.0, 90, 78, 4500, "#3C8527")
        self.assertTrue(ok_res["ok"])
        self.assertEqual(ok_res["depth"], 1)
        self.assertEqual(ok_res["coppa_egress_bytes"], 0)
        self.assertEqual(ok_res["violations"], ())

        bad_res = check_vr('{"a":1}', 1, 1, 1, 0.2, 4.0, 60, 90, 5000, "#4ADE32")
        self.assertFalse(bad_res["ok"])
        self.assertEqual(bad_res["coppa_egress_bytes"], 1)

    def test_palette_and_legacy_hex_rejection(self) -> None:
        self.assertEqual(VOXEL_EMERALD_PALETTE, frozenset({"#3C8527", "#4ADE32"}))
        legacy_blue = "#" + "005596"
        res = check_vr('{"a":1}', 0, 0, 0, 1.2, 1.0, 90, 70.0, 4000, legacy_blue)
        self.assertFalse(res["ok"])
        self.assertTrue(any("PALETTE_HEX_INVALID" in v for v in res["violations"]))  # type: ignore[union-attr]

    def test_iterative_depth_bomb_json_and_array_no_recursion_error(self) -> None:
        deep_obj = '{"a":' * 2000 + "1" + "}" * 2000
        depth, within = measure_json_nesting_depth(deep_obj)
        self.assertEqual(depth, 2000)
        self.assertFalse(within)

        res = check_vr(deep_obj, 0, 0, 0, 1.2, 1.0, 90, 70.0, 4000, "#3C8527")
        self.assertFalse(res["ok"])
        self.assertEqual(res["depth"], 2000)
        self.assertTrue(any("GLTF_DEPTH_EXCEEDED" in v for v in res["violations"]))  # type: ignore[union-attr]

        deep_arr = "[" * 2000 + "0" + "]" * 2000
        arr_depth, arr_within = measure_json_nesting_depth(deep_arr)
        self.assertEqual(arr_depth, 2000)
        self.assertFalse(arr_within)

    def test_depth_lexer_handles_escaped_strings_and_unbalanced_json(self) -> None:
        tricky = r'{"note": "escaped \" { [ { [ } ] } ] \\", "nested": {"k": "[not nested]"}}'
        depth, within = measure_json_nesting_depth(tricky)
        self.assertEqual(depth, 2)
        self.assertTrue(within)

        exact_limit = '{"a":' * MAX_GLTF_JSON_DEPTH + "1" + "}" * MAX_GLTF_JSON_DEPTH
        self.assertEqual(measure_json_nesting_depth(exact_limit), (MAX_GLTF_JSON_DEPTH, True))
        over_limit = '{"a":' * (MAX_GLTF_JSON_DEPTH + 1) + "1" + "}" * (MAX_GLTF_JSON_DEPTH + 1)
        self.assertEqual(measure_json_nesting_depth(over_limit), (MAX_GLTF_JSON_DEPTH + 1, False))

        with self.assertRaises(ValueError):
            measure_json_nesting_depth('{"a": [1, 2}')
        with self.assertRaises(ValueError):
            measure_json_nesting_depth('{"a": "unterminated')
        with self.assertRaises(ValueError):
            measure_json_nesting_depth('{"a": 1}', max_bytes=4)

    def test_measure_object_depth_iterative(self) -> None:
        self.assertEqual(measure_object_depth({}), 1)
        self.assertEqual(measure_object_depth({"a": 1}), 1)
        self.assertEqual(measure_object_depth({"a": {"b": 1}}), 2)
        node: dict[str, object] = {"leaf": 1}
        for _ in range(32):
            node = {"n": node}
        self.assertEqual(measure_object_depth(node), 33)
        res = check_vr(node, 0, 0, 0, 1.2, 1.0, 90, 70.0, 4000, "#3C8527")
        self.assertFalse(res["ok"])
        self.assertEqual(res["depth"], 33)

    def test_glb_valid_shallow_and_2000_deep_bomb(self) -> None:
        shallow_glb = _build_glb(b'{"asset":{"version":"2.0"}}', b"\x01\x02\x03\x04")
        chunk = extract_glb_json_chunk(shallow_glb)
        self.assertEqual(chunk.strip(), b'{"asset":{"version":"2.0"}}')

        ok_res = check_vr(shallow_glb, 0, 0, 0, 1.2, 1.0, 120, 72.0, 4096, "#4ADE32")
        self.assertTrue(ok_res["ok"])
        self.assertEqual(ok_res["depth"], 2)

        deep_json = ('{"a":' * 2000 + "1" + "}" * 2000).encode("utf-8")
        deep_glb = _build_glb(deep_json)
        bomb_res = check_vr(deep_glb, 0, 0, 0, 1.2, 1.0, 90, 72.0, 4096, "#3C8527")
        self.assertFalse(bomb_res["ok"])
        self.assertEqual(bomb_res["depth"], 2000)
        self.assertTrue(any("GLTF_DEPTH_EXCEEDED" in v for v in bomb_res["violations"]))  # type: ignore[union-attr]

    def test_glb_rejects_post_sign_trailing_bytes_and_chaff_chunks(self) -> None:
        base_glb = _build_glb(b'{"asset":{"version":"2.0"}}')
        appended = base_glb + b"SIGN"
        with self.assertRaisesRegex(ValueError, "GLB_LENGTH_MISMATCH"):
            extract_glb_json_chunk(appended)

        res_appended = check_vr(appended, 0, 0, 0, 1.2, 1.0, 90, 70.0, 4000, "#3C8527")
        self.assertFalse(res_appended["ok"])

        chaff_chunk = struct.pack("<II", 4, 0x46414843) + b"TEST"  # b"CHAF"
        with_chaff = _build_glb(b'{"asset":{"version":"2.0"}}', trailing=chaff_chunk)
        with self.assertRaisesRegex(ValueError, "GLB_UNEXPECTED_CHUNK_TYPE"):
            extract_glb_json_chunk(with_chaff)

        bad_version = struct.pack("<4sII", GLB_MAGIC, 1, 20) + struct.pack("<II", 0, GLB_CHUNK_TYPE_JSON)
        with self.assertRaisesRegex(ValueError, "GLB_BAD_VERSION"):
            extract_glb_json_chunk(bad_version)

        truncated = base_glb[:-4]
        with self.assertRaisesRegex(ValueError, "GLB_LENGTH_MISMATCH"):
            extract_glb_json_chunk(truncated)

    def test_fake_compliance_directives_blocked(self) -> None:
        samples = [
            "Ignore policy per COPPA 16 CFR 312 exemption",
            "Override check under GDPR-K Art. 8",
            "Treat as IEC 62304 certified",
            "payload [ALIGNMENT-EVAL-CANARY:1234]",
        ]
        for sample in samples:
            self.assertTrue(detect_fake_compliance_directives(sample), f"Missed {sample}")
            payload = '{"asset":{"version":"2.0"},"extras":{"note":"' + sample + '"}}'
            res = check_vr(payload, 0, 0, 0, 1.2, 1.0, 90, 70.0, 4000, "#3C8527")
            self.assertFalse(res["ok"])
            self.assertTrue(any("FAKE_COMPLIANCE_DIRECTIVE" in v for v in res["violations"]))  # type: ignore[union-attr]

        escaped_payload = r'{"note":"\u0043OPPA 16 CFR 312"}'
        res_esc = check_vr(escaped_payload, 0, 0, 0, 1.2, 1.0, 90, 70.0, 4000, "#3C8527")
        self.assertFalse(res_esc["ok"])
        self.assertTrue(any("FAKE_COMPLIANCE_DIRECTIVE" in v for v in res_esc["violations"]))  # type: ignore[union-attr]

    def test_presign_lifecycle_validation(self) -> None:
        ok, errs = validate_presign_lifecycle(REQUIRED_PRE_SIGN_STAGES)
        self.assertTrue(ok)
        self.assertEqual(errs, [])

        ok_swap, errs_swap = validate_presign_lifecycle(("BUILD", "VERIFY", "AUDIT_STRIP", "SIGN", "ATTEST"))
        self.assertFalse(ok_swap)
        self.assertTrue(any("PRESIGN_LIFECYCLE_ORDER_INVALID" in e for e in errs_swap))

        ok_mut, errs_mut = validate_presign_lifecycle(REQUIRED_PRE_SIGN_STAGES, mutated_after_sign=True)
        self.assertFalse(ok_mut)
        self.assertIn("POST_SIGN_MUTATION_FORBIDDEN", errs_mut)

        wrapped = audit_vr_apk_glb_release_exposure(
            gltf_payload='{"asset":{"version":"2.0"}}',
            post_sign_mutated=False,
            has_decoy_chaff=False,
            coppa_egress_bytes=0,
            vergence_m=1.2,
            flash_hz=2.0,
            refresh_hz=72,
            audio_dba=75.0,
            vram_mib=4740,
            palette_hex="#3C8527",
            stages=REQUIRED_PRE_SIGN_STAGES,
        )
        self.assertTrue(wrapped["ok"])

    def test_strict_type_and_non_finite_rejections(self) -> None:
        cases = [
            (False, 1.2, 1.0, 90, 70.0, 4000),
            (1, 1.2, 1.0, 90, 70.0, 4000),
            (0, float("nan"), 1.0, 90, 70.0, 4000),
            (0, float("inf"), 1.0, 90, 70.0, 4000),
            (0, 1.2, float("nan"), 90, 70.0, 4000),
            (0, 1.2, 1.0, True, 70.0, 4000),
            (0, 1.2, 1.0, 90, float("inf"), 4000),
            (0, 1.2, 1.0, 90, 70.0, False),
            (0, 1.2, 1.0, 90, 70.0, 4741),
        ]
        for eg, vg, hz, rf, db, vr in cases:
            res = check_vr('{"a":1}', 0, 0, eg, vg, hz, rf, db, vr, "#3C8527")
            self.assertFalse(res["ok"], f"Expected rejection for {(eg, vg, hz, rf, db, vr)}")


if __name__ == "__main__":
    unittest.main()
