// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.ui

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.automatest.chaosvr.R
import org.automatest.chaosvr.media.CompanionPairingConfig

/**
 * Simple parent pairing dialog for connecting Chaos VR to the local Companion LAN Server
 * via chaosvr://pair?... URI (strictly TLSv1.3 pinned SPKI SHA-256 + bearer token).
 * Styled with Caliber v2.0 obsidian surface (#162033), #64748B interactive strokes,
 * 14/12.5/11sp chrome typography, and explicit ✕ close button.
 */
object CompanionPairDialog {
    fun show(
        context: Context,
        existing: CompanionPairingConfig?,
        onPaired: (CompanionPairingConfig) -> Unit,
        onClear: () -> Unit = {},
        onDismiss: () -> Unit = {},
    ): Dialog {
        val dm = context.resources.displayMetrics
        val density = dm.density
        val pad = (16f * density).toInt()
        val strokePx = (1f * density).toInt().coerceAtLeast(1)

        val dialog = Dialog(context)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, (14f * density).toInt(), pad, pad)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#162033"))
                cornerRadius = 16f * density
                setStroke(strokePx, context.getColor(R.color.caliber_focus_stroke))
            }
        }

        val titleRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleText = TextView(context).apply {
            text = context.getString(R.string.companion_pair_title)
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#FFFFFF"))
        }
        val closeBtn = TextView(context).apply {
            text = "✕"
            contentDescription = "companion_pair_close_x"
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            setTextColor(Color.parseColor("#FFFFFF"))
            val sz = (44f * density).toInt()
            minWidth = sz
            minHeight = sz
            background = GradientDrawable().apply {
                setColor(context.getColor(R.color.caliber_obsidian))
                cornerRadius = 22f * density
                setStroke(strokePx, context.getColor(R.color.caliber_focus_stroke))
            }
            setOnClickListener { dialog.dismiss() }
        }
        titleRow.addView(titleText, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        titleRow.addView(closeBtn)
        card.addView(titleRow)

        val messageView = TextView(context).apply {
            text = context.getString(R.string.companion_pair_prompt)
            textSize = 12.5f
            setTextColor(Color.parseColor("#CBD5E1"))
            setPadding(0, (10f * density).toInt(), 0, (10f * density).toInt())
        }
        card.addView(messageView)

        val uriField = EditText(context).apply {
            hint = "chaosvr://pair?host=192.168.x.x&port=8765&pin=...&token=..."
            textSize = 11f
            setTextColor(Color.parseColor("#FFFFFF"))
            setHintTextColor(Color.parseColor("#94A3B8"))
            setText(existing?.toPairingUri().orEmpty())
            setSingleLine(false)
            maxLines = 4
            setSelectAllOnFocus(true)
            val fieldPad = (10f * density).toInt()
            setPadding(fieldPad, fieldPad, fieldPad, fieldPad)
            background = GradientDrawable().apply {
                setColor(context.getColor(R.color.caliber_obsidian))
                cornerRadius = 10f * density
                setStroke(strokePx, context.getColor(R.color.caliber_focus_stroke))
            }
        }
        card.addView(
            uriField,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT),
        )

        val errorView = TextView(context).apply {
            text = context.getString(R.string.companion_pair_invalid_uri)
            textSize = 11f
            setTextColor(Color.parseColor("#FFFFFF"))
            val ePad = (8f * density).toInt()
            setPadding(ePad, (6f * density).toInt(), ePad, (6f * density).toInt())
            background = GradientDrawable().apply {
                setColor(context.getColor(R.color.caliber_cyber_garnet))
                cornerRadius = 8f * density
                setStroke(strokePx, context.getColor(R.color.caliber_focus_stroke))
            }
            visibility = View.GONE
        }
        card.addView(
            errorView,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = (8f * density).toInt()
            },
        )
        uriField.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                errorView.visibility = View.GONE
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })

        fun makeActionBtn(label: String, bgHex: String, onClick: () -> Unit): TextView =
            TextView(context).apply {
                text = label
                textSize = 12.5f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                isClickable = true
                isFocusable = true
                setTextColor(Color.parseColor("#FFFFFF"))
                minHeight = (44f * density).toInt()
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
            setPadding(0, (14f * density).toInt(), 0, 0)
        }
        val gapPx = (8f * density).toInt()
        val clearBtn = makeActionBtn("Clear", "#1E293B") {
            onClear()
            dialog.dismiss()
        }
        val cancelBtn = makeActionBtn("Cancel", "#1E293B") {
            dialog.dismiss()
        }
        val connectBtn = makeActionBtn("Connect", "#3C8527") {
            val cfg = CompanionPairingConfig.parsePairingUri(uriField.text?.toString().orEmpty())
            if (cfg != null) {
                errorView.visibility = View.GONE
                onPaired(cfg)
                dialog.dismiss()
            } else {
                errorView.visibility = View.VISIBLE
            }
        }
        actionsRow.addView(clearBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            rightMargin = gapPx
        })
        actionsRow.addView(cancelBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            rightMargin = gapPx
        })
        actionsRow.addView(connectBtn)
        card.addView(actionsRow)

        val scroller = ScrollView(context).apply {
            isFillViewport = false
            addView(card, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        dialog.setContentView(scroller)
        val targetW = minOf(dm.widthPixels - (32f * density).toInt(), (520f * density).toInt())
            .coerceAtLeast((240f * density).toInt())
        @Suppress("DEPRECATION")
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        dialog.window?.setLayout(targetW, ViewGroup.LayoutParams.WRAP_CONTENT)
        dialog.setOnShowListener {
            if (!uriField.text.isNullOrEmpty()) {
                uriField.requestFocus()
                uriField.selectAll()
            }
        }
        dialog.setOnDismissListener { onDismiss() }
        dialog.show()
        return dialog
    }
}
