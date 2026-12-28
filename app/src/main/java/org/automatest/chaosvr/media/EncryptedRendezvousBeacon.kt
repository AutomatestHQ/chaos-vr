// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.media

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URL
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext

/**
 * Zero-knowledge encrypted rendezvous beacon (CVRB1) client and codec.
 * Uses pure Kotlin/JVM stdlib cryptography and an isolated TLSv1.3 SSLContext
 * backed by AndroidCAStore so network_security_config.xml stays zero-egress.
 */
object EncryptedRendezvousBeacon {
    const val VERSION = "CVRB1"
    const val DEFAULT_RELAY_URL = "https://ntfy.sh"
    const val MAX_AGE_MS = 72L * 60L * 60L * 1000L
    const val MAX_FUTURE_SKEW_MS = 5L * 60L * 1000L
    const val MAX_RESPONSE_BYTES = 256 * 1024
    const val CONNECT_TIMEOUT_MS = 8_000
    const val READ_TIMEOUT_MS = 8_000
    private const val MAX_CT_HEX_LEN = 8_192

    private val rng = SecureRandom()
    private val relaySslContext: SSLContext by lazy { CompanionLanClient.createTunnelSslContext() }

    data class BeaconPayload(
        val url: String,
        val tsMs: Long,
        val host: String,
        val port: Int,
    )

    private fun normalizePin(spkiPinHex: String): String {
        val pin = spkiPinHex.trim().lowercase()
        require(pin.length == 64 && isLowerHex(pin)) { "SPKI pin must be 64 hex characters" }
        return pin
    }

    private fun validateTokenBytes(token: String): ByteArray {
        require(token.length >= 16) { "Token must be at least 16 characters" }
        return token.toByteArray(Charsets.UTF_8)
    }

    private fun isLowerHex(s: String): Boolean = s.all { it in '0'..'9' || it in 'a'..'f' }

    private fun bytesToHex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

    private fun hmacSha256(key: ByteArray, msg: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(msg)
    }

    fun deriveTopic(token: String, spkiPinHex: String): String {
        val tokenBytes = validateTokenBytes(token)
        val pin = normalizePin(spkiPinHex)
        val digest = hmacSha256(tokenBytes, "chaos-vr-beacon-topic-v1|$pin".toByteArray(Charsets.UTF_8))
        return "cvr-${bytesToHex(digest).substring(0, 32)}"
    }

    private fun deriveKeys(token: String, spkiPinHex: String): Pair<ByteArray, ByteArray> {
        val tokenBytes = validateTokenBytes(token)
        val pin = normalizePin(spkiPinHex)
        val encKey = hmacSha256(tokenBytes, "cvrb1-enc|$pin".toByteArray(Charsets.UTF_8))
        val macKey = hmacSha256(tokenBytes, "cvrb1-mac|$pin".toByteArray(Charsets.UTF_8))
        return encKey to macKey
    }

    private fun ctrXor(encKey: ByteArray, iv: ByteArray, data: ByteArray): ByteArray {
        val out = ByteArray(data.size)
        val counterInput = ByteArray(iv.size + 4)
        System.arraycopy(iv, 0, counterInput, 0, iv.size)
        var offset = 0
        var blockIdx = 0
        while (offset < data.size) {
            counterInput[iv.size] = ((blockIdx ushr 24) and 0xFF).toByte()
            counterInput[iv.size + 1] = ((blockIdx ushr 16) and 0xFF).toByte()
            counterInput[iv.size + 2] = ((blockIdx ushr 8) and 0xFF).toByte()
            counterInput[iv.size + 3] = (blockIdx and 0xFF).toByte()
            val keystream = hmacSha256(encKey, counterInput)
            val chunkLen = minOf(keystream.size, data.size - offset)
            for (j in 0 until chunkLen) {
                out[offset + j] = (data[offset + j].toInt() xor keystream[j].toInt()).toByte()
            }
            offset += chunkLen
            blockIdx++
        }
        return out
    }

