// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.gl

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Pure Kotlin procedural 3D world builder for Voxel Bastion + all 9 offline Chaos VR worlds.
 * Uses float RGB triples (zero banned hex strings) and compact interleaved vertices:
 *   [px, py, pz, nx, ny, nz, r, g, b, emissive] (10 floats per vertex, triangles list).
 */
data class Rgb(val r: Float, val g: Float, val b: Float)

enum class SkyMood {
    DAY_EMERALD,
    COSMIC_NIGHT,
    UNDERWATER_REEF,
    GOLDEN_CANOPY,
    AURORA_SNOW,
    DINO_SUNSET,
    ORBITAL_SPACE,
    WARM_WORKSHOP,
    ZEN_TWILIGHT,
    OBSIDIAN_CINEMA,
}

enum class WorldBadgeKind {
    BASTION,
    CINEMA,
    TELESCOPE,
    CORAL,
    TREEHOUSE,
    AURORA,
    VOLCANO,
    ORBIT,
    GEARS,
    LANTERN,
}

data class WorldTheme(
    val slug: String,
    val title: String,
    val tagline: String,
    val badge: WorldBadgeKind,
    val skyMood: SkyMood,
    val skyTop: Rgb,
    val skyMid: Rgb,
    val skyHorizon: Rgb,
    val groundBounce: Rgb,
    val fogColor: Rgb,
    val fogDensity: Float,
    val sunDir: Triple<Float, Float, Float>,
    val sunColor: Rgb,
    val cardAccent: Rgb,
    val cardBottom: Rgb,
    val cameraHome: Triple<Float, Float, Float>,
    val isRestSanctuary: Boolean = false,
)

enum class DynamicMotion {
    SPIN_AND_BOB,
    ORBIT_Y,
    SWAY_X,
    DRIFT_CLOUD,
    FLOAT_UP_LOOP,
    SHADOW_SPRITE,
    SPIN_Z,
}

data class DynamicProp(
    val id: String,
    val vertices: FloatArray,
    val anchorX: Float,
    val anchorY: Float,
    val anchorZ: Float,
    val motion: DynamicMotion,
    val speed: Float,
    val radius: Float,
    val phase: Float,
    val spriteIndex: Int = -1,
)

data class SpriteTarget(
    val index: Int,
    var x: Float,
    var y: Float,
    var z: Float,
    var hitRadius: Float = 0.72f,
    var dissolved: Boolean = false,
)

data class WorldGeometry(
    val theme: WorldTheme,
    val staticVertices: FloatArray,
    val dynamicProps: List<DynamicProp>,
    val particles: FloatArray, // 8 floats: x, y, z, phase, size, r, g, b
    val spriteTargets: List<SpriteTarget>,
) {
    val staticTriangleCount: Int get() = staticVertices.size / (StereoWorldScene.FLOATS_PER_VERTEX * 3)
    val dynamicTriangleCount: Int
        get() = dynamicProps.sumOf { it.vertices.size / (StereoWorldScene.FLOATS_PER_VERTEX * 3) }
    val totalTriangleCount: Int get() = staticTriangleCount + dynamicTriangleCount
}

object StereoWorldScene {
    const val FLOATS_PER_VERTEX = 10
    const val FLOATS_PER_PARTICLE = 8
    const val VOXEL_BASTION_SLUG = "voxel-bastion"

    val ALL_THEMES: List<WorldTheme> = listOf(
        WorldTheme(
            slug = VOXEL_BASTION_SLUG,
            title = "Voxel Bastion",
            tagline = "Build walls & light emerald beacons!",
            badge = WorldBadgeKind.BASTION,
            skyMood = SkyMood.DAY_EMERALD,
            skyTop = Rgb(0.16f, 0.44f, 0.86f),
            skyMid = Rgb(0.36f, 0.68f, 0.96f),
            skyHorizon = Rgb(0.82f, 0.94f, 0.88f),
            groundBounce = Rgb(0.18f, 0.34f, 0.16f),
            fogColor = Rgb(0.76f, 0.90f, 0.86f),
            fogDensity = 0.011f,
            sunDir = Triple(0.45f, 0.78f, 0.42f),
            sunColor = Rgb(1.00f, 0.96f, 0.84f),
            cardAccent = Rgb(0.29f, 0.87f, 0.20f),
            cardBottom = Rgb(0.10f, 0.30f, 0.14f),
            cameraHome = Triple(0f, 2.5f, 7.6f),
        ),
        WorldTheme(
            slug = "02-starlight-observatory",
            title = "Starlight Dome",
            tagline = "Spinning planets & giant telescope",
            badge = WorldBadgeKind.TELESCOPE,
            skyMood = SkyMood.COSMIC_NIGHT,
            skyTop = Rgb(0.04f, 0.07f, 0.20f),
            skyMid = Rgb(0.11f, 0.13f, 0.36f),
            skyHorizon = Rgb(0.24f, 0.20f, 0.48f),
            groundBounce = Rgb(0.09f, 0.11f, 0.22f),
            fogColor = Rgb(0.16f, 0.15f, 0.36f),
            fogDensity = 0.010f,
            sunDir = Triple(-0.35f, 0.72f, 0.60f),
            sunColor = Rgb(0.84f, 0.90f, 1.00f),
            cardAccent = Rgb(0.62f, 0.48f, 0.98f),
            cardBottom = Rgb(0.11f, 0.09f, 0.28f),
            cameraHome = Triple(0f, 2.2f, 7.2f),
        ),
        WorldTheme(
            slug = "03-coral-reef-sanctuary",
            title = "Coral Lagoon",
            tagline = "Bubbles, glowing coral & mantas",
            badge = WorldBadgeKind.CORAL,
            skyMood = SkyMood.UNDERWATER_REEF,
            skyTop = Rgb(0.05f, 0.46f, 0.62f),
            skyMid = Rgb(0.06f, 0.34f, 0.50f),
            skyHorizon = Rgb(0.14f, 0.56f, 0.64f),
            groundBounce = Rgb(0.20f, 0.38f, 0.36f),
            fogColor = Rgb(0.08f, 0.42f, 0.54f),
            fogDensity = 0.022f,
            sunDir = Triple(0.20f, 0.95f, 0.24f),
            sunColor = Rgb(0.75f, 0.98f, 0.95f),
            cardAccent = Rgb(0.98f, 0.46f, 0.48f),
            cardBottom = Rgb(0.05f, 0.25f, 0.38f),
            cameraHome = Triple(0f, 2.3f, 7.0f),
        ),
        WorldTheme(
            slug = "04-emerald-treehouse-canopy",
            title = "Emerald Canopy",
            tagline = "Sky bridges & glowing fireflies",
            badge = WorldBadgeKind.TREEHOUSE,
            skyMood = SkyMood.GOLDEN_CANOPY,
            skyTop = Rgb(0.18f, 0.42f, 0.52f),
            skyMid = Rgb(0.46f, 0.66f, 0.54f),
            skyHorizon = Rgb(0.95f, 0.80f, 0.52f),
            groundBounce = Rgb(0.18f, 0.30f, 0.14f),
            fogColor = Rgb(0.72f, 0.78f, 0.54f),
            fogDensity = 0.013f,
            sunDir = Triple(0.62f, 0.56f, -0.55f),
            sunColor = Rgb(1.00f, 0.88f, 0.62f),
            cardAccent = Rgb(0.29f, 0.87f, 0.20f),
            cardBottom = Rgb(0.11f, 0.27f, 0.15f),
            cameraHome = Triple(0f, 2.9f, 7.4f),
        ),
        WorldTheme(
            slug = "05-alpine-aurora-cabin",
            title = "Aurora Cabin",
            tagline = "Cozy snowy cabin & dancing sky",
            badge = WorldBadgeKind.AURORA,
            skyMood = SkyMood.AURORA_SNOW,
            skyTop = Rgb(0.03f, 0.10f, 0.22f),
            skyMid = Rgb(0.07f, 0.22f, 0.30f),
            skyHorizon = Rgb(0.22f, 0.38f, 0.48f),
            groundBounce = Rgb(0.38f, 0.48f, 0.62f),
            fogColor = Rgb(0.22f, 0.35f, 0.48f),
            fogDensity = 0.012f,
            sunDir = Triple(-0.40f, 0.68f, 0.60f),
            sunColor = Rgb(0.82f, 0.94f, 1.00f),
            cardAccent = Rgb(0.29f, 0.92f, 0.56f),
            cardBottom = Rgb(0.07f, 0.16f, 0.28f),
            cameraHome = Triple(0f, 2.3f, 7.5f),
        ),
        WorldTheme(
            slug = "06-dino-valley-overlook",
            title = "Dino Valley",
            tagline = "Friendly giants & glowing volcano",
            badge = WorldBadgeKind.VOLCANO,
            skyMood = SkyMood.DINO_SUNSET,
            skyTop = Rgb(0.26f, 0.18f, 0.48f),
            skyMid = Rgb(0.76f, 0.38f, 0.34f),
            skyHorizon = Rgb(0.99f, 0.72f, 0.38f),
            groundBounce = Rgb(0.36f, 0.24f, 0.14f),
            fogColor = Rgb(0.92f, 0.62f, 0.40f),
            fogDensity = 0.010f,
            sunDir = Triple(0.35f, 0.42f, -0.84f),
            sunColor = Rgb(1.00f, 0.78f, 0.45f),
            cardAccent = Rgb(0.98f, 0.58f, 0.24f),
            cardBottom = Rgb(0.29f, 0.13f, 0.16f),
            cameraHome = Triple(0f, 2.8f, 8.0f),
        ),
        WorldTheme(
            slug = "07-orbital-station-cupola",
            title = "Orbit Cupola",
            tagline = "Float above a glowing blue planet",
            badge = WorldBadgeKind.ORBIT,
            skyMood = SkyMood.ORBITAL_SPACE,
            skyTop = Rgb(0.02f, 0.03f, 0.08f),
            skyMid = Rgb(0.04f, 0.06f, 0.14f),
            skyHorizon = Rgb(0.10f, 0.28f, 0.56f),
            groundBounce = Rgb(0.12f, 0.24f, 0.42f),
            fogColor = Rgb(0.04f, 0.08f, 0.18f),
            fogDensity = 0.005f,
            sunDir = Triple(0.65f, 0.50f, 0.56f),
            sunColor = Rgb(1.00f, 0.98f, 0.92f),
            cardAccent = Rgb(0.42f, 0.74f, 0.99f),
            cardBottom = Rgb(0.05f, 0.10f, 0.24f),
            cameraHome = Triple(0f, 2.0f, 5.4f),
        ),
        WorldTheme(
            slug = "08-clockwork-toy-workshop",
            title = "Toy Workshop",
            tagline = "Spinning brass gears & wooden trains",
            badge = WorldBadgeKind.GEARS,
            skyMood = SkyMood.WARM_WORKSHOP,
            skyTop = Rgb(0.26f, 0.16f, 0.12f),
            skyMid = Rgb(0.42f, 0.27f, 0.18f),
            skyHorizon = Rgb(0.68f, 0.46f, 0.28f),
            groundBounce = Rgb(0.32f, 0.20f, 0.12f),
            fogColor = Rgb(0.48f, 0.31f, 0.20f),
            fogDensity = 0.012f,
            sunDir = Triple(0.32f, 0.74f, 0.58f),
            sunColor = Rgb(1.00f, 0.88f, 0.66f),
            cardAccent = Rgb(0.96f, 0.76f, 0.28f),
            cardBottom = Rgb(0.26f, 0.15f, 0.09f),
            cameraHome = Triple(0f, 2.3f, 7.0f),
        ),
        WorldTheme(
            slug = "01-caliber-obsidian-cinema",
            title = "Obsidian Cinema",
            tagline = "Your cozy big-screen VR theater",
            badge = WorldBadgeKind.CINEMA,
            skyMood = SkyMood.OBSIDIAN_CINEMA,
            skyTop = Rgb(0.04f, 0.06f, 0.13f),
            skyMid = Rgb(0.08f, 0.12f, 0.22f),
            skyHorizon = Rgb(0.14f, 0.24f, 0.26f),
            groundBounce = Rgb(0.08f, 0.12f, 0.16f),
            fogColor = Rgb(0.08f, 0.11f, 0.18f),
            fogDensity = 0.010f,
            sunDir = Triple(0.0f, 0.55f, -0.82f),
            sunColor = Rgb(0.75f, 0.96f, 0.78f),
            cardAccent = Rgb(0.29f, 0.87f, 0.20f),
            cardBottom = Rgb(0.06f, 0.09f, 0.17f),
            cameraHome = Triple(0f, 2.4f, 7.2f),
        ),
        WorldTheme(
            slug = "09-zen-lantern-courtyard",
            title = "Lantern Garden",
            tagline = "Peaceful rest & glowing lanterns",
            badge = WorldBadgeKind.LANTERN,
            skyMood = SkyMood.ZEN_TWILIGHT,
            skyTop = Rgb(0.08f, 0.11f, 0.26f),
            skyMid = Rgb(0.22f, 0.20f, 0.42f),
            skyHorizon = Rgb(0.62f, 0.42f, 0.48f),
            groundBounce = Rgb(0.18f, 0.24f, 0.22f),
            fogColor = Rgb(0.36f, 0.28f, 0.40f),
            fogDensity = 0.013f,
            sunDir = Triple(0.28f, 0.46f, -0.84f),
            sunColor = Rgb(1.00f, 0.84f, 0.68f),
            cardAccent = Rgb(0.98f, 0.72f, 0.54f),
            cardBottom = Rgb(0.14f, 0.13f, 0.26f),
            cameraHome = Triple(0f, 2.1f, 6.8f),
            isRestSanctuary = true,
        ),
    )

