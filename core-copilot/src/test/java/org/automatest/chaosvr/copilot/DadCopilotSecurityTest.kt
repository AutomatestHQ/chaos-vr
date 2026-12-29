// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.copilot

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger
import java.security.Principal
import java.security.PublicKey
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Date

class DadCopilotSecurityTest {
    private class StubCert(
        private val encodedPubKey: ByteArray,
        private val bc: Int,
    ) : X509Certificate() {
        private val key = object : PublicKey {
            override fun getAlgorithm(): String = "EC"
            override fun getFormat(): String = "X.509"
            override fun getEncoded(): ByteArray = encodedPubKey
        }

        override fun getPublicKey(): PublicKey = key
        override fun getBasicConstraints(): Int = bc
        override fun getEncoded(): ByteArray = encodedPubKey
        override fun verify(key: PublicKey?) = Unit
        override fun verify(key: PublicKey?, sigProvider: String?) = Unit
        override fun toString(): String = "StubCert"
        override fun checkValidity() = Unit
        override fun checkValidity(date: Date?) = Unit
        override fun getVersion(): Int = 3
        override fun getSerialNumber(): BigInteger = BigInteger.ONE
        override fun getIssuerDN(): Principal = Principal { "CN=stub" }
        override fun getSubjectDN(): Principal = Principal { "CN=stub" }
        override fun getNotBefore(): Date = Date(0L)
        override fun getNotAfter(): Date = Date(Long.MAX_VALUE)
        override fun getTBSCertificate(): ByteArray = ByteArray(0)
        override fun getSignature(): ByteArray = ByteArray(0)
        override fun getSigAlgName(): String = "SHA256withECDSA"
        override fun getSigAlgOID(): String = "1.2.840.10045.4.3.2"
        override fun getSigAlgParams(): ByteArray? = null
        override fun getIssuerUniqueID(): BooleanArray? = null
        override fun getSubjectUniqueID(): BooleanArray? = null
        override fun getKeyUsage(): BooleanArray? = null
        override fun hasUnsupportedCriticalExtension(): Boolean = false
        override fun getCriticalExtensionOIDs(): MutableSet<String> = mutableSetOf()
        override fun getNonCriticalExtensionOIDs(): MutableSet<String> = mutableSetOf()
        override fun getExtensionValue(oid: String?): ByteArray? = null
    }

    @Test
    fun enforcesDualPinLeafSpkiAndRejectsWrongOrCaCert() {
        val curCert = StubCert("current-leaf-pub".toByteArray(), -1)
        val nxtCert = StubCert("next-leaf-pub".toByteArray(), -1)
        val caCert = StubCert("current-leaf-pub".toByteArray(), 0)
        val evilCert = StubCert("evil-leaf-pub".toByteArray(), -1)

        val tm = DualPinSpkiTrustManager(
            DualPinSpkiTrustManager.spkiSha256(curCert),
            DualPinSpkiTrustManager.spkiSha256(nxtCert),
        )
        tm.checkClientTrusted(arrayOf(curCert), "ECDHE_ECDSA")
        tm.checkClientTrusted(arrayOf(nxtCert), "ECDHE_ECDSA")
        tm.checkServerTrusted(arrayOf(curCert), "ECDHE_ECDSA")
        assertEquals(0, tm.acceptedIssuers.size)

        assertThrowsCert { tm.checkClientTrusted(null, "ECDHE_ECDSA") }
        assertThrowsCert { tm.checkClientTrusted(emptyArray(), "ECDHE_ECDSA") }
        assertThrowsCert { tm.checkServerTrusted(arrayOf(evilCert), "ECDHE_ECDSA") }
        assertThrowsCert { tm.checkClientTrusted(arrayOf(evilCert), "ECDHE_ECDSA") }
        assertThrowsCert { tm.checkClientTrusted(arrayOf(caCert), "ECDHE_ECDSA") }
        assertThrowsCert { tm.checkClientTrusted(arrayOf(curCert, nxtCert), "ECDHE_ECDSA") }
    }

