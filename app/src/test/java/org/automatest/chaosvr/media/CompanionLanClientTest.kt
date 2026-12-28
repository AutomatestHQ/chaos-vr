// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CompanionLanClientTest {
    private val pin = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"

    @Test
    fun parsesAndRoundTripsPairingUriAndRejectsInvalidOnes() {
        val uri = "chaosvr://pair?host=192.168.100.25&port=8765&pin=$pin&token=abcdef0123456789abcdef0123456789"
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

        val dualUri = "chaosvr://pair?host=192.168.100.25&port=8765&pin=$pin&token=abcdef0123456789abcdef0123456789&tunnel=https%3A%2F%2Fdemo-vr.trycloudflare.com"
        val dualCfg = CompanionPairingConfig.parsePairingUri(dualUri)
        assertNotNull(dualCfg)
        assertEquals("https://demo-vr.trycloudflare.com", dualCfg!!.normalizedTunnelUrl())
        assertEquals(dualCfg, CompanionPairingConfig.parsePairingUri(dualCfg.toPairingUri()))

        val token = "abcdef0123456789abcdef0123456789"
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

        val cfg = CompanionPairingConfig(
            host = "192.168.100.25",
            port = 8765,
            spkiPinHex = pin,
            token = "abcdef0123456789abcdef0123456789",
            tunnelUrl = "https://demo-vr.trycloudflare.com",
        )
        val client = CompanionLanClient(cfg)
        assertEquals("LAN", client.activeTransportLabel())
        assertFalse(client.isUsingTunnel())
    }
}
