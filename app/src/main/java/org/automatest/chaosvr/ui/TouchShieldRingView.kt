// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import org.automatest.chaosvr.R
import org.automatest.chaosvr.safety.ShieldState
import kotlin.math.min

/**
 * Animated circular 5-second Touch-Shield progress ring.
 * Uses Caliber v2.0 colors with WCAG 2.2 SC 1.4.11 framing:
 *   #0F172A dark backdrop, #64748B track/frame, #4ADE32 hold progress, #C4162A brief abort flash, #FFFFFF text.
 */
class TouchShieldRingView(context: Context) : View(context) {
    private val density = context.resources.displayMetrics.density
    private val arcRect = RectF()
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(228, 15, 23, 42)
    }
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 7f * density
        color = context.getColor(R.color.caliber_focus_stroke)
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 7f * density
        strokeCap = Paint.Cap.ROUND
        color = context.getColor(R.color.voxel_emerald_luminous)
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.caliber_canvas)
        textSize = 14f * density
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }
    private val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.caliber_keyline)
        textSize = 11f * density
        textAlign = Paint.Align.CENTER
    }

    private var state: ShieldState = ShieldState.SHIELDED
    private var progress: Float = 0f
    private var remainingSec: Int = 5

    init {
        visibility = GONE
        contentDescription = "touch_shield_ring"
    }

    fun update(state: ShieldState, progress: Float, remainingSec: Int) {
        this.state = state
        this.progress = progress.coerceIn(0f, 1f)
        this.remainingSec = remainingSec.coerceAtLeast(0)
        visibility = if (state == ShieldState.HOLDING || state == ShieldState.ABORT_FLASH) VISIBLE else GONE
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width * 0.5f
        val cy = height * 0.5f
        val radius = min(width, height) * 0.42f
        canvas.drawCircle(cx, cy, radius + 12f * density, bgPaint)
        arcRect.set(cx - radius, cy - radius, cx + radius, cy + radius)
        canvas.drawArc(arcRect, 0f, 360f, false, trackPaint)
        if (state == ShieldState.ABORT_FLASH) {
            fillPaint.color = context.getColor(R.color.caliber_cyber_garnet)
            canvas.drawArc(arcRect, 0f, 360f, false, fillPaint)
            canvas.drawText("HOLD", cx, cy + 2f * density, labelPaint)
            canvas.drawText("Keep holding 5s", cx, cy + 18f * density, subPaint)
        } else {
            fillPaint.color = context.getColor(R.color.voxel_emerald_luminous)
            canvas.drawArc(arcRect, -90f, progress * 360f, false, fillPaint)
            canvas.drawText("${remainingSec}s", cx, cy + 4f * density, labelPaint)
            canvas.drawText("Unlocking…", cx, cy + 19f * density, subPaint)
        }
        // Dark surface anchor comment reference: #0F172A framed by #64748B / #FFFFFF.
    }
}
