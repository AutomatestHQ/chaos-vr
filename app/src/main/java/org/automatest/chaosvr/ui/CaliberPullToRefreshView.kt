// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.ui

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import org.automatest.chaosvr.ui.caliber.CaliberAsyncAction
import org.automatest.chaosvr.ui.caliber.CaliberAsyncActionPhase
import org.automatest.chaosvr.ui.caliber.CaliberAsyncActionSnapshot
import org.automatest.chaosvr.ui.caliber.CaliberHapticCue
import org.automatest.chaosvr.ui.caliber.CaliberPullToRefreshPolicy
import kotlin.math.abs

/**
 * Native Android View pull-to-refresh scroll container styled with Caliber v2.1 + Voxel Emerald
 * (#3C8527 / #4ADE32 on #0F172A / #162033, never #4ADE32 text on #3C8527), RubberBandBoundary
 * pull physics, 0ms reduced-motion snap, and bounded maxHeightPx for landscape overlays.
 */
class CaliberPullToRefreshScrollView(
    context: Context,
    private val scrollView: ScrollView,
    private val onRefreshTriggered: () -> Unit,
) : FrameLayout(context) {
    private val density = context.resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    private val indicatorPill: LinearLayout
    private val indicatorSpinner: ProgressBar
    private val indicatorLabel: TextView

    private var activePointerId = MotionEvent.INVALID_POINTER_ID
    private var touchDownX = 0f
    private var touchDownY = 0f
    private var draggingPull = false
    private var currentDampedPullDp = 0f
    private var isRefreshing = false

    init {
        addView(scrollView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        indicatorSpinner = ProgressBar(context, null, android.R.attr.progressBarStyleSmall).apply {
            isIndeterminate = true
            indeterminateTintList = ColorStateList.valueOf(Color.parseColor(CaliberPullToRefreshPolicy.SPINNER_ACCENT_HEX))
            layoutParams = LinearLayout.LayoutParams((16f * density).toInt(), (16f * density).toInt())
        }
        indicatorLabel = TextView(context).apply {
            text = "Pull to refresh"
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor(CaliberPullToRefreshPolicy.PRIMARY_ON_TEXT_HEX))
            setPadding((6f * density).toInt(), 0, 0, 0)
        }
        indicatorPill = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            contentDescription = "pull_to_refresh_indicator"
            visibility = GONE
            setPadding((12f * density).toInt(), (6f * density).toInt(), (12f * density).toInt(), (6f * density).toInt())
            background = GradientDrawable().apply {
                setColor(Color.parseColor(CaliberPullToRefreshPolicy.WELL_BG_HEX))
                cornerRadius = 18f * density
                setStroke((1.5f * density).toInt(), Color.parseColor(CaliberPullToRefreshPolicy.BORDER_HEX))
            }
            addView(indicatorSpinner)
            addView(indicatorLabel)
        }
        addView(
            indicatorPill,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
                topMargin = (4f * density).toInt()
            },
        )
    }

    fun setRefreshing(refreshing: Boolean) {
        isRefreshing = refreshing
        if (refreshing) {
            indicatorPill.visibility = VISIBLE
            indicatorPill.alpha = 1f
            indicatorPill.translationY = 0f
            indicatorLabel.text = CaliberAsyncAction.LOADING_LABEL
            indicatorPill.background = GradientDrawable().apply {
                setColor(Color.parseColor(CaliberPullToRefreshPolicy.WELL_BG_HEX))
                cornerRadius = 18f * density
                setStroke((1.5f * density).toInt(), Color.parseColor(CaliberPullToRefreshPolicy.SPINNER_ACCENT_HEX))
            }
        } else {
            hideIndicator()
        }
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (isRefreshing) return false
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                activePointerId = ev.getPointerId(0)
                touchDownX = ev.x
                touchDownY = ev.y
                draggingPull = false
                currentDampedPullDp = 0f
            }
            MotionEvent.ACTION_MOVE -> {
                val pIdx = ev.findPointerIndex(activePointerId)
                if (pIdx < 0) return false
                val dx = abs(ev.getX(pIdx) - touchDownX)
                val dy = ev.getY(pIdx) - touchDownY
                if (scrollView.scrollY == 0 && dy > touchSlop && dy > dx * 1.25f) {
                    draggingPull = true
                    return true
                }
            }
            MotionEvent.ACTION_POINTER_UP -> handleSecondaryPointerUp(ev)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                activePointerId = MotionEvent.INVALID_POINTER_ID
                draggingPull = false
            }
        }
        return super.onInterceptTouchEvent(ev)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!draggingPull && !isRefreshing) return super.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_POINTER_DOWN -> {
                val idx = event.actionIndex
                if (idx >= 0) {
                    val prevIdx = event.findPointerIndex(activePointerId)
                    val prevOffsetY = if (prevIdx >= 0) event.getY(prevIdx) - touchDownY else 0f
                    activePointerId = event.getPointerId(idx)
                    touchDownX = event.getX(idx)
                    touchDownY = event.getY(idx) - prevOffsetY
                }
                return true
            }
            MotionEvent.ACTION_POINTER_UP -> {
                handleSecondaryPointerUp(event)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val pIdx = event.findPointerIndex(activePointerId)
                if (pIdx < 0) return true
                val rawDp = ((event.getY(pIdx) - touchDownY) / density).coerceAtLeast(0f)
                currentDampedPullDp = CaliberPullToRefreshPolicy.dampedPullDp(rawDp)
                val progress = CaliberPullToRefreshPolicy.progressFraction(currentDampedPullDp)
                indicatorPill.visibility = VISIBLE
                indicatorPill.alpha = (0.35f + 0.65f * progress).coerceIn(0f, 1f)
                indicatorPill.translationY = (currentDampedPullDp * 0.25f * density)
                indicatorLabel.text = if (CaliberPullToRefreshPolicy.shouldTrigger(currentDampedPullDp, false)) {
                    "Release to refresh"
                } else {
                    "Pull to refresh"
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                val trigger = CaliberPullToRefreshPolicy.shouldTrigger(currentDampedPullDp, isRefreshing)
                activePointerId = MotionEvent.INVALID_POINTER_ID
                draggingPull = false
                currentDampedPullDp = 0f
                if (trigger) {
                    onRefreshTriggered()
                    if (!isRefreshing) {
                        hideIndicator()
                    }
                } else {
                    hideIndicator()
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                activePointerId = MotionEvent.INVALID_POINTER_ID
                draggingPull = false
                currentDampedPullDp = 0f
                if (!isRefreshing) hideIndicator()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun handleSecondaryPointerUp(ev: MotionEvent) {
        val pointerIdx = ev.actionIndex
        if (ev.getPointerId(pointerIdx) == activePointerId) {
            val newIdx = if (pointerIdx == 0) 1 else 0
            if (newIdx < ev.pointerCount) {
                val prevOffsetY = ev.getY(pointerIdx) - touchDownY
                activePointerId = ev.getPointerId(newIdx)
                touchDownX = ev.getX(newIdx)
                touchDownY = ev.getY(newIdx) - prevOffsetY
            } else {
                activePointerId = MotionEvent.INVALID_POINTER_ID
            }
        }
    }

    private fun hideIndicator() {
        indicatorPill.animate().cancel()
        indicatorPill.background = GradientDrawable().apply {
            setColor(Color.parseColor(CaliberPullToRefreshPolicy.WELL_BG_HEX))
            cornerRadius = 18f * density
            setStroke((1.5f * density).toInt(), Color.parseColor(CaliberPullToRefreshPolicy.BORDER_HEX))
        }
        val reduceMotion = !ValueAnimator.areAnimatorsEnabled()
        val swapMs = CaliberAsyncAction.opticalSwapDurationMs(reduceMotion).toLong()
        if (swapMs <= 0L) {
            indicatorPill.visibility = GONE
            indicatorPill.translationY = 0f
            indicatorPill.alpha = 1f
            return
        }
        indicatorPill.animate()
            .alpha(0f)
            .setDuration(swapMs)
            .withEndAction {
                if (!isRefreshing) {
                    indicatorPill.visibility = GONE
                    indicatorPill.translationY = 0f
                    indicatorPill.alpha = 1f
                }
            }
            .start()
    }

    override fun onDetachedFromWindow() {
        indicatorPill.animate().cancel()
        super.onDetachedFromWindow()
    }
}

/**
 * Quiet K03 secondary 48dp CaliberAsyncAction control with invisible max-label sizers (CLS=0 across
 * fontScale 1.0..1.5), ACTION_DOWN/UP/CANCEL 0.97 press scale + VIRTUAL_KEY/CONFIRM/REJECT haptics,
 * OpticalIconSwap 180ms spinner (MIN_ENTER_SCALE=0.92), ConfirmPulse 220ms "✓ Updated", and 0ms
 * reduced-motion support.
 */
class CaliberAsyncActionButtonView(
    context: Context,
    idleLabel: String,
    a11yId: String,
    private val onTrigger: () -> Unit,
) : FrameLayout(context) {
    private val density = context.resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val labelView: TextView
    private val spinnerView: ProgressBar
    private var lastPhase: CaliberAsyncActionPhase = CaliberAsyncActionPhase.IDLE
    private var lastHapticSeq: Long = -1L
    private var touchDownActive: Boolean = false

    init {
        contentDescription = a11yId
        isClickable = true
        isFocusable = true
        stateListAnimator = null
        minimumHeight = (CaliberAsyncAction.QUIET_K03_MIN_HEIGHT_DP * density).toInt()
        val padH = (CaliberAsyncAction.HORIZONTAL_PADDING_DP * density).toInt()
        val padV = (CaliberAsyncAction.VERTICAL_PADDING_DP * density).toInt()
        setPadding(padH, padV, padH, padV)
        background = pillBg(CaliberAsyncAction.QUIET_FILL_HEX, CaliberAsyncAction.QUIET_BORDER_HEX, 1f)

        // Invisible max-label sizers reserve the widest/tallest phase box so CLS === 0 at any fontScale.
        for (phaseLabel in CaliberAsyncAction.sizerLabelsFor(idleLabel)) {
            addView(
                makeActionLabel(phaseLabel).apply {
                    visibility = INVISIBLE
                    importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                },
                LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER),
            )
        }
        val spinnerSizePx = (CaliberAsyncAction.SPINNER_SIZE_DP * density).toInt()
        addView(
            View(context).apply {
                visibility = INVISIBLE
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            },
            LayoutParams(spinnerSizePx, spinnerSizePx, Gravity.CENTER),
        )

        labelView = makeActionLabel(idleLabel).apply {
            setTextColor(Color.parseColor(CaliberAsyncAction.QUIET_TEXT_HEX))
            addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
                if (v.width > 0 && v.height > 0) {
                    v.pivotX = v.width / 2f
                    v.pivotY = v.height / 2f
                }
            }
        }
        spinnerView = ProgressBar(context, null, android.R.attr.progressBarStyleSmall).apply {
            isIndeterminate = true
            indeterminateTintList = ColorStateList.valueOf(Color.parseColor(CaliberAsyncAction.SUCCESS_ACCENT_HEX))
            visibility = GONE
            addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
                if (v.width > 0 && v.height > 0) {
                    v.pivotX = v.width / 2f
                    v.pivotY = v.height / 2f
                }
            }
        }
        addView(labelView, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        addView(spinnerView, LayoutParams(spinnerSizePx, spinnerSizePx, Gravity.CENTER))

        setOnClickListener {
            onTrigger()
        }
        setOnTouchListener { view, event ->
            val reduceMotion = !ValueAnimator.areAnimatorsEnabled()
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (!view.isEnabled) return@setOnTouchListener false
                    touchDownActive = true
                    view.isPressed = true
                    applyPressScale(isDown = true, reduceMotion = reduceMotion)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (touchDownActive && !isPointInsideWithSlop(event.x, event.y, view.width, view.height)) {
                        touchDownActive = false
                        view.isPressed = false
                        applyPressScale(isDown = false, reduceMotion = reduceMotion)
                    }
                    touchDownActive
                }
                MotionEvent.ACTION_UP -> {
                    val shouldClick = touchDownActive && view.isEnabled &&
                        isPointInsideWithSlop(event.x, event.y, view.width, view.height)
                    touchDownActive = false
                    view.isPressed = false
                    applyPressScale(isDown = false, reduceMotion = reduceMotion)
                    if (shouldClick) {
                        view.performClick()
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    touchDownActive = false
                    view.isPressed = false
                    applyPressScale(isDown = false, reduceMotion = reduceMotion)
                    true
                }
                else -> false
            }
        }
    }

    override fun performClick(): Boolean {
        return super.performClick()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        pivotX = w / 2f
        pivotY = h / 2f
    }

    fun render(snapshot: CaliberAsyncActionSnapshot, emitHaptic: Boolean = true) {
        val reduceMotion = !ValueAnimator.areAnimatorsEnabled()
        if (emitHaptic && snapshot.eventSeq != lastHapticSeq) {
            lastHapticSeq = snapshot.eventSeq
            emitHaptic(snapshot.hapticCue)
        }
        val phaseChanged = snapshot.phase != lastPhase
        lastPhase = snapshot.phase

        when (snapshot.phase) {
            CaliberAsyncActionPhase.IDLE -> {
                animate().cancel()
                scaleX = 1f
                scaleY = 1f
                labelView.animate().cancel()
                spinnerView.animate().cancel()
                isEnabled = true
                alpha = 1f
                spinnerView.visibility = GONE
                labelView.visibility = VISIBLE
                labelView.scaleX = 1f
                labelView.scaleY = 1f
                labelView.alpha = 1f
                labelView.text = snapshot.label
                labelView.setTextColor(Color.parseColor(CaliberAsyncAction.QUIET_TEXT_HEX))
                background = pillBg(CaliberAsyncAction.QUIET_FILL_HEX, CaliberAsyncAction.QUIET_BORDER_HEX, 1f)
            }
            CaliberAsyncActionPhase.LOADING -> {
                animate().cancel()
                touchDownActive = false
                isPressed = false
                scaleX = 1f
                scaleY = 1f
                isEnabled = false
                alpha = 0.92f
                background = pillBg(CaliberAsyncAction.QUIET_ACTIVE_FILL_HEX, CaliberAsyncAction.QUIET_BORDER_HEX, 1f)
                if (phaseChanged) {
                    swapViews(hideView = labelView, showView = spinnerView, durationMs = snapshot.opticalSwapMs)
                } else {
                    labelView.visibility = GONE
                    spinnerView.visibility = VISIBLE
                }
            }
            CaliberAsyncActionPhase.SUCCESS -> {
                isEnabled = true
                alpha = 1f
                labelView.text = snapshot.label
                labelView.setTextColor(Color.parseColor(CaliberAsyncAction.SUCCESS_ACCENT_HEX))
                background = pillBg(CaliberAsyncAction.QUIET_ACTIVE_FILL_HEX, CaliberAsyncAction.SUCCESS_ACCENT_HEX, 1.5f)
                if (phaseChanged) {
                    swapViews(hideView = spinnerView, showView = labelView, durationMs = snapshot.opticalSwapMs)
                    playConfirmPulse(snapshot.confirmPulseMs, reduceMotion)
                } else {
                    spinnerView.visibility = GONE
                    labelView.visibility = VISIBLE
                }
            }
            CaliberAsyncActionPhase.ERROR -> {
                animate().cancel()
                scaleX = 1f
                scaleY = 1f
                labelView.animate().cancel()
                spinnerView.animate().cancel()
                isEnabled = true
                alpha = 1f
                spinnerView.visibility = GONE
                labelView.visibility = VISIBLE
                labelView.scaleX = 1f
                labelView.scaleY = 1f
                labelView.alpha = 1f
                labelView.text = snapshot.label
                labelView.setTextColor(Color.parseColor(CaliberAsyncAction.QUIET_TEXT_HEX))
                // WCAG 2.2 SC 1.4.11: #C4162A error surface framed with #FFFFFF border on dark UI.
                background = pillBg(CaliberAsyncAction.ERROR_FILL_HEX, CaliberAsyncAction.ERROR_BORDER_HEX, 1.5f)
            }
        }
    }

    private fun emitHaptic(cue: CaliberHapticCue) {
        when (cue) {
            CaliberHapticCue.NONE -> Unit
            CaliberHapticCue.VIRTUAL_KEY -> performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            CaliberHapticCue.CONFIRM -> {
                val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    HapticFeedbackConstants.CONFIRM
                } else {
                    HapticFeedbackConstants.VIRTUAL_KEY
                }
                performHapticFeedback(code)
            }
            CaliberHapticCue.REJECT -> {
                val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    HapticFeedbackConstants.REJECT
                } else {
                    HapticFeedbackConstants.LONG_PRESS
                }
                performHapticFeedback(code)
            }
        }
    }

    private fun makeActionLabel(textValue: String): TextView = TextView(context).apply {
        text = textValue
        textSize = 12.5f
        typeface = Typeface.DEFAULT_BOLD
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.END
        includeFontPadding = false
        fontFeatureSettings = "tnum, zero"
        gravity = Gravity.CENTER
    }

    private fun isPointInsideWithSlop(x: Float, y: Float, w: Int, h: Int): Boolean =
        x >= -touchSlop && y >= -touchSlop && x <= w + touchSlop && y <= h + touchSlop

    private fun ensureCenterPivot(target: View = this) {
        if (target.width > 0 && target.height > 0) {
            target.pivotX = target.width / 2f
            target.pivotY = target.height / 2f
        }
    }

    private fun applyPressScale(isDown: Boolean, reduceMotion: Boolean) {
        val transition = CaliberAsyncAction.resolveTouchPressTransition(isDown = isDown, reduceMotion = reduceMotion)
        ensureCenterPivot(this)
        animate().cancel()
        if (transition.durationMs <= 0L) {
            scaleX = transition.targetScale
            scaleY = transition.targetScale
            return
        }
        animate()
            .scaleX(transition.targetScale)
            .scaleY(transition.targetScale)
            .setDuration(transition.durationMs)
            .start()
    }

    private fun swapViews(hideView: View, showView: View, durationMs: Int) {
        hideView.animate().cancel()
        showView.animate().cancel()
        hideView.visibility = GONE
        showView.visibility = VISIBLE
        showView.resetPivot()
        if (durationMs <= 0) {
            showView.scaleX = 1f
            showView.scaleY = 1f
            showView.alpha = 1f
            return
        }
        val enterScale = CaliberAsyncAction.enterStartScaleFor(reduceMotion = false)
        showView.scaleX = enterScale
        showView.scaleY = enterScale
        showView.alpha = 0.72f
        showView.animate()
            .scaleX(1f)
            .scaleY(1f)
            .alpha(1f)
            .setDuration(durationMs.toLong())
            .start()
    }

    private fun playConfirmPulse(durationMs: Int, reduceMotion: Boolean) {
        ensureCenterPivot(this)
        animate().cancel()
        if (reduceMotion || durationMs <= 0) {
            scaleX = 1f
            scaleY = 1f
            return
        }
        val halfMs = (durationMs / 2L).coerceAtLeast(1L)
        animate()
            .scaleX(CaliberAsyncAction.PRESS_SCALE)
            .scaleY(CaliberAsyncAction.PRESS_SCALE)
            .setDuration(halfMs)
            .withEndAction {
                if (!isAttachedToWindow) return@withEndAction
                animate().scaleX(1f).scaleY(1f).setDuration(halfMs).start()
            }
            .start()
    }

    private fun pillBg(fillHex: String, strokeHex: String, strokeDp: Float) = GradientDrawable().apply {
        setColor(Color.parseColor(fillHex))
        cornerRadius = 20f * density
        setStroke((strokeDp * density).toInt(), Color.parseColor(strokeHex))
    }

    override fun onDetachedFromWindow() {
        touchDownActive = false
        isPressed = false
        animate().cancel()
        scaleX = 1f
        scaleY = 1f
        labelView.animate().cancel()
        spinnerView.animate().cancel()
        super.onDetachedFromWindow()
    }
}
