// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.URL
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLProtocolException

class EncryptedRendezvousBeaconTest {
    private val vecToken = "0123456789abcdef0123456789abcdef"
    private val vecPin = "a".repeat(64)
    private val vecIv = ByteArray(16) { it.toByte() }
    private val vecUrl = "https://alpha-beta-vr.trycloudflare.com"
    private val vecHost = "192.168.100.25"
    private val vecPort = 8765
    private val vecTsMs = 1766952000000L
    private val vecTopic = "cvr-ba456a608f88dc4446053a5a1dfa2660"
    private val vecWire =
        "CVRB1:000102030405060708090a0b0c0d0e0f:" +
            "5d5e1bcb00e27c8429e6ae072bbe8dc7eda734f9fbcad80833bb2798da30828b" +
            "cfdba37eca630706c722a48cf6a3168f1e0e70b917edfe9ac83fb6972558e3d2" +
            "4be47d976702fb9c10e3d2bb8920f02c98320dbb149122aea362ae7e68b8821c" +
            "627a70f2c8f8ed44:" +
            "bade798eb84221ed645360279972d93c479b2df64586a357231d91fb6a542036"

    @Test
    fun matchesPythonCrossLanguageFixedIvVectorAndMultiBlockRoundTrip() {
        assertEquals(vecTopic, EncryptedRendezvousBeacon.deriveTopic(vecToken, vecPin))
        assertEquals(vecTopic, EncryptedRendezvousBeacon.deriveTopic(vecToken, vecPin.uppercase()))

        val wire = EncryptedRendezvousBeacon.encrypt(
            token = vecToken,
            spkiPinHex = vecPin,
            tunnelUrl = vecUrl,
            host = vecHost,
            port = vecPort,
            tsMs = vecTsMs,
            ivBytes = vecIv,
        )
        assertEquals(vecWire, wire)

        val dec = EncryptedRendezvousBeacon.decrypt(vecWire, vecToken, vecPin, nowMs = vecTsMs + 60_000L)
        assertNotNull(dec)
        assertEquals(vecUrl, dec!!.url)
        assertEquals(vecTsMs, dec.tsMs)
        assertEquals(vecHost, dec.host)
        assertEquals(vecPort, dec.port)

        // Multi-block CTR + JSON unicode escaping round-trip.
        val longHost = "desk-\"cafe\"-\u00e9-" + "x".repeat(120)
        val longWire = EncryptedRendezvousBeacon.encrypt(
            token = vecToken,
            spkiPinHex = vecPin,
            tunnelUrl = "https://rotated-vr.trycloudflare.com",
            host = longHost,
            port = 9443,
            tsMs = vecTsMs,
        )
        val longDec = EncryptedRendezvousBeacon.decrypt(longWire, vecToken, vecPin, nowMs = vecTsMs)
        assertEquals(longHost, longDec?.host)
        assertEquals(9443, longDec?.port)
    }

