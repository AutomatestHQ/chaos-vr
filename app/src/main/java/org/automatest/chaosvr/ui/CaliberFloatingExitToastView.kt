// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import org.automatest.chaosvr.navigation.ChaosVrBackNavigationEngine

/**
 * In-window Caliber v2.1 floating exit confirmation pill (`#102`).
 * Replaces deprecated mono OS `Toast` with an accessible, non-touchable pill anchored above
 * mandatory system gesture insets with Voxel Emerald dot indicator and <= 100ms Doherty appear.
 */
class CaliberFloatingExitToastView(context: Context) : FrameLayout(context) {
    private val density = context.resources.displayMetrics.density
    private val pill: LinearLayout
    private val dotView: View
    private val labelView: TextView

    init {
        visibility = GONE
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE

        pill = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val hPad = (16f * density).toInt()
            val vPad = (10f * density).toInt()
            setPadding(hPad, vPad, hPad, vPad)
            isClickable = false
            isFocusable = false
        }

        val dotPx = (10f * density).toInt()
        dotView = View(context).apply {
            layoutParams = LinearLayout.LayoutParams(dotPx, dotPx).apply {
                rightMargin = (10f * density).toInt()
            }
        }

        labelView = TextView(context).apply {
            textSize = 12.5f
            typeface = Typeface.DEFAULT_BOLD
            contentDescription = "caliber_floating_exit_toast_text"
            isClickable = false
            isFocusable = false
        }

        pill.addView(dotView)
        pill.addView(labelView)

        val lp = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = (36f * density).toInt()
        }
        addView(pill, lp)
    }

    fun showSpec(spec: ChaosVrBackNavigationEngine.ToastRenderSpec) {
        if (!spec.visible()) {
            hideToast()
            return
        }
        val strokePx = (1f * density).toInt().coerceAtLeast(1)
        pill.background = GradientDrawable().apply {
            setColor(Color.parseColor(spec.surfaceHex()))
            cornerRadius = 24f * density
            setStroke(strokePx, Color.parseColor(spec.borderHex()))
        }
        dotView.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor(spec.emeraldDotHex()))
        }
        labelView.setTextColor(Color.parseColor(spec.textHex()))
        labelView.text = spec.message()
        contentDescription = spec.message()
        animate().cancel()
        visibility = VISIBLE
        alpha = 0f
        translationY = 12f * density
        animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(90L)
            .start()
    }

    fun hideToast() {
        animate().cancel()
        visibility = GONE
        alpha = 0f
    }
}
