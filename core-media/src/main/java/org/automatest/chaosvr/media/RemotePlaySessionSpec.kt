// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.media

enum class RemotePlayTargetApp(
  val packageName: String, val displayName: String,
  val allowsScreenCaptureInGameplay: Boolean, val supportsThirdPartyGamepads: Boolean, val maxBitrateKbps: Int,
) {
  PXPLAY("psplay.grill.com", "PXPlay", true, true, 100_000),
  PS_REMOTE_PLAY("com.playstation.remoteplay", "PS Remote Play", false, false, 15_000),
  PS_REMOTE_PLAY_TV("com.playstation.remoteplay.tv", "PS Remote Play (TV)", false, false, 15_000),
  ROG_COMPANION_RELAY("org.automatest.chaosvr.companion", "ROG Companion Relay", true, true, 100_000);
  companion object {
    fun fromPackage(pkg: String?): RemotePlayTargetApp? =
      entries.firstOrNull { it.packageName.equals(pkg?.trim(), ignoreCase = true) }
  }
}

enum class RemotePlayIngestTier { SHIZUKU_VIRTUAL_DISPLAY, ANDROID14_SINGLE_APP_PROJECTION, ROG_COMPANION_STREAM, UNAVAILABLE_NEEDS_INSTALL }

enum class RemotePlayImmersiveMode(val nativeCode: Int, val label: String) {
  CINEMA_2D_CURVED(0, "2D Curved Theater"), STEREO_3D_REALTIME(1, "3D Realtime Depth"),
  STEREO_3D_HALF_SBS(2, "3D Half-SBS"), STEREO_3D_FULL_SBS(3, "3D Full-SBS"),
  STEREO_3D_TOP_BOTTOM(4, "3D Top-Bottom"), VR_180_PANINI_DOME(5, "VR 180 Panini Dome"),
  VR_360_EQUIRECT(6, "VR 360 Sphere"), VR_360_HORIZON_ARENA(7, "360 Surround Arena"),
}

enum class RemotePlayUpscaleTier(val nativeCode: Int, val label: String) {
  BALANCED_4K_SGSR1(0, "4K SGSR v1"), ULTRA_4K_SGSR_CAS(1, "4K Ultra SGSR+CAS"), ECO_QHD_CATMULL_CAS(2, "Eco QHD+"),
}

enum class PlayStationControllerModel(val vid: Int, val pid: Int, val label: String, val minOfficialSdk: Int) {
  DUALSENSE(0x054C, 0x0CE6, "DualSense", 31), DUALSENSE_EDGE(0x054C, 0x0DF2, "DualSense Edge", 34),
  DUALSHOCK_4_V2(0x054C, 0x09CC, "DualShock 4", 29), GENERIC_GAMEPAD(0, 0, "XInput/HID Gamepad", 29);
  companion object {
    fun identify(vid: Int, pid: Int): PlayStationControllerModel =
      entries.firstOrNull { it.vid == vid && it.pid == pid } ?: GENERIC_GAMEPAD
  }
}

data class RemotePlayPreflightReport(
  val selectedTarget: RemotePlayTargetApp, val ingestTier: RemotePlayIngestTier,
  val controllerModel: PlayStationControllerModel, val accessibilityConflictWarning: String?,
  val radioCoexistenceHint: String?, val flagSecureRiskWarning: String?,
  val parentApproved: Boolean, val audioLoopbackAvailable: Boolean,
) {
  val canStartSession: Boolean get() = parentApproved && ingestTier != RemotePlayIngestTier.UNAVAILABLE_NEEDS_INSTALL
}

data class RemotePlaySessionConfig(
  val targetApp: RemotePlayTargetApp = RemotePlayTargetApp.PXPLAY,
  val immersiveMode: RemotePlayImmersiveMode = RemotePlayImmersiveMode.VR_180_PANINI_DOME,
  val upscaleTier: RemotePlayUpscaleTier = RemotePlayUpscaleTier.BALANCED_4K_SGSR1,
  val surround71Enabled: Boolean = true, val roomPresetIndex: Int = 1, val avSyncOffsetMs: Int = 120,
  val paniniD: Float = 0.85f, val domeHorizontalFovDeg: Float = 150.0f,
  val parallaxDeg: Float = 1.0f, val headAimGimbalEnabled: Boolean = false,
) {
  fun normalized(): RemotePlaySessionConfig = copy(
    roomPresetIndex = roomPresetIndex.coerceIn(0, 2), avSyncOffsetMs = snapAvSyncMs(avSyncOffsetMs),
    paniniD = if (paniniD.isFinite()) paniniD.coerceIn(0f, 1f) else 0.85f,
    domeHorizontalFovDeg = if (domeHorizontalFovDeg.isFinite()) domeHorizontalFovDeg.coerceIn(110f, 180f) else 150f,
    parallaxDeg = if (parallaxDeg.isFinite()) parallaxDeg.coerceIn(0f, 1.5f) else 1.0f,
  )
  companion object {
    fun snapAvSyncMs(rawMs: Int): Int {
      val c = rawMs.coerceIn(-100, 250)
      return ((if (c < 0) -1 else 1) * (((kotlin.math.abs(c) + 2) / 5) * 5)).coerceIn(-100, 250)
    }
  }
}