    @Test
    fun rejectsTamperedTagCiphertextWrongKeyMalformedExpiredFutureAndBadUrls() {
        val parts = vecWire.split(":")
        val flippedTag = parts[3].dropLast(1) + if (parts[3].last() == '0') '1' else '0'
        assertNull(
            EncryptedRendezvousBeacon.decrypt(
                "${parts[0]}:${parts[1]}:${parts[2]}:$flippedTag",
                vecToken,
                vecPin,
                nowMs = vecTsMs,
            ),
        )
        val flippedCt = parts[2].dropLast(1) + if (parts[2].last() == '0') '1' else '0'
        assertNull(
            EncryptedRendezvousBeacon.decrypt(
                "${parts[0]}:${parts[1]}:$flippedCt:${parts[3]}",
                vecToken,
                vecPin,
                nowMs = vecTsMs,
            ),
        )
        assertNull(EncryptedRendezvousBeacon.decrypt(vecWire, "wrong-secret-value-1234", vecPin, nowMs = vecTsMs))
        assertNull(EncryptedRendezvousBeacon.decrypt(vecWire, vecToken, "b".repeat(64), nowMs = vecTsMs))
        assertNull(EncryptedRendezvousBeacon.decrypt(vecWire.uppercase(), vecToken, vecPin, nowMs = vecTsMs))
        assertNull(EncryptedRendezvousBeacon.decrypt("CVRB2:aa:bb:cc", vecToken, vecPin, nowMs = vecTsMs))
        assertNull(EncryptedRendezvousBeacon.decrypt("bad-wire", vecToken, vecPin, nowMs = vecTsMs))
        assertNull(EncryptedRendezvousBeacon.decrypt(vecWire, "short", vecPin, nowMs = vecTsMs))

        // Freshness boundaries: 72h age and +5m future skew.
        assertNotNull(EncryptedRendezvousBeacon.decrypt(vecWire, vecToken, vecPin, nowMs = vecTsMs + EncryptedRendezvousBeacon.MAX_AGE_MS))
        assertNull(EncryptedRendezvousBeacon.decrypt(vecWire, vecToken, vecPin, nowMs = vecTsMs + EncryptedRendezvousBeacon.MAX_AGE_MS + 1L))
        assertNotNull(EncryptedRendezvousBeacon.decrypt(vecWire, vecToken, vecPin, nowMs = vecTsMs - EncryptedRendezvousBeacon.MAX_FUTURE_SKEW_MS))
        assertNull(EncryptedRendezvousBeacon.decrypt(vecWire, vecToken, vecPin, nowMs = vecTsMs - EncryptedRendezvousBeacon.MAX_FUTURE_SKEW_MS - 1L))

        // Strict HTTPS origin validation rejects paths/queries/credentials/http/bad ports and normalizes host/:443.
        assertNull(CompanionPairingConfig.validateTunnelUrl("https://evil.example/subpath"))
        assertNull(CompanionPairingConfig.validateTunnelUrl("https://@evil.example"))
        assertNull(CompanionPairingConfig.validateTunnelUrl("https://evil.example?"))
        assertNull(CompanionPairingConfig.validateTunnelUrl("https://evil.example#"))
        assertNull(CompanionPairingConfig.validateTunnelUrl("https://evil.example/?"))
        assertNull(CompanionPairingConfig.validateTunnelUrl("https://evil.example:0"))
        assertNull(CompanionPairingConfig.validateTunnelUrl("https://evil.example:99999"))
        assertEquals("https://ntfy.sh", CompanionPairingConfig.validateTunnelUrl("https://NTFY.SH:443/"))
        assertNull(EncryptedRendezvousBeacon.validateRelayUrl("http://ntfy.sh"))
        assertNull(EncryptedRendezvousBeacon.validateRelayUrl("https://ntfy.sh/topic"))
        assertEquals("https://ntfy.sh", EncryptedRendezvousBeacon.validateRelayUrl("https://ntfy.sh/"))

        // MiniJson rejects RFC-8259-invalid leading zeros, signed \uXXXX, and unescaped control chars.
        for (badJson in listOf("01", "-01", "\"\\u+041\"", "\"a\u0007b\"")) {
            var threwJson = false
            try {
                MiniJson.parse(badJson)
            } catch (_: IllegalArgumentException) {
                threwJson = true
            }
            assertTrue("Expected MiniJson to reject $badJson", threwJson)
        }

        // Pairing URI round-trips optional custom relay URL and rejects invalid relay URL.
        val relayUri = "chaosvr://pair?host=$vecHost&port=$vecPort&pin=$vecPin&token=$vecToken&relay=https%3A%2F%2FRELAY.EXAMPLE.COM%3A443%2F"
        val relayCfg = CompanionPairingConfig.parsePairingUri(relayUri)
        assertEquals("https://relay.example.com", relayCfg?.normalizedRelayUrl())
        assertEquals(relayCfg, CompanionPairingConfig.parsePairingUri(relayCfg!!.toPairingUri()))
        assertNull(
            CompanionPairingConfig.parsePairingUri(
                "chaosvr://pair?host=$vecHost&port=$vecPort&pin=$vecPin&token=$vecToken&relay=http%3A%2F%2Fbad.example",
            ),
        )

        // Encrypt rejects oversized payload exceeding MAX_CT_HEX_LEN.
        var threwOversized = false
        try {
            EncryptedRendezvousBeacon.encrypt(vecToken, vecPin, vecUrl, host = "h".repeat(5000))
        } catch (_: IllegalArgumentException) {
            threwOversized = true
        }
        assertTrue(threwOversized)
    }

