// SPDX-License-Identifier: MIT
package org.automatest.chaosvr

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.opengl.GLSurfaceView
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import org.automatest.chaosvr.gl.ChaosVrGlRenderer
import org.automatest.chaosvr.gl.ImuSensorDriver
import org.automatest.chaosvr.safety.ShieldState

class MainActivity : Activity() {
    private val session = ChaosVrSessionController()
    private lateinit var glView: GLSurfaceView
    private lateinit var imuDriver: ImuSensorDriver
    private lateinit var renderer: ChaosVrGlRenderer
    private lateinit var shieldStatusView: TextView

    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var draggingOrbit = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableImmersiveSticky()

        imuDriver = ImuSensorDriver(this)
        imuDriver.setDisplayRotation(windowManager.defaultDisplay)
        renderer = ChaosVrGlRenderer(
            imuDriver = imuDriver,
            initialWorldSlug = session.activeWorld,
            initialIpdMm = session.kidIpdMm,
        )

        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#0F172A"))
        }

        glView = GLSurfaceView(this).apply {
            setEGLContextClientVersion(3)
            setRenderer(renderer)
            renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
        }
        root.addView(
            glView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )

        val overlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            setPadding(36, 28, 36, 28)
        }

        val title = TextView(this).apply {
            text = getString(R.string.app_name)
            textSize = 26f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#FFFFFF"))
        }

        shieldStatusView = TextView(this).apply {
            text = "Touch-Shield: SHIELDED • Drag to look around • v${NativeBridge.engineVersion()}"
            textSize = 12f
            setTextColor(Color.parseColor("#4ADE32"))
            setPadding(22, 10, 22, 10)
            background = GradientDrawable().apply {
                setColor(Color.argb(190, 15, 23, 42))
                cornerRadius = 18f
                setStroke(2, Color.parseColor("#64748B"))
            }
        }

        overlay.addView(title)
        overlay.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(1, 10) })
        overlay.addView(shieldStatusView)
        root.addView(
            overlay,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP,
            ),
        )
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        enableImmersiveSticky()
        imuDriver.setDisplayRotation(windowManager.defaultDisplay)
        imuDriver.start()
        glView.onResume()
    }

    override fun onPause() {
        glView.onPause()
        imuDriver.stop()
        super.onPause()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        val w = window.decorView.width.coerceAtLeast(1).toFloat()
        val h = window.decorView.height.coerceAtLeast(1).toFloat()
        val nowMs = System.currentTimeMillis()
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastTouchX = ev.x
                lastTouchY = ev.y
                draggingOrbit = true
                session.touchShield.onPointerDown(ev.x / w, ev.y / h, ev.pointerCount, nowMs)
            }
            MotionEvent.ACTION_POINTER_DOWN ->
                session.touchShield.onPointerDown(ev.x / w, ev.y / h, ev.pointerCount, nowMs)
            MotionEvent.ACTION_MOVE -> {
                if (draggingOrbit && ev.pointerCount == 1) {
                    val dx = (ev.x - lastTouchX) / w
                    val dy = (ev.y - lastTouchY) / h
                    imuDriver.applyTouchOrbit(dx, -dy)
                    lastTouchX = ev.x
                    lastTouchY = ev.y
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                draggingOrbit = false
                session.touchShield.onPointerUp(nowMs)
            }
        }
        updateShieldBanner()
        return super.dispatchTouchEvent(ev)
    }

    private fun updateShieldBanner() {
        val st = session.touchShield.state
        val strokeHex = when (st) {
            ShieldState.ABORT_FLASH -> "#C4162A"
            ShieldState.HOLDING, ShieldState.UNLOCKED -> "#4ADE32"
            ShieldState.SHIELDED -> "#64748B"
        }
        shieldStatusView.text = "Touch-Shield: ${st.name}"
        shieldStatusView.background = GradientDrawable().apply {
            setColor(Color.argb(190, 15, 23, 42))
            cornerRadius = 18f
            setStroke(3, Color.parseColor(strokeHex))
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
}
