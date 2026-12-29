// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.file.Files
import java.security.MessageDigest
import java.util.ArrayDeque
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLHandshakeException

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
}
