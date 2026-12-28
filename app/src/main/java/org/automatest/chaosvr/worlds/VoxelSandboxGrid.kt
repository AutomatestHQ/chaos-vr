// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.worlds

import org.automatest.chaosvr.gl.Rgb
import org.automatest.chaosvr.gl.StereoWorldScene
import kotlin.math.abs
import kotlin.math.floor

enum class VoxelKind(val code: Char, val color: Rgb, val emissive: Float) {
    AIR('A', Rgb(0f, 0f, 0f), 0f),
    GRASS('G', Rgb(0.24f, 0.56f, 0.22f), 0f),
    STONE('S', Rgb(0.55f, 0.60f, 0.68f), 0f),
    TIMBER('T', Rgb(0.46f, 0.30f, 0.16f), 0f),
    EMERALD_BEACON('E', Rgb(0.29f, 0.87f, 0.20f), 0.92f),
    CRYSTAL_LAMP('C', Rgb(0.98f, 0.86f, 0.42f), 0.88f),
    OBSIDIAN_BRICK('O', Rgb(0.086f, 0.125f, 0.200f), 0f), // Caliber #162033
    AQUA_CRYSTAL('Q', Rgb(0.42f, 0.85f, 0.62f), 0.85f);   // Caliber #4ADE32 / #CBD5E1 luminous accent

    companion object {
        fun fromCode(ch: Char): VoxelKind? = values().firstOrNull { it.code == ch }
    }
}

data class VoxelOp(
    val x: Int,
    val y: Int,
    val z: Int,
    val previousKind: VoxelKind,
    val newKind: VoxelKind,
)

data class VoxelHit(
    val blockX: Int,
    val blockY: Int,
    val blockZ: Int,
    val placeX: Int,
    val placeY: Int,
    val placeZ: Int,
)

/**
 * Pure JVM interactive 3D voxel sandbox grid with 3D DDA gaze raycasting, mining, building,
 * bounded undo stack (32 ops), compact RLE serialization, and face-culled mesh generation
 * (10 floats/vertex matching StereoWorldScene).
 */
class VoxelSandboxGrid {
    val minX = -8
    val maxX = 8
    val minY = 0
    val maxY = 8
    val minZ = -10
    val maxZ = 4

    private val sizeX = maxX - minX + 1
    private val sizeY = maxY - minY + 1
    private val sizeZ = maxZ - minZ + 1
    private val lock = Any()
    private val cells = Array(sizeX * sizeY * sizeZ) { VoxelKind.AIR }
    private val undoStack = ArrayDeque<VoxelOp>()

    @Volatile
    var dirty: Boolean = true
        private set

    init {
        resetFort()
    }

    fun inBounds(x: Int, y: Int, z: Int): Boolean =
        x in minX..maxX && y in minY..maxY && z in minZ..maxZ

    private fun idx(x: Int, y: Int, z: Int): Int =
        ((x - minX) * sizeY + (y - minY)) * sizeZ + (z - minZ)

    private fun getBlockLocked(x: Int, y: Int, z: Int): VoxelKind =
        if (inBounds(x, y, z)) cells[idx(x, y, z)] else VoxelKind.AIR

    fun getBlock(x: Int, y: Int, z: Int): VoxelKind = synchronized(lock) {
        getBlockLocked(x, y, z)
    }

    fun setBlockRaw(x: Int, y: Int, z: Int, kind: VoxelKind) = synchronized(lock) {
        if (!inBounds(x, y, z)) return@synchronized
        cells[idx(x, y, z)] = kind
        dirty = true
    }

    private fun pushUndoLocked(op: VoxelOp) {
        undoStack.addLast(op)
        while (undoStack.size > MAX_UNDO_OPS) {
            undoStack.removeFirst()
        }
    }

    fun undoDepth(): Int = synchronized(lock) { undoStack.size }

    fun undo(): Boolean = synchronized(lock) {
        if (undoStack.isEmpty()) return@synchronized false
        val op = undoStack.removeLast()
        cells[idx(op.x, op.y, op.z)] = op.previousKind
        dirty = true
        true
    }

