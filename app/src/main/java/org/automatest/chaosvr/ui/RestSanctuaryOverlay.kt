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
import org.automatest.chaosvr.R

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
                setStroke((3f * density).toInt(), context.getColor(R.color.voxel_emerald_luminous))
            }
        }

        val title = TextView(context).apply {
            text = context.getString(R.string.rest_title)
            textSize = 24f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(context.getColor(R.color.voxel_emerald_luminous))
            gravity = Gravity.CENTER
        }

        countdownView = TextView(context).apply {
            text = context.getString(R.string.rest_countdown_fmt, 20L)
            contentDescription = "rest_sanctuary_banner"
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(context.getColor(R.color.caliber_canvas))
            gravity = Gravity.CENTER
            setPadding(0, (12f * density).toInt(), 0, (10f * density).toInt())
        }

        tipView = TextView(context).apply {
            text = context.getString(R.string.rest_tip)
            textSize = 13f
            setTextColor(context.getColor(R.color.caliber_keyline))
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
            countdownView.text = context.getString(R.string.rest_cap_title)
            tipView.text = context.getString(R.string.rest_cap_tip)
        } else {
            visibility = VISIBLE
            countdownView.text = context.getString(R.string.rest_countdown_fmt, remainingSeconds)
            tipView.text = context.getString(R.string.rest_tip)
        }
    }

    fun hide() {
        visibility = GONE
    }
}
