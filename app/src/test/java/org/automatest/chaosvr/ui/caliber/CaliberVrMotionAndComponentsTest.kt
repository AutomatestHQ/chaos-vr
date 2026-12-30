// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.ui.caliber

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class CaliberVrMotionAndComponentsTest {
    @Test
    fun tokensMatchCaliberV21LightAndDarkPaletteWithoutBannedHexes() {
        val banned = setOf(
            "#" + "F2F7FC",
            "#" + "FFB547",
            "#" + "0B1220",
            "#" + "005596",
        )
        assertEquals("2.1", CaliberVrTokens.DESIGN_SYSTEM_VERSION)
        assertEquals("caliber-v1", CaliberVrTokens.DATA_GEOMETRY)
        assertFalse(CaliberVrTokens.PRODUCTION_TUNER_ENABLED)
        assertEquals("#FFFFFF", CaliberVrTokens.canvasL0Hex(false))
        assertEquals("#F8FAFC", CaliberVrTokens.surfaceL1Hex(false))
        assertEquals("#E2E8F0", CaliberVrTokens.surfaceL2Hex(false))
        assertEquals("#3C8527", CaliberVrTokens.emeraldAccentHex(false))
        assertEquals("#0F172A", CaliberVrTokens.textPrimaryHex(false))
        assertEquals("#475569", CaliberVrTokens.textMutedHex(false))

        assertEquals("#0F172A", CaliberVrTokens.canvasL0Hex(true))
        assertEquals("#162033", CaliberVrTokens.surfaceL1Hex(true))
        assertEquals("#1E293B", CaliberVrTokens.surfaceL2Hex(true))
        assertEquals("#4ADE32", CaliberVrTokens.emeraldAccentHex(true))
        assertEquals("#FFFFFF", CaliberVrTokens.textPrimaryHex(true))
        assertEquals("#CBD5E1", CaliberVrTokens.textMutedHex(true))
        assertEquals("#526378", CaliberVrTokens.TITANIUM_RAIL)
        assertEquals("#00335C", CaliberVrTokens.DEEP_NAVY_RAIL)
        assertEquals("#293548", CaliberVrTokens.DARK_HAIRLINE_SUBTLE)
        assertEquals("#334155", CaliberVrTokens.DARK_HAIRLINE)
        assertEquals("#64748B", CaliberVrTokens.DARK_BORDER_INTERACTIVE)
        assertEquals("#64748B", CaliberVrTokens.LIGHT_BORDER_INTERACTIVE)
        assertEquals("#C4162A", CaliberVrTokens.GARNET_ERROR)

        assertEquals("start", CaliberVrTokens.TEXT_ALIGN)
        assertEquals(400, CaliberVrTokens.BODY_FONT_WEIGHT)
        assertEquals(1.15f, CaliberVrTokens.DISPLAY_LINE_HEIGHT, 0.0001f)
        assertEquals("tabular-nums slashed-zero", CaliberVrTokens.NUMERIC_FEATURE_SETTINGS)
        assertEquals("100svh", CaliberVrTokens.MOBILE_VIEWPORT_HEIGHT_UNIT)
        assertEquals(375, CaliberVrTokens.MOBILE_REF_WIDTH_PX)
        assertEquals(320, CaliberVrTokens.MOBILE_MIN_WIDTH_PX)
        assertEquals(0, CaliberVrTokens.COLD_START_SHELL_MS)
        assertEquals(400, CaliberVrTokens.PARALLEL_FANOUT_BUDGET_MS)
        assertEquals(listOf(14f, 12.5f, 11f), CaliberVrTokens.CHROME_TEXT_SIZES_SP)
        assertEquals(listOf("L0", "L1", "L2"), CaliberVrTokens.ELEVATION_TIERS)
        assertEquals(20f, CaliberVrTokens.concentricOuterRadius(12f, 8f), 0.0001f)
        assertEquals(0f, CaliberVrTokens.concentricOuterRadius(-4f, -2f), 0.0001f)

        val usedHexes = setOf(
            CaliberVrTokens.canvasL0Hex(false),
            CaliberVrTokens.surfaceL1Hex(false),
            CaliberVrTokens.surfaceL2Hex(false),
            CaliberVrTokens.emeraldAccentHex(false),
            CaliberVrTokens.canvasL0Hex(true),
            CaliberVrTokens.surfaceL1Hex(true),
            CaliberVrTokens.surfaceL2Hex(true),
            CaliberVrTokens.emeraldAccentHex(true),
            CaliberVrTokens.TITANIUM_RAIL,
            CaliberVrTokens.DEEP_NAVY_RAIL,
            CaliberVrTokens.GARNET_ERROR,
        )
        assertTrue(usedHexes.intersect(banned).isEmpty())
    }

    @Test
    fun allTenMotionAndUxLawsEnforceContracts() {
        assertEquals(10, CaliberVrMotion.ALL_MOTION_AND_UX_LAWS.size)
        assertEquals(520f, CaliberVrMotion.ConfirmPulse.SPRING.stiffness, 0.0001f)
        assertEquals(0.72f, CaliberVrMotion.ConfirmPulse.SPRING.dampingRatio, 0.0001f)
        assertEquals(0.96f, CaliberVrMotion.ConfirmPulse.scaleFor(pressed = true, reduceMotion = false), 0.0001f)
        assertEquals(1.0f, CaliberVrMotion.ConfirmPulse.scaleFor(pressed = true, reduceMotion = true), 0.0001f)
        assertEquals(1.0f, CaliberVrMotion.ConfirmPulse.scaleFor(pressed = false, reduceMotion = false), 0.0001f)
        assertEquals(220, CaliberVrMotion.ConfirmPulse.durationMs(false))
        assertEquals(0, CaliberVrMotion.ConfirmPulse.durationMs(true))
        assertEquals(0, CaliberVrMotion.REDUCED_MOTION_MS)
        val pulsePlan = CaliberVrMotion.ConfirmPulse.plan(pressed = true, reduceMotion = false)
        assertEquals(220, pulsePlan.durationMs)
        assertEquals(0.96f, pulsePlan.targetScale, 0.0001f)
        assertEquals(1.0f, pulsePlan.targetAlpha, 0.0001f)
        val pulseReduced = CaliberVrMotion.ConfirmPulse.plan(pressed = true, reduceMotion = true)
        assertEquals(0, pulseReduced.durationMs)
        assertEquals(1.0f, pulseReduced.targetScale, 0.0001f)

        assertEquals("SharedTransitionLayout", CaliberVrMotion.SharedElementMorph.LAYOUT_API)
        assertEquals("world_card_bastion", CaliberVrMotion.SharedElementMorph.keyForWorld("bastion"))
        assertEquals(300, CaliberVrMotion.SharedElementMorph.durationMs(false))
        assertEquals(0, CaliberVrMotion.SharedElementMorph.durationMs(true))

        assertEquals(180, CaliberVrMotion.OpticalIconSwap.durationMs(false))
        assertEquals(0, CaliberVrMotion.OpticalIconSwap.durationMs(true))
        assertTrue(CaliberVrMotion.OpticalIconSwap.MIN_SCALE >= 0.8f)
        assertEquals(0.88f, CaliberVrMotion.OpticalIconSwap.scaleFor(swapping = true, reduceMotion = false), 0.0001f)
        assertEquals(1.0f, CaliberVrMotion.OpticalIconSwap.scaleFor(swapping = true, reduceMotion = true), 0.0001f)
        assertEquals(1.0f, CaliberVrMotion.OpticalIconSwap.scaleFor(swapping = false, reduceMotion = false), 0.0001f)
        assertEquals(0.72f, CaliberVrMotion.OpticalIconSwap.alphaFor(swapping = true, reduceMotion = false), 0.0001f)
        assertEquals(1.0f, CaliberVrMotion.OpticalIconSwap.alphaFor(swapping = true, reduceMotion = true), 0.0001f)
        val swapPlan = CaliberVrMotion.OpticalIconSwap.plan(swapping = true, reduceMotion = false)
        assertEquals(180, swapPlan.durationMs)
        assertEquals(0.88f, swapPlan.targetScale, 0.0001f)
        assertEquals(0.72f, swapPlan.targetAlpha, 0.0001f)
        val swapReduced = CaliberVrMotion.OpticalIconSwap.plan(swapping = true, reduceMotion = true)
        assertEquals(0, swapReduced.durationMs)
        assertEquals(1.0f, swapReduced.targetScale, 0.0001f)
        assertEquals(1.0f, swapReduced.targetAlpha, 0.0001f)

        assertEquals("#3C8527", CaliberVrTokens.PRIMARY_CTA_FILL_HEX)
        assertEquals("#FFFFFF", CaliberVrTokens.PRIMARY_CTA_TEXT_HEX)
        assertTrue(CaliberVrTokens.contrastRatio("#FFFFFF", "#3C8527") >= 4.55)
        assertTrue(CaliberVrTokens.isValidPrimaryCtaContrast("#3C8527", "#FFFFFF"))
        assertFalse(CaliberVrTokens.isValidPrimaryCtaContrast("#3C8527", "#4ADE32"))
        assertFalse(CaliberVrTokens.isValidPrimaryCtaContrast("#0F172A", "#162033"))
        assertTrue(runCatching { CaliberVrTokens.relativeLuminance("#FFF") }.isFailure)

        val d = 100f
        val r = 200f
        val expected = (0.55f * d * r) / (d + 0.55f * r)
        assertTrue(abs(CaliberVrMotion.RubberBandBoundary.dampedDisplacement(d, r) - expected) < 0.001f)
        assertTrue(abs(CaliberVrMotion.RubberBandBoundary.dampedDisplacement(-d, r) + expected) < 0.001f)
        assertEquals(0f, CaliberVrMotion.RubberBandBoundary.dampedDisplacement(0f, r), 0.0001f)
        assertEquals(0f, CaliberVrMotion.RubberBandBoundary.dampedDisplacement(d, 0f), 0.0001f)
        assertEquals(0f, CaliberVrMotion.RubberBandBoundary.dampedDisplacement(d, r, 0f), 0.0001f)
        assertEquals(0f, CaliberVrMotion.RubberBandBoundary.dampedDisplacement(Float.NaN, r), 0.0001f)
        assertEquals(0f, CaliberVrMotion.RubberBandBoundary.dampedDisplacement(d, Float.POSITIVE_INFINITY), 0.0001f)
        assertEquals(0f, CaliberVrMotion.RubberBandBoundary.dampedDisplacement(d, r, Float.NaN), 0.0001f)
        assertEquals(0.55f * r, CaliberVrMotion.RubberBandBoundary.dampedDisplacement(1e37f, r), 0.001f)
        assertEquals(-0.55f * r, CaliberVrMotion.RubberBandBoundary.dampedDisplacement(-1e37f, r), 0.001f)
        assertEquals(0f, CaliberVrMotion.RubberBandBoundary.dampedDisplacement(d, 1e30f, 1e20f), 0.0001f)

        assertEquals(260, CaliberVrMotion.MaskedDirectionalReveal.durationMs(CaliberVrMotion.RevealDirection.START, false))
        assertEquals(260, CaliberVrMotion.MaskedDirectionalReveal.durationMs(CaliberVrMotion.RevealDirection.END, false))
        assertEquals(240, CaliberVrMotion.MaskedDirectionalReveal.durationMs(CaliberVrMotion.RevealDirection.UP, false))
        assertEquals(240, CaliberVrMotion.MaskedDirectionalReveal.durationMs(CaliberVrMotion.RevealDirection.DOWN, false))
        assertEquals(0, CaliberVrMotion.MaskedDirectionalReveal.durationMs(CaliberVrMotion.RevealDirection.UP, true))

        assertEquals(0.56f, CaliberVrMotion.StagedFocusScrim.SCRIM_ALPHA, 0.0001f)
        assertFalse(CaliberVrMotion.StagedFocusScrim.supportsBlur(30))
        assertTrue(CaliberVrMotion.StagedFocusScrim.supportsBlur(31))
        assertEquals(12f, CaliberVrMotion.StagedFocusScrim.blurRadiusDp(31, false), 0.0001f)
        assertEquals(0f, CaliberVrMotion.StagedFocusScrim.blurRadiusDp(31, true), 0.0001f)
        assertEquals(0f, CaliberVrMotion.StagedFocusScrim.blurRadiusDp(29, false), 0.0001f)

        assertEquals(0, CaliberVrMotion.FrequencyZeroGate.resolveDurationMs(180, highFrequency = true, reduceMotion = false))
        assertEquals(0, CaliberVrMotion.FrequencyZeroGate.resolveDurationMs(180, highFrequency = false, reduceMotion = true))
        assertEquals(0, CaliberVrMotion.FrequencyZeroGate.resolveDurationMs(0, highFrequency = false, reduceMotion = false))
        assertEquals(180, CaliberVrMotion.FrequencyZeroGate.resolveDurationMs(180, highFrequency = false, reduceMotion = false))

        assertEquals(48f, CaliberVrMotion.FittsHitTargetGuard.enforceAndroidDp(32f), 0.0001f)
        assertEquals(48f, CaliberVrMotion.FittsHitTargetGuard.enforceAndroidDp(Float.NaN), 0.0001f)
        assertEquals(64f, CaliberVrMotion.FittsHitTargetGuard.enforceAndroidDp(64f), 0.0001f)
        assertEquals(48f, CaliberVrMotion.FittsHitTargetGuard.IOS_MIN_PT, 0.0001f)
        assertEquals(40f, CaliberVrMotion.FittsHitTargetGuard.WEB_MIN_PX, 0.0001f)
        assertEquals(36f, CaliberVrMotion.FittsHitTargetGuard.DESKTOP_MIN_PX, 0.0001f)

        CaliberVrMotion.HicksProgressiveDisclosure.requireSinglePrimaryCta(0)
        CaliberVrMotion.HicksProgressiveDisclosure.requireSinglePrimaryCta(1)
        assertTrue(runCatching { CaliberVrMotion.HicksProgressiveDisclosure.requireSinglePrimaryCta(2) }.isFailure)
        assertTrue(runCatching { CaliberVrMotion.HicksProgressiveDisclosure.requireSinglePrimaryCta(-1) }.isFailure)

        assertTrue(CaliberVrMotion.DohertyFlowBudget.isWithinBudget(0, 0))
        assertTrue(CaliberVrMotion.DohertyFlowBudget.isWithinBudget(100, 400))
        assertFalse(CaliberVrMotion.DohertyFlowBudget.isWithinBudget(101, 400))
        assertFalse(CaliberVrMotion.DohertyFlowBudget.isWithinBudget(50, 401))
        assertFalse(CaliberVrMotion.DohertyFlowBudget.isWithinBudget(-1, 100))
        assertFalse(CaliberVrMotion.DohertyFlowBudget.isWithinBudget(80, 40))
    }

    @Test
    fun allTwelveComponentsCoverAllEightStatesInLightAndDarkModes() {
        val darkSpecs = CaliberVrKitRegistry.buildAllSpecs(darkTheme = true, reduceMotion = false)
        val lightSpecs = CaliberVrKitRegistry.buildAllSpecs(darkTheme = false, reduceMotion = false)
        assertEquals(12, darkSpecs.size)
        assertEquals(12, lightSpecs.size)
        assertEquals(8, CaliberComponentState.entries.size)

        val expectedNames = setOf(
            "CaliberSquircleBadge",
            "CaliberActionButton",
            "CaliberCalmPill",
            "CaliberCardSurface",
            "CaliberSharedModalSheet",
            "CaliberSegmentedSwitch",
            "CaliberStatusIndicator",
            "CaliberDisclosurePanel",
            "CaliberToastBanner",
            "CaliberSearchCommandBar",
            "CaliberMetricTile",
            "CaliberEmptyErrorState",
        )
        assertEquals(expectedNames, darkSpecs.map { it.componentName }.toSet())

        for (spec in darkSpecs) {
            assertEquals(8, spec.states.size)
            assertEquals(48f, spec.minHitTargetDp, 0.0001f)
            assertTrue(spec.maxPrimaryCtas in 0..1)
            assertEquals("#4ADE32", spec.accentHex)
            assertEquals("#1E293B", spec.surfaceL2Hex)
            assertEquals(CaliberComponentState.entries.toSet(), spec.states.keys)
            val err = spec.states.getValue(CaliberComponentState.ERROR)
            assertEquals("#C4162A", err.containerHex)
            assertEquals("#64748B", err.borderHex)
            assertEquals("#FFFFFF", err.contentHex)
            assertEquals(0, spec.states.getValue(CaliberComponentState.DISABLED).motionMs)
        }
        for (spec in lightSpecs) {
            assertEquals(8, spec.states.size)
            assertEquals("#3C8527", spec.accentHex)
            assertEquals("#E2E8F0", spec.surfaceL2Hex)
            assertEquals("#FFFFFF", spec.states.getValue(CaliberComponentState.ACTIVE).contentHex)
        }

        val metric = CaliberVrKitRegistry.resolveStateVisual(
            CaliberComponentKind.METRIC_TILE,
            CaliberComponentState.DEFAULT,
            darkTheme = true,
            reduceMotion = false,
        )
        assertEquals(0, metric.motionMs)
        val metricSpec = CaliberVrKitRegistry.buildSpec(CaliberComponentKind.METRIC_TILE)
        assertEquals("tabular-nums slashed-zero", metricSpec.numericFormat)

        val modal = CaliberVrKitRegistry.resolveStateVisual(
            CaliberComponentKind.SHARED_MODAL_SHEET,
            CaliberComponentState.DEFAULT,
            darkTheme = true,
            reduceMotion = false,
        )
        assertEquals(300, modal.motionMs)
        val modalReduced = CaliberVrKitRegistry.resolveStateVisual(
            CaliberComponentKind.SHARED_MODAL_SHEET,
            CaliberComponentState.DEFAULT,
            darkTheme = true,
            reduceMotion = true,
        )
        assertEquals(0, modalReduced.motionMs)
        assertEquals("error", CaliberComponentState.ERROR.token)
        assertEquals("#0F172A", CaliberVrKitRegistry.resolveStateVisual(CaliberComponentKind.ACTION_BUTTON, CaliberComponentState.ACTIVE, darkTheme = true).contentHex)
    }
}
