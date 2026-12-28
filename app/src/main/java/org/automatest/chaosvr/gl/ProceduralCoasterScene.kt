// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.gl

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

data class CoasterPose(
    val px: Float,
    val py: Float,
    val pz: Float,
    val fx: Float,
    val fy: Float,
    val fz: Float,
    val rx: Float,
    val ry: Float,
    val rz: Float,
    val ux: Float,
    val uy: Float,
    val uz: Float,
    val speed: Float,
)

/**
 * Pure JVM Experience #11: built-in closed-loop 3D procedural sky-island VR rollercoaster.
 * Features a lift hill, thrilling plunge, banked sweeping turns, glowing emerald portal arches,
 * canyon towers, clouds, and wind spark particles.
 */
object ProceduralCoasterScene {
    const val SLUG = "11-emerald-sky-coaster"

    fun samplePosition(u: Float): Triple<Float, Float, Float> {
        val t = ((u % 1f) + 1f) % 1f
        val ang = t * (2f * PI.toFloat())
        val rx = 28f + 10f * sin(2f * ang)
        val rz = 22f + 8f * cos(3f * ang)
        val x = cos(ang) * rx
        val z = sin(ang) * rz
        // Climbing hill -> thrilling plunge -> banked sky loop waves
        val y = 11f + 9f * sin(ang) + 5.5f * cos(2f * ang) + 2.5f * sin(3f * ang)
        return Triple(x, y, z)
    }

    fun sampleTrack(u: Float): CoasterPose {
        val eps = 0.0025f
        val (x0, y0, z0) = samplePosition(u)
        val (x1, y1, z1) = samplePosition(u + eps)
        val (xm, ym, zm) = samplePosition(u - eps)

        var fx = x1 - xm
        var fy = y1 - ym
        var fz = z1 - zm
        val fLen = sqrt(fx * fx + fy * fy + fz * fz).coerceAtLeast(1e-4f)
        fx /= fLen; fy /= fLen; fz /= fLen

        // World up + subtle banking proportional to horizontal curvature.
        val d2x = (x1 - 2f * x0 + xm)
        val d2z = (z1 - 2f * z0 + zm)
        val bank = ((d2x * fz - d2z * fx) * 180f).coerceIn(-0.42f, 0.42f)

        var rx = -fz
        var ry = 0f
        var rz = fx
        val rLen = sqrt(rx * rx + rz * rz).coerceAtLeast(1e-4f)
        rx /= rLen; rz /= rLen

        // Base up = right x forward
        var ux = ry * fz - rz * fy
        var uy = rz * fx - rx * fz
        var uz = rx * fy - ry * fx
        val uLen = sqrt(ux * ux + uy * uy + uz * uz).coerceAtLeast(1e-4f)
        ux /= uLen; uy /= uLen; uz /= uLen

        // Apply roll banking around forward axis
        val cb = cos(bank)
        val sb = sin(bank)
        val brx = rx * cb + ux * sb
        val bry = ry * cb + uy * sb
        val brz = rz * cb + uz * sb
        val bux = ux * cb - rx * sb
        val buy = uy * cb - ry * sb
        val buz = uz * cb - rz * sb

        // Faster on downhill plunges, calmer climbing hills
        val speed = (0.045f + (1f - (fy + 0.8f) * 0.5f).coerceIn(0f, 1.4f) * 0.032f)
        return CoasterPose(x0, y0, z0, fx, fy, fz, brx, bry, brz, bux, buy, buz, speed)
    }

