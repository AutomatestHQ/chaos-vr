// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.copilot

import java.nio.ByteBuffer
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.X509TrustManager

/**
 * TLSv1.3 pairwise dual-pin leaf-SPKI TrustManager (ADR-007).
 * Enforces chain.length == 1, BasicConstraints CA:FALSE, constant-time {current, next} pin match,
 * and zero public CA fallback.
 */
class DualPinSpkiTrustManager(
    private val currentPinSha256: ByteArray,
    private val nextPinSha256: ByteArray,
) : X509TrustManager {
    companion object {
        const val REQUIRED_TLS_PROTOCOL = "TLSv1.3"
        const val MAX_APPROVALS = 1

        fun spkiSha256(cert: X509Certificate): ByteArray =
            MessageDigest.getInstance("SHA-256").digest(cert.publicKey.encoded)
    }

    init {
        require(currentPinSha256.size == 32 && nextPinSha256.size == 32) {
            "SPKI SHA-256 pins must be 32 bytes"
        }
    }

    fun verifyLeafChain(chain: Array<out X509Certificate>?) {
        if (chain == null || chain.size != 1) {
            throw CertificateException("FAIL-CLOSED: expected chain.length == 1")
        }
        val leaf = chain[0]
        if (leaf.basicConstraints != -1) {
            throw CertificateException("FAIL-CLOSED: BasicConstraints must be CA:FALSE")
        }
        val actual = spkiSha256(leaf)
        val matchCurrent = MessageDigest.isEqual(actual, currentPinSha256)
        val matchNext = MessageDigest.isEqual(actual, nextPinSha256)
        if (!matchCurrent && !matchNext) {
            throw CertificateException("FAIL-CLOSED: leaf SPKI SHA-256 does not match pinned pair")
        }
    }

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) =
        verifyLeafChain(chain)

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) =
        verifyLeafChain(chain)

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}

data class SealedEnvelopeV3(
    val sequence: Long,
    val iv: ByteArray,
    val ciphertext: ByteArray,
    val ecdsaSignature: ByteArray,
)

/**
 * ChaosEnvelope v3: ECDSA-P256 + HKDF-SHA256 + AES-256-GCM with monotonic replay rejection.
 */
class ChaosEnvelopeV3(
    private val sharedIkm: ByteArray,
    private val peerVerifyKey: PublicKey,
    private val ownSignKey: PrivateKey? = null,
) {
    private var lastSequence: Long = 0L
    private val rng = SecureRandom()

    companion object {
        const val MAX_APPROVALS = 1

        fun generateEcdsaP256KeyPair(): KeyPair {
            val kpg = KeyPairGenerator.getInstance("EC")
            kpg.initialize(ECGenParameterSpec("secp256r1"))
            return kpg.generateKeyPair()
        }

        fun hkdfSha256(ikm: ByteArray, info: ByteArray, length: Int = 32): ByteArray {
            val prkMac = Mac.getInstance("HmacSHA256")
            prkMac.init(SecretKeySpec(ByteArray(32), "HmacSHA256"))
            val prk = prkMac.doFinal(ikm)
            val expMac = Mac.getInstance("HmacSHA256")
            expMac.init(SecretKeySpec(prk, "HmacSHA256"))
            expMac.update(info)
            expMac.update(1.toByte())
            return expMac.doFinal().copyOf(length)
        }
    }

    private fun deriveAesKey(): SecretKeySpec =
        SecretKeySpec(hkdfSha256(sharedIkm, "chaos-vr/envelope-v3".toByteArray()), "AES")

    private fun signedBody(seq: Long, iv: ByteArray, ct: ByteArray): ByteArray =
        ByteBuffer.allocate(8 + iv.size + ct.size).putLong(seq).put(iv).put(ct).array()

    fun seal(sequence: Long, plaintext: ByteArray): SealedEnvelopeV3 {
        val signer = requireNotNull(ownSignKey) { "ownSignKey required for sealing" }
        val iv = ByteArray(12).also { rng.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, deriveAesKey(), GCMParameterSpec(128, iv))
        cipher.updateAAD(ByteBuffer.allocate(8).putLong(sequence).array())
        val ct = cipher.doFinal(plaintext)

        val sig = Signature.getInstance("SHA256withECDSA")
        sig.initSign(signer)
        sig.update(signedBody(sequence, iv, ct))
        return SealedEnvelopeV3(sequence, iv, ct, sig.sign())
    }

    fun open(env: SealedEnvelopeV3): ByteArray {
        if (env.sequence <= lastSequence) {
            throw SecurityException("FAIL-CLOSED: replayed or out-of-order envelope sequence")
        }
        val verifier = Signature.getInstance("SHA256withECDSA")
        verifier.initVerify(peerVerifyKey)
        verifier.update(signedBody(env.sequence, env.iv, env.ciphertext))
        if (!verifier.verify(env.ecdsaSignature)) {
            throw SecurityException("FAIL-CLOSED: invalid ECDSA-P256 envelope signature")
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, deriveAesKey(), GCMParameterSpec(128, env.iv))
        cipher.updateAAD(ByteBuffer.allocate(8).putLong(env.sequence).array())
        val pt = cipher.doFinal(env.ciphertext)
        lastSequence = env.sequence
        return pt
    }
}

