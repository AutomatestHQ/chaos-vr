// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.ui

import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.ViewGroup
import android.view.Window
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.automatest.chaosvr.R

/**
 * ADB-free in-app Caliber v2.1 Diagnostics & Crash Logs Sheet (`#103`).
 * Displays Zero-PII scrubbed JSONL ring/crash entries with Copy & Share actions,
 * honoring Caliber v2.1 Light/Dark theme parity.
 */
object CaliberDiagnosticsSheetView {
    fun show(
        context: Context,
        scrubbedJsonl: String,
        droppedEvents: Long,
        onStatusFeedback: (String) -> Unit = {},
    ): Dialog {
        val dm = context.resources.displayMetrics
        val density = dm.density
        val pad = (16f * density).toInt()
        val strokePx = (1f * density).toInt().coerceAtLeast(1)
        val darkTheme = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) != Configuration.UI_MODE_NIGHT_NO

        val surfaceHex = if (darkTheme) "#162033" else "#FFFFFF"
        val insetHex = if (darkTheme) "#0F172A" else "#F8FAFC"
        val primaryTextHex = if (darkTheme) "#FFFFFF" else "#0F172A"
        val mutedTextHex = if (darkTheme) "#CBD5E1" else "#475569"
        val secondaryBtnHex = if (darkTheme) "#1E293B" else "#E2E8F0"
        val secondaryBtnTextHex = if (darkTheme) "#FFFFFF" else "#0F172A"

        val dialog = Dialog(context)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, (14f * density).toInt(), pad, pad)
            background = GradientDrawable().apply {
                setColor(Color.parseColor(surfaceHex))
                cornerRadius = 16f * density
                setStroke(strokePx, Color.parseColor("#64748B"))
            }
        }

        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleView = TextView(context).apply {
            text = context.getString(R.string.parent_diagnostics_title)
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor(primaryTextHex))
        }
        val closeX = TextView(context).apply {
            text = "✕"
            contentDescription = "diagnostics_close_x"
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor(primaryTextHex))
            val sz = (48f * density).toInt()
            minWidth = sz
            minHeight = sz
            background = GradientDrawable().apply {
                setColor(Color.parseColor(insetHex))
                cornerRadius = 24f * density
                setStroke(strokePx, Color.parseColor("#64748B"))
            }
            setOnClickListener { dialog.dismiss() }
        }
        headerRow.addView(titleView, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        headerRow.addView(closeX)
        card.addView(headerRow)

        val metaView = TextView(context).apply {
            val lineCount = if (scrubbedJsonl.isBlank()) 0 else scrubbedJsonl.lines().size
            text = "Schema: chaosvr-diag-jsonl/v1 • Zero-PII • Records: $lineCount • Dropped: $droppedEvents"
            textSize = 11f
            setTextColor(Color.parseColor(mutedTextHex))
            setPadding(0, (6f * density).toInt(), 0, (10f * density).toInt())
        }
        card.addView(metaView)

        val bodyPayload = scrubbedJsonl.ifBlank { "No diagnostic or crash records captured yet." }
        val logTextView = TextView(context).apply {
            text = bodyPayload
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor(primaryTextHex))
            setTextIsSelectable(true)
            val lp = (10f * density).toInt()
            setPadding(lp, lp, lp, lp)
            background = GradientDrawable().apply {
                setColor(Color.parseColor(insetHex))
                cornerRadius = 10f * density
                setStroke(strokePx, Color.parseColor("#64748B"))
            }
        }
        val logScroll = ScrollView(context).apply {
            addView(logTextView, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        card.addView(
            logScroll,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (200f * density).toInt()),
        )

        fun copyReportToClipboard(): Boolean {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return false
            cm.setPrimaryClip(ClipData.newPlainText("Chaos VR Diagnostics", bodyPayload))
            return true
        }

        fun makeActionBtn(label: String, bgHex: String, fgHex: String, a11yId: String, onClick: () -> Unit): TextView =
            TextView(context).apply {
                text = label
                contentDescription = a11yId
                textSize = 12.5f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setTextColor(Color.parseColor(fgHex))
                minHeight = (48f * density).toInt()
                val hPad = (14f * density).toInt()
                setPadding(hPad, (8f * density).toInt(), hPad, (8f * density).toInt())
                background = GradientDrawable().apply {
                    setColor(Color.parseColor(bgHex))
                    cornerRadius = 10f * density
                    setStroke(strokePx, Color.parseColor("#64748B"))
                }
                setOnClickListener { onClick() }
            }

        val actionsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            setPadding(0, (12f * density).toInt(), 0, 0)
        }
        val gapPx = (8f * density).toInt()
        val copyBtn = makeActionBtn("Copy Scrubbed Report", secondaryBtnHex, secondaryBtnTextHex, "diagnostics_copy_btn") {
            copyReportToClipboard()
            onStatusFeedback("Copied Zero-PII diagnostic report.")
        }
        val shareBtn = makeActionBtn("Share JSONL Bundle", "#3C8527", "#FFFFFF", "diagnostics_share_btn") {
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, "Chaos VR Zero-PII Diagnostic Bundle")
                putExtra(Intent.EXTRA_TEXT, bodyPayload)
            }
            try {
                context.startActivity(Intent.createChooser(shareIntent, "Share Chaos VR Diagnostics"))
            } catch (_: Throwable) {
                val copied = copyReportToClipboard()
                onStatusFeedback(
                    if (copied) "No share target available — copied to clipboard instead."
                    else "No share target available.",
                )
            }
        }
        actionsRow.addView(copyBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            rightMargin = gapPx
        })
        actionsRow.addView(shareBtn)
        card.addView(actionsRow)

        val outerScroll = ScrollView(context).apply {
            addView(card, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        dialog.setContentView(outerScroll)
        val targetW = minOf(dm.widthPixels - (32f * density).toInt(), (560f * density).toInt())
            .coerceAtLeast((260f * density).toInt())
        dialog.window?.setLayout(targetW, ViewGroup.LayoutParams.WRAP_CONTENT)
        dialog.show()
        return dialog
    }
}
