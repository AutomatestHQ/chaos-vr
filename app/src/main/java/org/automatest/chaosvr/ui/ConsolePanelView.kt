// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import org.automatest.chaosvr.R
import org.automatest.chaosvr.media.RemotePlayImmersiveMode
import org.automatest.chaosvr.media.RemotePlayPreflightReport
import org.automatest.chaosvr.media.RemotePlayTargetApp
import java.util.Locale

/**
 * Caliber v2.1 Console / PlayStation VR Gaming panel (Wave 1, PS-D3):
 * Uses canonical R.color.* tokens from colors.xml (zero inline hex literals where tokens exist).
 */
class ConsolePanelView(
    context: Context,
    private val onCycleMode: () -> Unit,
    private val onCycleTarget: () -> Unit,
    private val onSwitchToBridge: () -> Unit,
    private val onDismissBlackout: () -> Unit,
    private val onEnterVrGaming: () -> Unit,
    private val onClosePanel: () -> Unit,
) : LinearLayout(context) {
    private val density = context.resources.displayMetrics.density
    private val colObsidian = context.getColor(R.color.caliber_obsidian)
    private val colSurface = context.getColor(R.color.caliber_surface)
    private val colHairline = context.getColor(R.color.caliber_hairline)
    private val colStroke = context.getColor(R.color.caliber_focus_stroke)
    private val colCanvas = context.getColor(R.color.caliber_canvas)
    private val colKeyline = context.getColor(R.color.caliber_keyline)
    private val colGarnet = context.getColor(R.color.caliber_cyber_garnet)
    private val colEmeraldPrimary = context.getColor(R.color.voxel_emerald_primary)
    private val colEmeraldLuminous = context.getColor(R.color.voxel_emerald_luminous)

    private val preflightStatusView: TextView
    private val modeBtn: TextView
    private val targetBtn: TextView
    private val fpsRttBadge: TextView
    private val enterVrBtn: TextView
    private val blackoutBannerRow: LinearLayout
    private val blackoutBannerText: TextView

    init {
        orientation = VERTICAL
        val padH = (12f * density).toInt()
        setPadding(padH, 0, padH, (2f * density).toInt())

        val cardBg = Color.argb(
            230,
            Color.red(colSurface),
            Color.green(colSurface),
            Color.blue(colSurface),
        )
        val card = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding((10f * density).toInt(), (6f * density).toInt(), (10f * density).toInt(), (6f * density).toInt())
            background = roundCard(cardBg, colHairline, 16f, 1f)
        }

        val headerRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleView = TextView(context).apply {
            text = "CONSOLE / PLAYSTATION VR"
            textSize = 12.5f
            typeface = Typeface.DEFAULT_BOLD
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(colCanvas)
        }
        fpsRttBadge = TextView(context).apply {
            text = "0 FPS • -- ms"
            contentDescription = "console_fps_rtt_badge"
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(colEmeraldLuminous)
            setPadding((10f * density).toInt(), (4f * density).toInt(), (10f * density).toInt(), (4f * density).toInt())
            background = roundCard(colObsidian, colHairline, 12f, 1f)
        }
        val closeBtn = TextView(context).apply {
            text = "✕"
            contentDescription = "console_panel_close_btn"
            textSize = 12.5f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(colCanvas)
            val sz = (48f * density).toInt()
            minWidth = sz
            minHeight = sz
            background = roundCard(colObsidian, colStroke, 24f, 1f)
            setOnClickListener { onClosePanel() }
        }
        headerRow.addView(titleView, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        headerRow.addView(gap(8))
        headerRow.addView(fpsRttBadge)
        headerRow.addView(gap(8))
        headerRow.addView(closeBtn)

        // Blackout recovery banner (WCAG 2.2 SC 1.4.11: Cyber Garnet paired with Calm Canvas framing)
        blackoutBannerText = TextView(context).apply {
            text = context.getString(R.string.console_blackout_recovery)
            contentDescription = "console_blackout_banner"
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(colCanvas)
            setPadding((10f * density).toInt(), (6f * density).toInt(), (10f * density).toInt(), (6f * density).toInt())
            background = roundCard(colGarnet, colCanvas, 12f, 1.5f)
        }
        val switchBridgeBtn = makePill(
            context.getString(R.string.console_switch_bridge),
            colObsidian,
            colStroke,
            colCanvas,
            "console_switch_bridge_btn",
            onSwitchToBridge,
        )
        val dismissBlackoutBtn = TextView(context).apply {
            text = "✕"
            contentDescription = "console_blackout_dismiss_btn"
            textSize = 12.5f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(colCanvas)
            val sz = (48f * density).toInt()
            minWidth = sz
            minHeight = sz
            background = roundCard(colObsidian, colStroke, 24f, 1f)
            setOnClickListener { onDismissBlackout() }
        }
        blackoutBannerRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = GONE
            setPadding(0, (4f * density).toInt(), 0, (4f * density).toInt())
            addView(blackoutBannerText, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(gap(6))
            addView(switchBridgeBtn)
            addView(gap(6))
            addView(dismissBlackoutBtn)
        }

        preflightStatusView = TextView(context).apply {
            text = "Parent Gate: LOCKED • Target: PXPlay"
            contentDescription = "console_preflight_status"
            textSize = 11f
            setTextColor(colKeyline)
            setPadding((8f * density).toInt(), (6f * density).toInt(), (8f * density).toInt(), (6f * density).toInt())
            background = roundCard(colObsidian, colHairline, 12f, 1f)
        }

        val controlsScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
        }
        val controlsRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (6f * density).toInt(), 0, 0)
        }
        targetBtn = makePill("APP: PXPlay", colSurface, colStroke, colCanvas, "console_target_btn", onCycleTarget)
        modeBtn = makePill("MODE: VR 180 Panini Dome", colSurface, colStroke, colCanvas, "console_mode_btn", onCycleMode)
        enterVrBtn = TextView(context).apply {
            text = context.getString(R.string.console_enter_vr_gaming)
            contentDescription = "console_play_vr_btn"
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(colCanvas)
            setPadding((22f * density).toInt(), (8f * density).toInt(), (22f * density).toInt(), (8f * density).toInt())
            minHeight = (44f * density).toInt()
            background = roundCard(colEmeraldPrimary, colEmeraldLuminous, 22f, 2f)
            setOnClickListener { onEnterVrGaming() }
        }
        controlsRow.addView(targetBtn)
        controlsRow.addView(gap(8))
        controlsRow.addView(modeBtn)
        controlsRow.addView(gap(12))
        controlsRow.addView(enterVrBtn)
        controlsScroll.addView(controlsRow)

        card.addView(headerRow)
        card.addView(blackoutBannerRow)
        card.addView(gapV(4))
        card.addView(preflightStatusView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        card.addView(controlsScroll)
        addView(card, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    fun updateState(
        report: RemotePlayPreflightReport,
        mode: RemotePlayImmersiveMode,
        target: RemotePlayTargetApp,
        companionPaired: Boolean,
        fps: Float,
        rttMs: Int,
        blackoutDetected: Boolean,
    ) {
        val gateLabel = if (report.parentApproved) "APPROVED" else "LOCKED"
        val bridgeLabel = if (companionPaired) "Paired" else "Not Paired"
        val lines = buildList {
            add("Parent Gate: $gateLabel • Target: ${target.displayName} • Ingest: ${report.ingestTier.name}")
            add("ROG Bridge: $bridgeLabel • Controller: ${report.controllerModel.label}")
            report.radioCoexistenceHint?.let { add("Radio: $it") }
            report.accessibilityConflictWarning?.let { add("A11y: $it") }
            report.flagSecureRiskWarning?.let { add("Warning: $it") }
        }
        preflightStatusView.text = lines.joinToString("\n")
        targetBtn.text = "APP: ${target.displayName}"
        modeBtn.text = "MODE: ${mode.label}"
        val rttLabel = if (rttMs >= 0) "$rttMs ms" else "-- ms"
        fpsRttBadge.text = String.format(Locale.US, "%.0f FPS • %s", fps, rttLabel)
        blackoutBannerRow.visibility = if (blackoutDetected) VISIBLE else GONE
        enterVrBtn.alpha = if (report.canStartSession) 1.0f else 0.55f
    }

    private fun makePill(
        label: String,
        fillColor: Int,
        strokeColor: Int,
        textColor: Int,
        a11yId: String,
        onClick: () -> Unit,
    ): TextView = TextView(context).apply {
        text = label
        contentDescription = a11yId
        textSize = 11f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.END
        setTextColor(textColor)
        setPadding((14f * density).toInt(), (8f * density).toInt(), (14f * density).toInt(), (8f * density).toInt())
        minHeight = (48f * density).toInt()
        background = roundCard(fillColor, strokeColor, 20f, 1f)
        setOnClickListener { onClick() }
    }

    private fun roundCard(fillColor: Int, strokeColor: Int, radiusDp: Float, strokeDp: Float) =
        GradientDrawable().apply {
            setColor(fillColor)
            cornerRadius = radiusDp * density
            setStroke((strokeDp * density).toInt(), strokeColor)
        }

    private fun gap(dp: Int) = View(context).apply {
        layoutParams = LayoutParams((dp * density).toInt(), 1)
    }

    private fun gapV(dp: Int) = View(context).apply {
        layoutParams = LayoutParams(1, (dp * density).toInt())
    }
}
