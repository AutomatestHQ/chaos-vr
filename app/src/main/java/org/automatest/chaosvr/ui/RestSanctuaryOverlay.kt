// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Non-skippable 20-20-20 Eye Break sanctuary overlay displayed over 09-zen-lantern-courtyard.
 * Zero skip or bypass button is exposed to the kid UI.
 */
class RestSanctuaryOverlay(context: Context) : LinearLayout(context) {
    private val density = context.resources.displayMetrics.density
    private val countdownView: TextView
    private val tipView: TextView

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER
        visibility = GONE
        setBackgroundColor(Color.argb(115, 15, 23, 42))
        val pad = (24f * density).toInt()
        setPadding(pad, pad, pad, pad)
        isClickable = true // absorbs accidental touches cleanly during rest

        val card = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            val cp = (26f * density).toInt()
            setPadding(cp, cp, cp, cp)
            background = GradientDrawable().apply {
                setColor(Color.argb(228, 15, 23, 42))
                cornerRadius = 24f * density
                setStroke((3f * density).toInt(), Color.parseColor("#4ADE32"))
            }
        }

        val title = TextView(context).apply {
            text = "Rest Your Eyes!"
            textSize = 24f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#4ADE32"))
            gravity = Gravity.CENTER
        }

        countdownView = TextView(context).apply {
            text = "Rest your eyes! Look far away (20s)"
            contentDescription = "rest_sanctuary_banner"
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#FFFFFF"))
            gravity = Gravity.CENTER
            setPadding(0, (12f * density).toInt(), 0, (10f * density).toInt())
        }

        tipView = TextView(context).apply {
            text = "Take slow breaths & watch the glowing lanterns float up."
            textSize = 13f
            setTextColor(Color.parseColor("#CBD5E1"))
            gravity = Gravity.CENTER
        }

        card.addView(title)
        card.addView(countdownView)
        card.addView(tipView)
        addView(card)
    }

    fun updateCountdown(remainingSeconds: Long, sessionCapReached: Boolean) {
        if (sessionCapReached) {
            visibility = VISIBLE
            countdownView.text = "Great adventure! Time to take a break."
            tipView.text = "Ask a grown-up to help put the headset away."
        } else {
            visibility = VISIBLE
            countdownView.text = "Rest your eyes! Look far away (${remainingSeconds}s)"
            tipView.text = "Take slow breaths & watch the glowing lanterns float up."
        }
    }

    fun hide() {
        visibility = GONE
    }
}
