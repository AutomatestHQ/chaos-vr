// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.gl

import org.automatest.chaosvr.NativeBridge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sqrt

class StereoWorldSceneQualityTest {
    @Test
    fun allWorldsAndCoasterHaveFiniteNormalizedVerticesAndValidColors() {
        val geometries = StereoWorldScene.ALL_THEMES.map { StereoWorldScene.buildWorld(it.slug) } +
            listOf(ProceduralCoasterScene.buildCoasterWorldGeometry())

        for (geom in geometries) {
            val slug = geom.theme.slug
            val verts = geom.staticVertices
            assertTrue("$slug must have vertices", verts.isNotEmpty())
            assertEquals("$slug vertex stride mismatch", 0, verts.size % StereoWorldScene.FLOATS_PER_VERTEX)
            assertValidVertexBuffer(slug, verts)
            for (prop in geom.dynamicProps) {
                assertValidVertexBuffer("$slug/${prop.id}", prop.vertices)
            }
            val budget = NativeBridge.worldTriangleBudget(slug)
            assertTrue(
                "$slug tris=${geom.totalTriangleCount} must fit budget=$budget",
                geom.totalTriangleCount in 40..budget,
            )
        }
    }

    @Test
    fun upgradedHeroScenesMeetRichnessThresholds() {
        val bastion = StereoWorldScene.buildWorld(StereoWorldScene.VOXEL_BASTION_SLUG)
        val cinema = StereoWorldScene.buildWorld("01-caliber-obsidian-cinema")
        val coaster = ProceduralCoasterScene.buildCoasterWorldGeometry()

        assertTrue("Voxel Bastion tris=${bastion.totalTriangleCount} expected > 1500", bastion.totalTriangleCount > 1500)
        assertTrue("Obsidian Cinema tris=${cinema.totalTriangleCount} expected > 600", cinema.totalTriangleCount > 600)
        assertTrue("Emerald Sky Coaster tris=${coaster.totalTriangleCount} expected > 2000", coaster.totalTriangleCount > 2000)
    }

    private fun assertValidVertexBuffer(label: String, buf: FloatArray) {
        val stride = StereoWorldScene.FLOATS_PER_VERTEX
        var i = 0
        while (i < buf.size) {
            for (j in 0 until stride) {
                assertTrue("$label[$i+$j] must be finite", buf[i + j].isFinite())
            }
            val nx = buf[i + 3]
            val ny = buf[i + 4]
            val nz = buf[i + 5]
            val nLen = sqrt(nx * nx + ny * ny + nz * nz)
            assertTrue("$label normal len=$nLen out of unit range at $i", nLen in 0.9f..1.1f)
            assertTrue("$label r out of range", buf[i + 6] in 0f..1f)
            assertTrue("$label g out of range", buf[i + 7] in 0f..1f)
            assertTrue("$label b out of range", buf[i + 8] in 0f..1f)
            assertTrue("$label emissive out of range", buf[i + 9] in 0f..1f)
            i += stride
        }
    }
}
