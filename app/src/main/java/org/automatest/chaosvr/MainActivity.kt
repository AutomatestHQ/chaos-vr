// SPDX-License-Identifier: MIT
package org.automatest.chaosvr

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import org.automatest.chaosvr.safety.ShieldState

class MainActivity : Activity() {
    private val session = ChaosVrSessionController()
    private lateinit var shieldStatusView: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableImmersiveSticky()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#0F172A"))
            setPadding(48, 36, 48, 36)
        }

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(40, 32, 40, 32)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#162033"))
                cornerRadius = 24f
                setStroke(3, Color.parseColor("#64748B"))
            }
        }

        val title = TextView(this).apply {
            text = getString(R.string.app_name)
            textSize = 30f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#FFFFFF"))
        }

        val subtitle = TextView(this).apply {
            text = "${getString(R.string.subtitle_offline)} • ${session.refreshHz} Hz ATW • IPD ${session.kidIpdMm} mm"
            textSize = 14f
            setTextColor(Color.parseColor("#CBD5E1"))
            setPadding(0, 12, 0, 16)
        }

        val badge = TextView(this).apply {
            text = "${getString(R.string.safety_badge)} • v${NativeBridge.engineVersion()}"
            textSize = 13f
            setTextColor(Color.parseColor("#4ADE32"))
            setPadding(24, 12, 24, 12)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#0F172A"))
                cornerRadius = 16f
                setStroke(2, Color.parseColor("#3C8527"))
            }
        }

        shieldStatusView = TextView(this).apply {
            text = "Touch-Shield: SHIELDED (Hold 5s or 3-finger chord to unlock)"
            textSize = 12f
            setTextColor(Color.parseColor("#FFFFFF"))
            setPadding(20, 10, 20, 10)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#0F172A"))
                cornerRadius = 12f
                setStroke(2, Color.parseColor("#64748B"))
            }
        }

        card.addView(title)
        card.addView(subtitle)
        card.addView(badge)
        card.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(1, 16) })
        card.addView(shieldStatusView)
        root.addView(card)
        setContentView(root)
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        val w = window.decorView.width.coerceAtLeast(1).toFloat()
        val h = window.decorView.height.coerceAtLeast(1).toFloat()
        val nowMs = System.currentTimeMillis()
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN ->
                session.touchShield.onPointerDown(ev.x / w, ev.y / h, ev.pointerCount, nowMs)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                session.touchShield.onPointerUp(nowMs)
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
            setColor(Color.parseColor("#0F172A"))
            cornerRadius = 12f
            setStroke(3, Color.parseColor(strokeHex))
        }
    }

    private fun enableImmersiveSticky() {
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
            )
    }
}