    @Test
    fun selectBestBeaconAndPollLatestBeaconEnforceNewestAlternateNoRedirectsAndSizeCap() {
        val oldWire = EncryptedRendezvousBeacon.encrypt(vecToken, vecPin, "https://dead-old.trycloudflare.com", vecHost, vecPort, vecTsMs + 20_000L)
        val altOlder = EncryptedRendezvousBeacon.encrypt(vecToken, vecPin, "https://alt-1.trycloudflare.com", vecHost, vecPort, vecTsMs + 10_000L)
        val altNewer = EncryptedRendezvousBeacon.encrypt(vecToken, vecPin, "https://alt-2.trycloudflare.com", vecHost, vecPort, vecTsMs + 15_000L)
        val expiredWire = EncryptedRendezvousBeacon.encrypt(vecToken, vecPin, "https://expired.trycloudflare.com", vecHost, vecPort, vecTsMs - EncryptedRendezvousBeacon.MAX_AGE_MS - 1_000L)

        val ndjson = listOf(
            """{"event":"open","topic":"$vecTopic"}""",
            "not-json",
            "[".repeat(120) + "]".repeat(120),
            """{"event":"message","message":"$oldWire"} trailing""",
            """{"event":"message","message":"plain text"}""",
            """{"event":"message","message":"$expiredWire"}""",
            """{"event":"message","message":"$altOlder"}""",
            """{"event":"message","message":"$altNewer"}""",
            """{"event":"message","message":"$oldWire"}""",
        ).joinToString("\n")

        val picked = EncryptedRendezvousBeacon.selectBestBeacon(
            ndjson = ndjson,
            token = vecToken,
            spkiPinHex = vecPin,
            currentTunnelUrl = "https://dead-old.trycloudflare.com",
            nowMs = vecTsMs + 30_000L,
        )
        assertEquals("https://alt-2.trycloudflare.com", picked?.url)

        // When no alternate exists, falls back to newest valid beacon.
        val samePicked = EncryptedRendezvousBeacon.selectBestBeacon(
            ndjson = """{"event":"message","message":"$oldWire"}""",
            token = vecToken,
            spkiPinHex = vecPin,
            currentTunnelUrl = "https://dead-old.trycloudflare.com",
            nowMs = vecTsMs + 30_000L,
        )
        assertEquals("https://dead-old.trycloudflare.com", samePicked?.url)

        var seenConn: FakeHttpsURLConnection? = null
        var seenUrl: URL? = null
        val polled = EncryptedRendezvousBeacon.pollLatestBeacon(
            token = vecToken,
            spkiPinHex = vecPin,
            currentTunnelUrl = "https://dead-old.trycloudflare.com",
            nowMs = vecTsMs + 30_000L,
            connectionFactory = { url ->
                seenUrl = url
                FakeHttpsURLConnection(
                    url,
                    statusCode = 200,
                    bodyBytes = ndjson.toByteArray(Charsets.UTF_8),
                ).also { seenConn = it }
            },
        )
        assertEquals("https://alt-2.trycloudflare.com", polled?.url)
        assertEquals("https://ntfy.sh/$vecTopic/json?poll=1&since=72h", seenUrl.toString())
        assertFalse(seenConn!!.instanceFollowRedirects)
        assertTrue(seenConn!!.disconnected)

        // Redirect (302) and HTTP error (503) return null without following.
        assertNull(
            EncryptedRendezvousBeacon.pollLatestBeacon(
                vecToken,
                vecPin,
                nowMs = vecTsMs,
                connectionFactory = { url -> FakeHttpsURLConnection(url, statusCode = 302) },
            ),
        )
        assertNull(
            EncryptedRendezvousBeacon.pollLatestBeacon(
                vecToken,
                vecPin,
                nowMs = vecTsMs,
                connectionFactory = { url -> FakeHttpsURLConnection(url, statusCode = 503) },
            ),
        )

        // Declared and chunked oversized responses (> 256 KB) fail closed with IOException.
        var threwDeclared = false
        try {
            EncryptedRendezvousBeacon.pollLatestBeacon(
                vecToken,
                vecPin,
                nowMs = vecTsMs,
                connectionFactory = { url ->
                    FakeHttpsURLConnection(
                        url,
                        statusCode = 200,
                        bodyBytes = ByteArray(64),
                        declaredContentLength = (EncryptedRendezvousBeacon.MAX_RESPONSE_BYTES + 1).toLong(),
                    )
                },
            )
        } catch (_: IOException) {
            threwDeclared = true
        }
        assertTrue(threwDeclared)

        var threwChunked = false
        try {
            EncryptedRendezvousBeacon.pollLatestBeacon(
                vecToken,
                vecPin,
                nowMs = vecTsMs,
                connectionFactory = { url ->
                    FakeHttpsURLConnection(
                        url,
                        statusCode = 200,
                        bodyBytes = ByteArray(EncryptedRendezvousBeacon.MAX_RESPONSE_BYTES + 16),
                        declaredContentLength = -1L,
                    )
                },
            )
        } catch (_: IOException) {
            threwChunked = true
        }
        assertTrue(threwChunked)
    }