    fun themeFor(slug: String): WorldTheme =
        ALL_THEMES.firstOrNull { it.slug == slug } ?: ALL_THEMES.first()

    fun buildWorld(slug: String): WorldGeometry {
        val theme = themeFor(slug)
        val mesh = MeshBuilder()
        val dynamics = mutableListOf<DynamicProp>()
        val sprites = mutableListOf<SpriteTarget>()
        val rng = Random(slug.hashCode())

        when (theme.slug) {
            VOXEL_BASTION_SLUG -> buildVoxelBastion(mesh, dynamics, sprites, rng)
            "01-caliber-obsidian-cinema" -> buildObsidianCinema(mesh, dynamics)
            "02-starlight-observatory" -> buildStarlightObservatory(mesh, dynamics)
            "03-coral-reef-sanctuary" -> buildCoralReef(mesh, dynamics, rng)
            "04-emerald-treehouse-canopy" -> buildEmeraldTreehouse(mesh, dynamics, rng)
            "05-alpine-aurora-cabin" -> buildAlpineAuroraCabin(mesh, dynamics, rng)
            "06-dino-valley-overlook" -> buildDinoValley(mesh, dynamics, rng)
            "07-orbital-station-cupola" -> buildOrbitalCupola(mesh, dynamics)
            "08-clockwork-toy-workshop" -> buildToyWorkshop(mesh, dynamics)
            "09-zen-lantern-courtyard" -> buildZenLanternCourtyard(mesh, dynamics, rng)
            else -> buildVoxelBastion(mesh, dynamics, sprites, rng)
        }

        val particles = buildParticles(theme.skyMood, rng)
        return WorldGeometry(theme, mesh.toFloatArray(), dynamics, particles, sprites)
    }

    fun buildPlayerBlockMesh(color: Rgb, emissive: Float, size: Float = 0.72f): FloatArray {
        val b = MeshBuilder()
        b.addBox(0f, 0f, 0f, size, size, size, color, emissive)
        return b.toFloatArray()
    }

    fun findGazedSpriteIndex(
        camPos: FloatArray,
        forward: FloatArray,
        sprites: List<SpriteTarget>,
        maxDistance: Float = 24f,
    ): Int {
        var bestIdx = -1
        var bestDist = maxDistance
        for (s in sprites) {
            if (s.dissolved) continue
            val dx = s.x - camPos[0]
            val dy = s.y - camPos[1]
            val dz = s.z - camPos[2]
            val proj = dx * forward[0] + dy * forward[1] + dz * forward[2]
            if (proj <= 0.5f || proj > bestDist) continue
            val perpSq = (dx * dx + dy * dy + dz * dz) - proj * proj
            val rad = s.hitRadius * 1.15f
            if (perpSq <= rad * rad) {
                bestDist = proj
                bestIdx = s.index
            }
        }
        return bestIdx
    }

