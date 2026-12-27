// SPDX-License-Identifier: MIT
package org.automatest.chaosvr

import org.automatest.chaosvr.copilot.CommandReceipt
import org.automatest.chaosvr.gl.StereoWorldScene
import org.automatest.chaosvr.safety.RestMode
import org.automatest.chaosvr.worlds.BastionSlot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChaosVrSessionControllerTest {
    @Test
    fun defaultsToVoxelBastionAndHandlesModeWorldAndParentSettings() {
        val session = ChaosVrSessionController()
        assertEquals(StereoWorldScene.VOXEL_BASTION_SLUG, session.activeWorld)
        assertFalse(session.isVrMode)
        assertFalse(session.parentDrawerOpen)

        session.selectWorld("02-starlight-observatory")
        assertEquals("02-starlight-observatory", session.activeWorld)
        session.selectWorld("unknown-world-slug")
        assertEquals("02-starlight-observatory", session.activeWorld)

        assertEquals(54.5f, session.setKidIpdMm(54.5f), 1e-4f)
        assertEquals(50.0f, session.setKidIpdMm(40.0f), 1e-4f)
        assertEquals(1.5f, session.setParallaxDeg(2.5f), 1e-4f)
        session.setSessionCapMinutes(40)
        assertEquals(40, session.restTimer.sessionCapMinutes)

        session.enterVrMode()
        assertTrue(session.isVrMode)
        session.openParentDrawer()
        assertTrue(session.parentDrawerOpen)
        session.closeParentDrawerAndLock()
        assertFalse(session.parentDrawerOpen)
        session.exitVrMode()
        assertFalse(session.isVrMode)
    }

    @Test
    fun bastionActionsSpritesDawnAndRestBreakRoundTrip() {
        val session = ChaosVrSessionController()
        assertEquals("PLACE_WALL", session.onBastionTap())
        assertEquals(1, session.wallsPlaced)
        session.selectHotbarSlot(BastionSlot.EMERALD_BEACON)
        assertEquals("LIGHT_BEACON", session.onBastionTap())
        assertEquals(1, session.beaconsLit)
        session.selectHotbarSlot(BastionSlot.PICK)
        assertEquals("HARVEST_CRYSTAL", session.onBastionTap())
        assertEquals(1, session.crystalsHarvested)
        assertEquals("CYCLE_HOTBAR:WALL", session.onBastionTap(pitchDeg = -65f))
        assertEquals("WALK_FORWARD", session.onBastionHoldWalk(0.6f))
        session.recordSpriteDissolved(2)
        assertEquals(2, session.spritesDissolved)
        assertEquals(2, session.crystalsHarvested)
        session.advanceBastionNight(120f)
        assertEquals(0.5f, session.bastionDawnFraction(), 1e-3f)

        session.updateThermal(43.5f, 1000L)
        assertEquals("SEVERE", session.thermalLabel)

        session.triggerRestBreak()
        assertEquals(RestMode.REST_BREAK_20S, session.restTimer.mode)
        assertEquals("09-zen-lantern-courtyard", session.activeWorld)
        assertFalse(session.finishRestBreakIfElapsed())
        session.restTimer.tickRest(20L)
        assertTrue(session.finishRestBreakIfElapsed())
        assertEquals(StereoWorldScene.VOXEL_BASTION_SLUG, session.activeWorld)
    }

    @Test
    fun parentCommandsAndWidevinePolicyDelegateCorrectly() {
        val session = ChaosVrSessionController()
        val ok = session.handleParentCommand("comfort.set_ipd", "58.0")
        assertTrue(ok is CommandReceipt.Accepted)
        assertEquals(58.0f, session.kidIpdMm, 1e-4f)
        assertTrue(session.handleParentCommand("comfort.set_parallax", "1.2") is CommandReceipt.Accepted)
        assertTrue(session.handleParentCommand("world.switch", "03-coral-reef-sanctuary") is CommandReceipt.Accepted)
        assertEquals("03-coral-reef-sanctuary", session.activeWorld)
        assertTrue(session.handleParentCommand("safety.trigger_rest", "") is CommandReceipt.Accepted)
        assertTrue(session.handleParentCommand("safety.end_session", "") is CommandReceipt.Accepted)
        assertTrue(session.handleParentCommand("bad.command", "x") is CommandReceipt.Rejected)
        assertEquals(org.automatest.chaosvr.media.CinemaDrmTier.TIER_B_WIDEVINE_PROTECTED, session.evaluateWidevine(true, false).tier)
    }
}