object RemotePlaySessionCoordinator {
  const val FLAG_SECURE_BLACK_FRAME_THRESHOLD = 45
  private val PERMITTED_DEPTH = mapOf(
    "depth-anything-v2-small-w8a16" to "Apache-2.0",
    "depth-anything-v2-small-fp16" to "Apache-2.0",
    "midas-v21-small-256" to "MIT",
  )

  fun isPermittedCleanRoomDepthModel(modelId: String?, spdxLicense: String?): Boolean {
    val id = modelId?.trim()?.lowercase() ?: return false
    val lic = spdxLicense?.trim()?.takeIf { it.isNotEmpty() } ?: return false
    if (id.contains("base") || id.contains("large") || id.contains("giant")) return false
    return PERMITTED_DEPTH[id] == lic
  }

  fun selectPreferredTarget(installed: Set<String>, companionRelayPaired: Boolean, preferred: RemotePlayTargetApp? = null): RemotePlayTargetApp? {
    if (preferred != null && (if (preferred == RemotePlayTargetApp.ROG_COMPANION_RELAY) companionRelayPaired else installed.contains(preferred.packageName))) return preferred
    return when {
      installed.contains(RemotePlayTargetApp.PXPLAY.packageName) -> RemotePlayTargetApp.PXPLAY
      companionRelayPaired -> RemotePlayTargetApp.ROG_COMPANION_RELAY
      installed.contains(RemotePlayTargetApp.PS_REMOTE_PLAY.packageName) -> RemotePlayTargetApp.PS_REMOTE_PLAY
      installed.contains(RemotePlayTargetApp.PS_REMOTE_PLAY_TV.packageName) -> RemotePlayTargetApp.PS_REMOTE_PLAY_TV
      else -> null
    }
  }

  fun evaluatePreflight(
    requestedTarget: RemotePlayTargetApp, installedPackages: Set<String>, androidSdkInt: Int,
    shizukuBinderReady: Boolean, companionRelayPaired: Boolean, parentWhitelisted: Boolean,
    controllerVendorId: Int, controllerProductId: Int, usbOtgConnected: Boolean,
    bluetoothHeadsetActive: Boolean, wifi5GhzOr6Ghz: Boolean, enabledAccessibilityServices: String?,
  ): RemotePlayPreflightReport {
    val ctrl = PlayStationControllerModel.identify(controllerVendorId, controllerProductId)
    val okPkg = if (requestedTarget == RemotePlayTargetApp.ROG_COMPANION_RELAY) companionRelayPaired else installedPackages.contains(requestedTarget.packageName)
    val tier = when {
      !okPkg -> RemotePlayIngestTier.UNAVAILABLE_NEEDS_INSTALL
      requestedTarget == RemotePlayTargetApp.ROG_COMPANION_RELAY -> RemotePlayIngestTier.ROG_COMPANION_STREAM
      shizukuBinderReady -> RemotePlayIngestTier.SHIZUKU_VIRTUAL_DISPLAY
      androidSdkInt >= 34 && requestedTarget.allowsScreenCaptureInGameplay -> RemotePlayIngestTier.ANDROID14_SINGLE_APP_PROJECTION
      companionRelayPaired -> RemotePlayIngestTier.ROG_COMPANION_STREAM
      else -> RemotePlayIngestTier.UNAVAILABLE_NEEDS_INSTALL
    }
    val a11y = if (!enabledAccessibilityServices.isNullOrBlank() && !requestedTarget.supportsThirdPartyGamepads)
      "Active Accessibility service may block DualSense axes in PS Remote Play (AOSP #163120692); prefer PXPlay." else null
    val radio = when {
      !usbOtgConnected && bluetoothHeadsetActive && !wifi5GhzOr6Ghz -> "2.4 GHz Wi-Fi contends with dual BT; use 5 GHz Wi-Fi or USB-C OTG."
      !usbOtgConnected && bluetoothHeadsetActive -> "Dual BT active: A/V sync ring-buffer enabled (+120 ms)."
      else -> null
    }
    val warnings = buildList {
      if (!requestedTarget.allowsScreenCaptureInGameplay && tier != RemotePlayIngestTier.ROG_COMPANION_STREAM) {
        add("PS Remote Play sets FLAG_SECURE; switch to PXPlay or ROG Relay on black screen.")
      }
      if (!requestedTarget.supportsThirdPartyGamepads && androidSdkInt < ctrl.minOfficialSdk) {
        add("${ctrl.label} requires SDK ${ctrl.minOfficialSdk}+ in official PS Remote Play.")
      }
    }
    val sec = warnings.takeIf { it.isNotEmpty() }?.joinToString(" ")
    val loop = tier == RemotePlayIngestTier.SHIZUKU_VIRTUAL_DISPLAY || tier == RemotePlayIngestTier.ROG_COMPANION_STREAM
    return RemotePlayPreflightReport(requestedTarget, tier, ctrl, a11y, radio, sec, parentWhitelisted, loop)
  }

  class FlagSecureBlackoutDetector(private val thresholdFrames: Int = FLAG_SECURE_BLACK_FRAME_THRESHOLD) {
    var consecutiveBlackFrames: Int = 0; private set
    fun observeFrameLumaVariance(v: Float): Boolean {
      consecutiveBlackFrames = if (!v.isFinite() || v < 1e-5f) consecutiveBlackFrames + 1 else 0
      return consecutiveBlackFrames >= thresholdFrames
    }
    fun reset() { consecutiveBlackFrames = 0 }
  }
}