    fun buildCoasterWorldGeometry(): WorldGeometry {
        val theme = WorldTheme(
            slug = SLUG,
            title = "Emerald Sky Coaster",
            tagline = "Built-in 3D offline sky-island coaster",
            badge = WorldBadgeKind.BASTION,
            skyMood = SkyMood.DAY_EMERALD,
            skyTop = Rgb(0.08f, 0.28f, 0.72f),
            skyMid = Rgb(0.22f, 0.58f, 0.92f),
            skyHorizon = Rgb(0.76f, 0.94f, 0.88f),
            groundBounce = Rgb(0.14f, 0.30f, 0.16f),
            fogColor = Rgb(0.68f, 0.88f, 0.86f),
            fogDensity = 0.0085f,
            sunDir = Triple(0.45f, 0.78f, 0.42f),
            sunColor = Rgb(1.00f, 0.96f, 0.86f),
            cardAccent = Rgb(0.29f, 0.87f, 0.20f),
            cardBottom = Rgb(0.06f, 0.20f, 0.12f),
            cameraHome = Triple(0f, 12f, 0f),
        )

        val steel = Rgb(0.76f, 0.82f, 0.90f)
        val spineSteel = Rgb(0.42f, 0.48f, 0.58f)
        val wood = Rgb(0.42f, 0.26f, 0.14f)
        val emerald = Rgb(0.29f, 0.87f, 0.20f)
        val gold = Rgb(0.98f, 0.82f, 0.32f)
        val pillar = Rgb(0.28f, 0.34f, 0.44f)
        val islandGrass = Rgb(0.20f, 0.52f, 0.22f)

        val verts = FloatArrayList(32768)
        val segments = 128
        val railHalfW = 0.68f

        for (i in 0 until segments) {
            val u0 = i.toFloat() / segments.toFloat()
            val u1 = ((i + 1) % segments).toFloat() / segments.toFloat()
            val p0 = sampleTrack(u0)
            val p1 = sampleTrack(u1)

            // Twin tubular steel rails
            for (side in floatArrayOf(-railHalfW, railHalfW)) {
                val ax = p0.px + p0.rx * side
                val ay = p0.py + p0.ry * side - 0.14f
                val az = p0.pz + p0.rz * side
                val bx = p1.px + p1.rx * side
                val by = p1.py + p1.ry * side - 0.14f
                val bz = p1.pz + p1.rz * side
                verts.addBeam(ax, ay, az, bx, by, bz, 0.12f, steel, 0.26f)
            }
            // Central spine truss beam below the rails
            verts.addBeam(
                p0.px - p0.ux * 0.52f, p0.py - p0.uy * 0.52f, p0.pz - p0.uz * 0.52f,
                p1.px - p1.ux * 0.52f, p1.py - p1.uy * 0.52f, p1.pz - p1.uz * 0.52f,
                0.15f, spineSteel, 0.08f,
            )
            // Thicker beveled cross-tie + center gusset
            val lx = p0.px - p0.rx * (railHalfW + 0.22f)
            val ly = p0.py - p0.ry * (railHalfW + 0.22f) - 0.24f
            val lz = p0.pz - p0.rz * (railHalfW + 0.22f)
            val rrx = p0.px + p0.rx * (railHalfW + 0.22f)
            val rry = p0.py + p0.ry * (railHalfW + 0.22f) - 0.24f
            val rrz = p0.pz + p0.rz * (railHalfW + 0.22f)
            verts.addBeam(lx, ly, lz, rrx, rry, rrz, 0.13f, wood, 0f)
            verts.addBeam(
                p0.px, p0.py - 0.24f, p0.pz,
                p0.px - p0.ux * 0.52f, p0.py - p0.uy * 0.52f, p0.pz - p0.uz * 0.52f,
                0.08f, spineSteel, 0.05f,
            )

            // Reinforced A-frame support pylons with cross-brace every 8 segments
            if (i % 8 == 0) {
                val topY = p0.py - 0.50f
                val groundY = -1.6f
                val footSpread = (2.1f + (topY.coerceAtLeast(1f) * 0.10f))
                val footLx = p0.px - p0.rx * footSpread
                val footLz = p0.pz - p0.rz * footSpread
                val footRx = p0.px + p0.rx * footSpread
                val footRz = p0.pz + p0.rz * footSpread
                verts.addBeam(p0.px, topY, p0.pz, footLx, groundY, footLz, 0.24f, pillar, 0f)
                verts.addBeam(p0.px, topY, p0.pz, footRx, groundY, footRz, 0.24f, pillar, 0f)
                val midY = (topY + groundY) * 0.5f
                val midLx = (p0.px + footLx) * 0.5f
                val midLz = (p0.pz + footLz) * 0.5f
                val midRx = (p0.px + footRx) * 0.5f
                val midRz = (p0.pz + footRz) * 0.5f
                verts.addBeam(midLx, midY, midLz, midRx, midY, midRz, 0.16f, spineSteel, 0.04f)
            }
            // Sculpted emerald & gold speed-gate arches with chevron crown toppers every 16 segments
            if (i % 16 == 0) {
                val archCol = if ((i / 16) % 2 == 0) emerald else gold
                val trimCol = if ((i / 16) % 2 == 0) gold else emerald
                val aL = Triple(p0.px - p0.rx * 2.5f, p0.py - p0.ry * 2.5f, p0.pz - p0.rz * 2.5f)
                val aR = Triple(p0.px + p0.rx * 2.5f, p0.py + p0.ry * 2.5f, p0.pz + p0.rz * 2.5f)
                val tL = Triple(aL.first + p0.ux * 3.8f, aL.second + p0.uy * 3.8f, aL.third + p0.uz * 3.8f)
                val tR = Triple(aR.first + p0.ux * 3.8f, aR.second + p0.uy * 3.8f, aR.third + p0.uz * 3.8f)
                val apex = Triple(
                    (tL.first + tR.first) * 0.5f + p0.ux * 1.15f,
                    (tL.second + tR.second) * 0.5f + p0.uy * 1.15f,
                    (tL.third + tR.third) * 0.5f + p0.uz * 1.15f,
                )
                verts.addBeam(aL.first, aL.second, aL.third, tL.first, tL.second, tL.third, 0.20f, archCol, 0.92f)
                verts.addBeam(aR.first, aR.second, aR.third, tR.first, tR.second, tR.third, 0.20f, archCol, 0.92f)
                verts.addBeam(tL.first, tL.second, tL.third, tR.first, tR.second, tR.third, 0.22f, archCol, 0.95f)
                // Chevron crown topper
                verts.addBeam(tL.first, tL.second, tL.third, apex.first, apex.second, apex.third, 0.16f, trimCol, 0.98f)
                verts.addBeam(tR.first, tR.second, tR.third, apex.first, apex.second, apex.third, 0.16f, trimCol, 0.98f)
                verts.addBox(apex.first, apex.second, apex.third, 0.56f, 0.56f, 0.56f, trimCol, 1.0f)
            }
        }

        // Floating voxel sky-island ground & distant peaks
        verts.addBox(0f, -2.5f, 0f, 110f, 2.0f, 110f, islandGrass, 0f)
        val rng = Random(1101)
        for (m in 0 until 18) {
            val ang = m * (2f * PI.toFloat() / 18f)
            val rad = 52f + rng.nextFloat() * 14f
            val h = 14f + rng.nextFloat() * 24f
            verts.addBox(cos(ang) * rad, h * 0.5f - 2f, sin(ang) * rad, 8f, h, 8f, pillar, 0.04f)
            verts.addBox(cos(ang) * rad, h - 1.5f, sin(ang) * rad, 5.5f, 2.2f, 5.5f, emerald, 0.45f)
        }

        // Speed spark / cloud particles
        val pCount = 120
        val particles = FloatArray(pCount * StereoWorldScene.FLOATS_PER_PARTICLE)
        for (i in 0 until pCount) {
            val o = i * StereoWorldScene.FLOATS_PER_PARTICLE
            particles[o + 0] = (rng.nextFloat() - 0.5f) * 90f
            particles[o + 1] = 2f + rng.nextFloat() * 34f
            particles[o + 2] = (rng.nextFloat() - 0.5f) * 90f
            particles[o + 3] = rng.nextFloat() * 6.28f
            particles[o + 4] = 2.0f + rng.nextFloat() * 3.5f
            particles[o + 5] = if (i % 3 == 0) 0.29f else 0.95f
            particles[o + 6] = if (i % 3 == 0) 0.87f else 0.98f
            particles[o + 7] = if (i % 3 == 0) 0.20f else 1.0f
        }

        return WorldGeometry(
            theme = theme,
            staticVertices = verts.toArray(),
            dynamicProps = emptyList(),
            particles = particles,
            spriteTargets = emptyList(),
        )
    }

