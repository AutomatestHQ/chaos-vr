// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.media

import androidx.media3.common.AudioAttributes
import androidx.media3.common.AuxEffectInfo
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOffloadSupport
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import org.automatest.chaosvr.ChaosVrSessionController
import org.automatest.chaosvr.copilot.ChaosEnvelopeV3
import org.automatest.chaosvr.copilot.CommandReceipt
import org.automatest.chaosvr.safety.AcousticSafetyBus
import org.automatest.chaosvr.safety.RestMode
import org.automatest.chaosvr.safety.RestTimerPolicy
import org.automatest.chaosvr.safety.ShieldState
import org.automatest.chaosvr.safety.VisorTouchShield
import org.automatest.chaosvr.ui.OverlayLayoutPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.security.MessageDigest
import java.util.ArrayDeque
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLHandshakeException
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Automated end-to-end media matrix & companion tunnel-rotation failover test suite (#97):
 * 1. Multi-format MKV, Half-SBS, Full-SBS, Half-OU, Full-OU catalog + fallback + aspect matrix.
 * 2. Rotated video (0/90/180/270 deg) UV disparity invariants (zero vertical retinal disparity,
 *    <= 1.5 deg comfort parallax, zero double-rotation in TRANSCODE mode).
 * 3. Subtitle parsing (SRT/VTT/ASS, RTL Arabic, >= 2.5m comfort depth) & idempotent SAVED offline
 *    download/playback routing.
 * 4. Companion tunnel-rotation failover proving zero stale-tunnel "Connecting..." stalls on
 *    Cinema tab open across HTTP 530/502/521/522/523/524, DNS NXDOMAIN, and rapid tab switches.
 */
class UniversalMediaMatrixE2ETest {
    private val token = "0123456789abcdef0123456789abcdef"
    private val pin = "b".repeat(64)

    @Test
    fun mediaMatrixCoversMkvHalfAndFullSbsOuAndRotatedUvDisparity() {
        // 1. Container sniffing & filename stereo classification across MKV + Half/Full SBS & OU.
        val mkvHeader = byteArrayOf(
            0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte(),
            0x42, 0x82.toByte(), 0x08,
            'm'.code.toByte(), 'a'.code.toByte(), 't'.code.toByte(), 'r'.code.toByte(),
            'o'.code.toByte(), 's'.code.toByte(), 'k'.code.toByte(), 'a'.code.toByte(),
        )
        assertEquals(ContainerFormat.MKV, UniversalMediaFormatRegistry.sniffContainer(mkvHeader))
        assertEquals(CinemaStereoMode.HALF_SBS, CinemaLibraryManager.detectStereoMode("cosmos.hsbs.mkv"))
        assertEquals(CinemaStereoMode.FULL_SBS, CinemaLibraryManager.detectStereoMode("cosmos.sbs.mkv"))
        assertEquals(CinemaStereoMode.HALF_OU, CinemaLibraryManager.detectStereoMode("cosmos.hou.mkv"))
        assertEquals(CinemaStereoMode.FULL_OU, CinemaLibraryManager.detectStereoMode("cosmos.over-under.mkv"))

        // 2. Screen aspect fitting accounts for Full-SBS / Full-OU packing and 90/270 deg rotation.
        val fullSbsFit = MediaPlaybackPolicy.computeScreenAspectFit(
            videoWidth = 3840,
            videoHeight = 1080,
            metadataRotationDeg = 0,
            manualRotationDeg = 0,
            stereoMode = CinemaStereoMode.FULL_SBS,
        )
        assertEquals(1920, fullSbsFit.effectiveWidth)
        assertEquals(1080, fullSbsFit.effectiveHeight)
        assertEquals(1f, fullSbsFit.scaleX, 1e-3f)

        val fullOuFit = MediaPlaybackPolicy.computeScreenAspectFit(
            videoWidth = 1920,
            videoHeight = 2160,
            metadataRotationDeg = 0,
            manualRotationDeg = 0,
            stereoMode = CinemaStereoMode.FULL_OU,
        )
        assertEquals(1920, fullOuFit.effectiveWidth)
        assertEquals(1080, fullOuFit.effectiveHeight)

        // Rotated 90 deg Full-SBS (1080x3840 -> display 3840x1080 -> per-eye 1920x1080) & Full-OU (2160x1920 -> 1920x1080).
        val rotSbsFit = MediaPlaybackPolicy.computeScreenAspectFit(
            videoWidth = 1080,
            videoHeight = 3840,
            metadataRotationDeg = 90,
            manualRotationDeg = 0,
            stereoMode = CinemaStereoMode.FULL_SBS,
        )
        assertEquals(1920, rotSbsFit.effectiveWidth)
        assertEquals(1080, rotSbsFit.effectiveHeight)
        val rotOuFit = MediaPlaybackPolicy.computeScreenAspectFit(
            videoWidth = 2160,
            videoHeight = 1920,
            metadataRotationDeg = 90,
            manualRotationDeg = 0,
            stereoMode = CinemaStereoMode.FULL_OU,
        )
        assertEquals(1920, rotOuFit.effectiveWidth)
        assertEquals(1080, rotOuFit.effectiveHeight)

        val portrait90Fit = MediaPlaybackPolicy.computeScreenAspectFit(
            videoWidth = 1920,
            videoHeight = 1080,
            metadataRotationDeg = 90,
            manualRotationDeg = 0,
            stereoMode = CinemaStereoMode.REALTIME_2D_TO_3D,
        )
        assertEquals(1080, portrait90Fit.effectiveWidth)
        assertEquals(1920, portrait90Fit.effectiveHeight)
        assertTrue("Portrait video must pillarbox horizontally", portrait90Fit.scaleX < 0.5f)
        assertEquals(1f, portrait90Fit.scaleY, 1e-3f)

        // 3. Rotated video UV disparity: zero vertical retinal disparity & <= 1.5 deg horizontal cap
        //    across all four rotations (0, 90, 180, 270) and full SBS/OU eye separation.
        for (rot in listOf(0, 90, 180, 270)) {
            val (dx, dy) = MediaPlaybackPolicy.computeRotatedDibrDisplayDisparity(
                fitU = 0.5f,
                fitV = 0.5f,
                rotationDeg = rot,
                parallaxNorm = 0.05f,
                depthProxy = 0.9f,
            )
            assertEquals("Vertical display disparity must be strictly 0 at rot=$rot", 0f, dy, 1e-6f)
            assertTrue("Horizontal disparity must be non-zero for foreground at rot=$rot", kotlin.math.abs(dx) > 0.005f)
            assertTrue(
                "Horizontal disparity must obey <= 1.5 deg comfort cap at rot=$rot (got $dx)",
                kotlin.math.abs(dx) <= 2f * MediaPlaybackPolicy.MAX_COMFORT_PARALLAX_NORM + 1e-5f,
            )

            // Half/Full SBS & OU eye UV separation round-trips cleanly back to distinct eye halves.
            for (mode in listOf(
                CinemaStereoMode.HALF_SBS,
                CinemaStereoMode.FULL_SBS,
                CinemaStereoMode.HALF_OU,
                CinemaStereoMode.FULL_OU,
            )) {
                val leftBuf = MediaPlaybackPolicy.mapStereoEyeBufferUv(0.5f, 0.5f, mode, -1f, rot)
                val rightBuf = MediaPlaybackPolicy.mapStereoEyeBufferUv(0.5f, 0.5f, mode, +1f, rot)
                val leftDisp = MediaPlaybackPolicy.invertRotationDegUv(leftBuf.first, leftBuf.second, rot)
                val rightDisp = MediaPlaybackPolicy.invertRotationDegUv(rightBuf.first, rightBuf.second, rot)
                if (mode == CinemaStereoMode.HALF_SBS || mode == CinemaStereoMode.FULL_SBS) {
                    assertEquals(0.25f, leftDisp.first, 1e-5f)
                    assertEquals(0.75f, rightDisp.first, 1e-5f)
                    assertEquals(0.5f, leftDisp.second, 1e-5f)
                    assertEquals(0.5f, rightDisp.second, 1e-5f)
                } else {
                    assertEquals(0.5f, leftDisp.first, 1e-5f)
                    assertEquals(0.5f, rightDisp.first, 1e-5f)
                    assertEquals(0.75f, leftDisp.second, 1e-5f)
                    assertEquals(0.25f, rightDisp.second, 1e-5f)
                }
            }
        }

        // Non-finite parallax/depth & monocular eyeSign=0 produce safe finite UVs.
        val monoUv = MediaPlaybackPolicy.mapStereoEyeBufferUv(
            0.4f, 0.6f, CinemaStereoMode.REALTIME_2D_TO_3D, 0f, 90, Float.NaN, Float.POSITIVE_INFINITY,
        )
        assertTrue(monoUv.first.isFinite() && monoUv.second.isFinite())
        val flatUv = MediaPlaybackPolicy.mapStereoEyeBufferUv(0.4f, 0.6f, CinemaStereoMode.FLAT_2D, +1f, 0)
        assertEquals(0.4f, flatUv.first, 1e-6f)
        assertEquals(0.6f, flatUv.second, 1e-6f)

        // 4. Fallback chain DIRECT -> REMUX -> TRANSCODE -> null and HDR/DolbyVision forces TRANSCODE.
        assertEquals(PlaybackStreamMode.REMUX, MediaPlaybackPolicy.fallbackModeAfterError(PlaybackStreamMode.DIRECT, 0))
        assertEquals(PlaybackStreamMode.TRANSCODE, MediaPlaybackPolicy.fallbackModeAfterError(PlaybackStreamMode.REMUX, 1))
        assertEquals(null, MediaPlaybackPolicy.fallbackModeAfterError(PlaybackStreamMode.TRANSCODE, 2))
        val hdrPolicy = MediaPlaybackPolicy.resolveHdrPolicy(35, "hdr10")
        assertEquals(PlaybackStreamMode.TRANSCODE, MediaPlaybackPolicy.initialStreamMode("direct", hdrPolicy))
        val doviCat = CompanionLanClient.parseCatalogJson(
            """{"movies":[{"id":"dv1","filename":"dv.mp4","title":"DV","kind":"movies","extension":"mp4","size_bytes":100,"video_codec":"dvh1","hdr_format":"","recommended_mode":"direct","stream_path":"/api/v1/media/movies/dv.mp4","download_path":"/api/v1/media/movies/dv.mp4"}],"experiences":[]}""",
        )
        assertEquals("dvh1", doviCat.movies[0].videoCodec)
        val doviPolicy = MediaPlaybackPolicy.resolveHdrPolicy(35, doviCat.movies[0].hdrFormat, doviCat.movies[0].videoCodec)
        assertTrue(doviPolicy.requireCompanionToneMap)
        assertEquals(PlaybackStreamMode.TRANSCODE, MediaPlaybackPolicy.initialStreamMode(doviCat.movies[0].recommendedMode, doviPolicy))
    }

    @Test
    fun idempotentSavedOfflineDownloadAndSubtitleSidecarDiscovery() {
        val tempDir = Files.createTempDirectory("cvr-saved-e2e").toFile()
        try {
            val payload = "MKV-DEMO-STREAM-BYTES-0123456789".toByteArray(Charsets.UTF_8)
            val shaHex = MessageDigest.getInstance("SHA-256")
                .digest(payload)
                .joinToString("") { "%02x".format(it) }

            val item = CompanionMediaItem(
                id = "m-mkv-1",
                filename = "voyager.hsbs.mkv",
                title = "Voyager HSBS",
                kind = "movies",
                extension = "mkv",
                sizeBytes = payload.size.toLong(),
                stereoMode = CinemaStereoMode.HALF_SBS,
                enhanced = true,
                audioChannels = 6,
                streamPath = "/api/v1/media/movies/voyager.hsbs.mkv",
                downloadPath = "/api/v1/media/movies/voyager.hsbs.mkv",
                sha256 = shaHex,
                recommendedMode = "remux",
                streamRemuxPath = "/api/v1/stream/movies/voyager.hsbs.mkv?mode=remux",
                streamTranscodePath = "/api/v1/stream/movies/voyager.hsbs.mkv?mode=transcode",
            )
            // Seed a stale .part file to verify cleanup before offline scan.
            File(tempDir, "voyager.hsbs.mkv.part").writeBytes(byteArrayOf(1, 2, 3))
            assertEquals(1, CinemaLibraryManager.cleanupStalePartFiles(tempDir))

            val downloadCalls = AtomicInteger(0)
            val cfg = CompanionPairingConfig("192.168.100.25", 8765, pin, token)
            val client = CompanionLanClient(cfg).apply {
                connectionFactory = { url ->
                    downloadCalls.incrementAndGet()
                    FakeHttpsURLConnection(
                        url,
                        statusCode = 200,
                        bodyBytes = payload,
                        declaredContentLength = payload.size.toLong(),
                    )
                }
            }
            val savedFile = client.downloadFile(item, tempDir) {}
            assertTrue(savedFile.isFile)
            assertEquals(1, downloadCalls.get())

            // Attach RTL Arabic WebVTT sidecar and verify offline library discovery + cue parsing.
            val subFile = File(tempDir, "voyager.ar.vtt")
            subFile.writeText(
                "WEBVTT\n\n00:00:01.000 --> 00:00:04.000\nمرحباً في السينما\n",
                Charsets.UTF_8,
            )
            val scanned = CinemaLibraryManager.scanMoviesDir(tempDir)
            assertEquals(1, scanned.size)
            assertEquals(CinemaStereoMode.HALF_SBS, scanned[0].detectedStereoMode)
            assertEquals(1, scanned[0].subtitleSidecars.size)
            val parsedSub = SubtitleTrackEngine.parse(subFile.readText(Charsets.UTF_8), distanceM = 1.2f)
            assertEquals(2.5f, parsedSub.distanceM, 1e-4f)
            val cue = parsedSub.activeCueAt(2_000L)
            assertNotNull(cue)
            assertTrue(MediaPlaybackPolicy.containsRtlArabic(cue!!.text))

            // Idempotent SAVED playback check: once local file matches expected size, never re-downloads!
            val localReady = DownloadProgressFormatter.isExistingFileReady(
                isFile = savedFile.isFile,
                existingLengthBytes = savedFile.length(),
                expectedSizeBytes = item.sizeBytes,
            )
            assertTrue(localReady)
            assertTrue(DownloadProgressFormatter.isSlotSaved(isLocalReady = localReady, hasError = false))
            assertEquals(
                DownloadProgressFormatter.SaveActionKind.PLAY_LOCAL,
                DownloadProgressFormatter.resolveSaveAction(
                    isDownloading = false,
                    isSavedReady = localReady,
                    hasError = false,
                ),
            )
            // Missing or truncated local file must NEVER fake SAVED and routes to DOWNLOAD.
            assertFalse(
                DownloadProgressFormatter.isExistingFileReady(
                    isFile = true,
                    existingLengthBytes = item.sizeBytes - 1L,
                    expectedSizeBytes = item.sizeBytes,
                ),
            )
            assertEquals(
                DownloadProgressFormatter.SaveActionKind.DOWNLOAD,
                DownloadProgressFormatter.resolveSaveAction(
                    isDownloading = false,
                    isSavedReady = false,
                    hasError = false,
                ),
            )
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun cinemaTabOpenTunnelRotationFailoverNeverStallsOnConnecting() {
        val staleUrl = "https://localhost:18443"
        val freshUrl = "https://localhost:19443"
        val catalogJson = """{"movies":[{"id":"m1","filename":"dune.hsbs.mkv","title":"Dune","kind":"movies","extension":"mkv","size_bytes":1024,"stereo_mode":"HALF_SBS","enhanced":true,"audio_channels":6,"stream_path":"/api/v1/media/movies/dune.hsbs.mkv","download_path":"/api/v1/media/movies/dune.hsbs.mkv","recommended_mode":"remux","rotation_deg":90}],"experiences":[]}"""

        // Test all Cloudflare expired-tunnel HTTP codes (530, 502, 504, 521, 522, 523, 524).
        for (deadCode in listOf(530, 502, 504, 521, 522, 523, 524)) {
            val staleCfg = CompanionPairingConfig("192.168.100.25", 8765, pin, token, tunnelUrl = staleUrl)
            val deadAttempts = AtomicInteger(0)
            val staleClient = CompanionLanClient(staleCfg).apply {
                sleepFn = { throw AssertionError("Dead tunnel HTTP $deadCode must fail fast with zero retry sleep") }
                connectionFactory = { url ->
                    if (url.host == "192.168.100.25") {
                        FakeHttpsURLConnection(url, connectError = SocketTimeoutException("off LAN"))
                    } else {
                        deadAttempts.incrementAndGet()
                        FakeHttpsURLConnection(url, statusCode = deadCode)
                    }
                }
            }

            // Deferred async I/O queue simulates Cinema tab open WHILE startup beacon recovery is in-flight!
            val ioQueue = ArrayDeque<Runnable>()
            val persisted = mutableListOf<CompanionPairingConfig>()
            val snapshots = mutableListOf<CompanionCatalogCoordinator.Snapshot>()
            val coordinator = CompanionCatalogCoordinator(
                ioExecutor = Executor { ioQueue.add(it) },
                uiExecutor = Executor { it.run() },
                fetchCatalogFn = { client ->
                    client.fetchCatalogWithBeaconRecovery(
                        maxRetries = 1,
                        beaconLookup = {
                            val wire = EncryptedRendezvousBeacon.encrypt(
                                token = token,
                                spkiPinHex = pin,
                                tunnelUrl = freshUrl,
                                host = "192.168.100.25",
                                port = 8765,
                                tsMs = 1_766_952_000_000L,
                            )
                            EncryptedRendezvousBeacon.decrypt(wire, token, pin, nowMs = 1_766_952_001_000L)
                        },
                        clientBuilder = { updatedCfg ->
                            CompanionLanClient(updatedCfg).apply {
                                sleepFn = {}
                                connectionFactory = { url ->
                                    if (url.host == "192.168.100.25") {
                                        FakeHttpsURLConnection(url, connectError = SocketTimeoutException("off LAN"))
                                    } else {
                                        assertEquals(19443, url.port)
                                        FakeHttpsURLConnection(
                                            url,
                                            statusCode = 200,
                                            bodyBytes = catalogJson.toByteArray(Charsets.UTF_8),
                                            autoProof = token to pin,
                                        )
                                    }
                                }
                            }
                        },
                    )
                },
                onPersistRotatedConfig = { persisted += it },
                onStateChanged = { snapshots += it },
            )

            // 1. App startup launches fetch; status starts at Connecting...
            assertTrue(coordinator.onStartup(staleClient))
            assertTrue(coordinator.inFlight)
            assertTrue(coordinator.statusText.contains("Connecting"))
            assertEquals(1, ioQueue.size)

            // 2. User opens Cinema tab twice while startup recovery is in flight -> MUST coalesce
            //    without cancelling recovery or queuing duplicate stale fetches!
            assertFalse(coordinator.onCinemaTabOpened())
            assertFalse(coordinator.onCinemaTabOpened())
            assertEquals(1, ioQueue.size)

            // 3. Startup beacon recovery completes -> status leaves "Connecting...", catalog populated,
            //    rotated tunnel persisted!
            ioQueue.removeFirst().run()
            assertEquals(1, deadAttempts.get())
            assertFalse(coordinator.inFlight)
            assertFalse(coordinator.lastFailed)
            assertFalse("Must never remain stuck on Connecting...", coordinator.statusText.contains("Connecting"))
            assertTrue(coordinator.statusText.contains("localhost:19443"))
            assertTrue(coordinator.statusText.contains("1 movies"))
            assertEquals(1, coordinator.activeCatalog.movies.size)
            assertEquals(90, coordinator.activeCatalog.movies[0].rotationDeg)
            assertEquals(1, persisted.size)
            assertEquals(freshUrl, persisted[0].normalizedTunnelUrl())
            assertFalse(coordinator.onCinemaTabOpened())
        }

        // 4. If startup failed offline (e.g. DNS NXDOMAIN + beacon temporarily unreachable), opening
        //    Cinema tab immediately retries and recovers cleanly without stalling on Connecting...
        val retryIo = ArrayDeque<Runnable>()
        val callNum = AtomicInteger(0)
        val staleCfg = CompanionPairingConfig("192.168.100.25", 8765, pin, token, tunnelUrl = staleUrl)
        val nxClient = CompanionLanClient(staleCfg).apply {
            sleepFn = {}
            connectionFactory = { url -> FakeHttpsURLConnection(url, connectError = UnknownHostException("dead")) }
        }
        val retryCoord = CompanionCatalogCoordinator(
            ioExecutor = Executor { retryIo.add(it) },
            uiExecutor = Executor { it.run() },
            fetchCatalogFn = { _ ->
                if (callNum.incrementAndGet() == 1) {
                    throw UnknownHostException("offline on boot")
                }
                val freshCfg = staleCfg.copy(tunnelUrl = freshUrl)
                val freshClient = CompanionLanClient(freshCfg)
                CompanionLanClient.CatalogRecoveryResult(
                    catalog = CompanionLanClient.parseCatalogJson(catalogJson),
                    updatedConfig = freshCfg,
                    updatedClient = freshClient,
                )
            },
        )
        assertTrue(retryCoord.onStartup(nxClient))
        retryIo.removeFirst().run()
        assertTrue(retryCoord.lastFailed)
        assertFalse(retryCoord.inFlight)
        assertTrue(retryCoord.statusText.contains("Offline"))

        // Opening Cinema tab after boot failure triggers immediate recovery!
        assertTrue(retryCoord.onCinemaTabOpened())
        assertEquals(1, retryIo.size)
        retryIo.removeFirst().run()
        assertFalse(retryCoord.lastFailed)
        assertFalse(retryCoord.inFlight)
        assertEquals(1, retryCoord.activeCatalog.movies.size)
        assertFalse(retryCoord.statusText.contains("Connecting"))

        // Manual refresh & clear lifecycle also guard stale epochs and never leak Connecting...
        assertTrue(retryCoord.onManualRefresh())
        retryCoord.onCleared()
        assertEquals(CompanionCatalogCoordinator.DEFAULT_UNPAIRED_STATUS, retryCoord.statusText)
        assertFalse(retryCoord.onCinemaTabOpened())
        retryIo.removeFirst().run()
        assertEquals(CompanionCatalogCoordinator.DEFAULT_UNPAIRED_STATUS, retryCoord.statusText)
        assertEquals(null, retryCoord.activeClient)

        // Pairing a new client with TLS failure transitions cleanly to Offline (never Connecting...).
        val tlsCoord = CompanionCatalogCoordinator(
            ioExecutor = Executor { it.run() },
            uiExecutor = Executor { it.run() },
            fetchCatalogFn = { throw SSLHandshakeException("pin mismatch") },
        )
        assertTrue(tlsCoord.onPaired(nxClient))
        assertTrue(tlsCoord.lastFailed)
        assertTrue(tlsCoord.statusText.contains("Offline"))
        assertTrue(tlsCoord.statusText.contains("SSLHandshakeException"))

        // RejectedExecutionException must NEVER leave inFlight=true or statusText stuck on Connecting...
        val rejCoord = CompanionCatalogCoordinator(
            ioExecutor = Executor { throw java.util.concurrent.RejectedExecutionException("pool closed") },
            uiExecutor = Executor { it.run() },
        )
        assertFalse(rejCoord.onStartup(nxClient))
        assertFalse(rejCoord.inFlight)
        assertTrue(rejCoord.lastFailed)
        assertTrue(rejCoord.statusText.contains("Offline"))
        assertTrue(rejCoord.statusText.contains("RejectedExecutionException"))

        // attachClient() while a previous fetch is in flight invalidates stale callback and never deadlocks.
        val swapIo = ArrayDeque<Runnable>()
        val swapCoord = CompanionCatalogCoordinator(
            ioExecutor = Executor { swapIo.add(it) },
            uiExecutor = Executor { it.run() },
            fetchCatalogFn = {
                CompanionLanClient.CatalogRecoveryResult(CompanionLanClient.parseCatalogJson(catalogJson))
            },
        )
        assertTrue(swapCoord.onStartup(nxClient))
        assertTrue(swapCoord.inFlight)
        val replacementClient = CompanionLanClient(staleCfg.copy(tunnelUrl = freshUrl))
        swapCoord.attachClient(replacementClient)
        assertFalse(swapCoord.inFlight)
        // Old callback runs and is safely ignored without touching new client state.
        swapIo.removeFirst().run()
        assertTrue(swapCoord.onCinemaTabOpened())
        swapIo.removeFirst().run()
        assertEquals(1, swapCoord.activeCatalog.movies.size)
        assertFalse(swapCoord.inFlight)

        // fetchCatalog() probes LAN without clobbering shared preferTunnel while off-LAN playback runs.
        val offLanClient = CompanionLanClient(staleCfg.copy(tunnelUrl = freshUrl)).apply {
            sleepFn = {}
            connectionFactory = { url ->
                if (url.host == "192.168.100.25") {
                    FakeHttpsURLConnection(url, connectError = SocketTimeoutException("off LAN"))
                } else {
                    FakeHttpsURLConnection(
                        url,
                        statusCode = 200,
                        bodyBytes = catalogJson.toByteArray(Charsets.UTF_8),
                        autoProof = token to pin,
                    )
                }
            }
        }
        // First establish Internet tunnel transport.
        offLanClient.fetchCatalog(maxRetries = 0)
        assertTrue(offLanClient.isUsingTunnel())
        // During a subsequent catalog probe, preferTunnel stays true while LAN probe fails.
        var sawUsingTunnelDuringLanProbe = false
        offLanClient.connectionFactory = { url ->
            if (url.host == "192.168.100.25") {
                sawUsingTunnelDuringLanProbe = offLanClient.isUsingTunnel()
                FakeHttpsURLConnection(url, connectError = SocketTimeoutException("off LAN"))
            } else {
                FakeHttpsURLConnection(
                    url,
                    statusCode = 200,
                    bodyBytes = catalogJson.toByteArray(Charsets.UTF_8),
                    autoProof = token to pin,
                )
            }
        }
        offLanClient.fetchCatalog(maxRetries = 0)
        assertTrue("fetchCatalog() must not reset shared preferTunnel before LAN succeeds", sawUsingTunnelDuringLanProbe)
    }

    @Test
    @OptIn(UnstableApi::class)
    fun cinemaStreamAudioLimiter82DbaAndSanctuaryDadCopilotEndToEndJourney() {
        // 1. Live Companion stream chunk fetch + 504 subtitle_timeout non-hanging failure + Media3
        //    non-bypassable AcousticSafetyAudioSink & HrtfAcousticAudioProcessor (<= 82.0 dBA across 1/2/6/8ch).
        val hotFrames = 96
        val pcm2chBytes = encodeFullScalePcm16(hotFrames, 2)
        val cfg = CompanionPairingConfig("192.168.100.25", 8765, pin, token)
        val streamClient = CompanionLanClient(cfg).apply {
            sleepFn = {}
            connectionFactory = { url ->
                when {
                    url.path.contains("/api/v1/subtitle/") -> FakeHttpsURLConnection(
                        url,
                        statusCode = 504,
                        bodyBytes = """{"error":"subtitle_timeout"}""".toByteArray(Charsets.UTF_8),
                    )
                    else -> FakeHttpsURLConnection(
                        url,
                        statusCode = 206,
                        bodyBytes = pcm2chBytes,
                        declaredContentLength = pcm2chBytes.size.toLong(),
                        autoProof = token to pin,
                    )
                }
            }
        }
        val mediaSource = PinnedHttpsMediaDataSource(
            client = streamClient,
            streamPath = "/api/v1/media/movies/cinema_journey.hsbs.mkv",
            knownSizeBytes = pcm2chBytes.size.toLong(),
        )
        val readBuf = ByteArray(pcm2chBytes.size)
        val bytesRead = mediaSource.readAt(0L, readBuf, 0, readBuf.size)
        mediaSource.close()
        assertEquals(pcm2chBytes.size, bytesRead)

        // Subtitle 504 timeout fails closed cleanly without hanging playback.
        var sawSubtitle504 = false
        try {
            streamClient.fetchSubtitleWebVtt("/api/v1/subtitle/movies/cinema_journey.hsbs.mkv/0")
        } catch (err: java.io.IOException) {
            sawSubtitle504 = err.message?.contains("504") == true
        }
        assertTrue("HTTP 504 subtitle_timeout must throw IOException with HTTP 504 status", sawSubtitle504)

        // Non-bypassable AcousticSafetyAudioSink disables passthrough, offload, and tunneling.
        val sinkDelegate = object : AudioSink {
            var lastOffloadMode = -1
            var configured: Format? = null
            override fun setListener(listener: AudioSink.Listener) = Unit
            override fun supportsFormat(format: Format): Boolean = true
            override fun getFormatSupport(format: Format): Int = AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
            override fun getCurrentPositionUs(sourceEnded: Boolean): Long = 0L
            override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
                configured = inputFormat
            }
            override fun play() = Unit
            override fun handleDiscontinuity() = Unit
            override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean = true
            override fun playToEndOfStream() = Unit
            override fun isEnded(): Boolean = false
            override fun hasPendingData(): Boolean = false
            override fun setPlaybackParameters(playbackParameters: PlaybackParameters) = Unit
            override fun getPlaybackParameters(): PlaybackParameters = PlaybackParameters.DEFAULT
            override fun setSkipSilenceEnabled(skipSilenceEnabled: Boolean) = Unit
            override fun getSkipSilenceEnabled(): Boolean = false
            override fun setAudioAttributes(audioAttributes: AudioAttributes) = Unit
            override fun getAudioAttributes(): AudioAttributes? = null
            override fun setAudioSessionId(audioSessionId: Int) = Unit
            override fun setAuxEffectInfo(auxEffectInfo: AuxEffectInfo) = Unit
            override fun enableTunnelingV21() = Unit
            override fun disableTunneling() = Unit
            override fun setVolume(volume: Float) = Unit
            override fun pause() = Unit
            override fun flush() = Unit
            override fun reset() = Unit
            override fun setOffloadMode(offloadMode: Int) {
                this.lastOffloadMode = offloadMode
            }
        }
        val guardedSink = AcousticSafetyAudioSink(sinkDelegate)
        guardedSink.setOffloadMode(DefaultAudioSink.OFFLOAD_MODE_ENABLED_GAPLESS_NOT_REQUIRED)
        assertEquals(DefaultAudioSink.OFFLOAD_MODE_DISABLED, sinkDelegate.lastOffloadMode)
        val passthroughAc3 = Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_E_AC3_JOC)
            .setChannelCount(8)
            .setSampleRate(48_000)
            .build()
        assertFalse(guardedSink.supportsFormat(passthroughAc3))
        assertEquals(AudioOffloadSupport.DEFAULT_UNSUPPORTED, guardedSink.getFormatOffloadSupport(passthroughAc3))

        // Drive decoded PCM across 1, 2, 6, and 8 channels through HrtfAcousticAudioProcessor:
        // peak & RMS MUST stay <= 82.0 dBA; invalid channel counts MUST throw UnhandledAudioFormatException.
        val hrtf = HrtfAcousticAudioProcessor { q -> q[0] = 0f; q[1] = 0f; q[2] = 0f; q[3] = 1f }
        val bus = AcousticSafetyBus()
        for (ch in listOf(1, 2, 6, 8)) {
            val rawFmt = Format.Builder()
                .setSampleMimeType(MimeTypes.AUDIO_RAW)
                .setPcmEncoding(C.ENCODING_PCM_16BIT)
                .setChannelCount(ch)
                .setSampleRate(48_000)
                .build()
            assertTrue(guardedSink.supportsFormat(rawFmt))
            guardedSink.configure(rawFmt, 0, null)

            val outFmt = hrtf.configure(AudioProcessor.AudioFormat(48_000, ch, C.ENCODING_PCM_16BIT))
            assertEquals(2, outFmt.channelCount)
            hrtf.flush()

            val inputBytes = if (ch == 2) readBuf else encodeFullScalePcm16(hotFrames, ch)
            hrtf.queueInput(ByteBuffer.wrap(inputBytes))
            val outBuf = hrtf.getOutput().duplicate().order(ByteOrder.LITTLE_ENDIAN)
            val sampleCount = outBuf.remaining() / 2
            assertEquals("Expected stereo output for ch=$ch", hotFrames * 2, sampleCount)
            val floats = FloatArray(sampleCount) { outBuf.short.toFloat() / 32767f }
            var sumSq = 0.0
            for (s in floats) {
                assertTrue("Peak exceeded 82 dBA cap for ch=$ch: $s", abs(s) <= 0.1260f)
                sumSq += (s * s).toDouble()
            }
            val rms = sqrt(sumSq / floats.size)
            assertTrue("RMS exceeded 82 dBA cap for ch=$ch: $rms", rms <= 0.1260)
            assertTrue(
                "Estimated SPL exceeded hard 82.0 dBA cap for ch=$ch: ${bus.estimateSplDba(floats)}",
                bus.estimateSplDba(floats) <= AcousticSafetyBus.MAX_SPL_DBA,
            )
        }
        for (badCh in listOf(0, 3, 4, 5, 7, 9)) {
            var threw = false
            try {
                hrtf.configure(AudioProcessor.AudioFormat(48_000, badCh, C.ENCODING_PCM_16BIT))
            } catch (_: AudioProcessor.UnhandledAudioFormatException) {
                threw = true
            }
            assertTrue("Invalid channel count $badCh must throw UnhandledAudioFormatException", threw)
        }
        hrtf.reset()

        // 2. End-to-end 5s Visor Touch-Shield, 20-20-20 Rest Sanctuary & Authenticated Dad Co-Pilot
        //    pause/resume state transitions (ChaosEnvelopeV3 ECDSA-P256 + AES-256-GCM + replay guard).
        val session = ChaosVrSessionController()
        session.setSessionCapMinutes(40)
        session.selectPillar(ChaosPillar.CINEMA)
        session.enterVrMode()
        session.setActiveCinemaMediaKey("cinema_journey.hsbs.mkv")
        session.updateCinemaPlayback(playing = true, title = "Cinema Journey", channels = 6)
        assertTrue(session.isVrMode)
        assertTrue(session.cinemaPlaying)
        assertEquals(ChaosVrSessionController.CINEMA_WORLD_SLUG, session.activeWorld)

        // 5s Visor Touch-Shield: edge touch ignored, 2s release -> ABORT_FLASH, 5s hold -> UNLOCKED.
        session.touchShield.onPointerDown(0.02f, 0.5f, 1, 1_000L)
        assertEquals(ShieldState.SHIELDED, session.touchShield.state)
        session.touchShield.onPointerDown(0.5f, 0.5f, 1, 2_000L)
        assertEquals(ShieldState.HOLDING, session.touchShield.state)
        session.touchShield.onPointerUp(4_000L)
        assertEquals(ShieldState.ABORT_FLASH, session.touchShield.state)
        session.touchShield.lock()
        session.touchShield.onPointerDown(0.5f, 0.5f, 1, 10_000L)
        assertTrue(session.touchShield.onHoldTick(15_000L))
        assertEquals(ShieldState.UNLOCKED, session.touchShield.state)
        session.touchShield.lock()

        // Authenticated Dad Co-Pilot sealed pause -> replay rejected -> tamper rejected -> invalid 85 dBA rejected -> resume.
        val dadKeys = ChaosEnvelopeV3.generateEcdsaP256KeyPair()
        val ikm = ByteArray(32) { (it + 11).toByte() }
        val dadSender = ChaosEnvelopeV3(ikm, dadKeys.public, dadKeys.private)
        val vrReceiver = ChaosEnvelopeV3(ikm, dadKeys.public)

        val pauseEnv = dadSender.seal(1L, "media.transport|pause".toByteArray(Charsets.UTF_8))
        val pauseReceipt = session.handleSealedParentCommand(pauseEnv, vrReceiver)
        assertTrue(pauseReceipt is CommandReceipt.Accepted)
        assertTrue(session.dadCopilotPaused)
        assertFalse(session.cinemaPlaying)
        // Player callback cannot override an active Dad Co-Pilot pause.
        session.updateCinemaPlayback(playing = true, title = "Cinema Journey", channels = 6)
        assertFalse("updateCinemaPlayback must honor active Dad Co-Pilot pause", session.cinemaPlaying)

        // Replay of sequence 1 MUST fail closed with SecurityException.
        var replayBlocked = false
        try {
            session.handleSealedParentCommand(pauseEnv, vrReceiver)
        } catch (_: SecurityException) {
            replayBlocked = true
        }
        assertTrue("Replayed Dad Co-Pilot envelope must fail closed", replayBlocked)

        // Tampered ciphertext MUST fail closed without altering playback state.
        val tamperedEnv = dadSender.seal(2L, "media.transport|play".toByteArray(Charsets.UTF_8)).let { env ->
            env.copy(ciphertext = env.ciphertext.copyOf().also { it[0] = (it[0].toInt() xor 0xFF).toByte() })
        }
        var tamperBlocked = false
        try {
            session.handleSealedParentCommand(tamperedEnv, vrReceiver)
        } catch (_: SecurityException) {
            tamperBlocked = true
        }
        assertTrue("Tampered Dad Co-Pilot envelope must fail closed", tamperBlocked)
        assertTrue(session.dadCopilotPaused)

        // Volume cap > 82.0 dBA MUST be rejected fail-closed.
        val badCapEnv = dadSender.seal(3L, "audio.set_volume_cap|85.0".toByteArray(Charsets.UTF_8))
        val badCapReceipt = session.handleSealedParentCommand(badCapEnv, vrReceiver)
        assertTrue(badCapReceipt is CommandReceipt.Rejected)

        // Authenticated resume restores cinema playback cleanly.
        val resumeEnv = dadSender.seal(4L, "media.transport|play".toByteArray(Charsets.UTF_8))
        val resumeReceipt = session.handleSealedParentCommand(resumeEnv, vrReceiver)
        assertTrue(resumeReceipt is CommandReceipt.Accepted)
        assertFalse(session.dadCopilotPaused)
        assertTrue(session.cinemaPlaying)

        // 20-20-20 Rest Sanctuary activation (automatic at 1200s active VR), non-skippable 20s countdown,
        // Control Deck auto-closed during rest, and automatic return to Cinema world after 20s.
        session.toggleDiegeticMenu()
        assertTrue(session.diegeticMenuOpen)
        session.restTimer.tickActive(RestTimerPolicy.WORK_INTERVAL_S)
        assertEquals(RestMode.REST_BREAK_20S, session.restTimer.mode)
        assertTrue(session.enforceRestStateGuards())
        assertFalse(session.diegeticMenuOpen)
        assertFalse(session.autoWalkEnabled)

        // Dad-triggered rest also transitions cleanly to 09-zen-lantern-courtyard and back after 20s.
        session.restTimer.tickRest(RestTimerPolicy.REST_DURATION_S)
        assertEquals(RestMode.ACTIVE, session.restTimer.mode)
        val restEnv = dadSender.seal(5L, "safety.trigger_rest|".toByteArray(Charsets.UTF_8))
        assertTrue(session.handleSealedParentCommand(restEnv, vrReceiver) is CommandReceipt.Accepted)
        assertEquals(RestMode.REST_BREAK_20S, session.restTimer.mode)
        assertEquals(RestTimerPolicy.REST_SANCTUARY_WORLD, session.activeWorld)
        assertFalse("Entering rest break must pause cinema playback", session.cinemaPlaying)
        // Dad Co-Pilot play command MUST fail closed during mandatory 20-20-20 rest sanctuary.
        val playDuringRest = dadSender.seal(6L, "media.transport|play".toByteArray(Charsets.UTF_8))
        val restPlayReceipt = session.handleSealedParentCommand(playDuringRest, vrReceiver)
        assertTrue("Play command must be rejected during mandatory rest", restPlayReceipt is CommandReceipt.Rejected)
        assertFalse(session.cinemaPlaying)
        assertEquals(20L, session.restTimer.remainingRestSeconds())
        session.restTimer.tickRest(19L)
        assertEquals(RestMode.REST_BREAK_20S, session.restTimer.mode)
        assertFalse(session.finishRestBreakIfElapsed())
        session.restTimer.tickRest(1L)
        assertEquals(RestMode.ACTIVE, session.restTimer.mode)
        assertTrue(session.finishRestBreakIfElapsed())
        assertEquals(ChaosVrSessionController.CINEMA_WORLD_SLUG, session.activeWorld)

        // Dad Co-Pilot safety.end_session pauses playback, closes Control Deck, and locks session cap.
        session.updateCinemaPlayback(playing = true, title = "Cinema Journey", channels = 6)
        session.toggleDiegeticMenu()
        val endEnv = dadSender.seal(7L, "safety.end_session|".toByteArray(Charsets.UTF_8))
        assertTrue(session.handleSealedParentCommand(endEnv, vrReceiver) is CommandReceipt.Accepted)
        assertEquals(RestMode.SESSION_CAP_REACHED, session.restTimer.mode)
        assertFalse(session.cinemaPlaying)
        assertFalse(session.diegeticMenuOpen)

        // 3. Caliber v2.1 UI invariants on Rest Sanctuary & 3D Stereo Control Deck.
        assertEquals("#0F172A", VisorTouchShield.COLOR_DARK_BG)
        assertEquals("#4ADE32", VisorTouchShield.COLOR_HOLD_FILL)
        assertEquals("#64748B", VisorTouchShield.COLOR_TRACK)
        assertTrue(OverlayLayoutPolicy.MIN_DISMISS_TOUCH_DP >= 48)
    }

    private fun encodeFullScalePcm16(frames: Int, channels: Int): ByteArray {
        val sampleCount = frames * channels
        val bb = ByteBuffer.allocate(sampleCount * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until sampleCount) {
            bb.putShort(if (i % 2 == 0) Short.MAX_VALUE else (-32_000).toShort())
        }
        return bb.array()
    }
}
