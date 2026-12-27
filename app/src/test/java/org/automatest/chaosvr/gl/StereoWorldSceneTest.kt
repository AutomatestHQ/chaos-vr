// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.gl

import org.automatest.chaosvr.NativeBridge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StereoWorldSceneTest {
    @Test
    fun allTenWorldsBuildCleanGeometryWithinBudget() {
        assertEquals(10, StereoWorldScene.ALL_THEMES.size)
        for (theme in StereoWorldScene.ALL_THEMES) {
            val geom = StereoWorldScene.buildWorld(theme.slug)
            assertTrue("${theme.slug} should have static vertices", geom.staticVertices.isNotEmpty())
            assertEquals(0, geom.staticVertices.size % StereoWorldScene.FLOATS_PER_VERTEX)
            assertTrue("${theme.slug} should have particles", geom.particles.isNotEmpty())
            assertEquals(0, geom.particles.size % StereoWorldScene.FLOATS_PER_PARTICLE)
            assertTrue("${theme.slug} must have zero NaNs", geom.staticVertices.all { it.isFinite() })
            val budget = NativeBridge.worldTriangleBudget(theme.slug)
            assertTrue(
                "${theme.slug} tris=${geom.totalTriangleCount} exceeds budget=$budget",
                geom.totalTriangleCount in 40..budget,
            )
            assertColorInUnitRange(theme.skyTop)
            assertColorInUnitRange(theme.skyHorizon)
            assertColorInUnitRange(theme.cardAccent)
        }
    }

    @Test
    fun voxelBastionExposesSixInteractiveSpritesAndGazeHitDetection() {
        val geom = StereoWorldScene.buildWorld(StereoWorldScene.VOXEL_BASTION_SLUG)
        assertEquals(6, geom.spriteTargets.size)
        val first = geom.spriteTargets.first()
        val camPos = floatArrayOf(0f, first.y, first.z + 5f)
        val hitForward = floatArrayOf(first.x / 5f, 0f, -1f)
        val hit = StereoWorldScene.findGazedSpriteIndex(camPos, normalize3(hitForward), geom.spriteTargets)
        assertEquals(first.index, hit)

        val miss = StereoWorldScene.findGazedSpriteIndex(camPos, floatArrayOf(0f, 1f, 0f), geom.spriteTargets)
        assertEquals(-1, miss)
    }

    @Test
    fun zenLanternCourtyardIsMarkedAsRestSanctuary() {
        val zen = StereoWorldScene.themeFor("09-zen-lantern-courtyard")
        assertTrue(zen.isRestSanctuary)
    }

    private fun assertColorInUnitRange(c: Rgb) {
        assertTrue(c.r in 0f..1f && c.g in 0f..1f && c.b in 0f..1f)
    }

    private fun normalize3(v: FloatArray): FloatArray {
        val len = kotlin.math.sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])
        return floatArrayOf(v[0] / len, v[1] / len, v[2] / len)
    }
}