    @Test
    fun sealsOpensAndRejectsReplayedEnvelopes() {
        val parentKp = ChaosEnvelopeV3.generateEcdsaP256KeyPair()
        val ikm = "pairwise-shared-ikm-32-bytes!!!!".toByteArray()
        val sender = ChaosEnvelopeV3(ikm, parentKp.public, parentKp.private)
        val receiver = ChaosEnvelopeV3(ikm, parentKp.public)

        val env1 = sender.seal(1L, "world.switch:09-zen-lantern-courtyard".toByteArray())
        assertArrayEquals("world.switch:09-zen-lantern-courtyard".toByteArray(), receiver.open(env1))

        var replayed = false
        try {
            receiver.open(env1)
        } catch (_: SecurityException) {
            replayed = true
        }
        assertTrue(replayed)
    }

    @Test
    fun rejectsOutOfRangeAllowlistCommands() {
        assertTrue(DadCopilotCommandRouter.dispatch("comfort.set_ipd", "54.0") is CommandReceipt.Accepted)
        assertTrue(DadCopilotCommandRouter.dispatch("comfort.set_ipd", "bad") is CommandReceipt.Rejected)
        assertTrue(DadCopilotCommandRouter.dispatch("comfort.set_ipd", "NaN") is CommandReceipt.Rejected)
        assertTrue(DadCopilotCommandRouter.dispatch("comfort.set_ipd", "49.9") is CommandReceipt.Rejected)
        assertTrue(DadCopilotCommandRouter.dispatch("comfort.set_ipd", "75") is CommandReceipt.Rejected)
        assertTrue(DadCopilotCommandRouter.dispatch("comfort.set_parallax", "1.0") is CommandReceipt.Accepted)
        assertTrue(DadCopilotCommandRouter.dispatch("comfort.set_parallax", "bad") is CommandReceipt.Rejected)
        assertTrue(DadCopilotCommandRouter.dispatch("comfort.set_parallax", "Infinity") is CommandReceipt.Rejected)
        assertTrue(DadCopilotCommandRouter.dispatch("comfort.set_parallax", "-0.1") is CommandReceipt.Rejected)
        assertTrue(DadCopilotCommandRouter.dispatch("comfort.set_parallax", "2.5") is CommandReceipt.Rejected)
        assertTrue(DadCopilotCommandRouter.dispatch("audio.set_volume_cap", "80") is CommandReceipt.Accepted)
        assertTrue(DadCopilotCommandRouter.dispatch("audio.set_volume_cap", "bad") is CommandReceipt.Rejected)
        assertTrue(DadCopilotCommandRouter.dispatch("audio.set_volume_cap", "NaN") is CommandReceipt.Rejected)
        assertTrue(DadCopilotCommandRouter.dispatch("audio.set_volume_cap", "49.9") is CommandReceipt.Rejected)
        assertTrue(DadCopilotCommandRouter.dispatch("audio.set_volume_cap", "82.1") is CommandReceipt.Rejected)
        assertTrue(DadCopilotCommandRouter.dispatch("audio.set_volume_cap", "95") is CommandReceipt.Rejected)
        assertTrue(DadCopilotCommandRouter.dispatch("media.transport", "play") is CommandReceipt.Accepted)
        assertTrue(DadCopilotCommandRouter.dispatch("media.transport", "rewind-fast") is CommandReceipt.Rejected)
        assertTrue(DadCopilotCommandRouter.dispatch("world.switch", "voxel-bastion") is CommandReceipt.Accepted)
        assertTrue(DadCopilotCommandRouter.dispatch("world.switch", "unknown") is CommandReceipt.Rejected)
        assertTrue(DadCopilotCommandRouter.dispatch("telemetry.get_status") is CommandReceipt.Accepted)
        assertTrue(DadCopilotCommandRouter.dispatch("shell.exec", "id") is CommandReceipt.Rejected)
    }

    private fun assertThrowsCert(block: () -> Unit) {
        var threw = false
        try {
            block()
        } catch (_: CertificateException) {
            threw = true
        }
        assertTrue("Expected CertificateException", threw)
    }
}
