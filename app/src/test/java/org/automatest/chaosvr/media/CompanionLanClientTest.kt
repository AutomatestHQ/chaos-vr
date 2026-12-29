// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.media

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.SocketTimeoutException
import java.net.URL
import java.nio.file.Files
import java.security.MessageDigest
import java.security.cert.Certificate
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.HttpsURLConnection

internal open class FakeHttpsURLConnection(
    url: URL,
    private val statusCode: Int = 200,
    private val bodyBytes: ByteArray = ByteArray(0),
    private val declaredContentLength: Long = bodyBytes.size.toLong(),
    private val responseHeaders: Map<String, String> = emptyMap(),
    private val connectError: Throwable? = null,
    private val streamFactory: (() -> InputStream)? = null,
    private val autoProof: Pair<String, String>? = null, // (token, spkiPinHex)
) : HttpsURLConnection(url) {
    var disconnected: Boolean = false
        private set
    val sentHeaders: MutableMap<String, String> = LinkedHashMap()

    override fun setRequestProperty(key: String?, value: String?) {
        super.setRequestProperty(key, value)
        if (key != null && value != null) {
            sentHeaders[key] = value
        }
    }

    override fun connect() {
        connectError?.let { throw it }
        connected = true
    }

    override fun getResponseCode(): Int {
        connectError?.let { throw it }
        return statusCode
    }

    override fun getContentLengthLong(): Long = declaredContentLength

    override fun getHeaderField(name: String?): String? {
        if (name == null) return null
        val direct = responseHeaders.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
        if (direct != null) return direct
        val proofCfg = autoProof ?: return null
        val (token, pin) = proofCfg
        if (name.equals("X-ChaosVR-SPKI", ignoreCase = true)) return pin
        if (name.equals("X-ChaosVR-Server-Proof", ignoreCase = true)) {
            val nonce = sentHeaders["X-ChaosVR-Nonce"].orEmpty()
            return CompanionLanClient.computeServerProof(token, pin, nonce, url.path)
        }
        return null
    }

    override fun getInputStream(): InputStream {
        connectError?.let { throw it }
        return streamFactory?.invoke() ?: ByteArrayInputStream(bodyBytes)
    }

    override fun disconnect() {
        disconnected = true
    }

    override fun usingProxy(): Boolean = false

    override fun getCipherSuite(): String = "TLS_AES_256_GCM_SHA384"

    override fun getLocalCertificates(): Array<Certificate>? = null

    override fun getServerCertificates(): Array<Certificate> = emptyArray()
}

class CompanionLanClientTest {
    private val pin = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
    private val token = "abcdef0123456789abcdef0123456789"

    private fun dualConfig() = CompanionPairingConfig(
        host = "192.168.100.25",
        port = 8765,
        spkiPinHex = pin,
        token = token,
        tunnelUrl = "https://demo-vr.trycloudflare.com",
    )

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    @Test
    fun parsesAndRoundTripsPairingUriAndRejectsInvalidOnes() {
        val uri = "chaosvr://pair?host=192.168.100.25&port=8765&pin=$pin&token=$token"
        val cfg = CompanionPairingConfig.parsePairingUri(uri)
        assertNotNull(cfg)
        assertEquals("192.168.100.25", cfg!!.host)
        assertEquals(8765, cfg.port)
        assertEquals(pin, cfg.spkiPinHex)
        assertEquals("https://192.168.100.25:8765", cfg.baseUrl())
        assertEquals(cfg, CompanionPairingConfig.parsePairingUri(cfg.toPairingUri()))

        assertNull(CompanionPairingConfig.parsePairingUri("http://192.168.1.5:8765"))
        assertNull(CompanionPairingConfig.parsePairingUri("chaosvr://pair?host=&port=8765&pin=$pin&token=1234567890123456"))
        assertNull(CompanionPairingConfig.parsePairingUri("chaosvr://pair?host=10.0.0.1&port=99999&pin=$pin&token=1234567890123456"))
        assertNull(CompanionPairingConfig.parsePairingUri("chaosvr://pair?host=10.0.0.1&port=8765&pin=short&token=1234567890123456"))
        assertNull(CompanionPairingConfig.parsePairingUri("chaosvr://pair?host=10.0.0.1&port=8765&pin=$pin&token=short"))
        assertNull(CompanionPairingConfig.parsePairingUri("chaosvr://pair?host=10.0.0.1&port=8765&pin=$pin&token=1234567890123456&tunnel=http://evil.example"))

        val dualUri = "chaosvr://pair?host=192.168.100.25&port=8765&pin=$pin&token=$token&tunnel=https%3A%2F%2Fdemo-vr.trycloudflare.com"
        val dualCfg = CompanionPairingConfig.parsePairingUri(dualUri)
        assertNotNull(dualCfg)
        assertEquals("https://demo-vr.trycloudflare.com", dualCfg!!.normalizedTunnelUrl())
        assertEquals(dualCfg, CompanionPairingConfig.parsePairingUri(dualCfg.toPairingUri()))

        val nonce = "00112233445566778899aabbccddeeff"
        val proof = CompanionLanClient.computeServerProof(token, pin, nonce, "/api/v1/catalog")
        assertTrue(CompanionLanClient.verifyServerProof(token, pin, nonce, "/api/v1/catalog", proof))
        assertFalse(CompanionLanClient.verifyServerProof(token, pin, nonce, "/api/v1/health", proof))
        assertFalse(CompanionLanClient.verifyServerProof("wrongtoken0123456789", pin, nonce, "/api/v1/catalog", proof))
        assertFalse(CompanionLanClient.verifyServerProof(token, pin, nonce, "/api/v1/catalog", "short"))
    }