    fun mineBlock(x: Int, y: Int, z: Int): Boolean = synchronized(lock) {
        if (!inBounds(x, y, z) || y <= 0) return@synchronized false
        val i = idx(x, y, z)
        val prev = cells[i]
        if (prev == VoxelKind.AIR) return@synchronized false
        cells[i] = VoxelKind.AIR
        pushUndoLocked(VoxelOp(x, y, z, prev, VoxelKind.AIR))
        dirty = true
        true
    }

    fun placeBlock(x: Int, y: Int, z: Int, kind: VoxelKind): Boolean = synchronized(lock) {
        if (kind == VoxelKind.AIR || !inBounds(x, y, z) || y <= 0) return@synchronized false
        val i = idx(x, y, z)
        if (cells[i] != VoxelKind.AIR) return@synchronized false
        cells[i] = kind
        pushUndoLocked(VoxelOp(x, y, z, VoxelKind.AIR, kind))
        dirty = true
        true
    }

    fun serialize(): String = synchronized(lock) {
        val sb = StringBuilder(256)
        sb.append(SERIAL_HEADER).append(';').append(sizeX).append('x').append(sizeY).append('x').append(sizeZ).append(';')
        var i = 0
        while (i < cells.size) {
            val code = cells[i].code
            var run = 1
            while (i + run < cells.size && cells[i + run].code == code) {
                run++
            }
            sb.append(code)
            if (run > 1) sb.append(run)
            i += run
        }
        sb.toString()
    }

    fun deserialize(raw: String?): Boolean {
        if (raw.isNullOrBlank()) return false
        val parts = raw.trim().split(';')
        if (parts.size != 3 || parts[0] != SERIAL_HEADER) return false
        if (parts[1] != "${sizeX}x${sizeY}x${sizeZ}") return false
        val body = parts[2]
        if (body.isEmpty()) return false

        val decoded = Array(cells.size) { VoxelKind.AIR }
        var outIdx = 0
        var pos = 0
        while (pos < body.length) {
            val kind = VoxelKind.fromCode(body[pos]) ?: return false
            pos++
            var run = 0
            var hasDigits = false
            while (pos < body.length && body[pos] in '0'..'9') {
                hasDigits = true
                val digit = body[pos] - '0'
                if (run > (cells.size - outIdx) / 10 + 1) return false
                run = run * 10 + digit
                pos++
            }
            val count = if (hasDigits) run else 1
            if (count <= 0 || outIdx + count > cells.size) return false
            for (k in 0 until count) {
                decoded[outIdx++] = kind
            }
        }
        if (outIdx != cells.size) return false

        synchronized(lock) {
            decoded.copyInto(cells)
            undoStack.clear()
            dirty = true
        }
        return true
    }

    fun resetFort() = synchronized(lock) {
        undoStack.clear()
        cells.fill(VoxelKind.AIR)
        // Lush floor
        for (x in minX..maxX) {
            for (z in minZ..maxZ) {
                cells[idx(x, 0, z)] = VoxelKind.GRASS
            }
        }
        // Central stone wall archway directly ahead of cameraHome (0, 2.5, 7.6)
        for (x in -4..4) {
            cells[idx(x, 1, -4)] = VoxelKind.STONE
            if (abs(x) >= 2) {
                cells[idx(x, 2, -4)] = VoxelKind.STONE
                cells[idx(x, 3, -4)] = VoxelKind.STONE
            }
        }
        // Arch lintel & glowing emerald beacons
        for (x in -2..2) {
            cells[idx(x, 4, -4)] = VoxelKind.TIMBER
        }
        cells[idx(0, 5, -4)] = VoxelKind.EMERALD_BEACON
        cells[idx(-4, 4, -4)] = VoxelKind.EMERALD_BEACON
        cells[idx(4, 4, -4)] = VoxelKind.EMERALD_BEACON

        // Caliber obsidian brick flanking piers & aqua crystal lanterns
        cells[idx(-5, 1, -4)] = VoxelKind.OBSIDIAN_BRICK
        cells[idx(5, 1, -4)] = VoxelKind.OBSIDIAN_BRICK
        cells[idx(-5, 2, -4)] = VoxelKind.AQUA_CRYSTAL
        cells[idx(5, 2, -4)] = VoxelKind.AQUA_CRYSTAL

        // Side timber watch pillars + crystal lamps
        for (sx in listOf(-6, 6)) {
            for (y in 1..4) cells[idx(sx, y, -2)] = VoxelKind.TIMBER
            cells[idx(sx, 5, -2)] = VoxelKind.CRYSTAL_LAMP
            for (y in 1..3) cells[idx(sx, y, -7)] = VoxelKind.STONE
            cells[idx(sx, 4, -7)] = VoxelKind.EMERALD_BEACON
        }

        // Starter terrace blocks right in easy reach for mining/building
        cells[idx(-1, 1, -1)] = VoxelKind.STONE
        cells[idx(0, 1, -1)] = VoxelKind.TIMBER
        cells[idx(1, 1, -1)] = VoxelKind.EMERALD_BEACON
        dirty = true
    }

