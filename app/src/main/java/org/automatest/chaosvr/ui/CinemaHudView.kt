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
import org.automatest.chaosvr.media.CinemaStereoMode
import org.automatest.chaosvr.media.LocalMovieItem

/**
 * Interactive VR Cinema HUD shown inside 01-caliber-obsidian-cinema (both VR & Magic Window).
 * Exposes offline Movie Picker, Play/Pause, 3D SBS / 2D->3D toggle, SGSR Super-Res toggle,
 * Smooth Frame-Filling toggle, Surround HRTF Room Preset, local movie chips, and Parents Hold.
 */
class CinemaHudView(
    context: Context,
    private val onPickMovie: () -> Unit,
    private val onSelectLocalMovie: (LocalMovieItem) -> Unit,
    private val onPlayPause: () -> Unit,
    private val onCycleStereoMode: () -> Unit,
    private val onToggleSgsr: () -> Unit,
    private val onToggleInterp: () -> Unit,
    private val onCycleSurround: () -> Unit,
    private val onParentHoldStart: () -> Unit,
    private val onParentHoldEnd: () -> Unit,
) : FrameLayout(context) {
    private val density = context.resources.displayMetrics.density
    private val titleView: TextView
    private val playPauseBtn: TextView
    private val stereoBtn: TextView
    private val sgsrBtn: TextView
    private val interpBtn: TextView
    private val surroundBtn: TextView
    private val libraryRow: LinearLayout
    private val parentBtn: TextView

    init {
        visibility = GONE
        val padH = (16f * density).toInt()
        val padV = (12f * density).toInt()

        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(padH, padV, padH, padV)
        }

        val infoCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((14f * density).toInt(), (8f * density).toInt(), (14f * density).toInt(), (8f * density).toInt())
            background = GradientDrawable().apply {
                setColor(Color.argb(195, 15, 23, 42))
                cornerRadius = 16f * density
                setStroke((1.5f * density).toInt(), Color.parseColor("#64748B"))
            }
        }
        titleView = TextView(context).apply {
            text = "VR Cinema • Demo Reel"
            contentDescription = "cinema_now_playing_text"
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#FFFFFF"))
        }
        infoCard.addView(titleView)

        parentBtn = makePill("PARENTS / EXIT", "#0F172A", "#64748B", "cinema_parent_unlock_btn").apply {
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

        topRow.addView(infoCard)
        topRow.addView(View(context).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) })
        topRow.addView(parentBtn)
        addView(topRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.TOP))

        val bottomCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(padH, 0, padH, (12f * density).toInt())
        }

        val libraryScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
        }
        libraryRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, (6f * density).toInt())
        }
        libraryScroll.addView(libraryRow)

        val controlsScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
        }
        val controlsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }

        val pickBtn = makePill("PICK MOVIE", "#3C8527", "#4ADE32", "cinema_pick_movie_btn") { onPickMovie() }
        playPauseBtn = makePill("PAUSE", "#162033", "#64748B", "cinema_play_pause_btn") { onPlayPause() }
        stereoBtn = makePill("3D: 2D->3D", "#162033", "#4ADE32", "cinema_stereo_mode_btn") { onCycleStereoMode() }
        sgsrBtn = makePill("SUPER-RES: ON", "#3C8527", "#4ADE32", "cinema_sgsr_btn") { onToggleSgsr() }
        interpBtn = makePill("SMOOTH FPS: ON", "#3C8527", "#4ADE32", "cinema_interp_btn") { onToggleInterp() }
        surroundBtn = makePill("SURROUND: WARM", "#162033", "#64748B", "cinema_surround_btn") { onCycleSurround() }

        controlsRow.addView(pickBtn)
        controlsRow.addView(gap(6))
        controlsRow.addView(playPauseBtn)
        controlsRow.addView(gap(6))
        controlsRow.addView(stereoBtn)
        controlsRow.addView(gap(6))
        controlsRow.addView(sgsrBtn)
        controlsRow.addView(gap(6))
        controlsRow.addView(interpBtn)
        controlsRow.addView(gap(6))
        controlsRow.addView(surroundBtn)
        controlsScroll.addView(controlsRow)

        bottomCol.addView(libraryScroll)
        bottomCol.addView(
            controlsScroll,
            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT),
        )
        addView(bottomCol, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
    }

    fun setLocalMovies(movies: List<LocalMovieItem>) {
        libraryRow.removeAllViews()
        for (item in movies) {
            val tag = if (item.detectedStereoMode == CinemaStereoMode.FULL_SBS) " [SBS]" else " [2D->3D]"
            val chip = makePill(
                "${item.title}$tag",
                "#0F172A",
                "#64748B",
                "cinema_movie_${item.title}",
            ) { onSelectLocalMovie(item) }
            libraryRow.addView(chip)
            libraryRow.addView(gap(6))
        }
    }

    fun updateControls(
        nowPlaying: String?,
        playing: Boolean,
        stereoMode: CinemaStereoMode,
        sgsrOn: Boolean,
        interpOn: Boolean,
        surroundLabel: String,
        surroundChannels: Int,
        showParentBtn: Boolean,
    ) {
        val chSuffix = if (surroundChannels >= 6) " (${surroundChannels}ch)" else ""
        titleView.text = if (nowPlaying.isNullOrBlank()) {
            "VR Cinema • Demo Reel (tap PICK MOVIE)"
        } else {
            "Playing: $nowPlaying$chSuffix"
        }
        playPauseBtn.text = if (playing) "PAUSE" else "PLAY"
        stereoBtn.text = "3D: ${stereoMode.label}"
        styleToggle(sgsrBtn, "SUPER-RES", sgsrOn)
        styleToggle(interpBtn, "SMOOTH FPS", interpOn)
        surroundBtn.text = "SURROUND: $surroundLabel"
        parentBtn.visibility = if (showParentBtn) VISIBLE else GONE
    }

    private fun styleToggle(view: TextView, prefix: String, on: Boolean) {
        view.text = "$prefix: ${if (on) "ON" else "OFF"}"
        view.background = GradientDrawable().apply {
            setColor(Color.parseColor(if (on) "#3C8527" else "#162033"))
            cornerRadius = 18f * density
            setStroke((2f * density).toInt(), Color.parseColor(if (on) "#4ADE32" else "#64748B"))
        }
    }

    private fun makePill(
        label: String,
        fillHex: String,
        strokeHex: String,
        a11yId: String,
        onClick: (() -> Unit)? = null,
    ): TextView = TextView(context).apply {
        text = label
        contentDescription = a11yId
        textSize = 11.5f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setTextColor(Color.parseColor("#FFFFFF"))
        setPadding((12f * density).toInt(), (9f * density).toInt(), (12f * density).toInt(), (9f * density).toInt())
        background = GradientDrawable().apply {
            setColor(Color.parseColor(fillHex))
            cornerRadius = 18f * density
            setStroke((2f * density).toInt(), Color.parseColor(strokeHex))
        }
        if (onClick != null) setOnClickListener { onClick() }
    }

    private fun gap(dp: Int) = View(context).apply {
        layoutParams = LinearLayout.LayoutParams((dp * density).toInt(), 1)
    }
}
