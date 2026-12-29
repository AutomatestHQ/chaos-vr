// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.remoteplay

import org.automatest.chaosvr.ChaosVrSessionController
import org.automatest.chaosvr.NativeBridge
import org.automatest.chaosvr.media.ChaosPillar
import org.automatest.chaosvr.media.CompanionLanClient
import org.automatest.chaosvr.media.CompanionPairingConfig
import org.automatest.chaosvr.media.FakeHttpsURLConnection
import org.automatest.chaosvr.media.PlayStationControllerModel
import org.automatest.chaosvr.media.RemotePlayImmersiveMode
import org.automatest.chaosvr.media.RemotePlayIngestTier
import org.automatest.chaosvr.media.RemotePlaySessionConfig
import org.automatest.chaosvr.media.RemotePlaySessionCoordinator
import org.automatest.chaosvr.media.RemotePlayTargetApp
import org.automatest.chaosvr.media.RemotePlayUpscaleTier
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Issue #95 Wave 6 4-part end-to-end acceptance suite:
 *  1. Persisted Parent-Gate allowlist surviving cold restart (fail-closed false -> true -> restart -> true).
 *  2. >= 30 non-black CVRP HMAC-SHA256 authenticated frames with valid shaders & mode switching (>= 30 fps cadence).
 *  3. FLAG_SECURE blackout (45 zero-luma frames) triggering FlagSecureBlackoutDetector & recovery banner state.
 *  4. DualSense (054C:0CE6) + CardoO VR Deck / Recenter hotkeys + mixRemotePlaySurround71 strictly <= 82.0 dBA.
 */
class RemotePlayEndToEndAcceptanceTest {
    private val token = "0123456789abcdef0123456789abcdef"
    private val pin = "abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789"

    private class InMemoryKvStore : RemotePlayPreferencesStore.KeyValueStore {
        private val bools = mutableMapOf<String, Boolean>()
        private val strings = mutableMapOf<String, String>()
        override fun getBoolean(key: String, defaultValue: Boolean): Boolean = bools[key] ?: defaultValue
        override fun putBoolean(key: String, value: Boolean) { bools[key] = value }
        override fun getString(key: String, defaultValue: String?): String? = strings[key] ?: defaultValue
        override fun putString(key: String, value: String) { strings[key] = value }
    }

    @Test
    fun gate1_parentWhitelistDefaultsClosedAndSurvivesColdRestart() {
        val backing = InMemoryKvStore()
        // Cold boot #1: default fail-closed false.
        val store1 = RemotePlayPreferencesStore(backing)
        assertFalse(store1.loadWhitelist())
        val session1 = ChaosVrSessionController()
        session1.setRemotePlayParentWhitelist(store1.loadWhitelist())
        session1.selectPillar(ChaosPillar.CONSOLE)
        assertFalse(session1.startRemotePlaySession(RemotePlayTargetApp.PXPLAY))

        // Parent unlocks & persists config.
        session1.setRemotePlayParentWhitelist(true)
        store1.saveWhitelist(true)
        val savedCfg = RemotePlaySessionConfig(
            targetApp = RemotePlayTargetApp.ROG_COMPANION_RELAY,
            immersiveMode = RemotePlayImmersiveMode.VR_180_PANINI_DOME,
            upscaleTier = RemotePlayUpscaleTier.ULTRA_4K_SGSR_CAS,
        )
        session1.configureRemotePlay(savedCfg)
        store1.saveConfig(savedCfg)

        // Cold restart #2: brand new store/controller instances reading same backing.
        val store2 = RemotePlayPreferencesStore(backing)
        val session2 = ChaosVrSessionController()
        session2.setRemotePlayParentWhitelist(store2.loadWhitelist())
        session2.configureRemotePlay(store2.loadConfig())
        assertTrue(session2.remotePlayParentWhitelisted)
        assertEquals(RemotePlayTargetApp.ROG_COMPANION_RELAY, session2.remotePlayConfig.targetApp)
        assertEquals(RemotePlayImmersiveMode.VR_180_PANINI_DOME, session2.remotePlayConfig.immersiveMode)
        assertEquals(RemotePlayUpscaleTier.ULTRA_4K_SGSR_CAS, session2.remotePlayConfig.upscaleTier)
        assertTrue(session2.startRemotePlaySession())

        val report = RemotePlaySessionCoordinator.evaluatePreflight(
            requestedTarget = RemotePlayTargetApp.ROG_COMPANION_RELAY,
            installedPackages = emptySet(),
            androidSdkInt = 35,
            shizukuBinderReady = false,
            companionRelayPaired = true,
            parentWhitelisted = session2.remotePlayParentWhitelisted,
            controllerVendorId = 0x054C,
            controllerProductId = 0x0CE6,
            usbOtgConnected = false,
            bluetoothHeadsetActive = true,
            wifi5GhzOr6Ghz = true,
            enabledAccessibilityServices = null,
        )
        assertTrue(report.canStartSession)
        assertEquals(RemotePlayIngestTier.ROG_COMPANION_STREAM, report.ingestTier)
        assertEquals(PlayStationControllerModel.DUALSENSE, report.controllerModel)

        // Parent locks again -> cold restart stays locked.
        store2.saveWhitelist(false)
        assertFalse(RemotePlayPreferencesStore(backing).loadWhitelist())
    }