    @Test
    fun parsesCatalogJsonAndStereoModesAndHex() {
        val raw = """
            {
              "movies": [
                {
                  "id": "space-trip",
                  "filename": "space_trip.hsbs.mkv",
                  "title": "Space Trip",
                  "kind": "movies",
                  "extension": "mkv",
                  "size_bytes": 123456,
                  "stereo_mode": "HALF_SBS",
                  "enhanced": true,
                  "audio_channels": 6,
                  "stream_path": "/api/v1/media/movies/space_trip.hsbs.mkv",
                  "download_path": "/api/v1/media/movies/space_trip.hsbs.mkv",
                  "sha256": "$pin"
                }
              ],
              "experiences": [
                {
                  "id": "01-hyper-rollercoaster",
                  "filename": "01-hyper-rollercoaster.360-sbs.mp4",
                  "title": "Hyper VR Roller Coaster",
                  "size_bytes": 99999,
                  "enhanced": false,
                  "stream_path": "/api/v1/media/experiences/01-hyper-rollercoaster.360-sbs.mp4"
                }
              ]
            }
        """.trimIndent()

        val cat = CompanionLanClient.parseCatalogJson(raw)
        assertEquals(1, cat.movies.size)
        assertEquals(1, cat.experiences.size)
        val m = cat.movies[0]
        assertEquals("Space Trip", m.title)
        assertEquals(CinemaStereoMode.HALF_SBS, m.stereoMode)
        assertEquals(6, m.audioChannels)
        assertTrue(m.enhanced)
        assertEquals(CinemaStereoMode.VR360_SBS, cat.experiences[0].stereoMode)
        assertEquals(32, CompanionLanClient.hexToBytes(pin).size)
        assertEquals(0, CompanionLanClient.parseCatalogJson("[]").movies.size)
    }

    @Test
    fun createTunnelSslContextUsesTls13AndInitializesTunnelClient() {
        val ctx = CompanionLanClient.createTunnelSslContext()
        assertEquals("TLSv1.3", ctx.protocol)
        assertNotNull(ctx.socketFactory)

        val client = CompanionLanClient(dualConfig())
        assertEquals("LAN", client.activeTransportLabel())
        assertFalse(client.isUsingTunnel())
    }

    @Test
    fun failoverHandlesLan5xxAndIoErrorsThenRecoversViaCooldownProbeAndBidirectionalTunnelFallback() {
        val clock = AtomicLong(1_000L)
        val lanCalls = AtomicInteger(0)
        val tunnelCalls = AtomicInteger(0)
        var lanBehavior: (URL) -> FakeHttpsURLConnection = { url ->
            FakeHttpsURLConnection(url, statusCode = 503)
        }
        var tunnelBehavior: (URL) -> FakeHttpsURLConnection = { url ->
            FakeHttpsURLConnection(url, statusCode = 200, autoProof = token to pin)
        }

        val client = CompanionLanClient(dualConfig()).apply {
            clockMs = { clock.get() }
            lanRetryCooldownMs = 30_000L
            connectionFactory = { url ->
                if (url.host == "192.168.100.25") {
                    lanCalls.incrementAndGet()
                    lanBehavior(url)
                } else {
                    tunnelCalls.incrementAndGet()
                    tunnelBehavior(url)
                }
            }
        }

        // 1. LAN 503 -> disconnects LAN, fails over to Tunnel with verified HMAC proof.
        val (conn1, usedTunnel1) = client.openAuthenticatedConnection("/api/v1/catalog")
        assertTrue(usedTunnel1)
        assertTrue(client.isUsingTunnel())
        assertEquals("Internet", client.activeTransportLabel())
        assertEquals("LAN->Internet [Http503]", client.lastFailoverDiagnostic)
        assertEquals(1, lanCalls.get())
        assertEquals(1, tunnelCalls.get())
        conn1.disconnect()

        // 2. Within cooldown (<30s): stays directly on Tunnel with zero LAN probes.
        clock.set(15_000L)
        val (conn2, usedTunnel2) = client.openAuthenticatedConnection("/api/v1/catalog")
        assertTrue(usedTunnel2)
        assertEquals(1, lanCalls.get())
        assertEquals(2, tunnelCalls.get())
        conn2.disconnect()

        // 3. After cooldown (>=30s): probes LAN; LAN still timing out -> stays on Tunnel and refreshes cooldown.
        clock.set(31_000L)
        lanBehavior = { url -> FakeHttpsURLConnection(url, connectError = SocketTimeoutException("lan down")) }
        val (conn3, usedTunnel3) = client.openAuthenticatedConnection("/api/v1/catalog")
        assertTrue(usedTunnel3)
        assertEquals("LAN->Internet [SocketTimeoutException]", client.lastFailoverDiagnostic)
        assertEquals(2, lanCalls.get())
        assertEquals(3, tunnelCalls.get())
        conn3.disconnect()

        // 4. After next cooldown (>=61s): LAN healthy again -> seamlessly recovers back to LAN!
        clock.set(62_000L)
        lanBehavior = { url -> FakeHttpsURLConnection(url, statusCode = 200) }
        val (conn4, usedTunnel4) = client.openAuthenticatedConnection("/api/v1/catalog")
        assertFalse(usedTunnel4)
        assertFalse(client.isUsingTunnel())
        assertEquals("LAN", client.activeTransportLabel())
        assertEquals("Internet->LAN [Recovered]", client.lastFailoverDiagnostic)
        assertEquals(3, lanCalls.get())
        conn4.disconnect()

        // 5. LAN IOException puts us back on Tunnel, then Tunnel 502 triggers immediate bidirectional fallback to LAN!
        lanBehavior = { url -> FakeHttpsURLConnection(url, connectError = IOException("wifi blip")) }
        val (conn5, usedTunnel5) = client.openAuthenticatedConnection("/api/v1/catalog")
        assertTrue(usedTunnel5)
        conn5.disconnect()

        clock.set(63_000L) // strictly within cooldown!
        tunnelBehavior = { url -> FakeHttpsURLConnection(url, statusCode = 502) }
        lanBehavior = { url -> FakeHttpsURLConnection(url, statusCode = 200) }
        val (conn6, usedTunnel6) = client.openAuthenticatedConnection("/api/v1/catalog")
        assertFalse(usedTunnel6)
        assertFalse(client.isUsingTunnel())
        assertEquals("Internet->LAN [Http502]", client.lastFailoverDiagnostic)
        conn6.disconnect()
    }

