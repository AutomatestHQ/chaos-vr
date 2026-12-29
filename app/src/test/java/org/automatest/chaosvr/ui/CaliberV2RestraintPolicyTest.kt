// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.pow

/**
 * Caliber v2.0 Mature Visual Restraint contract test (#70):
 *  - 3-size chrome typography scale (14sp / 12.5sp / 11sp), no setTextSize bypasses
 *  - Calm #162033 / #1E293B surfaces & #293548 / #334155 decorative hairlines
 *  - Neutral #64748B SC 1.4.11 interactive borders
 *  - Voxel Emerald #3C8527 reserved strictly for primary CTAs (never #4ADE32 text on #3C8527)
 */
class CaliberV2RestraintPolicyTest {
    private val allowedChromeSizes = setOf("14f", "12.5f", "11f")
    private val textSizeAssignRegex = Regex("""textSize\s*=\s*([^\s,\)]+)""")
    private val setTextSizeRegex = Regex("""setTextSize\s*\(""")
    private val emeraldHexRegex = Regex("""#3C8527|0x(?:FF)?3C8527""", RegexOption.IGNORE_CASE)
    private val emeraldRgbRegex = Regex(
        """(?:Color\.rgb|Color\.argb)\s*\([^)]*(?:60|0x3C)\s*,\s*(?:133|0x85)\s*,\s*(?:39|0x27)\s*\)""",
        RegexOption.IGNORE_CASE,
    )
    private val xmlCommentRegex = Regex("""<!--[\s\S]*?-->""")

    /**
     * Single-pass Kotlin comment stripper preserving string literals (escaped & raw triple-quoted)
     * and supporting nested block comments.
     */
    private fun stripKotlinComments(src: String): String {
        val out = StringBuilder(src.length)
        var i = 0
        val n = src.length
        while (i < n) {
            when {
                src.startsWith("\"\"\"", i) -> {
                    out.append("\"\"\"")
                    i += 3
                    while (i < n && !src.startsWith("\"\"\"", i)) {
                        out.append(src[i++])
                    }
                    if (i < n) {
                        out.append("\"\"\"")
                        i += 3
                    }
                }
                src[i] == '"' -> {
                    out.append(src[i++])
                    while (i < n) {
                        val c = src[i++]
                        out.append(c)
                        if (c == '\\' && i < n) {
                            out.append(src[i++])
                        } else if (c == '"') {
                            break
                        }
                    }
                }
                src.startsWith("//", i) -> {
                    i += 2
                    while (i < n && src[i] != '\n') i++
                }
                src.startsWith("/*", i) -> {
                    i += 2
                    var depth = 1
                    while (i < n && depth > 0) {
                        when {
                            src.startsWith("/*", i) -> {
                                depth++
                                i += 2
                            }
                            src.startsWith("*/", i) -> {
                                depth--
                                i += 2
                            }
                            else -> i++
                        }
                    }
                }
                else -> out.append(src[i++])
            }
        }
        return out.toString()
    }

    private fun readUiCode(name: String): String =
        stripKotlinComments(File("src/main/java/org/automatest/chaosvr/ui/$name").readText())

    private fun sliceBetween(src: String, start: String, end: String, label: String): String {
        val sIdx = src.indexOf(start)
        assertTrue("Missing start delimiter for $label: $start", sIdx >= 0)
        val contentStart = sIdx + start.length
        val eIdx = src.indexOf(end, contentStart)
        assertTrue("Missing end delimiter for $label: $end", eIdx >= 0)
        return src.substring(contentStart, eIdx)
    }

