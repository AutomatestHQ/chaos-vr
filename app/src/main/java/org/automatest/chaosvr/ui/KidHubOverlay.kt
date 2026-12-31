// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.ui

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import kotlin.math.abs
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import org.automatest.chaosvr.R
import org.automatest.chaosvr.gl.StereoWorldScene
import org.automatest.chaosvr.gl.WorldTheme
import org.automatest.chaosvr.media.CardooInputRouter
import org.automatest.chaosvr.media.ChaosPillar
import org.automatest.chaosvr.media.CinemaPreferencesState
import org.automatest.chaosvr.media.CinemaStereoMode
import org.automatest.chaosvr.media.CompanionLanClient
import org.automatest.chaosvr.media.CompanionMediaItem
import org.automatest.chaosvr.media.DownloadProgressFormatter
import org.automatest.chaosvr.media.DownloadProgressSnapshot
import org.automatest.chaosvr.media.ExperienceCatalog
import org.automatest.chaosvr.media.LocalMovieItem
import org.automatest.chaosvr.media.RemotePlayImmersiveMode
import org.automatest.chaosvr.media.RemotePlayPreflightReport
import org.automatest.chaosvr.media.RemotePlayTargetApp
import org.automatest.chaosvr.media.VrExperienceItem
import org.automatest.chaosvr.ui.caliber.CaliberAsyncAction
import org.automatest.chaosvr.ui.caliber.CaliberAsyncActionSnapshot
import org.automatest.chaosvr.ui.caliber.CaliberVrMotion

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
    private val onPlaySavedExperience: (VrExperienceItem, CompanionMediaItem) -> Unit = { _, _ -> },
    private val onStreamExtraExperience: (CompanionMediaItem) -> Unit = {},
    private val onRefreshCompanion: () -> Unit = {},
    private val onPullRefreshCompanion: () -> Unit = onRefreshCompanion,
    private val onRefreshLocalLibraries: () -> Unit = {},
    private val onConnectCompanion: () -> Unit,
    private val onStreamMovie: (CompanionMediaItem) -> Unit,
    private val onDownloadMovie: (CompanionMediaItem) -> Unit,
    private val onPlaySavedMovie: (CompanionMediaItem) -> Unit = {},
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
    private val onRotateCinema: () -> Unit = {},
    private val onCycleAudioTrack: () -> Unit = {},
    private val onCycleSubtitleTrack: () -> Unit = {},
    private val onChapterStep: (Boolean) -> Unit = {},
    private val onPlayVr: () -> Unit,
    private val onToggleExplore: () -> Unit,
    private val onRecenter: () -> Unit,
    private val onParentHoldStart: () -> Unit,
    private val onParentHoldEnd: () -> Unit,
    private val onCycleConsoleMode: () -> Unit = {},
    private val onCycleConsoleTarget: () -> Unit = {},
    private val onSwitchConsoleToBridge: () -> Unit = {},
    private val onDismissConsoleBlackout: () -> Unit = {},
    private val onStartConsoleVr: () -> Unit = {},
    private val thumbnailLoader: MediaThumbnailLoader? = null,
) : LinearLayout(context) {
    private val density = context.resources.displayMetrics.density
    private val cards = mutableListOf<WorldCardView>()
    private val topChrome: LinearLayout
    private val bottomCol: LinearLayout
    private val activeTitleView: TextView
    private val activeTaglineView: TextView
    private val hintBannerRow: LinearLayout
    private val hintBanner: TextView
    private val hintDismissBtn: TextView
    private val activeDownloadsBannerRow: LinearLayout
    private val activeDownloadsBanner: TextView
    private val lookTab: TextView
    private val expTab: TextView
    private val enjoyTab: TextView
    private val consoleTab: TextView

    private val lookPanel: LinearLayout
    private val expPanel: LinearLayout
    private val expContentScroll: MaxHeightScrollView
    private val expPullToRefresh: CaliberPullToRefreshScrollView
    private val expListRow: LinearLayout
    private val enjoyPanel: LinearLayout
    private val consolePanel: ConsolePanelView
    private val cinemaContentScroll: MaxHeightScrollView
    private val cinemaPullToRefresh: CaliberPullToRefreshScrollView
    private val companionMoviesList: LinearLayout
    private val localMoviesRow: LinearLayout
    private val companionStatusExp: TextView
    private val companionStatusEnjoy: TextView
    private val expRefreshBtn: CaliberAsyncActionButtonView
    private val enjoyRefreshBtn: CaliberAsyncActionButtonView
    private val localRefreshBtn: CaliberAsyncActionButtonView
    private var companionInFlightUi: Boolean = false
    private var localInFlightUi: Boolean = false
    private val expDownloadSlots = mutableMapOf<String, MutableList<DownloadSlotViews>>()
    private val cinemaDownloadSlots = mutableMapOf<String, MutableList<DownloadSlotViews>>()
    private var lastExpRenderKey: String? = null
    private var lastCinemaRemoteKey: String? = null
    private var lastLocalMoviesKey: String? = null
    private var lastActiveDownloadKeys: Set<String> = emptySet()
    private var dismissedDownloadKeys: Set<String> = emptySet()

    private class MaxHeightScrollView(context: Context) : ScrollView(context) {
        var maxHeightPx: Int = Int.MAX_VALUE
        private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
        private var touchDownX = 0f
        private var touchDownY = 0f

        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    touchDownX = ev.x
                    touchDownY = ev.y
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = abs(ev.x - touchDownX)
                    val dy = abs(ev.y - touchDownY)
                    if (dx > touchSlop && dx > dy) return false
                }
            }
            return super.onInterceptTouchEvent(ev)
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            if (maxHeightPx == Int.MAX_VALUE) {
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
                return
            }
            val cap = maxHeightPx.coerceAtLeast(0)
            val hMode = MeasureSpec.getMode(heightMeasureSpec)
            val hSize = MeasureSpec.getSize(heightMeasureSpec)
            val bounded = if (hMode == MeasureSpec.UNSPECIFIED) cap else minOf(hSize, cap)
            super.onMeasure(
                widthMeasureSpec,
                MeasureSpec.makeMeasureSpec(bounded, MeasureSpec.AT_MOST),
            )
        }
    }

    private class DownloadSlotViews(
        val actionBtn: TextView,
        val progressContainer: LinearLayout,
        val progressBar: ProgressBar,
        val progressLabel: TextView,
        val statusBadge: TextView? = null,
        val defaultBadgeText: String = "",
        val defaultBadgeColor: String = "#CBD5E1",
        val itemIndex: Int = 0,
        val isExtra: Boolean = false,
        val isLocalReady: Boolean = false,
        val stereoLabel: String = "",
        val baseActionLabel: String = "SAVE",
        var isSavedReady: Boolean = isLocalReady,
        var isDownloading: Boolean = false,
        var hasError: Boolean = false,
    )
    private val stereoBtn: TextView
    private val viewModeBtn: TextView
    private val reclineBtn: TextView
    private val sgsrBtn: TextView
    private val interpBtn: TextView
    private val surroundBtn: TextView
    private val rotateBtn: TextView
    private val audioTrackBtn: TextView
    private val subtitleTrackBtn: TextView
    private val chapterPrevBtn: TextView
    private val chapterNextBtn: TextView
    private val timelineText: TextView
    private val timelineScrubber: SeekBar
    private val playVrBtn: TextView
    private val exploreButton: TextView
    private var timelineDurationMs: Long = 0L
    private var isScrubbingTimeline: Boolean = false
    private var scrubCanceled: Boolean = false
    private var lookPanelOpen = true
    private var expPanelOpen = true
    private var enjoyPanelOpen = true
    private var consolePanelOpen = true
    private var currentPillar: ChaosPillar = ChaosPillar.LOOK
    private var currentWorldSlug: String = initialWorldSlug
    private var currentExpTitle: String = ExperienceCatalog.byId(ExperienceCatalog.PROCEDURAL_COASTER_ID).title
    private var currentExpTagline: String = ExperienceCatalog.byId(ExperienceCatalog.PROCEDURAL_COASTER_ID).tagline

    init {
        orientation = VERTICAL
        val padH = (12f * density).toInt()
        val padV = (3f * density).toInt()

        // Band 1: Top floating obsidian chrome (strictly title + tabs + Parents; banners below)
        val topBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(padH, padV, padH, padV)
        }

        val brandStack = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val p = (10f * density).toInt()
            setPadding(p, (2f * density).toInt(), (10f * density).toInt(), (2f * density).toInt())
            background = roundCard(Color.argb(220, 22, 32, 51), "#293548", 16f, 1f)
        }
        val appTitle = TextView(context).apply {
            text = context.getString(R.string.app_name)
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            isSingleLine = true
            ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(Color.parseColor("#4ADE32"))
        }
        activeTitleView = TextView(context).apply {
            text = StereoWorldScene.themeFor(initialWorldSlug).title
            contentDescription = "active_world_title"
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            isSingleLine = true
            ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(Color.parseColor("#FFFFFF"))
        }
        val brandTitleRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(appTitle)
            addView(gap(6))
            addView(activeTitleView, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        }
        activeTaglineView = TextView(context).apply {
            text = StereoWorldScene.themeFor(initialWorldSlug).tagline
            textSize = 11f
            isSingleLine = true
            ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(Color.parseColor("#CBD5E1"))
        }
        brandStack.addView(brandTitleRow)
        brandStack.addView(activeTaglineView)

        lookTab = makePill("LOOK", "#1E293B", "#4ADE32", "#FFFFFF", "pillar_tab_look", strokeDp = 2f) {
            lookPanelOpen = true
            onSelectPillar(ChaosPillar.LOOK)
        }
        expTab = makePill("EXPERIENCE", "#162033", "#64748B", "#CBD5E1", "pillar_tab_experience") {
            expPanelOpen = true
            onSelectPillar(ChaosPillar.EXPERIENCE)
        }
        enjoyTab = makePill("CINEMA", "#162033", "#64748B", "#CBD5E1", "pillar_tab_cinema") {
            enjoyPanelOpen = true
            onSelectPillar(ChaosPillar.CINEMA)
        }
        consoleTab = makePill(
            context.getString(R.string.console_pillar_label),
            "#162033",
            "#64748B",
            "#CBD5E1",
            "pillar_tab_console",
        ) {
            consolePanelOpen = true
            onSelectPillar(ChaosPillar.CONSOLE)
        }

        val tabsWrap = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(lookTab)
            addView(gap(6))
            addView(expTab)
            addView(gap(6))
            addView(enjoyTab)
            addView(gap(6))
            addView(consoleTab)
        }

        hintBanner = TextView(context).apply {
            text = ""
            textSize = 12.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#FFFFFF"))
            gravity = Gravity.CENTER_VERTICAL
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            minHeight = (OverlayLayoutPolicy.MIN_DISMISS_TOUCH_DP * density).toInt()
            setPadding((12f * density).toInt(), (4f * density).toInt(), (12f * density).toInt(), (4f * density).toInt())
            background = roundCard(Color.argb(230, 22, 32, 51), "#334155", 14f, 1f)
        }
        hintDismissBtn = makeCloseBtn("hint_dismiss_btn", "#64748B") {
            hideHint()
        }
        hintBannerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = GONE
            addView(hintBanner, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(gap(6))
            addView(hintDismissBtn)
        }

        val parentBtn = makePill("PARENTS", "#0F172A", "#64748B", "#FFFFFF", "parent_lock_btn", onClick = null).apply {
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

        topBar.addView(brandStack, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        topBar.addView(gap(8))
        topBar.addView(tabsWrap)
        topBar.addView(gap(8))
        topBar.addView(parentBtn)

        activeDownloadsBanner = TextView(context).apply {
            text = ""
            contentDescription = "active_downloads_banner"
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#FFFFFF"))
            gravity = Gravity.CENTER_VERTICAL
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            minHeight = (OverlayLayoutPolicy.MIN_DISMISS_TOUCH_DP * density).toInt()
            setPadding((12f * density).toInt(), (4f * density).toInt(), (12f * density).toInt(), (4f * density).toInt())
            background = roundCard(Color.argb(235, 22, 32, 51), "#334155", 12f, 1f)
        }
        val activeDownloadsDismissBtn = makeCloseBtn("active_downloads_dismiss_btn", "#64748B") {
            dismissedDownloadKeys = lastActiveDownloadKeys
            activeDownloadsBannerRow.visibility = GONE
        }
        activeDownloadsBannerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = GONE
            addView(activeDownloadsBanner, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(gap(6))
            addView(activeDownloadsDismissBtn)
        }
        topChrome = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(topBar, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            addView(
                hintBannerRow,
                LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    leftMargin = padH
                    rightMargin = padH
                    bottomMargin = (2f * density).toInt()
                },
            )
            addView(
                activeDownloadsBannerRow,
                LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    leftMargin = padH
                    rightMargin = padH
                    bottomMargin = (2f * density).toInt()
                },
            )
        }
        addView(topChrome, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        // Band 2: Flexible spacer guarantees Band 3 stays strictly below topChrome
        addView(View(context), LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

        // Band 3: Bottom dynamic pillar container + primary CTA
        bottomCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, 0, 0, (2f * density).toInt())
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
            text = context.getString(R.string.hub_look_legend)
            textSize = 11f
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(Color.parseColor("#CBD5E1"))
        }
        val lookCloseBtn = makeCloseBtn("look_panel_close_btn", "#64748B") {
            lookPanelOpen = false
            syncPanelVisibility()
        }
        val lookFooterRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(padH, 0, padH, (2f * density).toInt())
            addView(legend, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(gap(6))
            addView(lookCloseBtn)
        }
        lookPanel.addView(carousel)
        lookPanel.addView(lookFooterRow)

        // 2. EXPERIENCE Panel (9 Curated YouTube Rides + #10 Built-in Emerald Sky Coaster + dynamic extras)
        expPanel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = GONE
            setPadding(padH, 0, padH, (2f * density).toInt())
        }
        val expHeader = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        companionStatusExp = TextView(context).apply {
            text = context.getString(R.string.hub_companion_exp_default)
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            fontFeatureSettings = "tnum, zero"
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(Color.parseColor("#FFFFFF"))
            setPadding((12f * density).toInt(), (6f * density).toInt(), (12f * density).toInt(), (6f * density).toInt())
            background = roundCard(Color.argb(225, 22, 32, 51), "#293548", 14f, 1f)
        }
        val expRefresh = CaliberAsyncActionButtonView(
            context = context,
            idleLabel = CaliberAsyncAction.DEFAULT_IDLE_LABEL,
            a11yId = "exp_companion_refresh_btn",
            onTrigger = onRefreshCompanion,
        )
        expRefreshBtn = expRefresh
        val expPair = makePill("PAIR", "#1E293B", "#64748B", "#FFFFFF", "companion_connect_btn") {
            onConnectCompanion()
        }
        val expCloseBtn = makeCloseBtn("exp_panel_close_btn", "#64748B") {
            expPanelOpen = false
            syncPanelVisibility()
        }
        expHeader.addView(companionStatusExp, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        expHeader.addView(gap(6))
        expHeader.addView(expRefresh)
        expHeader.addView(gap(6))
        expHeader.addView(expPair)
        expHeader.addView(gap(6))
        expHeader.addView(expCloseBtn)

        val expScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            setPadding(0, (4f * density).toInt(), 0, 0)
        }
        expListRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        expScroll.addView(expListRow)
        expContentScroll = MaxHeightScrollView(context).apply {
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            addView(expScroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        expPullToRefresh = CaliberPullToRefreshScrollView(context, expContentScroll) {
            onPullRefreshCompanion()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }
        expPanel.addView(expHeader)
        expPanel.addView(expPullToRefresh)

        // 3. CINEMA Panel (Private VR Cinema + Companion LAN/Internet + Local Files + Full-3D & Recline Toggles)
        enjoyPanel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = GONE
            setPadding(padH, 0, padH, (2f * density).toInt())
        }
        val enjoyCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((10f * density).toInt(), (2f * density).toInt(), (10f * density).toInt(), (2f * density).toInt())
            background = roundCard(Color.argb(225, 22, 32, 51), "#293548", 16f, 1f)
        }
        val enjoyHeader = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        companionStatusEnjoy = TextView(context).apply {
            text = context.getString(R.string.hub_companion_not_paired)
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            fontFeatureSettings = "tnum, zero"
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(Color.parseColor("#FFFFFF"))
        }
        enjoyRefreshBtn = CaliberAsyncActionButtonView(
            context = context,
            idleLabel = CaliberAsyncAction.DEFAULT_IDLE_LABEL,
            a11yId = "cinema_companion_refresh_btn",
            onTrigger = onRefreshCompanion,
        )
        localRefreshBtn = CaliberAsyncActionButtonView(
            context = context,
            idleLabel = "RESCAN",
            a11yId = "cinema_local_refresh_btn",
            onTrigger = onRefreshLocalLibraries,
        )
        val enjoyPair = makePill("PAIR", "#1E293B", "#64748B", "#FFFFFF", "cinema_companion_btn") {
            onConnectCompanion()
        }
        val pickBtn = makePill("PICK FILE", "#162033", "#64748B", "#FFFFFF", "cinema_pick_movie_btn") {
            onPickLocalMovie()
        }
        val enjoyCloseBtn = makeCloseBtn("enjoy_panel_close_btn", "#64748B") {
            enjoyPanelOpen = false
            syncPanelVisibility()
        }
        enjoyHeader.addView(companionStatusEnjoy, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        enjoyHeader.addView(gap(6))
        enjoyHeader.addView(enjoyRefreshBtn)
        enjoyHeader.addView(gap(6))
        enjoyHeader.addView(localRefreshBtn)
        enjoyHeader.addView(gap(6))
        enjoyHeader.addView(enjoyPair)
        enjoyHeader.addView(gap(6))
        enjoyHeader.addView(pickBtn)
        enjoyHeader.addView(gap(6))
        enjoyHeader.addView(enjoyCloseBtn)

        companionMoviesList = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, (1f * density).toInt(), 0, (1f * density).toInt())
        }

        val localScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
        }
        localMoviesRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, (4f * density).toInt(), 0, (4f * density).toInt())
        }
        localScroll.addView(localMoviesRow)

        val cinemaContentInner = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(companionMoviesList, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            addView(localScroll, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        cinemaContentScroll = MaxHeightScrollView(context).apply {
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            addView(cinemaContentInner, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        cinemaPullToRefresh = CaliberPullToRefreshScrollView(context, cinemaContentScroll) {
            onPullRefreshCompanion()
            onRefreshLocalLibraries()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }

        val formatScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
        }
        val formatRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        viewModeBtn = makePill("VIEW: CINEMA HALL", "#162033", "#64748B", "#FFFFFF", "cinema_view_mode_btn") { onToggleCinemaViewMode() }
        reclineBtn = makePill("RECLINE: OFF", "#162033", "#64748B", "#CBD5E1", "cinema_recline_btn") { onToggleRecline() }
        stereoBtn = makePill("3D: 2D->3D", "#162033", "#64748B", "#FFFFFF", "cinema_stereo_mode_btn") { onCycleStereoMode() }
        sgsrBtn = makePill("SUPER-RES: ON", "#1E293B", "#64748B", "#4ADE32", "cinema_sgsr_btn") { onToggleSgsr() }
        interpBtn = makePill("SMOOTH FPS: ON", "#1E293B", "#64748B", "#4ADE32", "cinema_interp_btn") { onToggleInterp() }
        surroundBtn = makePill("SURROUND: WARM", "#162033", "#64748B", "#FFFFFF", "cinema_surround_btn") { onCycleSurround() }
        val minPillH = (44f * density).toInt()
        rotateBtn = makePill("ROTATE: 0°", "#162033", "#64748B", "#FFFFFF", "cinema_rotate_btn") { onRotateCinema() }.apply { minHeight = minPillH }
        audioTrackBtn = makePill("AUDIO: AUTO", "#162033", "#64748B", "#FFFFFF", "cinema_audio_track_btn") { onCycleAudioTrack() }.apply { minHeight = minPillH }
        subtitleTrackBtn = makePill("SUBS: OFF", "#162033", "#64748B", "#CBD5E1", "cinema_subtitle_track_btn") { onCycleSubtitleTrack() }.apply { minHeight = minPillH }
        chapterPrevBtn = makePill("CH <", "#162033", "#64748B", "#FFFFFF", "cinema_chapter_prev_btn") { onChapterStep(false) }.apply { minHeight = minPillH }
        chapterNextBtn = makePill("CH >", "#162033", "#64748B", "#FFFFFF", "cinema_chapter_next_btn") { onChapterStep(true) }.apply { minHeight = minPillH }
        val seekBackBtn = makePill("-15s", "#162033", "#64748B", "#FFFFFF", "cinema_seek_back_btn") {
            onSeekCinema(-CardooInputRouter.SEEK_STEP_MS)
        }
        val playPauseBtn = makePill("PLAY/PAUSE", "#1E293B", "#64748B", "#FFFFFF", "cinema_play_pause_btn") {
            onTogglePlayPauseCinema()
        }
        val seekFwdBtn = makePill("+15s", "#162033", "#64748B", "#FFFFFF", "cinema_seek_fwd_btn") {
            onSeekCinema(CardooInputRouter.SEEK_STEP_MS)
        }
        val emeraldTint = ColorStateList.valueOf(Color.parseColor("#4ADE32"))
        val trackTint = ColorStateList.valueOf(Color.parseColor("#334155"))
        timelineText = TextView(context).apply {
            text = CinemaPreferencesState.formatTimelineLabel(0L, 0L)
            contentDescription = "cinema_timeline_text"
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            fontFeatureSettings = "tnum, zero"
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
            progressBackgroundTintList = trackTint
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
            background = roundCard(Color.parseColor("#162033"), "#293548", 18f, 1f)
            addView(timelineText)
            addView(timelineScrubber, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        }
        val transportRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, 0)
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
        formatRow.addView(gap(6))
        formatRow.addView(rotateBtn)
        formatRow.addView(gap(6))
        formatRow.addView(audioTrackBtn)
        formatRow.addView(gap(6))
        formatRow.addView(subtitleTrackBtn)
        formatRow.addView(gap(6))
        formatRow.addView(chapterPrevBtn)
        formatRow.addView(gap(6))
        formatRow.addView(chapterNextBtn)
        formatScroll.addView(formatRow)

        enjoyCard.addView(enjoyHeader)
        enjoyCard.addView(cinemaPullToRefresh)
        enjoyCard.addView(transportRow)
        enjoyCard.addView(formatScroll)
        enjoyPanel.addView(enjoyCard)

        consolePanel = ConsolePanelView(
            context = context,
            onCycleMode = onCycleConsoleMode,
            onCycleTarget = onCycleConsoleTarget,
            onSwitchToBridge = onSwitchConsoleToBridge,
            onDismissBlackout = onDismissConsoleBlackout,
            onEnterVrGaming = onStartConsoleVr,
            onClosePanel = {
                consolePanelOpen = false
                syncPanelVisibility()
            },
        ).apply {
            visibility = GONE
        }

        // Primary CTA Row
        val ctaRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(padH, 0, padH, 0)
        }
        playVrBtn = TextView(context).apply {
            text = context.getString(R.string.hub_play_in_vr)
            contentDescription = "play_vr_btn"
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#FFFFFF"))
            setPadding((28f * density).toInt(), (10f * density).toInt(), (28f * density).toInt(), (10f * density).toInt())
            minHeight = (48f * density).toInt()
            background = roundCard(Color.parseColor("#3C8527"), "#4ADE32", 24f, 2f)
            setOnClickListener {
                playConfirmPulse(this)
                onPlayVr()
            }
        }
        exploreButton = makePill("LOOK AROUND", "#162033", "#64748B", "#FFFFFF", "explore_window_btn") {
            when (currentPillar) {
                ChaosPillar.LOOK -> lookPanelOpen = !lookPanelOpen
                ChaosPillar.EXPERIENCE -> expPanelOpen = !expPanelOpen
                ChaosPillar.CINEMA -> enjoyPanelOpen = !enjoyPanelOpen
                ChaosPillar.CONSOLE -> consolePanelOpen = !consolePanelOpen
            }
            syncPanelVisibility()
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
        bottomCol.addView(consolePanel, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        bottomCol.addView(ctaRow)
        addView(bottomCol, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (MeasureSpec.getMode(heightMeasureSpec) != MeasureSpec.UNSPECIFIED) {
            val viewportH = MeasureSpec.getSize(heightMeasureSpec)
            val availableW = (MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight).coerceAtLeast(0)
            val usableH = (viewportH - paddingTop - paddingBottom).coerceAtLeast(0)
            when {
                enjoyPanel.visibility == VISIBLE -> {
                    topChrome.measure(
                        MeasureSpec.makeMeasureSpec(availableW, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(usableH, MeasureSpec.AT_MOST),
                    )
                    cinemaContentScroll.maxHeightPx = 0
                    bottomCol.measure(
                        MeasureSpec.makeMeasureSpec(availableW, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
                    )
                    cinemaContentScroll.maxHeightPx = OverlayLayoutPolicy.computeCinemaScrollMaxHeightPx(
                        viewportHeightPx = usableH,
                        topChromeHeightPx = topChrome.measuredHeight,
                        bottomFixedChromePx = bottomCol.measuredHeight,
                    )
                    expContentScroll.maxHeightPx = Int.MAX_VALUE
                }
                expPanel.visibility == VISIBLE -> {
                    topChrome.measure(
                        MeasureSpec.makeMeasureSpec(availableW, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(usableH, MeasureSpec.AT_MOST),
                    )
                    expContentScroll.maxHeightPx = 0
                    bottomCol.measure(
                        MeasureSpec.makeMeasureSpec(availableW, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
                    )
                    expContentScroll.maxHeightPx = OverlayLayoutPolicy.computePanelScrollMaxHeightPx(
                        viewportHeightPx = usableH,
                        topChromeHeightPx = topChrome.measuredHeight,
                        bottomFixedChromePx = bottomCol.measuredHeight,
                    )
                    cinemaContentScroll.maxHeightPx = Int.MAX_VALUE
                }
                else -> {
                    cinemaContentScroll.maxHeightPx = Int.MAX_VALUE
                    expContentScroll.maxHeightPx = Int.MAX_VALUE
                }
            }
        } else {
            cinemaContentScroll.maxHeightPx = Int.MAX_VALUE
            expContentScroll.maxHeightPx = Int.MAX_VALUE
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun syncPanelVisibility() {
        lookPanel.visibility = if (currentPillar == ChaosPillar.LOOK && lookPanelOpen) VISIBLE else GONE
        expPanel.visibility = if (currentPillar == ChaosPillar.EXPERIENCE && expPanelOpen) VISIBLE else GONE
        enjoyPanel.visibility = if (currentPillar == ChaosPillar.CINEMA && enjoyPanelOpen) VISIBLE else GONE
        consolePanel.visibility = if (currentPillar == ChaosPillar.CONSOLE && consolePanelOpen) VISIBLE else GONE
        playVrBtn.visibility = if (currentPillar == ChaosPillar.CONSOLE && consolePanelOpen) GONE else VISIBLE
        exploreButton.visibility = VISIBLE
        exploreButton.text = when (currentPillar) {
            ChaosPillar.LOOK -> if (lookPanelOpen) "LOOK AROUND" else "SHOW WORLDS"
            ChaosPillar.EXPERIENCE -> if (expPanelOpen) "LOOK AROUND" else "SHOW RIDES"
            ChaosPillar.CINEMA -> if (enjoyPanelOpen) "LOOK AROUND" else "SHOW CINEMA"
            ChaosPillar.CONSOLE -> if (consolePanelOpen) "LOOK AROUND" else "SHOW CONSOLE"
        }
    }

    fun setActivePillar(pillar: ChaosPillar) {
        currentPillar = pillar
        styleTab(lookTab, pillar == ChaosPillar.LOOK)
        styleTab(expTab, pillar == ChaosPillar.EXPERIENCE)
        styleTab(enjoyTab, pillar == ChaosPillar.CINEMA)
        styleTab(consoleTab, pillar == ChaosPillar.CONSOLE)
        syncPanelVisibility()
        playVrBtn.text = when (pillar) {
            ChaosPillar.LOOK -> "PLAY IN VR"
            ChaosPillar.EXPERIENCE -> "RIDE IN VR"
            ChaosPillar.CINEMA -> "ENTER VR CINEMA"
            ChaosPillar.CONSOLE -> context.getString(R.string.console_enter_vr_gaming)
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
            ChaosPillar.CONSOLE -> {
                activeTitleView.text = "Console VR Gaming"
                activeTaglineView.text = "PS5 / PXPlay • 4K SGSR • <= 82 dBA 7.1 HRTF"
            }
        }
    }

    fun updateConsolePanel(
        report: RemotePlayPreflightReport,
        mode: RemotePlayImmersiveMode,
        target: RemotePlayTargetApp,
        companionPaired: Boolean,
        fps: Float,
        rttMs: Int,
        blackoutDetected: Boolean,
    ) {
        consolePanel.updateState(report, mode, target, companionPaired, fps, rttMs, blackoutDetected)
    }

    fun updateExperiences(
        selectedId: String,
        localFiles: List<LocalMovieItem>,
        remoteItems: List<CompanionMediaItem>,
        connectedLabel: String,
        companionClient: CompanionLanClient? = null,
        downloadProgress: Map<String, DownloadProgressSnapshot> = emptyMap(),
        failedDownloads: Map<String, String> = emptyMap(),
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

        val renderKey = buildString {
            append(selectedId)
            append('|')
            append(System.identityHashCode(companionClient))
            append('|')
            localFiles.forEach { append(it.videoFile.name).append(':').append(it.sizeBytes).append(':').append(it.detectedStereoMode.name).append(';') }
            append('|')
            remoteItems.forEach { append(it.renderFingerprint()).append(';') }
        }
        if (renderKey != lastExpRenderKey) {
            lastExpRenderKey = renderKey
            expDownloadSlots.clear()
            expListRow.removeAllViews()
            val thumbW = (160f * density).toInt()
            val thumbH = (90f * density).toInt()
            for (item in ExperienceCatalog.ALL_EXPERIENCES) {
                val local = ExperienceCatalog.matchLocalFile(item, localFiles)
                val remote = ExperienceCatalog.matchCompanionItem(item, remoteItems)
                val localReady = local != null && (
                    remote == null || DownloadProgressFormatter.isExistingFileReady(true, local.sizeBytes, remote.sizeBytes)
                )
                val isSelected = item.id == selectedId
                val card = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding((9f * density).toInt(), (7f * density).toInt(), (9f * density).toInt(), (7f * density).toInt())
                    layoutParams = LinearLayout.LayoutParams((178f * density).toInt(), LayoutParams.WRAP_CONTENT).apply {
                        rightMargin = (8f * density).toInt()
                    }
                    background = roundCard(
                        if (isSelected) Color.parseColor("#1E293B") else Color.argb(230, 22, 32, 51),
                        if (isSelected) "#4ADE32" else "#64748B",
                        14f,
                        if (isSelected) 2f else 1f,
                    )
                    contentDescription = "exp_card_${item.id}"
                    setOnClickListener { onSelectExperience(item) }
                }
                val thumbView = makeRoundedPoster(thumbW, thumbH, 10f)
                when {
                    item.isBuiltInProcedural -> thumbnailLoader?.loadProceduralCoasterPoster(thumbView)
                    local != null && localReady -> thumbnailLoader?.loadLocal(thumbView, local.videoFile, local.detectedStereoMode, item.title)
                    remote != null -> thumbnailLoader?.loadRemote(thumbView, companionClient, remote, item.title)
                    else -> thumbnailLoader?.loadPlaceholderPoster(thumbView, item.title, item.defaultStereoMode)
                }
                card.addView(thumbView)

                val badgeText = when {
                    item.isBuiltInProcedural -> "#10 BUILT-IN 3D"
                    localReady -> "#${item.index} OFFLINE READY"
                    remote != null -> "#${item.index} ON COMPANION"
                    else -> "#${item.index} SYNC ON PC"
                }
                val badgeColor = if (item.isBuiltInProcedural || localReady) "#4ADE32" else "#CBD5E1"
                val badgeView = TextView(context).apply {
                    text = badgeText
                    textSize = 11f
                    typeface = Typeface.DEFAULT_BOLD
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setPadding(0, (4f * density).toInt(), 0, 0)
                    setTextColor(Color.parseColor(badgeColor))
                }
                card.addView(badgeView)
                card.addView(TextView(context).apply {
                    text = item.title
                    textSize = 12.5f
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
                    actRow.addView(makeSmallBtn("STREAM", "#1E293B", "exp_stream_${item.id}") {
                        onStreamExperience(item, remote)
                    })
                    actRow.addView(gap(4))
                    val saveBtn = makeSmallBtn(if (localReady) "SAVED" else "SAVE", "#162033", "exp_save_${item.id}") {}
                    actRow.addView(saveBtn)
                    card.addView(actRow)
                    val (progWrap, progBar, progLbl) = makeDownloadProgressViews("exp_progress_${item.id}")
                    card.addView(progWrap)
                    val slot = DownloadSlotViews(
                        actionBtn = saveBtn,
                        progressContainer = progWrap,
                        progressBar = progBar,
                        progressLabel = progLbl,
                        statusBadge = badgeView,
                        defaultBadgeText = badgeText,
                        defaultBadgeColor = badgeColor,
                        itemIndex = item.index,
                        isExtra = false,
                        isLocalReady = localReady,
                        stereoLabel = item.defaultStereoMode.label,
                        baseActionLabel = "SAVE",
                    )
                    saveBtn.setOnClickListener {
                        when (DownloadProgressFormatter.resolveSaveAction(slot.isDownloading, slot.isSavedReady, slot.hasError)) {
                            DownloadProgressFormatter.SaveActionKind.PLAY_LOCAL -> onPlaySavedExperience(item, remote)
                            DownloadProgressFormatter.SaveActionKind.DOWNLOAD -> onDownloadExperience(item, remote)
                            DownloadProgressFormatter.SaveActionKind.DISABLED -> Unit
                        }
                    }
                    expDownloadSlots.getOrPut(DownloadProgressFormatter.downloadKey(remote.kind, remote.filename)) { mutableListOf() }.add(slot)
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
                        if (isSelected) Color.parseColor("#1E293B") else Color.argb(230, 22, 32, 51),
                        if (isSelected) "#4ADE32" else "#64748B",
                        14f,
                        if (isSelected) 2f else 1f,
                    )
                    contentDescription = "exp_extra_${remote.id}"
                    setOnClickListener { onStreamExtraExperience(remote) }
                }
                val localExtra = localFiles.firstOrNull { it.videoFile.name.equals(remote.filename, ignoreCase = true) }
                val readyLocalExtra = localExtra?.takeIf {
                    DownloadProgressFormatter.isExistingFileReady(true, it.sizeBytes, remote.sizeBytes)
                }
                val localExtraReady = readyLocalExtra != null
                val thumbView = makeRoundedPoster(thumbW, thumbH, 10f)
                if (readyLocalExtra != null) {
                    thumbnailLoader?.loadLocal(thumbView, readyLocalExtra.videoFile, readyLocalExtra.detectedStereoMode, remote.title)
                } else {
                    thumbnailLoader?.loadRemote(thumbView, companionClient, remote, remote.title)
                }
                card.addView(thumbView)
                val badgeText = if (readyLocalExtra != null) {
                    "#$num OFFLINE • ${readyLocalExtra.detectedStereoMode.label}"
                } else {
                    "#$num IMPORTED • ${remote.stereoMode.label}"
                }
                val badgeView = TextView(context).apply {
                    text = badgeText
                    textSize = 11f
                    typeface = Typeface.DEFAULT_BOLD
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setPadding(0, (4f * density).toInt(), 0, 0)
                    setTextColor(Color.parseColor("#4ADE32"))
                }
                card.addView(badgeView)
                card.addView(TextView(context).apply {
                    text = remote.title
                    textSize = 12.5f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(Color.parseColor("#FFFFFF"))
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                })
                val actRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    setPadding(0, (4f * density).toInt(), 0, 0)
                }
                actRow.addView(makeSmallBtn("STREAM", "#1E293B", "exp_extra_stream_${remote.id}") {
                    onStreamExtraExperience(remote)
                })
                actRow.addView(gap(4))
                val extraStub = VrExperienceItem(num, remote.id, remote.title, "custom", "Imported ride", remote.stereoMode, false)
                val saveBtn = makeSmallBtn(if (localExtraReady) "SAVED" else "SAVE", "#162033", "exp_extra_save_${remote.id}") {}
                actRow.addView(saveBtn)
                card.addView(actRow)
                val (progWrap, progBar, progLbl) = makeDownloadProgressViews("exp_extra_progress_${remote.id}")
                card.addView(progWrap)
                val slot = DownloadSlotViews(
                    actionBtn = saveBtn,
                    progressContainer = progWrap,
                    progressBar = progBar,
                    progressLabel = progLbl,
                    statusBadge = badgeView,
                    defaultBadgeText = badgeText,
                    defaultBadgeColor = "#4ADE32",
                    itemIndex = num,
                    isExtra = true,
                    isLocalReady = localExtraReady,
                    stereoLabel = localExtra?.detectedStereoMode?.label ?: remote.stereoMode.label,
                    baseActionLabel = "SAVE",
                )
                saveBtn.setOnClickListener {
                    when (DownloadProgressFormatter.resolveSaveAction(slot.isDownloading, slot.isSavedReady, slot.hasError)) {
                        DownloadProgressFormatter.SaveActionKind.PLAY_LOCAL -> onPlaySavedExperience(extraStub, remote)
                        DownloadProgressFormatter.SaveActionKind.DOWNLOAD -> onDownloadExperience(extraStub, remote)
                        DownloadProgressFormatter.SaveActionKind.DISABLED -> Unit
                    }
                }
                expDownloadSlots.getOrPut(DownloadProgressFormatter.downloadKey(remote.kind, remote.filename)) { mutableListOf() }.add(slot)
                expListRow.addView(card)
            }
        }
        applyDownloadProgress(expDownloadSlots, downloadProgress, failedDownloads)
        updateActiveDownloadsBanner(downloadProgress)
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
        downloadProgress: Map<String, DownloadProgressSnapshot>,
        preparedLocalMovies: Set<String> = emptySet(),
        resumePositionsMs: Map<String, Long> = emptyMap(),
        companionClient: CompanionLanClient? = null,
        failedDownloads: Map<String, String> = emptyMap(),
        rotationDeg: Int = 0,
        audioLabel: String = "AUTO",
        subtitleLabel: String = "OFF",
    ) {
        companionStatusEnjoy.text = statusText
        companionStatusExp.text = statusText
        val rowThumbW = (85f * density).toInt()
        val rowThumbH = (48f * density).toInt()

        val localMoviesByName = localMovies.associateBy { it.videoFile.name.lowercase() }
        val remoteKey = buildString {
            append(System.identityHashCode(companionClient))
            append('|')
            remoteMovies.forEach { m ->
                val resumeMs = resumePositionsMs[CinemaPreferencesState.normalizeKey(m.filename)] ?: 0L
                val localMatch = localMoviesByName[m.filename.lowercase()]
                val isLocal = localMatch != null &&
                    DownloadProgressFormatter.isExistingFileReady(true, localMatch.sizeBytes, m.sizeBytes)
                append(m.renderFingerprint()).append(':').append(isLocal).append(':').append(resumeMs).append(';')
            }
        }
        if (remoteKey != lastCinemaRemoteKey) {
            lastCinemaRemoteKey = remoteKey
            cinemaDownloadSlots.clear()
            companionMoviesList.removeAllViews()
            if (remoteMovies.isEmpty()) {
                companionMoviesList.addView(TextView(context).apply {
                    text = context.getString(R.string.hub_movies_empty_hint)
                    textSize = 11f
                    setTextColor(Color.parseColor("#CBD5E1"))
                    setPadding(0, (6f * density).toInt(), 0, (4f * density).toInt())
                })
            } else {
                for (m in remoteMovies) {
                    val rowOuter = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(0, (2f * density).toInt(), 0, (2f * density).toInt())
                    }
                    val thumbView = makeRoundedPoster(rowThumbW, rowThumbH, 8f)
                    thumbnailLoader?.loadRemote(thumbView, companionClient, m, m.title)
                    rowOuter.addView(thumbView)
                    rowOuter.addView(gap(8))

                    val mainCol = LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
                    }
                    val topLine = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                    }
                    val ch = if (m.audioChannels >= 6) " • ${m.audioChannels}ch" else ""
                    val enhancedTag = if (m.enhanced) " • 3D+" else ""
                    val info = TextView(context).apply {
                        text = context.getString(R.string.hub_movie_title_fmt, m.title, m.stereoMode.label, ch, enhancedTag)
                        textSize = 12.5f
                        setTextColor(Color.parseColor("#FFFFFF"))
                        layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
                        maxLines = 2
                        ellipsize = android.text.TextUtils.TruncateAt.END
                    }
                    val resumeMs = resumePositionsMs[CinemaPreferencesState.normalizeKey(m.filename)] ?: 0L
                    val streamLabel = if (resumeMs > 0L) "RESUME ${CinemaPreferencesState.formatTimeMs(resumeMs)}" else "STREAM"
                    topLine.addView(info)
                    topLine.addView(gap(6))
                    if (!m.enhanced) {
                        topLine.addView(makeSmallBtn("ENHANCE 3D", "#162033", "movie_enhance_${m.id}") { onEnhanceMovie(m) })
                        topLine.addView(gap(5))
                    }
                    topLine.addView(makeSmallBtn(streamLabel, "#1E293B", "movie_stream_${m.id}") { onStreamMovie(m) })
                    topLine.addView(gap(5))
                    val dlBtn = makeSmallBtn("DOWNLOAD", "#162033", "movie_dl_${m.id}") {}
                    topLine.addView(dlBtn)
                    mainCol.addView(topLine)

                    val (progWrap, progBar, progLbl) = makeDownloadProgressViews("movie_progress_${m.id}")
                    mainCol.addView(progWrap)
                    rowOuter.addView(mainCol)
                    companionMoviesList.addView(rowOuter)

                    val localMatch = localMoviesByName[m.filename.lowercase()]
                    val isVerifiedLocal = localMatch != null &&
                        DownloadProgressFormatter.isExistingFileReady(true, localMatch.sizeBytes, m.sizeBytes)
                    val slot = DownloadSlotViews(
                        actionBtn = dlBtn,
                        progressContainer = progWrap,
                        progressBar = progBar,
                        progressLabel = progLbl,
                        isLocalReady = isVerifiedLocal,
                        baseActionLabel = "DOWNLOAD",
                    )
                    dlBtn.setOnClickListener {
                        when (DownloadProgressFormatter.resolveSaveAction(slot.isDownloading, slot.isSavedReady, slot.hasError)) {
                            DownloadProgressFormatter.SaveActionKind.PLAY_LOCAL -> onPlaySavedMovie(m)
                            DownloadProgressFormatter.SaveActionKind.DOWNLOAD -> onDownloadMovie(m)
                            DownloadProgressFormatter.SaveActionKind.DISABLED -> Unit
                        }
                    }
                    cinemaDownloadSlots.getOrPut(DownloadProgressFormatter.downloadKey(m.kind, m.filename)) { mutableListOf() }.add(slot)
                }
            }
        }
        applyDownloadProgress(cinemaDownloadSlots, downloadProgress, failedDownloads)
        updateActiveDownloadsBanner(downloadProgress)

        val localKey = buildString {
            localMovies.forEach { loc ->
                val isReady = preparedLocalMovies.contains(loc.videoFile.name)
                val resumeMs = resumePositionsMs[CinemaPreferencesState.normalizeKey(loc.videoFile.name)] ?: 0L
                append(loc.videoFile.name).append(':').append(loc.sizeBytes).append(':').append(loc.detectedStereoMode.name)
                    .append(':').append(isReady).append(':').append(resumeMs).append(';')
            }
        }
        if (localKey != lastLocalMoviesKey) {
            lastLocalMoviesKey = localKey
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
                    background = roundCard(Color.parseColor("#162033"), "#334155", 10f, 1f)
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
                    textSize = 11f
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
                        "#1E293B",
                        "local_prepare_${loc.title}",
                    ) {
                        onPrepareLocalMovie(loc)
                    }.apply {
                        if (isReady) background = roundCard(Color.parseColor("#1E293B"), "#4ADE32", 12f, 2f)
                    },
                )
                metaCol.addView(btnRow)
                localCard.addView(metaCol)
                localMoviesRow.addView(localCard)
            }
        }

        viewModeBtn.text = if (immersiveFullscreen) "VIEW: FULL 3D" else "VIEW: CINEMA HALL"
        viewModeBtn.setTextColor(Color.parseColor(if (immersiveFullscreen) "#4ADE32" else "#FFFFFF"))
        viewModeBtn.background = roundCard(
            Color.parseColor(if (immersiveFullscreen) "#1E293B" else "#162033"),
            "#64748B",
            20f,
            1f,
        )
        styleToggle(reclineBtn, "RECLINE", reclineOn)
        stereoBtn.text = context.getString(R.string.hub_stereo_fmt, stereoMode.label)
        styleToggle(sgsrBtn, "SUPER-RES", sgsrOn)
        styleToggle(interpBtn, "SMOOTH FPS", interpOn)
        surroundBtn.text = context.getString(R.string.hub_surround_fmt, surroundLabel)
        rotateBtn.text = "ROTATE: ${rotationDeg}°"
        audioTrackBtn.text = "AUDIO: $audioLabel"
        subtitleTrackBtn.text = "SUBS: $subtitleLabel"
        val subsOn = !subtitleLabel.equals("OFF", ignoreCase = true)
        subtitleTrackBtn.setTextColor(Color.parseColor(if (subsOn) "#4ADE32" else "#CBD5E1"))
        subtitleTrackBtn.background = roundCard(
            Color.parseColor(if (subsOn) "#1E293B" else "#162033"),
            "#64748B",
            20f,
            1f,
        )
    }

    /**
     * Fast in-place progress update called on throttled download ticks so scroll position
     * and thumbnails are never disturbed.
     */
    fun updateDownloadProgressOnly(
        downloadProgress: Map<String, DownloadProgressSnapshot>,
        failedDownloads: Map<String, String> = emptyMap(),
    ) {
        applyDownloadProgress(expDownloadSlots, downloadProgress, failedDownloads)
        applyDownloadProgress(cinemaDownloadSlots, downloadProgress, failedDownloads)
        updateActiveDownloadsBanner(downloadProgress)
    }

    private fun updateActiveDownloadsBanner(downloadProgress: Map<String, DownloadProgressSnapshot>) {
        val activeKeys = downloadProgress.filterValues { it.percent < 100 }.keys
        lastActiveDownloadKeys = activeKeys.toSet()
        dismissedDownloadKeys = OverlayLayoutPolicy.pruneDismissedKeys(dismissedDownloadKeys, activeKeys)
        if (activeKeys.isEmpty()) {
            activeDownloadsBannerRow.visibility = GONE
            return
        }
        if (OverlayLayoutPolicy.isBannerDismissed(dismissedDownloadKeys, activeKeys)) {
            activeDownloadsBannerRow.visibility = GONE
            return
        }
        val text = DownloadProgressFormatter.formatBanner(downloadProgress)
        if (text == null) {
            activeDownloadsBannerRow.visibility = GONE
        } else {
            activeDownloadsBanner.text = text
            activeDownloadsBannerRow.visibility = VISIBLE
        }
    }

    private fun applyDownloadProgress(
        slotMap: Map<String, List<DownloadSlotViews>>,
        downloadProgress: Map<String, DownloadProgressSnapshot>,
        failedDownloads: Map<String, String>,
    ) {
        for ((filename, slots) in slotMap) {
            val snap = downloadProgress[filename]
            val errTag = failedDownloads[filename]
            for (slot in slots) {
                when {
                    snap != null && snap.percent < 100 -> {
                        slot.isDownloading = true
                        slot.hasError = false
                        slot.isSavedReady = false
                        slot.progressContainer.visibility = VISIBLE
                        slot.progressContainer.background = null
                        slot.progressContainer.setPadding(0, (3f * density).toInt(), 0, 0)
                        slot.progressBar.visibility = VISIBLE
                        slot.progressBar.isIndeterminate = snap.isIndeterminate
                        if (!snap.isIndeterminate) {
                            slot.progressBar.progress = snap.percent.coerceIn(0, 99)
                        }
                        slot.progressLabel.text = DownloadProgressFormatter.formatLabel(snap)
                        slot.progressLabel.setTextColor(Color.parseColor("#4ADE32"))
                        slot.actionBtn.text = if (snap.isIndeterminate) "SAVING" else "${snap.percent.coerceIn(0, 99)}%"
                        slot.actionBtn.isEnabled = false
                        slot.actionBtn.alpha = 0.65f
                    }
                    errTag != null -> {
                        slot.isDownloading = false
                        slot.hasError = true
                        slot.isSavedReady = false
                        slot.progressContainer.visibility = VISIBLE
                        slot.progressContainer.background = roundCard(Color.parseColor("#C4162A"), "#FFFFFF", 6f, 1f)
                        val p = (3f * density).toInt()
                        slot.progressContainer.setPadding(p * 2, p, p * 2, p)
                        slot.progressBar.visibility = GONE
                        slot.progressLabel.text = context.getString(R.string.hub_download_failed_fmt, errTag)
                        slot.progressLabel.setTextColor(Color.parseColor("#FFFFFF"))
                        slot.actionBtn.text = context.getString(R.string.hub_action_retry)
                        slot.actionBtn.isEnabled = true
                        slot.actionBtn.alpha = 1.0f
                    }
                    else -> {
                        slot.isDownloading = false
                        slot.hasError = false
                        slot.progressContainer.visibility = GONE
                        slot.progressContainer.background = null
                        slot.progressBar.visibility = VISIBLE
                        slot.progressBar.isIndeterminate = false
                        slot.progressBar.progress = 0
                        slot.actionBtn.isEnabled = true
                        slot.actionBtn.alpha = 1.0f
                        if (DownloadProgressFormatter.isSlotSaved(slot.isLocalReady, hasError = false)) {
                            slot.isSavedReady = true
                            slot.actionBtn.text = context.getString(R.string.hub_action_saved)
                            slot.statusBadge?.text = if (slot.isExtra) {
                                "#${slot.itemIndex} OFFLINE • ${slot.stereoLabel}"
                            } else {
                                "#${slot.itemIndex} OFFLINE READY"
                            }
                            slot.statusBadge?.setTextColor(Color.parseColor("#4ADE32"))
                        } else {
                            slot.isSavedReady = false
                            slot.actionBtn.text = slot.baseActionLabel
                            slot.statusBadge?.text = slot.defaultBadgeText
                            slot.statusBadge?.setTextColor(Color.parseColor(slot.defaultBadgeColor))
                        }
                    }
                }
            }
        }
    }

    private fun CompanionMediaItem.renderFingerprint(): String =
        "$id:$kind:$filename:$title:$extension:$sizeBytes:$sha256:$streamPath:$downloadPath:${stereoMode.name}:$enhanced:$audioChannels:$thumbPath"

    private fun makeDownloadProgressViews(a11yId: String): Triple<LinearLayout, ProgressBar, TextView> {
        val emeraldTint = ColorStateList.valueOf(Color.parseColor("#4ADE32"))
        val bar = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            progressTintList = emeraldTint
            indeterminateTintList = emeraldTint
            progressBackgroundTintList = ColorStateList.valueOf(Color.parseColor("#334155"))
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, (6f * density).toInt())
        }
        val label = TextView(context).apply {
            text = ""
            contentDescription = a11yId
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#4ADE32"))
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(0, (2f * density).toInt(), 0, 0)
        }
        val wrap = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = GONE
            setPadding(0, (3f * density).toInt(), 0, 0)
            addView(bar)
            addView(label)
        }
        return Triple(wrap, bar, label)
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
            background = roundCardColor(context.getColor(R.color.caliber_obsidian), context.getColor(R.color.caliber_hairline_subtle), radiusDp, 1f)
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
            hintBanner.text = context.getString(R.string.hub_hint_retry_fmt, message)
            // Caliber v2.0 / ADR-007 WCAG 2.2 SC 1.4.11: #C4162A alert framed with #FFFFFF (17.85:1 vs #0F172A).
            hintBanner.background = roundCard(Color.parseColor("#C4162A"), "#FFFFFF", 14f, 2f)
            hintDismissBtn.background = roundCard(Color.parseColor("#0F172A"), "#FFFFFF", 20f, 1f)
            hintBanner.isClickable = true
            hintBanner.setOnClickListener {
                hideHint()
                onRetry()
            }
        } else {
            hintBanner.text = message
            hintBanner.background = roundCardColor(Color.argb(230, 22, 32, 51), context.getColor(R.color.caliber_hairline), 14f, 1f)
            hintDismissBtn.background = roundCardColor(Color.argb(225, 22, 32, 51), context.getColor(R.color.caliber_focus_stroke), 20f, 1f)
            hintBanner.isClickable = false
            hintBanner.setOnClickListener(null)
        }
        hintBannerRow.visibility = VISIBLE
    }

    fun updateCompanionRefreshAction(snapshot: CaliberAsyncActionSnapshot) {
        companionInFlightUi = snapshot.inFlight
        val expVisible = visibility == VISIBLE && expPanel.visibility == VISIBLE
        val enjoyVisible = visibility == VISIBLE && enjoyPanel.visibility == VISIBLE
        expRefreshBtn.render(snapshot, emitHaptic = expVisible)
        enjoyRefreshBtn.render(snapshot, emitHaptic = !expVisible && enjoyVisible)
        expPullToRefresh.setRefreshing(companionInFlightUi)
        cinemaPullToRefresh.setRefreshing(companionInFlightUi || localInFlightUi)
    }

    fun updateLocalRefreshAction(snapshot: CaliberAsyncActionSnapshot) {
        localInFlightUi = snapshot.inFlight
        val enjoyVisible = visibility == VISIBLE && enjoyPanel.visibility == VISIBLE
        localRefreshBtn.render(snapshot, emitHaptic = enjoyVisible)
        cinemaPullToRefresh.setRefreshing(companionInFlightUi || localInFlightUi)
    }

    fun updateCompanionStatusText(statusText: String) {
        companionStatusExp.text = statusText
        companionStatusEnjoy.text = statusText
    }

    fun hideHint() {
        hintBanner.isClickable = false
        hintBanner.setOnClickListener(null)
        hintBannerRow.visibility = GONE
    }

    private fun styleTab(view: TextView, active: Boolean) {
        val prevActive = view.tag as? Boolean
        view.tag = active
        view.setTextColor(Color.parseColor(if (active) "#FFFFFF" else "#CBD5E1"))
        view.background = roundCard(
            Color.parseColor(if (active) "#1E293B" else "#162033"),
            if (active) "#4ADE32" else "#64748B",
            20f,
            if (active) 2f else 1f,
        )
        if (active && prevActive == false) {
            playOpticalIconSwap(view)
        }
    }

    private fun styleToggle(view: TextView, prefix: String, on: Boolean) {
        val prevOn = view.tag as? Boolean
        view.tag = on
        view.text = context.getString(
            R.string.hub_toggle_state_fmt,
            prefix,
            context.getString(if (on) R.string.hub_state_on else R.string.hub_state_off),
        )
        view.setTextColor(Color.parseColor(if (on) "#4ADE32" else "#CBD5E1"))
        view.background = roundCard(
            Color.parseColor(if (on) "#1E293B" else "#162033"),
            "#64748B",
            20f,
            1f,
        )
        if (prevOn != null && prevOn != on) {
            playOpticalIconSwap(view)
        }
    }

    private fun makeCloseBtn(a11yId: String, strokeHex: String, onClick: () -> Unit): TextView =
        TextView(context).apply {
            text = "✕"
            contentDescription = a11yId
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#FFFFFF"))
            val sz = (OverlayLayoutPolicy.MIN_DISMISS_TOUCH_DP * density).toInt()
            minWidth = sz
            minHeight = sz
            layoutParams = LinearLayout.LayoutParams(sz, sz)
            background = roundCard(Color.argb(225, 22, 32, 51), strokeHex, 20f, 1f)
            setOnClickListener { onClick() }
        }

    private fun makeSmallBtn(label: String, fillHex: String, a11yId: String, onClick: () -> Unit): TextView =
        TextView(context).apply {
            text = label
            contentDescription = a11yId
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#FFFFFF"))
            setPadding((9f * density).toInt(), (5f * density).toInt(), (9f * density).toInt(), (5f * density).toInt())
            background = roundCard(Color.parseColor(fillHex), "#64748B", 12f, 1f)
            setOnClickListener { onClick() }
        }

    private fun makePill(
        label: String,
        fillHex: String,
        strokeHex: String,
        textHex: String,
        a11yId: String,
        strokeDp: Float = 1f,
        onClick: (() -> Unit)? = null,
    ): TextView = TextView(context).apply {
        text = label
        contentDescription = a11yId
        textSize = 12.5f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setTextColor(Color.parseColor(textHex))
        setPadding((14f * density).toInt(), (9f * density).toInt(), (14f * density).toInt(), (9f * density).toInt())
        minHeight = (40f * density).toInt()
        background = roundCard(Color.parseColor(fillHex), strokeHex, 20f, strokeDp)
        if (onClick != null) {
            setOnClickListener {
                playConfirmPulse(this)
                onClick()
            }
        }
    }

    override fun onDetachedFromWindow() {
        cancelAnimatorsRecursively(this)
        super.onDetachedFromWindow()
    }

    private fun cancelAnimatorsRecursively(view: View) {
        view.animate().cancel()
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                cancelAnimatorsRecursively(view.getChildAt(i))
            }
        }
    }

    private fun isReducedMotion(): Boolean = !ValueAnimator.areAnimatorsEnabled()

    private fun playConfirmPulse(view: View) {
        val plan = CaliberVrMotion.ConfirmPulse.plan(pressed = true, reduceMotion = isReducedMotion())
        view.animate().cancel()
        if (plan.durationMs <= 0) {
            view.scaleX = CaliberVrMotion.ConfirmPulse.REST_SCALE
            view.scaleY = CaliberVrMotion.ConfirmPulse.REST_SCALE
            return
        }
        val halfMs = (plan.durationMs / 2L).coerceAtLeast(1L)
        view.animate()
            .scaleX(plan.targetScale)
            .scaleY(plan.targetScale)
            .setDuration(halfMs)
            .withEndAction {
                if (!view.isAttachedToWindow) return@withEndAction
                view.animate()
                    .scaleX(CaliberVrMotion.ConfirmPulse.REST_SCALE)
                    .scaleY(CaliberVrMotion.ConfirmPulse.REST_SCALE)
                    .setDuration(halfMs)
                    .start()
            }
            .start()
    }

    private fun playOpticalIconSwap(view: View) {
        val plan = CaliberVrMotion.OpticalIconSwap.plan(swapping = true, reduceMotion = isReducedMotion())
        view.animate().cancel()
        if (plan.durationMs <= 0) {
            view.scaleX = 1.0f
            view.scaleY = 1.0f
            view.alpha = 1.0f
            return
        }
        view.scaleX = plan.targetScale
        view.scaleY = plan.targetScale
        view.alpha = plan.targetAlpha
        view.animate()
            .scaleX(1.0f)
            .scaleY(1.0f)
            .alpha(1.0f)
            .setDuration(plan.durationMs.toLong())
            .start()
    }

    private fun roundCard(fillColor: Int, strokeHex: String, radiusDp: Float, strokeDp: Float) =
        roundCardColor(fillColor, Color.parseColor(strokeHex), radiusDp, strokeDp)

    private fun roundCardColor(fillColor: Int, strokeColor: Int, radiusDp: Float, strokeDp: Float) =
        GradientDrawable().apply {
            setColor(fillColor)
            cornerRadius = radiusDp * density
            setStroke((strokeDp * density).toInt(), strokeColor)
        }

    private fun gap(dp: Int) = View(context).apply {
        layoutParams = LinearLayout.LayoutParams((dp * density).toInt(), 1)
    }
}