    private fun computeTag(macKey: ByteArray, pin: String, ivHex: String, ctHex: String): String {
        val msg = "$VERSION|$pin|$ivHex|$ctHex".toByteArray(Charsets.UTF_8)
        return bytesToHex(hmacSha256(macKey, msg))
    }

    private fun jsonEscapeAscii(raw: String): String {
        val sb = StringBuilder(raw.length + 4)
        for (ch in raw) {
            when (ch) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (ch.code < 0x20 || ch.code > 0x7F) {
                    sb.append("\\u%04x".format(ch.code))
                } else {
                    sb.append(ch)
                }
            }
        }
        return sb.toString()
    }

    fun validateRelayUrl(raw: String?): String? = CompanionPairingConfig.validateTunnelUrl(raw)

    fun encrypt(
        token: String,
        spkiPinHex: String,
        tunnelUrl: String,
        host: String = "",
        port: Int = 8765,
        tsMs: Long = System.currentTimeMillis(),
        ivBytes: ByteArray? = null,
    ): String {
        val pin = normalizePin(spkiPinHex)
        val (encKey, macKey) = deriveKeys(token, pin)
        val cleanUrl = CompanionPairingConfig.validateTunnelUrl(tunnelUrl)
            ?: throw IllegalArgumentException("Beacon tunnelUrl must be a valid https:// origin")
        require(port in 1..65535) { "Beacon port must be in 1..65535" }
        val iv = if (ivBytes != null) {
            require(ivBytes.size == 16) { "Beacon IV must be exactly 16 bytes" }
            ivBytes.copyOf()
        } else {
            ByteArray(16).also { rng.nextBytes(it) }
        }
        val plaintext = """{"url":"${jsonEscapeAscii(cleanUrl)}","ts":$tsMs,"host":"${jsonEscapeAscii(host)}","port":$port}"""
            .toByteArray(Charsets.UTF_8)
        val ivHex = bytesToHex(iv)
        val ctHex = bytesToHex(ctrXor(encKey, iv, plaintext))
        require(ctHex.length <= MAX_CT_HEX_LEN) { "Beacon payload exceeds maximum size" }
        val tagHex = computeTag(macKey, pin, ivHex, ctHex)
        return "$VERSION:$ivHex:$ctHex:$tagHex"
    }

    fun decrypt(
        wire: String,
        token: String,
        spkiPinHex: String,
        nowMs: Long = System.currentTimeMillis(),
    ): BeaconPayload? {
        val parts = wire.trim().split(":")
        if (parts.size != 4) return null
        val (ver, ivHex, ctHex, tagHex) = parts
        if (ver != VERSION) return null
        if (ivHex.length != 32 || !isLowerHex(ivHex)) return null
        if (ctHex.length < 2 || ctHex.length > MAX_CT_HEX_LEN || ctHex.length % 2 != 0 || !isLowerHex(ctHex)) {
            return null
        }
        if (tagHex.length != 64 || !isLowerHex(tagHex)) return null

        val pin: String
        val encKey: ByteArray
        val macKey: ByteArray
        try {
            pin = normalizePin(spkiPinHex)
            val keys = deriveKeys(token, pin)
            encKey = keys.first
            macKey = keys.second
        } catch (_: IllegalArgumentException) {
            return null
        }

        val expectedTag = computeTag(macKey, pin, ivHex, ctHex)
        if (!MessageDigest.isEqual(
                expectedTag.toByteArray(Charsets.US_ASCII),
                tagHex.toByteArray(Charsets.US_ASCII),
            )
        ) {
            return null
        }

        val jsonText = try {
            val plaintext = ctrXor(encKey, CompanionLanClient.hexToBytes(ivHex), CompanionLanClient.hexToBytes(ctHex))
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(plaintext))
                .toString()
        } catch (_: Throwable) {
            return null
        }

        val obj = try {
            MiniJson.parse(jsonText) as? Map<*, *>
        } catch (_: Throwable) {
            null
        } ?: return null

        val rawUrl = obj["url"] as? String ?: return null
        val cleanUrl = CompanionPairingConfig.validateTunnelUrl(rawUrl) ?: return null
        val tsNum = obj["ts"]
        val ts = if (tsNum is Long) tsNum else return null
        val ageMs = try {
            Math.subtractExact(nowMs, ts)
        } catch (_: ArithmeticException) {
            return null
        }
        if (ageMs > MAX_AGE_MS || ageMs < -MAX_FUTURE_SKEW_MS) return null
        val host = obj["host"] as? String ?: return null
        val portLong = obj["port"] as? Long ?: return null
        if (portLong !in 1L..65535L) return null

        return BeaconPayload(cleanUrl, ts, host, portLong.toInt())
    }

    fun selectBestBeacon(
        ndjson: String,
        token: String,
        spkiPinHex: String,
        currentTunnelUrl: String? = null,
        nowMs: Long = System.currentTimeMillis(),
    ): BeaconPayload? {
        val normCurrent = CompanionPairingConfig.validateTunnelUrl(currentTunnelUrl)
        val valid = mutableListOf<BeaconPayload>()
        val lines = ndjson.lineSequence().toList()
        for (idx in lines.indices.reversed()) {
            val line = lines[idx].trim()
            if (line.isEmpty()) continue
            val obj = try {
                MiniJson.parse(line) as? Map<*, *>
            } catch (_: Throwable) {
                null
            } ?: continue
            if (obj["event"] != "message") continue
            val message = (obj["message"] as? String)?.trim() ?: continue
            if (!message.startsWith("$VERSION:")) continue
            val payload = decrypt(message, token, spkiPinHex, nowMs = nowMs) ?: continue
            valid += payload
        }
        if (valid.isEmpty()) return null
        if (normCurrent != null) {
            val alternate = valid.filter { it.url != normCurrent }.maxByOrNull { it.tsMs }
            if (alternate != null) return alternate
        }
        return valid.maxByOrNull { it.tsMs }
    }

    fun pollLatestBeacon(
        token: String,
        spkiPinHex: String,
        currentTunnelUrl: String? = null,
        relayUrl: String = DEFAULT_RELAY_URL,
        nowMs: Long = System.currentTimeMillis(),
        connectionFactory: ((URL) -> HttpsURLConnection)? = null,
    ): BeaconPayload? {
        val cleanRelay = validateRelayUrl(relayUrl)
            ?: throw IllegalArgumentException("Invalid HTTPS relay URL")
        val topic = deriveTopic(token, spkiPinHex)
        val url = URL("$cleanRelay/$topic/json?poll=1&since=72h")
        val conn = connectionFactory?.invoke(url) ?: (url.openConnection() as HttpsURLConnection)
        try {
            conn.sslSocketFactory = relaySslContext.socketFactory
            conn.hostnameVerifier = HttpsURLConnection.getDefaultHostnameVerifier()
            conn.requestMethod = "GET"
            conn.connectTimeout = CONNECT_TIMEOUT_MS
            conn.readTimeout = READ_TIMEOUT_MS
            conn.useCaches = false
            conn.instanceFollowRedirects = false
            conn.setRequestProperty("Accept", "application/x-ndjson, application/json")

            val code = conn.responseCode
            if (code !in 200..299) return null
            val declared = conn.contentLengthLong
            if (declared > MAX_RESPONSE_BYTES.toLong()) {
                throw IOException("Beacon response exceeded cap: $declared > $MAX_RESPONSE_BYTES")
            }
            val out = ByteArrayOutputStream()
            conn.inputStream.use { input ->
                val buf = ByteArray(16 * 1024)
                var total = 0
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    total += n
                    if (total > MAX_RESPONSE_BYTES) {
                        throw IOException("Beacon response stream exceeded cap: $MAX_RESPONSE_BYTES")
                    }
                    out.write(buf, 0, n)
                }
            }
            val body = out.toByteArray().toString(Charsets.UTF_8)
            return selectBestBeacon(body, token, spkiPinHex, currentTunnelUrl, nowMs)
        } finally {
            conn.disconnect()
        }
    }
}