    private fun relLuminance(hex: String): Double {
        val clean = hex.removePrefix("#")
        fun ch(offset: Int): Double {
            val srgb = clean.substring(offset, offset + 2).toInt(16) / 255.0
            return if (srgb <= 0.03928) srgb / 12.92 else ((srgb + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * ch(0) + 0.7152 * ch(2) + 0.0722 * ch(4)
    }

    private fun contrast(fg: String, bg: String): Double {
        val l1 = relLuminance(fg)
        val l2 = relLuminance(bg)
        val hi = maxOf(l1, l2)
        val lo = minOf(l1, l2)
        return (hi + 0.05) / (lo + 0.05)
    }

    @Test
    fun commentStripperHandlesStringsAndNestedComments() {
        val sample = """
            val url = "https://example.com/a/*b*/"
            val raw = ${"\"\"\""}// keep /* keep */${"\"\"\""}
            // /* ignored line comment
            /* outer /* nested */ still comment */ val kept = 1
        """.trimIndent()
        val stripped = stripKotlinComments(sample)
        assertTrue(stripped.contains("https://example.com/a/*b*/"))
        assertTrue(stripped.contains("// keep /* keep */"))
        assertTrue(stripped.contains("val kept = 1"))
        assertFalse(stripped.contains("ignored line comment"))
        assertFalse(stripped.contains("still comment"))
    }

    @Test
    fun allTargetChromeTypographySnapsToThreeSizeScale() {
        val files = listOf("KidHubOverlay.kt", "ParentDrawerView.kt", "BastionHudView.kt", "CompanionPairDialog.kt")
        for (file in files) {
            val src = readUiCode(file)
            assertFalse("Unexpected setTextSize() bypass in $file", setTextSizeRegex.containsMatchIn(src))
            val matches = textSizeAssignRegex.findAll(src).map { it.groupValues[1].lowercase() }.toList()
            assertTrue("Expected textSize declarations in $file", matches.isNotEmpty())
            val invalid = matches.filter { it !in allowedChromeSizes }
            assertEquals("Off-scale textSize in $file: $invalid", emptyList<String>(), invalid)
        }
    }

    @Test
    fun neutralSurfacesAndRestrainedEmeraldCtaAcrossTargetViews() {
        val hub = readUiCode("KidHubOverlay.kt")
        val parent = readUiCode("ParentDrawerView.kt")
        val bastion = readUiCode("BastionHudView.kt")

        // No non-standard legacy green/navy washes or RGB/resource emerald bypasses
        for ((name, src) in listOf("KidHubOverlay.kt" to hub, "ParentDrawerView.kt" to parent, "BastionHudView.kt" to bastion)) {
            for (bannedWash in listOf("#1E3A2A", "#25601B", "#00335C")) {
                assertFalse("Unexpected wash $bannedWash in $name", src.contains(bannedWash, ignoreCase = true))
            }
            assertFalse("Unexpected RGB emerald bypass in $name", emeraldRgbRegex.containsMatchIn(src))
            assertFalse("Unexpected voxel_emerald_primary ref in $name", src.contains("voxel_emerald_primary"))
        }

        // Single #3C8527 primary CTA fill per surface, bound specifically to primary CTAs with #FFFFFF text
        assertEquals(1, emeraldHexRegex.findAll(hub).count())
        assertEquals(1, emeraldHexRegex.findAll(parent).count())
        assertEquals(1, emeraldHexRegex.findAll(bastion).count())

        val playVrBlock = sliceBetween(hub, "playVrBtn = TextView(context).apply {", "setOnClickListener", "playVrBtn")
        assertTrue(playVrBlock.contains("#3C8527", ignoreCase = true))
        assertTrue(playVrBlock.contains("setTextColor(Color.parseColor(\"#FFFFFF\"))", ignoreCase = true))
        assertFalse(playVrBlock.contains("setTextColor(Color.parseColor(\"#4ADE32\"))", ignoreCase = true))

        val restBtnBlock = sliceBetween(parent, "val restBtn = makeBtn(", "val closeBtn =", "restBtn")
        assertTrue(restBtnBlock.contains("#3C8527", ignoreCase = true))
        val makeBtnBlock = sliceBetween(parent, "private fun makeBtn(", "setOnClickListener", "makeBtn")
        assertTrue(makeBtnBlock.contains("setTextColor(Color.parseColor(\"#FFFFFF\"))", ignoreCase = true))
        assertFalse(makeBtnBlock.contains("#4ADE32", ignoreCase = true))

        val actionBtnBlock = sliceBetween(bastion, "val actionBtn = TextView(context).apply {", "setOnTouchListener", "actionBtn")
        assertTrue(actionBtnBlock.contains("#3C8527", ignoreCase = true))
        assertTrue(actionBtnBlock.contains("setTextColor(Color.parseColor(\"#FFFFFF\"))", ignoreCase = true))
        assertFalse(actionBtnBlock.contains("setTextColor(Color.parseColor(\"#4ADE32\"))", ignoreCase = true))

        // makeSmallBtn never gets emerald text and retains neutral #64748B interactive border
        val smallBtnBlock = sliceBetween(hub, "private fun makeSmallBtn(", "setOnClickListener", "makeSmallBtn")
        assertTrue(smallBtnBlock.contains("setTextColor(Color.parseColor(\"#FFFFFF\"))", ignoreCase = true))
        assertTrue(smallBtnBlock.contains("\"#64748B\""))

        // Per-container decorative 1dp hairlines (zero neon wrapper boxes)
        val brandStackBlock = sliceBetween(hub, "val brandStack = LinearLayout(context).apply {", "val appTitle =", "brandStack")
        assertTrue(brandStackBlock.contains("\"#293548\""))
        assertFalse(brandStackBlock.contains("#4ADE32", ignoreCase = true))

        val hintBannerBlock = sliceBetween(hub, "hintBanner = TextView(context).apply {", "hintDismissBtn =", "hintBanner")
        assertTrue(hintBannerBlock.contains("\"#334155\""))
        assertFalse(hintBannerBlock.contains("#4ADE32", ignoreCase = true))

        val activeDlBannerBlock = sliceBetween(hub, "activeDownloadsBanner = TextView(context).apply {", "val activeDownloadsDismissBtn =", "activeDownloadsBanner")
        assertTrue(activeDlBannerBlock.contains("\"#334155\""))
        assertFalse(activeDlBannerBlock.contains("#4ADE32", ignoreCase = true))

        val compStatusExpBlock = sliceBetween(hub, "companionStatusExp = TextView(context).apply {", "val expRefresh =", "companionStatusExp")
        assertTrue(compStatusExpBlock.contains("\"#293548\""))
        assertFalse(compStatusExpBlock.contains("#4ADE32", ignoreCase = true))

        val enjoyCardBlock = sliceBetween(hub, "val enjoyCard = LinearLayout(context).apply {", "val enjoyHeader =", "enjoyCard")
        assertTrue(enjoyCardBlock.contains("\"#293548\""))
        assertFalse(enjoyCardBlock.contains("#4ADE32", ignoreCase = true))

        val timelinePillBlock = sliceBetween(hub, "val timelinePill = LinearLayout(context).apply {", "val transportRow =", "timelinePill")
        assertTrue(timelinePillBlock.contains("\"#293548\""))
        assertFalse(timelinePillBlock.contains("#4ADE32", ignoreCase = true))

        val localCardBlock = sliceBetween(hub, "val localCard = LinearLayout(context).apply {", "val thumbView =", "localCard")
        assertTrue(localCardBlock.contains("\"#334155\""))
        assertFalse(localCardBlock.contains("#4ADE32", ignoreCase = true))
        assertFalse(hub.contains("localCard.background ="))

        val parentCardBlock = sliceBetween(parent, "val card = LinearLayout(context).apply {", "val headerRow =", "parentCard")
        assertTrue(parentCardBlock.contains("\"#334155\""))
        assertFalse(parentCardBlock.contains("#4ADE32", ignoreCase = true))

        val statsCardBlock = sliceBetween(bastion, "val statsCard = LinearLayout(context).apply {", "statsView =", "statsCard")
        assertTrue(statsCardBlock.contains("\"#293548\""))
        assertFalse(statsCardBlock.contains("#4ADE32", ignoreCase = true))

        // Interactive SC 1.4.11 neutral #64748B border preserved on controls
        assertTrue(sliceBetween(hub, "private fun styleTab(", "private fun styleToggle(", "styleTab").contains("\"#64748B\""))
        assertTrue(sliceBetween(hub, "private fun styleToggle(", "private fun makeCloseBtn(", "styleToggle").contains("\"#64748B\""))
        assertTrue(sliceBetween(hub, "viewModeBtn.background =", "styleToggle(", "viewModeBtn").contains("\"#64748B\""))
        assertTrue(sliceBetween(hub, "private fun makeCloseBtn(", "setOnClickListener", "makeCloseBtn").contains("strokeHex, 20f, 1f)"))
        for (id in listOf("hint_dismiss_btn", "active_downloads_dismiss_btn", "look_panel_close_btn", "exp_panel_close_btn", "enjoy_panel_close_btn")) {
            assertTrue("Missing #64748B on $id", hub.contains("makeCloseBtn(\"$id\", \"#64748B\")"))
        }
        assertTrue(sliceBetween(hub, "reclineBtn = makePill(", "stereoBtn =", "reclineBtn").contains("\"#CBD5E1\""))
        assertTrue(sliceBetween(parent, "val closeXBtn =", "setOnClickListener", "closeXBtn").contains("\"#64748B\""))
        assertTrue(sliceBetween(parent, "exitVrBtn =", "val restBtn =", "exitVrBtn").contains("\"#64748B\""))
        val closeBtnBlock = sliceBetween(parent, "val closeBtn =", "actionsRow.addView", "closeBtn")
        assertTrue(closeBtnBlock.contains("\"#64748B\""))
        assertFalse(closeBtnBlock.contains("\"#FFFFFF\"", ignoreCase = true))
        assertTrue(sliceBetween(parent, "gazeRecenterBtn.background =", "capButtons.forEach", "gazeRecenterBtn").contains("\"#64748B\""))
        assertTrue(sliceBetween(parent, "capButtons.forEach", "private fun makeControlRow", "capButtons").contains("\"#64748B\""))
        assertTrue(sliceBetween(bastion, "val unlockBtn =", "setOnTouchListener", "unlockBtn").contains("\"#64748B\""))
        assertTrue(sliceBetween(bastion, "private fun highlightSlot(", "private fun makeSlotBtn", "highlightSlot").contains("\"#64748B\""))

        // Experience card badges stay single-line ellipsized regardless of property order
        val badgeBlocks = Regex("""val badgeView = TextView\(context\)\.apply \{([^}]*)\}""").findAll(hub).map { it.groupValues[1] }.toList()
        assertEquals(2, badgeBlocks.size)
        for (block in badgeBlocks) {
            assertTrue("badgeView missing maxLines = 1", block.contains("maxLines = 1"))
            assertTrue("badgeView missing TruncateAt.END", block.contains("TruncateAt.END"))
        }

        // Progress bar tracks use calm #334155 (>= 5:1 against #4ADE32 fill) on all 3 progress bars
        val trackTintRegex = Regex("""ColorStateList\.valueOf\(Color\.parseColor\("#334155"\)\)""")
        assertEquals(2, trackTintRegex.findAll(hub).count())
        assertEquals(1, trackTintRegex.findAll(bastion).count())

        // #4ADE32 text must never sit on #3C8527 (2.58:1 fail)
        assertTrue(contrast("#4ADE32", "#3C8527") < 3.0)
    }

    @Test
    fun caliberV2StragglersAndAsyncDeckStatContractsHold() {
        val pair = readUiCode("CompanionPairDialog.kt")
        assertFalse(pair.contains("AlertDialog"))
        assertTrue(pair.contains("Dialog(context)"))
        assertTrue(pair.contains("\"#162033\""))
        assertTrue(pair.contains("\"#64748B\""))
        assertTrue(pair.contains("\"#CBD5E1\""))
        assertTrue(pair.contains("\"#1E293B\""))
        assertTrue(pair.contains("\"companion_pair_close_x\""))
        assertTrue(pair.contains("\"✕\""))
        assertEquals(1, emeraldHexRegex.findAll(pair).count())
        val connectBlock = sliceBetween(pair, "val connectBtn =", "actionsRow.addView", "connectBtn")
        assertTrue(connectBlock.contains("\"#3C8527\""))
        val btnHelper = sliceBetween(pair, "fun makeActionBtn(", "val actionsRow =", "makeActionBtn")
        assertTrue(btnHelper.contains("setTextColor(Color.parseColor(\"#FFFFFF\"))"))
        assertTrue(btnHelper.contains("\"#64748B\""))

        val worldCard = readUiCode("WorldCardView.kt")
        assertTrue(worldCard.contains("textSize = 12.5f * density"))
        assertTrue(worldCard.contains("textSize = 11f * density"))
        assertTrue(worldCard.contains("if (selectedWorld) 2f else 1.5f"))
        assertFalse(worldCard.contains("3.4f"))
        assertTrue(worldCard.contains("\"#4ADE32\""))

        val shield = readUiCode("TouchShieldRingView.kt")
        assertTrue(shield.contains("textSize = 14f * density"))
        assertTrue(shield.contains("textSize = 11f * density"))

        val thumbs = readUiCode("MediaThumbnailLoader.kt")
        val thumbSizes = textSizeAssignRegex.findAll(thumbs).map { it.groupValues[1].lowercase() }.toList()
        assertEquals(listOf("14f", "11f", "12.5f"), thumbSizes)

        val main = stripKotlinComments(File("src/main/java/org/automatest/chaosvr/MainActivity.kt").readText())
        val launchFn = sliceBetween(main, "private fun launchDeckLibraryEntry(", "private fun dispatchCardooDoubleTap()", "launchDeckLibraryEntry")
        assertTrue(launchFn.contains("checkLocalReadyAsync("))
        assertFalse(launchFn.contains(".isFile"))
        assertFalse(launchFn.contains(".length()"))
        val helperFn = sliceBetween(main, "private fun checkLocalReadyAsync(", "private fun launchDeckLibraryEntry(", "checkLocalReadyAsync")
        assertTrue(helperFn.contains("statPool.execute"))
        assertTrue(helperFn.contains("session.isVrMode && !session.parentDrawerOpen"))
        assertTrue(helperFn.contains("session.diegeticMenuOpen"))
        assertTrue(helperFn.contains("RejectedExecutionException"))
        val pairFull = readUiCode("CompanionPairDialog.kt")
        assertTrue(pairFull.contains("ScrollView(context)"))
        assertTrue(pairFull.contains("errorView.visibility = View.VISIBLE"))
        assertTrue(pairFull.contains("SOFT_INPUT_ADJUST_RESIZE"))
        assertTrue(pairFull.contains("addTextChangedListener"))
        assertTrue(sliceBetween(pairFull, "val closeBtn =", "titleRow.addView", "closeBtn").contains("isFocusable = true"))
        assertTrue(worldCard.contains("tagPaint.breakText("))
        assertTrue(worldCard.contains("isHighSurrogate()"))
        assertTrue(thumbs.contains("paint.breakText("))
        assertTrue(thumbs.contains("isHighSurrogate()"))
        val nextPageBlock = sliceBetween(main, "CardooInputRouter.CardooCommand.DeckNextPage -> {", "CardooInputRouter.CardooCommand.DeckPrevPage -> {", "DeckNextPage")
        assertTrue(nextPageBlock.contains("deckLaunchEpoch.incrementAndGet()"))
        val prevPageBlock = sliceBetween(main, "CardooInputRouter.CardooCommand.DeckPrevPage -> {", "CardooInputRouter.CardooCommand.DeckSelectGazed -> {", "DeckPrevPage")
        assertTrue(prevPageBlock.contains("deckLaunchEpoch.incrementAndGet()"))
        val activateBlock = sliceBetween(main, "private fun activateDeckTile(", "CardooInputRouter.DECK_TILE_LOOK -> {", "activateDeckTile")
        assertTrue(activateBlock.contains("deckLaunchEpoch.incrementAndGet()"))
        val router = stripKotlinComments(File("src/main/java/org/automatest/chaosvr/media/CardooInputRouter.kt").readText())
        assertFalse(router.contains("ToggleCinemaViewMode"))
    }

    @Test
    fun colorsXmlAndContrastThresholdsMeetCaliberV2() {
        val colorsXml = File("src/main/res/values/colors.xml")
            .readText()
            .replace(xmlCommentRegex, "")
            .uppercase()
        for (req in listOf("#0F172A", "#162033", "#1E293B", "#293548", "#334155", "#64748B", "#FFFFFF", "#3C8527", "#4ADE32")) {
            assertTrue("Missing $req in colors.xml", colorsXml.contains(req))
        }

        // WCAG 2.2 SC 1.4.3 text contrast >= 4.5:1
        assertTrue(contrast("#FFFFFF", "#3C8527") >= 4.5)
        assertTrue(contrast("#FFFFFF", "#C4162A") >= 4.5)
        assertTrue(contrast("#4ADE32", "#0F172A") >= 7.0)
        assertTrue(contrast("#4ADE32", "#162033") >= 7.0)
        assertTrue(contrast("#4ADE32", "#1E293B") >= 7.0)
        assertTrue(contrast("#4ADE32", "#334155") >= 4.5)
        assertTrue(contrast("#CBD5E1", "#162033") >= 7.0)
        assertTrue(contrast("#CBD5E1", "#1E293B") >= 7.0)

        // WCAG 2.2 SC 1.4.11 non-text interactive border contrast >= 3.0:1
        assertTrue(contrast("#64748B", "#0F172A") >= 3.0)
        assertTrue(contrast("#64748B", "#162033") >= 3.0)
        assertTrue(contrast("#64748B", "#1E293B") >= 3.0)
    }
}
