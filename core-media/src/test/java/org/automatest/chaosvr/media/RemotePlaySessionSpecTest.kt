// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RemotePlaySessionSpecTest {
  @Test fun prefersPxPlayAndResolvesPackages() {
    assertEquals(RemotePlayTargetApp.PXPLAY, RemotePlaySessionCoordinator.selectPreferredTarget(setOf("com.playstation.remoteplay", "psplay.grill.com"), false))
    assertEquals(RemotePlayTargetApp.PS_REMOTE_PLAY, RemotePlayTargetApp.fromPackage("com.playstation.remoteplay"))
    assertNull(RemotePlayTargetApp.fromPackage("com.other"))
  }

  @Test fun preflightFlagsA11yFlagSecureWifiAndParentGates() {
    val r = RemotePlaySessionCoordinator.evaluatePreflight(
      RemotePlayTargetApp.PS_REMOTE_PLAY, setOf("com.playstation.remoteplay"), 35,
      true, false, true, 0x054C, 0x0CE6, false, true, false, "x/.Svc",
    )
    assertTrue(r.canStartSession && r.audioLoopbackAvailable)
    assertEquals(PlayStationControllerModel.DUALSENSE, r.controllerModel)
    assertNotNull(r.accessibilityConflictWarning); assertNotNull(r.radioCoexistenceHint); assertNotNull(r.flagSecureRiskWarning)

    val blocked = RemotePlaySessionCoordinator.evaluatePreflight(
      RemotePlayTargetApp.PXPLAY, setOf("psplay.grill.com"), 34, false, false, false, 0x054C, 0x0DF2, true, true, true, null,
    )
    assertFalse(blocked.canStartSession)
    assertEquals(RemotePlayIngestTier.ANDROID14_SINGLE_APP_PROJECTION, blocked.ingestTier)

    val preApi34 = RemotePlaySessionCoordinator.evaluatePreflight(
      RemotePlayTargetApp.PXPLAY, setOf("psplay.grill.com"), 33, false, false, true, 0x054C, 0x0CE6, true, false, true, null,
    )
    assertFalse(preApi34.canStartSession)
    assertEquals(RemotePlayIngestTier.UNAVAILABLE_NEEDS_INSTALL, preApi34.ingestTier)

    val psSdk30 = RemotePlaySessionCoordinator.evaluatePreflight(
      RemotePlayTargetApp.PS_REMOTE_PLAY, setOf("com.playstation.remoteplay"), 30, false, false, true, 0x054C, 0x0CE6, true, false, true, null,
    )
    assertFalse(psSdk30.canStartSession)
    assertEquals(RemotePlayIngestTier.UNAVAILABLE_NEEDS_INSTALL, psSdk30.ingestTier)
    assertTrue(psSdk30.flagSecureRiskWarning!!.contains("FLAG_SECURE"))
    assertTrue(psSdk30.flagSecureRiskWarning!!.contains("SDK 31+"))
  }

  @Test fun enforcesSpdxDepthGuardBlackoutAndConfigBounds() {
    assertTrue(RemotePlaySessionCoordinator.isPermittedCleanRoomDepthModel("depth-anything-v2-small-w8a16", "Apache-2.0"))
    assertTrue(RemotePlaySessionCoordinator.isPermittedCleanRoomDepthModel("midas-v21-small-256", "MIT"))
    assertFalse(RemotePlaySessionCoordinator.isPermittedCleanRoomDepthModel("depth-anything-v2-large-fp16", "CC-BY-NC-4.0"))
    assertFalse(RemotePlaySessionCoordinator.isPermittedCleanRoomDepthModel("depth-anything-v2-base-w8a16", "Apache-2.0"))
    assertFalse(RemotePlaySessionCoordinator.isPermittedCleanRoomDepthModel("unknown-model", null))
    assertFalse(RemotePlaySessionCoordinator.isPermittedCleanRoomDepthModel("unknown-model", "  "))
    val det = RemotePlaySessionCoordinator.FlagSecureBlackoutDetector(2)
    assertFalse(det.observeFrameLumaVariance(0f)); assertTrue(det.observeFrameLumaVariance(0f)); assertFalse(det.observeFrameLumaVariance(0.2f))
    val cfg = RemotePlaySessionConfig(avSyncOffsetMs = 133, paniniD = 2f, domeHorizontalFovDeg = 210f, parallaxDeg = 4f).normalized()
    assertEquals(135, cfg.avSyncOffsetMs); assertEquals(1.5f, cfg.parallaxDeg, 1e-5f)
  }
}
