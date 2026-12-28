// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import org.automatest.chaosvr.gl.StereoWorldScene
import org.automatest.chaosvr.gl.WorldTheme
import org.automatest.chaosvr.media.CardooInputRouter
import org.automatest.chaosvr.media.ChaosPillar
import org.automatest.chaosvr.media.CinemaPreferencesState
import org.automatest.chaosvr.media.CinemaStereoMode
import org.automatest.chaosvr.media.CompanionLanClient
import org.automatest.chaosvr.media.CompanionMediaItem
import org.automatest.chaosvr.media.ExperienceCatalog
import org.automatest.chaosvr.media.LocalMovieItem
import org.automatest.chaosvr.media.VrExperienceItem

/**
 * 3-Pillar Explorer Hub shown BEFORE entering zero-HUD VR mode:
 *  - LOOK: Voxel Bastion sandbox & offline worlds + CardoO headset button legend
 *  - EXPERIENCE: 9 curated YouTube 360/VR180 rides + #10 Emerald Sky Coaster (built-in 3D) + extra imported rides
 *  - CINEMA: Private VR Cinema browser (Companion LAN/Internet folder, local files, Hall/Full-3D, Recline & SGSR/FPS controls)
 */
class KidHubOverlay(
    context: Context,
    initialWorldSlug: String,
    private val onSelectPillar: (ChaosPillar) -> Unit,
    private val onWorldSelected: (WorldTheme) -> Unit,
    private val onSelectExperience: (VrExperienceItem) -> Unit,
    private val onStreamExperience: (VrExperienceItem, CompanionMediaItem) -> Unit,
    private val onDownloadExperience: (VrExperienceItem, CompanionMediaItem) -> Unit,
    private val onStreamExtraExperience: (CompanionMediaItem) -> Unit = {},
    private val onRefreshCompanion: () -> Unit = {},
    private val onConnectCompanion: () -> Unit,
    private val onStreamMovie: (CompanionMediaItem) -> Unit,
    private val onDownloadMovie: (CompanionMediaItem) -> Unit,
    private val onEnhanceMovie: (CompanionMediaItem) -> Unit = {},
    private val onSelectLocalMovie: (LocalMovieItem) -> Unit,
    private val onPrepareLocalMovie: (LocalMovieItem) -> Unit = {},
    private val onPickLocalMovie: () -> Unit,
    private val onToggleCinemaViewMode: () -> Unit = {},
    private val onToggleRecline: () -> Unit = {},
    private val onCycleStereoMode: () -> Unit,
    private val onToggleSgsr: () -> Unit,
    private val onToggleInterp: () -> Unit,
    private val onCycleSurround: () -> Unit,
    private val onSeekCinema: (Long) -> Unit = {},
    private val onScrubToCinema: (Long) -> Unit = {},
    private val onTogglePlayPauseCinema: () -> Unit = {},
    private val onPlayVr: () -> Unit,
    private val onToggleExplore: () -> Unit,
    private val onRecenter: () -> Unit,
    private val onParentHoldStart: () -> Unit,
    private val onParentHoldEnd: () -> Unit,
    private val thumbnailLoader: MediaThumbnailLoader? = null,
) : FrameLayout(context) {
    private val density = context.resources.displayMetrics.density
    private val cards = mutableListOf<WorldCardView>()
    private val activeTitleView: TextView
    private val activeTaglineView: TextView
    private val hintBanner: TextView
    private val lookTab: TextView
    private val expTab: TextView
    private val enjoyTab: TextView

    private val lookPanel: LinearLayout
    private val expPanel: LinearLayout
    private val expListRow: LinearLayout
    private val enjoyPanel: LinearLayout
    private val companionMoviesList: LinearLayout
    private val localMoviesRow: LinearLayout
    private val companionStatusExp: TextView
    private val companionStatusEnjoy: TextView
    private val stereoBtn: TextView
    private val viewModeBtn: TextView
    private val reclineBtn: TextView
    private val sgsrBtn: TextView
    private val interpBtn: TextView
    private val surroundBtn: TextView
    private val timelineText: TextView
    private val timelineScrubber: SeekBar
    private val playVrBtn: TextView
    private val exploreButton: TextView
    private var timelineDurationMs: Long = 0L
    private var isScrubbingTimeline: Boolean = false
    private var scrubCanceled: Boolean = false
    private var hubVisibleUi = true
    private var currentPillar: ChaosPillar = ChaosPillar.LOOK
    private var currentWorldSlug: String = initialWorldSlug
    private var currentExpTitle: String = ExperienceCatalog.byId(ExperienceCatalog.PROCEDURAL_COASTER_ID).title
    private var currentExpTagline: String = ExperienceCatalog.byId(ExperienceCatalog.PROCEDURAL_COASTER_ID).tagline

    init {
        val padH = (16f * density).toInt()
        val padV = (10f * density).toInt()

        // Top floating obsidian bar with 3-pillar switcher + Parents lock
        val topBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(padH, padV, padH, padV)
        }

        val brandStack = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val p = (12f * density).toInt()
            setPadding(p, (7f * density).toInt(), (16f * density).toInt(), (7f * density).toInt())
            background = roundCard(Color.argb(205, 15, 23, 42), "#64748B", 16f, 1.5f)
        }
        val appTitle = TextView(context).apply {
            text = "Chaos VR"
            textSize = 10.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#4ADE32"))
        }
        activeTitleView = TextView(context).apply {
            text = StereoWorldScene.themeFor(initialWorldSlug).title
            contentDescription = "active_world_title"
            textSize = 17f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#FFFFFF"))
        }
        activeTaglineView = TextView(context).apply {
            text = StereoWorldScene.themeFor(initialWorldSlug).tagline
            textSize = 11f
            setTextColor(Color.parseColor("#CBD5E1"))
        }
        brandStack.addView(appTitle)
        brandStack.addView(activeTitleView)
        brandStack.addView(activeTaglineView)

        lookTab = makePill("LOOK", "#3C8527", "#4ADE32", "#FFFFFF", "pillar_tab_look") {
            onSelectPillar(ChaosPillar.LOOK)
        }
        expTab = makePill("EXPERIENCE", "#162033", "#64748B", "#FFFFFF", "pillar_tab_experience") {
            onSelectPillar(ChaosPillar.EXPERIENCE)
        }
        enjoyTab = makePill("CINEMA", "#162033", "#64748B", "#FFFFFF", "pillar_tab_cinema") {
            onSelectPillar(ChaosPillar.CINEMA)
        }

        val tabsWrap = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(lookTab)
            addView(gap(6))
            addView(expTab)
            addView(gap(6))
            addView(enjoyTab)
        }

        hintBanner = TextView(context).apply {
            text = ""
            textSize = 11.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#FFFFFF"))
            gravity = Gravity.CENTER
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            maxWidth = (360f * density).toInt()
            visibility = GONE
            setPadding((12f * density).toInt(), (6f * density).toInt(), (12f * density).toInt(), (6f * density).toInt())
            background = roundCard(Color.argb(220, 15, 23, 42), "#4ADE32", 14f, 1.5f)
        }

        val parentBtn = makePill("PARENTS", "#0F172A", "#64748B", "#FFFFFF", "parent_lock_btn", null).apply {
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
        topBar.addView(View(context).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) })
        topBar.addView(tabsWrap)
        topBar.addView(View(context).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) })
        topBar.addView(hintBanner)
        topBar.addView(gap(6))
        topBar.addView(parentBtn)
        addView(topBar, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.TOP))

        // Bottom dynamic pillar container + primary CTA
        val bottomCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, 0, 0, (10f * density).toInt())
        }

        // 1. LOOK Panel (World Carousel + CardoO Legend)
        lookPanel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        val carousel = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            setPadding(padH, 0, padH, (6f * density).toInt())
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
        val legend = TextView(context).apply {
            text = "Zero-HUD VR • Walk in place to move • CardoO Tap=Mine/Use • Double=Build • Vol+/-=Tool • Hold 5s=Parents"
            textSize = 10.5f
            setTextColor(Color.parseColor("#CBD5E1"))
            setPadding(padH, 0, padH, (6f * density).toInt())
        }
        lookPanel.addView(carousel)
        lookPanel.addView(legend)

        // 2. EXPERIENCE Panel (9 Curated YouTube Rides + #10 Built-in Emerald Sky Coaster + dynamic extras)
        expPanel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = GONE
            setPadding(padH, 0, padH, (6f * density).toInt())
        }
        val expHeader = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        companionStatusExp = TextView(context).apply {
            text = "Companion: Not paired — 9 Rides + #10 Built-In 3D"
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(Color.parseColor("#FFFFFF"))
            setPadding((12f * density).toInt(), (6f * density).toInt(), (12f * density).toInt(), (6f * density).toInt())
            background = roundCard(Color.argb(215, 15, 23, 42), "#4ADE32", 14f, 1.5f)
        }
        val expRefresh = makePill("REFRESH", "#3C8527", "#4ADE32", "#FFFFFF", "exp_companion_refresh_btn") {
            onRefreshCompanion()
        }
        val expPair = makePill("PAIR", "#162033", "#4ADE32", "#FFFFFF", "companion_connect_btn") {
            onConnectCompanion()
        }
        expHeader.addView(companionStatusExp, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        expHeader.addView(gap(6))
        expHeader.addView(expRefresh)
        expHeader.addView(gap(6))
        expHeader.addView(expPair)

        val expScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            setPadding(0, (6f * density).toInt(), 0, 0)
        }
        expListRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        expScroll.addView(expListRow)
        expPanel.addView(expHeader)
        expPanel.addView(expScroll)

        // 3. CINEMA Panel (Private VR Cinema + Companion LAN/Internet + Local Files + Full-3D & Recline Toggles)
        enjoyPanel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = GONE
            setPadding(padH, 0, padH, (6f * density).toInt())
        }
        val enjoyCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((12f * density).toInt(), (8f * density).toInt(), (12f * density).toInt(), (8f * density).toInt())
            background = roundCard(Color.argb(215, 15, 23, 42), "#64748B", 16f, 1.5f)
        }
        val enjoyHeader = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        companionStatusEnjoy = TextView(context).apply {
            text = "Companion: Not paired"
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(Color.parseColor("#FFFFFF"))
        }
        val enjoyRefresh = makePill("REFRESH", "#3C8527", "#4ADE32", "#FFFFFF", "cinema_companion_refresh_btn") {
            onRefreshCompanion()
        }
        val enjoyPair = makePill("PAIR", "#162033", "#4ADE32", "#FFFFFF", "cinema_companion_btn") {
            onConnectCompanion()
        }
        val pickBtn = makePill("PICK FILE", "#162033", "#64748B", "#FFFFFF", "cinema_pick_movie_btn") {
            onPickLocalMovie()
        }
        enjoyHeader.addView(companionStatusEnjoy, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        enjoyHeader.addView(gap(6))
        enjoyHeader.addView(enjoyRefresh)
        enjoyHeader.addView(gap(6))
        enjoyHeader.addView(enjoyPair)
        enjoyHeader.addView(gap(6))
        enjoyHeader.addView(pickBtn)

        val moviesScroll = ScrollView(context).apply {
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, (100f * density).toInt())
        }
        companionMoviesList = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, (4f * density).toInt(), 0, (4f * density).toInt())
        }
        moviesScroll.addView(companionMoviesList)

        val localScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
        }
        localMoviesRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, (4f * density).toInt(), 0, (4f * density).toInt())
        }
        localScroll.addView(localMoviesRow)

        val formatScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
        }
        val formatRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        viewModeBtn = makePill("VIEW: CINEMA HALL", "#162033", "#4ADE32", "#FFFFFF", "cinema_view_mode_btn") { onToggleCinemaViewMode() }
        reclineBtn = makePill("RECLINE: OFF", "#162033", "#64748B", "#FFFFFF", "cinema_recline_btn") { onToggleRecline() }
        stereoBtn = makePill("3D: 2D->3D", "#162033", "#4ADE32", "#FFFFFF", "cinema_stereo_mode_btn") { onCycleStereoMode() }
        sgsrBtn = makePill("SUPER-RES: ON", "#3C8527", "#4ADE32", "#FFFFFF", "cinema_sgsr_btn") { onToggleSgsr() }
        interpBtn = makePill("SMOOTH FPS: ON", "#3C8527", "#4ADE32", "#FFFFFF", "cinema_interp_btn") { onToggleInterp() }
        surroundBtn = makePill("SURROUND: WARM", "#162033", "#64748B", "#FFFFFF", "cinema_surround_btn") { onCycleSurround() }
        val seekBackBtn = makePill("-15s", "#162033", "#64748B", "#FFFFFF", "cinema_seek_back_btn") {
            onSeekCinema(-CardooInputRouter.SEEK_STEP_MS)
        }
        val playPauseBtn = makePill("PLAY/PAUSE", "#162033", "#4ADE32", "#FFFFFF", "cinema_play_pause_btn") {
            onTogglePlayPauseCinema()
        }
        val seekFwdBtn = makePill("+15s", "#162033", "#64748B", "#FFFFFF", "cinema_seek_fwd_btn") {
            onSeekCinema(CardooInputRouter.SEEK_STEP_MS)
        }
        val emeraldTint = ColorStateList.valueOf(Color.parseColor("#4ADE32"))
        val slateTint = ColorStateList.valueOf(Color.parseColor("#64748B"))
        timelineText = TextView(context).apply {
            text = CinemaPreferencesState.formatTimelineLabel(0L, 0L)
            contentDescription = "cinema_timeline_text"
            textSize = 10f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#CBD5E1"))
            setPadding((6f * density).toInt(), 0, (6f * density).toInt(), 0)
        }
        timelineScrubber = SeekBar(context).apply {
            contentDescription = "cinema_timeline_scrubber"
            max = CinemaPreferencesState.SCRUBBER_MAX
            progress = 0
            isEnabled = false
            progressTintList = emeraldTint
            thumbTintList = emeraldTint
            progressBackgroundTintList = slateTint
            setOnTouchListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> scrubCanceled = false
                    MotionEvent.ACTION_CANCEL -> scrubCanceled = true
                }
                false
            }
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser && timelineDurationMs > 0L) {
                        val previewMs = CinemaPreferencesState.progressToSeekMs(progress, timelineDurationMs)
                        timelineText.text = CinemaPreferencesState.formatTimelineLabel(previewMs, timelineDurationMs)
                    }
                }

                override fun onStartTrackingTouch(seekBar: SeekBar?) {
                    isScrubbingTimeline = true
                    scrubCanceled = false
                }

                override fun onStopTrackingTouch(seekBar: SeekBar?) {
                    isScrubbingTimeline = false
                    if (!scrubCanceled && timelineDurationMs > 0L && seekBar != null) {
                        val targetMs = CinemaPreferencesState.progressToSeekMs(seekBar.progress, timelineDurationMs)
                        onScrubToCinema(targetMs)
                    }
                    scrubCanceled = false
                }
            })
        }
        val timelinePill = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            contentDescription = "cinema_timeline_pill"
            setPadding((8f * density).toInt(), (4f * density).toInt(), (8f * density).toInt(), (4f * density).toInt())
            background = roundCard(Color.parseColor("#162033"), "#64748B", 18f, 1.4f)
            addView(timelineText)
            addView(timelineScrubber, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        }
        val transportRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (4f * density).toInt(), 0, (4f * density).toInt())
            addView(seekBackBtn)
            addView(gap(6))
            addView(playPauseBtn)
            addView(gap(6))
            addView(seekFwdBtn)
            addView(gap(8))
            addView(timelinePill, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        }
        formatRow.addView(viewModeBtn)
        formatRow.addView(gap(6))
        formatRow.addView(reclineBtn)
        formatRow.addView(gap(6))
        formatRow.addView(stereoBtn)
        formatRow.addView(gap(6))
        formatRow.addView(sgsrBtn)
        formatRow.addView(gap(6))
        formatRow.addView(interpBtn)
        formatRow.addView(gap(6))
        formatRow.addView(surroundBtn)
        formatScroll.addView(formatRow)

        enjoyCard.addView(enjoyHeader)
        enjoyCard.addView(moviesScroll)
        enjoyCard.addView(localScroll)
        enjoyCard.addView(transportRow)
        enjoyCard.addView(formatScroll)
        enjoyPanel.addView(enjoyCard)

        // Primary CTA Row
        val ctaRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(padH, (2f * density).toInt(), padH, 0)
        }
        playVrBtn = TextView(context).apply {
            text = "PLAY IN VR"
            contentDescription = "play_vr_btn"
            textSize = 16.5f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#FFFFFF"))
            setPadding((28f * density).toInt(), (11f * density).toInt(), (28f * density).toInt(), (11f * density).toInt())
            minHeight = (48f * density).toInt()
            background = roundCard(Color.parseColor("#3C8527"), "#4ADE32", 24f, 2.5f)
            setOnClickListener { onPlayVr() }
        }
        exploreButton = makePill("LOOK AROUND", "#162033", "#64748B", "#FFFFFF", "explore_window_btn") {
            hubVisibleUi = !hubVisibleUi
            lookPanel.visibility = if (hubVisibleUi) VISIBLE else GONE
            exploreButton.text = if (hubVisibleUi) "LOOK AROUND" else "SHOW WORLDS"
            onToggleExplore()
        }
        val recenterBtn = makePill("RECENTER", "#162033", "#64748B", "#CBD5E1", "recenter_btn") {
            onRecenter()
        }
        ctaRow.addView(exploreButton)
        ctaRow.addView(gap(10))
        ctaRow.addView(playVrBtn)
        ctaRow.addView(gap(10))
        ctaRow.addView(recenterBtn)

        bottomCol.addView(lookPanel, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        bottomCol.addView(expPanel, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        bottomCol.addView(enjoyPanel, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        bottomCol.addView(ctaRow)
        addView(bottomCol, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
    }

    fun setActivePillar(pillar: ChaosPillar) {
        currentPillar = pillar
        styleTab(lookTab, pillar == ChaosPillar.LOOK)
        styleTab(expTab, pillar == ChaosPillar.EXPERIENCE)
        styleTab(enjoyTab, pillar == ChaosPillar.CINEMA)
        lookPanel.visibility = if (pillar == ChaosPillar.LOOK && hubVisibleUi) VISIBLE else GONE
        expPanel.visibility = if (pillar == ChaosPillar.EXPERIENCE) VISIBLE else GONE
        enjoyPanel.visibility = if (pillar == ChaosPillar.CINEMA) VISIBLE else GONE
        exploreButton.visibility = if (pillar == ChaosPillar.LOOK) VISIBLE else GONE
        playVrBtn.text = when (pillar) {
            ChaosPillar.LOOK -> "PLAY IN VR"
            ChaosPillar.EXPERIENCE -> "RIDE IN VR"
            ChaosPillar.CINEMA -> "ENTER VR CINEMA"
        }
        refreshHeaderCard()
    }

    fun selectWorld(slug: String) {
        currentWorldSlug = slug
        cards.forEach { it.selectedWorld = (it.theme.slug == slug) }
        refreshHeaderCard()
    }

    private fun refreshHeaderCard() {
        when (currentPillar) {
            ChaosPillar.LOOK -> {
                val theme = StereoWorldScene.themeFor(currentWorldSlug)
                activeTitleView.text = theme.title
                activeTaglineView.text = theme.tagline
            }
            ChaosPillar.EXPERIENCE -> {
                activeTitleView.text = currentExpTitle
                activeTaglineView.text = currentExpTagline
            }
            ChaosPillar.CINEMA -> {
                val cinemaTheme = StereoWorldScene.themeFor("01-caliber-obsidian-cinema")
                activeTitleView.text = cinemaTheme.title
                activeTaglineView.text = cinemaTheme.tagline
            }
        }
    }

    fun updateExperiences(
        selectedId: String,
        localFiles: List<LocalMovieItem>,
        remoteItems: List<CompanionMediaItem>,
        connectedLabel: String,
        companionClient: CompanionLanClient? = null,
    ) {
        companionStatusExp.text = connectedLabel
        companionStatusEnjoy.text = connectedLabel
        val selectedCurated = ExperienceCatalog.ALL_EXPERIENCES.firstOrNull { it.id == selectedId }
        val extraRemote = ExperienceCatalog.extraCompanionExperiences(remoteItems)
        val selectedExtra = extraRemote.firstOrNull { it.id == selectedId }
        when {
            selectedCurated != null -> {
                currentExpTitle = selectedCurated.title
                currentExpTagline = selectedCurated.tagline
            }
            selectedExtra != null -> {
                currentExpTitle = selectedExtra.title
                currentExpTagline = "Imported Companion Ride • ${selectedExtra.stereoMode.label}"
            }
        }
        refreshHeaderCard()

        expListRow.removeAllViews()
        val thumbW = (160f * density).toInt()
        val thumbH = (90f * density).toInt()
        for (item in ExperienceCatalog.ALL_EXPERIENCES) {
            val local = ExperienceCatalog.matchLocalFile(item, localFiles)
            val remote = ExperienceCatalog.matchCompanionItem(item, remoteItems)
            val isSelected = item.id == selectedId
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding((9f * density).toInt(), (7f * density).toInt(), (9f * density).toInt(), (7f * density).toInt())
                layoutParams = LinearLayout.LayoutParams((178f * density).toInt(), LayoutParams.WRAP_CONTENT).apply {
                    rightMargin = (8f * density).toInt()
                }
                background = roundCard(
                    if (isSelected) Color.parseColor("#1E3A2A") else Color.argb(215, 15, 23, 42),
                    if (isSelected) "#4ADE32" else "#64748B",
                    14f,
                    if (isSelected) 2.5f else 1.5f,
                )
                contentDescription = "exp_card_${item.id}"
                setOnClickListener { onSelectExperience(item) }
            }
            val thumbView = makeRoundedPoster(thumbW, thumbH, 10f)
            when {
                item.isBuiltInProcedural -> thumbnailLoader?.loadProceduralCoasterPoster(thumbView)
                local != null -> thumbnailLoader?.loadLocal(thumbView, local.videoFile, local.detectedStereoMode, item.title)
                remote != null -> thumbnailLoader?.loadRemote(thumbView, companionClient, remote, item.title)
                else -> thumbnailLoader?.loadPlaceholderPoster(thumbView, item.title, item.defaultStereoMode)
            }
            card.addView(thumbView)

            val badgeText = when {
                item.isBuiltInProcedural -> "#10 BUILT-IN 3D"
                local != null -> "#${item.index} OFFLINE READY"
                remote != null -> "#${item.index} ON COMPANION"
                else -> "#${item.index} SYNC ON PC"
            }
            card.addView(TextView(context).apply {
                text = badgeText
                textSize = 9f
                typeface = Typeface.DEFAULT_BOLD
                setPadding(0, (4f * density).toInt(), 0, 0)
                setTextColor(Color.parseColor(if (item.isBuiltInProcedural || local != null) "#4ADE32" else "#CBD5E1"))
            })
            card.addView(TextView(context).apply {
                text = item.title
                textSize = 11.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.parseColor("#FFFFFF"))
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            if (!item.isBuiltInProcedural && remote != null) {
                val actRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    setPadding(0, (4f * density).toInt(), 0, 0)
                }
                actRow.addView(makeSmallBtn("STREAM", "#3C8527", "exp_stream_${item.id}") {
                    onStreamExperience(item, remote)
                })
                actRow.addView(gap(4))
                actRow.addView(makeSmallBtn(if (local != null) "SAVED" else "SAVE", "#162033", "exp_save_${item.id}") {
                    onDownloadExperience(item, remote)
                })
                card.addView(actRow)
            }
            expListRow.addView(card)
        }

        // Dynamically append any extra user-imported Companion rides beyond #1-#9.
        for ((extraIdx, remote) in extraRemote.withIndex()) {
            val num = 11 + extraIdx
            val isSelected = remote.id == selectedId
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding((9f * density).toInt(), (7f * density).toInt(), (9f * density).toInt(), (7f * density).toInt())
                layoutParams = LinearLayout.LayoutParams((178f * density).toInt(), LayoutParams.WRAP_CONTENT).apply {
                    rightMargin = (8f * density).toInt()
                }
                background = roundCard(
                    if (isSelected) Color.parseColor("#1E3A2A") else Color.argb(215, 15, 23, 42),
                    if (isSelected) "#4ADE32" else "#64748B",
                    14f,
                    if (isSelected) 2.5f else 1.5f,
                )
                contentDescription = "exp_extra_${remote.id}"
                setOnClickListener { onStreamExtraExperience(remote) }
            }
            val localExtra = localFiles.firstOrNull { it.videoFile.name.equals(remote.filename, ignoreCase = true) }
            val thumbView = makeRoundedPoster(thumbW, thumbH, 10f)
            if (localExtra != null) {
                thumbnailLoader?.loadLocal(thumbView, localExtra.videoFile, localExtra.detectedStereoMode, remote.title)
            } else {
                thumbnailLoader?.loadRemote(thumbView, companionClient, remote, remote.title)
            }
            card.addView(thumbView)
            card.addView(TextView(context).apply {
                text = if (localExtra != null) {
                    "#$num OFFLINE • ${localExtra.detectedStereoMode.label}"
                } else {
                    "#$num IMPORTED • ${remote.stereoMode.label}"
                }
                textSize = 9f
                typeface = Typeface.DEFAULT_BOLD
                setPadding(0, (4f * density).toInt(), 0, 0)
                setTextColor(Color.parseColor("#4ADE32"))
            })
            card.addView(TextView(context).apply {
                text = remote.title
                textSize = 11.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.parseColor("#FFFFFF"))
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            val actRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, (4f * density).toInt(), 0, 0)
            }
            actRow.addView(makeSmallBtn("STREAM", "#3C8527", "exp_extra_stream_${remote.id}") {
                onStreamExtraExperience(remote)
            })
            actRow.addView(gap(4))
            val extraStub = VrExperienceItem(num, remote.id, remote.title, "custom", "Imported ride", remote.stereoMode, false)
            actRow.addView(makeSmallBtn(if (localExtra != null) "SAVED" else "SAVE", "#162033", "exp_extra_save_${remote.id}") {
                onDownloadExperience(extraStub, remote)
            })
            card.addView(actRow)
            expListRow.addView(card)
        }
    }

    fun updateCinemaPanel(
        statusText: String,
        remoteMovies: List<CompanionMediaItem>,
        localMovies: List<LocalMovieItem>,
        stereoMode: CinemaStereoMode,
        immersiveFullscreen: Boolean = false,
        reclineOn: Boolean = false,
        sgsrOn: Boolean,
        interpOn: Boolean,
        surroundLabel: String,
        downloadProgress: Map<String, Int>,
        preparedLocalMovies: Set<String> = emptySet(),
        resumePositionsMs: Map<String, Long> = emptyMap(),
        companionClient: CompanionLanClient? = null,
    ) {
        companionStatusEnjoy.text = statusText
        companionStatusExp.text = statusText
        val rowThumbW = (96f * density).toInt()
        val rowThumbH = (54f * density).toInt()

        companionMoviesList.removeAllViews()
        if (remoteMovies.isEmpty()) {
            companionMoviesList.addView(TextView(context).apply {
                text = "Tap PAIR to connect your Companion computer, or REFRESH to reload movies."
                textSize = 11f
                setTextColor(Color.parseColor("#CBD5E1"))
                setPadding(0, (6f * density).toInt(), 0, (4f * density).toInt())
            })
        } else {
            for (m in remoteMovies) {
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, (3f * density).toInt(), 0, (3f * density).toInt())
                }
                val thumbView = makeRoundedPoster(rowThumbW, rowThumbH, 8f)
                thumbnailLoader?.loadRemote(thumbView, companionClient, m, m.title)
                row.addView(thumbView)
                row.addView(gap(8))

                val ch = if (m.audioChannels >= 6) " • ${m.audioChannels}ch" else ""
                val enhancedTag = if (m.enhanced) " • 3D+" else ""
                val info = TextView(context).apply {
                    text = "${m.title} [${m.stereoMode.label}$ch$enhancedTag]"
                    textSize = 11.5f
                    setTextColor(Color.parseColor("#FFFFFF"))
                    layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
                    maxLines = 2
                    ellipsize = android.text.TextUtils.TruncateAt.END
                }
                val pct = downloadProgress[m.filename]
                val dlLabel = if (pct != null && pct in 0..99) "$pct%" else if (pct == 100) "SAVED" else "DOWNLOAD"
                val resumeMs = resumePositionsMs[CinemaPreferencesState.normalizeKey(m.filename)] ?: 0L
                val streamLabel = if (resumeMs > 0L) "RESUME ${CinemaPreferencesState.formatTimeMs(resumeMs)}" else "STREAM"
                row.addView(info)
                row.addView(gap(6))
                if (!m.enhanced) {
                    row.addView(makeSmallBtn("ENHANCE 3D", "#162033", "movie_enhance_${m.id}") { onEnhanceMovie(m) })
                    row.addView(gap(5))
                }
                row.addView(makeSmallBtn(streamLabel, "#3C8527", "movie_stream_${m.id}") { onStreamMovie(m) })
                row.addView(gap(5))
                row.addView(makeSmallBtn(dlLabel, "#162033", "movie_dl_${m.id}") { onDownloadMovie(m) })
                companionMoviesList.addView(row)
            }
        }

        localMoviesRow.removeAllViews()
        for (loc in localMovies) {
            val isReady = preparedLocalMovies.contains(loc.videoFile.name)
            val resumeMs = resumePositionsMs[CinemaPreferencesState.normalizeKey(loc.videoFile.name)] ?: 0L
            val playLabel = if (resumeMs > 0L) {
                "RESUME ${CinemaPreferencesState.formatTimeMs(resumeMs)}"
            } else {
                "PLAY [${loc.detectedStereoMode.label}]"
            }
            val localCard = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding((6f * density).toInt(), (4f * density).toInt(), (6f * density).toInt(), (4f * density).toInt())
                background = roundCard(Color.parseColor("#0F172A"), if (isReady) "#4ADE32" else "#64748B", 10f, 1.2f)
                layoutParams = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                    rightMargin = (8f * density).toInt()
                }
            }
            val thumbView = makeRoundedPoster(rowThumbW, rowThumbH, 7f)
            thumbnailLoader?.loadLocal(thumbView, loc.videoFile, loc.detectedStereoMode, loc.title)
            localCard.addView(thumbView)
            localCard.addView(gap(6))
            val metaCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
            }
            metaCol.addView(TextView(context).apply {
                text = loc.title
                textSize = 10.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.parseColor("#FFFFFF"))
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                maxWidth = (150f * density).toInt()
            })
            val btnRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, (3f * density).toInt(), 0, 0)
            }
            btnRow.addView(
                makeSmallBtn(playLabel, "#162033", "local_movie_${loc.title}") {
                    onSelectLocalMovie(loc)
                },
            )
            btnRow.addView(gap(4))
            btnRow.addView(
                makeSmallBtn(
                    if (isReady) "3D+ READY" else "PREPARE 3D+",
                    if (isReady) "#25601B" else "#3C8527",
                    "local_prepare_${loc.title}",
                ) {
                    onPrepareLocalMovie(loc)
                }.apply {
                    if (isReady) background = roundCard(Color.parseColor("#25601B"), "#4ADE32", 12f, 1.8f)
                },
            )
            metaCol.addView(btnRow)
            localCard.addView(metaCol)
            localMoviesRow.addView(localCard)
        }

        viewModeBtn.text = if (immersiveFullscreen) "VIEW: FULL 3D" else "VIEW: CINEMA HALL"
        viewModeBtn.background = roundCard(
            Color.parseColor(if (immersiveFullscreen) "#3C8527" else "#162033"),
            "#4ADE32",
            18f,
            2f,
        )
        styleToggle(reclineBtn, "RECLINE", reclineOn)
        stereoBtn.text = "3D: ${stereoMode.label}"
        styleToggle(sgsrBtn, "SUPER-RES", sgsrOn)
        styleToggle(interpBtn, "SMOOTH FPS", interpOn)
        surroundBtn.text = "SURROUND: $surroundLabel"
    }

    fun isPointInsideTimelineScrubber(rawX: Float, rawY: Float): Boolean {
        if (visibility != VISIBLE || enjoyPanel.visibility != VISIBLE || !timelineScrubber.isShown) {
            return false
        }
        val loc = IntArray(2)
        timelineScrubber.getLocationOnScreen(loc)
        return rawX >= loc[0] && rawX <= loc[0] + timelineScrubber.width &&
            rawY >= loc[1] && rawY <= loc[1] + timelineScrubber.height
    }

    fun updateCinemaTimeline(positionMs: Long, durationMs: Long) {
        timelineDurationMs = durationMs.coerceAtLeast(0L)
        val hasDuration = timelineDurationMs > 0L
        timelineScrubber.isEnabled = hasDuration
        if (!isScrubbingTimeline) {
            timelineScrubber.progress = CinemaPreferencesState.positionToProgress(positionMs, timelineDurationMs)
            timelineText.text = CinemaPreferencesState.formatTimelineLabel(positionMs, timelineDurationMs)
        }
    }

    private fun makeRoundedPoster(widthPx: Int, heightPx: Int, radiusDp: Float): ImageView {
        val radiusPx = radiusDp * density
        return ImageView(context).apply {
            layoutParams = LinearLayout.LayoutParams(widthPx, heightPx)
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = roundCard(Color.parseColor("#0F172A"), "#64748B", radiusDp, 1f)
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, radiusPx)
                }
            }
            clipToOutline = true
        }
    }

    fun showHint(message: String, onRetry: (() -> Unit)? = null) {
        if (onRetry != null) {
            hintBanner.text = "$message  [TAP TO RETRY]"
            // Caliber v2.0 / ADR-007 WCAG 2.2 SC 1.4.11: #C4162A alert framed with #FFFFFF (17.85:1 vs #0F172A).
            hintBanner.background = roundCard(Color.parseColor("#C4162A"), "#FFFFFF", 14f, 2f)
            hintBanner.isClickable = true
            hintBanner.setOnClickListener {
                hideHint()
                onRetry()
            }
        } else {
            hintBanner.text = message
            hintBanner.background = roundCard(Color.argb(220, 15, 23, 42), "#4ADE32", 14f, 1.5f)
            hintBanner.isClickable = false
            hintBanner.setOnClickListener(null)
        }
        hintBanner.visibility = VISIBLE
    }

    fun hideHint() {
        hintBanner.isClickable = false
        hintBanner.setOnClickListener(null)
        hintBanner.visibility = GONE
    }

    private fun styleTab(view: TextView, active: Boolean) {
        view.background = roundCard(
            Color.parseColor(if (active) "#3C8527" else "#162033"),
            if (active) "#4ADE32" else "#64748B",
            20f,
            2f,
        )
    }

    private fun styleToggle(view: TextView, prefix: String, on: Boolean) {
        view.text = "$prefix: ${if (on) "ON" else "OFF"}"
        view.background = roundCard(
            Color.parseColor(if (on) "#3C8527" else "#162033"),
            if (on) "#4ADE32" else "#64748B",
            18f,
            1.8f,
        )
    }

    private fun makeSmallBtn(label: String, fillHex: String, a11yId: String, onClick: () -> Unit): TextView =
        TextView(context).apply {
            text = label
            contentDescription = a11yId
            textSize = 10f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#FFFFFF"))
            setPadding((9f * density).toInt(), (5f * density).toInt(), (9f * density).toInt(), (5f * density).toInt())
            background = roundCard(Color.parseColor(fillHex), "#64748B", 12f, 1.2f)
            setOnClickListener { onClick() }
        }

    private fun makePill(
        label: String,
        fillHex: String,
        strokeHex: String,
        textHex: String,
        a11yId: String,
        onClick: (() -> Unit)? = null,
    ): TextView = TextView(context).apply {
        text = label
        contentDescription = a11yId
        textSize = 11.5f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setTextColor(Color.parseColor(textHex))
        setPadding((14f * density).toInt(), (9f * density).toInt(), (14f * density).toInt(), (9f * density).toInt())
        minHeight = (40f * density).toInt()
        background = roundCard(Color.parseColor(fillHex), strokeHex, 20f, 1.8f)
        if (onClick != null) setOnClickListener { onClick() }
    }

    private fun roundCard(fillColor: Int, strokeHex: String, radiusDp: Float, strokeDp: Float) =
        GradientDrawable().apply {
            setColor(fillColor)
            cornerRadius = radiusDp * density
            setStroke((strokeDp * density).toInt(), Color.parseColor(strokeHex))
        }

    private fun gap(dp: Int) = View(context).apply {
        layoutParams = LinearLayout.LayoutParams((dp * density).toInt(), 1)
    }
}