    private class FloatArrayList(cap: Int) {
        private var buf = FloatArray(cap)
        private var size = 0

        fun addBeam(x0: Float, y0: Float, z0: Float, x1: Float, y1: Float, z1: Float, thick: Float, c: Rgb, e: Float) {
            val mx = (x0 + x1) * 0.5f
            val my = (y0 + y1) * 0.5f
            val mz = (z0 + z1) * 0.5f
            val t = thick
            // Vertical quad ribbon + horizontal quad ribbon along segment (fast, crisp from any angle)
            addQuad(x0, y0 - t, z0, x1, y1 - t, z1, x1, y1 + t, z1, x0, y0 + t, z0, 0f, 1f, 0f, c, e)
            addQuad(x0 - t, y0, z0 - t, x1 - t, y1, z1 - t, x1 + t, y1, z1 + t, x0 + t, y0, z0 + t, 0f, 1f, 0f, c, e)
            // Keep midpoint solid cap
            addBox(mx, my, mz, t * 1.4f, t * 1.4f, t * 1.4f, c, e)
        }

        fun addBox(cx: Float, cy: Float, cz: Float, sx: Float, sy: Float, sz: Float, c: Rgb, e: Float) {
            val x0 = cx - sx * 0.5f; val x1 = cx + sx * 0.5f
            val y0 = cy - sy * 0.5f; val y1 = cy + sy * 0.5f
            val z0 = cz - sz * 0.5f; val z1 = cz + sz * 0.5f
            addQuad(x0, y1, z1, x1, y1, z1, x1, y1, z0, x0, y1, z0, 0f, 1f, 0f, c, e)
            addQuad(x0, y0, z0, x1, y0, z0, x1, y0, z1, x0, y0, z1, 0f, -1f, 0f, c, e)
            addQuad(x0, y0, z1, x1, y0, z1, x1, y1, z1, x0, y1, z1, 0f, 0f, 1f, c, e)
            addQuad(x1, y0, z0, x0, y0, z0, x0, y1, z0, x1, y1, z0, 0f, 0f, -1f, c, e)
            addQuad(x1, y0, z1, x1, y0, z0, x1, y1, z0, x1, y1, z1, 1f, 0f, 0f, c, e)
            addQuad(x0, y0, z0, x0, y0, z1, x0, y1, z1, x0, y1, z0, -1f, 0f, 0f, c, e)
        }

        private fun addQuad(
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
