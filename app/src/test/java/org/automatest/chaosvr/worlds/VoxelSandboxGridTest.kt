// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.worlds

import org.automatest.chaosvr.ChaosVrSessionController
import org.automatest.chaosvr.NativeBridge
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
        assertEquals(VoxelKind.OBSIDIAN_BRICK, grid.getBlock(-5, 1, -4))
        assertEquals(VoxelKind.AQUA_CRYSTAL, grid.getBlock(-5, 2, -4))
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
        val triangleCount = (mesh.size / 10) / 3
        assertTrue("Voxel mesh triangles $triangleCount exceeded budget", triangleCount <= NativeBridge.worldTriangleBudget("voxel-bastion"))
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

    @Test
    fun boundedUndoStackResetFortAndCaliberVoxelTypesWork() {
        val grid = VoxelSandboxGrid()
        assertEquals(0, grid.undoDepth())
        assertFalse(grid.undo())

        // Place new Caliber voxel types and verify undo restores exact previous state
        assertTrue(grid.placeBlock(0, 1, 2, VoxelKind.OBSIDIAN_BRICK))
        assertTrue(grid.placeBlock(1, 1, 2, VoxelKind.AQUA_CRYSTAL))
        assertEquals(VoxelKind.OBSIDIAN_BRICK, grid.getBlock(0, 1, 2))
        assertEquals(VoxelKind.AQUA_CRYSTAL, grid.getBlock(1, 1, 2))
        assertTrue(grid.mineBlock(1, 1, 2))
        assertEquals(VoxelKind.AIR, grid.getBlock(1, 1, 2))
        assertEquals(3, grid.undoDepth())

        assertTrue(grid.undo()) // restores AQUA_CRYSTAL
        assertEquals(VoxelKind.AQUA_CRYSTAL, grid.getBlock(1, 1, 2))
        assertTrue(grid.undo()) // removes AQUA_CRYSTAL
        assertEquals(VoxelKind.AIR, grid.getBlock(1, 1, 2))
        assertTrue(grid.undo()) // removes OBSIDIAN_BRICK
        assertEquals(VoxelKind.AIR, grid.getBlock(0, 1, 2))
        assertFalse(grid.undo())

        // Push 40 ops -> bounded strictly at 32
        var pushed = 0
        for (x in -6..6) {
            for (z in 0..3) {
                if (pushed < 40 && grid.placeBlock(x, 3, z, if (pushed % 2 == 0) VoxelKind.OBSIDIAN_BRICK else VoxelKind.AQUA_CRYSTAL)) {
                    pushed++
                }
            }
        }
        assertEquals(40, pushed)
        assertEquals(VoxelSandboxGrid.MAX_UNDO_OPS, grid.undoDepth())
        var undone = 0
        while (grid.undo()) undone++
        assertEquals(VoxelSandboxGrid.MAX_UNDO_OPS, undone)

        // resetFort clears undo stack and restores starter layout
        assertTrue(grid.placeBlock(0, 2, 2, VoxelKind.AQUA_CRYSTAL))
        assertEquals(1, grid.undoDepth())
        grid.resetFort()
        assertEquals(0, grid.undoDepth())
        assertEquals(VoxelKind.AIR, grid.getBlock(0, 2, 2))
        assertEquals(VoxelKind.OBSIDIAN_BRICK, grid.getBlock(-5, 1, -4))
    }

    @Test
    fun serializeDeserializeRoundTripsDeterministicallyAndRejectsCorruptInput() {
        val grid = VoxelSandboxGrid()
        assertTrue(grid.placeBlock(2, 1, 2, VoxelKind.OBSIDIAN_BRICK))
        assertTrue(grid.placeBlock(2, 2, 2, VoxelKind.AQUA_CRYSTAL))
        assertTrue(grid.mineBlock(0, 1, -1))

        val encoded1 = grid.serialize()
        val encoded2 = grid.serialize()
        assertEquals(encoded1, encoded2)
        assertTrue(encoded1.startsWith("CVRVOX1;17x9x15;"))

        val restored = VoxelSandboxGrid.fromSerialized(encoded1)
        assertEquals(VoxelKind.OBSIDIAN_BRICK, restored.getBlock(2, 1, 2))
        assertEquals(VoxelKind.AQUA_CRYSTAL, restored.getBlock(2, 2, 2))
        assertEquals(VoxelKind.AIR, restored.getBlock(0, 1, -1))
        assertEquals(encoded1, restored.serialize())

        // Corrupt inputs must return false and leave the existing grid untouched
        val corruptSamples = listOf(
            null,
            "",
            "BADHDR;17x9x15;A2295",
            "CVRVOX1;99x9x15;A2295",
            "CVRVOX1;17x9x15;Z2295",
            "CVRVOX1;17x9x15;A999999999",
            "CVRVOX1;17x9x15;A10",
            "CVRVOX1;17x9x15;A0G2295",
            "CVRVOX1;17x9x15;",
        )
        for (bad in corruptSamples) {
            assertFalse("Expected corrupt input to fail: $bad", restored.deserialize(bad))
            assertEquals(VoxelKind.OBSIDIAN_BRICK, restored.getBlock(2, 1, 2))
        }

        // fromSerialized falls back safely to starter fort on corrupt input
        val fallback = VoxelSandboxGrid.fromSerialized("corrupt-payload")
        assertEquals(VoxelKind.TIMBER, fallback.getBlock(0, 1, -1))

        // Session controller voxel snapshot/undo/palette hooks
        val session = ChaosVrSessionController()
        session.selectBuildVoxelKind(VoxelKind.OBSIDIAN_BRICK)
        assertEquals(VoxelKind.OBSIDIAN_BRICK, session.currentVoxelKind())
        val hit = VoxelHit(0, 1, -1, 0, 1, 1)
        assertTrue(session.buildVoxel(hit))
        assertEquals(VoxelKind.OBSIDIAN_BRICK, session.voxelGrid.getBlock(0, 1, 1))
        val snap = session.snapshotVoxelGrid()
        assertTrue(session.undoVoxelAction())
        assertEquals(VoxelKind.AIR, session.voxelGrid.getBlock(0, 1, 1))
        assertTrue(session.restoreVoxelGrid(snap))
        assertEquals(VoxelKind.OBSIDIAN_BRICK, session.voxelGrid.getBlock(0, 1, 1))
        session.resetVoxelFort()
        assertEquals(VoxelKind.AIR, session.voxelGrid.getBlock(0, 1, 1))
    }

    @Test
    fun concurrentUiMutationsAndGlMeshingRemainThreadSafe() {
        val grid = VoxelSandboxGrid()
        val errors = java.util.concurrent.ConcurrentLinkedQueue<Throwable>()
        val writer = Thread {
            try {
                for (i in 0 until 80) {
                    val x = (i % 7) - 3
                    grid.placeBlock(x, 2, 2, VoxelKind.OBSIDIAN_BRICK)
                    grid.placeBlock(x, 3, 2, VoxelKind.AQUA_CRYSTAL)
                    grid.undo()
                    grid.mineBlock(x, 2, 2)
                    if (i % 20 == 0) {
                        val snap = grid.serialize()
                        assertTrue(grid.deserialize(snap))
                    }
                }
            } catch (t: Throwable) {
                errors.add(t)
            }
        }
        val reader = Thread {
            try {
                for (i in 0 until 80) {
                    val mesh = grid.buildCulledMesh()
                    assertEquals(0, mesh.size % 10)
                    grid.raycast(0.5f, 1.5f, 3.5f, 0f, 0f, -1f, maxDist = 12f)
                }
            } catch (t: Throwable) {
                errors.add(t)
            }
        }
        writer.start()
        reader.start()
        writer.join(5_000L)
        reader.join(5_000L)
        assertTrue("Concurrent voxel access failed: $errors", errors.isEmpty())
    }
}