    @Test
    fun tunnelProofFailureFailsClosedWithoutPoisoningPreferTunnelOrFallingBackToLan() {
        val clock = AtomicLong(1_000L)
        val lanCalls = AtomicInteger(0)
        var lanError: Throwable? = IOException("lan unreachable")
        var tunnelAutoProof: Pair<String, String>? = null
        var tunnelHeaders: Map<String, String> = mapOf(
            "X-ChaosVR-SPKI" to pin,
            "X-ChaosVR-Server-Proof" to "0".repeat(64), // forged HMAC
        )

        val client = CompanionLanClient(dualConfig()).apply {
            clockMs = { clock.get() }
            connectionFactory = { url ->
                if (url.host == "192.168.100.25") {
                    lanCalls.incrementAndGet()
                    FakeHttpsURLConnection(url, statusCode = 200, connectError = lanError)
                } else {
                    FakeHttpsURLConnection(
                        url,
                        statusCode = 200,
                        responseHeaders = tunnelHeaders,
                        autoProof = tunnelAutoProof,
                    )
                }
            }
        }

        // 1. LAN fails -> Tunnel forged proof MUST throw SecurityException AND must NOT poison preferTunnel!
        var threwSec = false
        try {
            client.openAuthenticatedConnection("/api/v1/catalog")
        } catch (_: SecurityException) {
            threwSec = true
        }
        assertTrue(threwSec)
        assertFalse(client.isUsingTunnel())
        assertEquals(1, lanCalls.get())

        // 2. Establish legitimate Tunnel session when LAN is down.
        tunnelHeaders = emptyMap()
        tunnelAutoProof = token to pin
        val (validConn, usedTunnel) = client.openAuthenticatedConnection("/api/v1/catalog")
        assertTrue(usedTunnel)
        assertTrue(client.isUsingTunnel())
        assertEquals(2, lanCalls.get())
        validConn.disconnect()

        // 3. Even if LAN is healthy again, when preferTunnel is true and within cooldown,
        //    a forged Tunnel proof MUST fail closed immediately WITHOUT falling back to LAN.
        lanError = null
        clock.set(2_000L)
        tunnelAutoProof = null
        tunnelHeaders = mapOf("X-ChaosVR-SPKI" to "f".repeat(64), "X-ChaosVR-Server-Proof" to "0".repeat(64))
        var threwSec2 = false
        try {
            client.openAuthenticatedConnection("/api/v1/catalog")
        } catch (_: SecurityException) {
            threwSec2 = true
        }
        assertTrue(threwSec2)
        assertEquals(2, lanCalls.get())
    }

