// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.media

import org.automatest.chaosvr.ChaosVrSessionController
import org.automatest.chaosvr.NativeBridge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RemotePlayControllerIntegrationTest {
  @Test
  fun sessionControllerManagesRemotePlayModesAndParentGate() {
    val ctrl = ChaosVrSessionController()
    assertFalse(ctrl.remotePlayParentWhitelisted)
    assertFalse(ctrl.startRemotePlaySession(RemotePlayTargetApp.PXPLAY))
    ctrl.setRemotePlayParentWhitelist(true)
    assertTrue(ctrl.startRemotePlaySession(RemotePlayTargetApp.PXPLAY))
    assertTrue(ctrl.remotePlayActive && ctrl.isVrMode)
    assertEquals(RemotePlayImmersiveMode.VR_360_EQUIRECT, ctrl.cycleRemotePlayImmersiveMode())
    assertEquals(RemotePlayUpscaleTier.ULTRA_4K_SGSR_CAS, ctrl.cycleRemotePlayUpscaleTier())
    ctrl.exitVrMode()
    assertFalse(ctrl.remotePlayActive)
    assertTrue(ctrl.startRemotePlaySession(RemotePlayTargetApp.PXPLAY))
    ctrl.triggerRestBreak()
    assertFalse(ctrl.remotePlayActive)
    assertTrue(ctrl.startRemotePlaySession(RemotePlayTargetApp.PXPLAY))
    ctrl.recoverFromPlaybackError()
    assertFalse(ctrl.remotePlayActive)
    ctrl.setRemotePlayParentWhitelist(false)
    assertFalse(ctrl.remotePlayActive)
    assertFalse(ctrl.startRemotePlaySession(RemotePlayTargetApp.PS_REMOTE_PLAY))
  }

  @Test
  fun nativeBridgeFallbackUpmixesStereoRemotePlayWithin82DbaCap() {
    val stereo = FloatArray(512) { idx -> if (idx % 2 == 0) 0.7f else 0.3f }
    val out = NativeBridge.mixRemotePlaySurround71(2, stereo, 48_000, 0f, 0.25f, 0f, 0.9682f, 1)
    assertEquals(512, out.size)
    assertTrue(out.all { it.isFinite() && kotlin.math.abs(it) <= 0.126f })
  }
}
