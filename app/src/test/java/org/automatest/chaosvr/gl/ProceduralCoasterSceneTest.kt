// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.gl

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sqrt

class ProceduralCoasterSceneTest {
    @Test
    fun closedSplineIsPeriodicWithUnitBasisVectorsAndPositiveSpeed() {
        val p0 = ProceduralCoasterScene.sampleTrack(0f)
        val p1 = ProceduralCoasterScene.sampleTrack(1f)
        assertEquals(p0.px, p1.px, 1e-3f)
        assertEquals(p0.py, p1.py, 1e-3f)
        assertEquals(p0.pz, p1.pz, 1e-3f)

        for (i in 0 until 20) {
            val pose = ProceduralCoasterScene.sampleTrack(i / 20f)
            val fLen = sqrt(pose.fx * pose.fx + pose.fy * pose.fy + pose.fz * pose.fz)
            val rLen = sqrt(pose.rx * pose.rx + pose.ry * pose.ry + pose.rz * pose.rz)
            val uLen = sqrt(pose.ux * pose.ux + pose.uy * pose.uy + pose.uz * pose.uz)
            assertEquals(1f, fLen, 1e-2f)
            assertEquals(1f, rLen, 1e-2f)
            assertEquals(1f, uLen, 1e-2f)
            assertTrue(pose.speed > 0f)
        }
    }

    @Test
    fun buildsValidCoasterWorldGeometry() {
        val geom = ProceduralCoasterScene.buildCoasterWorldGeometry()
        assertEquals(ProceduralCoasterScene.SLUG, geom.theme.slug)
        assertTrue(geom.staticTriangleCount > 1000)
        assertEquals(120 * StereoWorldScene.FLOATS_PER_PARTICLE, geom.particles.size)
        assertEquals(0, geom.staticVertices.size % StereoWorldScene.FLOATS_PER_VERTEX)
    }
}