    private fun buildVoxelBastion(
        m: MeshBuilder,
        dyn: MutableList<DynamicProp>,
        sprites: MutableList<SpriteTarget>,
        rng: Random,
    ) {
        val grass = Rgb(0.26f, 0.70f, 0.24f)
        val grassLight = Rgb(0.35f, 0.80f, 0.28f)
        val dirt = Rgb(0.46f, 0.32f, 0.20f)
        val stone = Rgb(0.50f, 0.54f, 0.60f)
        val stoneDark = Rgb(0.34f, 0.38f, 0.45f)
        val wood = Rgb(0.44f, 0.28f, 0.16f)
        val leafA = Rgb(0.18f, 0.52f, 0.20f)
        val leafB = Rgb(0.24f, 0.64f, 0.24f)
        val emerald = Rgb(0.29f, 0.87f, 0.20f)
        val gold = Rgb(0.98f, 0.84f, 0.32f)
        val water = Rgb(0.20f, 0.64f, 0.86f)

        // Surrounding sunlit water plane
        m.addBox(0f, -1.6f, -4f, 95f, 0.4f, 95f, water, 0.08f)

        // Stepped floating emerald meadow island
        for (gx in -7..7) {
            for (gz in -9..3) {
                val dist = sqrt((gx * gx + (gz + 3) * (gz + 3)).toFloat())
                if (dist > 7.4f) continue
                val h = if (dist < 3.6f) 0.6f else if (dist < 5.6f) 0.2f else -0.25f
                val top = if ((gx + gz) % 2 == 0) grassLight else grass
                m.addBox(gx.toFloat(), h - 0.5f, gz.toFloat(), 0.99f, 1.0f, 0.99f, top, 0f)
                m.addBox(gx.toFloat(), h - 1.4f, gz.toFloat(), 0.99f, 0.9f, 0.99f, dirt, 0f)
            }
        }

        // Detailed cobblestone entry path with stone edging curbs
        for (pz in -1..2) {
            m.addBox(-0.68f, 0.24f, pz.toFloat(), 0.92f, 0.22f, 0.44f, stone, 0f)
            m.addBox(0.68f, 0.24f, pz.toFloat() - 0.24f, 0.92f, 0.22f, 0.44f, stoneDark, 0f)
            m.addBox(0f, 0.25f, pz.toFloat() + 0.24f, 0.78f, 0.23f, 0.42f, stone, 0f)
            m.addBox(-1.26f, 0.30f, pz.toFloat(), 0.24f, 0.32f, 0.94f, stoneDark, 0f)
            m.addBox(1.26f, 0.30f, pz.toFloat(), 0.24f, 0.32f, 0.94f, stoneDark, 0f)
        }
        // Glowing warm iron lanterns flanking the courtyard path
        val iron = Rgb(0.20f, 0.23f, 0.28f)
        val warmLantern = Rgb(1.0f, 0.85f, 0.45f)
        for (side in listOf(-1.65f, 1.65f)) {
            for (lz in listOf(-0.2f, 1.8f)) {
                m.addBox(side, 0.95f, lz, 0.14f, 1.6f, 0.14f, iron, 0f)
                m.addBox(side * 0.88f, 1.72f, lz, 0.46f, 0.10f, 0.14f, iron, 0f)
                m.addBox(side * 0.78f, 1.48f, lz, 0.26f, 0.34f, 0.26f, warmLantern, 0.96f)
                m.addPyramid(side * 0.78f, 1.65f, lz, 0.20f, 0.14f, iron, 0f)
            }
        }

        // Bastion Fortress walls + stepped battlements + side/back crenellations + corner crystal spires
        val baseY = 0.6f
        for (x in -3..3) {
            if (x == 0) continue // gate opening
            m.addBox(x.toFloat(), baseY + 1.0f, -1.5f, 0.98f, 2.0f, 0.85f, stone, 0f)
            m.addBox(x.toFloat(), baseY + 2.06f, -1.5f, 1.02f, 0.18f, 0.96f, stoneDark, 0f)
            if (x % 2 != 0) m.addBox(x.toFloat(), baseY + 2.38f, -1.5f, 0.62f, 0.48f, 0.9f, stoneDark, 0f)
        }
        // Side parapet walls with stepped battlements
        for (sx in listOf(-3.2f, 3.2f)) {
            for (z in listOf(-2.7f, -3.8f, -4.9f)) {
                m.addBox(sx, baseY + 1.1f, z, 0.85f, 2.2f, 1.06f, stoneDark, 0f)
                m.addBox(sx, baseY + 2.42f, z, 0.94f, 0.42f, 0.52f, stone, 0f)
            }
        }
        // Back wall with stepped battlements
        m.addBox(0f, baseY + 1.4f, -6.2f, 6.6f, 2.8f, 0.9f, stoneDark, 0f)
        for (bx in -2..2) {
            m.addBox(bx * 1.1f, baseY + 3.02f, -6.2f, 0.62f, 0.48f, 0.94f, stone, 0f)
        }
        val towerCoords = listOf(-3.2f to -1.6f, 3.2f to -1.6f, -3.2f to -6.0f, 3.2f to -6.0f)
        for ((tx, tz) in towerCoords) {
            m.addBox(tx, baseY + 2.1f, tz, 1.6f, 4.2f, 1.6f, stone, 0f)
            m.addBox(tx, baseY + 4.4f, tz, 1.95f, 0.45f, 1.95f, stoneDark, 0f)
            // Corner battlements around each tower rim
            for (ox in listOf(-0.74f, 0.74f)) {
                for (oz in listOf(-0.74f, 0.74f)) {
                    m.addBox(tx + ox, baseY + 4.82f, tz + oz, 0.42f, 0.42f, 0.42f, stone, 0f)
                }
            }
            m.addPyramid(tx, baseY + 4.65f, tz, 1.15f, 1.35f, Rgb(0.24f, 0.52f, 0.16f), 0f)
            // Crystal spire crowning each corner tower
            m.addOctahedron(tx, baseY + 6.32f, tz, 0.28f, 0.62f, emerald, 0.92f)
            // Glowing emerald torch slit on front face
            m.addBox(tx, baseY + 2.8f, tz + 0.82f, 0.34f, 0.62f, 0.12f, emerald, 0.95f)
        }

        // Gatehouse arch with flanking stone columns + keystone + glowing emerald crest
        m.addBox(-0.88f, baseY + 1.35f, -1.16f, 0.44f, 2.7f, 0.44f, stone, 0f)
        m.addBox(0.88f, baseY + 1.35f, -1.16f, 0.44f, 2.7f, 0.44f, stone, 0f)
        m.addBox(0f, baseY + 2.4f, -1.5f, 2.3f, 0.65f, 1.05f, stoneDark, 0f)
        m.addBox(0f, baseY + 2.55f, -0.98f, 0.52f, 0.72f, 0.24f, gold, 0.38f)
        m.addBox(0f, baseY + 3.05f, -1.5f, 0.72f, 0.72f, 0.72f, emerald, 1.0f)

        // Central Beacon Pedestal & soaring vertical light beam
        m.addBox(0f, baseY + 0.4f, -3.9f, 2.6f, 0.8f, 2.6f, stoneDark, 0f)
        m.addBox(0f, baseY + 1.0f, -3.9f, 1.6f, 0.5f, 1.6f, gold, 0.35f)
        m.addBox(0f, baseY + 10.5f, -3.9f, 0.24f, 18.0f, 0.24f, emerald, 1.0f)

        // Multi-tiered stylized pine trees with tapered trunks and 4 foliage tiers
        val trees = listOf(
            Triple(-5.4f, 0.2f, -2.0f), Triple(5.2f, 0.2f, -2.4f),
            Triple(-5.2f, 0.2f, -5.6f), Triple(5.5f, 0.2f, -5.2f),
            Triple(-4.4f, 0.1f, 1.6f), Triple(4.6f, 0.1f, 1.3f),
        )
        for ((tx, ty, tz) in trees) {
            m.addBox(tx, ty + 0.45f, tz, 0.66f, 0.9f, 0.66f, wood, 0f)
            m.addBox(tx, ty + 1.25f, tz, 0.46f, 0.9f, 0.46f, wood, 0f)
            m.addBox(tx, ty + 1.95f, tz, 2.15f, 0.72f, 2.15f, leafA, 0f)
            m.addBox(tx, ty + 2.62f, tz, 1.68f, 0.68f, 1.68f, leafB, 0f)
            m.addBox(tx, ty + 3.22f, tz, 1.18f, 0.60f, 1.18f, leafA, 0.04f)
            m.addBox(tx, ty + 3.74f, tz, 0.68f, 0.54f, 0.68f, leafB, 0.08f)
        }

        // Cute scattered wildflower blocks
        val petals = listOf(gold, Rgb(0.98f, 0.55f, 0.68f), Rgb(0.98f, 0.98f, 0.95f))
        for (i in 0 until 14) {
            val angle = rng.nextFloat() * 2f * PI.toFloat()
            val rad = 3.2f + rng.nextFloat() * 3.1f
            val fx = cos(angle) * rad
            val fz = -3f + sin(angle) * rad
            if (fz < -0.5f && fz > -6.5f && fx > -3.5f && fx < 3.5f) continue
            m.addBox(fx, 0.55f, fz, 0.24f, 0.24f, 0.24f, petals[i % petals.size], 0.25f)
        }

        // Rotating Emerald Beacon Crystal
        val crystal = MeshBuilder().apply {
            addOctahedron(0f, 0f, 0f, 0.72f, 1.05f, emerald, 1.0f)
        }.toFloatArray()
        dyn += DynamicProp("beacon-core", crystal, 0f, baseY + 2.55f, -3.9f, DynamicMotion.SPIN_AND_BOB, 1.4f, 0.22f, 0f)

        // Fluffy voxel clouds drifting peacefully overhead
        val cloudCol = Rgb(0.98f, 0.99f, 1.0f)
        val cloudSpecs = listOf(
            Triple(-10f, 10.5f, -14f), Triple(6f, 11.8f, -18f),
            Triple(12f, 9.8f, -10f), Triple(-4f, 12.2f, -22f),
        )
        for ((i, c) in cloudSpecs.withIndex()) {
            val cm = MeshBuilder().apply {
                addBox(0f, 0f, 0f, 4.6f, 0.85f, 2.2f, cloudCol, 0.16f)
                addBox(-0.6f, 0.55f, 0.1f, 2.6f, 0.65f, 1.5f, cloudCol, 0.16f)
            }.toFloatArray()
            dyn += DynamicProp("cloud-$i", cm, c.first, c.second, c.third, DynamicMotion.DRIFT_CLOUD, 0.55f + i * 0.12f, 18f, i * 1.6f)
        }

        // 6 friendly orbiting Shadow Sprites to tap/dissolve with gaze!
        val spriteCol = Rgb(0.32f, 0.24f, 0.52f)
        val eyeCol = Rgb(0.99f, 0.92f, 0.44f)
        val spriteMesh = MeshBuilder().apply {
            addBox(0f, 0f, 0f, 0.68f, 0.68f, 0.68f, spriteCol, 0.35f)
            addBox(-0.16f, 0.08f, 0.36f, 0.14f, 0.14f, 0.08f, eyeCol, 1.0f)
            addBox(0.16f, 0.08f, 0.36f, 0.14f, 0.14f, 0.08f, eyeCol, 1.0f)
            addBox(0f, 0.44f, 0f, 0.22f, 0.22f, 0.22f, emerald, 0.9f)
        }.toFloatArray()
        for (i in 0 until 6) {
            val ang = i * (2f * PI.toFloat() / 6f)
            val rad = 4.6f
            val sx = cos(ang) * rad
            val sz = -2.2f + sin(ang) * rad
            val sy = 2.0f + (i % 3) * 0.45f
            sprites += SpriteTarget(i, sx, sy, sz, hitRadius = 0.8f)
            dyn += DynamicProp(
                id = "sprite-$i",
                vertices = spriteMesh,
                anchorX = 0f,
                anchorY = sy,
                anchorZ = -2.2f,
                motion = DynamicMotion.SHADOW_SPRITE,
                speed = 0.35f,
                radius = rad,
                phase = ang,
                spriteIndex = i,
            )
        }
    }

