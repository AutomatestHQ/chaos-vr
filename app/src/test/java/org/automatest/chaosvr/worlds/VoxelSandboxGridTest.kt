// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.worlds

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoxelSandboxGridTest {
    @Test
    fun initializesFortProtectsFloorAndSupportsMinePlaceAndCull() {
        val grid = VoxelSandboxGrid()
        assertTrue(grid.dirty)
        assertEquals(VoxelKind.GRASS, grid.getBlock(0, 0, 0))
        assertEquals(VoxelKind.EMERALD_BEACON, grid.getBlock(0, 5, -4))
        assertEquals(VoxelKind.AIR, grid.getBlock(99, 99, 99))

        // Floor block cannot be mined
        assertFalse(grid.mineBlock(0, 0, 0))
        // Non-air block above floor can be mined
        assertTrue(grid.mineBlock(0, 1, -1))
        assertEquals(VoxelKind.AIR, grid.getBlock(0, 1, -1))
        assertFalse(grid.mineBlock(0, 1, -1))

        // Build valid block; reject out-of-bounds, AIR, floor, or occupied
        assertFalse(grid.placeBlock(0, 1, -1, VoxelKind.AIR))
        assertFalse(grid.placeBlock(0, 0, 0, VoxelKind.STONE))
        assertFalse(grid.placeBlock(99, 2, 0, VoxelKind.STONE))
        assertTrue(grid.placeBlock(0, 1, -1, VoxelKind.EMERALD_BEACON))
        assertFalse(grid.placeBlock(0, 1, -1, VoxelKind.STONE))

        val mesh = grid.buildCulledMesh()
        assertTrue(mesh.isNotEmpty())
        assertEquals(0, mesh.size % 10)
        assertFalse(grid.dirty)
    }

    @Test
    fun raycastHitsStarterBlocksAndMissesOpenSky() {
        val grid = VoxelSandboxGrid()
        val hit = grid.raycast(0.5f, 1.5f, 3.5f, 0f, 0f, -1f, maxDist = 12f)
        assertNotNull(hit)
        assertEquals(0, hit!!.blockX)
        assertEquals(1, hit.blockY)
        assertEquals(-1, hit.blockZ)
        assertEquals(0, hit.placeZ)

        val miss = grid.raycast(0.5f, 6.5f, 3.5f, 0f, 1f, 0f, maxDist = 8f)
        assertNull(miss)
    }
}