    @Test
    fun downloadFileEnforcesAtomicPartRenameSizeIntegrityAndCleanupOnFailure() {
        val dir = Files.createTempDirectory("chaosvr-download-test").toFile()
        try {
            val fullPayload = ByteArray(4096) { i -> (i % 251).toByte() }
            val fullSha = sha256Hex(fullPayload)

            val cfg = CompanionPairingConfig(
                host = "192.168.100.25",
                port = 8765,
                spkiPinHex = pin,
                token = token,
            )
            var nextConn: (URL) -> FakeHttpsURLConnection = { url ->
                FakeHttpsURLConnection(url, statusCode = 200, bodyBytes = fullPayload)
            }
            val client = CompanionLanClient(cfg).apply {
                connectionFactory = { url -> nextConn(url) }
            }

            // 1. Happy path with SHA-256 verification and atomic rename.
            val itemWithSha = CompanionMediaItem(
                id = "m1",
                filename = "space_trip.sbs.mp4",
                title = "Space Trip",
                kind = "movies",
                extension = "mp4",
                sizeBytes = fullPayload.size.toLong(),
                stereoMode = CinemaStereoMode.FULL_SBS,
                enhanced = true,
                audioChannels = 6,
                streamPath = "/api/v1/media/movies/space_trip.sbs.mp4",
                downloadPath = "/api/v1/media/movies/space_trip.sbs.mp4",
                sha256 = fullSha,
            )
            val progressEvents = mutableListOf<Int>()
            val saved = client.downloadFile(itemWithSha, dir) { progressEvents += it }
            assertTrue(saved.isFile)
            assertArrayEquals(fullPayload, saved.readBytes())
            assertFalse(File(dir, "space_trip.sbs.mp4.part").exists())
            assertEquals(100, progressEvents.last())

            // 2. Truncated stream when server omits SHA-256 (>64 MB case) MUST fail written == total and delete .part!
            val itemNoSha = itemWithSha.copy(filename = "big_movie.mp4", sha256 = "", sizeBytes = 4096L)
            val truncatedBytes = fullPayload.copyOf(2048)
            nextConn = { url ->
                FakeHttpsURLConnection(
                    url,
                    statusCode = 200,
                    bodyBytes = truncatedBytes,
                    declaredContentLength = 4096L,
                )
            }
            var caughtTrunc = false
            try {
                client.downloadFile(itemNoSha, dir) {}
            } catch (_: IOException) {
                caughtTrunc = true
            }
            assertTrue(caughtTrunc)
            assertFalse(File(dir, "big_movie.mp4").exists())
            assertFalse(File(dir, "big_movie.mp4.part").exists())

            // 3. Complete download without SHA-256 succeeds when written == total.
            nextConn = { url ->
                FakeHttpsURLConnection(url, statusCode = 200, bodyBytes = fullPayload, declaredContentLength = -1L)
            }
            val savedNoSha = client.downloadFile(itemNoSha, dir) {}
            assertTrue(savedNoSha.isFile)
            assertEquals(4096L, savedNoSha.length())

            // 4. SHA-256 mismatch deletes .part and throws SecurityException.
            val itemBadSha = itemWithSha.copy(filename = "corrupt.mp4", sha256 = "f".repeat(64))
            nextConn = { url -> FakeHttpsURLConnection(url, statusCode = 200, bodyBytes = fullPayload) }
            var caughtBadSha = false
            try {
                client.downloadFile(itemBadSha, dir) {}
            } catch (_: SecurityException) {
                caughtBadSha = true
            }
            assertTrue(caughtBadSha)
            assertFalse(File(dir, "corrupt.mp4").exists())
            assertFalse(File(dir, "corrupt.mp4.part").exists())

            // 5. Mid-stream IOException deletes .part and rethrows.
            val itemMidIo = itemWithSha.copy(filename = "dropped.mp4", sha256 = "")
            nextConn = { url ->
                FakeHttpsURLConnection(
                    url,
                    statusCode = 200,
                    declaredContentLength = 4096L,
                    streamFactory = {
                        object : InputStream() {
                            var sent = 0
                            override fun read(): Int = -1
                            override fun read(b: ByteArray, off: Int, len: Int): Int {
                                if (sent == 0) {
                                    sent = 512
                                    return 512
                                }
                                throw IOException("socket reset mid-body")
                            }
                        }
                    },
                )
            }
            var caughtMidIo = false
            try {
                client.downloadFile(itemMidIo, dir) {}
            } catch (_: IOException) {
                caughtMidIo = true
            }
            assertTrue(caughtMidIo)
            assertFalse(File(dir, "dropped.mp4").exists())
            assertFalse(File(dir, "dropped.mp4.part").exists())

            // 6. Header Content-Length disagreeing with catalog sizeBytes MUST fail and clean up .part!
            val itemMismatch = itemWithSha.copy(filename = "mismatch.mp4", sha256 = "", sizeBytes = 4096L)
            nextConn = { url ->
                FakeHttpsURLConnection(
                    url,
                    statusCode = 200,
                    bodyBytes = truncatedBytes,
                    declaredContentLength = 2048L,
                )
            }
            var caughtHeaderMismatch = false
            try {
                client.downloadFile(itemMismatch, dir) {}
            } catch (_: IOException) {
                caughtHeaderMismatch = true
            }
            assertTrue(caughtHeaderMismatch)
            assertFalse(File(dir, "mismatch.mp4").exists())
            assertTrue(dir.listFiles().orEmpty().none { it.name.endsWith(".part") })

            // 7. Malformed non-empty SHA-256 metadata (short or non-hex) fails closed with SecurityException,
            //    oversized stream aborts early, and .part filename is rejected.
            var caughtBadMeta = false
            try {
                client.downloadFile(itemWithSha.copy(filename = "badmeta.mp4", sha256 = "short"), dir) {}
            } catch (_: SecurityException) {
                caughtBadMeta = true
            }
            assertTrue(caughtBadMeta)

            var caughtNonHexSha = false
            try {
                client.downloadFile(itemWithSha.copy(filename = "nonhex.mp4", sha256 = "z".repeat(64)), dir) {}
            } catch (_: SecurityException) {
                caughtNonHexSha = true
            }
            assertTrue(caughtNonHexSha)

            val oversizedPayload = ByteArray(8192) { 7 }
            nextConn = { url ->
                FakeHttpsURLConnection(
                    url,
                    statusCode = 200,
                    bodyBytes = oversizedPayload,
                    declaredContentLength = -1L,
                )
            }
            var caughtOversized = false
            try {
                client.downloadFile(itemWithSha.copy(filename = "oversized.mp4", sha256 = "", sizeBytes = 4096L), dir) {}
            } catch (_: IOException) {
                caughtOversized = true
            }
            assertTrue(caughtOversized)
            assertFalse(File(dir, "oversized.mp4").exists())
            assertTrue(dir.listFiles().orEmpty().none { it.name.endsWith(".part") })

            var caughtPartName = false
            try {
                client.downloadFile(itemWithSha.copy(filename = "tricky.mp4.part"), dir) {}
            } catch (_: IllegalArgumentException) {
                caughtPartName = true
            }
            assertTrue(caughtPartName)

            // 8. HTTP 404 throws and leaves no .part file.
            nextConn = { url -> FakeHttpsURLConnection(url, statusCode = 404) }
            var caught404 = false
            try {
                client.downloadFile(itemWithSha.copy(filename = "missing.mp4"), dir) {}
            } catch (_: IllegalStateException) {
                caught404 = true
            }
            assertTrue(caught404)
            assertTrue(dir.listFiles().orEmpty().none { it.name.endsWith(".part") })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun tunnelTlsHandshakeFailureAnd5xxDoNotPoisonPreferTunnelOrRetry() {
        val clock = AtomicLong(1_000L)
        val lanCalls = AtomicInteger(0)
        var lanError: Throwable? = IOException("lan down")
        var tunnelStatus = 503
        var tunnelError: Throwable? = null
        var tunnelProof: Pair<String, String>? = null

        val client = CompanionLanClient(dualConfig()).apply {
            clockMs = { clock.get() }
            connectionFactory = { url ->
                if (url.host == "192.168.100.25") {
                    lanCalls.incrementAndGet()
                    FakeHttpsURLConnection(url, statusCode = 200, connectError = lanError)
                } else {
                    FakeHttpsURLConnection(
                        url,
                        statusCode = tunnelStatus,
                        connectError = tunnelError,
                        autoProof = tunnelProof,
                    )
                }
            }
        }

        // 1. LAN down + Tunnel 503 returns 503 conn WITHOUT pinning preferTunnel = true.
        val (c503, usedTunnel) = client.openAuthenticatedConnection("/api/v1/catalog")
        assertTrue(usedTunnel)
        assertFalse(client.isUsingTunnel())
        assertEquals("LAN->Internet [IOException] [Http503]", client.lastFailoverDiagnostic)
        c503.disconnect()

        // 2. Establish healthy Tunnel, then verify SSLHandshakeException fails closed without LAN fallback.
        tunnelStatus = 200
        tunnelProof = token to pin
        val (cOk, _) = client.openAuthenticatedConnection("/api/v1/catalog")
        assertTrue(client.isUsingTunnel())
        cOk.disconnect()
        val lanBefore = lanCalls.get()

        lanError = null
        tunnelProof = null
        tunnelError = javax.net.ssl.SSLHandshakeException("cert mismatch")
        clock.set(2_000L)
        var caughtSsl = false
        try {
            client.openAuthenticatedConnection("/api/v1/catalog")
        } catch (_: javax.net.ssl.SSLHandshakeException) {
            caughtSsl = true
        }
        assertTrue(caughtSsl)
        assertEquals(lanBefore, lanCalls.get())

        // 3. withTransientRetry must fail closed immediately on SSLHandshakeException (0 retries).
        var retryCalls = 0
        var retryCaught = false
        try {
            CompanionLanClient.withTransientRetry(maxRetries = 2, sleepFn = { throw AssertionError("must not sleep") }) {
                retryCalls++
                throw javax.net.ssl.SSLHandshakeException("pin mismatch")
            }
        } catch (_: javax.net.ssl.SSLHandshakeException) {
            retryCaught = true
        }
        assertTrue(retryCaught)
        assertEquals(1, retryCalls)
    }

    @Test
    fun fetchCatalogAndRequestEnhanceAndRedactedDiagnosticsWorkOverFakeTransport() {
        val cfg = CompanionPairingConfig("192.168.100.25", 8765, pin, token)
        val attempts = AtomicInteger(0)
        val client = CompanionLanClient(cfg).apply {
            sleepFn = {}
            connectionFactory = { url ->
                when {
                    url.path.startsWith("/api/v1/enhance/") -> FakeHttpsURLConnection(url, statusCode = 202)
                    attempts.incrementAndGet() == 1 -> FakeHttpsURLConnection(url, statusCode = 503)
                    else -> FakeHttpsURLConnection(
                        url,
                        statusCode = 200,
                        bodyBytes = """{"movies":[],"experiences":[]}""".toByteArray(Charsets.UTF_8),
                    )
                }
            }
        }

        val cat = client.fetchCatalog(maxRetries = 2)
        assertEquals(0, cat.movies.size)
        assertEquals(2, attempts.get())
        assertTrue(client.requestEnhance("movies", "space trip.mp4"))
        assertEquals("[SocketTimeoutException]", CompanionLanClient.redactedErrorTag(SocketTimeoutException("secret-ip:8765")))
    }

    @Test
    fun displayEndpointLabelPrefersTunnelWhenConfiguredOrOverInternetAndRoundTripsTunnelUri() {
        val withTunnel = dualConfig()
        assertEquals("demo-vr.trycloudflare.com", withTunnel.displayEndpointLabel(null))
        assertEquals("demo-vr.trycloudflare.com", withTunnel.displayEndpointLabel("Internet"))
        assertEquals("192.168.100.25:8765", withTunnel.displayEndpointLabel("LAN"))

        val lanOnly = CompanionPairingConfig("192.168.100.25", 8765, pin, token)
        assertEquals("192.168.100.25:8765", lanOnly.displayEndpointLabel(null))
        assertEquals("192.168.100.25:8765", lanOnly.displayEndpointLabel("Internet"))

        val reparsed = CompanionPairingConfig.parsePairingUri(withTunnel.toPairingUri())
        assertEquals(withTunnel, reparsed)
        assertEquals("https://demo-vr.trycloudflare.com", reparsed?.normalizedTunnelUrl())

        // Shared session catalog state updates both Cinema and Experience consumers consistently.
        val session = org.automatest.chaosvr.ChaosVrSessionController()
        val parsedCat = CompanionLanClient.parseCatalogJson(
            """
            {
              "movies": [{"id":"m1","filename":"movie.hsbs.mp4","title":"Space Movie","kind":"movies","stereo_mode":"HALF_SBS","thumb_path":"/api/v1/thumb/movies/movie.hsbs.mp4"}],
              "experiences": [{"id":"01-hyper-rollercoaster","filename":"01-hyper-rollercoaster.360-sbs.mp4","title":"Hyper Coaster","kind":"experiences","stereo_mode":"VR360_SBS","thumb_path":"/api/v1/thumb/experiences/01-hyper-rollercoaster.360-sbs.mp4"}]
            }
            """.trimIndent(),
        )
        session.setCompanionState(withTunnel, parsedCat)
        assertEquals(withTunnel, session.companionConfig)
        assertEquals("/api/v1/thumb/movies/movie.hsbs.mp4", session.companionCatalog.movies.first().thumbPath)
        assertEquals("/api/v1/thumb/experiences/01-hyper-rollercoaster.360-sbs.mp4", session.companionCatalog.experiences.first().thumbPath)
        session.selectCustomExperience("custom-ride", CinemaStereoMode.VR360_MONO)
        assertEquals(ExperienceCatalog.PLAYER_360_WORLD_SLUG, session.activeWorld)
        assertEquals(ChaosPillar.EXPERIENCE, session.activePillar)
        assertFalse(session.cinemaReclineMode)
        assertTrue(session.toggleCinemaReclineMode())
        session.setCinemaReclineMode(false)
        assertFalse(session.cinemaReclineMode)
    }

    @Test
    fun fetchesAuthenticatedThumbnailWithCapValidatesPathsAndComputesSingleEyeCrops() {
        assertTrue(CompanionLanClient.isValidRemoteThumbPath("/api/v1/thumb/movies/demo.mp4"))
        assertTrue(CompanionLanClient.isValidRemoteThumbPath("/api/v1/thumb/experiences/01-coaster.360-sbs.mp4"))
        assertFalse(CompanionLanClient.isValidRemoteThumbPath("/api/v1/media/movies/demo.mp4"))
        assertFalse(CompanionLanClient.isValidRemoteThumbPath("/api/v1/thumb/movies/..%2Fsecret.mp4"))
        assertFalse(CompanionLanClient.isValidRemoteThumbPath("/api/v1/thumb/movies/foo%2Fbar.mp4"))
        assertFalse(CompanionLanClient.isValidRemoteThumbPath("/api/v1/thumb/movies/foo%252Fbar.mp4"))
        assertFalse(CompanionLanClient.isValidRemoteThumbPath("/api/v1/thumb/movies/demo.mp4#frag"))
        assertFalse(CompanionLanClient.isValidRemoteThumbPath("/api/v1/thumb/movies/demo.mp4?token=abc"))
        assertFalse(CompanionLanClient.isValidRemoteThumbPath("/api/v1/thumb/movies/.hidden.mp4"))
        assertFalse(CompanionLanClient.isValidRemoteThumbPath("/api/v1/thumb/other/demo.mp4"))
        assertFalse(CompanionLanClient.isValidRemoteThumbPath("/api/v1/thumb/movies/bad\\name.mp4"))

        assertArrayEquals(intArrayOf(0, 0, 960, 1080), CompanionLanClient.singleEyeCropBounds(1920, 1080, CinemaStereoMode.VR360_SBS))
        assertArrayEquals(intArrayOf(0, 0, 960, 1080), CompanionLanClient.singleEyeCropBounds(1920, 1080, CinemaStereoMode.HALF_SBS))
        assertArrayEquals(intArrayOf(0, 0, 1920, 540), CompanionLanClient.singleEyeCropBounds(1920, 1080, CinemaStereoMode.VR360_OU))
        assertArrayEquals(intArrayOf(0, 0, 1920, 540), CompanionLanClient.singleEyeCropBounds(1920, 1080, CinemaStereoMode.FULL_OU))
        assertArrayEquals(intArrayOf(0, 0, 1920, 1080), CompanionLanClient.singleEyeCropBounds(1920, 1080, CinemaStereoMode.VR360_MONO))
        assertEquals(24, CompanionLanClient.thumbCacheKey("movies/a.mp4").length)

        val jpegBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3)
        val cfg = CompanionPairingConfig("192.168.100.25", 8765, pin, token)
        val okClient = CompanionLanClient(cfg).apply {
            connectionFactory = { url -> FakeHttpsURLConnection(url, statusCode = 200, bodyBytes = jpegBytes) }
        }
        assertArrayEquals(jpegBytes, okClient.fetchThumbnailBytes("/api/v1/thumb/movies/demo.mp4"))

        // Reject oversized thumbnail stream (declared > cap)
        val hugeClient = CompanionLanClient(cfg).apply {
            connectionFactory = { url ->
                FakeHttpsURLConnection(
                    url,
                    statusCode = 200,
                    bodyBytes = ByteArray(1024),
                    declaredContentLength = (CompanionLanClient.MAX_THUMB_BYTES + 10).toLong(),
                )
            }
        }
        var caughtCap = false
        try {
            hugeClient.fetchThumbnailBytes("/api/v1/thumb/movies/demo.mp4")
        } catch (_: IOException) {
            caughtCap = true
        }
        assertTrue(caughtCap)

        // Reject chunked oversized thumbnail stream (unknown declared Content-Length = -1)
        val chunkedHugeClient = CompanionLanClient(cfg).apply {
            connectionFactory = { url ->
                FakeHttpsURLConnection(
                    url,
                    statusCode = 200,
                    bodyBytes = ByteArray(CompanionLanClient.MAX_THUMB_BYTES + 64),
                    declaredContentLength = -1L,
                )
            }
        }
        var caughtChunkedCap = false
        try {
            chunkedHugeClient.fetchThumbnailBytes("/api/v1/thumb/movies/demo.mp4")
        } catch (_: IOException) {
            caughtChunkedCap = true
        }
        assertTrue(caughtChunkedCap)

        // Reject forged tunnel HMAC proof on /api/v1/thumb/
        val badProofTunnelClient = CompanionLanClient(dualConfig()).apply {
            connectionFactory = { url ->
                if (url.host == "192.168.100.25") {
                    FakeHttpsURLConnection(url, connectError = SocketTimeoutException("lan down"))
                } else {
                    FakeHttpsURLConnection(
                        url,
                        statusCode = 200,
                        bodyBytes = jpegBytes,
                        responseHeaders = mapOf(
                            "X-ChaosVR-SPKI" to pin,
                            "X-ChaosVR-Server-Proof" to "0".repeat(64),
                        ),
                    )
                }
            }
        }
        var caughtProof = false
        try {
            badProofTunnelClient.fetchThumbnailBytes("/api/v1/thumb/movies/demo.mp4")
        } catch (_: SecurityException) {
            caughtProof = true
        }
        assertTrue(caughtProof)

        // Reject path traversal before opening network connection
        var caughtTrav = false
        try {
            okClient.fetchThumbnailBytes("/api/v1/thumb/movies/..%2Fetc%2Fpasswd")
        } catch (_: IllegalArgumentException) {
            caughtTrav = true
        }
        assertTrue(caughtTrav)
    }

    @Test
    fun resolveStartupPairingRespectsManualUnpairedFlag() {
        val sealedCfg = CompanionPairingConfig(
            host = "192.168.100.25",
            port = 8765,
            spkiPinHex = pin,
            token = token,
            relayUrl = "https://relay.example.org",
        )
        var assetCalls = 0
        val loader = {
            assetCalls++
            sealedCfg
        }

        // Fresh install (manualUnpaired = false, no saved URI): auto-imports sealed asset.
        val (freshCfg, freshAuto) = CompanionPairingConfig.resolveStartupPairing(null, false, loader)
        assertEquals(sealedCfg, freshCfg)
        assertTrue(freshAuto)
        assertEquals(1, assetCalls)

        // Explicit unpair (manualUnpaired = true): NEVER re-imports sealed asset!
        val (unpairedCfg, unpairedAuto) = CompanionPairingConfig.resolveStartupPairing(null, true, loader)
        assertNull(unpairedCfg)
        assertFalse(unpairedAuto)
        assertEquals(1, assetCalls)

        // Even if a stale saved URI exists while manualUnpaired = true, stay unpaired.
        val (staleCfg, staleAuto) = CompanionPairingConfig.resolveStartupPairing(sealedCfg.toPairingUri(), true, loader)
        assertNull(staleCfg)
        assertFalse(staleAuto)
        assertEquals(1, assetCalls)

        // Explicit re-pair (manualUnpaired = false, saved URI present): loads saved URI without reading asset.
        val (savedCfg, savedAuto) = CompanionPairingConfig.resolveStartupPairing(sealedCfg.toPairingUri(), false, loader)
        assertEquals(sealedCfg, savedCfg)
        assertFalse(savedAuto)
        assertEquals(1, assetCalls)

        // Corrupt saved URI does not silently overwrite with sealed asset.
        val (badCfg, badAuto) = CompanionPairingConfig.resolveStartupPairing("not-a-uri", false, loader)
        assertNull(badCfg)
        assertFalse(badAuto)
        assertEquals(1, assetCalls)

        // Tunnel URL validation rejects backslash, CRLF, C1, Unicode line sep, and embedded whitespace.
        for (badUrl in listOf(
            "https://evil.example\\",
            "https://evil.example\r\nX-Test: 1",
            "https://evil.example\u0085",
            "https://evil.example\u2028",
            "https://evil example.com",
        )) {
            assertNull("expected null for $badUrl", CompanionPairingConfig.validateTunnelUrl(badUrl))
        }
    }

    @Test
    fun tunnelCatalogProbeUsesBoundedTimeoutsAndFailsOverOnHttp530And502() {
        assertTrue(CompanionLanClient.DEFAULT_TUNNEL_CONNECT_TIMEOUT_MS <= 4_000)
        assertTrue(CompanionLanClient.DEFAULT_TUNNEL_PROBE_READ_TIMEOUT_MS <= 5_000)

        for (deadStatus in listOf(530, 502)) {
            var deadConnectTimeout = -1
            var deadReadTimeout = -1
            var deadTunnelCalls = 0
            val newTunnelUrl = "https://fresh-beacon.trycloudflare.com"
            val oldCfg = CompanionPairingConfig(
                host = "192.168.100.25",
                port = 8765,
                spkiPinHex = pin,
                token = token,
                tunnelUrl = "https://expired-old.trycloudflare.com",
            )
            val catalogJson = """{"movies":[{"id":"m1","filename":"m1.mp4","title":"M1","kind":"movies","extension":"mp4","size_bytes":10,"stereo_mode":"HALF_SBS","enhanced":false,"audio_channels":2,"stream_path":"/api/v1/stream/movies/m1.mp4","download_path":"/api/v1/media/movies/m1.mp4"}],"experiences":[]}"""
            val oldClient = CompanionLanClient(oldCfg).apply {
                sleepFn = { throw AssertionError("Dead tunnel HTTP $deadStatus must NOT sleep/retry before beacon poll") }
                connectionFactory = { url ->
                    if (url.host == "192.168.100.25") {
                        FakeHttpsURLConnection(url, connectError = SocketTimeoutException("off LAN"))
                    } else {
                        deadTunnelCalls++
                        object : FakeHttpsURLConnection(url, statusCode = deadStatus) {
                            override fun getResponseCode(): Int {
                                deadConnectTimeout = connectTimeout
                                deadReadTimeout = readTimeout
                                return super.getResponseCode()
                            }
                        }
                    }
                }
            }
            val result = oldClient.fetchCatalogWithBeaconRecovery(
                maxRetries = 2,
                beaconLookup = { EncryptedRendezvousBeacon.BeaconPayload(newTunnelUrl, 1_700_000_000_000L, "192.168.100.25", 8765) },
                clientBuilder = { updatedCfg ->
                    CompanionLanClient(updatedCfg).apply {
                        connectionFactory = { url ->
                            if (url.host == "192.168.100.25") {
                                FakeHttpsURLConnection(url, connectError = SocketTimeoutException("off LAN"))
                            } else {
                                assertEquals("fresh-beacon.trycloudflare.com", url.host)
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
            assertEquals("Dead tunnel HTTP $deadStatus must fail fast on attempt 1", 1, deadTunnelCalls)
            assertEquals(CompanionLanClient.DEFAULT_TUNNEL_CONNECT_TIMEOUT_MS, deadConnectTimeout)
            assertEquals(CompanionLanClient.DEFAULT_TUNNEL_PROBE_READ_TIMEOUT_MS, deadReadTimeout)
            assertEquals(newTunnelUrl, result.updatedConfig?.normalizedTunnelUrl())
            assertNotNull(result.updatedClient)
            assertEquals(1, result.catalog.movies.size)
            assertEquals("M1", result.catalog.movies[0].title)
        }
    }

    @Test
    fun deadTunnelUnknownHostFailsOverImmediatelyWithoutRetry() {
        var tunnelAttempts = 0
        val newTunnelUrl = "https://recovered-dns.trycloudflare.com"
        val oldCfg = dualConfig()
        val catalogJson = """{"movies":[],"experiences":[]}"""
        val client = CompanionLanClient(oldCfg).apply {
            sleepFn = { throw AssertionError("UnknownHostException must NOT sleep/retry before beacon poll") }
            connectionFactory = { url ->
                if (url.host == "192.168.100.25") {
                    FakeHttpsURLConnection(url, connectError = SocketTimeoutException("off LAN"))
                } else {
                    tunnelAttempts++
                    FakeHttpsURLConnection(url, connectError = java.net.UnknownHostException("expired quick tunnel"))
                }
            }
        }
        val result = client.fetchCatalogWithBeaconRecovery(
            maxRetries = 2,
            beaconLookup = { EncryptedRendezvousBeacon.BeaconPayload(newTunnelUrl, 1_700_000_000_000L, "192.168.100.25", 8765) },
            clientBuilder = { updatedCfg ->
                CompanionLanClient(updatedCfg).apply {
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
            },
        )
        assertEquals(1, tunnelAttempts)
        assertEquals(newTunnelUrl, result.updatedConfig?.normalizedTunnelUrl())
    }
}
