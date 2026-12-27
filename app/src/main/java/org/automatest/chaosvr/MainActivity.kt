// SPDX-License-Identifier: MIT
package org.automatest.chaosvr

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView

class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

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
            text = getString(R.string.subtitle_offline)
            textSize = 15f
            setTextColor(Color.parseColor("#CBD5E1"))
            setPadding(0, 12, 0, 20)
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

        card.addView(title)
        card.addView(subtitle)
        card.addView(badge)
        root.addView(card)
        setContentView(root)
    }
}