    private fun buildObsidianCinema(m: MeshBuilder, dyn: MutableList<DynamicProp>) {
        val floor = Rgb(0.08f, 0.11f, 0.18f)
        val riserCol = Rgb(0.11f, 0.15f, 0.23f)
        val cushion = Rgb(0.24f, 0.29f, 0.40f)
        val armrest = Rgb(0.16f, 0.21f, 0.30f)
        val frame = Rgb(0.14f, 0.19f, 0.28f)
        val acoustic = Rgb(0.12f, 0.16f, 0.24f)
        val emerald = Rgb(0.29f, 0.87f, 0.20f)
        val screenGlow = Rgb(0.24f, 0.62f, 0.48f)
        val warmLamp = Rgb(0.98f, 0.82f, 0.48f)

        m.addBox(0f, -0.2f, -2f, 24f, 0.4f, 26f, floor, 0f)
        // Curved stage apron deck beneath the screen
        m.addBox(0f, 0.22f, -9.2f, 14.5f, 0.5f, 3.0f, riserCol, 0f)
        m.addBox(0f, 0.48f, -7.72f, 14.2f, 0.08f, 0.14f, emerald, 0.82f)

        // Raked stadium seating rows (4 stepped risers with individual cushioned seats & armrests)
        for (row in 0..3) {
            val z = 2.6f + row * 1.85f
            val y = row * 0.48f
            m.addBox(0f, y, z, 14.4f, 0.48f, 1.55f, riserCol, 0f)
            // Continuous glowing emerald aisle guide light strips on left & right stairs
            m.addBox(-6.9f, y + 0.26f, z, 0.14f, 0.06f, 1.52f, emerald, 0.90f)
            m.addBox(6.9f, y + 0.26f, z, 0.14f, 0.06f, 1.52f, emerald, 0.90f)
            for (sx in listOf(-4.8f, -3.2f, -1.6f, 0.0f, 1.6f, 3.2f, 4.8f)) {
                m.addBox(sx, y + 0.44f, z - 0.12f, 1.18f, 0.34f, 0.82f, cushion, 0f)
                m.addBox(sx, y + 0.92f, z + 0.30f, 1.18f, 0.86f, 0.24f, cushion, 0f)
                m.addBox(sx - 0.62f, y + 0.62f, z - 0.04f, 0.14f, 0.32f, 0.72f, armrest, 0f)
                m.addBox(sx + 0.62f, y + 0.62f, z - 0.04f, 0.14f, 0.32f, 0.72f, armrest, 0f)
            }
        }

        // Grand curved cinema screen built from 9 angled panels + proscenium arch valance & beveled pillars
        for (i in -4..4) {
            val ang = i * 0.105f
            val px = sin(ang) * 14f
            val pz = -10.5f + (1f - cos(ang)) * 14f
            val panelColor = if (i % 2 == 0) screenGlow else Rgb(0.20f, 0.48f, 0.72f)
            m.addBox(px, 3.8f, pz, 1.72f, 5.4f, 0.25f, panelColor, 0.82f)
            m.addBox(px, 6.7f, pz, 1.84f, 0.44f, 0.52f, frame, 0f)
            m.addBox(px, 7.25f, pz + 0.14f, 1.92f, 0.68f, 0.68f, riserCol, 0f)
            m.addBox(px, 0.9f, pz, 1.84f, 0.44f, 0.52f, frame, 0f)
        }
        // Beveled proscenium arch side pillars framing the curved screen
        for (s in listOf(-6.8f, 6.8f)) {
            m.addBox(s, 3.9f, -8.5f, 1.05f, 7.8f, 1.15f, riserCol, 0f)
            m.addBox(s * 0.91f, 3.9f, -8.1f, 0.22f, 6.6f, 0.22f, emerald, 0.72f)
        }
        // Theater side columns with warm sconces + fluted acoustic wall panels between bays
        for (s in listOf(-8.5f, 8.5f)) {
            for (z in listOf(-6f, -1f, 4f)) {
                m.addBox(s, 4.0f, z, 0.85f, 8.0f, 0.85f, frame, 0f)
                m.addBox(s * 0.92f, 4.2f, z, 0.35f, 1.4f, 0.35f, warmLamp, 0.9f)
            }
            for (bz in listOf(-4.2f, -2.8f, 0.8f, 2.2f)) {
                m.addBox(s * 0.98f, 3.8f, bz, 0.28f, 6.4f, 0.65f, acoustic, 0f)
                m.addBox(s * 0.95f, 3.8f, bz, 0.12f, 5.8f, 0.22f, riserCol, 0f)
            }
        }
        val reel = MeshBuilder().apply {
            addOctahedron(0f, 0f, 0f, 0.55f, 0.55f, emerald, 1.0f)
        }.toFloatArray()
        dyn += DynamicProp("cinema-orb-l", reel, -6.2f, 4.0f, -6.8f, DynamicMotion.SPIN_AND_BOB, 1.1f, 0.4f, 0f)
        dyn += DynamicProp("cinema-orb-r", reel, 6.2f, 4.0f, -6.8f, DynamicMotion.SPIN_AND_BOB, 1.1f, 0.4f, 2.1f)
    }