    companion object {
        const val MAX_UNDO_OPS = 32
        const val SERIAL_HEADER = "CVRVOX1"
        const val PREF_KEY_VOXEL_GRID = "voxel_bastion_v1"

        fun fromSerialized(raw: String?): VoxelSandboxGrid = VoxelSandboxGrid().apply {
            if (!deserialize(raw)) {
                resetFort()
            }
        }
    }

    /**
     * 3D DDA voxel raycast returning hit block and adjacent empty face coordinates.
     */
    fun raycast(
        ox: Float,
        oy: Float,
        oz: Float,
        dx: Float,
        dy: Float,
        dz: Float,
        maxDist: Float = 16f,
    ): VoxelHit? {
        var x = floor(ox).toInt()
        var y = floor(oy).toInt()
        var z = floor(oz).toInt()

        val stepX = if (dx > 0f) 1 else if (dx < 0f) -1 else 0
        val stepY = if (dy > 0f) 1 else if (dy < 0f) -1 else 0
        val stepZ = if (dz > 0f) 1 else if (dz < 0f) -1 else 0

        val tDeltaX = if (stepX != 0) abs(1f / dx) else Float.MAX_VALUE
        val tDeltaY = if (stepY != 0) abs(1f / dy) else Float.MAX_VALUE
        val tDeltaZ = if (stepZ != 0) abs(1f / dz) else Float.MAX_VALUE

        var tMaxX = when {
            stepX > 0 -> (x + 1f - ox) * tDeltaX
            stepX < 0 -> (ox - x) * tDeltaX
            else -> Float.MAX_VALUE
        }
        var tMaxY = when {
            stepY > 0 -> (y + 1f - oy) * tDeltaY
            stepY < 0 -> (oy - y) * tDeltaY
            else -> Float.MAX_VALUE
        }
        var tMaxZ = when {
            stepZ > 0 -> (z + 1f - oz) * tDeltaZ
            stepZ < 0 -> (oz - z) * tDeltaZ
            else -> Float.MAX_VALUE
        }

        var prevX = x
        var prevY = y
        var prevZ = z
        var t = 0f

        synchronized(lock) {
            while (t <= maxDist) {
                if (inBounds(x, y, z) && getBlockLocked(x, y, z) != VoxelKind.AIR) {
                    return VoxelHit(x, y, z, prevX, prevY, prevZ)
                }
                prevX = x
                prevY = y
                prevZ = z
                if (tMaxX < tMaxY) {
                    if (tMaxX < tMaxZ) {
                        x += stepX
                        t = tMaxX
                        tMaxX += tDeltaX
                    } else {
                        z += stepZ
                        t = tMaxZ
                        tMaxZ += tDeltaZ
                    }
                } else {
                    if (tMaxY < tMaxZ) {
                        y += stepY
                        t = tMaxY
                        tMaxY += tDeltaY
                    } else {
                        z += stepZ
                        t = tMaxZ
                        tMaxZ += tDeltaZ
                    }
                }
            }
        }
        return null
    }