    @Test
    fun gate2_thirtyNonBlackCvrpFramesShadersAndModeSwitchingMeet30Fps() {
        val sgsrShader = File("../native/shaders/sgsr_v1_oes_4k.frag").readText()
        val paniniShader = File("../native/shaders/panini_180_arena.frag").readText()
        assertTrue(sgsrShader.contains("SPDX-License-Identifier: BSD-3-Clause"))
        assertTrue(sgsrShader.contains("Qualcomm Innovation Center"))
        assertTrue(sgsrShader.contains("samplerExternalOES"))
        assertTrue(paniniShader.contains("SPDX-License-Identifier: MIT"))
        assertTrue(paniniShader.contains("inversePaniniUv"))
        assertFalse(sgsrShader.contains("glReadPixels"))
        assertFalse(paniniShader.contains("glFinish"))

        assertEquals(3 to 2, CvrpPacketCodec.parseGlesVersion("OpenGL ES 3.2 V@0530.0"))
        assertEquals(3 to 0, CvrpPacketCodec.parseGlesVersion("OpenGL ES 3.0 SwiftShader"))
        assertEquals(3 to 0, CvrpPacketCodec.parseGlesVersion(null))
        assertEquals(3 to 0, CvrpPacketCodec.parseGlesVersion("unknown"))
        assertTrue(CvrpPacketCodec.adaptShaderVersion(sgsrShader, 3, 2).startsWith("#version 320 es"))
        assertTrue(CvrpPacketCodec.adaptShaderVersion(sgsrShader, 3, 0).startsWith("#version 300 es"))

        val tStartNs = System.nanoTime()
        val decodedFrames = 32
        var nonBlackCount = 0
        for (seq in 0 until decodedFrames) {
            val video = ByteArray(1024) { i -> ((i * 7 + seq * 13) % 256).toByte() }
            val pcmSamples = FloatArray(8 * 4) { idx -> sin((idx + seq) * 0.2).toFloat() * 0.8f }
            val depth = ByteArray(16 * 16) { i -> ((i + seq) % 255).toByte() }
            val pkt = CvrpPacketCodec.RelayFramePacket(
                sequence = seq.toLong(),
                ptsMs = seq * 16L,
                width = 16,
                height = 16,
                audioChannels = 8,
                videoPayload = video,
                audioPcmF32Le = CvrpPacketCodec.encodePcmF32Le(pcmSamples),
                depthU8Payload = depth,
            )
            val wire = CvrpPacketCodec.pack(pkt, token)
            val unpacked = CvrpPacketCodec.unpack(wire, token)
            assertEquals(seq.toLong(), unpacked.sequence)
            assertArrayEquals(video, unpacked.videoPayload)
            assertArrayEquals(depth, unpacked.depthU8Payload)
            val variance = CvrpPacketCodec.computeLumaVarianceFromU8(unpacked.videoPayload)
            if (variance > 1e-4f) nonBlackCount++
            val decodedPcm = CvrpPacketCodec.decodePcmF32Le(unpacked.audioPcmF32Le)
            assertEquals(pcmSamples.size, decodedPcm.size)
        }
        val elapsedSec = (System.nanoTime() - tStartNs) / 1_000_000_000.0
        val fps = decodedFrames / elapsedSec.coerceAtLeast(1e-6)
        assertTrue("Expected >= 30 non-black frames, got $nonBlackCount", nonBlackCount >= 30)
        assertTrue("Expected >= 30 fps decode cadence, got $fps", fps >= 30.0)

        // Verify tampered CVRP MAC fails closed.
        val validWire = CvrpPacketCodec.pack(
            CvrpPacketCodec.RelayFramePacket(1L, 16L, 4, 4, 0, byteArrayOf(1, 2, 3, 4)),
            token,
        )
        val tampered = validWire.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 0xFF).toByte() }
        var caughtHmac = false
        try {
            CvrpPacketCodec.unpack(tampered, token)
        } catch (_: SecurityException) {
            caughtHmac = true
        }
        assertTrue(caughtHmac)

        // Verify malformed CVRP magic/version/flags/alignment rejected.
        var caughtBadMagic = false
        try {
            CvrpPacketCodec.unpack(validWire.copyOf().also { it[0] = 'X'.code.toByte() }, token)
        } catch (_: IllegalArgumentException) {
            caughtBadMagic = true
        }
        assertTrue(caughtBadMagic)

        var caughtBadAudioAlign = false
        try {
            CvrpPacketCodec.pack(
                CvrpPacketCodec.RelayFramePacket(2L, 32L, 4, 4, 2, byteArrayOf(1, 2), ByteArray(5), ByteArray(0)),
                token,
            )
        } catch (_: IllegalArgumentException) {
            caughtBadAudioAlign = true
        }
        assertTrue(caughtBadAudioAlign)

        // Verify mode switching across 2D Curved, 3D Realtime, 180 Panini Dome.
        val ctrl = ChaosVrSessionController()
        ctrl.configureRemotePlay(RemotePlaySessionConfig(immersiveMode = RemotePlayImmersiveMode.CINEMA_2D_CURVED))
        assertEquals(RemotePlayImmersiveMode.STEREO_3D_REALTIME, ctrl.cycleRemotePlayImmersiveMode())
        ctrl.configureRemotePlay(RemotePlaySessionConfig(immersiveMode = RemotePlayImmersiveMode.VR_180_PANINI_DOME))
        assertEquals(5, ctrl.remotePlayConfig.immersiveMode.nativeCode)
    }

    @Test
    fun gate3_flagSecureBlackoutTriggersAfter45ZeroLumaFrames() {
        val detector = RemotePlaySessionCoordinator.FlagSecureBlackoutDetector()
        val zeroFrame = ByteArray(64 * 36) { 0 }
        val brightFrame = ByteArray(64 * 36) { i -> (i % 256).toByte() }
        assertTrue(CvrpPacketCodec.computeLumaVarianceFromU8(zeroFrame) < 1e-5f)
        assertTrue(CvrpPacketCodec.computeLumaVarianceFromU8(brightFrame) > 0.01f)
        assertEquals(0f, CvrpPacketCodec.computeLumaVarianceFromU8(ByteArray(0)), 1e-6f)

        // 44 black frames must NOT trigger yet.
        repeat(44) {
            assertFalse(detector.observeFrameLumaVariance(CvrpPacketCodec.computeLumaVarianceFromU8(zeroFrame)))
        }
        assertEquals(44, detector.consecutiveBlackFrames)
        // 45th zero-luma frame fires blackout detector.
        assertTrue(detector.observeFrameLumaVariance(CvrpPacketCodec.computeLumaVarianceFromU8(zeroFrame)))
        assertEquals(45, detector.consecutiveBlackFrames)

        // Recovery via non-black frame resets cleanly.
        assertFalse(detector.observeFrameLumaVariance(CvrpPacketCodec.computeLumaVarianceFromU8(brightFrame)))
        assertEquals(0, detector.consecutiveBlackFrames)

        // Preflight warns clearly on official PS Remote Play FLAG_SECURE.
        val psReport = RemotePlaySessionCoordinator.evaluatePreflight(
            requestedTarget = RemotePlayTargetApp.PS_REMOTE_PLAY,
            installedPackages = setOf(RemotePlayTargetApp.PS_REMOTE_PLAY.packageName),
            androidSdkInt = 35,
            shizukuBinderReady = false,
            companionRelayPaired = false,
            parentWhitelisted = true,
            controllerVendorId = 0x054C,
            controllerProductId = 0x0CE6,
            usbOtgConnected = true,
            bluetoothHeadsetActive = false,
            wifi5GhzOr6Ghz = true,
            enabledAccessibilityServices = "com.example/.Service",
        )
        assertNotNull(psReport.flagSecureRiskWarning)
        assertNotNull(psReport.accessibilityConflictWarning)
    }

    @Test
    fun gate4_dualSenseHotkeysAndAudioLimiterStrictlyBelow82Dba() {
        val router = PlayStationGamepadRouter()
        assertTrue(router.isGamepadSource(PlayStationGamepadRouter.SOURCE_GAMEPAD))
        assertTrue(router.isGamepadSource(PlayStationGamepadRouter.SOURCE_JOYSTICK))
        assertFalse(router.isGamepadSource(0x00001002)) // touchscreen
        assertEquals(PlayStationControllerModel.DUALSENSE, router.classifyDevice(0x054C, 0x0CE6))
        assertEquals(PlayStationControllerModel.DUALSENSE_EDGE, router.classifyDevice(0x054C, 0x0DF2))
        assertEquals(PlayStationControllerModel.DUALSHOCK_4_V2, router.classifyDevice(0x054C, 0x09CC))

        // Short L3+R3 (< 600ms) -> ToggleVrDeck.
        assertEquals(PlayStationGamepadRouter.GamepadAction.None, router.onKeyDown(PlayStationGamepadRouter.KEYCODE_BUTTON_THUMBL, 0x054C, 0x0CE6, 0, 1_000L))
        assertEquals(PlayStationGamepadRouter.GamepadAction.None, router.onKeyDown(PlayStationGamepadRouter.KEYCODE_BUTTON_THUMBR, 0x054C, 0x0CE6, 0, 1_050L))
        assertEquals(PlayStationGamepadRouter.GamepadAction.ToggleVrDeck, router.onKeyUp(PlayStationGamepadRouter.KEYCODE_BUTTON_THUMBR, 0x054C, 0x0CE6, 1_250L))
        router.onKeyUp(PlayStationGamepadRouter.KEYCODE_BUTTON_THUMBL, 0x054C, 0x0CE6, 1_260L)

        // Long hold Create+Options (>= 600ms) -> RecenterHeadset.
        assertEquals(PlayStationGamepadRouter.GamepadAction.None, router.onKeyDown(PlayStationGamepadRouter.KEYCODE_BUTTON_SELECT, 0x054C, 0x0CE6, 0, 2_000L))
        assertEquals(PlayStationGamepadRouter.GamepadAction.None, router.onKeyDown(PlayStationGamepadRouter.KEYCODE_BUTTON_START, 0x054C, 0x0CE6, 0, 2_010L))
        assertEquals(PlayStationGamepadRouter.GamepadAction.RecenterHeadset, router.onKeyDown(PlayStationGamepadRouter.KEYCODE_BUTTON_START, 0x054C, 0x0CE6, 1, 2_700L))
        assertEquals(PlayStationGamepadRouter.GamepadAction.None, router.onKeyUp(PlayStationGamepadRouter.KEYCODE_BUTTON_START, 0x054C, 0x0CE6, 2_750L))
        router.onKeyUp(PlayStationGamepadRouter.KEYCODE_BUTTON_SELECT, 0x054C, 0x0CE6, 2_760L)

        // Dedicated PS button -> RecenterHeadset on initial press only.
        assertEquals(PlayStationGamepadRouter.GamepadAction.RecenterHeadset, router.onKeyDown(PlayStationGamepadRouter.KEYCODE_BUTTON_MODE, 0x054C, 0x0CE6, 0, 3_000L))
        assertEquals(PlayStationGamepadRouter.GamepadAction.None, router.onKeyDown(PlayStationGamepadRouter.KEYCODE_BUTTON_MODE, 0x054C, 0x0CE6, 1, 3_100L))

        // Motion axes deadzone + JSON payload.
        val snap = router.onMotionAxes(0x054C, 0x0CE6, 0.02f, -0.75f, Float.NaN, 0.85f, 0.5f, 1.5f, -0.9f, 0.9f)
        assertEquals(0f, snap.lx, 1e-5f)
        assertEquals(-0.75f, snap.ly, 1e-5f)
        assertEquals(0f, snap.rx, 1e-5f)
        assertEquals(1f, snap.r2, 1e-5f)
        assertEquals(-1, snap.dpadX)
        assertEquals(1, snap.dpadY)
        val json = snap.toInputJson()
        assertTrue(json.contains("\"vid\":1356")) // 0x054C
        assertTrue(json.contains("\"pid\":3302")) // 0x0CE6
        router.reset()
        assertEquals(0f, router.ly, 1e-5f)

        // Extreme full-scale 7.1 surround PCM routed through mixRemotePlaySurround71 stays strictly <= 82.0 dBA (0.12589254).
        val hot71 = FloatArray(8 * 256) { 1.0f }
        val safeStereo = NativeBridge.mixRemotePlaySurround71(8, hot71, 48_000, 0f, 0.25f, 0f, 0.9682f, 2)
        assertEquals(2 * 256, safeStereo.size)
        var sumSq = 0.0
        for (s in safeStereo) {
            assertTrue("Sample out of <= 82 dBA bound: $s", s.isFinite() && abs(s.toDouble()) <= 0.12589255)
            sumSq += (s * s).toDouble()
        }
        val rms = sqrt(sumSq / safeStereo.size)
        assertTrue("RMS exceeded <= 82 dBA cap: $rms", rms <= 0.12589255)

        // Verify RemotePlayApiClient endpoints using `!I` length-prefixed multi-frame streaming (>= 30 frames).
        val multiFrameStream = ByteArrayOutputStream()
        for (seq in 0 until 32) {
            val raw = CvrpPacketCodec.pack(
                CvrpPacketCodec.RelayFramePacket(seq.toLong(), seq * 16L, 8, 8, 2, byteArrayOf(10, 20, 30, 40)),
                token,
            )
            multiFrameStream.write(java.nio.ByteBuffer.allocate(4).order(java.nio.ByteOrder.BIG_ENDIAN).putInt(raw.size).array())
            multiFrameStream.write(raw)
        }
        val samplePkt = CvrpPacketCodec.pack(
            CvrpPacketCodec.RelayFramePacket(7L, 112L, 8, 8, 2, byteArrayOf(10, 20, 30, 40)),
            token,
        )
        val cfg = CompanionPairingConfig("192.168.100.25", 8765, pin, token)
        val postedBodies = mutableMapOf<String, String>()
        val lanClient = CompanionLanClient(cfg).apply {
            connectionFactory = { url ->
                when (url.path) {
                    RemotePlayApiClient.PATH_STATUS -> FakeHttpsURLConnection(
                        url,
                        statusCode = 200,
                        bodyBytes = """{"available":true,"ready":true,"active":true,"fps":60,"rtt_ms":14,"target_app":"psplay.grill.com","projection":{"target":"psplay.grill.com","mode":"VR_180_PANINI_DOME"}}""".toByteArray(Charsets.UTF_8),
                    )
                    RemotePlayApiClient.PATH_STREAM -> FakeHttpsURLConnection(
                        url,
                        statusCode = 200,
                        bodyBytes = multiFrameStream.toByteArray(),
                    )
                    else -> object : FakeHttpsURLConnection(url, statusCode = 200) {
                        private val out = ByteArrayOutputStream()
                        override fun getOutputStream(): OutputStream = object : OutputStream() {
                            override fun write(b: Int) { out.write(b) }
                            override fun close() {
                                postedBodies[url.path] = out.toString(Charsets.UTF_8)
                            }
                        }
                    }
                }
            }
        }
        val api = RemotePlayApiClient(lanClient)
        val status = api.fetchStatus()
        assertTrue(status.ready && status.active)
        assertEquals(60f, status.fps, 1e-3f)
        assertEquals(14, status.rttMs)
        assertTrue(api.startSession(RemotePlaySessionConfig()))
        assertTrue(api.sendInput(json))
        val frames = api.fetchStreamFrames(maxFrames = 32, synthetic = true)
        assertEquals(32, frames.size)
        assertEquals(0L, frames.first().sequence)
        assertEquals(31L, frames.last().sequence)
        assertTrue(api.stopSession())
        val startJson = postedBodies[RemotePlayApiClient.PATH_START].orEmpty()
        assertTrue(startJson.contains("\"capture_mode\":\"auto\""))
        assertTrue(startJson.contains("\"codec\":\"h264_nvenc\""))
        assertTrue(startJson.contains("\"mode\":\"VR_180_PANINI_DOME\""))
        assertTrue(startJson.contains("\"upscale\":\"BALANCED_4K_SGSR1\""))
        assertTrue(startJson.contains("\"depth_model_id\":\"depth-anything-v2-small-fp16\""))
        assertTrue(startJson.contains("\"depth_spdx_license\":\"Apache-2.0\""))
        assertTrue(startJson.contains("psplay.grill.com"))

        // Verify JSON escaping in buildStartSessionJson and canonical Python status fallback (available + projection.target).
        val escapedJson = api.buildStartSessionJson(
            config = RemotePlaySessionConfig(),
            captureMode = "win\"dow\\x\n\t\u0007",
            codec = "h264",
        )
        assertTrue(escapedJson.contains("\"codec\":\"h264_nvenc\""))
        assertTrue(escapedJson.contains("\\\"dow\\\\x\\n\\t\\u0007"))
        val hevcJson = api.buildStartSessionJson(RemotePlaySessionConfig(), codec = "hevc")
        assertTrue(hevcJson.contains("\"codec\":\"hevc_nvenc\""))
        val pyStatusApi = RemotePlayApiClient(CompanionLanClient(cfg).apply {
            connectionFactory = { url ->
                FakeHttpsURLConnection(
                    url,
                    statusCode = 200,
                    bodyBytes = """{"available":true,"active":true,"fps":60,"projection":{"target":"psplay.grill.com"}}""".toByteArray(Charsets.UTF_8),
                )
            }
        })
        val pyStatus = pyStatusApi.fetchStatus()
        assertTrue(pyStatus.ready && pyStatus.active)
        assertEquals("psplay.grill.com", pyStatus.targetApp)
        assertEquals(-1, pyStatus.rttMs)

        // Verify CVRP depth dimension resolution (4-byte !HH prefix, full-res, legacy 64x36, fail-closed invalid).
        val prefixedDepth = ByteArray(4 + 64 * 36)
        prefixedDepth[0] = 0; prefixedDepth[1] = 64; prefixedDepth[2] = 0; prefixedDepth[3] = 36
        for (i in 0 until 64 * 36) prefixedDepth[4 + i] = (i % 256).toByte()
        val resolvedPrefixed = CvrpPacketCodec.resolveDepthDimensions(prefixedDepth, 1280, 720)
        assertNotNull(resolvedPrefixed)
        assertEquals(64, resolvedPrefixed!!.second)
        assertEquals(36, resolvedPrefixed.third)
        assertEquals(64 * 36, resolvedPrefixed.first.size)
        val resolvedFull = CvrpPacketCodec.resolveDepthDimensions(ByteArray(16 * 16), 16, 16)
        assertEquals(16, resolvedFull!!.second)
        val resolvedLegacy = CvrpPacketCodec.resolveDepthDimensions(ByteArray(64 * 36), 1920, 1080)
        assertEquals(64, resolvedLegacy!!.second)
        assertNull(CvrpPacketCodec.resolveDepthDimensions(ByteArray(13), 1280, 720))
        assertNull(CvrpPacketCodec.resolveDepthDimensions(ByteArray(0), 1280, 720))
        val inputJson = postedBodies[RemotePlayApiClient.PATH_INPUT].orEmpty()
        assertTrue(inputJson.contains("\"vid\":1356"))
        assertTrue(inputJson.contains("\"sticks\":{"))
        assertTrue(inputJson.contains("\"triggers\":{"))
        assertTrue(inputJson.contains("\"hat\":"))
        assertTrue(inputJson.contains("\"timestamp_ms\":"))

        // Early stop inside streamFrames callback.
        var stoppedEarlyCount = 0
        val earlyCount = api.streamFrames(maxFrames = 32) {
            stoppedEarlyCount++
            stoppedEarlyCount < 3
        }
        assertEquals(3, earlyCount)

        // Verify adaptShaderVersion upgrades 300 -> 320 on GLES 3.2+ and downgrades 320 -> 300 on GLES 3.0.
        assertTrue(CvrpPacketCodec.adaptShaderVersion("#version 300 es\nvoid main(){}", 3, 2).startsWith("#version 320 es"))
        assertTrue(CvrpPacketCodec.adaptShaderVersion("#version 320 es\nvoid main(){}", 3, 0).startsWith("#version 300 es"))

        // Verify Rec.601 stride-aware RGBA luma variance helper (black = 0, checkered > 0).
        val blackRgba = java.nio.ByteBuffer.allocate(8 * 4 * 4)
        assertEquals(0f, RemotePlayAndroidHost.computeRgbaLumaVariance(blackRgba, 4, 4, 32, 4), 1e-6f)
        val brightRgba = java.nio.ByteBuffer.allocate(8 * 4 * 4)
        for (y in 0 until 4) {
            for (x in 0 until 4) {
                val base = y * 32 + x * 4
                val c = if ((x + y) % 2 == 0) 255.toByte() else 0.toByte()
                brightRgba.put(base, c); brightRgba.put(base + 1, c); brightRgba.put(base + 2, c)
            }
        }
        assertTrue(RemotePlayAndroidHost.computeRgbaLumaVariance(brightRgba, 4, 4, 32, 4, sampleStep = 1) > 0.1f)

        // Verify 8-way HID hat encoder.
        assertEquals(-1, PlayStationGamepadRouter.encodeHat(0, 0))
        assertEquals(0, PlayStationGamepadRouter.encodeHat(0, -1))
        assertEquals(1, PlayStationGamepadRouter.encodeHat(1, -1))
        assertEquals(2, PlayStationGamepadRouter.encodeHat(1, 0))
        assertEquals(3, PlayStationGamepadRouter.encodeHat(1, 1))
        assertEquals(4, PlayStationGamepadRouter.encodeHat(0, 1))
        assertEquals(5, PlayStationGamepadRouter.encodeHat(-1, 1))
        assertEquals(6, PlayStationGamepadRouter.encodeHat(-1, 0))
        assertEquals(7, PlayStationGamepadRouter.encodeHat(-1, -1))

        // Invalid length prefix rejected cleanly.
        val badLenApi = RemotePlayApiClient(CompanionLanClient(cfg).apply {
            connectionFactory = { url ->
                FakeHttpsURLConnection(url, statusCode = 200, bodyBytes = byteArrayOf(0, 0, 0, 0))
            }
        })
        var caughtBadLen = false
        try { badLenApi.fetchStreamFrames() } catch (_: java.io.IOException) { caughtBadLen = true }
        assertTrue(caughtBadLen)

        // 204 and empty 200 return empty list cleanly; non-200 throws IOException.
        val emptyApi = RemotePlayApiClient(CompanionLanClient(cfg).apply {
            connectionFactory = { url -> FakeHttpsURLConnection(url, statusCode = 204) }
        })
        assertTrue(emptyApi.fetchStreamFrames().isEmpty())
        val empty200Api = RemotePlayApiClient(CompanionLanClient(cfg).apply {
            connectionFactory = { url -> FakeHttpsURLConnection(url, statusCode = 200, bodyBytes = ByteArray(0)) }
        })
        assertTrue(empty200Api.fetchStreamFrames().isEmpty())
        val errApi = RemotePlayApiClient(CompanionLanClient(cfg).apply {
            connectionFactory = { url -> FakeHttpsURLConnection(url, statusCode = 500) }
        })
        var caughtStatusErr = false
        try { errApi.fetchStatus() } catch (_: java.io.IOException) { caughtStatusErr = true }
        assertTrue(caughtStatusErr)
        var caughtStreamErr = false
        try { errApi.fetchStreamFrames() } catch (_: java.io.IOException) { caughtStreamErr = true }
        assertTrue(caughtStreamErr)
        val badJsonApi = RemotePlayApiClient(CompanionLanClient(cfg).apply {
            connectionFactory = { url -> FakeHttpsURLConnection(url, statusCode = 200, bodyBytes = "[]".toByteArray(Charsets.UTF_8)) }
        })
        assertFalse(badJsonApi.fetchStatus().ready)

        // Cover CvrpPacketCodec edge/error paths (non-finite PCM, invalid token, bad version, bad flags, bad alignment).
        val nonFiniteBytes = CvrpPacketCodec.encodePcmF32Le(floatArrayOf(Float.NaN, Float.POSITIVE_INFINITY, -0.5f))
        val nonFiniteDecoded = CvrpPacketCodec.decodePcmF32Le(nonFiniteBytes)
        assertEquals(0f, nonFiniteDecoded[0], 1e-6f)
        assertEquals(0f, nonFiniteDecoded[1], 1e-6f)
        assertEquals(-0.5f, nonFiniteDecoded[2], 1e-6f)
        var badCount = 0
        try { CvrpPacketCodec.pack(CvrpPacketCodec.RelayFramePacket(0, 0, 1, 1, 0), "short") } catch (_: IllegalArgumentException) { badCount++ }
        try { CvrpPacketCodec.pack(CvrpPacketCodec.RelayFramePacket(0, 0, 1, 1, 3), token) } catch (_: IllegalArgumentException) { badCount++ }
        try { CvrpPacketCodec.unpack(ByteArray(10), token) } catch (_: IllegalArgumentException) { badCount++ }
        try { CvrpPacketCodec.unpack(samplePkt, "short") } catch (_: IllegalArgumentException) { badCount++ }
        try { CvrpPacketCodec.decodePcmF32Le(ByteArray(3)) } catch (_: IllegalArgumentException) { badCount++ }
        // Signed packet with tampered flags byte fails HMAC, then re-check bad version path.
        try { CvrpPacketCodec.unpack(samplePkt.copyOf().also { it[4] = 9 }, token) } catch (_: IllegalArgumentException) { badCount++ }
        assertEquals(6, badCount)
        assertEquals(0f, CvrpPacketCodec.computeLumaVarianceFromU8(ByteArray(0), 0), 1e-6f)

        // Cover PlayStationGamepadRouter extra paths (Create+Options short toggle, neutral dpad, single key release, non-combo).
        assertEquals(PlayStationGamepadRouter.GamepadAction.None, router.onKeyDown(PlayStationGamepadRouter.KEYCODE_BUTTON_A, 0x054C, 0x0CE6, 0, 4_000L))
        assertEquals(PlayStationGamepadRouter.GamepadAction.None, router.onKeyUp(PlayStationGamepadRouter.KEYCODE_BUTTON_A, 0x054C, 0x0CE6, 4_050L))
        assertEquals(PlayStationGamepadRouter.GamepadAction.None, router.onKeyDown(PlayStationGamepadRouter.KEYCODE_BUTTON_SELECT, 0x054C, 0x0CE6, 0, 5_000L))
        assertEquals(PlayStationGamepadRouter.GamepadAction.None, router.onKeyDown(PlayStationGamepadRouter.KEYCODE_BUTTON_START, 0x054C, 0x0CE6, 0, 5_010L))
        assertEquals(PlayStationGamepadRouter.GamepadAction.ToggleVrDeck, router.onKeyUp(PlayStationGamepadRouter.KEYCODE_BUTTON_START, 0x054C, 0x0CE6, 5_100L))
        router.onKeyUp(PlayStationGamepadRouter.KEYCODE_BUTTON_SELECT, 0x054C, 0x0CE6, 5_120L)
        val neutralSnap = router.onMotionAxes(0x054C, 0x0CE6, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)
        assertEquals(0, neutralSnap.dpadX)
        assertEquals(0, neutralSnap.dpadY)

        // Cover ChaosVrSessionController CONSOLE pillar selection.
        val consoleCtrl = ChaosVrSessionController()
        consoleCtrl.selectPillar(ChaosPillar.CONSOLE)
        assertEquals(ChaosPillar.CONSOLE, consoleCtrl.activePillar)
        assertEquals(ChaosVrSessionController.CINEMA_WORLD_SLUG, consoleCtrl.activeWorld)
    }
}
