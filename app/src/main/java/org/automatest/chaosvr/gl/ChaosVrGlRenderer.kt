// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.gl

import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import org.automatest.chaosvr.optics.KidIpdController
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.ConcurrentLinkedQueue
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * OpenGL ES 3.0 live renderer for Chaos VR (compatible with ES 3.0 & 3.2 drivers).
 * Zero blocking GL stall or readback calls anywhere in the hot path.
 * Renders procedural sky dome (gradient, sun halo, aurora, stars, caustics),
 * hemisphere+rim lit voxel/low-poly geometry, glowing particles, and Stereo VR / Magic Window modes.
 */
class ChaosVrGlRenderer(
    private val imuDriver: ImuSensorDriver,
    initialWorldSlug: String,
    initialIpdMm: Float,
) : GLSurfaceView.Renderer {
    @Volatile var vrStereoMode: Boolean = false
        set(value) {
            field = value
            imuDriver.setVrModeActive(value)
        }

    @Volatile var kidIpdMm: Float = initialIpdMm
    @Volatile var activeWorldSlug: String = initialWorldSlug
        private set
    @Volatile var gazingSpriteIndex: Int = -1
        private set

    var onSpriteDissolved: ((totalDissolved: Int) -> Unit)? = null

    private var surfaceWidth = 1920
    private var surfaceHeight = 1080
    private var startTimeNs = System.nanoTime()

    private val projMatrix = FloatArray(16)
    private val viewMatrix = FloatArray(16)
    private val modelMatrix = FloatArray(16)
    private val mvpMatrix = FloatArray(16)
    private val camPos = FloatArray(3)
    private val camForward = FloatArray(3)

    private var currentScene: WorldGeometry = StereoWorldScene.buildWorld(initialWorldSlug)
    private val pendingWorldSlug = java.util.concurrent.atomic.AtomicReference<String?>(null)
    private val playerBlocks = ConcurrentLinkedQueue<PlayerBlockSpec>()
    private val dissolvedCount = java.util.concurrent.atomic.AtomicInteger(0)

    private var skyProgram = 0
    private var worldProgram = 0
    private var particleProgram = 0
    private var hudProgram = 0
    private var prewarpProgram = 0

    private var skyVbo = 0
    private var staticVbo = 0
    private var staticVertCount = 0
    private var particleVbo = 0
    private var particleCount = 0
    private var dynamicVbos = IntArray(0)
    private var dynamicVertCounts = IntArray(0)
    private val playerBlockVbos = mutableListOf<Pair<Int, Int>>() // vbo to vertCount
    private val playerBlockAnchors = mutableListOf<Triple<Float, Float, Float>>()
    private var hudVbo = 0

    // Offscreen FBO for single-pass CardoO 40mm Brown-Conrady pre-warp & subtle RGB CA.
    private var eyeFbo = 0
    private var eyeColorTex = 0
    private var eyeDepthRbo = 0
    private var eyeFboWidth = 0
    private var eyeFboHeight = 0
    private var fboReady = false

    @Volatile private var fadeStartNs = 0L
    @Volatile private var walkVignetteStartNs = 0L
    @Volatile var enableOpticalPrewarp: Boolean = true

    data class PlayerBlockSpec(val x: Float, val y: Float, val z: Float, val color: Rgb, val emissive: Float)

    fun requestWorldSwitch(slug: String) {
        if (slug == activeWorldSlug) return
        activeWorldSlug = slug
        fadeStartNs = System.nanoTime()
        pendingWorldSlug.set(slug)
    }

    fun triggerWalkVignettePulse() {
        walkVignetteStartNs = System.nanoTime()
    }

    fun placeBlockInFront(isBeacon: Boolean) {
        val dist = 4.6f
        val x = camPos[0] + camForward[0] * dist
        val y = (camPos[1] + camForward[1] * dist).coerceIn(0.6f, 5.2f)
        val z = camPos[2] + camForward[2] * dist
        val color = if (isBeacon) Rgb(0.29f, 0.87f, 0.20f) else Rgb(0.62f, 0.66f, 0.72f)
        playerBlocks.add(PlayerBlockSpec(x, y, z, color, if (isBeacon) 1.0f else 0.08f))
    }

    fun tryTapGazeSprite(): Boolean {
        val idx = gazingSpriteIndex
        if (idx < 0) return false
        val target = currentScene.spriteTargets.firstOrNull { it.index == idx && !it.dissolved } ?: return false
        target.dissolved = true
        val total = dissolvedCount.incrementAndGet()
        onSpriteDissolved?.invoke(total)
        return true
    }

    fun resetDissolvedSprites() {
        dissolvedCount.set(0)
        currentScene.spriteTargets.forEach { it.dissolved = false }
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glDisable(GLES30.GL_CULL_FACE)

        skyProgram = buildProgram(SKY_VERT, SKY_FRAG)
        worldProgram = buildProgram(WORLD_VERT, WORLD_FRAG)
        particleProgram = buildProgram(PARTICLE_VERT, PARTICLE_FRAG)
        hudProgram = buildProgram(HUD_VERT, HUD_FRAG)
        prewarpProgram = buildProgram(HUD_VERT, PREWARP_FRAG)

        skyVbo = uploadFloatArray(floatArrayOf(-1f, -1f, 3f, -1f, -1f, 3f))
        hudVbo = uploadFloatArray(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, -1f, 1f, 1f, -1f, 1f))
        uploadSceneBuffers(currentScene)
        startTimeNs = System.nanoTime()
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        surfaceWidth = width.coerceAtLeast(1)
        surfaceHeight = height.coerceAtLeast(1)
        setupEyeFbo(surfaceWidth / 2, surfaceHeight)
    }

    override fun onDrawFrame(gl: GL10?) {
        val nextSlug = pendingWorldSlug.getAndSet(null)
        if (nextSlug != null) {
            releaseSceneBuffers()
            currentScene = StereoWorldScene.buildWorld(nextSlug)
            uploadSceneBuffers(currentScene)
        }
        drainPendingPlayerBlocks()

        val nowNs = System.nanoTime()
        val timeS = (nowNs - startTimeNs) / 1_000_000_000.0f
        val fadeFrac = computeWorldFade(nowNs)
        val walkVig = computeWalkVignette(nowNs)
        val theme = currentScene.theme
        GLES30.glViewport(0, 0, surfaceWidth, surfaceHeight)
        GLES30.glClearColor(theme.fogColor.r, theme.fogColor.g, theme.fogColor.b, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)

        if (vrStereoMode) {
            val (leftVp, rightVp) = KidIpdController.computeViewports(surfaceWidth, surfaceHeight, septumGuardPx = 6)
            val halfIpdM = kidIpdMm * 0.0005f * 2.2f
            if (enableOpticalPrewarp && fboReady && eyeFbo != 0) {
                renderPrewarpedEye(leftVp.x, leftVp.y, leftVp.width, leftVp.height, -halfIpdM, timeS, walkVig)
                renderPrewarpedEye(rightVp.x, rightVp.y, rightVp.width, rightVp.height, +halfIpdM, timeS, walkVig)
            } else {
                renderEye(leftVp.x, leftVp.y, leftVp.width, leftVp.height, -halfIpdM, timeS, showReticle = true)
                renderEye(rightVp.x, rightVp.y, rightVp.width, rightVp.height, +halfIpdM, timeS, showReticle = true)
            }
            drawSeptumDivider(leftVp.width, rightVp.x)
        } else {
            renderEye(0, 0, surfaceWidth, surfaceHeight, 0f, timeS, showReticle = false)
        }

        if (fadeFrac > 0.005f) {
            drawFadeOverlay(fadeFrac)
        }
    }

    private fun computeWorldFade(nowNs: Long): Float {
        if (fadeStartNs == 0L) return 0f
        val elapsedMs = (nowNs - fadeStartNs) / 1_000_000f
        if (elapsedMs >= WORLD_FADE_MS) return 0f
        return (1f - elapsedMs / WORLD_FADE_MS).coerceIn(0f, 1f)
    }

    private fun computeWalkVignette(nowNs: Long): Float {
        if (walkVignetteStartNs == 0L) return 0f
        val elapsedMs = (nowNs - walkVignetteStartNs) / 1_000_000f
        if (elapsedMs >= WALK_VIGNETTE_MS) return 0f
        val p = elapsedMs / WALK_VIGNETTE_MS
        return (sin(p * Math.PI).toFloat() * 0.55f).coerceIn(0f, 0.55f)
    }

    private fun setupEyeFbo(eyeW: Int, eyeH: Int) {
        releaseEyeFbo()
        val w = eyeW.coerceIn(64, 1920)
        val h = eyeH.coerceIn(64, 1920)
        val fbos = IntArray(1)
        val texs = IntArray(1)
        val rbos = IntArray(1)
        GLES30.glGenFramebuffers(1, fbos, 0)
        GLES30.glGenTextures(1, texs, 0)
        GLES30.glGenRenderbuffers(1, rbos, 0)
        eyeFbo = fbos[0]
        eyeColorTex = texs[0]
        eyeDepthRbo = rbos[0]

        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, eyeColorTex)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA, w, h, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        GLES30.glBindRenderbuffer(GLES30.GL_RENDERBUFFER, eyeDepthRbo)
        GLES30.glRenderbufferStorage(GLES30.GL_RENDERBUFFER, GLES30.GL_DEPTH_COMPONENT16, w, h)

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, eyeFbo)
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, eyeColorTex, 0)
        GLES30.glFramebufferRenderbuffer(GLES30.GL_FRAMEBUFFER, GLES30.GL_DEPTH_ATTACHMENT, GLES30.GL_RENDERBUFFER, eyeDepthRbo)
        val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        if (status == GLES30.GL_FRAMEBUFFER_COMPLETE) {
            eyeFboWidth = w
            eyeFboHeight = h
            fboReady = true
        } else {
            releaseEyeFbo()
        }
    }

    private fun releaseEyeFbo() {
        fboReady = false
        if (eyeFbo != 0) GLES30.glDeleteFramebuffers(1, intArrayOf(eyeFbo), 0)
        if (eyeColorTex != 0) GLES30.glDeleteTextures(1, intArrayOf(eyeColorTex), 0)
        if (eyeDepthRbo != 0) GLES30.glDeleteRenderbuffers(1, intArrayOf(eyeDepthRbo), 0)
        eyeFbo = 0
        eyeColorTex = 0
        eyeDepthRbo = 0
    }

    private fun renderPrewarpedEye(
        vx: Int,
        vy: Int,
        vw: Int,
        vh: Int,
        eyeOffsetM: Float,
        timeS: Float,
        walkVig: Float,
    ) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, eyeFbo)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
        renderEye(0, 0, eyeFboWidth, eyeFboHeight, eyeOffsetM, timeS, showReticle = true)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)

        GLES30.glViewport(vx, vy, vw, vh)
        GLES30.glEnable(GLES30.GL_SCISSOR_TEST)
        GLES30.glScissor(vx, vy, vw, vh)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glUseProgram(prewarpProgram)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, eyeColorTex)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(prewarpProgram, "uEyeTex"), 0)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(prewarpProgram, "uVignetteBoost"), 0.25f + walkVig)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, hudVbo)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 8, 0)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 6)
        GLES30.glDisableVertexAttribArray(0)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
    }

    private fun drawFadeOverlay(alpha: Float) {
        GLES30.glViewport(0, 0, surfaceWidth, surfaceHeight)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glUseProgram(hudProgram)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(hudProgram, "uMode"), 1)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(hudProgram, "uHot"), alpha)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, hudVbo)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 8, 0)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 6)
        GLES30.glDisableVertexAttribArray(0)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
    }

    private fun renderEye(
        vx: Int,
        vy: Int,
        vw: Int,
        vh: Int,
        eyeOffsetM: Float,
        timeS: Float,
        showReticle: Boolean,
    ) {
        val theme = currentScene.theme
        val (hx, hy, hz) = theme.cameraHome
        GLES30.glViewport(vx, vy, vw, vh)
        GLES30.glEnable(GLES30.GL_SCISSOR_TEST)
        GLES30.glScissor(vx, vy, vw, vh)

        imuDriver.computeViewMatrix(viewMatrix, camPos, camForward, hx, hy, hz, eyeOffsetM, timeS)
        val aspect = vw.toFloat() / vh.coerceAtLeast(1).toFloat()
        val fovDeg = if (vrStereoMode) 76f else 66f
        Matrix.perspectiveM(projMatrix, 0, fovDeg, aspect, 0.15f, 140f)

        // 1. Procedural Sky Dome (full screen behind geometry)
        GLES30.glDepthMask(false)
        GLES30.glUseProgram(skyProgram)
        GLES30.glUniform3f(GLES30.glGetUniformLocation(skyProgram, "uSkyTop"), theme.skyTop.r, theme.skyTop.g, theme.skyTop.b)
        GLES30.glUniform3f(GLES30.glGetUniformLocation(skyProgram, "uSkyMid"), theme.skyMid.r, theme.skyMid.g, theme.skyMid.b)
        GLES30.glUniform3f(GLES30.glGetUniformLocation(skyProgram, "uSkyHorizon"), theme.skyHorizon.r, theme.skyHorizon.g, theme.skyHorizon.b)
        GLES30.glUniform3f(GLES30.glGetUniformLocation(skyProgram, "uSunDir"), theme.sunDir.first, theme.sunDir.second, theme.sunDir.third)
        GLES30.glUniform3f(GLES30.glGetUniformLocation(skyProgram, "uSunColor"), theme.sunColor.r, theme.sunColor.g, theme.sunColor.b)
        GLES30.glUniform3f(GLES30.glGetUniformLocation(skyProgram, "uCamForward"), camForward[0], camForward[1], camForward[2])
        GLES30.glUniform1f(GLES30.glGetUniformLocation(skyProgram, "uTime"), timeS)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(skyProgram, "uMood"), theme.skyMood.ordinal)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, skyVbo)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 8, 0)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        GLES30.glDisableVertexAttribArray(0)
        GLES30.glDepthMask(true)

        // 2. Stylized Lit Low-Poly / Voxel Geometry
        GLES30.glUseProgram(worldProgram)
        val sunLen = sqrt(theme.sunDir.first * theme.sunDir.first + theme.sunDir.second * theme.sunDir.second + theme.sunDir.third * theme.sunDir.third).coerceAtLeast(1e-4f)
        GLES30.glUniform3f(GLES30.glGetUniformLocation(worldProgram, "uSunDir"), theme.sunDir.first / sunLen, theme.sunDir.second / sunLen, theme.sunDir.third / sunLen)
        GLES30.glUniform3f(GLES30.glGetUniformLocation(worldProgram, "uSunColor"), theme.sunColor.r, theme.sunColor.g, theme.sunColor.b)
        GLES30.glUniform3f(GLES30.glGetUniformLocation(worldProgram, "uSkyAmbient"), theme.skyMid.r * 0.65f + 0.25f, theme.skyMid.g * 0.65f + 0.25f, theme.skyMid.b * 0.65f + 0.25f)
        GLES30.glUniform3f(GLES30.glGetUniformLocation(worldProgram, "uGroundBounce"), theme.groundBounce.r, theme.groundBounce.g, theme.groundBounce.b)
        GLES30.glUniform3f(GLES30.glGetUniformLocation(worldProgram, "uFogColor"), theme.fogColor.r, theme.fogColor.g, theme.fogColor.b)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(worldProgram, "uFogDensity"), theme.fogDensity)
        GLES30.glUniform3f(GLES30.glGetUniformLocation(worldProgram, "uCamPos"), camPos[0], camPos[1], camPos[2])
        val mvpLoc = GLES30.glGetUniformLocation(worldProgram, "uMvp")
        val modelLoc = GLES30.glGetUniformLocation(worldProgram, "uModel")
        val pulseLoc = GLES30.glGetUniformLocation(worldProgram, "uPulse")

        // Static world geometry
        Matrix.setIdentityM(modelMatrix, 0)
        Matrix.multiplyMM(mvpMatrix, 0, viewMatrix, 0, modelMatrix, 0)
        Matrix.multiplyMM(mvpMatrix, 0, projMatrix, 0, mvpMatrix, 0)
        GLES30.glUniformMatrix4fv(mvpLoc, 1, false, mvpMatrix, 0)
        GLES30.glUniformMatrix4fv(modelLoc, 1, false, modelMatrix, 0)
        GLES30.glUniform1f(pulseLoc, 0.85f + 0.15f * sin(timeS * 2.2f))
        drawWorldVbo(staticVbo, staticVertCount)

        // Animated dynamic props & Shadow Sprites
        var hoveredSprite = -1
        for (i in currentScene.dynamicProps.indices) {
            val prop = currentScene.dynamicProps[i]
            val target = if (prop.spriteIndex >= 0) {
                currentScene.spriteTargets.firstOrNull { it.index == prop.spriteIndex }
            } else {
                null
            }
            if (target?.dissolved == true) continue

            Matrix.setIdentityM(modelMatrix, 0)
            var tx = prop.anchorX
            var ty = prop.anchorY
            var tz = prop.anchorZ
            when (prop.motion) {
                DynamicMotion.SPIN_AND_BOB -> {
                    ty += sin(timeS * prop.speed + prop.phase) * prop.radius
                    Matrix.translateM(modelMatrix, 0, tx, ty, tz)
                    Matrix.rotateM(modelMatrix, 0, timeS * 52f * prop.speed + prop.phase * 57f, 0f, 1f, 0f)
                }
                DynamicMotion.ORBIT_Y -> {
                    val ang = timeS * prop.speed + prop.phase
                    tx += cos(ang) * prop.radius
                    tz += sin(ang) * prop.radius
                    Matrix.translateM(modelMatrix, 0, tx, ty, tz)
                    Matrix.rotateM(modelMatrix, 0, -(ang * 57.3f), 0f, 1f, 0f)
                }
                DynamicMotion.SWAY_X -> {
                    tx += sin(timeS * prop.speed + prop.phase) * prop.radius
                    Matrix.translateM(modelMatrix, 0, tx, ty, tz)
                }
                DynamicMotion.DRIFT_CLOUD -> {
                    val cycle = ((timeS * prop.speed + prop.phase) % prop.radius) - prop.radius * 0.5f
                    tx += cycle
                    Matrix.translateM(modelMatrix, 0, tx, ty, tz)
                }
                DynamicMotion.FLOAT_UP_LOOP -> {
                    val lift = ((timeS * prop.speed + prop.phase) % prop.radius)
                    tx += sin(timeS * 0.8f + prop.phase) * 0.45f
                    ty += lift
                    Matrix.translateM(modelMatrix, 0, tx, ty, tz)
                }
                DynamicMotion.SHADOW_SPRITE -> {
                    val ang = timeS * prop.speed + prop.phase
                    tx += cos(ang) * prop.radius
                    tz += sin(ang) * prop.radius
                    ty += sin(timeS * 2.1f + prop.phase) * 0.35f
                    target?.let { it.x = tx; it.y = ty; it.z = tz }
                    Matrix.translateM(modelMatrix, 0, tx, ty, tz)
                    Matrix.rotateM(modelMatrix, 0, -(ang * 57.3f) + 90f, 0f, 1f, 0f)
                }
                DynamicMotion.SPIN_Z -> {
                    Matrix.translateM(modelMatrix, 0, tx, ty, tz)
                    Matrix.rotateM(modelMatrix, 0, timeS * 48f * prop.speed + prop.phase * 57f, 0f, 0f, 1f)
                }
            }
            Matrix.multiplyMM(mvpMatrix, 0, viewMatrix, 0, modelMatrix, 0)
            Matrix.multiplyMM(mvpMatrix, 0, projMatrix, 0, mvpMatrix, 0)
            GLES30.glUniformMatrix4fv(mvpLoc, 1, false, mvpMatrix, 0)
            GLES30.glUniformMatrix4fv(modelLoc, 1, false, modelMatrix, 0)
            GLES30.glUniform1f(pulseLoc, 0.78f + 0.35f * sin(timeS * 3.1f + prop.phase))
            drawWorldVbo(dynamicVbos[i], dynamicVertCounts[i])
        }

        if (currentScene.spriteTargets.isNotEmpty() && eyeOffsetM <= 0f) {
            hoveredSprite = StereoWorldScene.findGazedSpriteIndex(camPos, camForward, currentScene.spriteTargets)
            gazingSpriteIndex = hoveredSprite
        }

        // Player-placed Voxel Bastion walls / beacons
        for (i in playerBlockVbos.indices) {
            val (vbo, vCount) = playerBlockVbos[i]
            val anchor = playerBlockAnchors[i]
            Matrix.setIdentityM(modelMatrix, 0)
            Matrix.translateM(modelMatrix, 0, anchor.first, anchor.second, anchor.third)
            Matrix.multiplyMM(mvpMatrix, 0, viewMatrix, 0, modelMatrix, 0)
            Matrix.multiplyMM(mvpMatrix, 0, projMatrix, 0, mvpMatrix, 0)
            GLES30.glUniformMatrix4fv(mvpLoc, 1, false, mvpMatrix, 0)
            GLES30.glUniformMatrix4fv(modelLoc, 1, false, modelMatrix, 0)
            drawWorldVbo(vbo, vCount)
        }

        // 3. Soft glowing particle field (fireflies / bubbles / snow / embers / blossoms / stars)
        if (particleCount > 0) {
            GLES30.glDepthMask(false)
            GLES30.glUseProgram(particleProgram)
            Matrix.multiplyMM(mvpMatrix, 0, projMatrix, 0, viewMatrix, 0)
            GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(particleProgram, "uMvp"), 1, false, mvpMatrix, 0)
            GLES30.glUniform1f(GLES30.glGetUniformLocation(particleProgram, "uTime"), timeS)
            GLES30.glUniform1i(GLES30.glGetUniformLocation(particleProgram, "uMood"), theme.skyMood.ordinal)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, particleVbo)
            val stride = StereoWorldScene.FLOATS_PER_PARTICLE * 4
            GLES30.glEnableVertexAttribArray(0)
            GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, stride, 0)
            GLES30.glEnableVertexAttribArray(1)
            GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, stride, 12)
            GLES30.glEnableVertexAttribArray(2)
            GLES30.glVertexAttribPointer(2, 3, GLES30.GL_FLOAT, false, stride, 20)
            GLES30.glDrawArrays(GLES30.GL_POINTS, 0, particleCount)
            GLES30.glDisableVertexAttribArray(0)
            GLES30.glDisableVertexAttribArray(1)
            GLES30.glDisableVertexAttribArray(2)
            GLES30.glDepthMask(true)
        }

        // 4. Optional VR vignette + subtle gaze reticle per eye
        if (showReticle) {
            drawEyeOverlay(gazeHot = gazingSpriteIndex >= 0)
        }
        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
    }

    private fun drawWorldVbo(vbo: Int, count: Int) {
        if (vbo == 0 || count == 0) return
        val stride = StereoWorldScene.FLOATS_PER_VERTEX * 4
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, stride, 0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 3, GLES30.GL_FLOAT, false, stride, 12)
        GLES30.glEnableVertexAttribArray(2)
        GLES30.glVertexAttribPointer(2, 3, GLES30.GL_FLOAT, false, stride, 24)
        GLES30.glEnableVertexAttribArray(3)
        GLES30.glVertexAttribPointer(3, 1, GLES30.GL_FLOAT, false, stride, 36)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, count)
        GLES30.glDisableVertexAttribArray(0)
        GLES30.glDisableVertexAttribArray(1)
        GLES30.glDisableVertexAttribArray(2)
        GLES30.glDisableVertexAttribArray(3)
    }

    private fun drawEyeOverlay(gazeHot: Boolean) {
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glUseProgram(hudProgram)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(hudProgram, "uMode"), 0)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(hudProgram, "uHot"), if (gazeHot) 1f else 0f)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, hudVbo)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 8, 0)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 6)
        GLES30.glDisableVertexAttribArray(0)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
    }

    private fun drawSeptumDivider(leftW: Int, rightX: Int) {
        val gapX = leftW
        val gapW = (rightX - leftW).coerceAtLeast(4)
        GLES30.glEnable(GLES30.GL_SCISSOR_TEST)
        GLES30.glScissor(gapX, 0, gapW, surfaceHeight)
        GLES30.glClearColor(0.059f, 0.090f, 0.165f, 1f) // #0F172A Stealth Obsidian septum
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
    }

    private fun drainPendingPlayerBlocks() {
        while (true) {
            val spec = playerBlocks.poll() ?: break
            val mesh = StereoWorldScene.buildPlayerBlockMesh(spec.color, spec.emissive)
            val vbo = uploadFloatArray(mesh)
            playerBlockVbos += vbo to (mesh.size / StereoWorldScene.FLOATS_PER_VERTEX)
            playerBlockAnchors += Triple(spec.x, spec.y, spec.z)
        }
    }

    private fun uploadSceneBuffers(scene: WorldGeometry) {
        staticVbo = uploadFloatArray(scene.staticVertices)
        staticVertCount = scene.staticVertices.size / StereoWorldScene.FLOATS_PER_VERTEX
        particleVbo = uploadFloatArray(scene.particles)
        particleCount = scene.particles.size / StereoWorldScene.FLOATS_PER_PARTICLE
        dynamicVbos = IntArray(scene.dynamicProps.size)
        dynamicVertCounts = IntArray(scene.dynamicProps.size)
        for (i in scene.dynamicProps.indices) {
            val v = scene.dynamicProps[i].vertices
            dynamicVbos[i] = uploadFloatArray(v)
            dynamicVertCounts[i] = v.size / StereoWorldScene.FLOATS_PER_VERTEX
        }
    }

    private fun releaseSceneBuffers() {
        val ids = mutableListOf<Int>()
        if (staticVbo != 0) ids += staticVbo
        if (particleVbo != 0) ids += particleVbo
        ids += dynamicVbos.filter { it != 0 }
        playerBlockVbos.forEach { if (it.first != 0) ids += it.first }
        if (ids.isNotEmpty()) {
            val arr = ids.toIntArray()
            GLES30.glDeleteBuffers(arr.size, arr, 0)
        }
        staticVbo = 0
        particleVbo = 0
        dynamicVbos = IntArray(0)
        dynamicVertCounts = IntArray(0)
        playerBlockVbos.clear()
        playerBlockAnchors.clear()
    }

    private fun uploadFloatArray(values: FloatArray): Int {
        val ids = IntArray(1)
        GLES30.glGenBuffers(1, ids, 0)
        val bb: FloatBuffer = ByteBuffer.allocateDirect(values.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .put(values)
        bb.position(0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, ids[0])
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, values.size * 4, bb, GLES30.GL_STATIC_DRAW)
        return ids[0]
    }

    private fun buildProgram(vertSrc: String, fragSrc: String): Int {
        val vs = compileShader(GLES30.GL_VERTEX_SHADER, vertSrc)
        val fs = compileShader(GLES30.GL_FRAGMENT_SHADER, fragSrc)
        val prog = GLES30.glCreateProgram()
        GLES30.glAttachShader(prog, vs)
        GLES30.glAttachShader(prog, fs)
        GLES30.glLinkProgram(prog)
        GLES30.glDeleteShader(vs)
        GLES30.glDeleteShader(fs)
        return prog
    }

    private fun compileShader(type: Int, src: String): Int {
        val sh = GLES30.glCreateShader(type)
        GLES30.glShaderSource(sh, src)
        GLES30.glCompileShader(sh)
        return sh
    }

    companion object {
        private const val SKY_VERT = """#version 300 es
layout(location = 0) in vec2 aPos;
out vec2 vNdc;
void main() {
    vNdc = aPos;
    gl_Position = vec4(aPos, 0.9999, 1.0);
}"""

        private const val SKY_FRAG = """#version 300 es
precision mediump float;
in vec2 vNdc;
uniform vec3 uSkyTop;
uniform vec3 uSkyMid;
uniform vec3 uSkyHorizon;
uniform vec3 uSunDir;
uniform vec3 uSunColor;
uniform vec3 uCamForward;
uniform float uTime;
uniform int uMood;
out vec4 outColor;

float hash21(vec2 p) {
    p = fract(p * vec2(123.34, 456.21));
    p += dot(p, p + 45.32);
    return fract(p.x * p.y);
}

void main() {
    vec3 f = normalize(uCamForward);
    vec3 right = normalize(cross(f, vec3(0.0, 1.0, 0.0)));
    vec3 up = cross(right, f);
    vec3 dir = normalize(f + right * (vNdc.x * 0.85) + up * (vNdc.y * 0.62));

    float h = clamp(dir.y * 0.5 + 0.5, 0.0, 1.0);
    float upBand = clamp(dir.y, 0.0, 1.0);
    vec3 col = mix(uSkyHorizon, uSkyMid, smoothstep(0.0, 0.34, upBand));
    col = mix(col, uSkyTop, smoothstep(0.28, 0.88, upBand));

    // Stylized glowing sun/moon disc & halo
    vec3 sDir = normalize(uSunDir);
    float sunDot = max(dot(dir, sDir), 0.0);
    col += uSunColor * (pow(sunDot, 16.0) * 0.38 + smoothstep(0.991, 0.997, sunDot) * 0.95);

    // Animated aurora ribbons for alpine snow (mood 4) and observatory (mood 1)
    if (uMood == 4 && dir.y > 0.05) {
        float wave = sin(dir.x * 5.0 + uTime * 0.7) * 0.14 + sin(dir.x * 11.0 - uTime * 0.4) * 0.05;
        float band = exp(-pow((dir.y - 0.32 - wave) * 6.5, 2.0));
        vec3 aCol = mix(vec3(0.18, 0.92, 0.52), vec3(0.55, 0.38, 0.98), clamp(dir.x * 0.5 + 0.5, 0.0, 1.0));
        col += aCol * band * 0.68;
    }

    // Crisp twinkling stars for cosmic / aurora / orbital / twilight skies
    if ((uMood == 1 || uMood == 4 || uMood == 6 || uMood == 8 || uMood == 9) && dir.y > -0.1) {
        vec2 starUv = vec2(atan(dir.z, dir.x), asin(clamp(dir.y, -1.0, 1.0))) * 46.0;
        vec2 id = floor(starUv);
        vec2 gv = fract(starUv) - 0.5;
        float r = hash21(id);
        if (r > 0.93) {
            float tw = 0.65 + 0.35 * sin(uTime * 3.0 + r * 40.0);
            float d = length(gv);
            col += vec3(0.92, 0.96, 1.0) * smoothstep(0.24, 0.02, d) * tw;
        }
    }

    // Soft underwater caustic shimmer (mood 2)
    if (uMood == 2) {
        float rays = pow(max(0.0, sin(dir.x * 10.0 + uTime * 0.8 + dir.y * 4.0) * cos(dir.z * 8.0 - uTime * 0.5)), 2.0);
        col += vec3(0.20, 0.62, 0.66) * rays * clamp(h, 0.0, 1.0) * 0.32;
    }
    outColor = vec4(clamp(col, 0.0, 1.0), 1.0);
}"""

        private const val WORLD_VERT = """#version 300 es
layout(location = 0) in vec3 aPos;
layout(location = 1) in vec3 aNormal;
layout(location = 2) in vec3 aColor;
layout(location = 3) in float aEmissive;

uniform mat4 uMvp;
uniform mat4 uModel;

out vec3 vWorldPos;
out vec3 vNormal;
out vec3 vColor;
out float vEmissive;

void main() {
    vec4 wp = uModel * vec4(aPos, 1.0);
    vWorldPos = wp.xyz;
    vNormal = normalize(mat3(uModel) * aNormal);
    vColor = aColor;
    vEmissive = aEmissive;
    gl_Position = uMvp * vec4(aPos, 1.0);
}"""

        private const val WORLD_FRAG = """#version 300 es
precision mediump float;
in vec3 vWorldPos;
in vec3 vNormal;
in vec3 vColor;
in float vEmissive;

uniform vec3 uSunDir;
uniform vec3 uSunColor;
uniform vec3 uSkyAmbient;
uniform vec3 uGroundBounce;
uniform vec3 uFogColor;
uniform float uFogDensity;
uniform vec3 uCamPos;
uniform float uPulse;

out vec4 outColor;

void main() {
    vec3 n = normalize(vNormal);
    vec3 v = normalize(uCamPos - vWorldPos);
    vec3 l = normalize(uSunDir);

    float ndl = max(dot(n, l), 0.0);
    float hemi = n.y * 0.5 + 0.5;
    vec3 ambient = mix(uGroundBounce, uSkyAmbient, hemi) * 0.62;
    vec3 diffuse = uSunColor * ndl * 0.78;
    vec3 halfV = normalize(l + v);
    float spec = pow(max(dot(n, halfV), 0.0), 22.0) * 0.16;
    float rim = pow(1.0 - max(dot(n, v), 0.0), 3.0) * 0.18;

    vec3 lit = vColor * (ambient + diffuse) + uSunColor * (spec + rim);
    vec3 glow = vColor * vEmissive * (1.05 * uPulse);
    vec3 shaded = mix(lit, glow, clamp(vEmissive, 0.0, 1.0));

    float dist = length(uCamPos - vWorldPos);
    float fogAmt = 1.0 - exp(-pow(dist * uFogDensity, 1.6));
    vec3 finalRgb = mix(shaded, uFogColor, clamp(fogAmt, 0.0, 0.88));
    outColor = vec4(clamp(finalRgb, 0.0, 1.0), 1.0);
}"""

        private const val PARTICLE_VERT = """#version 300 es
layout(location = 0) in vec3 aPos;
layout(location = 1) in vec2 aPhaseSize;
layout(location = 2) in vec3 aColor;

uniform mat4 uMvp;
uniform float uTime;
uniform int uMood;

out vec3 vColor;
out float vAlpha;

void main() {
    vec3 p = aPos;
    float ph = aPhaseSize.x;
    if (uMood == 2) {
        p.y = mod(p.y + uTime * 1.1 + ph, 12.0);
        p.x += sin(uTime * 1.4 + ph) * 0.4;
    } else if (uMood == 4) {
        p.y = mod(p.y - uTime * 1.2 + ph, 12.0);
        p.x += sin(uTime * 0.9 + ph) * 0.6;
    } else if (uMood == 1 || uMood == 6) {
        // Gentle cosmic twinkle in place
    } else {
        p.y += sin(uTime * 1.1 + ph) * 0.65;
        p.x += cos(uTime * 0.8 + ph) * 0.45;
    }
    gl_Position = uMvp * vec4(p, 1.0);
    float dist = max(gl_Position.w, 1.0);
    gl_PointSize = clamp(aPhaseSize.y * 12.0 / dist, 2.5, 22.0);
    vColor = aColor;
    vAlpha = 0.48 + 0.45 * sin(uTime * 2.6 + ph);
}"""

        private const val PARTICLE_FRAG = """#version 300 es
precision mediump float;
in vec3 vColor;
in float vAlpha;
out vec4 outColor;

void main() {
    vec2 c = gl_PointCoord - vec2(0.5);
    float r = length(c);
    float soft = smoothstep(0.5, 0.04, r);
    outColor = vec4(vColor, soft * vAlpha);
}"""

        private const val HUD_VERT = """#version 300 es
layout(location = 0) in vec2 aPos;
out vec2 vUv;
void main() {
    vUv = aPos * 0.5 + 0.5;
    gl_Position = vec4(aPos, 0.0, 1.0);
}"""

        private const val HUD_FRAG = """#version 300 es
precision mediump float;
in vec2 vUv;
uniform int uMode;
uniform float uHot;
out vec4 outColor;

void main() {
    if (uMode == 1) {
        outColor = vec4(0.059, 0.090, 0.165, clamp(uHot, 0.0, 1.0));
        return;
    }
    vec2 p = vUv * 2.0 - 1.0;
    float edge = smoothstep(0.82, 1.38, dot(p, p));
    float d = length(p);
    float ringR = mix(0.032, 0.052, uHot);
    float ring = smoothstep(0.012, 0.002, abs(d - ringR));
    vec3 reticleCol = mix(vec3(1.0), vec3(0.29, 0.87, 0.20), uHot);
    vec3 col = mix(vec3(0.059, 0.090, 0.165), reticleCol, ring);
    float alpha = max(edge * 0.58, ring * 0.92);
    outColor = vec4(col, alpha);
}"""

        private const val PREWARP_FRAG = """#version 300 es
precision mediump float;
in vec2 vUv;
uniform sampler2D uEyeTex;
uniform float uVignetteBoost;
out vec4 outColor;

vec2 brownConrady(vec2 ndc, float scale) {
    vec2 p = ndc * scale;
    float r2 = dot(p, p);
    float distort = 1.0 + 0.22 * r2 + 0.10 * r2 * r2;
    return (p * distort) * 0.5 + 0.5;
}

void main() {
    vec2 ndc = vUv * 2.0 - 1.0;
    vec2 uvR = brownConrady(ndc, 0.992);
    vec2 uvG = brownConrady(ndc, 1.000);
    vec2 uvB = brownConrady(ndc, 1.011);
    if (uvG.x < 0.0 || uvG.x > 1.0 || uvG.y < 0.0 || uvG.y > 1.0) {
        outColor = vec4(0.059, 0.090, 0.165, 1.0);
        return;
    }
    float r = texture(uEyeTex, clamp(uvR, 0.0, 1.0)).r;
    float g = texture(uEyeTex, uvG).g;
    float b = texture(uEyeTex, clamp(uvB, 0.0, 1.0)).b;
    float vig = 1.0 - uVignetteBoost * smoothstep(0.55, 1.25, dot(ndc, ndc));
    outColor = vec4(vec3(r, g, b) * vig, 1.0);
}"""

        private const val WORLD_FADE_MS = 350f
        private const val WALK_VIGNETTE_MS = 520f
    }
}
