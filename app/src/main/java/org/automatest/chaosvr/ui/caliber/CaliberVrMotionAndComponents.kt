// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.ui.caliber

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Caliber Design System v2.1 tokens for Chaos VR (pure JVM, zero external runtime deps).
 * Enforces L0 -> L1 -> L2 tonal elevation, #1E293B dark L2 slate, Voxel Emerald accents
 * (#3C8527 light / #4ADE32 dark), tabular-nums slashed-zero metrics, and stripped dev tuner.
 */
object CaliberVrTokens {
    const val DESIGN_SYSTEM_VERSION = "2.1"
    const val DATA_GEOMETRY = "caliber-v1"
    const val PRODUCTION_TUNER_ENABLED = false

    // Light surfaces (L0 -> L1 -> L2)
    const val LIGHT_BG_L0 = "#FFFFFF"
    const val LIGHT_SURFACE_L1 = "#F8FAFC"
    const val LIGHT_SURFACE_L2 = "#E2E8F0"
    const val LIGHT_BORDER_INTERACTIVE = "#64748B"
    const val LIGHT_TEXT_PRIMARY = "#0F172A"
    const val LIGHT_TEXT_MUTED = "#475569"

    // Dark surfaces (L0 -> L1 -> L2)
    const val DARK_BG_L0 = "#0F172A"
    const val DARK_SURFACE_L1 = "#162033"
    const val DARK_SURFACE_L2 = "#1E293B"
    const val DARK_BORDER_INTERACTIVE = "#64748B"
    const val DARK_HAIRLINE_SUBTLE = "#293548"
    const val DARK_HAIRLINE = "#334155"
    const val DARK_TEXT_PRIMARY = "#FFFFFF"
    const val DARK_TEXT_MUTED = "#CBD5E1"

    // Green Lantern + Voxel Emerald crest & semantic palette
    const val TITANIUM_RAIL = "#526378"
    const val DEEP_NAVY_RAIL = "#00335C"
    const val VOXEL_EMERALD_LIGHT = "#3C8527"
    const val VOXEL_EMERALD_DARK = "#4ADE32"
    const val PRIMARY_CTA_FILL_HEX = VOXEL_EMERALD_LIGHT
    const val PRIMARY_CTA_TEXT_HEX = "#FFFFFF"
    const val MIN_WCAG_AA_TEXT_CONTRAST = 4.5
    const val GARNET_ERROR = "#C4162A"

    // Typography, layout & cold-start constants ([T01]..[T20], [K01]..[K05], [R01]..[R05], [P01]..[P04])
    const val TEXT_ALIGN = "start"
    const val BODY_FONT_WEIGHT = 400
    const val DISPLAY_LINE_HEIGHT = 1.15f
    const val NUMERIC_FEATURE_SETTINGS = "tabular-nums slashed-zero"
    const val MOBILE_VIEWPORT_HEIGHT_UNIT = "100svh"
    const val MOBILE_REF_WIDTH_PX = 375
    const val MOBILE_MIN_WIDTH_PX = 320
    const val COLD_START_SHELL_MS = 0
    const val PARALLEL_FANOUT_BUDGET_MS = 400
    val CHROME_TEXT_SIZES_SP: List<Float> = listOf(14f, 12.5f, 11f)
    val ELEVATION_TIERS: List<String> = listOf("L0", "L1", "L2")

    fun canvasL0Hex(darkTheme: Boolean): String = if (darkTheme) DARK_BG_L0 else LIGHT_BG_L0
    fun surfaceL1Hex(darkTheme: Boolean): String = if (darkTheme) DARK_SURFACE_L1 else LIGHT_SURFACE_L1
    fun surfaceL2Hex(darkTheme: Boolean): String = if (darkTheme) DARK_SURFACE_L2 else LIGHT_SURFACE_L2
    fun emeraldAccentHex(darkTheme: Boolean): String = if (darkTheme) VOXEL_EMERALD_DARK else VOXEL_EMERALD_LIGHT
    fun textPrimaryHex(darkTheme: Boolean): String = if (darkTheme) DARK_TEXT_PRIMARY else LIGHT_TEXT_PRIMARY
    fun textMutedHex(darkTheme: Boolean): String = if (darkTheme) DARK_TEXT_MUTED else LIGHT_TEXT_MUTED

    /** Optical concentric radius rule: R_outer = R_inner + padding. */
    fun concentricOuterRadius(innerRadius: Float, padding: Float): Float =
        max(0f, innerRadius) + max(0f, padding)

    /** Relative WCAG 2.2 luminance for a #RRGGBB hex string. */
    fun relativeLuminance(hex: String): Double {
        val cleaned = hex.trim().removePrefix("#")
        require(cleaned.length == 6) { "Expected 6-hex RGB color, got: $hex" }
        fun channel(offset: Int): Double {
            val srgb = cleaned.substring(offset, offset + 2).toInt(16) / 255.0
            return if (srgb <= 0.03928) srgb / 12.92 else ((srgb + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel(0) + 0.7152 * channel(2) + 0.0722 * channel(4)
    }

    /** WCAG 2.2 contrast ratio between two #RRGGBB hex strings. */
    fun contrastRatio(hexA: String, hexB: String): Double {
        val l1 = relativeLuminance(hexA)
        val l2 = relativeLuminance(hexB)
        return (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
    }

    /**
     * Enforces Caliber v2.1 primary CTA contrast law: #FFFFFF text on #3C8527 (4.59:1 >= 4.5:1),
     * and explicitly forbids luminous #4ADE32 text on #3C8527 (2.58:1 fail).
     */
    fun isValidPrimaryCtaContrast(backgroundHex: String, foregroundHex: String): Boolean {
        val bg = backgroundHex.trim().uppercase()
        val fg = foregroundHex.trim().uppercase()
        if (bg == VOXEL_EMERALD_LIGHT && fg == VOXEL_EMERALD_DARK) return false
        return contrastRatio(bg, fg) >= MIN_WCAG_AA_TEXT_CONTRAST
    }
}

/**
 * All 10 Caliber v2.1 motion & UX law contracts ([11]..[20]), pure JVM-testable.
 */
object CaliberVrMotion {
    enum class RevealDirection { START, END, UP, DOWN }

    data class SpringSpec(val stiffness: Float, val dampingRatio: Float)

    data class MotionTransitionPlan(
        val durationMs: Int,
        val targetScale: Float,
        val targetAlpha: Float,
    )

    const val REDUCED_MOTION_MS = 0

    val ALL_MOTION_AND_UX_LAWS: List<String> = listOf(
        "ConfirmPulse",
        "SharedElementMorph",
        "OpticalIconSwap",
        "RubberBandBoundary",
        "MaskedDirectionalReveal",
        "StagedFocusScrim",
        "FrequencyZeroGate",
        "FittsHitTargetGuard",
        "HicksProgressiveDisclosure",
        "DohertyFlowBudget",
    )

    /** [11] ConfirmPulse: SpringForce(520f, 0.72f), 220ms settle, never collapses below 0.94f, 0ms reduced motion. */
    object ConfirmPulse {
        val SPRING = SpringSpec(stiffness = 520f, dampingRatio = 0.72f)
        const val REST_SCALE = 1.0f
        const val PRESSED_SCALE = 0.96f
        const val DURATION_MS = 220

        fun scaleFor(pressed: Boolean, reduceMotion: Boolean): Float =
            if (pressed && !reduceMotion) PRESSED_SCALE else REST_SCALE

        fun durationMs(reduceMotion: Boolean): Int =
            if (reduceMotion) REDUCED_MOTION_MS else DURATION_MS

        fun plan(pressed: Boolean, reduceMotion: Boolean): MotionTransitionPlan =
            MotionTransitionPlan(
                durationMs = durationMs(reduceMotion),
                targetScale = scaleFor(pressed, reduceMotion),
                targetAlpha = 1.0f,
            )
    }

    /** [12] SharedElementMorph: SharedTransitionLayout world-card-to-detail descriptor. */
    object SharedElementMorph {
        const val LAYOUT_API = "SharedTransitionLayout"
        const val DURATION_MS = 300

        fun keyForWorld(slug: String): String = "world_card_$slug"

        fun durationMs(reduceMotion: Boolean): Int =
            if (reduceMotion) REDUCED_MOTION_MS else DURATION_MS
    }

    /** [13] OpticalIconSwap: 180ms optical swap with safe non-zero scale floor, 0ms reduced motion. */
    object OpticalIconSwap {
        const val DURATION_MS = 180
        const val MIN_SCALE = 0.88f
        const val MIN_ALPHA = 0.72f

        fun durationMs(reduceMotion: Boolean): Int =
            if (reduceMotion) REDUCED_MOTION_MS else DURATION_MS

        fun scaleFor(swapping: Boolean, reduceMotion: Boolean): Float =
            if (swapping && !reduceMotion) MIN_SCALE else 1.0f

        fun alphaFor(swapping: Boolean, reduceMotion: Boolean): Float =
            if (swapping && !reduceMotion) MIN_ALPHA else 1.0f

        fun plan(swapping: Boolean, reduceMotion: Boolean): MotionTransitionPlan =
            MotionTransitionPlan(
                durationMs = durationMs(reduceMotion),
                targetScale = scaleFor(swapping, reduceMotion),
                targetAlpha = alphaFor(swapping, reduceMotion),
            )
    }

    /** [14] RubberBandBoundary: overflow-safe d' = sign(d) * r / (1 + r / |d|), r = c * R, c = 0.55. */
    object RubberBandBoundary {
        const val COEFFICIENT = 0.55f

        fun dampedDisplacement(
            distance: Float,
            range: Float,
            coefficient: Float = COEFFICIENT,
        ): Float {
            if (!distance.isFinite() || !range.isFinite() || !coefficient.isFinite()) return 0f
            if (range <= 0f || coefficient <= 0f || distance == 0f) return 0f
            val mag = abs(distance)
            val r = coefficient * range
            if (r <= 0f || !r.isFinite() || mag <= 0f) return 0f
            val damped = r / (1f + r / mag)
            return if (distance < 0f) -damped else damped
        }
    }

    /** [15] MaskedDirectionalReveal: clipped directional reveal, collapses to 0ms on reduced motion. */
    object MaskedDirectionalReveal {
        const val DURATION_MS = 260

        fun durationMs(direction: RevealDirection, reduceMotion: Boolean): Int {
            if (reduceMotion) return 0
            return when (direction) {
                RevealDirection.START, RevealDirection.END -> DURATION_MS
                RevealDirection.UP, RevealDirection.DOWN -> 240
            }
        }
    }

    /** [16] StagedFocusScrim: 56% alpha dim + API 31+ RenderEffect blur. */
    object StagedFocusScrim {
        const val SCRIM_ALPHA = 0.56f
        const val BLUR_MIN_SDK = 31
        const val BLUR_RADIUS_DP = 12f

        fun supportsBlur(sdkInt: Int): Boolean = sdkInt >= BLUR_MIN_SDK

        fun blurRadiusDp(sdkInt: Int, reduceMotion: Boolean): Float =
            if (supportsBlur(sdkInt) && !reduceMotion) BLUR_RADIUS_DP else 0f
    }

    /** [17] FrequencyZeroGate: 0ms for head-tracking, HUD telemetry ticks & reduced motion. */
    object FrequencyZeroGate {
        const val ZERO_MS = 0

        fun resolveDurationMs(
            requestedMs: Int,
            highFrequency: Boolean,
            reduceMotion: Boolean,
        ): Int {
            if (highFrequency || reduceMotion || requestedMs <= 0) return ZERO_MS
            return requestedMs
        }
    }

    /** [18] FittsHitTargetGuard: platform minimum hit targets (48dp Android / 48pt iOS house >= 44pt HIG / 40px Web / 36px Desktop). */
    object FittsHitTargetGuard {
        const val ANDROID_MIN_DP = 48f
        const val IOS_MIN_PT = 48f
        const val WEB_MIN_PX = 40f
        const val DESKTOP_MIN_PX = 36f

        fun enforceAndroidDp(requestedDp: Float): Float =
            if (!requestedDp.isFinite() || requestedDp < ANDROID_MIN_DP) ANDROID_MIN_DP else requestedDp
    }

    /** [19] HicksProgressiveDisclosure: max 1 primary CTA per card or dialog surface. */
    object HicksProgressiveDisclosure {
        const val MAX_PRIMARY_CTAS = 1

        fun requireSinglePrimaryCta(primaryCtaCount: Int) {
            require(primaryCtaCount in 0..MAX_PRIMARY_CTAS) {
                "Hick's law violation: expected 0..$MAX_PRIMARY_CTAS primary CTAs, got $primaryCtaCount"
            }
        }
    }

    /** [20] DohertyFlowBudget: <= 100ms synchronous feedback, <= 400ms total settle. */
    object DohertyFlowBudget {
        const val SYNC_FEEDBACK_MAX_MS = 100
        const val TOTAL_SETTLE_MAX_MS = 400

        fun isWithinBudget(feedbackMs: Int, settleMs: Int): Boolean =
            feedbackMs in 0..SYNC_FEEDBACK_MAX_MS &&
                settleMs in feedbackMs..TOTAL_SETTLE_MAX_MS
    }
}

/** All 8 required interactive & status states for every CaliberKit component. */
enum class CaliberComponentState(val token: String) {
    DEFAULT("default"),
    HOVER("hover"),
    FOCUS_VISIBLE("focus_visible"),
    ACTIVE("active"),
    DISABLED("disabled"),
    LOADING("loading"),
    EMPTY("empty"),
    ERROR("error"),
}

/** All 12 shared cross-platform CaliberKit components. */
enum class CaliberComponentKind(
    val componentName: String,
    val isPrimaryActionCapable: Boolean,
    val usesTabularMetrics: Boolean,
) {
    SQUIRCLE_BADGE("CaliberSquircleBadge", false, false),
    ACTION_BUTTON("CaliberActionButton", true, false),
    CALM_PILL("CaliberCalmPill", false, false),
    CARD_SURFACE("CaliberCardSurface", true, false),
    SHARED_MODAL_SHEET("CaliberSharedModalSheet", true, false),
    SEGMENTED_SWITCH("CaliberSegmentedSwitch", false, false),
    STATUS_INDICATOR("CaliberStatusIndicator", false, false),
    DISCLOSURE_PANEL("CaliberDisclosurePanel", false, false),
    TOAST_BANNER("CaliberToastBanner", false, false),
    SEARCH_COMMAND_BAR("CaliberSearchCommandBar", false, false),
    METRIC_TILE("CaliberMetricTile", false, true),
    EMPTY_ERROR_STATE("CaliberEmptyErrorState", true, false),
}

data class CaliberStateVisual(
    val state: CaliberComponentState,
    val containerHex: String,
    val borderHex: String,
    val contentHex: String,
    val alpha: Float,
    val focusRingDp: Float,
    val motionMs: Int,
)

data class CaliberComponentSpec(
    val kind: CaliberComponentKind,
    val componentName: String,
    val minHitTargetDp: Float,
    val maxPrimaryCtas: Int,
    val numericFormat: String,
    val accentHex: String,
    val surfaceL2Hex: String,
    val states: Map<CaliberComponentState, CaliberStateVisual>,
)

/**
 * Registry constructing all 12 CaliberKit component specs across all 8 states
 * on both light (#FFFFFF/#F8FAFC) and dark (#0F172A/#162033/#1E293B) themes.
 */
object CaliberVrKitRegistry {
    fun buildAllSpecs(darkTheme: Boolean = true, reduceMotion: Boolean = false): List<CaliberComponentSpec> =
        CaliberComponentKind.entries.map { kind -> buildSpec(kind, darkTheme, reduceMotion) }

    fun buildSpec(
        kind: CaliberComponentKind,
        darkTheme: Boolean = true,
        reduceMotion: Boolean = false,
    ): CaliberComponentSpec {
        val accent = CaliberVrTokens.emeraldAccentHex(darkTheme)
        val l1 = CaliberVrTokens.surfaceL1Hex(darkTheme)
        val l2 = CaliberVrTokens.surfaceL2Hex(darkTheme)
        val border = if (darkTheme) CaliberVrTokens.DARK_BORDER_INTERACTIVE else CaliberVrTokens.LIGHT_BORDER_INTERACTIVE
        val textPrimary = CaliberVrTokens.textPrimaryHex(darkTheme)
        val textMuted = CaliberVrTokens.textMutedHex(darkTheme)
        val baseMotion = CaliberVrMotion.FrequencyZeroGate.resolveDurationMs(
            requestedMs = if (kind == CaliberComponentKind.SHARED_MODAL_SHEET) {
                CaliberVrMotion.SharedElementMorph.DURATION_MS
            } else {
                CaliberVrMotion.ConfirmPulse.DURATION_MS
            },
            highFrequency = kind == CaliberComponentKind.METRIC_TILE || kind == CaliberComponentKind.STATUS_INDICATOR,
            reduceMotion = reduceMotion,
        )
        val maxCtas = if (kind.isPrimaryActionCapable) CaliberVrMotion.HicksProgressiveDisclosure.MAX_PRIMARY_CTAS else 0
        CaliberVrMotion.HicksProgressiveDisclosure.requireSinglePrimaryCta(maxCtas)

        val states = CaliberComponentState.entries.associateWith { state ->
            when (state) {
                CaliberComponentState.DEFAULT -> CaliberStateVisual(state, l1, border, textPrimary, 1.0f, 0f, baseMotion)
                CaliberComponentState.HOVER -> CaliberStateVisual(state, l2, border, textPrimary, 1.0f, 0f, baseMotion)
                CaliberComponentState.FOCUS_VISIBLE -> CaliberStateVisual(state, l2, accent, textPrimary, 1.0f, 2f, baseMotion)
                CaliberComponentState.ACTIVE -> CaliberStateVisual(state, accent, border, if (darkTheme) CaliberVrTokens.DARK_BG_L0 else CaliberVrTokens.DARK_TEXT_PRIMARY, 1.0f, 0f, baseMotion)
                CaliberComponentState.DISABLED -> CaliberStateVisual(state, l1, border, textMuted, 0.52f, 0f, 0)
                CaliberComponentState.LOADING -> CaliberStateVisual(state, l2, border, textMuted, 0.88f, 0f, baseMotion)
                CaliberComponentState.EMPTY -> CaliberStateVisual(state, l1, border, textMuted, 1.0f, 0f, baseMotion)
                CaliberComponentState.ERROR -> CaliberStateVisual(
                    state = state,
                    containerHex = CaliberVrTokens.GARNET_ERROR,
                    borderHex = border,
                    contentHex = CaliberVrTokens.DARK_TEXT_PRIMARY,
                    alpha = 1.0f,
                    focusRingDp = 2f,
                    motionMs = baseMotion,
                )
            }
        }
        return CaliberComponentSpec(
            kind = kind,
            componentName = kind.componentName,
            minHitTargetDp = CaliberVrMotion.FittsHitTargetGuard.ANDROID_MIN_DP,
            maxPrimaryCtas = maxCtas,
            numericFormat = if (kind.usesTabularMetrics) CaliberVrTokens.NUMERIC_FEATURE_SETTINGS else "normal",
            accentHex = accent,
            surfaceL2Hex = l2,
            states = states,
        )
    }

    fun resolveStateVisual(
        kind: CaliberComponentKind,
        state: CaliberComponentState,
        darkTheme: Boolean = true,
        reduceMotion: Boolean = false,
    ): CaliberStateVisual = buildSpec(kind, darkTheme, reduceMotion).states.getValue(state)
}
