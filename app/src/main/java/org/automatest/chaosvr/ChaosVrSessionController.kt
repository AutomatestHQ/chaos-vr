// SPDX-License-Identifier: MIT
package org.automatest.chaosvr

import org.automatest.chaosvr.copilot.CommandReceipt
import org.automatest.chaosvr.copilot.DadCopilotCommandRouter
import org.automatest.chaosvr.depth.DepthRuntimeController
import org.automatest.chaosvr.gl.StereoWorldScene
import org.automatest.chaosvr.media.CinemaPlayerController
import org.automatest.chaosvr.media.ResonanceHrtfAudioProcessor
import org.automatest.chaosvr.media.WidevineTierController
import org.automatest.chaosvr.optics.KidIpdController
import org.automatest.chaosvr.safety.AcousticSafetyBus
import org.automatest.chaosvr.safety.RestTimerPolicy
import org.automatest.chaosvr.safety.VisorTouchShield
import org.automatest.chaosvr.vr.AdpfThermalGovernor
import org.automatest.chaosvr.vr.DisplayCadenceNegotiator
import org.automatest.chaosvr.worlds.BastionSlot
import org.automatest.chaosvr.worlds.VoxelBastionController

class ChaosVrSessionController {
    val thermalGovernor = AdpfThermalGovernor()
    val touchShield = VisorTouchShield()
    val restTimer = RestTimerPolicy(sessionCapMinutes = 20)
    val acousticBus = AcousticSafetyBus()
    val hrtfProcessor = ResonanceHrtfAudioProcessor(acousticBus)
    val cinemaPlayer = CinemaPlayerController()
    val bastionController = VoxelBastionController()

    var activeWorld: String = StereoWorldScene.VOXEL_BASTION_SLUG
        private set
    var kidIpdMm: Float = KidIpdController.DEFAULT_KID_IPD_MM
        private set
    var parallaxDeg: Float = DepthRuntimeController.DEFAULT_PARALLAX_DEG
        private set
    var refreshHz: Int = DisplayCadenceNegotiator.negotiateRefreshRateHz(intArrayOf(60, 90, 120))
        private set
    var isVrMode: Boolean = false
        private set
    var parentDrawerOpen: Boolean = false
        private set
    var preRestWorld: String = StereoWorldScene.VOXEL_BASTION_SLUG
        private set
    var thermalLabel: String = "NOMINAL"
        private set

    var wallsPlaced: Int = 0
        private set
    var beaconsLit: Int = 0
        private set
    var crystalsHarvested: Int = 0
        private set
    var spritesDissolved: Int = 0
        private set
    var elapsedNightSeconds: Float = 0f
        private set
    var activeSlot: BastionSlot = BastionSlot.WALL
        private set

    fun selectWorld(slug: String) {
        if (StereoWorldScene.ALL_THEMES.any { it.slug == slug }) {
            activeWorld = slug
        }
    }

    fun setKidIpdMm(mm: Float): Float {
        kidIpdMm = KidIpdController.clampAndSnapMm(mm)
        return kidIpdMm
    }

    fun setParallaxDeg(deg: Float): Float {
        parallaxDeg = DepthRuntimeController.clampParallaxDeg(deg)
        return parallaxDeg
    }

    fun setSessionCapMinutes(minutes: Int) {
        restTimer.setSessionCapMinutes(minutes)
    }

    fun enterVrMode() {
        isVrMode = true
        touchShield.lock()
        parentDrawerOpen = false
    }

    fun exitVrMode() {
        isVrMode = false
        parentDrawerOpen = false
        touchShield.lock()
    }

    fun openParentDrawer() {
        parentDrawerOpen = true
    }

    fun closeParentDrawerAndLock() {
        parentDrawerOpen = false
        touchShield.lock()
    }

    fun triggerRestBreak() {
        if (activeWorld != RestTimerPolicy.REST_SANCTUARY_WORLD) {
            preRestWorld = activeWorld
        }
        restTimer.parentTriggerRest()
        activeWorld = RestTimerPolicy.REST_SANCTUARY_WORLD
        parentDrawerOpen = false
    }

    fun finishRestBreakIfElapsed(): Boolean {
        if (restTimer.mode == org.automatest.chaosvr.safety.RestMode.ACTIVE &&
            activeWorld == RestTimerPolicy.REST_SANCTUARY_WORLD &&
            preRestWorld != RestTimerPolicy.REST_SANCTUARY_WORLD
        ) {
            activeWorld = preRestWorld
            return true
        }
        return false
    }

    fun updateThermal(skinTempC: Float, nowMs: Long) {
        thermalLabel = thermalGovernor.update(skinTempC, nowMs).tier.name
    }

    fun selectHotbarSlot(slot: BastionSlot) {
        activeSlot = slot
    }

    fun onBastionTap(pitchDeg: Float = 0f): String {
        val action = if (pitchDeg <= -60.0f) {
            val all = BastionSlot.values()
            activeSlot = all[(activeSlot.ordinal + 1) % all.size]
            bastionController.handleTrigger(pitchDeg, 0f)
            "CYCLE_HOTBAR:${activeSlot.name}"
        } else {
            when (activeSlot) {
                BastionSlot.WALL -> {
                    wallsPlaced += 1
                    "PLACE_WALL"
                }
                BastionSlot.EMERALD_BEACON -> {
                    beaconsLit += 1
                    "LIGHT_BEACON"
                }
                BastionSlot.PICK -> {
                    crystalsHarvested += 1
                    "HARVEST_CRYSTAL"
                }
            }
        }
        return action
    }

    fun onBastionHoldWalk(holdSeconds: Float = 0.5f): String =
        bastionController.handleTrigger(0f, holdSeconds.coerceAtLeast(0.4f))

    fun recordSpriteDissolved(totalCount: Int) {
        spritesDissolved = totalCount
        crystalsHarvested += 1
    }

    fun advanceBastionNight(dtSeconds: Float) {
        if (dtSeconds > 0f) {
            elapsedNightSeconds = (elapsedNightSeconds + dtSeconds).coerceAtMost(240f)
        }
    }

    fun bastionDawnFraction(): Float = (elapsedNightSeconds / 240f).coerceIn(0f, 1f)

    fun handleParentCommand(command: String, arg: String): CommandReceipt {
        val receipt = DadCopilotCommandRouter.dispatch(command, arg)
        if (receipt is CommandReceipt.Accepted) {
            when (command) {
                "comfort.set_ipd" -> setKidIpdMm(arg.toFloat())
                "comfort.set_parallax" -> setParallaxDeg(arg.toFloat())
                "world.switch" -> activeWorld = arg
                "safety.trigger_rest" -> triggerRestBreak()
                "safety.end_session" -> restTimer.parentEndSession()
            }
        }
        return receipt
    }

    fun evaluateWidevine(protected: Boolean, hasEglExt: Boolean) =
        WidevineTierController.evaluatePolicy(protected, hasEglExt)
}