    /**
     * Emits exposed faces only (10 floats/vertex: px, py, pz, nx, ny, nz, r, g, b, emissive).
     */
    fun buildCulledMesh(): FloatArray = synchronized(lock) {
        val out = FloatArrayList(4096)
        for (x in minX..maxX) {
            for (y in minY..maxY) {
                for (z in minZ..maxZ) {
                    val kind = getBlockLocked(x, y, z)
                    if (kind == VoxelKind.AIR) continue
                    val x0 = x.toFloat()
                    val x1 = x0 + 1f
                    val y0 = y.toFloat()
                    val y1 = y0 + 1f
                    val z0 = z.toFloat()
                    val z1 = z0 + 1f
                    val c = kind.color
                    val e = kind.emissive

                    // +Y top
                    if (getBlockLocked(x, y + 1, z) == VoxelKind.AIR) {
                        out.addQuad(x0, y1, z1, x1, y1, z1, x1, y1, z0, x0, y1, z0, 0f, 1f, 0f, c, e)
                    }
                    // -Y bottom
                    if (y > 0 && getBlockLocked(x, y - 1, z) == VoxelKind.AIR) {
                        out.addQuad(x0, y0, z0, x1, y0, z0, x1, y0, z1, x0, y0, z1, 0f, -1f, 0f, c, e)
                    }
                    // +Z front
                    if (getBlockLocked(x, y, z + 1) == VoxelKind.AIR) {
                        out.addQuad(x0, y0, z1, x1, y0, z1, x1, y1, z1, x0, y1, z1, 0f, 0f, 1f, c, e)
                    }
                    // -Z back
                    if (getBlockLocked(x, y, z - 1) == VoxelKind.AIR) {
                        out.addQuad(x1, y0, z0, x0, y0, z0, x0, y1, z0, x1, y1, z0, 0f, 0f, -1f, c, e)
                    }
                    // +X right
                    if (getBlockLocked(x + 1, y, z) == VoxelKind.AIR) {
                        out.addQuad(x1, y0, z1, x1, y0, z0, x1, y1, z0, x1, y1, z1, 1f, 0f, 0f, c, e)
                    }
                    // -X left
                    if (getBlockLocked(x - 1, y, z) == VoxelKind.AIR) {
                        out.addQuad(x0, y0, z0, x0, y0, z1, x0, y1, z1, x0, y1, z0, -1f, 0f, 0f, c, e)
                    }
                }
            }
        }
        dirty = false
        out.toArray()
    }

    private class FloatArrayList(cap: Int) {
        private var buf = FloatArray(cap)
        private var size = 0

        fun addQuad(
            ax: Float, ay: Float, az: Float,
            bx: Float, by: Float, bz: Float,
            cx: Float, cy: Float, cz: Float,
            dx: Float, dy: Float, dz: Float,
            nx: Float, ny: Float, nz: Float,
            c: Rgb, e: Float,
        ) {
            push(ax, ay, az, nx, ny, nz, c, e)
            push(bx, by, bz, nx, ny, nz, c, e)
            push(cx, cy, cz, nx, ny, nz, c, e)
            push(ax, ay, az, nx, ny, nz, c, e)
            push(cx, cy, cz, nx, ny, nz, c, e)
            push(dx, dy, dz, nx, ny, nz, c, e)
        }

        private fun push(x: Float, y: Float, z: Float, nx: Float, ny: Float, nz: Float, c: Rgb, e: Float) {
            if (size + StereoWorldScene.FLOATS_PER_VERTEX > buf.size) {
                buf = buf.copyOf(buf.size * 2)
            }
            buf[size++] = x; buf[size++] = y; buf[size++] = z
            buf[size++] = nx; buf[size++] = ny; buf[size++] = nz
            buf[size++] = c.r; buf[size++] = c.g; buf[size++] = c.b
            buf[size++] = e
        }

        fun toArray(): FloatArray = buf.copyOf(size)
    }
}
