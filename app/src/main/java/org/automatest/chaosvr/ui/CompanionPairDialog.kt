// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.ui

import android.app.AlertDialog
import android.content.Context
import android.widget.EditText
import android.widget.LinearLayout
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
            .setTitle("Pair Companion Computer")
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
        dialog.setOnShowListener {
            if (!uriField.text.isNullOrEmpty()) {
                uriField.requestFocus()
                uriField.selectAll()
            }
        }
        dialog.show()
    }
}
