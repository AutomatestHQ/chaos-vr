// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.ui

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import org.automatest.chaosvr.media.CompanionPairingConfig

/**
 * Simple parent pairing dialog for connecting Chaos VR to the local Companion LAN Server
 * via chaosvr://pair?... URI (strictly TLSv1.3 pinned SPKI SHA-256 + bearer token).
 */
object CompanionPairDialog {
    fun show(
        context: Context,
        existing: CompanionPairingConfig?,
        onPaired: (CompanionPairingConfig) -> Unit,
        onClear: () -> Unit = {},
    ) {
        val density = context.resources.displayMetrics.density
        val pad = (16f * density).toInt()
        val titleRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(pad, (12f * density).toInt(), (10f * density).toInt(), (4f * density).toInt())
        }
        val titleText = TextView(context).apply {
            text = "Pair Companion Computer"
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#FFFFFF"))
        }
        val closeBtn = TextView(context).apply {
            text = "✕"
            contentDescription = "companion_pair_close_x"
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#FFFFFF"))
            val sz = (44f * density).toInt()
            minWidth = sz
            minHeight = sz
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#0F172A"))
                cornerRadius = 22f * density
                setStroke((1.5f * density).toInt(), Color.parseColor("#64748B"))
            }
        }
        titleRow.addView(titleText, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        titleRow.addView(closeBtn)

        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        val uriField = EditText(context).apply {
            hint = "chaosvr://pair?host=192.168.x.x&port=8765&pin=...&token=..."
            setText(existing?.toPairingUri().orEmpty())
            setSingleLine(false)
            maxLines = 4
            setSelectAllOnFocus(true)
        }
        box.addView(uriField)

        val dialog = AlertDialog.Builder(context)
            .setCustomTitle(titleRow)
            .setMessage("Paste the pinned pairing URI printed by chaos-vr-baker --serve:")
            .setView(box)
            .setPositiveButton("Connect") { _, _ ->
                val cfg = CompanionPairingConfig.parsePairingUri(uriField.text?.toString().orEmpty())
                if (cfg != null) {
                    onPaired(cfg)
                }
            }
            .setNeutralButton("Clear") { _, _ ->
                onClear()
            }
            .setNegativeButton("Cancel", null)
            .create()
        closeBtn.setOnClickListener { dialog.dismiss() }
        dialog.setOnShowListener {
            if (!uriField.text.isNullOrEmpty()) {
                uriField.requestFocus()
                uriField.selectAll()
            }
        }
        dialog.show()
    }
}