sealed class CommandReceipt {
    data class Accepted(val command: String, val detail: String) : CommandReceipt()
    data class Rejected(val command: String, val reason: String) : CommandReceipt()
}

object DadCopilotCommandRouter {
    val ALLOWLIST: Set<String> = setOf(
        "media.select",
        "media.transport",
        "world.switch",
        "comfort.set_ipd",
        "comfort.set_parallax",
        "audio.set_volume_cap",
        "tracking.recenter",
        "safety.trigger_rest",
        "safety.end_session",
        "telemetry.get_status",
    )

    private val ALLOWED_TRANSPORT = setOf("play", "pause", "seek", "stop")
    private val ALLOWED_WORLDS = setOf(
        "01-caliber-obsidian-cinema",
        "02-starlight-observatory",
        "03-coral-reef-sanctuary",
        "04-emerald-treehouse-canopy",
        "05-alpine-aurora-cabin",
        "06-dino-valley-overlook",
        "07-orbital-station-cupola",
        "08-clockwork-toy-workshop",
        "09-zen-lantern-courtyard",
        "voxel-bastion",
    )

    fun dispatch(command: String, arg: String = ""): CommandReceipt {
        if (command !in ALLOWLIST) {
            return CommandReceipt.Rejected(command, "COMMAND_NOT_ALLOWLISTED")
        }
        return when (command) {
            "comfort.set_ipd" -> {
                val mm = arg.toFloatOrNull()
                    ?: return CommandReceipt.Rejected(command, "INVALID_IPD")
                if (!mm.isFinite() || mm !in 50.0f..70.0f) {
                    CommandReceipt.Rejected(command, "IPD_OUT_OF_RANGE_50_70")
                } else {
                    CommandReceipt.Accepted(command, "ipd_mm=$mm")
                }
            }
            "comfort.set_parallax" -> {
                val deg = arg.toFloatOrNull()
                    ?: return CommandReceipt.Rejected(command, "INVALID_PARALLAX")
                if (!deg.isFinite() || deg !in 0.0f..1.5f) {
                    CommandReceipt.Rejected(command, "PARALLAX_OUT_OF_RANGE_0_1.5")
                } else {
                    CommandReceipt.Accepted(command, "parallax_deg=$deg")
                }
            }
            "audio.set_volume_cap" -> {
                val dba = arg.toDoubleOrNull()
                    ?: return CommandReceipt.Rejected(command, "INVALID_CAP")
                if (!dba.isFinite() || dba !in 50.0..82.0) {
                    CommandReceipt.Rejected(command, "VOLUME_CAP_EXCEEDS_82_DBA")
                } else {
                    CommandReceipt.Accepted(command, "cap_dba=$dba")
                }
            }
            "media.transport" -> if (arg in ALLOWED_TRANSPORT) {
                CommandReceipt.Accepted(command, "action=$arg")
            } else {
                CommandReceipt.Rejected(command, "INVALID_TRANSPORT")
            }
            "world.switch" -> if (arg in ALLOWED_WORLDS) {
                CommandReceipt.Accepted(command, "world=$arg")
            } else {
                CommandReceipt.Rejected(command, "UNKNOWN_WORLD")
            }
            else -> CommandReceipt.Accepted(command, "ok")
        }
    }
}