    private fun buildStarlightObservatory(m: MeshBuilder, dyn: MutableList<DynamicProp>) {
        val marble = Rgb(0.24f, 0.26f, 0.42f)
        val gold = Rgb(0.95f, 0.78f, 0.34f)
        val dome = Rgb(0.18f, 0.22f, 0.38f)
        val brass = Rgb(0.84f, 0.66f, 0.30f)

        m.addCylinder(0f, -0.15f, -3f, 11.5f, 0.4f, 24, marble, 0f)
        m.addCylinder(0f, 0.10f, -3f, 6.2f, 0.18f, 20, gold, 0.3f)

        // Towering arched observatory ribs framing the starry cosmos
        for (i in 0 until 8) {
            val ang = i * (2f * PI.toFloat() / 8f)
            val rx = cos(ang) * 10.6f
            val rz = -3f + sin(ang) * 10.6f
            m.addBox(rx, 4.6f, rz, 0.65f, 9.2f, 0.65f, dome, 0.05f)
            m.addBox(rx * 0.96f, 7.6f, rz * 0.96f - 0.1f, 0.35f, 0.35f, 0.35f, Rgb(0.68f, 0.84f, 1.0f), 0.95f)
        }
        // Central glowing Sun + orbiting colorful planets (orrery!)
        val sunMesh = MeshBuilder().apply {
            addOctahedron(0f, 0f, 0f, 1.35f, 1.35f, Rgb(1.0f, 0.88f, 0.38f), 1.0f)
        }.toFloatArray()
        dyn += DynamicProp("orrery-sun", sunMesh, 0f, 3.8f, -4.5f, DynamicMotion.SPIN_AND_BOB, 0.7f, 0.2f, 0f)

        val pSpecs = listOf(
            Triple(2.6f, 0.42f, Rgb(0.32f, 0.82f, 0.96f)),
            Triple(3.9f, 0.62f, Rgb(0.96f, 0.56f, 0.34f)),
            Triple(5.4f, 0.50f, Rgb(0.29f, 0.87f, 0.20f)),
        )
        for ((i, spec) in pSpecs.withIndex()) {
            val pm = MeshBuilder().apply {
                addOctahedron(0f, 0f, 0f, spec.second, spec.second, spec.third, 0.75f)
                if (i == 1) addCylinder(0f, 0f, 0f, spec.second * 1.9f, 0.06f, 12, gold, 0.55f)
            }.toFloatArray()
            dyn += DynamicProp("planet-$i", pm, 0f, 3.8f + (i - 1) * 0.5f, -4.5f, DynamicMotion.ORBIT_Y, 0.55f - i * 0.12f, spec.first, i * 2.1f)
        }

        // Giant stylized brass telescope angled toward the stars
        m.addBox(-4.2f, 1.3f, -1.6f, 1.1f, 2.6f, 1.1f, dome, 0f)
        for (seg in 0..4) {
            val t = seg.toFloat()
            m.addBox(-4.2f + t * 0.65f, 2.9f + t * 0.48f, -1.6f - t * 0.85f, 0.95f - t * 0.08f, 0.95f - t * 0.08f, 1.1f, brass, 0.15f)
        }
    }

    private fun buildCoralReef(m: MeshBuilder, dyn: MutableList<DynamicProp>, rng: Random) {
        val sand = Rgb(0.84f, 0.76f, 0.56f)
        val rock = Rgb(0.24f, 0.44f, 0.54f)
        val coralPalette = listOf(
            Rgb(0.98f, 0.44f, 0.52f),
            Rgb(0.98f, 0.68f, 0.30f),
            Rgb(0.68f, 0.44f, 0.96f),
            Rgb(0.28f, 0.90f, 0.68f),
        )
        m.addBox(0f, -0.35f, -4f, 70f, 0.6f, 70f, sand, 0.05f)
        // Coral canyon mounds & vibrant branching fans
        for (i in 0 until 24) {
            val ang = rng.nextFloat() * 2f * PI.toFloat()
            val rad = 3.2f + rng.nextFloat() * 9.5f
            val cx = cos(ang) * rad
            val cz = -3.8f + sin(ang) * rad
            val h = 1.1f + rng.nextFloat() * 2.8f
            m.addCylinder(cx, h * 0.35f, cz, 1.1f + rng.nextFloat() * 0.9f, h * 0.7f, 6, rock, 0.05f)
            val col = coralPalette[i % coralPalette.size]
            m.addBox(cx, h + 0.35f, cz, 0.48f, 1.3f, 0.48f, col, 0.38f)
            m.addBox(cx - 0.55f, h + 0.85f, cz, 0.42f, 0.95f, 0.42f, col, 0.38f)
            m.addBox(cx + 0.55f, h + 0.7f, cz, 0.42f, 0.85f, 0.42f, col, 0.38f)
        }
        // Giant glowing pearl clam focal centerpiece
        m.addBox(0f, 0.5f, -4.6f, 2.8f, 0.9f, 2.0f, Rgb(0.84f, 0.48f, 0.64f), 0.22f)
        val pearl = MeshBuilder().apply {
            addOctahedron(0f, 0f, 0f, 0.78f, 0.78f, Rgb(0.95f, 0.98f, 1.0f), 0.95f)
        }.toFloatArray()
        dyn += DynamicProp("reef-pearl", pearl, 0f, 1.75f, -4.6f, DynamicMotion.SPIN_AND_BOB, 0.9f, 0.18f, 0f)

        // Friendly gliding manta silhouettes overhead
        val mantaMesh = MeshBuilder().apply {
            addPyramid(0f, 0f, 0f, 2.1f, 0.38f, Rgb(0.18f, 0.56f, 0.78f), 0.28f)
            addBox(0f, 0f, 1.2f, 0.18f, 0.14f, 2.0f, Rgb(0.28f, 0.72f, 0.88f), 0.25f)
        }.toFloatArray()
        for (i in 0 until 3) {
            dyn += DynamicProp("manta-$i", mantaMesh, 0f, 5.2f + i * 1.1f, -5.5f, DynamicMotion.ORBIT_Y, 0.32f + i * 0.08f, 5.8f + i * 1.6f, i * 2.0f)
        }
    }

    private fun buildEmeraldTreehouse(m: MeshBuilder, dyn: MutableList<DynamicProp>, rng: Random) {
        val bark = Rgb(0.42f, 0.26f, 0.16f)
        val plank = Rgb(0.66f, 0.46f, 0.26f)
        val leafA = Rgb(0.18f, 0.56f, 0.20f)
        val leafB = Rgb(0.29f, 0.76f, 0.24f)
        val emerald = Rgb(0.29f, 0.87f, 0.20f)
        val lantern = Rgb(1.0f, 0.86f, 0.44f)

        m.addBox(0f, -3.5f, -4f, 80f, 0.6f, 80f, Rgb(0.14f, 0.34f, 0.14f), 0f)
        val trunks = listOf(
            Triple(-4.6f, -3.5f, 1.6f), Triple(4.8f, -4.5f, 1.7f),
            Triple(0f, -8.5f, 2.1f), Triple(-8.2f, -10f, 1.9f), Triple(8.4f, -10.5f, 1.9f),
        )
        for ((tx, tz, r) in trunks) {
            m.addCylinder(tx, 3.2f, tz, r, 13.5f, 8, bark, 0f)
            m.addBox(tx, 7.6f, tz, r * 4.8f, 2.2f, r * 4.8f, leafA, 0.04f)
            m.addBox(tx, 9.2f, tz, r * 3.4f, 1.8f, r * 3.4f, leafB, 0.08f)
        }
        // Cozy elevated wooden treehouse decks & connecting bridge
        m.addBox(-4.6f, 2.2f, -3.5f, 4.6f, 0.4f, 4.6f, plank, 0f)
        m.addBox(-4.6f, 3.7f, -3.5f, 3.2f, 2.6f, 3.2f, bark, 0f)
        m.addPyramid(-4.6f, 5.0f, -3.5f, 2.7f, 1.9f, emerald, 0.12f)
        m.addBox(-3.0f, 3.6f, -2.5f, 0.3f, 0.9f, 0.9f, lantern, 0.95f)

        m.addBox(4.8f, 2.6f, -4.5f, 4.4f, 0.4f, 4.4f, plank, 0f)
        m.addBox(4.8f, 4.0f, -4.5f, 2.8f, 2.4f, 2.8f, plank, 0f)
        m.addPyramid(4.8f, 5.2f, -4.5f, 2.5f, 1.8f, leafB, 0.1f)
        m.addBox(3.4f, 3.9f, -3.6f, 0.3f, 0.9f, 0.9f, lantern, 0.95f)

        // Rope-bridge planks linking left and right treehouses
        for (i in -3..3) {
            m.addBox(i * 0.95f, 2.25f + (if (i == 0) -0.18f else 0f), -4.0f, 0.78f, 0.18f, 1.6f, plank, 0f)
        }

        // Bobbing emerald lanterns
        val lanMesh = MeshBuilder().apply {
            addOctahedron(0f, 0f, 0f, 0.36f, 0.52f, emerald, 1.0f)
        }.toFloatArray()
        for (i in 0 until 8) {
            val lx = -6f + rng.nextFloat() * 12f
            val ly = 3.2f + rng.nextFloat() * 2.2f
            val lz = -2f - rng.nextFloat() * 5.5f
            dyn += DynamicProp("canopy-lantern-$i", lanMesh, lx, ly, lz, DynamicMotion.SPIN_AND_BOB, 1.2f, 0.25f, i * 0.9f)
        }
    }

