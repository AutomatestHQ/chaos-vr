// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import org.automatest.chaosvr.gl.StereoWorldScene
import org.automatest.chaosvr.gl.WorldTheme

/**
 * Kid-first floating Explorer Hub over the live 3D world canvas.
 * Zero jargon (no ATW/IPD/FBO labels on the kid view). All interactive controls carry stable
 * contentDescription accessibility IDs.
 */
class KidHubOverlay(
    context: Context,
    initialWorldSlug: String,
    private val onWorldSelected: (WorldTheme) -> Unit,
    private val onPlayVr: () -> Unit,
    private val onToggleExplore: () -> Unit,
    private val onRecenter: () -> Unit,
    private val onParentHoldStart: () -> Unit,
    private val onParentHoldEnd: () -> Unit,
) : FrameLayout(context) {
    private val density = context.resources.displayMetrics.density
    private val cards = mutableListOf<WorldCardView>()
    private val activeTitleView: TextView
    private val activeTaglineView: TextView
    private val hintBanner: TextView
    private val exploreButton: TextView
    private var hubVisibleUi = true

    init {
        val padH = (18f * density).toInt()
        val padV = (14f * density).toInt()

        // Top floating obsidian bar
        val topBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(padH, padV, padH, padV)
        }

        val brandStack = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val p = (14f * density).toInt()
            setPadding(p, (10f * density).toInt(), (18f * density).toInt(), (10f * density).toInt())
            background = GradientDrawable().apply {
                setColor(Color.argb(195, 15, 23, 42))
                cornerRadius = 18f * density
                setStroke((1.5f * density).toInt(), Color.parseColor("#64748B"))
            }
        }

        val appTitle = TextView(context).apply {
            text = "Chaos VR"
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#4ADE32"))
        }

        activeTitleView = TextView(context).apply {
            text = StereoWorldScene.themeFor(initialWorldSlug).title
            contentDescription = "active_world_title"
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#FFFFFF"))
        }

        activeTaglineView = TextView(context).apply {
            text = StereoWorldScene.themeFor(initialWorldSlug).tagline
            textSize = 12f
            setTextColor(Color.parseColor("#CBD5E1"))
        }

        brandStack.addView(appTitle)
        brandStack.addView(activeTitleView)
        brandStack.addView(activeTaglineView)

        hintBanner = TextView(context).apply {
            text = ""
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#FFFFFF"))
            gravity = Gravity.CENTER
            visibility = GONE
            setPadding((14f * density).toInt(), (8f * density).toInt(), (14f * density).toInt(), (8f * density).toInt())
            background = GradientDrawable().apply {
                setColor(Color.argb(215, 15, 23, 42))
                cornerRadius = 16f * density
                setStroke((2f * density).toInt(), Color.parseColor("#4ADE32"))
            }
        }

        val parentBtn = makePill("PARENTS", "#0F172A", "#64748B", "#FFFFFF", "parent_lock_btn").apply {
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

        topBar.addView(brandStack)
        topBar.addView(View(context).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        })
        topBar.addView(hintBanner)
        topBar.addView(View(context).apply {
            layoutParams = LinearLayout.LayoutParams((10f * density).toInt(), 1)
        })
        topBar.addView(parentBtn)

        addView(
            topBar,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.TOP),
        )

        // Bottom container: chunky horizontal world carousel + CTA bar
        val bottomCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, 0, 0, (12f * density).toInt())
        }

        val carousel = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            setPadding(padH, 0, padH, (8f * density).toInt())
            clipToPadding = false
        }
        val cardRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        for (theme in StereoWorldScene.ALL_THEMES) {
            val card = WorldCardView(context, theme) { selected ->
                selectWorld(selected.slug)
                onWorldSelected(selected)
            }.apply {
                selectedWorld = theme.slug == initialWorldSlug
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { rightMargin = (10f * density).toInt() }
            }
            cards += card
            cardRow.addView(card)
        }
        carousel.addView(cardRow)

        val ctaRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(padH, (2f * density).toInt(), padH, 0)
        }

        val playVrBtn = TextView(context).apply {
            text = "PLAY IN VR"
            contentDescription = "play_vr_btn"
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#FFFFFF"))
            val hp = (34f * density).toInt()
            val vp = (13f * density).toInt()
            setPadding(hp, vp, hp, vp)
            minHeight = (54f * density).toInt()
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#3C8527"))
                cornerRadius = 26f * density
                setStroke((2.5f * density).toInt(), Color.parseColor("#4ADE32"))
            }
            setOnClickListener { onPlayVr() }
        }

        exploreButton = makePill("LOOK AROUND", "#162033", "#64748B", "#FFFFFF", "explore_window_btn").apply {
            setOnClickListener {
                hubVisibleUi = !hubVisibleUi
                carousel.visibility = if (hubVisibleUi) VISIBLE else GONE
                text = if (hubVisibleUi) "LOOK AROUND" else "SHOW WORLDS"
                onToggleExplore()
            }
        }

        val recenterBtn = makePill("RECENTER", "#162033", "#64748B", "#CBD5E1", "recenter_btn").apply {
            setOnClickListener { onRecenter() }
        }

        ctaRow.addView(exploreButton)
        ctaRow.addView(View(context).apply {
            layoutParams = LinearLayout.LayoutParams((12f * density).toInt(), 1)
        })
        ctaRow.addView(playVrBtn)
        ctaRow.addView(View(context).apply {
            layoutParams = LinearLayout.LayoutParams((12f * density).toInt(), 1)
        })
        ctaRow.addView(recenterBtn)

        bottomCol.addView(carousel)
        bottomCol.addView(ctaRow)
        addView(
            bottomCol,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM),
        )
    }

    fun selectWorld(slug: String) {
        val theme = StereoWorldScene.themeFor(slug)
        activeTitleView.text = theme.title
        activeTaglineView.text = theme.tagline
        cards.forEach { it.selectedWorld = (it.theme.slug == slug) }
    }

    fun showHint(message: String) {
        hintBanner.text = message
        hintBanner.visibility = VISIBLE
    }

    fun hideHint() {
        hintBanner.visibility = GONE
    }

    private fun makePill(
        label: String,
        fillHex: String,
        strokeHex: String,
        textHex: String,
        a11yId: String,
    ): TextView = TextView(context).apply {
        text = label
        contentDescription = a11yId
        textSize = 13f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setTextColor(Color.parseColor(textHex))
        setPadding((18f * density).toInt(), (11f * density).toInt(), (18f * density).toInt(), (11f * density).toInt())
        minHeight = (46f * density).toInt()
        background = GradientDrawable().apply {
            setColor(Color.parseColor(fillHex))
            cornerRadius = 22f * density
            setStroke((2f * density).toInt(), Color.parseColor(strokeHex))
        }
    }
}
