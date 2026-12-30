// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.automatest.chaosvr.R
import org.automatest.chaosvr.ui.caliber.CaliberVrMotion
import java.util.Locale

/**
 * Parent Settings Drawer opened cleanly after Touch-Shield unlocks (5 s hold OR 3-finger chord).
 * Exposes IPD, parallax comfort, session cap (20/30/40m), Eye Break trigger, Exit VR, and thermal status.
 */
class ParentDrawerView(
    context: Context,
    private val onExitVr: () -> Unit,
    private val onIpdDelta: (Float) -> Unit,
    private val onParallaxDelta: (Float) -> Unit,
    private val onSelectCap: (Int) -> Unit,
    private val onToggleGazeRecenter: () -> Unit = {},
    private val onToggleRemotePlayWhitelist: () -> Unit = {},
    private val onOpenDiagnostics: () -> Unit = {},
    private val onTriggerRest: () -> Unit,
    private val onCloseLock: () -> Unit,
) : FrameLayout(context) {
    private val density = context.resources.displayMetrics.density
    private val exitVrBtn: TextView
    private val gazeRecenterBtn: TextView
    private val remotePlayWhitelistBtn: TextView
    private val ipdVal: TextView
    private val parallaxVal: TextView
    private val statusVal: TextView
    private val capButtons = mutableMapOf<Int, TextView>()

    init {
        visibility = GONE
        setBackgroundColor(Color.argb(150, 15, 23, 42))
        isClickable = true

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            val cpH = (18f * density).toInt()
            val cpV = (14f * density).toInt()
            setPadding(cpH, cpV, cpH, cpV)
            background = GradientDrawable().apply {
                setColor(context.getColor(R.color.caliber_surface))
                cornerRadius = 24f * density
                setStroke((1f * density).toInt(), Color.parseColor("#334155"))
            }
        }

        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val header = TextView(context).apply {
            text = context.getString(R.string.parent_controls_title)
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#FFFFFF"))
        }
        val closeXBtn = TextView(context).apply {
            text = "✕"
            contentDescription = "parent_close_x_btn"
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#FFFFFF"))
            val sz = (48f * density).toInt()
            minWidth = sz
            minHeight = sz
            background = GradientDrawable().apply {
                setColor(context.getColor(R.color.caliber_obsidian))
                cornerRadius = 24f * density
                setStroke((1f * density).toInt(), Color.parseColor("#64748B"))
            }
            setOnClickListener { onCloseLock() }
        }
        headerRow.addView(View(context).apply { layoutParams = LinearLayout.LayoutParams((48f * density).toInt(), 1) })
        headerRow.addView(header, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        headerRow.addView(closeXBtn)

        statusVal = TextView(context).apply {
            text = context.getString(R.string.parent_status_fmt, "NOMINAL")
            textSize = 11f
            setTextColor(context.getColor(R.color.caliber_keyline))
            setPadding(0, (2f * density).toInt(), 0, (6f * density).toInt())
        }

        // IPD Row
        ipdVal = TextView(context).apply {
            text = context.getString(R.string.parent_ipd_initial)
            contentDescription = "ipd_value_text"
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(context.getColor(R.color.voxel_emerald_luminous))
            gravity = Gravity.CENTER
            minWidth = (90f * density).toInt()
        }
        val ipdRow = makeControlRow(
            label = "Kid IPD",
            minusId = "ipd_minus_btn",
            valueView = ipdVal,
            plusId = "ipd_plus_btn",
            onMinus = { onIpdDelta(-0.5f) },
            onPlus = { onIpdDelta(+0.5f) },
        )

        // Depth Comfort Row
        parallaxVal = TextView(context).apply {
            text = "1.0°"
            contentDescription = "parallax_value_text"
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(context.getColor(R.color.voxel_emerald_luminous))
            gravity = Gravity.CENTER
            minWidth = (90f * density).toInt()
        }
        val parallaxRow = makeControlRow(
            label = "Depth Comfort",
            minusId = "parallax_minus_btn",
            valueView = parallaxVal,
            plusId = "parallax_plus_btn",
            onMinus = { onParallaxDelta(-0.1f) },
            onPlus = { onParallaxDelta(+0.1f) },
        )

        // Session Cap Row
        val capRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (4f * density).toInt(), 0, (6f * density).toInt())
        }
        capRow.addView(TextView(context).apply {
            text = context.getString(R.string.parent_session_cap)
            textSize = 12.5f
            setTextColor(Color.parseColor("#FFFFFF"))
            minWidth = (120f * density).toInt()
        })
        for (minVal in listOf(20, 30, 40)) {
            val btn = makeBtn("${minVal}m", "#0F172A", "#64748B", "cap_${minVal}_btn") {
                onSelectCap(minVal)
            }
            capButtons[minVal] = btn
            capRow.addView(btn)
            capRow.addView(View(context).apply {
                layoutParams = LinearLayout.LayoutParams((8f * density).toInt(), 1)
            })
        }

        val gazeRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, (6f * density).toInt())
        }
        gazeRow.addView(TextView(context).apply {
            text = context.getString(R.string.parent_look_down_recenter)
            textSize = 12.5f
            setTextColor(Color.parseColor("#FFFFFF"))
            minWidth = (150f * density).toInt()
        })
        gazeRecenterBtn = makeBtn("OFF", "#0F172A", "#64748B", "parent_gaze_recenter_btn") {
            onToggleGazeRecenter()
        }
        gazeRow.addView(gazeRecenterBtn)

        val remotePlayRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, (6f * density).toInt())
        }
        remotePlayRow.addView(TextView(context).apply {
            text = context.getString(R.string.console_parent_label)
            textSize = 12.5f
            setTextColor(Color.parseColor("#FFFFFF"))
            minWidth = (150f * density).toInt()
        })
        remotePlayWhitelistBtn = makeBtn(
            context.getString(R.string.console_parent_locked),
            "#0F172A",
            "#64748B",
            "parent_remote_play_whitelist_btn",
        ) {
            onToggleRemotePlayWhitelist()
        }
        remotePlayRow.addView(remotePlayWhitelistBtn)

        // Actions row
        val actionsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }

        exitVrBtn = makeBtn("EXIT VR TO HUB", "#1E293B", "#64748B", "parent_exit_vr_btn") {
            onExitVr()
        }
        val diagBtn = makeBtn(
            context.getString(R.string.parent_diagnostics_btn),
            "#1E293B",
            "#64748B",
            "parent_diagnostics_btn",
        ) {
            onOpenDiagnostics()
        }
        val restBtn = makeBtn("EYE BREAK (20s)", "#3C8527", "#4ADE32", "parent_rest_btn", strokeDp = 2f) {
            onTriggerRest()
        }
        val closeBtn = makeBtn("LOCK & CLOSE", "#0F172A", "#64748B", "parent_close_btn") {
            onCloseLock()
        }

        actionsRow.addView(exitVrBtn)
        actionsRow.addView(View(context).apply {
            layoutParams = LinearLayout.LayoutParams((8f * density).toInt(), 1)
        })
        actionsRow.addView(diagBtn)
        actionsRow.addView(View(context).apply {
            layoutParams = LinearLayout.LayoutParams((8f * density).toInt(), 1)
        })
        actionsRow.addView(restBtn)
        actionsRow.addView(View(context).apply {
            layoutParams = LinearLayout.LayoutParams((8f * density).toInt(), 1)
        })
        actionsRow.addView(closeBtn)

        card.addView(headerRow, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        card.addView(statusVal)
        card.addView(ipdRow)
        card.addView(parallaxRow)
        card.addView(capRow)
        card.addView(gazeRow)
        card.addView(remotePlayRow)
        card.addView(actionsRow)

        val scroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            addView(card, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL))
        }
        addView(
            scroll,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER),
        )
    }

    fun updateValues(
        inVrMode: Boolean,
        ipdMm: Float,
        parallaxDeg: Float,
        sessionCapMin: Int,
        thermalLabel: String,
        gazeRecenterEnabled: Boolean = false,
        remotePlayWhitelisted: Boolean = false,
    ) {
        exitVrBtn.visibility = if (inVrMode) VISIBLE else GONE
        ipdVal.text = String.format(Locale.US, "%.1f mm", ipdMm)
        parallaxVal.text = String.format(Locale.US, "%.1f°", parallaxDeg)
        statusVal.text = context.getString(R.string.parent_status_fmt, thermalLabel)
        gazeRecenterBtn.text = if (gazeRecenterEnabled) "ON (2s)" else "OFF"
        gazeRecenterBtn.background = GradientDrawable().apply {
            setColor(context.getColor(if (gazeRecenterEnabled) R.color.caliber_surface_raised else R.color.caliber_obsidian))
            cornerRadius = 16f * density
            setStroke(((if (gazeRecenterEnabled) 2f else 1f) * density).toInt(), Color.parseColor(if (gazeRecenterEnabled) "#4ADE32" else "#64748B"))
        }
        remotePlayWhitelistBtn.text = if (remotePlayWhitelisted) {
            "${context.getString(R.string.console_parent_label)}: ${context.getString(R.string.console_parent_allowed)}"
        } else {
            "${context.getString(R.string.console_parent_label)}: ${context.getString(R.string.console_parent_locked)}"
        }
        remotePlayWhitelistBtn.background = GradientDrawable().apply {
            setColor(context.getColor(if (remotePlayWhitelisted) R.color.caliber_surface_raised else R.color.caliber_obsidian))
            cornerRadius = 16f * density
            setStroke(((if (remotePlayWhitelisted) 2f else 1f) * density).toInt(), Color.parseColor(if (remotePlayWhitelisted) "#4ADE32" else "#64748B"))
        }
        capButtons.forEach { (minVal, btn) ->
            val active = minVal == sessionCapMin
            btn.background = GradientDrawable().apply {
                setColor(context.getColor(if (active) R.color.caliber_surface_raised else R.color.caliber_obsidian))
                cornerRadius = 16f * density
                setStroke(((if (active) 2f else 1f) * density).toInt(), Color.parseColor(if (active) "#4ADE32" else "#64748B"))
            }
        }
    }

    private fun makeControlRow(
        label: String,
        minusId: String,
        valueView: TextView,
        plusId: String,
        onMinus: () -> Unit,
        onPlus: () -> Unit,
    ): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, (4f * density).toInt(), 0, (4f * density).toInt())
        addView(TextView(context).apply {
            text = label
            textSize = 12.5f
            setTextColor(Color.parseColor("#FFFFFF"))
            minWidth = (120f * density).toInt()
        })
        addView(makeBtn("−", "#0F172A", "#64748B", minusId, onClick = onMinus))
        addView(valueView)
        addView(makeBtn("+", "#0F172A", "#64748B", plusId, onClick = onPlus))
    }

    private fun makeBtn(
        label: String,
        fillHex: String,
        strokeHex: String,
        a11yId: String,
        strokeDp: Float = 1f,
        onClick: () -> Unit,
    ): TextView = TextView(context).apply {
        text = label
        contentDescription = a11yId
        textSize = 12.5f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setTextColor(Color.parseColor("#FFFFFF"))
        setPadding((16f * density).toInt(), (9f * density).toInt(), (16f * density).toInt(), (9f * density).toInt())
        minWidth = (48f * density).toInt()
        minHeight = (48f * density).toInt()
        background = GradientDrawable().apply {
            setColor(Color.parseColor(fillHex))
            cornerRadius = 16f * density
            setStroke((strokeDp * density).toInt(), Color.parseColor(strokeHex))
        }
        setOnClickListener {
            playConfirmPulse(this)
            onClick()
        }
    }

    override fun onDetachedFromWindow() {
        cancelAnimatorsRecursively(this)
        super.onDetachedFromWindow()
    }

    private fun cancelAnimatorsRecursively(view: View) {
        view.animate().cancel()
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                cancelAnimatorsRecursively(view.getChildAt(i))
            }
        }
    }

    private fun playConfirmPulse(view: View) {
        val plan = CaliberVrMotion.ConfirmPulse.plan(
            pressed = true,
            reduceMotion = !ValueAnimator.areAnimatorsEnabled(),
        )
        view.animate().cancel()
        if (plan.durationMs <= 0) {
            view.scaleX = CaliberVrMotion.ConfirmPulse.REST_SCALE
            view.scaleY = CaliberVrMotion.ConfirmPulse.REST_SCALE
            return
        }
        val halfMs = (plan.durationMs / 2L).coerceAtLeast(1L)
        view.animate()
            .scaleX(plan.targetScale)
            .scaleY(plan.targetScale)
            .setDuration(halfMs)
            .withEndAction {
                if (!view.isAttachedToWindow) return@withEndAction
                view.animate()
                    .scaleX(CaliberVrMotion.ConfirmPulse.REST_SCALE)
                    .scaleY(CaliberVrMotion.ConfirmPulse.REST_SCALE)
                    .setDuration(halfMs)
                    .start()
            }
            .start()
    }
}