    private fun buildAlpineAuroraCabin(m: MeshBuilder, dyn: MutableList<DynamicProp>, rng: Random) {
        val snow = Rgb(0.90f, 0.94f, 0.98f)
        val ice = Rgb(0.42f, 0.68f, 0.88f)
        val log = Rgb(0.46f, 0.28f, 0.16f)
        val roof = Rgb(0.28f, 0.34f, 0.44f)
        val glow = Rgb(1.0f, 0.82f, 0.42f)
        val pine = Rgb(0.14f, 0.38f, 0.28f)

        m.addBox(0f, -0.2f, -4f, 90f, 0.4f, 90f, snow, 0.12f)
        // Mirror-like frozen pond disk in foreground
        m.addCylinder(0f, 0.04f, -0.5f, 4.4f, 0.08f, 18, ice, 0.32f)

        // Majestic snow-capped mountain ring
        for (i in 0 until 10) {
            val ang = i * (2f * PI.toFloat() / 10f)
            val px = cos(ang) * 24f
            val pz = -6f + sin(ang) * 24f
            val h = 11f + (i % 3) * 4.5f
            m.addPyramid(px, 0f, pz, 8.2f, h, Rgb(0.32f, 0.40f, 0.56f), 0.05f)
            m.addPyramid(px, h * 0.64f, pz, 3.0f, h * 0.38f, snow, 0.22f)
        }

        // Cozy A-frame cabin with warm glowing windows
        m.addBox(0f, 1.3f, -6.2f, 4.4f, 2.6f, 3.8f, log, 0f)
        m.addPyramid(0f, 2.6f, -6.2f, 3.4f, 2.8f, roof, 0f)
        m.addBox(1.2f, 4.2f, -6.8f, 0.7f, 1.6f, 0.7f, Rgb(0.45f, 0.46f, 0.52f), 0f)
        m.addBox(-0.8f, 1.4f, -4.25f, 1.1f, 1.1f, 0.15f, glow, 1.0f)
        m.addBox(0.9f, 1.4f, -4.25f, 1.1f, 1.1f, 0.15f, glow, 1.0f)

        // Snow-dusted pine grove
        for (i in 0 until 14) {
            val sx = if (i % 2 == 0) -4.2f - rng.nextFloat() * 7f else 4.2f + rng.nextFloat() * 7f
            val sz = -2f - rng.nextFloat() * 9f
            m.addBox(sx, 0.6f, sz, 0.45f, 1.2f, 0.45f, log, 0f)
            m.addPyramid(sx, 1.2f, sz, 1.4f, 2.8f, pine, 0f)
            m.addPyramid(sx, 2.7f, sz, 0.85f, 1.5f, snow, 0.18f)
        }

        // Rising gentle chimney puffs
        val puff = MeshBuilder().apply {
            addOctahedron(0f, 0f, 0f, 0.42f, 0.35f, snow, 0.45f)
        }.toFloatArray()
        for (i in 0 until 4) {
            dyn += DynamicProp("smoke-$i", puff, 1.2f, 5.2f + i * 0.9f, -6.8f, DynamicMotion.FLOAT_UP_LOOP, 0.7f, 3.6f, i * 1.4f)
        }
    }

    private fun buildDinoValley(m: MeshBuilder, dyn: MutableList<DynamicProp>, rng: Random) {
        val mesa = Rgb(0.76f, 0.44f, 0.28f)
        val lush = Rgb(0.32f, 0.60f, 0.24f)
        val lava = Rgb(1.0f, 0.42f, 0.16f)
        val volcano = Rgb(0.32f, 0.24f, 0.28f)
        val dinoCol = Rgb(0.28f, 0.68f, 0.44f)

        m.addBox(0f, -0.3f, -5f, 95f, 0.6f, 95f, lush, 0f)
        // Dramatic smoking volcano in distance
        m.addPyramid(0f, 0f, -24f, 12.5f, 13.5f, volcano, 0.02f)
        m.addCylinder(0f, 12.8f, -24f, 2.6f, 1.1f, 10, lava, 1.0f)

        // Mesa cliff walls left & right
        for (s in listOf(-13f, 13f)) {
            m.addBox(s, 3.2f, -10f, 7.5f, 6.4f, 16f, mesa, 0f)
            m.addBox(s, 6.5f, -10f, 8.2f, 0.6f, 16.5f, lush, 0f)
        }
        // Friendly geometric sauropod pair on the valley floor
        fun addDino(dx: Float, dz: Float, scale: Float, col: Rgb) {
            m.addBox(dx, 2.2f * scale, dz, 1.8f * scale, 1.5f * scale, 3.2f * scale, col, 0.08f)
            for (lx in listOf(-0.6f, 0.6f)) {
                for (lz in listOf(-1.1f, 1.0f)) {
                    m.addBox(dx + lx * scale, 0.85f * scale, dz + lz * scale, 0.55f * scale, 1.7f * scale, 0.55f * scale, col, 0f)
                }
            }
            m.addBox(dx, 4.0f * scale, dz + 1.8f * scale, 0.72f * scale, 2.8f * scale, 0.72f * scale, col, 0.08f)
            m.addBox(dx, 5.4f * scale, dz + 2.3f * scale, 0.9f * scale, 0.72f * scale, 1.2f * scale, col, 0.12f)
            m.addBox(dx, 1.8f * scale, dz - 2.3f * scale, 0.55f * scale, 0.55f * scale, 2.6f * scale, col, 0f)
        }
        addDino(-3.6f, -7.8f, 1.05f, dinoCol)
        addDino(4.2f, -9.2f, 0.82f, Rgb(0.82f, 0.52f, 0.28f))

        // Palm ferns
        for (i in 0 until 10) {
            val fx = -8f + rng.nextFloat() * 16f
            val fz = -2f - rng.nextFloat() * 10f
            if (fx > -2f && fx < 2f) continue
            m.addBox(fx, 1.2f, fz, 0.4f, 2.4f, 0.4f, Rgb(0.46f, 0.30f, 0.16f), 0f)
            m.addBox(fx, 2.5f, fz, 2.1f, 0.4f, 2.1f, lush, 0.05f)
        }

        // Gliding prehistoric bird silhouette overhead
        val glider = MeshBuilder().apply {
            addBox(0f, 0f, 0f, 2.6f, 0.18f, 0.55f, Rgb(0.92f, 0.62f, 0.30f), 0.25f)
        }.toFloatArray()
        dyn += DynamicProp("sky-glider", glider, 0f, 7.6f, -10f, DynamicMotion.ORBIT_Y, 0.48f, 7.5f, 0.7f)
    }

    private fun buildOrbitalCupola(m: MeshBuilder, dyn: MutableList<DynamicProp>) {
        val hull = Rgb(0.32f, 0.38f, 0.48f)
        val trim = Rgb(0.76f, 0.82f, 0.90f)
        val emerald = Rgb(0.29f, 0.87f, 0.20f)
        val planet = Rgb(0.18f, 0.56f, 0.90f)
        val continent = Rgb(0.28f, 0.78f, 0.42f)
        val cloud = Rgb(0.95f, 0.98f, 1.0f)

        // Observation cupola window struts framing open deep space
        m.addCylinder(0f, -0.3f, 0f, 7.5f, 0.5f, 12, hull, 0f)
        for (i in 0 until 6) {
            val ang = i * (2f * PI.toFloat() / 6f)
            val sx = cos(ang) * 5.8f
            val sz = sin(ang) * 5.8f
            m.addBox(sx, 2.5f, sz, 0.38f, 6.2f, 0.38f, trim, 0.12f)
        }
        // Softly lit emerald cockpit console
        m.addBox(0f, 0.95f, -2.5f, 3.6f, 0.8f, 1.1f, hull, 0f)
        m.addBox(-0.9f, 1.38f, -2.35f, 0.9f, 0.14f, 0.4f, emerald, 1.0f)
        m.addBox(0.9f, 1.38f, -2.35f, 0.9f, 0.14f, 0.4f, Rgb(0.38f, 0.78f, 1.0f), 1.0f)

        // Giant curved glowing home planet rising past the cupola glass
        val planetMesh = MeshBuilder().apply {
            addOctahedron(0f, 0f, 0f, 8.8f, 8.8f, planet, 0.65f)
            addBox(-2.2f, 2.4f, 5.2f, 3.4f, 2.1f, 2.2f, continent, 0.5f)
            addBox(2.5f, -1.2f, 5.8f, 2.6f, 1.6f, 1.6f, cloud, 0.75f)
        }.toFloatArray()
        dyn += DynamicProp("home-planet", planetMesh, 0f, 2.8f, -20.5f, DynamicMotion.SPIN_Z, 0.08f, 0f, 0f)

        // Orbiting solar-array satellite
        val sat = MeshBuilder().apply {
            addBox(0f, 0f, 0f, 0.8f, 0.8f, 0.8f, trim, 0.3f)
            addBox(-2.0f, 0f, 0f, 2.6f, 0.1f, 0.95f, Rgb(0.24f, 0.52f, 0.94f), 0.7f)
            addBox(2.0f, 0f, 0f, 2.6f, 0.1f, 0.95f, Rgb(0.24f, 0.52f, 0.94f), 0.7f)
        }.toFloatArray()
        dyn += DynamicProp("satellite", sat, 0f, 4.6f, -8.5f, DynamicMotion.ORBIT_Y, 0.38f, 6.2f, 1.2f)
    }

