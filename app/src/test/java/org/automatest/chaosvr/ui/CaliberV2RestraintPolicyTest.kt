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
 *  - 3-size chrome typography scale (14sp / 12.5sp / 11sp)
 *  - Calm #162033 / #1E293B surfaces & #293548 / #334155 decorative hairlines
 *  - Neutral #64748B SC 1.4.11 interactive borders
 *  - Voxel Emerald #3C8527 reserved strictly for primary CTA (never #4ADE32 text on #3C8527)
 */
class CaliberV2RestraintPolicyTest {
    private val allowedChromeSizes = setOf("14f", "12.5f", "11f")
    private val textSizeRegex = Regex("""textSize\s*=\s*([0-9]+(?:\.[0-9]+)?f)""")
    private val emeraldFillRegex = Regex("""#3C8527""")

    private fun readUi(name: String): String =
        File("src/main/java/org/automatest/chaosvr/ui/$name").readText()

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
            val src = readUi(file)
            val matches = textSizeRegex.findAll(src).map { it.groupValues[1] }.toList()
            assertTrue("Expected textSize declarations in $file", matches.isNotEmpty())
            val invalid = matches.filter { it !in allowedChromeSizes }
            assertEquals("Off-scale textSize in $file: $invalid", emptyList<String>(), invalid)
        }
    }

    @Test
    fun neutralSurfacesAndRestrainedEmeraldCtaAcrossTargetViews() {
        val hub = readUi("KidHubOverlay.kt")
        val parent = readUi("ParentDrawerView.kt")
        val bastion = readUi("BastionHudView.kt")

        // No non-standard legacy green/navy washes
        for (bannedWash in listOf("#1E3A2A", "#25601B", "#00335C")) {
            assertFalse("Unexpected wash $bannedWash in KidHubOverlay.kt", hub.contains(bannedWash))
            assertFalse("Unexpected wash $bannedWash in ParentDrawerView.kt", parent.contains(bannedWash))
            assertFalse("Unexpected wash $bannedWash in BastionHudView.kt", bastion.contains(bannedWash))
        }

        // Single #3C8527 primary CTA fill per surface (playVrBtn, restBtn, actionBtn)
        assertEquals(1, emeraldFillRegex.findAll(hub).count())
        assertEquals(1, emeraldFillRegex.findAll(parent).count())
        assertEquals(1, emeraldFillRegex.findAll(bastion).count())

        // Decorative hairlines on container cards/banners (zero neon wrapper boxes)
        assertTrue(hub.contains("roundCard(Color.argb(220, 22, 32, 51), \"#293548\", 16f, 1f)"))
        assertTrue(hub.contains("roundCard(Color.argb(230, 22, 32, 51), \"#334155\", 14f, 1f)"))
        assertTrue(hub.contains("roundCard(Color.argb(235, 22, 32, 51), \"#334155\", 12f, 1f)"))
        assertTrue(hub.contains("roundCard(Color.argb(225, 22, 32, 51), \"#293548\", 14f, 1f)"))
        assertTrue(hub.contains("roundCard(Color.argb(225, 22, 32, 51), \"#293548\", 16f, 1f)"))
        assertTrue(hub.contains("roundCard(Color.parseColor(\"#162033\"), \"#293548\", 18f, 1f)"))
        assertTrue(parent.contains("setStroke((1f * density).toInt(), Color.parseColor(\"#334155\"))"))
        assertTrue(bastion.contains("setStroke((1f * density).toInt(), Color.parseColor(\"#293548\"))"))

        // ParentDrawer card & neutral buttons never use #4ADE32 wrapper or #FFFFFF loud close border
        assertFalse(parent.contains("setStroke((2.5f * density).toInt(), Color.parseColor(\"#4ADE32\"))"))
        assertFalse(parent.contains("makeBtn(\"LOCK & CLOSE\", \"#0F172A\", \"#FFFFFF\""))

        // #4ADE32 text must never sit on #3C8527 (2.58:1 fail)
        assertTrue(contrast("#4ADE32", "#3C8527") < 3.0)
        val primaryCtaBlock = hub.substringAfter("playVrBtn = TextView(context).apply {").substringBefore("}")
        assertTrue(primaryCtaBlock.contains("\"#FFFFFF\""))
        assertFalse(primaryCtaBlock.contains("setTextColor(Color.parseColor(\"#4ADE32\"))"))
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
        assertTrue(contrast("#CBD5E1", "#162033") >= 7.0)

        // WCAG 2.2 SC 1.4.11 non-text interactive border contrast >= 3.0:1
        assertTrue(contrast("#64748B", "#0F172A") >= 3.0)
        assertTrue(contrast("#64748B", "#162033") >= 3.0)
        assertTrue(contrast("#64748B", "#1E293B") >= 3.0)
    }
}
