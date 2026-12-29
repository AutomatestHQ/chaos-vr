// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import org.automatest.chaosvr.R
import org.automatest.chaosvr.worlds.BastionSlot

/**
 * Playable 1-button VR Stereo / Voxel Bastion HUD with dawn progress bar, counters,
 * 3-slot visual hotbar, tap/hold action button, and discreet Parents unlock hold button.
 */
class BastionHudView(
    context: Context,
    private val onSelectSlot: (BastionSlot) -> Unit,
    private val onActionTap: () -> Unit,
    private val onActionHoldWalk: () -> Unit,
    private val onParentHoldStart: () -> Unit,
    private val onParentHoldEnd: () -> Unit,
) : FrameLayout(context) {
    private val density = context.resources.displayMetrics.density
    private val statsView: TextView
    private val dawnBar: ProgressBar
    private val slotViews = mutableMapOf<BastionSlot, TextView>()
    private var actionDownMs = 0L

    init {
        visibility = GONE
        val padH = (16f * density).toInt()
        val padV = (12f * density).toInt()

        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(padH, padV, padH, padV)
        }

        val statsCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((14f * density).toInt(), (8f * density).toInt(), (14f * density).toInt(), (8f * density).toInt())
            background = GradientDrawable().apply {
                setColor(Color.argb(220, 22, 32, 51))
                cornerRadius = 16f * density
                setStroke((1f * density).toInt(), Color.parseColor("#293548"))
            }
        }

        statsView = TextView(context).apply {
            text = context.getString(R.string.bastion_stats_initial)
            contentDescription = "bastion_stats_text"
            textSize = 12.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#FFFFFF"))
        }

        dawnBar = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            progressTintList = ColorStateList.valueOf(Color.parseColor("#4ADE32"))
            progressBackgroundTintList = ColorStateList.valueOf(Color.parseColor("#334155"))
            layoutParams = LinearLayout.LayoutParams((190f * density).toInt(), (8f * density).toInt()).apply {
                topMargin = (5f * density).toInt()
            }
        }

        statsCard.addView(statsView)
        statsCard.addView(dawnBar)

        val unlockBtn = TextView(context).apply {
            text = context.getString(R.string.bastion_parents_exit)
            contentDescription = "vr_parent_unlock_btn"
            textSize = 12.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#FFFFFF"))
            setPadding((16f * density).toInt(), (10f * density).toInt(), (16f * density).toInt(), (10f * density).toInt())
            background = GradientDrawable().apply {
                setColor(Color.argb(220, 22, 32, 51))
                cornerRadius = 18f * density
                setStroke((1f * density).toInt(), Color.parseColor("#64748B"))
            }
            setOnTouchListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        onParentHoldStart()
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        onParentHoldEnd()
                        true
                    }
                    else -> false
                }
            }
        }

        topRow.addView(statsCard)
        topRow.addView(View(context).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        })
        topRow.addView(unlockBtn)

        addView(
            topRow,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.TOP),
        )

        // Bottom hotbar + tactile 1-button action trigger
        val bottomRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(padH, 0, padH, (14f * density).toInt())
        }

        val wallBtn = makeSlotBtn("WALL", "hotbar_wall", BastionSlot.WALL)
        val beaconBtn = makeSlotBtn("BEACON", "hotbar_beacon", BastionSlot.EMERALD_BEACON)
        val pickBtn = makeSlotBtn("PICK", "hotbar_pick", BastionSlot.PICK)
        slotViews[BastionSlot.WALL] = wallBtn
        slotViews[BastionSlot.EMERALD_BEACON] = beaconBtn
        slotViews[BastionSlot.PICK] = pickBtn

        val actionBtn = TextView(context).apply {
            text = context.getString(R.string.bastion_action_label)
            contentDescription = "bastion_action_btn"
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#FFFFFF"))
            setPadding((22f * density).toInt(), (13f * density).toInt(), (22f * density).toInt(), (13f * density).toInt())
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#3C8527"))
                cornerRadius = 24f * density
                setStroke((2f * density).toInt(), Color.parseColor("#4ADE32"))
            }
            setOnTouchListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        actionDownMs = System.currentTimeMillis()
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        val heldMs = System.currentTimeMillis() - actionDownMs
                        if (heldMs >= 400L) onActionHoldWalk() else onActionTap()
                        true
                    }
                    else -> false
                }
            }
        }

        bottomRow.addView(wallBtn)
        bottomRow.addView(spacer(8))
        bottomRow.addView(beaconBtn)
        bottomRow.addView(spacer(8))
        bottomRow.addView(pickBtn)
        bottomRow.addView(spacer(16))
        bottomRow.addView(actionBtn)

        addView(
            bottomRow,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM),
        )
        highlightSlot(BastionSlot.WALL)
    }

    fun updateState(
        walls: Int,
        beacons: Int,
        shards: Int,
        sprites: Int,
        dawnFrac: Float,
        activeSlot: BastionSlot,
    ) {
        statsView.text = context.getString(R.string.bastion_stats_fmt, walls, beacons, shards, sprites)
        dawnBar.progress = (dawnFrac * 100f).toInt().coerceIn(0, 100)
        highlightSlot(activeSlot)
    }

    private fun highlightSlot(selected: BastionSlot) {
        slotViews.forEach { (slot, view) ->
            val active = slot == selected
            view.background = GradientDrawable().apply {
                setColor(if (active) context.getColor(R.color.caliber_surface_raised) else Color.argb(220, 22, 32, 51))
                cornerRadius = 16f * density
                setStroke((if (active) 2f else 1f).let { (it * density).toInt() }, Color.parseColor(if (active) "#4ADE32" else "#64748B"))
            }
        }
    }

    private fun makeSlotBtn(label: String, a11yId: String, slot: BastionSlot): TextView = TextView(context).apply {
        text = label
        contentDescription = a11yId
        textSize = 12.5f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setTextColor(Color.parseColor("#FFFFFF"))
        setPadding((16f * density).toInt(), (11f * density).toInt(), (16f * density).toInt(), (11f * density).toInt())
        setOnClickListener {
            highlightSlot(slot)
            onSelectSlot(slot)
        }
    }

    private fun spacer(dp: Int) = View(context).apply {
        layoutParams = LinearLayout.LayoutParams((dp * density).toInt(), 1)
    }
}
