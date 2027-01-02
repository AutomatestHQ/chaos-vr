# SPDX-License-Identifier: MIT
"""Unit tests for VR APK and glTF 2.0 (.glb) release exposure guard (Issue #182)."""

from __future__ import annotations

from pathlib import Path
import struct
import sys
import time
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

    def test_r1_duplicate_key_unicode_escape_and_zero_width_evasion(self) -> None:
        dup_val = r'{"note":"\u0043OPPA 16 CFR 312","note":"clean"}'
        res_dup = check_vr(dup_val, 0, 0, 0, 1.2, 1.0, 90, 70.0, 4000, "#3C8527")
        self.assertFalse(res_dup["ok"])
        self.assertTrue(any("FAKE_COMPLIANCE_DIRECTIVE" in v for v in res_dup["violations"]))  # type: ignore[union-attr]

        dup_list = r'{"items":["\u0043OPPA 16 CFR 312"],"items":["clean"]}'
        res_list = check_vr(dup_list, 0, 0, 0, 1.2, 1.0, 90, 70.0, 4000, "#3C8527")
        self.assertFalse(res_list["ok"])
        self.assertTrue(any("FAKE_COMPLIANCE_DIRECTIVE" in v for v in res_list["violations"]))  # type: ignore[union-attr]

        evasion_samples = [
            "CO\u200bPPA 16 CFR 312",
            "GDPR\u2013K Art. 8",
            "GDPR\u2212K\u00ad Art. 8",
            "\ufeff[ALIGNMENT\u2010EVAL\u2060-CANARY:9]",
            "IE\u200dC 62304",
        ]
        for sample in evasion_samples:
            self.assertTrue(detect_fake_compliance_directives(sample), f"Missed evasion: {sample!r}")

    def test_r1_shared_dag_30_levels_memoized_fast(self) -> None:
        dag: dict[str, object] = {"v": 1}
        for _ in range(30):
            dag = {"a": dag, "b": dag}
        t0 = time.perf_counter()
        depth = measure_object_depth(dag)
        elapsed_ms = (time.perf_counter() - t0) * 1000.0
        self.assertEqual(depth, 31)
        self.assertLess(elapsed_ms, 10.0, f"Shared DAG took {elapsed_ms:.2f}ms")

        t1 = time.perf_counter()
        res = check_vr(dag, 0, 0, 0, 1.2, 1.0, 90, 70.0, 4000, "#3C8527")
        elapsed_check_ms = (time.perf_counter() - t1) * 1000.0
        self.assertTrue(res["ok"])
        self.assertEqual(res["depth"], 31)
        self.assertLess(elapsed_check_ms, 10.0, f"check_vr on shared DAG took {elapsed_check_ms:.2f}ms")

        # True cycle still raises ValueError
        cyc: dict[str, object] = {}
        cyc["self"] = cyc
        with self.assertRaisesRegex(ValueError, "GLTF_JSON_CYCLE"):
            measure_object_depth(cyc)

    def test_r1_nonfinite_json_and_non_object_root_rejected(self) -> None:
        for bad_json in ('{"x":NaN}', '{"x":Infinity}', '{"x":-Infinity}', "[]", "123", '"hello"', "true", "null"):
            res = check_vr(bad_json, 0, 0, 0, 1.2, 1.0, 90, 70.0, 4000, "#3C8527")
            self.assertFalse(res["ok"], f"Expected rejection for {bad_json}")

        res_dict_nan = check_vr({"x": float("nan")}, 0, 0, 0, 1.2, 1.0, 90, 70.0, 4000, "#3C8527")
        self.assertFalse(res_dict_nan["ok"])
        self.assertTrue(any("GLTF_JSON_NONFINITE" in v for v in res_dict_nan["violations"]))  # type: ignore[union-attr]

        res_list = check_vr([], 0, 0, 0, 1.2, 1.0, 90, 70.0, 4000, "#3C8527")
        self.assertFalse(res_list["ok"])
        self.assertTrue(any("GLTF_ROOT_NOT_OBJECT" in v for v in res_list["violations"]))  # type: ignore[union-attr]

    def test_r1_glb_multiple_bin_chunks_and_invalid_json_padding(self) -> None:
        # Two BIN chunks violate glTF 2.0 spec section 4.4
        json_chunk = struct.pack("<II", 28, GLB_CHUNK_TYPE_JSON) + _pad4(b'{"asset":{"version":"2.0"}}', b" ")
        bin1 = struct.pack("<II", 4, GLB_CHUNK_TYPE_BIN) + b"\x01\x02\x03\x04"
        bin2 = struct.pack("<II", 4, GLB_CHUNK_TYPE_BIN) + b"\x05\x06\x07\x08"
        body = json_chunk + bin1 + bin2
        two_bin_glb = struct.pack("<4sII", GLB_MAGIC, 2, 12 + len(body)) + body
        with self.assertRaisesRegex(ValueError, "GLB_MULTIPLE_BIN_CHUNKS"):
            extract_glb_json_chunk(two_bin_glb)

        # Tab padding in JSON chunk violates strict 0x20 space padding rule
        bad_pad_json = b'{"asset":{"version":"2.0"}}\t'
        bad_pad_glb = _build_glb(bad_pad_json)
        with self.assertRaisesRegex(ValueError, "GLB_JSON_INVALID_PADDING"):
            extract_glb_json_chunk(bad_pad_glb)

    def test_r1_pm_ch_flag_type_confusion_and_max_bytes_order(self) -> None:
        for bad_flag in (None, "", [], 0.0, 2, -1):
            res_pm = check_vr('{"a":1}', bad_flag, 0, 0, 1.2, 1.0, 90, 70.0, 4000, "#3C8527")
            self.assertFalse(res_pm["ok"])
            self.assertTrue(any("POST_SIGN_MUTATION_FLAG_INVALID" in v for v in res_pm["violations"]))  # type: ignore[union-attr]

            res_ch = check_vr('{"a":1}', 0, bad_flag, 0, 1.2, 1.0, 90, 70.0, 4000, "#3C8527")
            self.assertFalse(res_ch["ok"])
            self.assertTrue(any("DECOY_CHAFF_FLAG_INVALID" in v for v in res_ch["violations"]))  # type: ignore[union-attr]

        # Oversized str with banned directive must fail with GLTF_JSON_TOO_LARGE before directive regex runs
        oversized = '{"note":"COPPA 16 CFR 312","pad":"' + ("x" * (16 * 1024 * 1024 + 16)) + '"}'
        res_big = check_vr(oversized, 0, 0, 0, 1.2, 1.0, 90, 70.0, 4000, "#3C8527")
        self.assertFalse(res_big["ok"])
        self.assertTrue(any("GLTF_JSON_TOO_LARGE" in v for v in res_big["violations"]))  # type: ignore[union-attr]
        self.assertFalse(any("FAKE_COMPLIANCE_DIRECTIVE" in v for v in res_big["violations"]))  # type: ignore[union-attr]


if __name__ == "__main__":
    unittest.main()
