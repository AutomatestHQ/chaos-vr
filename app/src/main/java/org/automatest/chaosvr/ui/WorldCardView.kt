// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import org.automatest.chaosvr.R
import org.automatest.chaosvr.gl.WorldBadgeKind
import org.automatest.chaosvr.gl.WorldTheme
import org.automatest.chaosvr.ui.caliber.CaliberVrMotion

/**
 * Chunky kid-friendly illustrated world card (>= 76dp tall, 20dp rounded corners)
 * rendered with custom Canvas artwork matching each 3D world's exact color mood.
 */
class WorldCardView(
    context: Context,
    val theme: WorldTheme,
    private val onSelected: (WorldTheme) -> Unit,
) : View(context) {
    private val density = context.resources.displayMetrics.density
    private val cornerPx = 20f * density
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val artPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 12.5f * density
        isFakeBoldText = true
    }
    private val tagPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(226, 232, 240)
        textSize = 11f * density
    }
    private var cachedGradientHeight: Int = -1
    private var cachedBgGradient: LinearGradient? = null
    private val cardRect = RectF()
    private val iconPath = Path()

    var selectedWorld: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    init {
        isClickable = true
        isFocusable = true
        contentDescription = "world_card_${theme.slug}"
        minimumWidth = (146f * density).toInt()
        minimumHeight = (CaliberVrMotion.FittsHitTargetGuard.enforceAndroidDp(82f) * density).toInt()
        setOnClickListener {
            playConfirmPulse()
            onSelected(theme)
        }
    }

    override fun onDetachedFromWindow() {
        animate().cancel()
        super.onDetachedFromWindow()
    }

    private fun playConfirmPulse() {
        val reduceMotion = !ValueAnimator.areAnimatorsEnabled()
        val plan = CaliberVrMotion.ConfirmPulse.plan(pressed = true, reduceMotion = reduceMotion)
        animate().cancel()
        if (plan.durationMs <= 0) {
            scaleX = CaliberVrMotion.ConfirmPulse.REST_SCALE
            scaleY = CaliberVrMotion.ConfirmPulse.REST_SCALE
            return
        }
        val halfMs = (plan.durationMs / 2L).coerceAtLeast(1L)
        animate()
            .scaleX(plan.targetScale)
            .scaleY(plan.targetScale)
            .setDuration(halfMs)
            .withEndAction {
                if (!isAttachedToWindow) return@withEndAction
                animate()
                    .scaleX(CaliberVrMotion.ConfirmPulse.REST_SCALE)
                    .scaleY(CaliberVrMotion.ConfirmPulse.REST_SCALE)
                    .setDuration(halfMs)
                    .start()
            }
            .start()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = (154f * density).toInt()
        val h = (84f * density).toInt()
        setMeasuredDimension(w, h)
    }

    override fun onDraw(canvas: Canvas) {
        val pad = 4f * density
        cardRect.set(pad, pad, width - pad, height - pad)
        val topCol = Color.rgb(
            (theme.skyTop.r * 255).toInt().coerceIn(0, 255),
            (theme.skyTop.g * 255).toInt().coerceIn(0, 255),
            (theme.skyTop.b * 255).toInt().coerceIn(0, 255),
        )
        val botCol = Color.rgb(
            (theme.cardBottom.r * 255).toInt().coerceIn(0, 255),
            (theme.cardBottom.g * 255).toInt().coerceIn(0, 255),
            (theme.cardBottom.b * 255).toInt().coerceIn(0, 255),
        )
        val accentCol = Color.rgb(
            (theme.cardAccent.r * 255).toInt().coerceIn(0, 255),
            (theme.cardAccent.g * 255).toInt().coerceIn(0, 255),
            (theme.cardAccent.b * 255).toInt().coerceIn(0, 255),
        )

        if (cachedBgGradient == null || cachedGradientHeight != height) {
            cachedGradientHeight = height
            cachedBgGradient = LinearGradient(0f, cardRect.top, 0f, cardRect.bottom, topCol, botCol, Shader.TileMode.CLAMP)
        }
        bgPaint.shader = cachedBgGradient
        canvas.drawRoundRect(cardRect, cornerPx, cornerPx, bgPaint)

        // Playful horizon band
        artPaint.style = Paint.Style.FILL
        artPaint.color = Color.argb(65, 255, 255, 255)
        canvas.drawCircle(width - 28f * density, 24f * density, 16f * density, artPaint)

        drawBadgeIcon(canvas, width - 28f * density, 26f * density, 12f * density, accentCol)

        // Title and short tagline (surrogate-safe truncation inside 20dp corner clearance)
        canvas.drawText(theme.title, 14f * density, height - 28f * density, titlePaint)
        val maxTagWidth = (width - 32f * density).coerceAtLeast(0f)
        val shortTag = if (tagPaint.measureText(theme.tagline) <= maxTagWidth) {
            theme.tagline
        } else {
            val avail = (maxTagWidth - tagPaint.measureText("…")).coerceAtLeast(0f)
            var cut = tagPaint.breakText(theme.tagline, true, avail, null).coerceAtLeast(0)
            if (cut > 0 && theme.tagline[cut - 1].isHighSurrogate()) cut -= 1
            theme.tagline.take(cut) + "…"
        }
        canvas.drawText(shortTag, 14f * density, height - 13f * density, tagPaint)

        // Active Voxel Emerald focus border (#4ADE32) vs calm hairline
        strokePaint.strokeWidth = (if (selectedWorld) 2f else 1.5f) * density
        strokePaint.color = if (selectedWorld) Color.parseColor("#4ADE32") else context.getColor(R.color.caliber_focus_stroke)
        canvas.drawRoundRect(cardRect, cornerPx, cornerPx, strokePaint)
    }

    private fun drawBadgeIcon(canvas: Canvas, cx: Float, cy: Float, r: Float, accent: Int) {
        artPaint.color = accent
        iconPath.reset()
        when (theme.badge) {
            WorldBadgeKind.BASTION -> {
                canvas.drawRect(cx - r * 0.7f, cy - r * 0.2f, cx + r * 0.7f, cy + r * 0.7f, artPaint)
                canvas.drawRect(cx - r * 0.75f, cy - r * 0.75f, cx - r * 0.3f, cy - r * 0.1f, artPaint)
                canvas.drawRect(cx + r * 0.3f, cy - r * 0.75f, cx + r * 0.75f, cy - r * 0.1f, artPaint)
            }
            WorldBadgeKind.TELESCOPE, WorldBadgeKind.ORBIT -> {
                canvas.drawCircle(cx, cy, r * 0.55f, artPaint)
                strokePaint.color = Color.WHITE
                strokePaint.strokeWidth = 2f * density
                canvas.drawOval(cx - r, cy - r * 0.32f, cx + r, cy + r * 0.32f, strokePaint)
            }
            WorldBadgeKind.CORAL -> {
                canvas.drawCircle(cx - r * 0.3f, cy + r * 0.1f, r * 0.38f, artPaint)
                canvas.drawCircle(cx + r * 0.35f, cy - r * 0.1f, r * 0.42f, artPaint)
                canvas.drawCircle(cx, cy - r * 0.45f, r * 0.32f, artPaint)
            }
            WorldBadgeKind.TREEHOUSE, WorldBadgeKind.VOLCANO -> {
                iconPath.moveTo(cx, cy - r * 0.9f)
                iconPath.lineTo(cx + r * 0.85f, cy + r * 0.65f)
                iconPath.lineTo(cx - r * 0.85f, cy + r * 0.65f)
                iconPath.close()
                canvas.drawPath(iconPath, artPaint)
            }
            WorldBadgeKind.AURORA -> {
                strokePaint.color = accent
                strokePaint.strokeWidth = 3f * density
                iconPath.moveTo(cx - r, cy + r * 0.25f)
                iconPath.quadTo(cx - r * 0.3f, cy - r * 0.9f, cx + r * 0.2f, cy)
                iconPath.quadTo(cx + r * 0.6f, cy + r * 0.6f, cx + r, cy - r * 0.3f)
                canvas.drawPath(iconPath, strokePaint)
            }
            WorldBadgeKind.CINEMA -> {
                canvas.drawRoundRect(cx - r * 0.9f, cy - r * 0.55f, cx + r * 0.9f, cy + r * 0.55f, 4f, 4f, artPaint)
            }
            WorldBadgeKind.GEARS -> {
                canvas.drawCircle(cx, cy, r * 0.68f, artPaint)
                artPaint.color = context.getColor(R.color.caliber_obsidian)
                canvas.drawCircle(cx, cy, r * 0.28f, artPaint)
            }
            WorldBadgeKind.LANTERN -> {
                canvas.drawRoundRect(cx - r * 0.48f, cy - r * 0.62f, cx + r * 0.48f, cy + r * 0.62f, 8f, 8f, artPaint)
            }
        }
    }
}
