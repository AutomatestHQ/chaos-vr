// SPDX-License-Identifier: MIT
package org.automatest.chaosvr

import android.app.Activity
import android.graphics.Color
import android.opengl.GLSurfaceView
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.Surface
import android.view.View
import android.widget.FrameLayout
import org.automatest.chaosvr.gl.ChaosVrGlRenderer
import org.automatest.chaosvr.gl.ImuSensorDriver
import org.automatest.chaosvr.media.CinemaRuntimeBridge
import org.automatest.chaosvr.safety.RestMode
import org.automatest.chaosvr.safety.ShieldState
import org.automatest.chaosvr.ui.BastionHudView
import org.automatest.chaosvr.ui.KidHubOverlay
import org.automatest.chaosvr.ui.ParentDrawerView
import org.automatest.chaosvr.ui.RestSanctuaryOverlay
import org.automatest.chaosvr.ui.SafeRetroAudioEngine
import org.automatest.chaosvr.ui.TouchShieldRingView

class MainActivity : Activity() {
    private val session = ChaosVrSessionController()
    private val cinemaBridge by lazy {
        CinemaRuntimeBridge(session.cinemaPlayer, session.hrtfProcessor, session.acousticBus)
    }
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var glView: GLSurfaceView
    private lateinit var imuDriver: ImuSensorDriver
    private lateinit var renderer: ChaosVrGlRenderer
    private lateinit var audioEngine: SafeRetroAudioEngine

    private lateinit var hubOverlay: KidHubOverlay
    private lateinit var bastionHud: BastionHudView
    private lateinit var shieldRing: TouchShieldRingView
    private lateinit var restOverlay: RestSanctuaryOverlay
    private lateinit var parentDrawer: ParentDrawerView

    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var draggingOrbit = false
    private var parentHoldActive = false

    private val holdTickRunnable = object : Runnable {
        override fun run() {
            if (!parentHoldActive) return
            val nowMs = System.currentTimeMillis()
            val unlocked = session.touchShield.onHoldTick(nowMs)
            shieldRing.update(
                session.touchShield.state,
                session.touchShield.holdProgress(nowMs),
                session.touchShield.remainingHoldSeconds(nowMs),
            )
            if (unlocked) {
                parentHoldActive = false
                audioEngine.playUnlockChime()
                openParentDrawer()
            } else {
                handler.postDelayed(this, 60L)
            }
        }
    }

    private val clearAbortFlashRunnable = Runnable {
        if (session.touchShield.state == ShieldState.ABORT_FLASH) {
            session.touchShield.lock()
            shieldRing.update(ShieldState.SHIELDED, 0f, 5)
            hubOverlay.hideHint()
        }
    }

