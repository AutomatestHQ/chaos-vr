# SPDX-License-Identifier: MIT
"""Unit tests for Chaos VR CI gates (brand/icon, SPDX/LGPL/GL, COPPA, CAS)."""
from __future__ import annotations

import hashlib
import json
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "scripts/ci"))

import check_brand_palette  # noqa: E402
import check_cleanroom_spdx  # noqa: E402
import check_coppa_zero_egress  # noqa: E402
import verify_cas_manifest  # noqa: E402


class CiGatesTest(unittest.TestCase):
    def _seed_valid_brand_tree(self, root: Path) -> None:
        (root / "app/src/main/res/values").mkdir(parents=True, exist_ok=True)
        (root / "app/src/main/res/drawable").mkdir(parents=True, exist_ok=True)
        (root / "docs/brand").mkdir(parents=True, exist_ok=True)
        (root / "app/src/main/res/values/colors.xml").write_text(
            '<!-- SPDX-License-Identifier: MIT -->\n'
            '<resources>'
            '<color name="a">#0F172A</color><color name="b">#64748B</color>'
            '<color name="c">#FFFFFF</color><color name="d">#3C8527</color>'
            '<color name="e">#4ADE32</color></resources>\n',
            encoding="utf-8",
        )
        (root / "app/src/main/res/drawable/ic_launcher_background.xml").write_text(
            '<vector xmlns:android="http://schemas.android.com/apk/res/android" '
            'android:width="108dp" android:height="108dp" android:viewportWidth="108" android:viewportHeight="108">'
            '<path android:fillColor="#FFFFFF" android:pathData="M0,0H108V108H0Z"/></vector>\n',
            encoding="utf-8",
        )
        (root / "app/src/main/res/drawable/ic_launcher_foreground.xml").write_text(
            '<vector xmlns:android="http://schemas.android.com/apk/res/android" '
            'android:width="108dp" android:height="108dp" android:viewportWidth="108" android:viewportHeight="108">'
            '<path android:fillColor="#526378" android:pathData="M34.875,32.625L73.125,32.625L77.625,37.125L77.625,40.5L69.75,40.5L67.5,38.25L40.5,38.25L38.25,40.5L30.375,40.5L30.375,37.125Z"/>'
            '<path android:fillColor="#00335C" android:pathData="M34.875,75.375L73.125,75.375L77.625,70.875L77.625,67.5L69.75,67.5L67.5,69.75L40.5,69.75L38.25,67.5L30.375,67.5L30.375,70.875Z"/>'
            '<path android:fillColor="#3C8527" android:pathData="M42.1875,42.1875L65.8125,42.1875L72,48.375L72,59.625L65.8125,65.8125L42.1875,65.8125L36,59.625L36,48.375Z"/>'
            '<path android:fillColor="#4ADE32" android:pathData="M54 48 L60 54 L54 60 L48 54 Z"/></vector>\n',
            encoding="utf-8",
        )
        (root / "app/src/main/res/drawable/ic_launcher_monochrome.xml").write_text(
            '<vector xmlns:android="http://schemas.android.com/apk/res/android" '
            'android:width="108dp" android:height="108dp" android:viewportWidth="108" android:viewportHeight="108">'
            '<path android:fillColor="#0F172A" android:pathData="M44 44 H64 V64 H44 Z M48 58 H58 V48 H48 Z"/></vector>\n',
            encoding="utf-8",
        )
        (root / "docs/brand/mark.svg").write_text(
            '<svg xmlns="http://www.w3.org/2000/svg" width="108" height="108" viewBox="0 0 108 108" data-geometry="caliber-v1">'
            '<path fill="#3C8527" d="M 44 44 H 64 V 64 H 44 Z"/></svg>\n',
            encoding="utf-8",
        )

    def test_brand_rejects_sapphire_and_legacy_hex_and_oversized_icon(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            self._seed_valid_brand_tree(root)
            self.assertEqual(check_brand_palette.audit_repo(root), [])

            bad_file = root / "Sample.kt"
            bad_file.write_text('val x = "#005596"\nval y = "#06080D"\n', encoding="utf-8")
            findings = check_brand_palette.audit_repo(root)
            self.assertTrue(any("#005596" in f for f in findings))
            self.assertTrue(any("#06080D" in f for f in findings))
            bad_file.unlink()

            fg = root / "app/src/main/res/drawable/ic_launcher_foreground.xml"
            fg.write_text(
                '<vector xmlns:android="http://schemas.android.com/apk/res/android" '
                'android:width="108dp" android:height="108dp" android:viewportWidth="108" android:viewportHeight="108">'
                '<path android:fillColor="#3C8527" android:pathData="M20 54 H88 V60 H20 Z"/>'
                '<path android:fillColor="#4ADE32" android:pathData="M54 50 L58 54 L54 58 L50 54 Z"/></vector>\n',
                encoding="utf-8",
            )
            self.assertTrue(any("31.00dp" in f for f in check_brand_palette.audit_repo(root)))

    def test_brand_enforces_wcag_framing_on_garnet_dark(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            self._seed_valid_brand_tree(root)
            (root / "Bad.kt").write_text('val bg = "#0F172A"\nval err = "#C4162A"\n', encoding="utf-8")
            self.assertTrue(any("SC 1.4.11" in f for f in check_brand_palette.audit_repo(root)))

    def test_spdx_rejects_gpl_glfinish_and_ml_weight(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            (root / "bad.sh").write_text("# SPDX-License-Identifier: MIT\n./configure --enable-gpl\n", encoding="utf-8")
            (root / "bad.cpp").write_text("// SPDX-License-Identifier: MIT\nvoid f(){ glFinish(); }\n", encoding="utf-8")
            (root / "depth.tflite").write_bytes(b"fake")
            findings = check_cleanroom_spdx.audit_repo(root)
            self.assertTrue(any("GPL/nonfree" in f for f in findings))
            self.assertTrue(any("glFinish" in f for f in findings))
            self.assertTrue(any(".tflite" in f for f in findings))

    def test_spdx_byoa_allowlist_only_exempts_ip_tokens(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            byoa = root / "native/include/chaosvr/voxel_survival_sim.hpp"
            byoa.parent.mkdir(parents=True)
            byoa.write_text(
                "// SPDX-License-Identifier: MIT\n// minecraft --enable-gpl\nvoid f(){ glFinish(); }\n",
                encoding="utf-8",
            )
            no_spdx = root / "tools/rog-baker/chaos_vr_baker/vivecraft_rog_streamer.py"
            no_spdx.parent.mkdir(parents=True)
            no_spdx.write_text("pass\n", encoding="utf-8")
            (root / "leak.cvrmc").write_bytes(b"fake")
            other = root / "core-worlds/Other.kt"
            other.parent.mkdir(parents=True)
            other.write_text("// SPDX-License-Identifier: MIT\nval s = \"creeper\"\n", encoding="utf-8")
            findings = check_cleanroom_spdx.audit_repo(root)
            self.assertFalse(any("voxel_survival_sim.hpp: forbidden pattern (Mojang/Minecraft" in f for f in findings))
            self.assertTrue(any("voxel_survival_sim.hpp: forbidden pattern (blocking glFinish" in f for f in findings))
            self.assertTrue(any("voxel_survival_sim.hpp: forbidden pattern (GPL/nonfree" in f for f in findings))
            self.assertTrue(any("vivecraft_rog_streamer.py: missing SPDX-License-Identifier: MIT" in f for f in findings))
            self.assertTrue(any("leak.cvrmc: committed binary artifact banned" in f for f in findings))
            self.assertTrue(any("Other.kt: forbidden pattern (Mojang/Minecraft" in f for f in findings))
        for rel in check_cleanroom_spdx.ALLOW_BYOA_REF_FILES:
            self.assertTrue((ROOT / rel).is_file(), f"Missing allowlisted BYOA path: {rel}")

    def test_coppa_rejects_camera_and_ad_sdk(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            (root / "app/src/main/res/xml").mkdir(parents=True)
            (root / "app/src/main/res/xml/network_security_config.xml").write_text(
                '<network-security-config><base-config cleartextTrafficPermitted="false"><trust-anchors /></base-config></network-security-config>\n',
                encoding="utf-8",
            )
            (root / "app/src/main/AndroidManifest.xml").write_text(
                '<manifest xmlns:android="http://schemas.android.com/apk/res/android">'
                '<uses-permission android:name="android.permission.CAMERA" />'
                '<application android:allowBackup="false" android:usesCleartextTraffic="false" '
                'android:networkSecurityConfig="@xml/network_security_config" /></manifest>\n',
                encoding="utf-8",
            )
            (root / "app/build.gradle.kts").write_text('implementation("com.google.firebase:firebase-analytics")\n', encoding="utf-8")
            findings = check_coppa_zero_egress.audit_repo(root)
            self.assertTrue(any("CAMERA" in f for f in findings))
            self.assertTrue(any("firebase" in f for f in findings))

    def test_cas_rejects_tamper_traversal_and_oversize(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            obj_dir = root / "objects"
            obj_dir.mkdir()
            payload = b'{"ok":true}'
            (obj_dir / "w.json").write_bytes(payload)
            good_sha = hashlib.sha256(payload).hexdigest()

            manifest = root / "cas_manifest.json"
            manifest.write_text(json.dumps({
                "version": 1,
                "max_bytes": 157286400,
                "objects": [{"id": "w", "path": "objects/w.json", "sha256": good_sha, "bytes": len(payload), "license": "CC0-1.0"}],
            }), encoding="utf-8")
            self.assertEqual(verify_cas_manifest.verify_manifest(manifest), [])

            manifest.write_text(json.dumps({
                "version": 1,
                "max_bytes": 157286400,
                "objects": [{"id": "w", "path": "objects/w.json", "sha256": "0" * 64, "bytes": len(payload), "license": "CC0-1.0"}],
            }), encoding="utf-8")
            self.assertTrue(any("sha256 mismatch" in f for f in verify_cas_manifest.verify_manifest(manifest)))

            manifest.write_text(json.dumps({
                "version": 1,
                "max_bytes": 5,
                "objects": [{"id": "w", "path": "../escape.json", "sha256": good_sha, "bytes": len(payload), "license": "CC0-1.0"}],
            }), encoding="utf-8")
            findings = verify_cas_manifest.verify_manifest(manifest)
            self.assertTrue(any("path traversal" in f for f in findings))


    def test_brand_rejects_narrow_rail_to_ring_moat_and_legacy_hex_in_swift(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            self._seed_valid_brand_tree(root)
            self.assertEqual(check_brand_palette.audit_repo(root), [])

            # Inject narrow 2.0dp rail-to-ring moat (< 3.9375dp floor)
            fg = root / "app/src/main/res/drawable/ic_launcher_foreground.xml"
            fg.write_text(
                '<vector xmlns:android="http://schemas.android.com/apk/res/android" '
                'android:width="108dp" android:height="108dp" android:viewportWidth="108" android:viewportHeight="108">'
                '<path android:fillColor="#526378" android:pathData="M34.875,34.5L73.125,34.5L77.625,38L77.625,40.5L69.75,40.5L67.5,40.1875L40.5,40.1875L38.25,40.5L30.375,40.5L30.375,38Z"/>'
                '<path android:fillColor="#00335C" android:pathData="M34.875,75.375L73.125,75.375L77.625,70.875L77.625,67.5L69.75,67.5L67.5,69.75L40.5,69.75L38.25,67.5L30.375,67.5L30.375,70.875Z"/>'
                '<path android:fillColor="#3C8527" android:pathData="M42.1875,42.1875L65.8125,42.1875L72,48.375L72,59.625L65.8125,65.8125L42.1875,65.8125L36,59.625L36,48.375Z"/>'
                '<path android:fillColor="#4ADE32" android:pathData="M54 48 L60 54 L54 60 L48 54 Z"/></vector>\n',
                encoding="utf-8",
            )
            moat_findings = check_brand_palette.audit_repo(root)
            self.assertTrue(any("rail_to_ring_moat_dp" in f for f in moat_findings), moat_findings)

            # Reset valid tree and verify 33rd legacy hex (#F2F7FC) rejected in Swift source
            self._seed_valid_brand_tree(root)
            bad_swift = root / "Sample.swift"
            bad_swift.write_text('let bg = "#F2F7FC"\n', encoding="utf-8")
            swift_findings = check_brand_palette.audit_repo(root)
            self.assertTrue(any("#F2F7FC" in f for f in swift_findings), swift_findings)

            # Verify Zero-CLS SVG missing width/height fails
            bad_swift.unlink()
            (root / "docs/brand/mark.svg").write_text(
                '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 108 108" data-geometry="caliber-v1">'
                '<path fill="#3C8527" d="M 44 44 H 64 V 64 H 44 Z"/></svg>\n',
                encoding="utf-8",
            )
            svg_findings = check_brand_palette.audit_repo(root)
            self.assertTrue(any("Zero-CLS" in f for f in svg_findings), svg_findings)

            # Verify 8-digit ARGB / 0xFFL Kotlin typed hex bypasses, nested target/, truncated path H, and manifest traversal fail
            self._seed_valid_brand_tree(root)
            nested_kt = root / "app/src/main/java/org/automatest/target/ArgbLeak.kt"
            nested_kt.parent.mkdir(parents=True, exist_ok=True)
            nested_kt.write_text("const val X = 0xFF005596L\nconst val Y = \"#FF06080D\"\n", encoding="utf-8")
            (root / "docs/brand/brand-manifest.json").write_text(
                json.dumps({
                    "canonicalName": "Chaos VR",
                    "adaptiveIconMetrics": {"safeZoneLimitDp": 31.0, "maxVertexRadiusDp": 29.03, "railToRingMoatDp": 3.9375},
                    "files": {"../escape.txt": {"sha256": "0" * 64}},
                }),
                encoding="utf-8",
            )
            (root / "app/src/main/res/drawable/ic_launcher_monochrome.xml").write_text(
                '<vector xmlns:android="http://schemas.android.com/apk/res/android" '
                'android:width="108dp" android:height="108dp" android:viewportWidth="108" android:viewportHeight="108">'
                '<path android:fillColor="#0F172A" android:pathData="M44 44 H"/></vector>\n',
                encoding="utf-8",
            )
            hardened = check_brand_palette.audit_repo(root)
            self.assertTrue(any("ArgbLeak.kt" in f and "#005596" in f for f in hardened), hardened)
            self.assertTrue(any("path traversal" in f for f in hardened), hardened)
            self.assertTrue(any("H:truncated" in f for f in hardened), hardened)

    def test_brand_rejects_multicolor_opaque_overpaint_in_monochrome(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            self._seed_valid_brand_tree(root)
            (root / "app/src/main/res/drawable/ic_launcher_monochrome.xml").write_text(
                '<vector xmlns:android="http://schemas.android.com/apk/res/android" '
                'android:width="108dp" android:height="108dp" android:viewportWidth="108" android:viewportHeight="108">'
                '<path android:fillColor="#0F172A" android:pathData="M44 44 H64 V64 H44 Z"/>'
                '<path android:fillColor="#FFFFFF" android:pathData="M48 48 H58 V58 H48 Z"/></vector>\n',
                encoding="utf-8",
            )
            findings = check_brand_palette.audit_repo(root)
            self.assertTrue(any("monochrome layer must use a single alpha-mask fill color" in f for f in findings))

    def test_copy_remote_play_shaders_task_fails_closed_on_missing_frag(self) -> None:
        repo_root = Path(__file__).resolve().parents[1]
        build_kts = (repo_root / "app/build.gradle.kts").read_text(encoding="utf-8")
        self.assertIn("abstract val expectedShaderNames: ListProperty<String>", build_kts)
        self.assertIn("Missing required remote play shader file(s)", build_kts)
        self.assertIn("CopyRemotePlayShadersTask requires at least one expected .frag shader", build_kts)
        for shader in (
            "native/shaders/sgsr_v1_oes_4k.frag",
            "native/shaders/panini_180_arena.frag",
            "native/shaders/ou3d_dibr_framefill_vsr.frag",
        ):
            self.assertTrue((repo_root / shader).is_file(), f"Required shader missing: {shader}")


if __name__ == "__main__":
    unittest.main()
