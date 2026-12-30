// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.ui.caliber

import org.automatest.chaosvr.ui.OverlayLayoutPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * End-to-end Android JVM parity & manifest contract test (#116):
 *  - Verifies 108dp adaptive icon geometry bounds (max_vertex_radius_dp <= 31.0,
 *    rail_to_ring_moat_dp >= 3.9375, 0% #005596, 0% 33 legacy hexes).
 *  - Verifies COPPA zero-mic / zero-camera permissions and zero cleartext in AndroidManifest.xml.
 *  - Verifies Caliber v2.1 motion springs (ConfirmPulse 220ms, OpticalIconSwap 180ms,
 *    reduced_motion_ms == 0) wired into Android 2D dashboard views.
 *  - Verifies primary CTA #FFFFFF on #3C8527 (4.59:1, never #4ADE32 on #3C8527).
 */
class CaliberV21ParityAndManifestTest {
    private val androidNs = "http://schemas.android.com/apk/res/android"
    private val pathTokenRegex = Regex("""[A-Za-z]|[-+]?(?:\d*\.\d+|\d+)(?:[eE][-+]?\d+)?""")
    private val hexRegex = Regex("""#[0-9A-Fa-f]{6}\b""")

    private val forbiddenHexes = setOf(
        "#005596",
        "#06080D", "#10141C", "#161C28", "#F2F7FF", "#F2F7FC", "#FF3B4D", "#2F7DFF", "#61D4FF",
        "#1B5FD6", "#0A6FBF", "#0060A8", "#006EC0", "#0162AB", "#00E5FF", "#474747", "#484848",
        "#083344", "#06B6D4", "#0B1220", "#07111F", "#102A31", "#00263F", "#AF0505", "#FFB547",
        "#FFC46B", "#7FD8C4", "#4CC2FF", "#8CC8FF", "#7CC4FA", "#F5FDFF", "#DFF5F4", "#0EA5E9",
        "#14B8A6",
    )

    private val bannedCoppaPermissions = setOf(
        "android.permission.CAMERA",
        "android.permission.RECORD_AUDIO",
        "android.permission.ACCESS_FINE_LOCATION",
        "android.permission.ACCESS_COARSE_LOCATION",
        "android.permission.ACCESS_BACKGROUND_LOCATION",
        "android.permission.READ_CONTACTS",
        "android.permission.READ_PHONE_STATE",
        "com.google.android.gms.permission.AD_ID",
        "android.permission.ACCESS_ADSERVICES_AD_ID",
    )

    private fun parseXml(file: File): Element {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        }
        return factory.newDocumentBuilder().parse(file).documentElement
    }

    private fun parseSubpaths(dAttr: String): List<List<Pair<Double, Double>>> {
        val tokens = pathTokenRegex.findAll(dAttr).map { it.value }.toList()
        val subpaths = mutableListOf<List<Pair<Double, Double>>>()
        var cur = mutableListOf<Pair<Double, Double>>()
        var i = 0
        var cmd = ""
        var cx = 0.0
        var cy = 0.0
        var sx = 0.0
        var sy = 0.0
        while (i < tokens.size) {
            val tok = tokens[i]
            if (tok.length == 1 && tok[0].isLetter()) {
                cmd = tok
                i++
                if (cmd == "Z") {
                    cx = sx
                    cy = sy
                    if (cur.isNotEmpty()) {
                        subpaths += cur
                        cur = mutableListOf()
                    }
                } else {
                    assertTrue("Non-MLHVZ path command: $cmd", cmd in setOf("M", "L", "H", "V"))
                }
                continue
            }
            when (cmd) {
                "M", "L" -> {
                    val x = tokens[i].toDouble()
                    val y = tokens[i + 1].toDouble()
                    i += 2
                    cx = x
                    cy = y
                    if (cmd == "M") {
                        if (cur.isNotEmpty()) {
                            subpaths += cur
                            cur = mutableListOf()
                        }
                        sx = x
                        sy = y
                        cmd = "L"
                    }
                    cur += (cx to cy)
                }
                "H" -> {
                    cx = tokens[i++].toDouble()
                    cur += (cx to cy)
                }
                "V" -> {
                    cy = tokens[i++].toDouble()
                    cur += (cx to cy)
                }
                else -> throw AssertionError("Unexpected command $cmd")
            }
        }
        if (cur.isNotEmpty()) subpaths += cur
        return subpaths
    }

    private fun segmentYExtremaInXBand(
        poly: List<Pair<Double, Double>>,
        xMin: Double,
        xMax: Double,
    ): Pair<Double, Double> {
        val ys = mutableListOf<Double>()
        for (idx in poly.indices) {
            var (x1, y1) = poly[idx]
            var (x2, y2) = poly[(idx + 1) % poly.size]
            if (abs(x2 - x1) < 1e-9) {
                if (x1 in (xMin - 1e-6)..(xMax + 1e-6)) {
                    ys += y1
                    ys += y2
                }
                continue
            }
            if (x1 > x2) {
                val tx = x1
                val ty = y1
                x1 = x2
                y1 = y2
                x2 = tx
                y2 = ty
            }
            val lo = max(x1, xMin)
            val hi = min(x2, xMax)
            if (lo <= hi + 1e-9) {
                val tLo = (lo - x1) / (x2 - x1)
                val tHi = (hi - x1) / (x2 - x1)
                ys += y1 + tLo * (y2 - y1)
                ys += y1 + tHi * (y2 - y1)
            }
        }
        assertTrue("Rail polygon must span ring corridor", ys.isNotEmpty())
        return ys.min() to ys.max()
    }

    @Test
    fun androidManifestEnforcesStrictCoppaZeroMicZeroCameraAndZeroCleartext() {
        val manifestFile = File("src/main/AndroidManifest.xml")
        assertTrue("Missing AndroidManifest.xml", manifestFile.isFile)
        val root = parseXml(manifestFile)

        for (tag in listOf("uses-permission", "uses-permission-sdk-23")) {
            val nodes = root.getElementsByTagName(tag)
            for (i in 0 until nodes.length) {
                val el = nodes.item(i) as Element
                val perm = el.getAttributeNS(androidNs, "name")
                assertFalse("Banned COPPA permission declared: $perm", perm in bannedCoppaPermissions)
            }
        }

        val apps = root.getElementsByTagName("application")
        assertEquals(1, apps.length)
        val app = apps.item(0) as Element
        assertEquals("false", app.getAttributeNS(androidNs, "usesCleartextTraffic"))
        assertEquals("false", app.getAttributeNS(androidNs, "allowBackup"))
        assertEquals("@xml/network_security_config", app.getAttributeNS(androidNs, "networkSecurityConfig"))
    }

    @Test
    fun adaptiveIconEnforcesSafeZoneRadiusRailToRingMoatAndZeroForbiddenHexes() {
        val fgFile = File("src/main/res/drawable/ic_launcher_foreground.xml")
        val monoFile = File("src/main/res/drawable/ic_launcher_monochrome.xml")
        val bgFile = File("src/main/res/drawable/ic_launcher_background.xml")
        val colorsFile = File("src/main/res/values/colors.xml")
        val stringsFile = File("src/main/res/values/strings.xml")

        for (resFile in listOf(fgFile, monoFile, bgFile, colorsFile)) {
            val hexes = hexRegex.findAll(resFile.readText()).map { it.value.uppercase() }.toSet()
            assertEquals("Forbidden hex in ${resFile.name}", emptySet<String>(), hexes intersect forbiddenHexes)
        }
        assertTrue(stringsFile.readText().contains("<string name=\"app_name\">Chaos VR</string>"))

        val fgRoot = parseXml(fgFile)
        assertEquals("108", fgRoot.getAttributeNS(androidNs, "viewportWidth"))
        assertEquals("108", fgRoot.getAttributeNS(androidNs, "viewportHeight"))

        val topRails = mutableListOf<List<Pair<Double, Double>>>()
        val bottomRails = mutableListOf<List<Pair<Double, Double>>>()
        val emeraldPolys = mutableListOf<List<Pair<Double, Double>>>()
        var maxRadiusDp = 0.0

        val pathNodes = fgRoot.getElementsByTagName("path")
        for (i in 0 until pathNodes.length) {
            val p = pathNodes.item(i) as Element
            val fill = p.getAttributeNS(androidNs, "fillColor").uppercase()
            val subpaths = parseSubpaths(p.getAttributeNS(androidNs, "pathData"))
            for (poly in subpaths) {
                for ((x, y) in poly) {
                    maxRadiusDp = max(maxRadiusDp, hypot(x - 54.0, y - 54.0))
                }
            }
            when (fill) {
                "#526378" -> topRails += subpaths
                "#00335C" -> bottomRails += subpaths
                "#3C8527" -> emeraldPolys += subpaths
            }
        }
        assertTrue("max_vertex_radius_dp=$maxRadiusDp must be <= 31.0", maxRadiusDp <= 31.0 + 1e-6)
        assertTrue(topRails.isNotEmpty() && bottomRails.isNotEmpty() && emeraldPolys.isNotEmpty())

        val ring = emeraldPolys.maxBy { poly ->
            (poly.maxOf { it.first } - poly.minOf { it.first }) *
                (poly.maxOf { it.second } - poly.minOf { it.second })
        }
        val ringTopY = ring.minOf { it.second }
        val ringBotY = ring.maxOf { it.second }
        val topXs = ring.filter { abs(it.second - ringTopY) <= 1e-4 }.map { it.first }
        val botXs = ring.filter { abs(it.second - ringBotY) <= 1e-4 }.map { it.first }

        val topRailMaxY = topRails.maxOf { segmentYExtremaInXBand(it, topXs.min(), topXs.max()).second }
        val botRailMinY = bottomRails.minOf { segmentYExtremaInXBand(it, botXs.min(), botXs.max()).first }
        val moatDp = min(ringTopY - topRailMaxY, botRailMinY - ringBotY)
        assertTrue("rail_to_ring_moat_dp=$moatDp must be >= 3.9375", moatDp >= 3.9375 - 1e-6)

        val monoRoot = parseXml(monoFile)
        val monoPaths = monoRoot.getElementsByTagName("path")
        var monoMaxR = 0.0
        for (i in 0 until monoPaths.length) {
            val p = monoPaths.item(i) as Element
            for (poly in parseSubpaths(p.getAttributeNS(androidNs, "pathData"))) {
                for ((x, y) in poly) {
                    monoMaxR = max(monoMaxR, hypot(x - 54.0, y - 54.0))
                }
            }
        }
        assertTrue("monochrome max_vertex_radius_dp=$monoMaxR must be <= 31.0", monoMaxR <= 31.0 + 1e-6)
    }

    @Test
    fun androidDashboardWiresConfirmPulse220msOpticalIconSwap180msAndReducedMotionZero() {
        assertEquals(220, CaliberVrMotion.ConfirmPulse.DURATION_MS)
        assertEquals(180, CaliberVrMotion.OpticalIconSwap.DURATION_MS)
        assertEquals(0, CaliberVrMotion.REDUCED_MOTION_MS)
        assertEquals(0, CaliberVrMotion.ConfirmPulse.durationMs(reduceMotion = true))
        assertEquals(0, CaliberVrMotion.OpticalIconSwap.durationMs(reduceMotion = true))

        val ctaContrast = CaliberVrTokens.contrastRatio("#FFFFFF", "#3C8527")
        assertTrue("Expected #FFFFFF on #3C8527 >= 4.55:1 (4.59:1), got $ctaContrast", ctaContrast >= 4.55)
        assertTrue(CaliberVrTokens.isValidPrimaryCtaContrast("#3C8527", "#FFFFFF"))
        assertFalse(CaliberVrTokens.isValidPrimaryCtaContrast("#3C8527", "#4ADE32"))

        val hub = File("src/main/java/org/automatest/chaosvr/ui/KidHubOverlay.kt").readText()
        val card = File("src/main/java/org/automatest/chaosvr/ui/WorldCardView.kt").readText()
        val parent = File("src/main/java/org/automatest/chaosvr/ui/ParentDrawerView.kt").readText()

        assertTrue(OverlayLayoutPolicy.MIN_DISMISS_TOUCH_DP >= 48)
        assertTrue(OverlayLayoutPolicy.PARENT_CLOSE_TOUCH_DP >= 48)
        assertTrue(hub.contains("CaliberVrMotion.ConfirmPulse.plan"))
        assertTrue(hub.contains("CaliberVrMotion.OpticalIconSwap.plan"))
        assertTrue(hub.contains("ValueAnimator.areAnimatorsEnabled()"))
        assertTrue(hub.contains("override fun onDetachedFromWindow()"))
        assertTrue(card.contains("CaliberVrMotion.ConfirmPulse.plan"))
        assertTrue(card.contains("ValueAnimator.areAnimatorsEnabled()"))
        assertTrue(card.contains("override fun onDetachedFromWindow()"))
        assertTrue(parent.contains("CaliberVrMotion.ConfirmPulse.plan"))
        assertTrue(parent.contains("ValueAnimator.areAnimatorsEnabled()"))
        assertTrue(parent.contains("override fun onDetachedFromWindow()"))
    }
}
