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
    private val textSizeRegex = Regex("""textSize\s*=\s*([0-9]+(?:\.[0-9]+)?f)""")
    private val blockCommentRegex = Regex("""/\*[\s\S]*?\*/""")
    private val lineCommentRegex = Regex("""//.*$""", RegexOption.MULTILINE)
    private val emeraldHexRegex = Regex("""#3C8527""", RegexOption.IGNORE_CASE)
    private val emeraldRgbRegex = Regex("""(?:Color\.rgb|Color\.argb)\s*\([^)]*60\s*,\s*133\s*,\s*39\s*\)""")

    private fun readUiCode(name: String): String {
        val raw = File("src/main/java/org/automatest/chaosvr/ui/$name").readText()
        return raw.replace(blockCommentRegex, "").replace(lineCommentRegex, "")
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
    fun allTargetChromeTypographySnapsToThreeSizeScale() {
        val files = listOf("KidHubOverlay.kt", "ParentDrawerView.kt", "BastionHudView.kt")
        for (file in files) {
            val src = readUiCode(file)
            assertFalse("Unexpected setTextSize() bypass in $file", src.contains("setTextSize("))
            val matches = textSizeRegex.findAll(src).map { it.groupValues[1] }.toList()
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

        val playVrBlock = hub.substringAfter("playVrBtn = TextView(context).apply {").substringBefore("setOnClickListener")
        assertTrue(playVrBlock.contains("#3C8527", ignoreCase = true))
        assertTrue(playVrBlock.contains("setTextColor(Color.parseColor(\"#FFFFFF\"))", ignoreCase = true))
        assertFalse(playVrBlock.contains("setTextColor(Color.parseColor(\"#4ADE32\"))", ignoreCase = true))

        val restBtnBlock = parent.substringAfter("val restBtn = makeBtn(").substringBefore("}")
        assertTrue(restBtnBlock.contains("#3C8527", ignoreCase = true))
        val makeBtnBlock = parent.substringAfter("private fun makeBtn(").substringBefore("setOnClickListener")
        assertTrue(makeBtnBlock.contains("setTextColor(Color.parseColor(\"#FFFFFF\"))", ignoreCase = true))
        assertFalse(makeBtnBlock.contains("#4ADE32", ignoreCase = true))

        val actionBtnBlock = bastion.substringAfter("val actionBtn = TextView(context).apply {").substringBefore("setOnTouchListener")
        assertTrue(actionBtnBlock.contains("#3C8527", ignoreCase = true))
        assertTrue(actionBtnBlock.contains("setTextColor(Color.parseColor(\"#FFFFFF\"))", ignoreCase = true))
        assertFalse(actionBtnBlock.contains("setTextColor(Color.parseColor(\"#4ADE32\"))", ignoreCase = true))

        // makeSmallBtn never gets emerald text
        val smallBtnBlock = hub.substringAfter("private fun makeSmallBtn(").substringBefore("setOnClickListener")
        assertTrue(smallBtnBlock.contains("setTextColor(Color.parseColor(\"#FFFFFF\"))", ignoreCase = true))
        assertTrue(smallBtnBlock.contains("\"#64748B\""))

        // Decorative hairlines on container cards/banners; no neon wrapper boxes on non-interactive localCard / ParentDrawer card
        assertTrue(hub.contains("\"#293548\""))
        assertTrue(hub.contains("\"#334155\""))
        val localCardLine = hub.lines().first { it.contains("background = roundCard(Color.parseColor(\"#162033\"), \"#334155\", 10f, 1f)") }
        assertFalse(localCardLine.contains("#4ADE32", ignoreCase = true))
        assertFalse(parent.contains("setStroke((2.5f * density).toInt(), Color.parseColor(\"#4ADE32\"))", ignoreCase = true))
        assertTrue(parent.contains("\"#334155\""))
        assertFalse(parent.contains("makeBtn(\"LOCK & CLOSE\", \"#0F172A\", \"#FFFFFF\"", ignoreCase = true))
        assertTrue(bastion.contains("\"#293548\""))

        // Interactive SC 1.4.11 neutral #64748B border preserved on controls
        assertTrue(hub.substringAfter("private fun styleTab(").substringBefore("private fun styleToggle(").contains("\"#64748B\""))
        assertTrue(hub.substringAfter("private fun styleToggle(").substringBefore("private fun makeCloseBtn(").contains("\"#64748B\""))
        assertTrue(hub.substringAfter("viewModeBtn.background =").substringBefore("styleToggle(").contains("\"#64748B\""))
        assertTrue(parent.substringAfter("val closeXBtn =").substringBefore("setOnClickListener").contains("\"#64748B\""))
        assertTrue(parent.substringAfter("exitVrBtn =").substringBefore("val restBtn").contains("\"#64748B\""))
        assertTrue(parent.substringAfter("val closeBtn =").substringBefore("actionsRow.addView").contains("\"#64748B\""))
        assertTrue(parent.substringAfter("gazeRecenterBtn.background =").substringBefore("capButtons.forEach").contains("\"#64748B\""))
        assertTrue(parent.substringAfter("capButtons.forEach").substringBefore("private fun makeControlRow").contains("\"#64748B\""))
        assertTrue(hub.substringAfter("private fun makeCloseBtn(").substringBefore("setOnClickListener").contains("strokeHex"))
        assertTrue(hub.contains("makeCloseBtn(\"hint_dismiss_btn\", \"#64748B\")"))
        assertTrue(hub.contains("makeCloseBtn(\"active_downloads_dismiss_btn\", \"#64748B\")"))
        assertTrue(hub.contains("makeCloseBtn(\"look_panel_close_btn\", \"#64748B\")"))
        assertTrue(hub.contains("makeCloseBtn(\"exp_panel_close_btn\", \"#64748B\")"))
        assertTrue(hub.contains("makeCloseBtn(\"enjoy_panel_close_btn\", \"#64748B\")"))
        assertTrue(bastion.substringAfter("val unlockBtn =").substringBefore("setOnTouchListener").contains("\"#64748B\""))
        assertTrue(bastion.substringAfter("private fun highlightSlot(").substringBefore("private fun makeSlotBtn").contains("\"#64748B\""))

        // Experience card badges stay single-line ellipsized so 11sp never inflates card height
        val badgeCount = Regex("""val badgeView = TextView\(context\)\.apply \{[^}]*maxLines = 1[^}]*TruncateAt\.END[^}]*\}""", RegexOption.DOT_MATCHES_ALL)
            .findAll(hub).count()
        assertEquals(2, badgeCount)

        // Progress bar tracks use calm #334155 (>= 5:1 against #4ADE32 fill)
        assertTrue(hub.contains("ColorStateList.valueOf(Color.parseColor(\"#334155\"))"))
        assertTrue(bastion.contains("ColorStateList.valueOf(Color.parseColor(\"#334155\"))"))

        // #4ADE32 text must never sit on #3C8527 (2.58:1 fail)
        assertTrue(contrast("#4ADE32", "#3C8527") < 3.0)
    }

    @Test
    fun colorsXmlAndContrastThresholdsMeetCaliberV2() {
        val colorsXml = File("src/main/res/values/colors.xml").readText().uppercase()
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