    private val sessionTickRunnable = object : Runnable {
        override fun run() {
            if (session.isVrMode && session.restTimer.mode == RestMode.ACTIVE) {
                session.restTimer.tickActive(1L)
                session.advanceBastionNight(1f)
            } else if (session.restTimer.mode == RestMode.REST_BREAK_20S) {
                session.restTimer.tickRest(1L)
                if (session.finishRestBreakIfElapsed()) {
                    renderer.requestWorldSwitch(session.activeWorld)
                    hubOverlay.selectWorld(session.activeWorld)
                }
            }
            syncOverlays()
            handler.postDelayed(this, 1000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableImmersiveSticky()
        cinemaBridge.prepareLocalUri("cas://01-caliber-obsidian-cinema", isDrmProtected = false, hasEglProtectedExt = false)

        audioEngine = SafeRetroAudioEngine(session.acousticBus)
        imuDriver = ImuSensorDriver(this)
        updateDisplayRotation()
        renderer = ChaosVrGlRenderer(
            imuDriver = imuDriver,
            initialWorldSlug = session.activeWorld,
            initialIpdMm = session.kidIpdMm,
        ).apply {
            onSpriteDissolved = { total ->
                session.recordSpriteDissolved(total)
                audioEngine.playSpritePop()
                runOnUiThread { syncBastionHud() }
            }
        }

        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#0F172A"))
        }

        glView = GLSurfaceView(this).apply {
            setEGLContextClientVersion(3)
            setRenderer(renderer)
            renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
        }
        root.addView(glView, matchParent())
        negotiatePreferredRefreshRate()

        hubOverlay = KidHubOverlay(
            context = this,
            initialWorldSlug = session.activeWorld,
            onWorldSelected = { theme ->
                session.selectWorld(theme.slug)
                renderer.requestWorldSwitch(theme.slug)
                audioEngine.playWorldSwitch()
            },
            onPlayVr = {
                session.enterVrMode()
                renderer.vrStereoMode = true
                syncOverlays()
            },
            onToggleExplore = {
                audioEngine.playWorldSwitch()
            },
            onRecenter = {
                imuDriver.recenter()
                audioEngine.playWorldSwitch()
            },
            onParentHoldStart = ::startParentHold,
            onParentHoldEnd = ::endParentHold,
        )
        root.addView(hubOverlay, matchParent())

        bastionHud = BastionHudView(
            context = this,
            onSelectSlot = { slot -> session.selectHotbarSlot(slot) },
            onActionTap = {
                if (renderer.tryTapGazeSprite()) {
                    audioEngine.playSpritePop()
                } else {
                    val act = session.onBastionTap(imuDriver.currentPitchDeg())
                    when (act) {
                        "PLACE_WALL" -> {
                            renderer.placeBlockInFront(isBeacon = false)
                            audioEngine.playBlockPlace()
                        }
                        "LIGHT_BEACON" -> {
                            renderer.placeBlockInFront(isBeacon = true)
                            audioEngine.playBeaconChime()
                        }
                        "HARVEST_CRYSTAL" -> audioEngine.playSpritePop()
                    }
                }
                syncBastionHud()
            },
            onActionHoldWalk = {
                session.onBastionHoldWalk(0.5f)
                renderer.triggerWalkVignettePulse()
                audioEngine.playBlockPlace()
                syncBastionHud()
            },
            onParentHoldStart = ::startParentHold,
            onParentHoldEnd = ::endParentHold,
        )
        root.addView(bastionHud, matchParent())

        restOverlay = RestSanctuaryOverlay(this)
        root.addView(restOverlay, matchParent())

        parentDrawer = ParentDrawerView(
            context = this,
            onExitVr = {
                session.exitVrMode()
                renderer.vrStereoMode = false
                syncOverlays()
            },
            onIpdDelta = { delta ->
                val ipd = session.setKidIpdMm(session.kidIpdMm + delta)
                renderer.kidIpdMm = ipd
                syncParentDrawer()
            },
            onParallaxDelta = { delta ->
                session.setParallaxDeg(session.parallaxDeg + delta)
                syncParentDrawer()
            },
            onSelectCap = { minVal ->
                session.setSessionCapMinutes(minVal)
                syncParentDrawer()
            },
            onTriggerRest = {
                session.triggerRestBreak()
                renderer.requestWorldSwitch(session.activeWorld)
                syncOverlays()
            },
            onCloseLock = {
                session.closeParentDrawerAndLock()
                syncOverlays()
            },
        )
        root.addView(parentDrawer, matchParent())

        val ringPx = (140f * resources.displayMetrics.density).toInt()
        shieldRing = TouchShieldRingView(this)
        root.addView(
            shieldRing,
            FrameLayout.LayoutParams(ringPx, ringPx, Gravity.CENTER),
        )

        setContentView(root)
        syncOverlays()
    }

    override fun onResume() {
        super.onResume()
        enableImmersiveSticky()
        updateDisplayRotation()
        imuDriver.start()
        glView.onResume()
        handler.postDelayed(sessionTickRunnable, 1000L)
    }

    override fun onPause() {
        handler.removeCallbacks(sessionTickRunnable)
        handler.removeCallbacks(holdTickRunnable)
        handler.removeCallbacks(clearAbortFlashRunnable)
        glView.onPause()
        imuDriver.stop()
        super.onPause()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        val nowMs = System.currentTimeMillis()
        when (ev.actionMasked) {
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (ev.pointerCount >= 3 && !session.parentDrawerOpen) {
                    session.touchShield.onPointerDown(0.5f, 0.5f, ev.pointerCount, nowMs)
                    if (session.touchShield.state == ShieldState.UNLOCKED) {
                        parentHoldActive = false
                        audioEngine.playUnlockChime()
                        openParentDrawer()
                        return true
                    }
                }
            }
            MotionEvent.ACTION_DOWN -> {
                lastTouchX = ev.x
                lastTouchY = ev.y
                draggingOrbit = !session.parentDrawerOpen && !parentHoldActive
            }
            MotionEvent.ACTION_MOVE -> {
                if (draggingOrbit && !parentHoldActive && ev.pointerCount == 1) {
                    val w = window.decorView.width.coerceAtLeast(1).toFloat()
                    val h = window.decorView.height.coerceAtLeast(1).toFloat()
                    imuDriver.applyTouchOrbit((ev.x - lastTouchX) / w, -(ev.y - lastTouchY) / h)
                    lastTouchX = ev.x
                    lastTouchY = ev.y
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                draggingOrbit = false
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun startParentHold() {
        handler.removeCallbacks(clearAbortFlashRunnable)
        val nowMs = System.currentTimeMillis()
        session.touchShield.onPointerDown(0.5f, 0.5f, 1, nowMs)
        parentHoldActive = true
        draggingOrbit = false
        hubOverlay.showHint("Keep holding 5s for Parents…")
        shieldRing.update(ShieldState.HOLDING, 0f, 5)
        handler.postDelayed(holdTickRunnable, 60L)
    }

    private fun endParentHold() {
        if (!parentHoldActive) return
        parentHoldActive = false
        handler.removeCallbacks(holdTickRunnable)
        val nowMs = System.currentTimeMillis()
        session.touchShield.onPointerUp(nowMs)
        if (session.touchShield.state == ShieldState.UNLOCKED) {
            shieldRing.update(ShieldState.UNLOCKED, 1f, 0)
            audioEngine.playUnlockChime()
            openParentDrawer()
        } else {
            shieldRing.update(ShieldState.ABORT_FLASH, 0f, 5)
            hubOverlay.showHint("Hold Parents 5s or tap with 3 fingers")
            handler.postDelayed(clearAbortFlashRunnable, 1200L)
        }
    }

    private fun openParentDrawer() {
        session.openParentDrawer()
        hubOverlay.hideHint()
        shieldRing.update(ShieldState.SHIELDED, 0f, 5)
        syncOverlays()
    }

    private fun syncOverlays() {
        val restMode = session.restTimer.mode
        when {
            restMode == RestMode.REST_BREAK_20S || restMode == RestMode.SESSION_CAP_REACHED -> {
                hubOverlay.visibility = View.GONE
                bastionHud.visibility = View.GONE
                parentDrawer.visibility = View.GONE
                restOverlay.updateCountdown(
                    session.restTimer.remainingRestSeconds(),
                    restMode == RestMode.SESSION_CAP_REACHED,
                )
            }
            session.parentDrawerOpen -> {
                restOverlay.hide()
                hubOverlay.visibility = View.GONE
                bastionHud.visibility = View.GONE
                parentDrawer.visibility = View.VISIBLE
                syncParentDrawer()
            }
            session.isVrMode -> {
                restOverlay.hide()
                hubOverlay.visibility = View.GONE
                parentDrawer.visibility = View.GONE
                bastionHud.visibility = View.VISIBLE
                syncBastionHud()
            }
            else -> {
                restOverlay.hide()
                bastionHud.visibility = View.GONE
                parentDrawer.visibility = View.GONE
                hubOverlay.visibility = View.VISIBLE
                hubOverlay.selectWorld(session.activeWorld)
            }
        }
    }

    private fun syncBastionHud() {
        bastionHud.updateState(
            walls = session.wallsPlaced,
            beacons = session.beaconsLit,
            shards = session.crystalsHarvested,
            sprites = session.spritesDissolved,
            dawnFrac = session.bastionDawnFraction(),
            activeSlot = session.activeSlot,
        )
    }

    private fun syncParentDrawer() {
        parentDrawer.updateValues(
            inVrMode = session.isVrMode,
            ipdMm = session.kidIpdMm,
            parallaxDeg = session.parallaxDeg,
            sessionCapMin = session.restTimer.sessionCapMinutes,
            thermalLabel = session.thermalLabel,
        )
    }

    @Suppress("DEPRECATION")
    private fun updateDisplayRotation() {
        val disp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) display else windowManager.defaultDisplay
        imuDriver.setDisplayRotation(disp)
    }

    @Suppress("DEPRECATION")
    private fun negotiatePreferredRefreshRate() {
        val disp: Display? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) display else windowManager.defaultDisplay
        val modes = disp?.supportedModes ?: return
        val supportedHz = modes.map { it.refreshRate.toInt() }.distinct().toIntArray()
        val targetHz = NativeBridge.negotiateRefreshHz(supportedHz)
        val best = modes.minByOrNull { kotlin.math.abs(it.refreshRate - targetHz.toFloat()) } ?: return
        val params = window.attributes
        params.preferredDisplayModeId = best.modeId
        window.attributes = params
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            glView.holder.surface?.takeIf { it.isValid }?.setFrameRate(
                targetHz.toFloat(),
                Surface.FRAME_RATE_COMPATIBILITY_DEFAULT,
            )
        }
    }

    @Suppress("DEPRECATION")
    private fun enableImmersiveSticky() {
        window.decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
            )
    }

    private fun matchParent() = FrameLayout.LayoutParams(
        FrameLayout.LayoutParams.MATCH_PARENT,
        FrameLayout.LayoutParams.MATCH_PARENT,
    )
}