    private fun buildToyWorkshop(m: MeshBuilder, dyn: MutableList<DynamicProp>) {
        val woodFloor = Rgb(0.58f, 0.38f, 0.22f)
        val wall = Rgb(0.46f, 0.30f, 0.18f)
        val brass = Rgb(0.95f, 0.76f, 0.28f)
        val red = Rgb(0.92f, 0.32f, 0.30f)
        val green = Rgb(0.29f, 0.87f, 0.20f)
        val blue = Rgb(0.28f, 0.62f, 0.94f)
        val lantern = Rgb(1.0f, 0.88f, 0.52f)

        m.addBox(0f, -0.2f, -3f, 28f, 0.4f, 24f, woodFloor, 0f)
        m.addBox(0f, 5.2f, -10.5f, 28f, 11f, 0.6f, wall, 0f)

        // Stacked colorful giant wooden toy blocks
        m.addBox(-4.2f, 0.9f, -4.2f, 1.8f, 1.8f, 1.8f, red, 0.1f)
        m.addBox(-3.6f, 2.7f, -4.2f, 1.4f, 1.4f, 1.4f, green, 0.12f)
        m.addBox(4.2f, 0.9f, -4.6f, 1.8f, 1.8f, 1.8f, blue, 0.1f)
        m.addBox(4.5f, 2.6f, -4.6f, 1.4f, 1.4f, 1.4f, brass, 0.15f)
        // Warm pendant lamps
        for (lx in listOf(-4f, 0f, 4f)) {
            m.addBox(lx, 7.2f, -3.5f, 0.12f, 2.8f, 0.12f, wall, 0f)
            m.addOctahedron(lx, 5.6f, -3.5f, 0.58f, 0.58f, lantern, 1.0f)
        }

        // Giant interlocking spinning clockwork brass gears on back wall
        val gearSpecs = listOf(
            Triple(-3.4f, 4.4f, 2.2f),
            Triple(0.2f, 5.6f, 1.6f),
            Triple(3.6f, 4.0f, 2.4f),
        )
        for ((i, g) in gearSpecs.withIndex()) {
            val gm = MeshBuilder().apply {
                addCylinder(0f, 0f, 0f, g.third, 0.35f, 12, brass, 0.22f)
                for (t in 0 until 8) {
                    val a = t * (2f * PI.toFloat() / 8f)
                    mTooth(cos(a) * (g.third + 0.28f), sin(a) * (g.third + 0.28f), 0f, 0.45f, brass)
                }
            }.toFloatArray()
            val dir = if (i % 2 == 0) 0.55f else -0.78f
            dyn += DynamicProp("gear-$i", gm, g.first, g.second, -9.8f, DynamicMotion.SPIN_Z, dir, 0f, i * 0.4f)
        }

        // Cute wooden toy train orbiting around the workshop center
        val train = MeshBuilder().apply {
            addBox(0f, 0.55f, 0f, 0.9f, 0.85f, 1.7f, red, 0.16f)
            addBox(0f, 1.15f, -0.35f, 0.86f, 0.65f, 0.8f, brass, 0.2f)
            addBox(0f, 1.15f, 0.55f, 0.28f, 0.55f, 0.28f, green, 0.25f)
        }.toFloatArray()
        dyn += DynamicProp("toy-train", train, 0f, 0.1f, -3.5f, DynamicMotion.ORBIT_Y, 0.68f, 3.2f, 0f)
    }

    private fun buildZenLanternCourtyard(m: MeshBuilder, dyn: MutableList<DynamicProp>, rng: Random) {
        val stone = Rgb(0.42f, 0.44f, 0.48f)
        val pond = Rgb(0.14f, 0.44f, 0.42f)
        val bridge = Rgb(0.56f, 0.34f, 0.22f)
        val emerald = Rgb(0.29f, 0.87f, 0.20f)
        val lantern = Rgb(1.0f, 0.80f, 0.44f)
        val roof = Rgb(0.20f, 0.22f, 0.32f)
        val blossom = Rgb(0.98f, 0.72f, 0.80f)

        m.addBox(0f, -0.25f, -4f, 60f, 0.5f, 60f, stone, 0f)
        // Calm emerald koi pond disk
        m.addCylinder(0f, 0.03f, -4.0f, 5.4f, 0.08f, 20, pond, 0.35f)
        // Gently arched wooden footbridge
        for (i in -3..3) {
            val arcY = 0.52f - (i * i) * 0.045f
            m.addBox(i * 0.82f, arcY, -4.0f, 0.76f, 0.18f, 1.6f, bridge, 0.05f)
        }
        // Peaceful pagoda pavilion behind pond
        m.addBox(0f, 2.2f, -10.8f, 5.6f, 3.8f, 4.4f, bridge, 0.05f)
        m.addPyramid(0f, 4.1f, -10.8f, 5.0f, 1.8f, roof, 0.05f)
        m.addPyramid(0f, 5.7f, -10.8f, 3.4f, 1.4f, roof, 0.05f)
        m.addBox(0f, 2.1f, -8.5f, 1.6f, 1.8f, 0.18f, lantern, 0.95f)

        // Blossom trees left & right
        for (sx in listOf(-6.4f, 6.4f)) {
            m.addBox(sx, 1.8f, -5.6f, 0.65f, 3.6f, 0.65f, bridge, 0f)
            m.addBox(sx, 4.0f, -5.6f, 3.8f, 1.9f, 3.8f, blossom, 0.25f)
            m.addBox(sx, 5.2f, -5.6f, 2.4f, 1.3f, 2.4f, Rgb(1.0f, 0.84f, 0.88f), 0.28f)
        }
        // Floating paper lanterns softly drifting upward
        val lMesh = MeshBuilder().apply {
            addBox(0f, 0f, 0f, 0.52f, 0.72f, 0.52f, lantern, 1.0f)
            addBox(0f, 0.42f, 0f, 0.58f, 0.1f, 0.58f, emerald, 0.75f)
        }.toFloatArray()
        for (i in 0 until 10) {
            val lx = -5.5f + rng.nextFloat() * 11f
            val lz = -2f - rng.nextFloat() * 8f
            dyn += DynamicProp("zen-lantern-$i", lMesh, lx, 1.2f + (i % 4) * 1.1f, lz, DynamicMotion.FLOAT_UP_LOOP, 0.42f + (i % 3) * 0.1f, 5.2f, i * 0.9f)
        }
    }

    private fun buildParticles(mood: SkyMood, rng: Random): FloatArray {
        val count = when (mood) {
            SkyMood.COSMIC_NIGHT, SkyMood.ORBITAL_SPACE -> 240
            SkyMood.UNDERWATER_REEF, SkyMood.GOLDEN_CANOPY, SkyMood.ZEN_TWILIGHT -> 180
            else -> 140
        }
        val out = FloatArray(count * FLOATS_PER_PARTICLE)
        for (i in 0 until count) {
            val o = i * FLOATS_PER_PARTICLE
            val spread = if (mood == SkyMood.ORBITAL_SPACE || mood == SkyMood.COSMIC_NIGHT) 38f else 18f
            out[o] = (rng.nextFloat() - 0.5f) * 2f * spread
            out[o + 1] = 0.6f + rng.nextFloat() * (if (mood == SkyMood.ORBITAL_SPACE) 22f else 11f)
            out[o + 2] = -3f + (rng.nextFloat() - 0.5f) * 2f * spread
            out[o + 3] = rng.nextFloat() * 6.283f
            val col = when (mood) {
                SkyMood.DAY_EMERALD, SkyMood.GOLDEN_CANOPY ->
                    if (i % 2 == 0) Rgb(0.45f, 0.98f, 0.35f) else Rgb(1.0f, 0.95f, 0.58f)
                SkyMood.UNDERWATER_REEF -> Rgb(0.80f, 0.98f, 1.0f)
                SkyMood.AURORA_SNOW -> Rgb(0.94f, 0.98f, 1.0f)
                SkyMood.DINO_SUNSET -> Rgb(1.0f, 0.62f, 0.28f)
                SkyMood.ZEN_TWILIGHT ->
                    if (i % 2 == 0) Rgb(1.0f, 0.78f, 0.86f) else Rgb(1.0f, 0.88f, 0.52f)
                SkyMood.WARM_WORKSHOP -> Rgb(1.0f, 0.84f, 0.44f)
                SkyMood.OBSIDIAN_CINEMA -> Rgb(0.32f, 0.92f, 0.36f)
                SkyMood.COSMIC_NIGHT, SkyMood.ORBITAL_SPACE -> Rgb(0.90f, 0.95f, 1.0f)
            }
            out[o + 4] = 5f + rng.nextFloat() * 9f
            out[o + 5] = col.r
            out[o + 6] = col.g
            out[o + 7] = col.b
        }
        return out
    }