    @Test
    fun staleTunnel530RecoversViaBeaconWhileSecurityAndAuthErrorsNeverPollBeacon() {
        val deadCfg = CompanionPairingConfig(
            host = vecHost,
            port = vecPort,
            spkiPinHex = vecPin,
            token = vecToken,
            tunnelUrl = "https://dead-vr.trycloudflare.com",
        )
        val liveUrl = "https://fresh-vr.trycloudflare.com"
        val beaconLookups = AtomicInteger(0)

        // 1. LAN unreachable + dead tunnel HTTP 530 -> polls beacon -> rebuilds client -> retries once -> succeeds!
        val staleClient = CompanionLanClient(deadCfg).apply {
            sleepFn = {}
            connectionFactory = { url ->
                if (url.host == vecHost) {
                    FakeHttpsURLConnection(url, connectError = SocketTimeoutException("off lan"))
                } else {
                    FakeHttpsURLConnection(url, statusCode = 530)
                }
            }
        }
        val result = staleClient.fetchCatalogWithBeaconRecovery(
            maxRetries = 1,
            beaconLookup = { cfg ->
                beaconLookups.incrementAndGet()
                assertEquals("https://dead-vr.trycloudflare.com", cfg.normalizedTunnelUrl())
                EncryptedRendezvousBeacon.BeaconPayload(liveUrl, vecTsMs, vecHost, vecPort)
            },
            clientBuilder = { updatedCfg ->
                CompanionLanClient(updatedCfg).apply {
                    sleepFn = {}
                    connectionFactory = { url ->
                        if (url.host == vecHost) {
                            FakeHttpsURLConnection(url, connectError = SocketTimeoutException("off lan"))
                        } else {
                            assertEquals("fresh-vr.trycloudflare.com", url.host)
                            FakeHttpsURLConnection(
                                url,
                                statusCode = 200,
                                bodyBytes = """{"movies":[{"id":"m1","filename":"a.mp4","title":"A"}],"experiences":[]}""".toByteArray(Charsets.UTF_8),
                                autoProof = vecToken to vecPin,
                            )
                        }
                    }
                }
            },
        )
        assertEquals(1, beaconLookups.get())
        assertEquals(1, result.catalog.movies.size)
        assertEquals(liveUrl, result.updatedConfig?.normalizedTunnelUrl())
        assertNotNull(result.updatedClient)

        // 2. SecurityException (forged tunnel proof) MUST fail closed with ZERO beacon lookups!
        val secLookups = AtomicInteger(0)
        val forgedClient = CompanionLanClient(deadCfg).apply {
            sleepFn = {}
            connectionFactory = { url ->
                if (url.host == vecHost) {
                    FakeHttpsURLConnection(url, connectError = IOException("off lan"))
                } else {
                    FakeHttpsURLConnection(
                        url,
                        statusCode = 200,
                        responseHeaders = mapOf(
                            "X-ChaosVR-SPKI" to vecPin,
                            "X-ChaosVR-Server-Proof" to "0".repeat(64),
                        ),
                    )
                }
            }
        }
        var caughtSec = false
        try {
            forgedClient.fetchCatalogWithBeaconRecovery(
                maxRetries = 1,
                beaconLookup = {
                    secLookups.incrementAndGet()
                    EncryptedRendezvousBeacon.BeaconPayload(liveUrl, vecTsMs, vecHost, vecPort)
                },
            )
        } catch (_: SecurityException) {
            caughtSec = true
        }
        assertTrue(caughtSec)
        assertEquals(0, secLookups.get())

        // 3. SSLHandshakeException, SSLPeerUnverifiedException, SSLProtocolException, and HTTP 401 never poll beacon.
        for (err in listOf<Throwable>(
            SSLHandshakeException("bad cert"),
            SSLPeerUnverifiedException("bad host"),
            SSLProtocolException("bad tls"),
        )) {
            assertFalse(forgedClient.shouldPollBeaconOnError(err))
        }
        assertFalse(forgedClient.shouldPollBeaconOnError(IllegalStateException("Companion catalog HTTP 401")))
        assertFalse(forgedClient.shouldPollBeaconOnError(IllegalStateException("Companion catalog HTTP 403")))
        assertFalse(forgedClient.shouldPollBeaconOnError(IllegalStateException("Companion catalog HTTP 404")))
        assertTrue(forgedClient.shouldPollBeaconOnError(IOException("Transient companion catalog HTTP 530")))

        // 3b. LAN-only config (tunnelUrl = null) unreachable -> adopts beacon tunnel URL and succeeds!
        val lanOnlyCfg = CompanionPairingConfig(host = vecHost, port = vecPort, spkiPinHex = vecPin, token = vecToken, tunnelUrl = null)
        val lanOnlyClient = CompanionLanClient(lanOnlyCfg).apply {
            sleepFn = {}
            connectionFactory = { url -> FakeHttpsURLConnection(url, connectError = SocketTimeoutException("off lan")) }
        }
        val adoptedResult = lanOnlyClient.fetchCatalogWithBeaconRecovery(
            maxRetries = 0,
            beaconLookup = { EncryptedRendezvousBeacon.BeaconPayload(liveUrl, vecTsMs, vecHost, vecPort) },
            clientBuilder = { updatedCfg ->
                CompanionLanClient(updatedCfg).apply {
                    sleepFn = {}
                    connectionFactory = { url ->
                        if (url.host == vecHost) FakeHttpsURLConnection(url, connectError = SocketTimeoutException("off lan"))
                        else FakeHttpsURLConnection(
                            url,
                            statusCode = 200,
                            bodyBytes = """{"movies":[],"experiences":[]}""".toByteArray(Charsets.UTF_8),
                            autoProof = vecToken to vecPin,
                        )
                    }
                }
            },
        )
        assertEquals(liveUrl, adoptedResult.updatedConfig?.normalizedTunnelUrl())

        // 4. Beacon returning same dead tunnelUrl does not retry/rebuild.
        val sameLookups = AtomicInteger(0)
        var caughtSame = false
        try {
            staleClient.fetchCatalogWithBeaconRecovery(
                maxRetries = 0,
                beaconLookup = {
                    sameLookups.incrementAndGet()
                    EncryptedRendezvousBeacon.BeaconPayload("https://dead-vr.trycloudflare.com", vecTsMs, vecHost, vecPort)
                },
                clientBuilder = { throw AssertionError("must not rebuild client for same dead URL") },
            )
        } catch (_: IOException) {
            caughtSame = true
        }
        assertTrue(caughtSame)
        assertEquals(1, sameLookups.get())
    }
}
