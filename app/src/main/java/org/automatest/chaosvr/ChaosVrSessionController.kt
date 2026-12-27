// SPDX-License-Identifier: MIT
package org.automatest.chaosvr

import org.automatest.chaosvr.copilot.CommandReceipt
import org.automatest.chaosvr.copilot.DadCopilotCommandRouter
import org.automatest.chaosvr.depth.DepthRuntimeController
import org.automatest.chaosvr.media.CinemaPlayerController
import org.automatest.chaosvr.media.ResonanceHrtfAudioProcessor
import org.automatest.chaosvr.media.WidevineTierController
import org.automatest.chaosvr.optics.KidIpdController
import org.automatest.chaosvr.safety.AcousticSafetyBus
import org.automatest.chaosvr.safety.RestTimerPolicy
import org.automatest.chaosvr.safety.VisorTouchShield
import org.automatest.chaosvr.vr.AdpfThermalGovernor
import org.automatest.chaosvr.vr.DisplayCadenceNegotiator
import org.automatest.chaosvr.worlds.CasWorldLoader

class ChaosVrSessionController {
    val thermalGovernor = AdpfThermalGovernor()
    val touchShield = VisorTouchShield()
    val restTimer = RestTimerPolicy(sessionCapMinutes = 20)
    val acousticBus = AcousticSafetyBus()
    val hrtfProcessor = ResonanceHrtfAudioProcessor(acousticBus)
    val cinemaPlayer = CinemaPlayerController()

    var activeWorld: String = CasWorldLoader.FALLBACK_WORLD
        private set
    var kidIpdMm: Float = KidIpdController.DEFAULT_KID_IPD_MM
        private set
    var parallaxDeg: Float = DepthRuntimeController.DEFAULT_PARALLAX_DEG
        private set
    var refreshHz: Int = DisplayCadenceNegotiator.negotiateRefreshRateHz(intArrayOf(60, 90, 120))
        private set

    fun handleParentCommand(command: String, arg: String): CommandReceipt {
        val receipt = DadCopilotCommandRouter.dispatch(command, arg)
        if (receipt is CommandReceipt.Accepted) {
            when (command) {
                "comfort.set_ipd" -> kidIpdMm = KidIpdController.clampAndSnapMm(arg.toFloat())
                "comfort.set_parallax" -> parallaxDeg = DepthRuntimeController.clampParallaxDeg(arg.toFloat())
                "world.switch" -> activeWorld = arg
                "safety.trigger_rest" -> {
                    restTimer.parentTriggerRest()
                    activeWorld = RestTimerPolicy.REST_SANCTUARY_WORLD
                }
                "safety.end_session" -> restTimer.parentEndSession()
            }
        }
        return receipt
    }

    fun evaluateWidevine(protected: Boolean, hasEglExt: Boolean) =
        WidevineTierController.evaluatePolicy(protected, hasEglExt)
}
