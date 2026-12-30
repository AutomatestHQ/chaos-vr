# SPDX-License-Identifier: MIT
"""Cross-platform Android + iOS persistence, reconnect, Open-With, back-nav, diagnostics,
and 120Hz VR safety parity E2E contract tests (#106, #98, #101, #102, #103, #104)."""

from __future__ import annotations

import math
import sys
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
ANDROID_NS = "{http://schemas.android.com/apk/res/android}"
sys.path.insert(0, str(ROOT / "tools" / "rog-baker"))

from chaos_vr_baker.byte_cap_stereo_capture_guard import validate_stereo_byte_cap_capture
from chaos_vr_baker.cinema_realtime_ou3d_and_surround_governor import validate_cinema_media_pipeline
from chaos_vr_baker.strata_pcvr_vram_co_residency_planner import plan_pcvr_strata_co_residency
from chaos_vr_baker.vr_comfort_and_shader_gate_tamper_guard import (
    W8SafetyConfig,
    audit_vr_comfort_and_shader_gate,
    load_w8_config,
)
from chaos_vr_baker.vr_trajectory_simulation_and_comfort_judge import VrFrameSpan, judge_vr_comfort_trajectory


class CrossPlatformPersistenceAndVrParityE2ETest(unittest.TestCase):
    def test_android_manifest_wires_boot_update_open_with_predictive_back_and_coppa(self) -> None:
        manifest_path = ROOT / "app/src/main/AndroidManifest.xml"
        tree = ET.fromstring(manifest_path.read_text(encoding="utf-8"))

        perms = {p.attrib.get(f"{ANDROID_NS}name", "") for p in tree.findall("uses-permission")}
        self.assertIn("android.permission.RECEIVE_BOOT_COMPLETED", perms)
        self.assertIn("android.permission.ACCESS_NETWORK_STATE", perms)
        self.assertNotIn("android.permission.RECORD_AUDIO", perms)
        self.assertNotIn("android.permission.CAMERA", perms)

        app = tree.find("application")
        self.assertIsNotNone(app)
        assert app is not None
        self.assertEqual(app.attrib.get(f"{ANDROID_NS}allowBackup"), "false")
        self.assertEqual(app.attrib.get(f"{ANDROID_NS}usesCleartextTraffic"), "false")
        self.assertEqual(app.attrib.get(f"{ANDROID_NS}appCategory"), "video")
        self.assertEqual(app.attrib.get(f"{ANDROID_NS}enableOnBackInvokedCallback"), "true")

        # #106: BOOT_COMPLETED & MY_PACKAGE_REPLACED receiver wired
        receivers = app.findall("receiver")
        reconnect_rx = [r for r in receivers if r.attrib.get(f"{ANDROID_NS}name") == ".media.CompanionReconnectReceiver"]
        self.assertEqual(len(reconnect_rx), 1)
        rx_actions = {
            a.attrib.get(f"{ANDROID_NS}name", "")
            for a in reconnect_rx[0].findall("./intent-filter/action")
        }
        self.assertIn("android.intent.action.BOOT_COMPLETED", rx_actions)
        self.assertIn("android.intent.action.MY_PACKAGE_REPLACED", rx_actions)

        # #101: Local-only COPPA-safe Open-With CinemaPlayerActivity alias (0 cleartext http filters)
        aliases = app.findall("activity-alias")
        cinema_alias = [a for a in aliases if a.attrib.get(f"{ANDROID_NS}name") == ".media.CinemaPlayerActivity"]
        self.assertEqual(len(cinema_alias), 1)
        filters = cinema_alias[0].findall("intent-filter")
        self.assertGreaterEqual(len(filters), 2)
        raw_xml = manifest_path.read_text(encoding="utf-8")
        self.assertIn('android:mimeType="application/octet-stream"', raw_xml)
        self.assertIn('android:pathSuffix=".mkv"', raw_xml)
        self.assertIn('android:pathSuffix=".mp4"', raw_xml)
        self.assertNotIn('android:scheme="http"', raw_xml)

    def test_main_activity_live_wiring_for_106_101_102_103(self) -> None:
        main_kt = (ROOT / "app/src/main/java/org/automatest/chaosvr/MainActivity.kt").read_text(encoding="utf-8")
        # #106 NetworkCallback -> CompanionCatalogCoordinator
        self.assertIn("ConnectivityManager.NetworkCallback", main_kt)
        self.assertIn("registerDefaultNetworkCallback", main_kt)
        self.assertIn("companionCatalogCoordinator.onNetworkSwitch", main_kt)
        self.assertIn("@Volatile private var companionClient", main_kt)
        # #101 Open-With ACTION_VIEW Direct-to-Cinema
        self.assertIn("CinemaMediaIntentAndFormatDetector.buildDirectCinemaLaunchPlan", main_kt)
        self.assertIn("handleIncomingViewIntent", main_kt)
        self.assertIn("isSafeExternalFilePath", main_kt)
        # #102 Predictive Back + One UI edge swipe + Caliber floating exit toast (0 OS Toast.makeText)
        self.assertIn("OnBackInvokedCallback", main_kt)
        self.assertIn("ChaosVrBackNavigationEngine.isQualifyingInwardEdgeSwipe", main_kt)
        self.assertIn("CaliberFloatingExitToastView", main_kt)
        self.assertNotIn("Toast.makeText", main_kt)
        # #103 Zero-PII Ring Logger + UncaughtExceptionHandler + ApplicationExitInfo + Diagnostics Sheet
        self.assertIn("ChaosVrDiagnosticRingLogger", main_kt)
        self.assertIn("getHistoricalProcessExitReasons", main_kt)
        self.assertIn("setProcessStateSummary", main_kt)
        self.assertIn("CaliberDiagnosticsSheetView", main_kt)

    def test_ios_persistence_reconnect_and_safety_parity_106_and_98(self) -> None:
        store_swift = (ROOT / "ios-player/ChaosVR/Companion/CompanionPairingStore.swift").read_text(encoding="utf-8")
        self.assertIn("kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly", store_swift)
        self.assertIn("SecItemUpdate", store_swift)
        self.assertIn("errSecItemNotFound", store_swift)
        self.assertIn("percentEncodedQueryItems", store_swift)
        self.assertIn("NSLock", store_swift)
        self.assertIn("CinemaPreferencesMirror", store_swift)

        ctrl_swift = (ROOT / "ios-player/ChaosVR/Companion/CompanionReconnectController.swift").read_text(encoding="utf-8")
        self.assertIn("NWPathMonitor", ctrl_swift)
        self.assertIn("deinit", ctrl_swift)
        self.assertIn("wasOffline", ctrl_swift)
        self.assertIn("phase == .active", ctrl_swift)
        self.assertIn("usesInterfaceType(.cellular)", ctrl_swift)
        self.assertIn("usesInterfaceType(.wifi)", ctrl_swift)

        safety_swift = (ROOT / "ios-player/ChaosVR/Safety/IosSafetyParity.swift").read_text(encoding="utf-8")
        self.assertIn("coppaZeroMicrophone = true", safety_swift)
        self.assertIn("restSanctuarySkippable: Bool = false", safety_swift)
        self.assertIn("interactiveDismissDisabled(true)", safety_swift)
        self.assertIn("maxStereoDisparityDeg: Double = 1.5", safety_swift)
        self.assertIn("maxWcagFlashHz: Double = 3.0", safety_swift)
        self.assertIn("maxAcousticDba: Double = 82.0", safety_swift)

        # #113: Native xtool SwiftPM iOS package, @main entrypoint & zero-macro Info.xtool.plist
        pkg_swift = (ROOT / "ios-player/Package.swift").read_text(encoding="utf-8")
        self.assertIn('.library(\n            name: "ChaosVRApp"', pkg_swift)
        self.assertNotIn(".executable(", pkg_swift)
        xtool_yml = (ROOT / "ios-player/xtool.yml").read_text(encoding="utf-8")
        self.assertIn("bundleID: org.automatest.chaosvr", xtool_yml)
        self.assertIn("product: ChaosVRApp", xtool_yml)
        app_swift = (ROOT / "ios-player/Sources/ChaosVRApp/ChaosVRApp.swift").read_text(encoding="utf-8")
        self.assertIn("@main", app_swift)
        self.assertIn("struct ChaosVRApp: App", app_swift)
        plist_raw = (ROOT / "ios-player/Support/Info.xtool.plist").read_text(encoding="utf-8")
        self.assertIn("<string>iphoneos</string>", plist_raw)
        self.assertNotIn("$(", plist_raw)
        self.assertNotIn("NSMicrophoneUsageDescription", plist_raw)
        self.assertNotIn("NSCameraUsageDescription", plist_raw)
        self.assertNotIn("NSUserTrackingUsageDescription", plist_raw)

    def test_ou3d_shader_symmetry_highp_uv_and_title_case_brand(self) -> None:
        shader = (ROOT / "native/shaders/ou3d_dibr_framefill_vsr.frag").read_text(encoding="utf-8")
        self.assertIn("#version 320 es", shader)
        self.assertIn("SPDX-License-Identifier: MIT", shader)
        self.assertIn("in highp vec2 vUv;", shader)
        self.assertIn("W8_MAX_DISPARITY_UV_96FOV", shader)
        self.assertIn("eyeLocalV < 0.06 || eyeLocalV > 0.94", shader)

        strings_xml = (ROOT / "app/src/main/res/values/strings.xml").read_text(encoding="utf-8")
        self.assertIn('<string name="app_name">Chaos VR</string>', strings_xml)

    def test_all_python_safety_guards_reject_nan_and_negative_inputs(self) -> None:
        self.assertFalse(
            validate_stereo_byte_cap_capture("sbs", 1920, 1080, 1000, 2000, math.nan, math.nan, "rog_pcvr_90hz", -1).passed
        )
        base = W8SafetyConfig(1.5, 3.0, True, 4740, 60)
        self.assertFalse(audit_vr_comfort_and_shader_gate(("a",), ("a",), base, W8SafetyConfig(math.nan, 3.0, True, 4740, 60)).passed)
        with self.assertRaises(TypeError):
            load_w8_config({"max_disparity_deg": 1.5, "max_wcag_flash_hz": 3.0, "ou_seam_uv_clamp": "false", "max_rog_vram_mib": 4740, "min_fps_hz": 60})
        self.assertEqual(judge_vr_comfort_trajectory([VrFrameSpan("p", math.nan, "teleport", -5)])["verdict"], "FAIL")
        self.assertEqual(plan_pcvr_strata_co_residency(pcvr_active=True, vr_frame_time_ms=math.nan).mode, "OFFLOAD_OP13_ZERO_VRAM")
        bad_cmc = validate_cinema_media_pipeline(
            uri_filename="clip.mp4", mime_type="video/mp4", width=1920, height=2160, audio_channels=2,
            requested_divergence_uv=math.nan, flash_hz=math.nan, true_peak_dbtp=math.nan,
        )
        self.assertFalse(bad_cmc["ok"])
        self.assertFalse(bad_cmc["direct_cinema_inserted"])


if __name__ == "__main__":
    unittest.main()