    private fun MeshBuilder.mTooth(x: Float, y: Float, z: Float, s: Float, c: Rgb) {
        addBox(x, y, z, s, s, 0.32f, c, 0.26f)
    }

    private class MeshBuilder {
        private val data = FloatArrayList()

        fun addTri(
            ax: Float, ay: Float, az: Float,
            bx: Float, by: Float, bz: Float,
            cx: Float, cy: Float, cz: Float,
            nx: Float, ny: Float, nz: Float,
            c: Rgb,
            emissive: Float,
        ) {
            data.addVertex(ax, ay, az, nx, ny, nz, c.r, c.g, c.b, emissive)
            data.addVertex(bx, by, bz, nx, ny, nz, c.r, c.g, c.b, emissive)
            data.addVertex(cx, cy, cz, nx, ny, nz, c.r, c.g, c.b, emissive)
        }

        fun addQuad(
            ax: Float, ay: Float, az: Float,
            bx: Float, by: Float, bz: Float,
            cx: Float, cy: Float, cz: Float,
            dx: Float, dy: Float, dz: Float,
            nx: Float, ny: Float, nz: Float,
            c: Rgb,
            emissive: Float,
        ) {
            addTri(ax, ay, az, bx, by, bz, cx, cy, cz, nx, ny, nz, c, emissive)
            addTri(ax, ay, az, cx, cy, cz, dx, dy, dz, nx, ny, nz, c, emissive)
        }

        fun addBox(cx: Float, cy: Float, cz: Float, sx: Float, sy: Float, sz: Float, c: Rgb, emissive: Float) {
            val hx = sx * 0.5f
            val hy = sy * 0.5f
            val hz = sz * 0.5f
            val x0 = cx - hx; val x1 = cx + hx
            val y0 = cy - hy; val y1 = cy + hy
            val z0 = cz - hz; val z1 = cz + hz
            // Front (+Z), Back (-Z), Right (+X), Left (-X), Top (+Y), Bottom (-Y)
            addQuad(x0, y0, z1, x1, y0, z1, x1, y1, z1, x0, y1, z1, 0f, 0f, 1f, c, emissive)
            addQuad(x1, y0, z0, x0, y0, z0, x0, y1, z0, x1, y1, z0, 0f, 0f, -1f, c, emissive)
            addQuad(x1, y0, z1, x1, y0, z0, x1, y1, z0, x1, y1, z1, 1f, 0f, 0f, c, emissive)
            addQuad(x0, y0, z0, x0, y0, z1, x0, y1, z1, x0, y1, z0, -1f, 0f, 0f, c, emissive)
            val topCol = Rgb((c.r * 1.07f).coerceAtMost(1f), (c.g * 1.07f).coerceAtMost(1f), (c.b * 1.07f).coerceAtMost(1f))
            addQuad(x0, y1, z1, x1, y1, z1, x1, y1, z0, x0, y1, z0, 0f, 1f, 0f, topCol, emissive)
            val botCol = Rgb(c.r * 0.72f, c.g * 0.72f, c.b * 0.72f)
            addQuad(x0, y0, z0, x1, y0, z0, x1, y0, z1, x0, y0, z1, 0f, -1f, 0f, botCol, emissive)
        }

        fun addPyramid(cx: Float, baseY: Float, cz: Float, halfW: Float, height: Float, c: Rgb, emissive: Float) {
            val apexX = cx; val apexY = baseY + height; val apexZ = cz
            val x0 = cx - halfW; val x1 = cx + halfW
            val z0 = cz - halfW; val z1 = cz + halfW
            addFaceAutoNormal(x0, baseY, z1, x1, baseY, z1, apexX, apexY, apexZ, c, emissive)
            addFaceAutoNormal(x1, baseY, z1, x1, baseY, z0, apexX, apexY, apexZ, c, emissive)
            addFaceAutoNormal(x1, baseY, z0, x0, baseY, z0, apexX, apexY, apexZ, c, emissive)
            addFaceAutoNormal(x0, baseY, z0, x0, baseY, z1, apexX, apexY, apexZ, c, emissive)
        }

        fun addOctahedron(cx: Float, cy: Float, cz: Float, rx: Float, ry: Float, c: Rgb, emissive: Float) {
            val p0 = Triple(cx + rx, cy, cz)
            val p1 = Triple(cx, cy, cz - rx)
            val p2 = Triple(cx - rx, cy, cz)
            val p3 = Triple(cx, cy, cz + rx)
            val top = Triple(cx, cy + ry, cz)
            val bot = Triple(cx, cy - ry, cz)
            val ring = listOf(p0, p1, p2, p3)
            for (i in 0 until 4) {
                val a = ring[i]
                val b = ring[(i + 1) % 4]
                addFaceAutoNormal(a.first, a.second, a.third, b.first, b.second, b.third, top.first, top.second, top.third, c, emissive)
                addFaceAutoNormal(b.first, b.second, b.third, a.first, a.second, a.third, bot.first, bot.second, bot.third, c, emissive)
            }
        }

        fun addCylinder(cx: Float, cy: Float, cz: Float, radius: Float, height: Float, sides: Int, c: Rgb, emissive: Float) {
            val y0 = cy - height * 0.5f
            val y1 = cy + height * 0.5f
            for (i in 0 until sides) {
                val a0 = i * (2f * PI.toFloat() / sides)
                val a1 = (i + 1) * (2f * PI.toFloat() / sides)
                val c0 = cos(a0); val s0 = sin(a0)
                val c1 = cos(a1); val s1 = sin(a1)
                val x0 = cx + c0 * radius; val z0 = cz + s0 * radius
                val x1 = cx + c1 * radius; val z1 = cz + s1 * radius
                val rnx = (c0 + c1) * 0.5f; val rnz = (s0 + s1) * 0.5f
                val nLen = sqrt(rnx * rnx + rnz * rnz).coerceAtLeast(1e-5f)
                val nx = rnx / nLen; val nz = rnz / nLen
                addQuad(x0, y0, z0, x1, y0, z1, x1, y1, z1, x0, y1, z0, nx, 0f, nz, c, emissive)
                addTri(cx, y1, cz, x1, y1, z1, x0, y1, z0, 0f, 1f, 0f, c, emissive)
            }
        }

        private fun addFaceAutoNormal(
            ax: Float, ay: Float, az: Float,
            bx: Float, by: Float, bz: Float,
            cx: Float, cy: Float, cz: Float,
            c: Rgb,
            emissive: Float,
        ) {
            val ux = bx - ax; val uy = by - ay; val uz = bz - az
            val vx = cx - ax; val vy = cy - ay; val vz = cz - az
            var nx = uy * vz - uz * vy
            var ny = uz * vx - ux * vz
            var nz = ux * vy - uy * vx
            val len = sqrt(nx * nx + ny * ny + nz * nz).coerceAtLeast(1e-5f)
            nx /= len; ny /= len; nz /= len
            addTri(ax, ay, az, bx, by, bz, cx, cy, cz, nx, ny, nz, c, emissive)
        }

        fun toFloatArray(): FloatArray = data.toArray()
    }

    private class FloatArrayList(capacity: Int = 4096) {
        private var buf = FloatArray(capacity)
        private var size = 0

        fun addVertex(
            px: Float, py: Float, pz: Float,
            nx: Float, ny: Float, nz: Float,
            r: Float, g: Float, b: Float,
            emissive: Float,
        ) {
            if (size + FLOATS_PER_VERTEX > buf.size) {
                buf = buf.copyOf(buf.size * 2)
            }
            buf[size++] = px; buf[size++] = py; buf[size++] = pz
            buf[size++] = nx; buf[size++] = ny; buf[size++] = nz
            buf[size++] = r; buf[size++] = g; buf[size++] = b
            buf[size++] = emissive
        }

        fun toArray(): FloatArray = buf.copyOf(size)
    }
}
